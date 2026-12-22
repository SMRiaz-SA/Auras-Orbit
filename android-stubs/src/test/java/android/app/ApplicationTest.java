package android.app;

import android.os.Bundle;
import org.junit.Test;
import static org.junit.Assert.*;

public class ApplicationTest {
    @Test public void lifecycleCallbacksHaveAndroidInterfaceDescriptor() throws Exception {
        Class<?> callbacks = Class.forName("android.app.Application$ActivityLifecycleCallbacks");
        assertTrue(callbacks.isInterface());
        assertNotNull(callbacks.getMethod("onActivityCreated", Activity.class, Bundle.class));
        assertNotNull(callbacks.getMethod("onActivitySaveInstanceState", Activity.class, Bundle.class));
        for (String name : new String[]{"onActivityStarted", "onActivityResumed", "onActivityPaused",
                "onActivityStopped", "onActivityDestroyed"}) {
            assertNotNull(callbacks.getMethod(name, Activity.class));
        }
        assertTrue(callbacks.getMethod("onActivityPostCreated", Activity.class, Bundle.class).isDefault());
    }
}
