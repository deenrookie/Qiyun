package cn.qiyun.home;

import static cn.qiyun.home.Ui.*;
import android.content.res.ColorStateList;
import android.os.SystemClock;
import android.view.*;
import android.widget.*;

// Only the compact card is updated. Progress never rebuilds the photo grid.
final class TransferCard {
    final Main m;
    final LinearLayout card;
    final TextView title, detail, action;
    final ProgressBar line;
    private long seen = Backup.revision, hideAt;

    TransferCard(Main main) {
        m = main;
        int width = Math.min(420, Math.round(m.width() / m.getResources().getDisplayMetrics().density) - 32);
        card = m.overlay(m.root, m.row(), width, 81, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, 88);
        card.setBackground(m.box(0xfafffefa, 22, HAIR));
        card.setElevation(m.dp(6));
        m.pad(card, 16, 9, 10, 9);
        LinearLayout labels = m.flex(card, m.col(), W);
        LinearLayout row = m.add(labels, m.row(), 24, 0);
        m.fit(row, m.icon("CloudUpload", 17, TEAL), 18, 18);
        m.gap(row, 7);
        title = m.flex(row, m.single("", 14, TEXT, true), F);
        line = m.add(labels, progress(m), 8, 3);
        detail = m.add(labels, m.single("", 12, SECOND, false), 20, 2);
        m.gap(card, 6);
        action = m.fit(card, m.single("", 13, TEAL, true), W, 44);
        m.pad(action, 10, 0, 10, 0);
        action.setGravity(C);
        action.setBackground(m.box(MIST, 20, 0));
        m.click(card, v -> new BackupSettings(m).tasks());
        m.click(action, v -> {
            BackupPlan plan = Backup.preparation;
            if (plan != null) plan.cancel();
            else if (Backup.active.get() && !m.prefs.getBoolean("queuePaused", false)) BackupService.pause(m);
            else new BackupSettings(m).tasks();
            update();
        });
        card.setVisibility(View.GONE);
    }

    static ProgressBar progress(Ui screen) {
        ProgressBar line = new ProgressBar(screen, null, android.R.attr.progressBarStyleHorizontal);
        line.setProgressTintList(ColorStateList.valueOf(TEAL));
        line.setProgressBackgroundTintList(ColorStateList.valueOf(MIST));
        line.setMax(1000);
        return line;
    }

    static void text(TextView view, String value) {
        if (!value.contentEquals(view.getText())) view.setText(value);
    }

    static int fraction(BackupPlan plan, Backup worker) {
        if (plan != null) return (int)(500L * (plan.prepared + plan.saved) / Math.max(1, plan.count));
        return worker == null ? 0 : (int)(1000L * worker.processed / Math.max(1, worker.total));
    }

    void update() {
        boolean busy = Backup.active.get(), paused = m.prefs.getBoolean("queuePaused", false);
        BackupPlan plan = Backup.preparation;
        Backup worker = Backup.current;
        long now = SystemClock.elapsedRealtime();
        if (seen != Backup.revision) {
            seen = Backup.revision;
            hideAt = now + 4200;
        }
        boolean show = (busy || paused || now < hideAt) && m.gallery != null &&
            m.gallery.deck == null && !m.gallery.selection.active();
        if (card.getVisibility() != (show ? View.VISIBLE : View.GONE)) {
            card.setVisibility(show ? View.VISIBLE : View.GONE);
            if (m.gallery != null && !m.gallery.selection.active()) m.pad(m.page, 0, 0, 0, show ? 184 : 116);
        }
        if (!show) return;
        line.setVisibility(busy ? View.VISIBLE : View.GONE);
        line.setProgress(fraction(plan, worker));
        action.setEnabled(true);
        if (plan != null) {
            text(title, plan.title());
            text(detail, plan.counter() + "   ·   " + Lang.t("可切换页面"));
            text(action, Lang.t("取消"));
            action.setEnabled(!plan.committed && !plan.cancelled);
        } else if (busy && !paused) {
            text(title, worker == null || worker.position == 0 ? Lang.t("正在准备备份…")
                : Lang.t("备份中") + "   " + worker.processed + " / " + worker.total);
            text(detail, worker == null ? Lang.t("可切换页面") : worker.position == 0 ? worker.counter()
                : worker.rate.isEmpty() ? Lang.t("查看备份队列  ›") : worker.rate.trim().replaceFirst("^·\\s*", ""));
            text(action, Lang.t("暂停"));
        } else {
            String[] lines = m.pref("result").split("\\n", 3);
            text(title, paused ? Lang.t("已暂停") : lines.length > 0 ? lines[0] : Lang.t("备份记录"));
            text(detail, lines.length > 1 ? lines[1] : Lang.t("查看备份队列  ›"));
            text(action, Lang.t("查看"));
        }
    }
}
