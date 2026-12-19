package com.auras.orbit.update;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;

/** Routes installer results to the durable update state and the foreground shell. */
public final class PackageInstallerStatusReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        Intent confirmation = status == PackageInstaller.STATUS_PENDING_USER_ACTION
                ? readConfirmationIntent(intent) : null;
        OrbitUpdateState.installerStatus(context, intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1),
                status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE), confirmation);
    }

    private static Intent readConfirmationIntent(Intent intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class);
        }
        return readLegacyConfirmationIntent(intent);
    }

    @SuppressWarnings("deprecation")
    private static Intent readLegacyConfirmationIntent(Intent intent) {
        return (Intent) intent.getParcelableExtra(Intent.EXTRA_INTENT);
    }
}
