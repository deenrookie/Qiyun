package cn.qiyun.home;

import java.util.*;
import org.json.JSONObject;

// No Activity or View references. The service owns the snapshot across tab changes.
final class BackupPlan {
    interface Source { Backup.Item get(int index) throws Exception; }
    static final int PAGE = 128;
    final int count;
    private Source source;
    volatile int prepared, saved;
    volatile boolean cancelled, committed;

    BackupPlan(int count, Source source) {
        this.count = count;
        this.source = source;
    }

    static BackupPlan items(List<Backup.Item> files) {
        Backup.Item[] copy = files.toArray(new Backup.Item[0]);
        return new BackupPlan(copy.length, i -> copy[i]);
    }

    static BackupPlan entries(Collection<LocalFiles.Entry> files) {
        LocalFiles.Entry[] copy = files.toArray(new LocalFiles.Entry[0]);
        return new BackupPlan(copy.length, i -> copy[i].item);
    }

    static BackupPlan photos(Collection<JSONObject> photos) {
        JSONObject[] copy = photos.toArray(new JSONObject[0]);
        return new BackupPlan(copy.length, i -> MediaActions.backupItem(copy[i]));
    }

    List<Backup.Item> prepare() throws Exception {
        List<Backup.Item> result = new ArrayList<>(count);
        try {
            for (int start = 0; start < count; start += PAGE) {
                check();
                int end = Math.min(count, start + PAGE);
                for (int i = start; i < end; i++) result.add(source.get(i));
                prepared = end;
            }
            return result;
        } finally {
            source = null;
        }
    }

    void check() {
        if (cancelled) throw new java.util.concurrent.CancellationException();
    }

    // This and commit() share the point at which cancellation is no longer safe.
    synchronized boolean cancel() {
        if (committed || cancelled) return false;
        cancelled = true;
        return true;
    }

    synchronized void commit() {
        check();
        committed = true;
    }

    String title() {
        if (cancelled) return Lang.t("正在取消…");
        return prepared < count ? Lang.t("准备备份") : Lang.t("正在保存备份任务…");
    }

    String counter() {
        return (prepared < count ? prepared : saved) + " / " + count;
    }
}
