package cn.qiyun.home;

import static cn.qiyun.home.Ui.*;

import android.app.Dialog;
import android.content.*;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.widget.*;
import java.util.*;

final class BackupSettings {

    final Main m;
    final SharedPreferences prefs;
    final BackupQueue queue;

    BackupSettings(Main main) {
        m = main;
        prefs = m.prefs;
        queue = BackupQueue.get(main);
    }

    String label() {
        List<String> roots = BackupQueue.roots(prefs);
        if (roots.isEmpty()) return Lang.t("未选择");
        return roots.size() == 1
            ? BackupQueue.label(roots.get(0))
            : Lang.count(roots.size(), " 个文件夹 · ") + BackupQueue.label(roots.get(0)) + Lang.t(" 等");
    }

    void configure(LinearLayout card) {
        m.option(card, "Folder", Lang.t("备份文件夹"), label(), v -> folders());
        LinearLayout line = m.option(card, "CloudUpload", Lang.t("备份队列"), queueLabel(), v -> tasks());
        m.queueSummary = (TextView) ((LinearLayout) line.getChildAt(2)).getChildAt(1);
        toggle(card, "Clock3", Lang.t("定期备份"), Lang.t("打开栖云时检查 · 每 6 小时申请后台备份"), "auto");
        toggle(
            card,
            "Smartphone",
            Lang.t("仅充电时自动备份"),
            Lang.t("适用于定期备份与后台重试"),
            "charging"
        );
    }

    String queueLabel() {
        int n = queue.count();
        return prefs.getBoolean("queuePaused", false)
            ? Lang.t("已暂停 · ") + Lang.count(n, " 项")
            : n == 0 ? Lang.t("查看进度与重试记录") : Lang.count(n, " 项待处理");
    }

    void toggle(LinearLayout card, String icon, String title, String hint, String key) {
        LinearLayout row = m.option(card, icon, title, hint, null);
        Switch s = m.fit(row, new Switch(m), W, 42);
        s.setContentDescription(title);
        s.setChecked(prefs.getBoolean(key, false));
        s.setThumbTintList(ColorStateList.valueOf(ON_COLOR));
        s.setTrackTintList(
            new ColorStateList(
                new int[][] { { android.R.attr.state_checked }, {} },
                new int[] { SAVED_COLOR, 0xffa7b2af }
            )
        );
        m.click(row, v -> s.performClick());
        s.setOnClickListener(v -> {
            boolean auto = key.equals("auto"), on = s.isChecked();
            if (Backup.active.get() || (auto && on && !prefs.contains("dir"))) {
                s.setChecked(!on);
                m.msg(Backup.active.get() ? Lang.t("请等备份结束") : Lang.t("请先选择备份文件夹"));
                return;
            }
            SharedPreferences.Editor change = prefs.edit().putBoolean(key, on);
            if (auto && !on) change.remove("scanPending");
            change.apply();
            if (!Periodic.schedule(m, prefs.getBoolean("auto", false))) {
                prefs.edit().putBoolean(key, !on).apply();
                s.setChecked(!on);
                m.msg(Lang.t("系统未能安排任务"));
                return;
            }
            if (auto && on) {
                prefs.edit().remove("lastScan").apply();
                m.msg(
                    prefs.getBoolean("queuePaused", false)
                        ? Lang.t("请在队列中恢复备份")
                        : Lang.t("将按后台条件检查所有已选目录")
                );
            }
            Periodic.reconcile(m, false);
            Periodic.reconcile(m, true);
            Periodic.recover(m);
        });
    }

