package cn.qiyun.home;

import android.app.job.*;
import android.content.*;
import android.util.SparseArray;

// Job 7 wakes the scanner; 8 and 9 are persisted one-shot drains. Manual
// selections never acquire permission to scan an entire backup tree.
public final class Periodic extends JobService {

    static final int AUTO = 7, FILES = 8, FOLDERS = 9;
    final SparseArray<Backup> jobs = new SparseArray<>();

    static JobScheduler scheduler(Context context) {
        return context.getSystemService(JobScheduler.class);
    }

    static JobInfo.Builder job(Context ctx, int id) {
        return new JobInfo.Builder(id, new ComponentName(ctx, Periodic.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
            .setRequiresCharging(Client.prefs(ctx).getBoolean("charging", false))
            .setPersisted(true);
    }

    static boolean schedule(Context ctx, boolean on) {
        if (!on) {
            scheduler(ctx).cancel(AUTO);
            return true;
        }
        return submit(ctx, job(ctx, AUTO).setPeriodic(6 * 60 * 60 * 1000L).build());
    }

    static boolean submit(Context ctx, JobInfo info) {
        try {
            return scheduler(ctx).schedule(info) == JobScheduler.RESULT_SUCCESS;
        } catch (IllegalStateException | IllegalArgumentException e) {
            return false;
        }
    }

    static boolean pending(Context ctx, boolean folders) {
        return (
            (folders && Client.prefs(ctx).getBoolean("scanPending", false)) ||
            BackupQueue.get(ctx).pending(folders)
        );
    }

    static boolean retry(Context ctx, boolean folders, long delay) {
        if (Client.prefs(ctx).getBoolean("queuePaused", false)) return true;
        int id = folders ? FOLDERS : FILES;
        boolean ok = submit(
            ctx,
            job(ctx, id)
                .setMinimumLatency(delay)
                .setBackoffCriteria(30000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .build()
        );
        if (!ok) Client.prefs(ctx)
            .edit()
            .putString("result", Lang.t("系统未能调度后台任务，请在备份队列重试"))
            .apply();
        return ok;
    }

    static void arm(Context ctx, boolean folders) {
        retry(ctx, folders, 60000);
    }

    static void reconcile(Context ctx, boolean folders) {
        if (pending(ctx, folders)) arm(ctx, folders);
        else scheduler(ctx).cancel(folders ? FOLDERS : FILES);
    }

    static void recover(Context ctx) {
        SharedPreferences p = Client.prefs(ctx);
        if (!p.contains("secret") || p.getBoolean("queuePaused", false) || Backup.active.get()) return;
        if (p.getBoolean("auto", false)) {
            if (scheduler(ctx).getPendingJob(AUTO) == null) schedule(ctx, true);
            if (System.currentTimeMillis() - p.getLong("lastScan", 0L) > 15 * 60000L && !pending(ctx, true)) {
                p.edit().putBoolean("scanPending", true).apply();
            }
        }
        for (boolean folders : new boolean[] { false, true }) {
            int id = folders ? FOLDERS : FILES;
            if (pending(ctx, folders) && scheduler(ctx).getPendingJob(id) == null) retry(ctx, folders, 0);
        }
    }

    static void cancel(Context ctx) {
        for (int id : new int[] { AUTO, FILES, FOLDERS }) scheduler(ctx).cancel(id);
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        int id = params.getJobId();
        SharedPreferences p = Client.prefs(this);
        if (!p.contains("secret") || p.getBoolean("queuePaused", false)) return false;
        if (id == AUTO) {
            if (p.getBoolean("auto", false) && !Backup.active.get() && !pending(this, true)) {
                p.edit().putBoolean("scanPending", true).apply();
                retry(this, true, 0);
            }
            return false;
        }
        boolean folders = id == FOLDERS;
        if (!pending(this, folders)) return false;
        if (!Backup.active.compareAndSet(false, true)) {
            getMainExecutorCompat(() -> jobFinished(params, true));
            return true;
        }
        Backup task = new Backup(getApplicationContext());
        jobs.put(id, task);
        new Thread(
            () -> {
                boolean again = task.execute(folders, false, true);
                getMainExecutorCompat(() -> {
                    if (jobs.get(id) == task) {
                        jobs.remove(id);
                        jobFinished(params, again);
                    }
                });
            },
            "qiyun-background"
        ).start();
        return true;
    }

    private void getMainExecutorCompat(Runnable fn) {
        new android.os.Handler(getMainLooper()).post(fn);
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        int id = params.getJobId();
        Backup task = jobs.get(id);
        if (task != null) task.stopped = true;
        jobs.remove(id);
        return id != AUTO && !Client.prefs(this).getBoolean("queuePaused", false);
    }
}
