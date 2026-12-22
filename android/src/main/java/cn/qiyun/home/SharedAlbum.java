package cn.qiyun.home;

import static cn.qiyun.home.Ui.*;

import android.app.Dialog;
import android.content.*;
import android.widget.*;
import org.json.*;

final class SharedAlbum {

    final Main m;
    final Gallery g;
    final String id;

    SharedAlbum(Gallery gallery, String album) {
        g = gallery;
        m = g.m;
        id = album;
    }

    interface Update {
        void use(JSONObject result);
    }

    void call(String action, Update after, Object... args) {
        g.request(
            (client, gen) -> {
                JSONObject v = new JSONObject().put("action", action).put("id", id);
                for (int i = 0; i < args.length; i += 2) v.put((String) args[i], args[i + 1]);
                JSONObject result = client.call(v);
                g.ui(gen, () -> after.use(result));
            },
            null
        );
    }

    void open() {
        call("albumInfo", this::render);
    }

    void refresh(Dialog dialog) {
        dialog.dismiss();
        open();
    }

    void create() {
        LinearLayout p = m.col();
        m.label(p, Lang.t("新建相册"), 20, TEXT, true, 0);
        Dialog d = m.sheet(p);
        entry(p, d, Lang.t("相册名称"), Lang.t("创建"), s ->
            call(
                "newAlbum",
                a -> {
                    d.dismiss();
                    g.explore();
                },
                "name",
                s
            )
        );
    }

    void entry(LinearLayout p, Dialog d, String hint, String action, java.util.function.Consumer<String> fn) {
        LinearLayout row = m.add(p, m.row(), 48, 12);
        EditText text = m.flex(row, new EditText(m), F);
        text.setTextSize(15);
        text.setTextColor(TEXT);
        text.setHintTextColor(SECOND);
        text.setHint(hint);
        text.setSingleLine();
        text.setBackground(m.box(PANEL, 14, HAIR));
        m.pad(text, 10, 0, 10, 0);
        m.gap(row, 8);
        m.fit(
            row,
            m.button(action, true, v -> {
                String value = text.getText().toString().trim();
                if (!value.isEmpty()) fn.accept(value);
            }),
            76,
            44
        );
    }

    void render(JSONObject data) {
        LinearLayout p = m.col();
        m.label(p, data.optString("name"), 21, TEXT, true, 0);
        String role = data.optString("role");
        boolean owner = role.equals("owner"), write = !role.equals("viewer");
        m.label(
            p,
            data.optString("owner") +
            Lang.t(" 创建  ·  ") +
            (owner ? Lang.t("我的相册") : write ? Lang.t("可投稿") : Lang.t("只读")),
            13,
            TEAL,
            false,
            6
        );
        Dialog d = m.sheet(p);
        if (owner) {
            m.label(p, Lang.t("邀请家人"), 17, TEXT, true, 18);
            m.label(
                p,
                Lang.t("成员可以浏览、下载原件。可投稿成员还能添加自己的照片、视频和留言。"),
                13,
                SECOND,
                false,
                6
            );
            JSONArray people = data.optJSONArray("people");
            if (people.length() == 0) m.label(p, Lang.t("先在网页添加家庭成员"), 14, SECOND, false, 12);
            for (int i = 0; i < people.length(); i++) {
                JSONObject who = people.optJSONObject(i);
                String name = who.optString("name"), current = who.optString("role");
                m.option(
                    p,
                    "UserRound",
                    name,
                    current.equals("editor")
                        ? Lang.t("可投稿")
                        : current.isEmpty() ? Lang.t("未加入") : Lang.t("只读"),
                    v -> roles(d, name, current)
                );
            }
            m.label(p, Lang.t("在线分享"), 17, TEXT, true, 16);
            m.label(
                p,
                Lang.t("仅包含当前你添加的照片和视频。持有链接的人可以下载原件，可能包含拍摄位置。"),
                13,
                SECOND,
                false,
                8
            );
            m.option(p, "Share2", Lang.t("生成只读链接"), Lang.t("1 小时、1 天或 7 天"), v -> publish(d));
            JSONArray links = data.optJSONArray("links");
            for (int i = 0; i < links.length(); i++) {
                JSONObject link = links.optJSONObject(i);
                m.option(
                    p,
                    "X",
                    Lang.t("撤销分享 · ") + Lang.count(link.optInt("total"), " 项"),
                    date(link.optLong("expires"), Lang.t("M月d日 HH:mm")) + Lang.t(" 到期"),
                    v ->
                        confirm(Lang.t("撤销分享？"), Lang.t("停止通过这个链接读取原件。"), () ->
                            call("revokeAlbumLink", res -> refresh(d), "link", link.optString("id"))
                        )
                );
            }
        } else {
            if (write) m.label(
                p,
                Lang.t("从时光多选自己的照片和视频，点「加入相册」投稿。"),
                14,
                SECOND,
                false,
                10
            );
            m.option(p, "X", Lang.t("退出共享相册"), Lang.t("你的原件保留"), v ->
                confirm(Lang.t("退出相册？"), Lang.t("同时移除你在这本相册中的投稿和留言。"), () ->
                    call("leaveAlbum", res -> {
                        d.dismiss();
                        g.explore();
                    })
                )
            );
        }
        m.label(p, Lang.t("相册留言"), 17, TEXT, true, 14);
        if (write) entry(p, d, Lang.t("写下这段回忆…"), Lang.t("发布"), s ->
            call("albumNote", res -> refresh(d), "body", s)
        );
        JSONArray notes = data.optJSONArray("notes");
        if (notes.length() == 0) m.label(p, Lang.t("还没有留言"), 13, SECOND, false, 12);
        for (int i = 0; i < notes.length(); i++) {
            JSONObject n = notes.optJSONObject(i);
            LinearLayout row = m.add(p, m.row(), 36, 12);
            m.flex(
                row,
                m.single(
                    n.optString("name") + "  ·  " + date(n.optLong("created"), Lang.t("M月d日 HH:mm")),
                    12,
                    SECOND,
                    false
                ),
                F
            );
            if (n.optInt("removable") == 1) m.fit(
                row,
                m.action("X", Lang.t("删除留言"), 15, 34, SECOND, v ->
                    confirm(Lang.t("删除留言？"), n.optString("body"), () ->
                        call("removeAlbumNote", res -> refresh(d), "note", n.optString("id"))
                    )
                ),
                34,
                34
            );
            m.label(p, n.optString("body"), 15, TEXT, false, 0);
        }
    }

