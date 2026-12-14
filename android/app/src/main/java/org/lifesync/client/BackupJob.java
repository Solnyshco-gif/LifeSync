package org.lifesync.client;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.os.PersistableBundle;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

public final class BackupJob extends JobService {
    static final int PERIODIC = 110, MANUAL = 111;
    private static final Object RUN_LOCK = new Object();
    private final Map<JobParameters, AtomicBoolean> tasks = new HashMap<>();

    static void schedule(Context c, boolean automatic) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (!automatic) { js.cancel(PERIODIC); return; }
        if (js.getPendingJob(PERIODIC) != null) return;
        JobInfo j = new JobInfo.Builder(PERIODIC, new ComponentName(c,BackupJob.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
            .setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
            .setPeriodic(60 * 60 * 1000L).setPersisted(true).build();
        if (js.schedule(j) != JobScheduler.RESULT_SUCCESS) throw new IllegalStateException("Could not schedule automatic backup.");
    }

    static void now(Context c, boolean folder) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        JobInfo prior = js.getPendingJob(MANUAL);
        PersistableBundle extras = new PersistableBundle();
        extras.putBoolean("folder", folder || (prior != null && prior.getExtras().getBoolean("folder")));
        JobInfo j = new JobInfo.Builder(MANUAL,new ComponentName(c,BackupJob.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).setExtras(extras)
            .setRequiresStorageNotLow(true).setPersisted(true)
            .setBackoffCriteria(60_000,JobInfo.BACKOFF_POLICY_EXPONENTIAL).build();
        if (js.schedule(j) != JobScheduler.RESULT_SUCCESS) throw new IllegalStateException("Could not queue backup.");
    }

    @Override public boolean onStartJob(JobParameters params) {
        AtomicBoolean stopped = new AtomicBoolean(false);
        tasks.put(params,stopped);
        new Thread(()->{
            boolean retry = false;
            synchronized(RUN_LOCK) {
                if (!stopped.get()) {
                    Settings s = new Settings(this);
                    try {
                        boolean periodic = params.getJobId() == PERIODIC;
                        if (!periodic || s.automatic()) {
                            s.status("Backing up…");
                            new BackupEngine(this,stopped::get).run(periodic || params.getExtras().getBoolean("folder"));
                            retry = !periodic && !s.queue().isEmpty();
                        }
                    } catch (Exception e) {
                        if (!stopped.get()) {
                            s.status("Backup paused: "+(e instanceof SecurityException ? "Folder permission revoked" : "Check server, key and folder access."));
                            retry = false; // User can retry with corrected credentials; periodic job resumes later.
                        }
                    }
                }
            }
            final boolean reschedule = retry;
            new android.os.Handler(getMainLooper()).post(()->{
                if (tasks.remove(params) != null && !stopped.get()) jobFinished(params,reschedule);
            });
        },"LifeSync-backup").start();
        return true;
    }
    @Override public boolean onStopJob(JobParameters params) {
        AtomicBoolean stopped = tasks.remove(params);
        if (stopped != null) stopped.set(true);
        return true;
    }
}
