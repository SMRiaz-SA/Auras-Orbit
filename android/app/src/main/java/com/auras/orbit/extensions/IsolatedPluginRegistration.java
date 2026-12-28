package com.auras.orbit.extensions;

import android.app.Application;
import android.os.Build;
import java.util.ArrayList;
import java.util.List;
import com.lagradost.cloudstream3.MainAPI;
import com.lagradost.cloudstream3.plugins.BasePlugin;

/** Registration capture belongs only to the one-shot isolated process. */
public final class IsolatedPluginRegistration {
    static final int MAX_PROVIDERS = 16;
    static final String PROCESS_SUFFIX = ":orbit_plugin_isolated";
    private static final ThreadLocal<IsolatedPluginRegistration> ACTIVE = new ThreadLocal<>();
    private final BasePlugin owner;
    private final ArrayList<MainAPI> providers = new ArrayList<>();
    private boolean unsupported;

    private IsolatedPluginRegistration(BasePlugin owner) { this.owner = owner; }

    public static boolean isWorkerProcess(String packageName) {
        if (Build.VERSION.SDK_INT < 28) return false;
        String name = Application.getProcessName();
        return name != null && (name.equals(packageName + PROCESS_SUFFIX)
                || name.startsWith(packageName + PROCESS_SUFFIX + ":"));
    }

    static IsolatedPluginRegistration begin(BasePlugin owner) {
        if (ACTIVE.get() != null) throw new IllegalStateException("Nested isolated registration");
        IsolatedPluginRegistration capture = new IsolatedPluginRegistration(owner);
        ACTIVE.set(capture);
        return capture;
    }

    static void end() { ACTIVE.remove(); }

    static boolean captureProvider(BasePlugin owner, MainAPI provider) {
        IsolatedPluginRegistration capture = ACTIVE.get();
        if (capture == null) return false;
        if (capture.owner != owner || provider == null) throw new SecurityException("Invalid registration owner");
        for (MainAPI previous : capture.providers) if (previous == provider) return true;
        if (capture.providers.size() >= MAX_PROVIDERS) {
            capture.unsupported = true;
            throw new IllegalStateException("Provider registration limit");
        }
        capture.providers.add(provider);
        return true;
    }

    static boolean rejectUnsupported(BasePlugin owner) {
        IsolatedPluginRegistration capture = ACTIVE.get();
        if (capture == null) return false;
        if (capture.owner != owner) throw new SecurityException("Invalid registration owner");
        capture.unsupported = true;
        throw new UnsupportedOperationException("Extractor/action registration is not provisioned in isolated qualification");
    }

    List<MainAPI> providers() {
        if (unsupported) throw new UnsupportedOperationException("Unsupported isolated registration");
        if (providers.size() > MAX_PROVIDERS) throw new IllegalStateException("Provider registration limit");
        return new ArrayList<>(providers);
    }
}
