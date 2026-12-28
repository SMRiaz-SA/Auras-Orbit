package android.content.pm;

import android.content.Intent;
import java.util.Map;
import java.util.Objects;

@android.annotation.Implemented
public class PackageManager {
    public static final String FEATURE_LEANBACK = "android.software.leanback";
    public static final String FEATURE_LEANBACK_ONLY = "android.software.leanback_only";
    public static final String FEATURE_TELEVISION = "android.hardware.type.television";

    // Desktop does not advertise Android system features that are not fully
    // implemented. This is capability reporting, not an access restriction.
    // Future verified Android features can be advertised here with their versions.
    private static final Map<String, Integer> SYSTEM_FEATURES = Map.of();

    public Intent getLaunchIntentForPackage(String packageName) {
        return null;
    }

    public boolean hasSystemFeature(String featureName) {
        return SYSTEM_FEATURES.containsKey(Objects.requireNonNull(featureName));
    }

    public boolean hasSystemFeature(String featureName, int version) {
        Integer supported = SYSTEM_FEATURES.get(Objects.requireNonNull(featureName));
        return supported != null && supported >= version;
    }
}
