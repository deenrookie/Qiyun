package cn.qiyun.home;

import static cn.qiyun.home.Ui.*;

import android.app.Dialog;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.json.*;

final class Curation {

    final Main m;
    final Gallery g;

    Curation(Gallery gallery) {
        g = gallery;
        m = g.m;
    }

    void open(int offset) {
        g.request(
            (c, gen) -> {
                JSONObject status = c.call(new JSONObject().put("action", "visionStatus"));
                if (!status.optBoolean("enabled")) {
                    g.ui(gen, () -> new Vision(g).panel(status, c));
                    return;
                }
                JSONObject data = c.call(new JSONObject().put("action", "curation").put("skip", offset));
                g.ui(gen, () -> panel(c, data, offset));
            },
            null
        );
    }

    ImageView cover(Client c, LinearLayout row, String id, int size) {
        ImageView img = m.fit(row, new ImageView(m), size, size);
        img.setBackground(m.box(MIST, 13, 0));
        img.setClipToOutline(true);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        try {
            g.loadImage(c, g.generation, new JSONObject().put("id", id), img, false);
        } catch (JSONException ignored) {}
        return img;
    }

    void panel(Client c, JSONObject data, int offset) {
        LinearLayout p = m.col();
        m.label(p, Lang.t("智能整理"), 21, TEXT, true, 0);
        Dialog d = m.sheet(p);
        m.option(p, "Heart", Lang.t("每日优选"), Lang.t("优先收藏，综合清晰度、曝光与分辨率"), v -> {
            d.dismiss();
            g.filter("best", Lang.t("每日优选"), "");
        });
        JSONArray cats = data.optJSONArray("categories");
        HorizontalScrollView strip = m.add(p, new HorizontalScrollView(m), 116, 6);
        strip.setHorizontalScrollBarEnabled(false);
        LinearLayout line = m.row();
        strip.addView(line);
        for (int i = 0; i < cats.length(); i++) {
            JSONObject cat = cats.optJSONObject(i);
            String name = cat.optString("name");
            LinearLayout tile = m.fit(line, m.col(), 101, 116);
            cover(c, tile, cat.optString("cover"), 92);
            m.fit(tile, m.single(Lang.t(name) + " · " + cat.optInt("total"), 13, TEXT, true), W, 23);
            m.click(tile, v -> {
                d.dismiss();
                g.filter("category", Lang.t(name), name);
            });
        }
        if (cats.length() == 0) strip.setVisibility(View.GONE);
        m.label(p, Lang.t("相似照片 · ") + Lang.count(data.optInt("total"), " 组"), 17, TEXT, true, 18);
        m.label(p, Lang.t("逐组核对，每次最多查看 200 张候选。不会自动清理。"), 13, SECOND, false, 6);
        JSONArray groups = data.optJSONArray("groups");
        for (int i = 0; i < groups.length(); i++) {
            JSONObject set = groups.optJSONObject(i);
            String id = set.optString("id");
            LinearLayout row = m.add(p, m.row(), 62, 10);
            cover(c, row, id, 54);
            m.gap(row, 4);
            cover(c, row, set.optString("second"), 54);
            m.gap(row, 12);
            LinearLayout right = m.flex(row, m.col(), W);
            m.add(
                right,
                m.single(
                    (set.optBoolean("exact") ? Lang.t("相同内容") : Lang.t("相似画面")) +
                    " · " +
                    Lang.count(set.optInt("total"), " 张"),
                    15,
                    TEXT,
                    true
                ),
                22,
                0
            );
            m.add(
                right,
                m.single(Lang.t("可核对 ") + m.bytes(set.optLong("bytes")), 12, SECOND, false),
                18,
                3
            );
            m.fit(row, m.icon("ChevronRight", 16, TEAL), 16, 16);
            m.click(row, v ->
                g.request(
                    (client, gen) -> {
                        JSONObject entry = client.call(
                            new JSONObject().put("action", "curation").put("id", id)
                        );
                        g.ui(gen, () -> {
                            if (d.isShowing()) {
                                d.dismiss();
                                review(client, id, entry.optJSONArray("items"));
                            }
                        });
                    },
                    null
                )
            );
        }
        if (offset > 0) m.add(
            p,
            m.button(Lang.t("上一批"), false, v -> {
                d.dismiss();
                open(offset - 40);
            }),
            44,
            10
        );
        if (offset + 40 < data.optInt("total")) m.add(
            p,
            m.button(Lang.t("下一批"), false, v -> {
                d.dismiss();
                open(offset + 40);
            }),
            44,
            10
        );
    }

