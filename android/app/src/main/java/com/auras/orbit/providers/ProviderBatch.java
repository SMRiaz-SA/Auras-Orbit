package com.auras.orbit.providers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import javax.net.ssl.SSLException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.RejectedExecutionException;

/**
 * Ordered per-provider operation set with independent timeout, cancel, and retry controls.
 * Listener callbacks can arrive on a worker or timeout thread; UI consumers must marshal them
 * to the main thread. Cancellation interrupts provider work, but an adapter that ignores
 * interruption can continue occupying one bounded worker until that call returns.
 */
public final class ProviderBatch<T> implements AutoCloseable {
    public interface Listener<T> { void onChanged(List<ProviderOutcome<T>> orderedOutcomes); }
    interface Call<T> { T run(MediaProvider provider) throws Exception; }
    interface ProgressCall<T> {
        T run(MediaProvider provider, ProgressListener<T> listener) throws Exception;
    }
    interface ProgressListener<T> { void onProgress(T value); }
    interface Preparation<T> { ProgressCall<T> prepare(MediaProvider provider) throws Exception; }
    private ExecutorService preparationWorkers;
    private java.util.function.Predicate<MediaProvider> requiresPreparation;
    private Preparation<T> preparation;

    /** Preparation has its own bounded capacity; no extraction worker waits on identity lookup. */
    ProviderBatch<T> withPreparation(ExecutorService executor,
            java.util.function.Predicate<MediaProvider> required, Preparation<T> action) {
        preparationWorkers=java.util.Objects.requireNonNull(executor);
        requiresPreparation=java.util.Objects.requireNonNull(required);
        preparation=java.util.Objects.requireNonNull(action);
        return this;
    }
    interface CloseCallback { void onClosed(ProviderBatch<?> batch); }

    private static final class Entry<T> {
        final MediaProvider provider;
        final ProviderDescriptor descriptor;
        final int order;
        int attempt;
        boolean retryPending;
        ProviderOutcome.Status status = ProviderOutcome.Status.LOADING;
        T value;
        String message = "";
        FutureTask<T> task;
        ScheduledFuture<?> timeout;
        int timeoutPhase;
        Entry(MediaProvider provider, ProviderDescriptor descriptor, int order) {
            this.provider = provider;
            this.descriptor = descriptor;
            this.order = order;
        }
    }

    private final List<Entry<T>> entries = new ArrayList<>();
    private final Map<String, Entry<T>> byId = new HashMap<>();
    private final ExecutorService workers;
    private final ScheduledExecutorService timer;
    private final long timeoutMs;
    private final Call<T> call;
    private final ProgressCall<T> progressCall;
    private final Listener<T> listener;
    private final CloseCallback closeCallback;
    private boolean closed;
    private long discoveryQueueMs;
    private long discoverySessionMs;
    private boolean discoverySessionExpired;
    private ScheduledFuture<?> discoverySessionTimeout;
    private Runnable discoveryExpiry;
    private int metaPriority = 0;

    ProviderBatch<T> withMetaPriority(int priority) {
        metaPriority = priority;
        return this;
    }
    /** Opt-in deadlines for unified discovery only; legacy batches retain original behavior. */
    ProviderBatch<T> withDiscoveryDeadlines(long queueMs, long sessionMs) {
        if (queueMs <= 0L || sessionMs <= 0L) throw new IllegalArgumentException("Positive deadlines required");
        discoveryQueueMs = queueMs;
        discoverySessionMs = sessionMs;
        return this;
    }

    ProviderBatch<T> withDiscoveryExpiry(Runnable cleanup) {
        discoveryExpiry = java.util.Objects.requireNonNull(cleanup);
        return this;
    }

