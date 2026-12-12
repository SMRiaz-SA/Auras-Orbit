package android.os;

import java.util.Objects;

@android.annotation.Implemented
public class Handler {
    private final Looper looper;
    private final Callback callback;
    private final boolean asynchronous;

    /** Preserve the existing desktop default for unprepared JVM callers. */
    public Handler() { this(Looper.myLooper() == null ? Looper.getMainLooper() : Looper.myLooper(), null); }
    public Handler(Looper looper) { this(looper, null); }
    public Handler(Looper looper, Callback callback) {this(looper,callback,false);}
    public Handler(Looper looper,Callback callback,boolean async){
        this.looper=Objects.requireNonNull(looper);
        this.callback=callback;this.asynchronous=async;
    }
    public static Handler createAsync(Looper looper){return new Handler(looper,null,true);}
    public static Handler createAsync(Looper looper,Callback callback){return new Handler(looper,callback,true);}
    public Handler(Callback callback) {
        this(Looper.myLooper() == null ? Looper.getMainLooper() : Looper.myLooper(), callback);
    }

    public Looper getLooper() { return looper; }
    public boolean post(Runnable r) { return postDelayed(r, 0); }
    public boolean postDelayed(Runnable r, long delayMillis) { return postDelayed(r, null, delayMillis); }
    public boolean postDelayed(Runnable r, Object token, long delayMillis) {
        Message m = Message.obtain(this, Objects.requireNonNull(r)); m.obj = token;
        return sendMessageDelayed(m, delayMillis);
    }
    public boolean postAtTime(Runnable r, long uptimeMillis) { return postAtTime(r, null, uptimeMillis); }
    public boolean postAtTime(Runnable r, Object token, long uptimeMillis) {
        Message m = Message.obtain(this, Objects.requireNonNull(r)); m.obj = token;
        return sendMessageAtTime(m, uptimeMillis);
    }
    public boolean postAtFrontOfQueue(Runnable r) {
        return sendMessageAtFrontOfQueue(Message.obtain(this, Objects.requireNonNull(r)));
    }
    public void removeCallbacks(Runnable r) { removeCallbacks(r, null); }
    public void removeCallbacks(Runnable r, Object token) {
        Objects.requireNonNull(r);
        looper.remove(this, m -> m.getCallback() == r && (token == null || m.obj == token));
    }
    public void removeCallbacksAndMessages(Object token) {
        looper.remove(this, m -> token == null || m.obj == token);
    }
    public boolean hasCallbacks(Runnable r) {
        Objects.requireNonNull(r);
        return looper.has(this, m -> m.getCallback() == r);
    }
    public void removeMessages(int what) { removeMessages(what, null); }
    public void removeMessages(int what, Object object) {
        looper.remove(this, m -> m.what == what && (object == null || m.obj == object));
    }
    public boolean hasMessages(int what) { return hasMessages(what, null); }
    public boolean hasMessages(int what, Object object) {
        return looper.has(this, m -> m.what == what && (object == null || m.obj == object));
    }

    public Message obtainMessage() { return Message.obtain(this); }
    public Message obtainMessage(int what) { return Message.obtain(this, what); }
    public Message obtainMessage(int what, Object obj) { return Message.obtain(this, what, obj); }
    public Message obtainMessage(int what, int arg1, int arg2) { return Message.obtain(this, what, arg1, arg2); }
    public Message obtainMessage(int what, int arg1, int arg2, Object obj) {
        return Message.obtain(this, what, arg1, arg2, obj);
    }
    public void dispatchMessage(Message msg) {
        if (msg.getCallback() != null) msg.getCallback().run();
        else if (callback == null || !callback.handleMessage(msg)) handleMessage(msg);
    }
    public void handleMessage(Message msg) {}
    public boolean sendMessage(Message msg) { return sendMessageDelayed(msg, 0); }
    public boolean sendMessageDelayed(Message msg, long delayMillis) {
        long now = Math.max(1, SystemClock.uptimeMillis());
        long delay = Math.max(0, delayMillis);
        return sendMessageAtTime(msg, delay > Long.MAX_VALUE - now ? Long.MAX_VALUE : now + delay);
    }
    public boolean sendMessageAtTime(Message msg, long uptimeMillis) {
        Objects.requireNonNull(msg);
        if(asynchronous)msg.setAsynchronous(true);
        return looper.enqueue(this,msg,Math.max(0,uptimeMillis),false);
    }
    public boolean sendMessageAtFrontOfQueue(Message msg) {
        Objects.requireNonNull(msg);
        if(asynchronous)msg.setAsynchronous(true);
        return looper.enqueue(this,msg,0,true);
    }
    public boolean sendEmptyMessage(int what) { return sendMessage(obtainMessage(what)); }
    public boolean sendEmptyMessageDelayed(int what, long delayMillis) {
        return sendMessageDelayed(obtainMessage(what), delayMillis);
    }
    public boolean sendEmptyMessageAtTime(int what, long uptimeMillis) {
        return sendMessageAtTime(obtainMessage(what), uptimeMillis);
    }
    public interface Callback { boolean handleMessage(Message msg); }
}
