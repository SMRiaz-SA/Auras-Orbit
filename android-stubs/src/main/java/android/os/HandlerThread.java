package android.os;

/** A dedicated JVM Looper thread, with Android-compatible start/quit ownership. */
@android.annotation.Implemented
public class HandlerThread extends Thread {
    private Looper looper;
    private volatile int tid=-1;
    public HandlerThread(String name){this(name,0);}
    public HandlerThread(String name,int priority){
        super(name);
        // Android's Linux nice value has no exact Java/Windows equivalent.
        // Preserve scheduling at the platform default rather than misapply it.
    }
    @Override public void run(){
        Looper.prepare();
        synchronized(this){
            looper=Looper.myLooper();
            tid=(int)Thread.currentThread().threadId();
            notifyAll();
        }
        try{onLooperPrepared();Looper.loop();}
        finally{
            looper.quit();
            synchronized(this){tid=-1;notifyAll();}
        }
    }
    protected void onLooperPrepared(){}
    public Looper getLooper(){
        boolean interrupted=false;
        try{
            synchronized(this){
                while(isAlive()&&looper==null){
                    try{wait();}catch(InterruptedException e){interrupted=true;}
                }
                return isAlive()?looper:null;
            }
        }finally{if(interrupted)Thread.currentThread().interrupt();}
    }
    public boolean quit(){Looper l=getLooper();if(l==null)return false;l.quit();return true;}
    public boolean quitSafely(){Looper l=getLooper();if(l==null)return false;l.quitSafely();return true;}
    /** JVM thread identity, not a Linux kernel thread identifier. */
    public int getThreadId(){return tid;}
}