    private void expireDiscoverySession() {
        List<FutureTask<T>> tasks = new ArrayList<>();
        synchronized (this) {
            if (closed || discoverySessionExpired) return;
            discoverySessionExpired = true;
            discoverySessionTimeout = null;
            for (Entry<T> entry : entries) {
                if (entry.status != ProviderOutcome.Status.LOADING) continue;
                entry.status = ProviderOutcome.Status.TIMEOUT;
                entry.message = "Discovery session deadline expired";
                if (entry.timeout != null) entry.timeout.cancel(false);
                entry.timeout = null;
                if (entry.task != null) tasks.add(entry.task);
                entry.task = null;
            }
        }
        for (FutureTask<T> task : tasks) {
            task.cancel(true);
            discardQueuedTask(task);
        }
        if (discoveryExpiry != null) discoveryExpiry.run();
        emit();
    }

    private synchronized void startDiscoveryExecution(Entry<T> entry, int attempt) {
        if(discoveryQueueMs==0L)return;
        changeDiscoveryDeadline(entry,attempt,ProviderOperationCoordinator.boundedLinkResolutionTimeoutMs(entry.provider),
                "Provider execution timed out");
    }

    private synchronized void changeDiscoveryDeadline(Entry<T> entry,int attempt,long duration,String message){
        if (discoveryQueueMs == 0L) return;
        if (closed || discoverySessionExpired || entry.attempt != attempt
                || entry.status != ProviderOutcome.Status.LOADING || entry.task == null)
            throw new CancellationException("Discovery admission expired");
        if (entry.timeout != null) entry.timeout.cancel(false);
        final FutureTask<T> task = entry.task;
        final int phase = ++entry.timeoutPhase;
        entry.timeout = timer.schedule(() -> onTimeout(entry, attempt, task, phase,message),
                duration, TimeUnit.MILLISECONDS);
    }

    /** A user reaching the boundary must not wait behind speculative admission. */
    public synchronized void promoteMetaForeground() {
        metaPriority = 0;
        if (!(workers instanceof ThreadPoolExecutor)) return;
        java.util.concurrent.BlockingQueue<Runnable> queue = ((ThreadPoolExecutor)workers).getQueue();
        if (!(queue instanceof MetaProviderQueue)) return;
        for (Entry<T> entry : entries) {
            if (entry.task != null) ((MetaProviderQueue)queue).promote(entry.task);
        }
    }
    private final Object notificationLock = new Object();

    ProviderBatch(List<MediaProvider> providers, ExecutorService workers, ScheduledExecutorService timer,
                  long timeoutMs, Call<T> call, Listener<T> listener, CloseCallback closeCallback) {
        this(providers, workers, timer, timeoutMs, call, null, listener, closeCallback);
    }

    ProviderBatch(List<MediaProvider> providers, ExecutorService workers, ScheduledExecutorService timer,
                  long timeoutMs, ProgressCall<T> call, Listener<T> listener, CloseCallback closeCallback) {
        this(providers, workers, timer, timeoutMs, null, call, listener, closeCallback);
    }

    private ProviderBatch(List<MediaProvider> providers, ExecutorService workers,
                  ScheduledExecutorService timer, long timeoutMs, Call<T> call,
                  ProgressCall<T> progressCall, Listener<T> listener, CloseCallback closeCallback) {
        if (providers == null) throw new IllegalArgumentException("provider list is required");
        if (timeoutMs <= 0) throw new IllegalArgumentException("timeout must be positive");
        if (call == null && progressCall == null) {
            throw new IllegalArgumentException("provider operation is required");
        }
        this.workers = workers;
        this.timer = timer;
        this.timeoutMs = timeoutMs;
        this.call = call;
        this.progressCall = progressCall;
        this.listener = listener;
        this.closeCallback = closeCallback;
        int order = 0;
        for (MediaProvider provider : providers) {
            if (provider == null || provider.descriptor() == null) {
                throw new IllegalArgumentException("provider and descriptor are required");
            }
            ProviderDescriptor descriptor = provider.descriptor();
            String id = descriptor.id;
            if (byId.containsKey(id)) throw new IllegalArgumentException("duplicate provider id: " + id);
            Entry<T> entry = new Entry<>(provider, descriptor, order++);
            entries.add(entry);
            byId.put(id, entry);
        }
    }