    void folders() {
        LinearLayout panel = m.col();
        m.label(panel, Lang.t("备份文件夹"), 21, TEXT, true, 0);
        m.label(
            panel,
            Lang.t("保留每个目录及子目录结构。移除目录会取消该目录的自动任务，云端文件保留。"),
            13,
            SECOND,
            false,
            9
        );
        Dialog dialog = m.sheet(panel);
        List<String> roots = BackupQueue.roots(prefs);
        for (String root : roots) {
            LinearLayout line = m.option(panel, "Folder", BackupQueue.label(root), "", null);
            m.fit(
                line,
                m.action("X", Lang.t("移除 ") + BackupQueue.label(root), 18, 44, SECOND, v -> {
                    if (Backup.active.get()) {
                        m.msg(Lang.t("请等备份结束"));
                        return;
                    }
                    dialog.dismiss();
                    List<String> remaining = BackupQueue.roots(prefs);
                    remaining.remove(root);
                    BackupQueue.saveRoots(prefs, remaining);
                    queue.removeRoot(root);
                    if (remaining.isEmpty()) Periodic.schedule(m, false);
                    Periodic.reconcile(m, true);
                    if (!m.pref("browseTree").equals(root) && !queue.usesTree(root)) m.release(root);
                    m.vault();
                    folders();
                }),
                44,
                44
            );
        }
        m.add(
            panel,
            m.button(
                prefs.getBoolean("auto", false) ? Lang.t("添加并自动备份文件夹") : Lang.t("添加文件夹"),
                true,
                v -> {
                    dialog.dismiss();
                    m.choose();
                }
            ),
            48,
            16
        );
    }

    void add(Uri uri) {
        if (Backup.active.get()) {
            m.msg(Lang.t("请等备份结束"));
            return;
        }
        List<String> roots = BackupQueue.roots(prefs);
        String id = DocumentsContract.getTreeDocumentId(uri);
        for (String raw : roots) {
            Uri other = Uri.parse(raw);
            if (!Objects.equals(uri.getAuthority(), other.getAuthority())) continue;
            String old = DocumentsContract.getTreeDocumentId(other);
            if (old.equals(id)) {
                m
                    .getContentResolver()
                    .takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                m.msg(Lang.t("目录已授权"));
                return;
            }
            if (id.startsWith(old + "/") || old.startsWith(id + "/")) {
                m.msg(Lang.t("与已选文件夹重叠，请只选择上级或子目录"));
                return;
            }
        }
        m.getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        roots.add(uri.toString());
        BackupQueue.saveRoots(prefs, roots);
        m.vault();
        Periodic.recover(m);
    }

    void startFolders() {
        if (prefs.getBoolean("queuePaused", false)) {
            tasks();
            return;
        }
        if (!Backup.active.compareAndSet(false, true)) {
            m.msg(Lang.t("备份正在进行"));
            return;
        }
        Backup task = new Backup(m.getApplicationContext());
        new Thread(() -> task.execute(true, true, false), "qiyun-trees").start();
        m.sync();
    }

