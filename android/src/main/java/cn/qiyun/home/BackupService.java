package cn.qiyun.home;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.*;
import java.util.*;

// Only started from a visible Activity. The DB and Periodic own recovery after
// process death. Never send the selection through Binder or retain a screen.
public final class BackupService extends Service {

    private static final String CHANNEL = "backup";
    static final String SHOW_QUEUE = "cn.qiyun.home.SHOW_BACKUP_QUEUE";
    private static final int NOTICE = 708;
    private static Request waiting; // main thread only, until onStartCommand
    private static int sequence;
    private Request running;
    private final Handler main = new Handler(Looper.getMainLooper());
    private PowerManager.WakeLock cpu;
    private long renewAt;

    // Renew only on progress. A hung transfer cannot keep the device awake forever.
    private void keepAwake() {
        long now = SystemClock.elapsedRealtime();
        if (now < renewAt) return;
        cpu.acquire(30 * 60 * 1000L);
        renewAt = now + 15 * 60 * 1000L;
    }
    private final Runnable update = new Runnable() {
        String previous;
        public void run() {
            if (running == null) return;
            String text = progress();
            if (!text.equals(previous)) {
                previous = text;
                keepAwake();
                getSystemService(NotificationManager.class).notify(NOTICE, notification(text));
            }
            main.postDelayed(this, 950);
        }
    };

    private static final class Request {
        final int id = ++sequence;
        final BackupPlan items;
        final boolean missing, scan;

        Request(BackupPlan items, boolean missing, boolean scan) {
            this.items = items;
            this.missing = missing;
            this.scan = scan;
        }
    }

    static boolean selected(Ui screen, List<Backup.Item> items, boolean onlyMissing) {
        return selected(screen, BackupPlan.items(items), onlyMissing);
    }

    static boolean selected(Ui screen, BackupPlan plan, boolean onlyMissing) {
        return plan.count > 0 && start(screen, new Request(plan, onlyMissing, false));
    }

    static boolean runQueue(Ui screen, boolean scan) {
        return start(screen, new Request(null, false, scan));
    }