    /** Called exactly once after the coordinator has registered lifecycle ownership. */
    void begin() {
        if (entries.isEmpty()) { emit(); return; }
        if (discoverySessionMs > 0L) {
            try {
                synchronized (this) {
                    if (closed) return;
                    discoverySessionTimeout = timer.schedule(this::expireDiscoverySession,
                            discoverySessionMs, TimeUnit.MILLISECONDS);
                }
            } catch (RuntimeException unavailable) {
                expireDiscoverySession();
                return;
            }
        }
        for (Entry<T> entry : entries) start(entry, false);
    }

    public synchronized List<ProviderOutcome<T>> snapshot() {
        ArrayList<ProviderOutcome<T>> result = new ArrayList<>(entries.size());
        for (Entry<T> entry : entries) result.add(outcome(entry));
        return Collections.unmodifiableList(result);
    }

    public synchronized boolean isComplete() {
        for (Entry<T> entry : entries) if (entry.status == ProviderOutcome.Status.LOADING) return false;
        return true;
    }

    synchronized boolean usesPlugin(String pluginId) {
        if (pluginId == null) return false;
        for (Entry<T> entry : entries) {
            if (pluginId.equals(entry.provider.owningPluginId())) return true;
        }
        return false;
    }

    synchronized boolean usesProfile(String profileId) {
        if (profileId == null) return false;
        for (Entry<T> entry : entries) {
            if (profileId.equals(entry.provider.profileScopeId())) return true;
        }
        return false;
    }

    public boolean retry(String providerId) {
        Entry<T> entry;
        synchronized (this) {
            if (closed || discoverySessionExpired) return false;
            entry = byId.get(providerId);
            if (entry == null || (entry.status != ProviderOutcome.Status.FAILURE
                    && entry.status != ProviderOutcome.Status.TIMEOUT
                    && entry.status != ProviderOutcome.Status.CANCELLED) || entry.retryPending) return false;
            entry.retryPending = true;
        }
        return start(entry, true);
    }

    public boolean cancel(String providerId) {
        Entry<T> entry;
        Future<?> task;
        ScheduledFuture<?> timeout;
        synchronized (this) {
            if (closed) return false;
            entry = byId.get(providerId);
            if (entry == null || entry.status != ProviderOutcome.Status.LOADING) return false;
            entry.status = ProviderOutcome.Status.CANCELLED;
            entry.message = "Cancelled";
            task = entry.task;
            timeout = entry.timeout;
            entry.task = null;
            entry.timeout = null;
        }
        if (timeout != null) timeout.cancel(false);
        if (task != null) {
            task.cancel(true);
            discardQueuedTask(task);
        }
        emit();
        return true;
    }

    public void cancelAll() {
        List<String> ids = new ArrayList<>();
        synchronized (this) {
            for (Entry<T> entry : entries) if (entry.status == ProviderOutcome.Status.LOADING) {
                ids.add(entry.descriptor.id);
            }
        }
        for (String id : ids) cancel(id);
    }

