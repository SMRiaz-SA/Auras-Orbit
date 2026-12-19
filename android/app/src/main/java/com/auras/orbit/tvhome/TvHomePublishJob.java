package com.auras.orbit.tvhome;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.util.Log;

/** Durable catch-up for the immediate, coalesced TV Home publisher. */
public final class TvHomePublishJob extends JobService {
    static final int JOB_ID = 0x4f545648;

    static void schedule(Context c) {
        try {
            JobScheduler scheduler = c.getSystemService(JobScheduler.class);
            if (scheduler == null || scheduler.getPendingJob(JOB_ID) != null) return;
            JobInfo job = new JobInfo.Builder(JOB_ID, new ComponentName(c, TvHomePublishJob.class))
                    .setMinimumLatency(10_000L)
                    .setPersisted(true)
                    .build();
            if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS)
                Log.w("OrbitTvHome", "stage=schedule result=rejected");
        } catch (RuntimeException failure) {
            Log.w("OrbitTvHome", "stage=schedule error=" + failure.getClass().getSimpleName());
        }
    }

    @Override public boolean onStartJob(JobParameters params) {
        TvHomeIntegration.reconcileFromJob(this, complete -> jobFinished(params, !complete));
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        // The foreground publisher and boot receiver also reconcile. Allow the
        // system to retry a stopped job with its normal backoff.
        return true;
    }
}
