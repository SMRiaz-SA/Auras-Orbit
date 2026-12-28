package com.auras.orbit.tvhome;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
public final class TvHomeDismissalReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if(intent==null) return;
        String action=intent.getAction();
        boolean watch="android.media.tv.action.WATCH_NEXT_PROGRAM_BROWSABLE_DISABLED".equals(action);
        if(!watch && !"android.media.tv.action.PREVIEW_PROGRAM_BROWSABLE_DISABLED".equals(action)) return;
        long id=intent.getLongExtra(watch?"android.media.tv.extra.WATCH_NEXT_PROGRAM_ID":"android.media.tv.extra.PREVIEW_PROGRAM_ID",-1);
        if(id<0) return;
        // If Android supplies sender identity, require the TV provider's privileged
        // permission or the platform UID. Older launchers may not supply identity;
        // the publisher independently checks ownership and provider-controlled browsable state.
        if(android.os.Build.VERSION.SDK_INT>=34){
            int uid=getSentFromUid();
            if(uid>=0 && uid!=android.os.Process.SYSTEM_UID
                    && context.checkPermission("com.android.providers.tv.permission.ACCESS_ALL_EPG_DATA",-1,uid)
                        !=android.content.pm.PackageManager.PERMISSION_GRANTED) return;
        }
        PendingResult result=goAsync();
        TvHomeIntegration.dismissedByLauncher(context,watch,id,result::finish);
    }
}
