package cn.qiyun.home;

import static cn.qiyun.home.Ui.*;

import android.app.Dialog;
import android.view.*;
import android.widget.*;
import org.json.*;

final class Story {

    final Gallery g;
    final Main m;
    final Client client;
    final JSONObject story;
    JSONArray slides;
    Dialog dialog;
    FrameLayout viewer;
    TextView play, label;
    boolean playing;
    int current;

    Story(Gallery gallery, Client c, JSONObject data) {
        g = gallery;
        m = g.m;
        client = c;
        story = data;
    }

    static void shelf(Gallery g, Client client, JSONArray stories) {
        if (stories.length() == 0) return;
        Main m = g.m;
        g.subhead(Lang.t("回忆与年度回顾"), 4);
        HorizontalScrollView shelf = m.add(m.page, new HorizontalScrollView(m), 160, 6);
        shelf.setHorizontalScrollBarEnabled(false);
        LinearLayout rail = m.row();
        m.pad(rail, 15, 0, 6, 0);
        shelf.addView(rail);
        for (int i = 0; i < stories.length(); i++) {
            JSONObject data = stories.optJSONObject(i);
            Story book = new Story(g, client, data);
            FrameLayout card = m.fit(
                rail,
                new FrameLayout(m),
                Math.min(298, m.getResources().getConfiguration().screenWidthDp - 66),
                F
            );
            card.setBackground(m.box(TEAL, 20, 0));
            card.setClipToOutline(true);
            ImageView cover = m.overlay(card, new ImageView(m), F, F, C, 0, 0);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cover.setTag(data);
            m.overlay(card, new View(m), F, F, C, 0, 0).setBackground(m.fade(0x0a000000, 0xd008191e, 0));
            m.overlay(
                card,
                m.single(
                    Lang.count(data.optInt("days"), " 个记录日 · ") +
                    Lang.count(data.optInt("photos"), " 张照片"),
                    12,
                    LIGHT,
                    false
                ),
                W,
                18,
                Gravity.BOTTOM,
                16,
                50
            );
            m.overlay(
                card,
                m.single(Lang.story(data.optString("name")), 21, LIGHT, true),
                W,
                36,
                Gravity.BOTTOM,
                16,
                14
            );
            m.overlay(card, m.icon("Play", 20, LIGHT), 20, 20, Gravity.RIGHT | Gravity.BOTTOM, 16, 20);
            m.click(card, v -> book.open());
            m.gap(rail, 10);
        }
        int version = g.generation;
        Runnable load = () -> {
            if (version != g.generation) return;
            for (int i = 0; i < rail.getChildCount(); i++) {
                View child = rail.getChildAt(i);
                if (
                    !(child instanceof FrameLayout) ||
                    child.getRight() < shelf.getScrollX() - shelf.getWidth() ||
                    child.getLeft() > shelf.getScrollX() + shelf.getWidth() * 2
                ) continue;
                ImageView img = (ImageView) ((FrameLayout) child).getChildAt(0);
                if (img.getTag() instanceof JSONObject) {
                    JSONObject data = (JSONObject) img.getTag();
                    img.setTag(null);
                    try {
                        g.loadImage(
                            client,
                            version,
                            new JSONObject().put("id", data.optString("cover")),
                            img,
                            false
                        );
                    } catch (JSONException ignored) {}
                }
            }
        };
        shelf.setOnScrollChangeListener((v, x, y, ox, oy) -> load.run());
        shelf.post(load);
    }

    void open() {
        g.request(
            (c, gen) -> {
                JSONObject result = c.call(
                    Gallery.dateArgs(
                        new JSONObject()
                            .put("action", "list")
                            .put("mode", "story")
                            .put("parent", story.getString("id"))
                    )
                );
                slides = result.getJSONArray("items");
                g.ui(gen, this::show);
            },
            null
        );
    }

    void show() {
        if (slides.length() == 0) return;
        LinearLayout panel = m.col();
        m.label(panel, Lang.story(story.optString("name")), 21, TEXT, true, 0);
        LinearLayout stats = m.add(panel, m.row(), 52, 10);
        String[] keys = { "days", "photos", "videos", "favorites", "places" }, names = {
            Lang.t("记录日"),
            Lang.t("照片"),
            Lang.t("视频"),
            Lang.t("收藏"),
            Lang.t("足迹"),
        };
        for (int i = 0; i < keys.length; i++) {
            LinearLayout box = m.flex(stats, m.col(), F);
            m.add(box, m.single("" + story.optInt(keys[i]), 18, TEAL, true), 25, 0).setGravity(C);
            m.add(box, m.single(names[i], 12, SECOND, false), 18, 0).setGravity(C);
        }
        viewer = m.add(
            panel,
            new FrameLayout(m),
            Math.min(480, Math.max(190, m.getResources().getConfiguration().screenHeightDp - 268)),
            10
        );
        viewer.setBackground(m.box(NIGHT, 18, 0));
        viewer.setClipToOutline(true);
        label = m.overlay(
            viewer,
            m.single("", 13, LIGHT, true),
            W,
            32,
            Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL,
            0,
            12
        );
        label.setBackground(m.box(0x99000000, 16, 0));
        m.pad(label, 12, 0, 12, 0);
        LinearLayout buttons = m.add(panel, m.row(), 46, 14);
        m.flex(buttons, m.action("ChevronLeft", Lang.t("上一张"), 20, 44, TEAL, v -> frame(current - 1)), F);
        play = m.flex(
            buttons,
            m.button(Lang.t("播放"), true, v -> {
                playing = !playing;
                frame(playing && current == slides.length() - 1 ? 0 : current);
            }),
            F
        );
        m.flex(buttons, m.action("ChevronRight", Lang.t("下一张"), 20, 44, TEAL, v -> frame(current + 1)), F);
        dialog = m.sheet(panel);
        dialog.setOnDismissListener(x -> viewer.removeCallbacks(advance));
        playing = slides.length() > 1;
        frame(0);
    }

    final Runnable advance = () -> {
        if (!dialog.isShowing()) return;
        if (current == slides.length() - 1) {
            playing = false;
            play.setText(Lang.t("播放"));
        } else frame(current + 1);
    };

    void frame(int index) {
        viewer.removeCallbacks(advance);
        current = (index + slides.length()) % slides.length();
        if (viewer.getChildCount() > 1) viewer.removeViewAt(0);
        JSONObject f = slides.optJSONObject(current);
        ImageView image = new ImageView(m);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        viewer.addView(image, 0, new FrameLayout.LayoutParams(F, F));
        g.loadImage(client, g.generation, f, image, !f.optBoolean("special"));
        label.setText(
            date(g.time(f), Lang.t("yyyy年M月d日")) + "   ·   " + (current + 1) + " / " + slides.length()
        );
        play.setText(playing ? Lang.t("暂停") : Lang.t("播放"));
        if (playing) viewer.postDelayed(advance, 4200);
    }
}
