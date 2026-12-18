package com.auras.orbit.providers;

import java.util.*;
import java.util.concurrent.*;

/** Small process-local positive reference cache with shared, bounded discovery. */
final class VerifiedPlaybackReferenceCache {
    private static final long TTL_NANOS = 60_000_000_000L;
    private static final int MAX_ENTRIES = 16;
    private static final int MAX_FLIGHTS = 16;
    private static final ThreadPoolExecutor DISCOVERY = new ThreadPoolExecutor(4, 4, 0L,
            TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(MAX_FLIGHTS), runnable -> {
                Thread thread = new Thread(runnable, "playback-reference-discovery");
                thread.setDaemon(true);
                return thread;
            });

    private static final class Key {
        final MediaProvider owner;
        final String profile;
        final List<Object> evidence;
        Key(MediaProvider owner, String profile, List<Object> evidence) {
            this.owner = owner;
            this.profile = profile;
            this.evidence = new ArrayList<>(evidence);
        }
        @Override public boolean equals(Object other) {
            if (!(other instanceof Key)) return false;
            Key key = (Key) other;
            return owner == key.owner && profile.equals(key.profile) && evidence.equals(key.evidence);
        }
        @Override public int hashCode() {
            return 31 * (31 * System.identityHashCode(owner) + profile.hashCode()) + evidence.hashCode();
        }
    }

    private static final class Entry {
        final ResolvedProviderTarget target;
        final long created = System.nanoTime();
        Entry(ResolvedProviderTarget target) { this.target = target; }
    }

    interface Admission {
        ResolvedProviderTarget invoke(MediaProvider owner, Callable<ResolvedProviderTarget> operation) throws Exception;
    }
    private final Admission admission;

    VerifiedPlaybackReferenceCache(Admission admission) {
        this.admission = Objects.requireNonNull(admission);
    }

    VerifiedPlaybackReferenceCache() {
        this((owner, operation) -> operation.call());
    }

    private final Map<Key, Entry> entries = new LinkedHashMap<>();
    private final Map<Key, Flight> flights = new HashMap<>();
    private long generation;

    private final class Flight extends FutureTask<ResolvedProviderTarget> {
        final Key key;
        final Object token;
        final long epoch;
        int waiters;
        boolean executing;
        Flight(Key key, PlaybackTargetIdentity identity, long epoch, Object token) {
            super(() -> VerifiedPlaybackReferenceCache.this.discover(key, identity, epoch, token));
            this.token = token;
            this.epoch = epoch;
            this.key = key;
        }
        @Override public void run() {
            synchronized (VerifiedPlaybackReferenceCache.this) { executing = true; }
            try { super.run(); }
            finally {
                synchronized (VerifiedPlaybackReferenceCache.this) {
                    executing = false;
                    publishCompletion();
                }
            }
        }
        @Override protected void done() { publishCompletion(); }

        void publishCompletion() {
            synchronized (VerifiedPlaybackReferenceCache.this) {
                if (flights.get(key) != this) return;
                // Cancellation marks FutureTask done before a non-cooperative provider exits.
                // Keep that exact key reserved until the runner has actually returned.
                if (isCancelled() && executing) return;
                try {
                    // Publish only a successfully completed, still-current flight. Cancellation
                    // between resolution and FutureTask completion must never seed the cache.
                    if (!isCancelled() && epoch == generation) {
                        ResolvedProviderTarget resolved = get();
                        if (resolved != null && resolved.reusableReference && resolved.isCurrent()) {
                            entries.remove(key);
                            while (entries.size() >= MAX_ENTRIES)
                                entries.remove(entries.keySet().iterator().next());
                            entries.put(key, new Entry(resolved));
                        }
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException | CancellationException failed) {
                    // The waiting caller observes the terminal failure; there is no cache entry.
                } finally {
                    flights.remove(key);
                }
            }
        }
    }

    private ResolvedProviderTarget discover(Key key, PlaybackTargetIdentity identity, long epoch, Object token) throws Exception {
        ResolvedProviderTarget resolved = admission.invoke(key.owner,
                () -> UnifiedPlaybackDiscovery.resolveAlternativeWithDiagnostics(key.owner, key.profile, identity));
        if (resolved != null) {
            UnifiedPlaybackDiscovery.requireCurrent(key.owner, key.profile);
            synchronized (this) {
                Flight flight = flights.get(key);
                if (epoch != generation || flight == null || flight.token != token || flight.isCancelled()
                        || !resolved.isCurrent() || Thread.currentThread().isInterrupted())
                    throw new CancellationException("Playback reference invalidated during discovery");
                // Cache admission is deferred until the FutureTask has completed successfully.
            }
        }
        return resolved;
    }

    synchronized void clear() {
        generation++;
        entries.clear();
        List<Flight> pending = new ArrayList<>(flights.values());
        for (Flight flight : pending) flight.cancel(true);
        DISCOVERY.purge();
    }

    ResolvedProviderTarget resolve(MediaProvider owner, String profile, PlaybackTargetIdentity identity) throws Exception {
        UnifiedPlaybackDiscovery.requireCurrent(owner, profile);
        Key key = new Key(owner, profile, identity.referenceKey());
        Flight flight;
        synchronized (this) {
            long now = System.nanoTime();
            Iterator<Entry> iterator = entries.values().iterator();
            while (iterator.hasNext()) {
                Entry existing = iterator.next();
                if (now - existing.created >= TTL_NANOS || !existing.target.isCurrent()) iterator.remove();
            }
            Entry entry = entries.get(key);
            if (entry != null && entry.target.isCurrent()) return entry.target;
            flight = flights.get(key);
            if (flight != null && flight.isCancelled())
                throw new CancellationException("Prior playback reference is still retiring");
            if (flight == null) {
                if (flights.size() >= MAX_FLIGHTS) throw new RejectedExecutionException("Playback discovery capacity reached");
                flight = new Flight(key, identity, generation, new Object());
                flights.put(key, flight);
                try { DISCOVERY.execute(flight); }
                catch (RejectedExecutionException rejected) {
                    flights.remove(key);
                    flight.cancel(false);
                    throw rejected;
                }
            }
            flight.waiters++;
        }
        try {
            ResolvedProviderTarget result = flight.get();
            UnifiedPlaybackDiscovery.requireCurrent(owner, profile);
            synchronized (this) {
                if (flight.isCancelled() || flight.epoch != generation || (result != null && !result.isCurrent()))
                    throw new CancellationException("Playback reference invalidated during discovery");
                // get() can return before done() executes. Finish publication/removal here too,
                // so a later request cannot join an already returned non-reusable flight.
                flight.publishCompletion();
            }
            return result;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw interrupted;
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw new IllegalStateException(cause);
        } finally {
            synchronized (this) {
                if (--flight.waiters == 0 && !flight.isDone()) {
                    flight.cancel(true);
                    DISCOVERY.purge();
                }
            }
        }
    }
}
