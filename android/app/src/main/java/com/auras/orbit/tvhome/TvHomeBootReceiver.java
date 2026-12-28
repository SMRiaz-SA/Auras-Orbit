package com.auras.orbit.tvhome;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Disabled by default; only an opted-in launcher projection enables boot restoration. */
public final class TvHomeBootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context,Intent intent){
        if(intent==null || !(Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())))return;
        PendingResult result=goAsync();
        TvHomeIntegration.reconcileAfterBoot(context,result::finish);
    }
}