    void tasks() {
        LinearLayout panel = m.col();
        m.label(panel, Lang.t("备份队列"), 21, TEXT, true, 0);
        TextView state = m.label(panel, "", 16, TEAL, true, 15);
        TextView live = m.label(panel, "", 13, SECOND, false, 8);
        TextView list = m.label(panel, "", 13, TEXT, false, 12);
        m.label(
            panel,
            Lang.t("后台重试仅使用非计费网络。立即重试将使用当前网络。停止的任务需手动重试。"),
            13,
            SECOND,
            false,
            12
        );
        Dialog dialog = m.sheet(panel);
        TextView retry = m.add(
            panel,
            m.button(Lang.t("立即重试"), true, v -> {
                if (Backup.active.get()) {
                    m.msg(Lang.t("备份正在进行"));
                    return;
                }
                queue.resume();
                prefs.edit().putBoolean("queuePaused", false).apply();
                Periodic.schedule(m, prefs.getBoolean("auto", false));
                if (!Periodic.pending(m, false) && !Periodic.pending(m, true)) {
                    Periodic.recover(m);
                    return;
                }
                Context ctx = m.getApplicationContext();
                if (!Backup.active.compareAndSet(false, true)) return;
                new Thread(
                    () -> {
                        boolean first = Periodic.pending(ctx, false);
                        new Backup(ctx).execute(!first, false, false);
                        if (
                            first &&
                            Periodic.pending(ctx, true) &&
                            !prefs.getBoolean("queuePaused", false) &&
                            Backup.active.compareAndSet(false, true)
                        ) new Backup(ctx).execute(true, false, false);
                    },
                    "qiyun-retry"
                ).start();
            }),
            48,
            14
        );
        TextView pause = m.add(
            panel,
            m.button(Lang.t("暂停全部"), false, v -> {
                prefs.edit().putBoolean("queuePaused", true).apply();
                Backup.requestPause();
                Periodic.cancel(m);
            }),
            44,
            8
        );
        TextView clear = m.add(
            panel,
            m.button(Lang.t("取消未完成任务"), false, v -> {
                if (Backup.active.get()) {
                    m.msg(Lang.t("请先暂停备份"));
                    return;
                }
                LinearLayout confirm = m.col();
                m.label(confirm, Lang.t("取消队列中的任务？"), 19, TEXT, true, 0);
                m.label(
                    confirm,
                    Lang.t("保留手机和云端原件。定期备份下次仍会扫描已授权文件夹。"),
                    14,
                    SECOND,
                    false,
                    8
                );
                Dialog d = m.sheet(confirm);
                m.add(
                    confirm,
                    m.button(Lang.t("确认取消"), true, w -> {
                        if (Backup.active.get()) {
                            m.msg(Lang.t("请先暂停备份"));
                            return;
                        }
                        queue.clear();
                        prefs
                            .edit()
                            .remove("scanPending")
                            .remove("queuePaused")
                            .remove("folderResult")
                            .remove("result")
                            .apply();
                        Periodic.cancel(m);
                        Periodic.schedule(m, prefs.getBoolean("auto", false));
                        releaseUnused(m);
                        d.dismiss();
                        dialog.dismiss();
                        m.vault();
                    }),
                    48,
                    14
                );
            }),
            44,
            4
        );
        clear.setTextColor(RED);
        Runnable poll = new Runnable() {
            public void run() {
                if (!dialog.isShowing()) return;
                boolean busy = Backup.active.get(), paused = prefs.getBoolean("queuePaused", false);
                int n = queue.count(), blocked = queue.count("paused=1");
                state.setText(
                    (busy
                            ? Lang.t("正在备份")
                            : paused
                                ? Lang.t("已暂停")
                                : n > 0 ? Lang.t("等待处理") : Lang.t("暂无待处理任务")) +
                    "  ·  " +
                    Lang.count(n, " 项") +
                    (blocked > 0 ? "  ·  " + Lang.count(blocked, " 项需重试") : "")
                );
                live.setText(m.pref("result"));
                list.setText(queue.sample());
                retry.setEnabled(!busy && (n > 0 || paused || prefs.getBoolean("scanPending", false)));
                retry.setText(paused ? Lang.t("恢复备份") : Lang.t("立即重试"));
                pause.setEnabled(!paused && (busy || n > 0 || prefs.getBoolean("auto", false)));
                clear.setEnabled(!busy && (n > 0 || prefs.getBoolean("scanPending", false)));
                state.postDelayed(this, 750);
            }
        };
        dialog.setOnDismissListener(x -> state.removeCallbacks(poll));
        poll.run();
    }

    static void releaseUnused(Main m) {
        List<String> keep = BackupQueue.roots(m.prefs);
        keep.add(m.pref("browseTree"));
        for (UriPermission permission : m.getContentResolver().getPersistedUriPermissions()) {
            Uri uri = permission.getUri();
            if (
                !keep.contains(uri.toString()) &&
                permission.isReadPermission() &&
                !permission.isWritePermission()
            ) m.release(uri.toString());
        }
    }
}
