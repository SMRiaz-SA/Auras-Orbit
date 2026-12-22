package android.content;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import java.io.File;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@android.annotation.Implemented
public class Context {
    public static final int MODE_PRIVATE = 0;
    public static final String WINDOW_SERVICE = "window";

    private static final String DEFAULT_PACKAGE_NAME = "com.lagradost.cloudstream3.desktop";

    private final File baseDir;
    private final File filesDir;
    private final File cacheDir;
    private final Resources resources = new Resources();
    private final PackageManager packageManager = new PackageManager();
    private final ApplicationInfo applicationInfo = new ApplicationInfo();
    private final android.view.WindowManager windowManager = new android.view.DesktopWindowManager();
    private final Map<String, SharedPreferences> preferences = new ConcurrentHashMap<>();

    public Context() {
        this(getDefaultBaseDir());
    }

    public Context(File baseDir) {
        this.baseDir = baseDir;
        this.applicationInfo.dataDir = baseDir.getAbsolutePath();
        if (!this.baseDir.exists()) {
            this.baseDir.mkdirs();
        }
        this.filesDir = new File(this.baseDir, "files");
        if (!this.filesDir.exists()) {
            this.filesDir.mkdirs();
        }
        this.cacheDir = new File(this.baseDir, "cache");
        if (!this.cacheDir.exists()) {
            this.cacheDir.mkdirs();
        }
    }

    public Context getApplicationContext() {
        return this;
    }

    public File getFilesDir() {
        return filesDir;
    }

    public File getCacheDir() {
        return cacheDir;
    }

    public File getDir(String name, int mode) {
        File dir = new File(baseDir, name);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    public SharedPreferences getSharedPreferences(String name, int mode) {
        return preferences.computeIfAbsent(name, key -> new DesktopSharedPreferences(name));
    }

    public Resources getResources() {
        return resources;
    }

    public PackageManager getPackageManager() {
        return packageManager;
    }

    public ApplicationInfo getApplicationInfo() {
        applicationInfo.packageName = getPackageName();
        return applicationInfo;
    }

    public String getPackageName() {
        return DEFAULT_PACKAGE_NAME;
    }

    public Object getSystemService(String name) {
        if ("activity".equals(name)) {
            return new android.app.ActivityManager();
        }
        if (WINDOW_SERVICE.equals(name)) {
            return windowManager;
        }
        return null;
    }

    public void startActivity(Intent intent) {
        if (intent != null && intent.getData() != null) {
            try {
                if (java.awt.Desktop.isDesktopSupported()) {
                    java.awt.Desktop desktop = java.awt.Desktop.getDesktop();
                    if (desktop.isSupported(java.awt.Desktop.Action.BROWSE)) {
                        desktop.browse(new java.net.URI(intent.getData().toString()));
                    }
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static File getDefaultBaseDir() {
        return com.lagradost.common.platform.PlatformPaths.INSTANCE.getAppDataDir();
    }
}
