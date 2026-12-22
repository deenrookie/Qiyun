package cn.qiyun.home;

import static cn.qiyun.home.Ui.*;

import android.app.Dialog;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import org.json.*;

final class Vision {

    final Gallery g;
    final Main m;

    Vision(Gallery gallery) {
        g = gallery;
        m = g.m;
    }

    interface Reply {
        void receive(JSONObject data, Client c);
    }

    void call(String op, Reply callback, String... args) {
        g.request(
            (c, gen) -> {
                JSONObject v = new JSONObject().put("action", op);
                for (int i = 0; i < args.length; i += 2) v.put(args[i], args[i + 1]);
                JSONObject result = c.call(v);
                g.ui(gen, () -> callback.receive(result, c));
            },
            null
        );
    }

    void open() {
        call("visionStatus", this::panel);
    }

    EditText field(LinearLayout pane, String hint) {
        EditText text = m.add(pane, new EditText(m), 48, 14);
        text.setTextSize(15);
        text.setTextColor(TEXT);
        text.setHintTextColor(SECOND);
        text.setHint(hint);
        text.setSingleLine();
        text.setBackground(m.box(PANEL, 16, HAIR));
        m.pad(text, 14, 0, 14, 0);
        return text;
    }

    void panel(JSONObject state, Client c) {
        LinearLayout p = m.col();
        m.label(p, Lang.t("人物与智能搜索"), 21, TEXT, true, 0);
        boolean enabled = state.optBoolean("enabled");
        TextView progress = m.label(
            p,
            enabled ? status(state) : Lang.t("仅分析本账号的云端照片"),
            13,
            TEAL,
            false,
            8
        );
        Dialog d = m.sheet(p);
        if (!enabled) {
            m.label(
                p,
                Lang.t(
                    "开启后，服务器在本地分析已有及新增的照片，保存照片与人脸特征、识别出的文字。仅你可见，可以随时关闭并清除。"
                ),
                14,
                SECOND,
                false,
                14
            );
            if (!state.optBoolean("available")) m.label(
                p,
                Lang.t("服务器尚未安装模型，请在部署目录运行 setup-tools.py --ai 后重启。"),
                14,
                TEXT,
                false,
                14
            );
            else m.add(p, m.button(Lang.t("开启本地索引"), true, v -> change(d, "visionStart")), 48, 16);
            return;
        }
        EditText query = field(p, Lang.t("例如，雪山下的星空"));
        LinearLayout modes = m.add(p, m.row(), 46, 12);
        for (String key : new String[] { "semantic", "ocr" }) {
            boolean picture = key.equals("semantic");
            if (!picture) m.gap(modes, 9);
            m.flex(
                modes,
                m.button(picture ? Lang.t("搜画面") : Lang.t("搜照片文字"), picture, v -> {
                    String q = query.getText().toString().trim();
                    if (q.isEmpty()) {
                        m.msg(Lang.t("请先输入搜索内容"));
                        return;
                    }
                    d.dismiss();
                    g.filter(key, q, q);
                }),
                F
            );
        }
        m.label(p, Lang.t("画面按相似度排序，最多返回 100 张。文字按识别结果匹配。"), 12, SECOND, false, 10);
        m.label(p, Lang.t("人物"), 17, TEXT, true, 16);
        JSONArray people = state.optJSONArray("people");
        if (people.length() == 0) m.label(p, Lang.t("暂无人物分组"), 14, SECOND, false, 10);
        else {
            HorizontalScrollView strip = m.add(p, new HorizontalScrollView(m), 122, 12);
            strip.setHorizontalScrollBarEnabled(false);
            LinearLayout row = m.row();
            strip.addView(row);
            for (int i = 0; i < people.length(); i++) {
                JSONObject person = people.optJSONObject(i);
                LinearLayout cell = m.fit(row, m.col(), 92, 120);
                cell.setGravity(C);
                ImageView cover = m.fit(
                    cell,
                    new ImageView(m) {
                        public void setImageBitmap(Bitmap bitmap) {
                            if (bitmap == null) {
                                super.setImageBitmap(null);
                                return;
                            }
                            try {
                                JSONArray rect = new JSONArray(person.getString("rect"));
                                int w = bitmap.getWidth(), h = bitmap.getHeight();
                                int side = Math.max(
                                    1,
                                    Math.min(
                                        Math.min(w, h),
                                        (int) (Math.max(w * rect.getDouble(2), h * rect.getDouble(3)) * 1.75)
                                    )
                                );
                                int x = (int) (w * (rect.getDouble(0) + rect.getDouble(2) / 2)), y =
                                    (int) (h * (rect.getDouble(1) + rect.getDouble(3) / 2));
                                super.setImageBitmap(
                                    Bitmap.createBitmap(
                                        bitmap,
                                        Math.max(0, Math.min(w - side, x - side / 2)),
                                        Math.max(0, Math.min(h - side, y - side / 2)),
                                        side,
                                        side
                                    )
                                );
                            } catch (Exception bad) {
                                super.setImageBitmap(bitmap);
                            }
                        }
                    },
                    72,
                    72
                );
                cover.setBackground(m.box(MIST, 36, 0));
                cover.setClipToOutline(true);
                cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
                try {
                    g.loadImage(
                        c,
                        g.generation,
                        new JSONObject().put("id", person.getString("cover")),
                        cover,
                        false
                    );
                } catch (JSONException ignored) {}
                String label = name(person, i);
                m.gap(cell, 6);
                m.fit(cell, m.single(label, 14, TEXT, true), W, 20);
                m.fit(cell, m.single(Lang.count(person.optInt("total"), " 张"), 12, SECOND, false), W, 18);
                m.click(cell, v -> person(d, person, label, people));
            }
            m.label(p, Lang.t("分组可能有误。点人物可浏览、命名或合并。"), 12, SECOND, false, 8);
        }
        if (
            state.optInt("failed") > 0 || (!state.isNull("error") && !state.optString("error").isEmpty())
        ) m.option(p, "RefreshCw", Lang.t("重试索引"), "", v -> change(d, "visionStart"));
        m.option(p, "X", Lang.t("关闭并清除智能索引"), Lang.t("移除特征、分组和文字，保留照片"), v ->
            new SharedAlbum(g, "").confirm(
                Lang.t("关闭智能索引？"),
                Lang.t("清除本账号的识别结果和人物命名，原件不受影响。"),
                () -> change(d, "visionClear")
            )
        );
        if (waiting(state)) {
            Runnable poll = new Runnable() {
                public void run() {
                    if (!d.isShowing()) return;
                    call("visionStatus", (next, client) -> {
                        if (!d.isShowing()) return;
                        progress.setText(status(next));
                        if (waiting(next)) progress.postDelayed(this, 2500);
                        else if (query.length() == 0) {
                            d.dismiss();
                            panel(next, client);
                        } else progress.setText(Lang.t("索引完成，重新打开可查看人物"));
                    });
                }
            };
            progress.postDelayed(poll, 2500);
            d.setOnDismissListener(x -> progress.removeCallbacks(poll));
        }
    }