    private boolean start(Entry<T> entry, boolean retry) {
        final int attempt;
        final FutureTask<T> task;
        final java.util.concurrent.atomic.AtomicReference<FutureTask<Void>> prepTask =
                new java.util.concurrent.atomic.AtomicReference<>();
        final java.util.concurrent.atomic.AtomicReference<ProgressCall<T>> prepared =
                new java.util.concurrent.atomic.AtomicReference<>();
        final boolean needsPreparation=preparation!=null&&requiresPreparation.test(entry.provider);
        boolean timerFailure = false;
        synchronized (this) {
            if (closed || discoverySessionExpired) { entry.retryPending = false; return false; }
            if (retry) {
                if (!entry.retryPending || entry.status == ProviderOutcome.Status.LOADING) return false;
            } else if (entry.attempt != 0 || entry.status != ProviderOutcome.Status.LOADING) {
                // A listener can cancel a not-yet-started entry during begin(). Never resurrect it.
                return false;
            }
            entry.retryPending = false;
            if (entry.timeout != null) entry.timeout.cancel(false);
            entry.attempt++;
            attempt = entry.attempt;
            entry.status = ProviderOutcome.Status.LOADING;
            entry.value = null;
            entry.message = "";
            final long queuedAt = System.nanoTime();
            task = new MetaProviderQueue.Task<T>(metaPriority, () -> {
                startDiscoveryExecution(entry, attempt);
                if (com.auras.orbit.BuildConfig.META_LOOKAHEAD.equals("predictive")) {
                    try {
                        android.util.Log.d("MetaProviderTiming", "queueMs="
                                + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - queuedAt));
                    } catch (RuntimeException ignored) { /* JVM fixture has no Android logger. */ }
                }
                long started=System.nanoTime();
                if(discoveryQueueMs>0) DiscoveryTiming.record(entry.order,attempt,"execution-start",started-queuedAt);
                ProgressCall<T> action=needsPreparation?prepared.get():progressCall;
                try{
                    return action == null ? call.run(entry.provider)
                            : action.run(entry.provider,value -> publishProgress(entry, attempt, value));
                }finally{
                    if(discoveryQueueMs>0)DiscoveryTiming.record(entry.order,attempt,"execution",System.nanoTime()-started);
                }
            }) {
                @Override protected void done() { onDone(entry, attempt, this); }
                @Override public boolean cancel(boolean interrupt){
                    boolean cancelled=super.cancel(interrupt);
                    FutureTask<Void> prep=prepTask.get();
                    if(cancelled&&prep!=null){
                        prep.cancel(interrupt);
                        if(preparationWorkers instanceof ThreadPoolExecutor)
                            ((ThreadPoolExecutor)preparationWorkers).remove(prep);
                    }
                    return cancelled;
                }
            };
            entry.task = task;
            try {
                final int phase = ++entry.timeoutPhase;
                long initialTimeout = discoveryQueueMs > 0L ? discoveryQueueMs : timeoutMs;
                entry.timeout = timer.schedule(() -> onTimeout(entry, attempt, task, phase,
                        discoveryQueueMs > 0L ? "Provider queue deadline expired"
                                : "Timed out after " + timeoutMs + " ms"), initialTimeout, TimeUnit.MILLISECONDS);
            } catch (RuntimeException error) {
                entry.status = ProviderOutcome.Status.FAILURE;
                entry.task = null;
                entry.timeout = null;
                entry.message = safeDiagnostic(error);
                timerFailure = true;
            }
        }
        if (timerFailure) {
            emit();
            return true;
        }
        emit();
        if(!needsPreparation){enqueueExecution(entry,attempt,task);return true;}
        FutureTask<Void> prep=new FutureTask<>(()->{
            long started=System.nanoTime();
            try{
                if(task.isCancelled())return null;
                if(Thread.currentThread().isInterrupted())throw new InterruptedException();
                changeDiscoveryDeadline(entry,attempt,
                        ProviderOperationCoordinator.boundedLinkResolutionTimeoutMs(entry.provider),
                        "Provider reference preparation timed out");
                prepared.set(java.util.Objects.requireNonNull(preparation.prepare(entry.provider)));
                if(!task.isCancelled()){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedException();
                    changeDiscoveryDeadline(entry,attempt,discoveryQueueMs,"Provider extraction queue deadline expired");
                    enqueueExecution(entry,attempt,task);
                }
            }catch(InterruptedException interrupted){
                Thread.currentThread().interrupt();
                failIfCurrent(entry,attempt,task,ProviderOutcome.Status.CANCELLED,"Cancelled");
                task.cancel(false);
            }catch(CancellationException cancelled){
                failIfCurrent(entry,attempt,task,ProviderOutcome.Status.CANCELLED,"Cancelled");
                task.cancel(false);
            }catch(Exception failed){
                failIfCurrent(entry,attempt,task,ProviderOutcome.Status.FAILURE,safeDiagnostic(failed));
                task.cancel(false);
            }catch(Error failed){
                failIfCurrent(entry,attempt,task,ProviderOutcome.Status.FAILURE,safeDiagnostic(failed));
                task.cancel(false);
                throw failed;
            }finally{
                DiscoveryTiming.record(entry.order,attempt,"reference-preparation",System.nanoTime()-started);
            }
            return null;
        });
        prepTask.set(prep);
        if(task.isCancelled()){prep.cancel(false);return true;}
        try{
            preparationWorkers.execute(prep);
            if(task.isCancelled()){
                prep.cancel(true);
                if(preparationWorkers instanceof ThreadPoolExecutor)
                    ((ThreadPoolExecutor)preparationWorkers).remove(prep);
            }
        }catch(RejectedExecutionException rejected){
            failIfCurrent(entry,attempt,task,ProviderOutcome.Status.FAILURE,"Provider is busy; retry shortly");
            task.cancel(false);
        }
        return true;
    }

    private void enqueueExecution(Entry<T> entry,int attempt,FutureTask<T> task){
        if(task.isCancelled())return;
        try {
            workers.execute(task);
            if (task.isCancelled()) discardQueuedTask(task);
        } catch (RejectedExecutionException rejected) {
            failIfCurrent(entry, attempt, task, ProviderOutcome.Status.FAILURE,
                    "Provider is busy; retry shortly");
            task.cancel(false);
        } catch (RuntimeException error) {
            failIfCurrent(entry, attempt, task, ProviderOutcome.Status.FAILURE, safeDiagnostic(error));
            task.cancel(false);
        }
    }

    private void onTimeout(Entry<T> entry, int attempt, FutureTask<T> task, int phase, String message) {
        boolean changed;
        synchronized (this) {
            changed = !closed && entry.attempt == attempt && entry.task == task
                    && entry.timeoutPhase == phase && entry.status == ProviderOutcome.Status.LOADING;
            if (changed) {
                entry.status = ProviderOutcome.Status.TIMEOUT;
                entry.message = message;
                entry.task = null;
                entry.timeout = null;
            }
        }
        if (changed) {
            task.cancel(true);
            discardQueuedTask(task);
            emit();
        }
    }

    private void publishProgress(Entry<T> entry, int attempt, T value) {
        if (value == null) return;
        boolean changed;
        synchronized (this) {
            changed = !closed && entry.attempt == attempt
                    && entry.status == ProviderOutcome.Status.LOADING;
            if (changed) entry.value = value;
        }
        if (changed) emit();
    }

    private void onDone(Entry<T> entry, int attempt, FutureTask<T> task) {
        T value = null;
        ProviderOutcome.Status status;
        String message = "";
        try {
            value = task.get();
            status = ProviderOutcome.Status.SUCCESS;
        } catch (CancellationException error) {
            status = ProviderOutcome.Status.CANCELLED;
            message = "Cancelled";
        } catch (ExecutionException error) {
            Throwable cause = error.getCause() == null ? error : error.getCause();
            if (cause instanceof CancellationException || cause instanceof InterruptedException) {
                status = ProviderOutcome.Status.CANCELLED;
                message = "Cancelled";
            } else {
                status = ProviderOutcome.Status.FAILURE;
                message = safeDiagnostic(cause);
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            status = ProviderOutcome.Status.CANCELLED;
            message = "Cancelled";
        }
        failIfCurrent(entry, attempt, task, status, message, value);
    }

    private void failIfCurrent(Entry<T> entry, int attempt, FutureTask<T> task,
                               ProviderOutcome.Status status, String message) {
        failIfCurrent(entry, attempt, task, status, message, null);
    }

    private void failIfCurrent(Entry<T> entry, int attempt, FutureTask<T> task,
                               ProviderOutcome.Status status, String message, T value) {
        boolean changed;
        synchronized (this) {
            changed = !closed && entry.attempt == attempt && entry.task == task
                    && entry.status == ProviderOutcome.Status.LOADING;
            if (changed) {
                if (entry.timeout != null) entry.timeout.cancel(false);
                entry.timeout = null;
                entry.task = null;
                entry.status = status;
                entry.message = message == null ? "" : message;
                // Keep the newest callback snapshot available if the provider later errors,
                // times out, or is cancelled. A successful final value still wins.
                if (value != null) entry.value = value;
            }
        }
        if (changed) emit();
    }

    private synchronized ProviderOutcome<T> outcome(Entry<T> entry) {
        return new ProviderOutcome<>(entry.descriptor, entry.order, entry.attempt,
                entry.status, entry.value, entry.message);
    }

    private void emit() {
        if (listener == null) return;
        synchronized (notificationLock) {
            List<ProviderOutcome<T>> values = snapshot();
            try { listener.onChanged(values); }
            catch (RuntimeException ignored) { /* A consumer callback must not stop provider work. */ }
        }
    }

    private static String safeDiagnostic(Throwable error) {
        if (com.auras.orbit.BuildConfig.DEBUG) {
            StringBuilder types = new StringBuilder();
            Throwable current = error;
            for (int depth = 0; current != null && depth < 4; depth++) {
                if (depth > 0) types.append(" <- ");
                types.append(current.getClass().getName());
                Throwable cause = current.getCause();
                if (cause == current) break;
                current = cause;
            }
            try { android.util.Log.w("OrbitProviderDetails", "Failure types: " + types); }
            catch(RuntimeException unavailable) { /* Diagnostics must not block terminal state. */ }
            StackTraceElement[] frames = error.getStackTrace();
            StringBuilder locations = new StringBuilder();
            for (int index = 0; index < frames.length && index < 8; index++) {
                if (index > 0) locations.append(" <- ");
                StackTraceElement frame = frames[index];
                locations.append(frame.getClassName()).append('.')
                        .append(frame.getMethodName()).append(':').append(frame.getLineNumber());
            }
            try { android.util.Log.w("OrbitProviderDetails", "Failure frames: " + locations); }
            catch(RuntimeException unavailable) { /* Diagnostics must not block terminal state. */ }
        }
        if (error instanceof UnifiedPlaybackDiscovery.NoVerifiedMatch) return ((UnifiedPlaybackDiscovery.NoVerifiedMatch) error).reason;
        if (error instanceof UnifiedPlaybackDiscovery.NoPlayableLinks) return "No streams";
        if (error instanceof SocketTimeoutException) return "Connection timed out";
        if (error instanceof UnknownHostException) return "Network unavailable";
        if (error instanceof SSLException) return "Secure connection failed";
        if (error instanceof IOException) return "Network request failed";
        return "Provider request failed";
    }

    @Override public void close() {
        closeAndSnapshot();
    }

    /** Freeze admission and capture the latest accepted snapshot before interrupting workers. */
    public List<ProviderOutcome<T>> closeAndSnapshot() {
        List<ProviderOutcome<T>> frozen;
        synchronized (this) {
            frozen = snapshot();
            if (closed) return frozen;
            closed = true;
            if (discoverySessionTimeout != null) discoverySessionTimeout.cancel(false);
            discoverySessionTimeout = null;
        }
        cancelAllAfterClose();
        if (closeCallback != null) closeCallback.onClosed(this);
        return frozen;
    }

    private void cancelAllAfterClose() {
        List<FutureTask<T>> tasks = new ArrayList<>();
        List<ScheduledFuture<?>> timeouts = new ArrayList<>();
        synchronized (this) {
            for (Entry<T> entry : entries) {
                if (entry.status == ProviderOutcome.Status.LOADING) {
                    entry.status = ProviderOutcome.Status.CANCELLED;
                    entry.message = "Cancelled";
                }
                if (entry.task != null) tasks.add(entry.task);
                if (entry.timeout != null) timeouts.add(entry.timeout);
                entry.task = null;
                entry.timeout = null;
            }
        }
        for (ScheduledFuture<?> timeout : timeouts) timeout.cancel(false);
        for (FutureTask<T> task : tasks) {
            task.cancel(true);
            discardQueuedTask(task);
        }
        emit();
    }

    /** FutureTask.cancel() alone does not unlink a queued task from ThreadPoolExecutor. */
    private void discardQueuedTask(Future<?> task) {
        if (workers instanceof ThreadPoolExecutor && task instanceof Runnable) {
            ((ThreadPoolExecutor) workers).remove((Runnable) task);
        }
    }
}
