package cn.qiyun.home;

import static cn.qiyun.home.Ui.*;

import android.graphics.drawable.InsetDrawable;
import android.view.*;
import android.widget.*;

// The two equal-width edge targets keep the center independent of icon and label widths.
final class HomeBar extends LinearLayout {

    private final Main m;
    private final FrameLayout brand, center;
    private final ImageView badge;
    private TextView status;
    private View dot;
    private final LinearLayout[] cells = new LinearLayout[2];
    private final ImageView[] icons = new ImageView[2];
    private int selected = -1;
    private View footprint;

    HomeBar(Main main, int page) {
        super(main);
        m = main;
        setGravity(C);
        setBackgroundColor(PAPER);
        m.pad(this, 11, 0, 11, 0);
        brand = m.fit(this, new FrameLayout(m), 48, 48);
        ImageView logo = m.overlay(brand, new ImageView(m), 40, 40, C, 0, 0);
        logo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        logo.setImageResource(R.drawable.qiyun_mark);
        logo.setBackground(m.box(PANEL, 20, HAIR));
        m.pad(logo, 2, 2, 2, 2);
        logo.setClipToOutline(true);
        badge = m.overlay(brand, new ImageView(m), 17, 17, Gravity.BOTTOM | Gravity.RIGHT, 1, 1);
        m.pad(badge, 3, 3, 3, 3);
        badge.setColorFilter(ON_COLOR);
        m.click(brand, v -> m.backupSheet());
        center = m.flex(this, new FrameLayout(m), F);
        if (page == 2) {
            LinearLayout pill = m.overlay(center, m.row(), W, 48, C, 0, 0);
            pill.setBackground(new InsetDrawable(m.box(PANEL, 21, HAIR), 0, m.dp(5), 0, m.dp(5)));
            m.pad(pill, 14, 0, 12, 0);
            dot = m.fit(pill, new View(m), 7, 7);
            m.gap(pill, 9);
            status = m.fit(pill, m.single("", 14, TEXT, true), W, F);
            m.gap(pill, 8);
            m.fit(pill, m.icon("ChevronDown", 15, SECOND), 15, 15);
            m.click(pill, v -> m.backupSheet());
        }
    }

    void backup(String state, boolean busy, boolean issue, boolean complete) {
        int color = busy ? TEAL : issue ? RED : complete ? SAVED_COLOR : TEAL;
        brand.setContentDescription(
            Lang.t("栖云，") + (Lang.en() ? " " : "") + state + Lang.t("，查看手机备份")
        );
        badge.setBackground(m.box(color, 10, PAPER));
        badge.setImageResource(
            busy
                ? R.drawable.i_arrowupfromline
                : issue ? R.drawable.i_circlealert : complete ? R.drawable.i_check : R.drawable.i_plus
        );
        if (status != null) {
            status.setText(state);
            dot.setBackground(m.box(color, 5, 0));
        }
        badge.clearAnimation();
        if (busy) {
            android.view.animation.AlphaAnimation pulse = new android.view.animation.AlphaAnimation(.48f, 1f);
            pulse.setDuration(780);
            pulse.setRepeatMode(android.view.animation.Animation.REVERSE);
            pulse.setRepeatCount(android.view.animation.Animation.INFINITE);
            badge.startAnimation(pulse);
        }
    }

    void action(String glyph, String desc, View.OnClickListener fn) {
        ImageView button = m.fit(this, m.action(glyph, desc, 20, 48, TEAL, fn), 48, 48);
        button.setBackground(new InsetDrawable(m.box(PANEL, 21, HAIR), m.dp(4)));
        m.pad(button, 14, 14, 14, 14);
    }

    void segments(boolean explore, int initial, java.util.function.IntConsumer choose) {
        LinearLayout strip = new LinearLayout(m) {
            @Override
            protected void onMeasure(int w, int h) {
                int width = Math.min(m.dp(132), MeasureSpec.getSize(w) - m.dp(8));
                super.onMeasure(MeasureSpec.makeMeasureSpec(Math.max(0, width), MeasureSpec.EXACTLY), h);
            }
        };
        m.overlay(center, strip, F, 48, C, 0, 0);
        strip.setGravity(C);
        strip.setBackground(new InsetDrawable(m.box(0xffe9eae2, 22, HAIR), 0, m.dp(4), 0, m.dp(4)));
        m.pad(strip, 4, 0, 4, 0);
        String[] labels = explore
            ? new String[] { Lang.t("回忆"), Lang.t("足迹") }
            : new String[] { Lang.t("云端"), Lang.t("本地") };
        String[] symbols = explore
            ? new String[] { "Images", "Compass" }
            : new String[] { "Cloud", "Smartphone" };
        for (int i = 0; i < 2; i++) {
            int index = i;
            LinearLayout cell = cells[i] = m.flex(strip, m.row(), F);
            cell.setGravity(C);
            cell.setContentDescription(labels[i] + (explore ? "" : Lang.en() ? " albums" : Lang.t("相册")));
            icons[i] = m.fit(cell, m.icon(symbols[i], 22, SECOND), 22, 22);
            cell.setTooltipText(cell.getContentDescription());
            m.click(cell, v -> {
                if (!explore && selected == index) return;
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                choose.accept(index);
            });
        }
        highlight(initial);
    }

    private void highlight(int index) {
        if (selected == index) return;
        selected = index;
        for (int i = 0; i < 2; i++) {
            boolean active = i == index;
            cells[i].setSelected(active);
            cells[i].setBackground(
                    active ? new InsetDrawable(m.box(TEAL, 18, 0), 0, m.dp(7), 0, m.dp(7)) : null
                );
            icons[i].setColorFilter(active ? ON_COLOR : SECOND);
        }
    }

    void explore() {
        segments(true, 0, index -> {
            if (footprint == null || !footprint.isLaidOut()) return;
            highlight(index);
            m.scroll.smoothScrollTo(0, index == 0 ? 0 : footprint.getTop() - m.dp(5));
        });
    }

    void setFootprint(View title) {
        footprint = title;
    }

    void onScroll(int y) {
        if (footprint == null || !footprint.isLaidOut()) return;
        int end = Math.min(m.page.getHeight() - m.scroll.getHeight(), footprint.getTop() - m.dp(5));
        if (end > 0) highlight(y > 0 && y >= end / 2 ? 1 : 0);
    }
}
