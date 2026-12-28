package com.auras.orbit.performance;
import android.content.Context;
import android.os.Process;
import androidx.test.platform.app.InstrumentationRegistry;
import static org.junit.Assert.*;
public final class QualificationGuard {
    private QualificationGuard() {}
    public static void requireDisposableUser(Context context) {
        assertEquals("com.auras.orbit", context.getPackageName());
        int user = Process.myUserHandle().hashCode();
        assertTrue("Primary Android user forbidden", user > 0);
        assertEquals("Explicit disposable Android user ID required", Integer.toString(user),
                InstrumentationRegistry.getArguments().getString("disposableUserId", ""));
    }
}