    boolean waiting(JSONObject s) {
        return (
            s.optString("error", "").isEmpty() &&
            (s.optBoolean("active") || s.optInt("done") < s.optInt("total"))
        );
    }

    String status(JSONObject s) {
        if (!s.optString("error", "").isEmpty()) return Lang.t(s.optString("error"));
        return (
            (waiting(s) ? Lang.t("正在整理 ") : Lang.t("已处理 ")) +
            s.optInt("done") +
            " / " +
            Lang.count(s.optInt("total"), " 张") +
            (s.optInt("failed") == 0 ? "" : Lang.t(" · 失败 ") + s.optInt("failed"))
        );
    }

    String name(JSONObject item, int i) {
        return item.optString("name").isEmpty() ? Lang.t("人物 ") + (i + 1) : item.optString("name");
    }

    void change(Dialog d, String key, String... args) {
        call(
            key,
            (data, client) -> {
                if (d.isShowing()) {
                    d.dismiss();
                    panel(data, client);
                }
            },
            args
        );
    }

    void person(Dialog parent, JSONObject data, String label, JSONArray all) {
        LinearLayout p = m.col();
        String id = data.optString("id");
        m.label(p, label, 21, TEXT, true, 0);
        Dialog d = m.sheet(p);
        m.add(
            p,
            m.button(Lang.t("查看 ") + Lang.count(data.optInt("total"), " 张照片"), true, v -> {
                parent.dismiss();
                d.dismiss();
                g.filter("person", label, id);
            }),
            48,
            14
        );
        EditText input = field(p, Lang.t("输入名称，留空可移除"));
        input.setText(data.optString("name"));
        m.add(
            p,
            m.button(Lang.t("保存名称"), false, v -> {
                d.dismiss();
                change(parent, "personName", "id", id, "name", input.getText().toString());
            }),
            46,
            8
        );
        if (all.length() > 1) m.label(p, Lang.t("合并至"), 16, TEXT, true, 12);
        for (int i = 0; i < all.length(); i++) {
            JSONObject target = all.optJSONObject(i);
            if (target == data) continue;
            String caption = name(target, i);
            m.option(p, "UserRound", caption, Lang.count(target.optInt("total"), " 张"), v ->
                new SharedAlbum(g, "").confirm(
                    Lang.t("合并至") + caption + "？",
                    Lang.t("合并分组后暂时无法撤销。"),
                    () -> {
                        d.dismiss();
                        change(parent, "personMerge", "id", id, "to", target.optString("id"));
                    }
                )
            );
        }
    }
}