    void review(Client c, String id, JSONArray items) {
        LinearLayout p = m.col();
        m.label(p, Lang.t("核对相似照片"), 20, TEXT, true, 0);
        m.label(
            p,
            Lang.t("点图放大。推荐保留项、收藏、已共享或入册的照片受保护。勾选后只移入云端回收站。"),
            13,
            SECOND,
            false,
            8
        );
        Set<String> picked = new LinkedHashSet<>();
        Dialog d = m.sheet(p);
        TextView trash = m.add(
            p,
            m.button(Lang.t("请先选择"), true, v -> {
                if (picked.isEmpty()) return;
                new SharedAlbum(g, "").confirm(
                    Lang.t("移入云端回收站？"),
                    Lang.t("仅处理选中的 ") + Lang.count(picked.size(), " 张，手机文件保留。"),
                    () -> {
                        JSONArray ids = new JSONArray(picked);
                        g.request(
                            (client, gen) -> {
                                client.call(
                                    new JSONObject()
                                        .put("action", "discardSimilar")
                                        .put("id", id)
                                        .put("ids", ids)
                                );
                                g.ui(gen, () -> {
                                    d.dismiss();
                                    g.explore();
                                    m.msg(Lang.t("已移入云端回收站"));
                                });
                            },
                            null
                        );
                    }
                );
            }),
            46,
            12
        );
        trash.setEnabled(false);
        for (int i = 0; i < items.length(); i++) {
            JSONObject f = items.optJSONObject(i);
            String key = f.optString("id");
            LinearLayout row = m.add(p, m.row(), 108, 10);
            ImageView thumb = cover(c, row, key, 100);
            m.gap(row, 10);
            m.click(thumb, v -> {
                LinearLayout pane = m.col();
                ImageView image = m.add(pane, new ImageView(m), 330, 0);
                image.setScaleType(ImageView.ScaleType.FIT_CENTER);
                g.loadImage(c, g.generation, f, image, false);
                m.label(pane, f.optString("name"), 14, TEXT, true, 10);
                m.sheet(pane);
            });
            LinearLayout details = m.flex(row, m.col(), W);
            m.add(details, m.single(f.optString("name"), 14, TEXT, true), 22, 0);
            m.add(
                details,
                m.single(
                    m.bytes(f.optLong("size")) + " · " + Math.round(f.optDouble("quality")) + Lang.t(" 分"),
                    12,
                    SECOND,
                    false
                ),
                20,
                0
            );
            String reason = i == 0
                ? Lang.t("建议保留")
                : f.optBoolean("star")
                    ? Lang.t("已收藏")
                    : f.optBoolean("shared") ? Lang.t("共享或已入册") : "";
            if (!reason.isEmpty()) m.label(details, reason, 14, TEAL, true, 8);
            else {
                CheckBox box = m.add(details, new CheckBox(m), 43, 4);
                box.setButtonTintList(android.content.res.ColorStateList.valueOf(TEAL));
                box.setText(Lang.t("选择清理"));
                box.setTextColor(TEXT);
                box.setOnCheckedChangeListener((b, on) -> {
                    if (on) picked.add(key);
                    else picked.remove(key);
                    trash.setEnabled(!picked.isEmpty());
                    trash.setText(
                        picked.isEmpty()
                            ? Lang.t("请先选择")
                            : Lang.t("移入回收站 · ") + Lang.count(picked.size(), " 张")
                    );
                });
            }
        }
    }
}
