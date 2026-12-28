package android.os;

import java.util.Comparator;
import java.util.PriorityQueue;
import java.util.function.Predicate;

/** Desktop message queue with one actual owner thread per Looper. */
@android.annotation.Implemented
public class Looper {
    private static final ThreadLocal<Looper> LOCAL = new ThreadLocal<>();
    private static final Looper MAIN_LOOPER = createMain();
    private final PriorityQueue<Task> queue = new PriorityQueue<>(
        Comparator.comparingLong((Task task) -> task.when).thenComparingLong(task -> task.sequence));
    private final Thread thread;
    private final MessageQueue publicQueue=new MessageQueue(this);
    private final java.util.ArrayList<MessageQueue.IdleHandler> idleHandlers=new java.util.ArrayList<>();
    private boolean idleDispatched;
    private long sequence;
    private long frontSequence;
    private boolean quitting;
    private boolean safely;
    private boolean looping;
    private record Task(Handler handler, Message message, long when, long sequence) {}

    private Looper(Thread thread) { this.thread = thread; }
    private static Looper createMain() {
        final Looper[] holder = new Looper[1];
        Thread thread = new Thread(() -> {
            Looper looper = holder[0];
            LOCAL.set(looper);
            looper.runQueue();
        }, "orbit-android-main");
        thread.setDaemon(true);
        Looper looper = new Looper(thread);
        holder[0] = looper;
        thread.start();
        return looper;
    }

    public static Looper getMainLooper() { return MAIN_LOOPER; }
    public static Looper myLooper() { return LOCAL.get(); }
    public Thread getThread() { return thread; }
    public MessageQueue getQueue(){return publicQueue;}
    public static MessageQueue myQueue(){
        Looper l=myLooper();
        if(l==null)throw new IllegalStateException("No Looper on this thread");
        return l.publicQueue;
    }
    boolean isIdle(){
        synchronized(queue){Task next=queue.peek();return next==null||next.when>SystemClock.uptimeMillis();}
    }
    void addIdleHandler(MessageQueue.IdleHandler handler){
        synchronized(queue){idleHandlers.add(handler);idleDispatched=false;queue.notifyAll();}
    }
    void removeIdleHandler(MessageQueue.IdleHandler handler){
        synchronized(queue){idleHandlers.remove(handler);}
    }
    public boolean isCurrentThread() { return thread == Thread.currentThread(); }
    public static void prepare() {
        if (LOCAL.get() != null) throw new RuntimeException("Only one Looper may be created per thread");
        LOCAL.set(new Looper(Thread.currentThread()));
    }
    public static void loop() {
        Looper looper = LOCAL.get();
        if (looper == null) throw new RuntimeException("Looper.prepare() was not called");
        looper.runQueue();
    }

    boolean enqueue(Handler handler, Message message, long uptime, boolean front) {
        synchronized (queue) {
            message.markEnqueued(handler, uptime);
            if (quitting) {
                message.recycleUnchecked();
                return false;
            }
            boolean head = front || uptime == 0;
            queue.add(new Task(handler, message, head ? 0 : uptime, head ? --frontSequence : sequence++));
            queue.notifyAll();
            return true;
        }
    }
    void remove(Handler handler, Predicate<Message> predicate) {
        synchronized (queue) {
            queue.removeIf(t -> {
                if (t.handler != handler || !predicate.test(t.message)) return false;
                t.message.recycleUnchecked();
                return true;
            });
            queue.notifyAll();
        }
    }
    boolean has(Handler handler, Predicate<Message> predicate) {
        synchronized (queue) {
            return queue.stream().anyMatch(t -> t.handler == handler && predicate.test(t.message));
        }
    }
    public void quit() { shutdown(false); }
    public void quitSafely() { shutdown(true); }
    private void shutdown(boolean safely) {
        if (this == MAIN_LOOPER) throw new IllegalStateException("The main Looper cannot quit");
        synchronized (queue) {
            if (quitting) return;
            quitting = true;
            this.safely = safely;
            long now = SystemClock.uptimeMillis();
            queue.removeIf(t -> {
                if (safely && t.when <= now) return false;
                t.message.recycleUnchecked();
                return true;
            });
            queue.notifyAll();
        }
    }
    private void runQueue() {
        synchronized (queue) {
            if (looping) throw new IllegalStateException("Looper is already running");
            looping = true;
        }
        try {
            while (true) {
                Task task=null;
                java.util.List<MessageQueue.IdleHandler> idle=null;
                synchronized(queue){
                    while(true){
                        if(quitting&&(!safely||queue.isEmpty()))return;
                        Task next=queue.peek();
                        long remaining=next==null?Long.MAX_VALUE:next.when-SystemClock.uptimeMillis();
                        if(remaining<=0){
                            task=queue.remove();idleDispatched=false;break;
                        }
                        if(!idleDispatched&&!idleHandlers.isEmpty()){
                            idleDispatched=true;idle=new java.util.ArrayList<>(idleHandlers);break;
                        }
                        if(next==null)queue.wait();else queue.wait(remaining);
                    }
                }
                if(idle!=null){
                    for(var handler:idle){
                        boolean retain=false;
                        try{retain=handler.queueIdle();}
                        catch(RuntimeException failure){thread.getUncaughtExceptionHandler().uncaughtException(thread,failure);}
                        if(!retain)removeIdleHandler(handler);
                    }
                    continue;
                }
                try { task.handler.dispatchMessage(task.message); }
                catch (RuntimeException failure) {
                    // Preserve existing desktop callback failure reporting.
                    thread.getUncaughtExceptionHandler().uncaughtException(thread, failure);
                } finally { task.message.recycleUnchecked(); }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            synchronized (queue) {
                quitting = true;
                for (Task task : queue) task.message.recycleUnchecked();
                queue.clear();idleHandlers.clear();
                queue.notifyAll();
            }
        }
    }
}
