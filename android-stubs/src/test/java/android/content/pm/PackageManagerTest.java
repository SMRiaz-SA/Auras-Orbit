package android.content.pm;

import android.os.Build;
import org.junit.Test;
import static org.junit.Assert.*;

public class PackageManagerTest {
    @Test public void desktopDoesNotClaimUnavailableAndroidSystemFeatures() {
        PackageManager manager = new PackageManager();
        assertFalse(manager.hasSystemFeature(PackageManager.FEATURE_LEANBACK));
        assertFalse(manager.hasSystemFeature(PackageManager.FEATURE_LEANBACK_ONLY));
        assertFalse(manager.hasSystemFeature(PackageManager.FEATURE_TELEVISION));
        assertFalse(manager.hasSystemFeature("android.hardware.camera"));
        assertFalse(manager.hasSystemFeature("unknown.fixture.feature", 0));
    }

    @Test public void fingerprintUsesExistingCompatibilityBuildFields() {
        assertEquals(Build.BRAND + "/" + Build.PRODUCT + "/" + Build.DEVICE + ":" +
                Build.VERSION.RELEASE + "/" + Build.ID + "/" + Build.DISPLAY + ":" +
                Build.TYPE + "/" + Build.TAGS, Build.FINGERPRINT);
    }
}