    private static boolean start(Ui screen, Request req) {
        SharedPreferences prefs = Client.prefs(screen);
        if (prefs.getBoolean("queuePaused", false)) {
            screen.msg(Lang.t("请先在备份队列恢复备份"));
            return false;
        }
        if (!Backup.active.compareAndSet(false, true)) {
            screen.msg(Lang.t("已有备份正在运行"));
            return false;
        }
        waiting = req;
        Backup.preparation = req.items;
        try {
            Intent intent = new Intent(screen, BackupService.class).putExtra("id", req.id);
            if (screen.startForegroundService(intent) == null) throw new IllegalStateException();
        } catch (RuntimeException e) {
            waiting = null;
            Backup.release();
            screen.msg(Lang.t("无法启动后台备份，请保持应用打开并重试"));
            return false;
        }
        if (screen instanceof Main) ((Main)screen).sync();
        if (req.items == null) screen.msg(Lang.t("备份已开始，可切换页面或应用"));
        // A denied notification permission must never cancel the transfer.
        if (Build.VERSION.SDK_INT >= 33 &&
            screen.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !prefs.getBoolean("noticeAsked", false)) {
            prefs.edit().putBoolean("noticeAsked", true).apply();
            try {
                screen.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTICE);
            } catch (RuntimeException ignored) {
                // A pending system dialog must not affect the foreground worker.
            }
        }
        return true;
    }

    static void pause(Context ctx) {
        Client.prefs(ctx).edit().putBoolean("queuePaused", true).apply();
        Backup.requestPause();
        Periodic.cancel(ctx);
    }

    static Intent queueIntent(Context ctx) {
        return new Intent(ctx, Main.class).setAction(SHOW_QUEUE)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }

    private String progress() {
        BackupPlan plan = Backup.preparation;
        if (plan != null) return plan.title() + "  " + plan.counter();
        Backup task = Backup.current;
        if (task == null) return Lang.t("正在保存备份任务…");
        if (task.stopped) return Lang.t("正在停止…");
        return task.counter();
    }

    private Notification notification(String text) {
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        Backup task = Backup.current;
        int n = task == null ? 0 : task.total;
        int i = task == null ? 0 : task.position;
        int pct = task == null ? 0 : task.percent;
        BackupPlan plan = Backup.preparation;
        if (plan != null) {
            n = plan.count * 2;
            i = plan.prepared + plan.saved + 1;
            pct = 0;
        }
        Intent pause = new Intent(this, BackupService.class).setAction("pause").putExtra("id", running.id);
        return new Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.i_cloudupload)
            .setColor(Ui.TEAL)
            .setContentTitle(Lang.t("栖云 · 正在备份"))
            .setContentText(text)
            .setContentIntent(PendingIntent.getActivity(this, NOTICE, queueIntent(this), flags))
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setProgress(n * 100, Math.max(0, i - 1) * 100 + Math.max(0, pct), i == 0)
            .addAction(new Notification.Action.Builder(null, Lang.t("暂停全部"),
                PendingIntent.getService(this, running.id, pause, flags)).build())
            .build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        int id = intent == null ? -1 : intent.getIntExtra("id", -1);
        if (intent != null && "pause".equals(intent.getAction())) {
            if (running != null && running.id == id) pause(this);
            if (running == null && waiting == null) stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (waiting == null || waiting.id != id || running != null) {
            if (running == null && waiting == null) stopSelf(startId);
            return START_NOT_STICKY;
        }
        Request req = running = waiting;
        waiting = null;
        try {
            NotificationChannel channel = new NotificationChannel(
                CHANNEL, Lang.t("备份进度"), NotificationManager.IMPORTANCE_LOW);
            channel.setShowBadge(false);
            getSystemService(NotificationManager.class).createNotificationChannel(channel);
            Notification note = notification(progress());
            if (Build.VERSION.SDK_INT >= 29)
                startForeground(NOTICE, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            else startForeground(NOTICE, note);
            cpu = getSystemService(PowerManager.class).newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK, "Qiyun:Backup");
            cpu.setReferenceCounted(false);
            keepAwake();
            main.postDelayed(update, 600);
            new Thread(() -> {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT + 3);
                transfer(req);
            }, "qiyun-manual-backup").start();
        } catch (RuntimeException e) {
            String error = Lang.t("无法启动后台备份，请保持应用打开并重试");
            Client.prefs(this).edit().putString("result", error).apply();
            android.widget.Toast.makeText(this, error, android.widget.Toast.LENGTH_LONG).show();
            finishRun();
        }
        return START_NOT_STICKY;
    }

    private void transfer(Request req) {
        try {
            if (req.items != null) {
                new Backup(this).selected(req.items, req.missing);
            } else {
                if (!req.scan && Periodic.pending(this, false))
                    new Backup(this).execute(false, false, false);
                if (!Client.prefs(this).getBoolean("queuePaused", false) &&
                    (req.scan || Periodic.pending(this, true)))
                    new Backup(this).execute(true, req.scan, false);
            }
        } catch (RuntimeException failure) {
            Client.prefs(this).edit().putString("result", Lang.t("备份中断")).apply();
        } finally {
            main.post(this::finishRun);
        }
    }

    private void finishRun() {
        running = null;
        main.removeCallbacks(update);
        if (cpu != null && cpu.isHeld()) cpu.release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
        Backup.release();
    }

    @Override
    public void onDestroy() {
        main.removeCallbacks(update);
        if (running != null && Backup.current != null) Backup.current.stopped = true;
        if (cpu != null && cpu.isHeld()) cpu.release();
        super.onDestroy();
    }

    // Android 15+ may time out a dataSync foreground service. Leave pending
    // rows intact for JobScheduler instead of turning this into a user pause.
    public void onTimeout(int startId, int type) {
        stopSelf();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