    void roles(Dialog d, String name, String current) {
        LinearLayout p = m.col();
        m.label(p, name + Lang.t(" 的权限"), 19, TEXT, true, 0);
        Dialog sheet = m.sheet(p);
        for (String key : new String[] { "viewer", "editor", "" }) {
            if (key.equals(current)) continue;
            Runnable save = () ->
                call(
                    "albumRole",
                    res -> {
                        sheet.dismiss();
                        refresh(d);
                    },
                    "role",
                    key,
                    "name",
                    name
                );
            m.option(
                p,
                key.isEmpty() ? "X" : "UserRound",
                key.isEmpty() ? Lang.t("移除成员") : key.equals("viewer") ? Lang.t("只读") : Lang.t("可投稿"),
                "",
                v -> {
                    if (key.isEmpty()) confirm(
                        Lang.t("移除成员？"),
                        Lang.t("对方的投稿与留言将从相册移除，原件保留。"),
                        save
                    );
                    else save.run();
                }
            );
        }
    }

    void confirm(String title, String desc, Runnable yes) {
        LinearLayout p = m.col();
        m.label(p, title, 20, TEXT, true, 0);
        m.label(p, desc, 14, SECOND, false, 10);
        Dialog d = m.sheet(p);
        m.add(
            p,
            m.button(Lang.t("确认"), true, v -> {
                d.dismiss();
                yes.run();
            }),
            46,
            12
        );
    }

    void publish(Dialog parent) {
        LinearLayout p = m.col();
        m.label(p, Lang.t("选择链接有效期"), 20, TEXT, true, 0);
        Dialog d = m.sheet(p);
        for (int hours : new int[] { 1, 24, 168 }) m.option(
            p,
            "Clock3",
            hours == 1 ? Lang.t("1 小时") : hours == 24 ? Lang.t("1 天") : Lang.t("7 天"),
            "",
            v -> {
                v.setEnabled(false);
                call(
                    "albumLink",
                    result -> {
                        d.dismiss();
                        parent.dismiss();
                        String url = m.pref("base") + "/guest/" + result.optString("token");
                        LinearLayout panel = m.col();
                        m.label(
                            panel,
                            Lang.t("分享 ") + Lang.count(result.optInt("total"), " 项"),
                            20,
                            TEXT,
                            true,
                            0
                        );
                        m.label(
                            panel,
                            Lang.t("链接仅显示一次。接收者需能连接这台服务器。"),
                            13,
                            SECOND,
                            false,
                            12
                        );
                        m.label(panel, url, 14, TEAL, false, 10).setTextIsSelectable(true);
                        Dialog done = m.sheet(panel);
                        m.add(
                            panel,
                            m.button(Lang.t("复制链接"), true, b -> {
                                m
                                    .getSystemService(ClipboardManager.class)
                                    .setPrimaryClip(ClipData.newPlainText(Lang.t("栖云分享相册"), url));
                                m.msg(Lang.t("链接已复制"));
                            }),
                            48,
                            16
                        );
                        m.add(
                            panel,
                            m.button(Lang.t("管理链接"), false, b -> {
                                done.dismiss();
                                open();
                            }),
                            44,
                            6
                        );
                    },
                    "hours",
                    hours
                );
            }
        );
    }
}
