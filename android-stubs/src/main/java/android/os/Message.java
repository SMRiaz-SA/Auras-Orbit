package android.os;

@android.annotation.Implemented
public final class Message {
    public int what;
    public int arg1;
    public int arg2;
    public Object obj;

    private Handler target;
    private Runnable callback;
    private Bundle data;
    private long when;
    private boolean inUse;
    private boolean asynchronous;

    public Message() {}
    public static Message obtain() { return new Message(); }
    public static Message obtain(Message source) {
        Message result = obtain(source.target, source.what, source.arg1, source.arg2, source.obj);
        result.callback = source.callback;
        result.asynchronous=source.asynchronous;
        result.data = source.data == null ? null : new Bundle(source.data);
        return result;
    }
    public static Message obtain(Handler target) {
        Message result = obtain();
        result.target = target;
        return result;
    }
    public static Message obtain(Handler target, Runnable callback) {
        Message result = obtain(target);
        result.callback = callback;
        return result;
    }
    public static Message obtain(Handler target, int what) {
        return obtain(target, what, 0, 0, null);
    }
    public static Message obtain(Handler target, int what, Object obj) {
        return obtain(target, what, 0, 0, obj);
    }
    public static Message obtain(Handler target, int what, int arg1, int arg2) {
        return obtain(target, what, arg1, arg2, null);
    }
    public static Message obtain(Handler target, int what, int arg1, int arg2, Object obj) {
        Message result = obtain(target);
        result.what = what;
        result.arg1 = arg1;
        result.arg2 = arg2;
        result.obj = obj;
        return result;
    }
    public void copyFrom(Message source){
        what=source.what;arg1=source.arg1;arg2=source.arg2;obj=source.obj;
        data=source.data==null?null:new Bundle(source.data);
        asynchronous=source.asynchronous;
    }
    public boolean isAsynchronous(){return asynchronous;}
    public void setAsynchronous(boolean value){asynchronous=value;}
    public Handler getTarget() { return target; }
    public void setTarget(Handler target) { this.target = target; }
    public Runnable getCallback() { return callback; }
    public long getWhen() { return when; }
    public Bundle getData() {
        if (data == null) data = new Bundle();
        return data;
    }
    public Bundle peekData() { return data; }
    public void setData(Bundle data) { this.data = data; }
    public void sendToTarget() { target.sendMessage(this); }

    synchronized void markEnqueued(Handler handler, long uptime) {
        if (inUse) throw new IllegalStateException("Message is already in use");
        inUse = true;
        target = handler;
        when = uptime;
    }
    public synchronized void recycle() {
        if (inUse) throw new IllegalStateException("Message is already in use");
        recycleUnchecked();
    }
    synchronized void recycleUnchecked() {
        inUse = true;
        target = null;
        callback = null;
        obj = null;
        data = null;
        what = arg1 = arg2 = 0;
        when = 0;
        asynchronous=false;
    }
}
