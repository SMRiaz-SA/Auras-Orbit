package android.os;

import java.util.Objects;

/** Public Android queue operations backed by the actual Looper queue. */
@android.annotation.Implemented
public final class MessageQueue {
    private final Looper owner;
    MessageQueue(Looper owner){this.owner=owner;}
    @FunctionalInterface public interface IdleHandler {boolean queueIdle();}
    public void addIdleHandler(IdleHandler handler){owner.addIdleHandler(Objects.requireNonNull(handler));}
    public void removeIdleHandler(IdleHandler handler){owner.removeIdleHandler(handler);}
    public boolean isIdle(){return owner.isIdle();}
}
