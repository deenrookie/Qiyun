package cn.qiyun.home;

import static cn.qiyun.home.Ui.*;

import android.app.Dialog;
import android.content.*;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.json.*;

final class Selection {

    final Gallery g;
    final Main m;
    final LinkedHashSet<JSONObject> picked = new LinkedHashSet<>();
    final Map<JSONObject, ImageView> marks = new HashMap<>();
    final List<Runnable> days = new ArrayList<>();
    LinearLayout tray, actions;
    TextView summary, all;
    boolean busy;

    Selection(Gallery gallery) {
        g = gallery;
        m = g.m;
    }

    boolean active() {
        return tray != null;
    }

    void resetViews() {
        marks.clear();
        days.clear();
    }

    void bind(FrameLayout tile, JSONObject f, int index) {
        ImageView mark = m.overlay(
            tile,
            m.icon("Check", 15, ON_COLOR),
            23,
            23,
            Gravity.LEFT | Gravity.TOP,
            6,
            6
        );
        m.pad(mark, 4, 4, 4, 4);
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        marks.put(f, mark);
        paint(f, mark);
        tile.setOnClickListener(v -> {
            if (active()) toggle(f);
            else g.preview(index);
        });
        tile.setOnLongClickListener(v -> {
            if (!active()) start();
            toggle(f);
            return true;
        });
    }

    void paint(JSONObject f, ImageView badge) {
        boolean on = picked.contains(f);
        View tile = (View) badge.getParent();
        tile.setSelected(on);
        tile.setContentDescription((on ? Lang.t("已选，") : "") + f.optString("name"));
        badge.setVisibility(active() ? View.VISIBLE : View.GONE);
        badge.setBackground(m.box(on ? TEAL : 0x7a07151c, 14, on ? 0 : 0xe0ffffff));
        badge.setColorFilter(on ? ON_COLOR : 0);
        badge.setImageAlpha(on ? 255 : 0);
        android.graphics.drawable.GradientDrawable border = m.box(
            on ? 0x226faab2 : 0,
            g.density == 0 ? 9 : 3,
            0
        );
        border.setStroke(on ? m.dp(2) : 1, on ? TEAL : 0x39ffffff);
        tile.setForeground(border);
    }

    void bindDay(LinearLayout row, int from, int end) {
        TextView button = m.fit(row, m.single("", 13, TEAL, true), W, F);
        m.pad(button, 10, 0, 3, 0);
        List<JSONObject> items = new ArrayList<>(g.photos.subList(from, end));
        ImageView shortcut = m.fit(
            row,
            m.action("CircleCheck", Lang.t("选择当天"), 18, 36, SECOND, v -> {
                if (busy || active()) return;
                start();
                picked.addAll(items);
                refresh();
            }),
            36,
            36
        );
        Runnable update = () -> {
            shortcut.setVisibility(active() ? View.GONE : View.VISIBLE);
            button.setVisibility(active() ? View.VISIBLE : View.GONE);
            button.setText(picked.containsAll(items) ? Lang.t("取消当天") : Lang.t("选当天"));
        };
        days.add(update);
        update.run();
        m.click(button, v -> {
            if (busy) return;
            if (picked.containsAll(items)) picked.removeAll(items);
            else picked.addAll(items);
            refresh();
        });
    }

    void start() {
        ((View) m.dock.getParent()).setVisibility(View.INVISIBLE);
        tray = m.overlay(m.root, m.col(), F, W, Gravity.BOTTOM, 0, 10);
        position();
        tray.setBackground(m.box(0xfcfffefa, 26, HAIR));
        tray.setElevation(m.dp(14));
        tray.setClickable(true);
        m.pad(tray, 10, 1, 10, 5);
        m.pad(m.page, 0, 0, 0, 148);
        LinearLayout top = m.add(tray, m.row(), 43, 0);
        m.fit(top, m.action("X", Lang.t("退出多选"), 19, 42, TEXT, v -> clear()), 42, 42);
        summary = m.flex(top, m.single("", 14, TEXT, true), F);
        summary.setGravity(C);
        all = m.fit(top, m.single("", 13, TEAL, true), W, F);
        m.pad(all, 9, 0, 9, 0);
        m.click(all, v -> {
            if (busy) return;
            if (picked.size() == g.photos.size()) picked.clear();
            else picked.addAll(g.photos);
            refresh();
        });
        m.add(tray, new View(m), 1, 0).setBackgroundColor(HAIR);
        actions = m.add(tray, m.row(), 56, 1);
        tray.setAlpha(0);
        tray.setTranslationY(m.dp(12));
        tray.animate().alpha(1).translationY(0).setDuration(160).start();
    }

    void position() {
        if (!active()) return;
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) tray.getLayoutParams();
        p.leftMargin = p.rightMargin = Math.max(m.dp(12), (m.width() - m.dp(450)) / 2);
        tray.setLayoutParams(p);
    }

    void action(String icon, String text, int color, Runnable fn) {
        LinearLayout cell = m.flex(actions, m.col(), F);
        cell.setGravity(C);
        m.fit(cell, m.icon(icon, 21, color), 21, 21);
        m.gap(cell, 3);
        m.fit(cell, m.single(text, 11, color, false), W, 16);
        m.click(cell, v -> {
            if (!busy && !picked.isEmpty()) fn.run();
        });
    }

    void toggle(JSONObject item) {
        if (busy) return;
        if (!picked.add(item)) picked.remove(item);
        refresh();
    }

    void refresh() {
        if (!active()) return;
        position();
        for (Map.Entry<JSONObject, ImageView> entry : marks.entrySet()) paint(
            entry.getKey(),
            entry.getValue()
        );
        for (Runnable r : days) r.run();
        long size = 0;
        boolean liked = !picked.isEmpty();
        for (JSONObject f : picked) {
            size += f.optLong("size");
            liked &= f.optBoolean("star");
        }
        summary.setText(Lang.t("已选 ") + Lang.count(picked.size(), " 项  ·  ") + m.bytes(size));
        all.setText(
            picked.size() == g.photos.size()
                ? Lang.t("取消全选")
                : g.total > 200 ? Lang.t("全选已加载") : Lang.t("全选")
        );
        actions.removeAllViews();
        actions.setAlpha(picked.isEmpty() ? .38f : 1);
        boolean local = g.device.active;
        if (local) action("CloudUpload", Lang.t("备份"), TEAL, this::backup);
        else action("Download", Lang.t("下载"), TEAL, () -> m.downloads.ask(new ArrayList<>(picked)));
        boolean own = true;
        for (JSONObject f : picked) if (!f.optBoolean("mine", true)) own = false;
        if (!local && g.mode.equals("album") && (own || g.ownedAlbum.equals(g.param))) {
            action("Album", Lang.t("移出相册"), TEXT, () ->
                new SharedAlbum(g, g.param).confirm(
                    Lang.t("从相册移除？"),
                    Lang.t("保留投稿人在个人资料库中的原件。"),
                    () -> submit("uncollect", g.param, true)
                )
            );
        }
        if (!local && !own) return;
        final boolean on = !liked;
        action("Heart", on ? Lang.t("收藏") : Lang.t("取消收藏"), on ? TEXT : SAVED_COLOR, () -> favorite(on)
        );
        if (local) action("Share2", Lang.t("分享"), TEXT, this::share);
        else action("FolderPlus", Lang.t("加入相册"), TEXT, this::album);
        if (!local || Build.VERSION.SDK_INT >= 30) action("Trash2", Lang.t("删除"), RED, this::trash);
    }

    void clear() {
        busy = false;
        if (!active()) return;
        picked.clear();
        m.root.removeView(tray);
        tray = null;
        actions = null;
        ((View) m.dock.getParent()).setVisibility(View.VISIBLE);
        m.pad(m.page, 0, 0, 0, 116);
        for (Map.Entry<JSONObject, ImageView> entry : marks.entrySet()) paint(
            entry.getKey(),
            entry.getValue()
        );
        for (Runnable r : days) r.run();
    }

    void favorite(boolean on) {
        if (!g.device.active) {
            submit("favorite", "", on);
            return;
        }
        for (JSONObject f : picked) if (f.optBoolean("star") != on) g.device.like(f);
        clear();
        g.render();
        g.device.updateAlbums();
        m.msg(on ? Lang.t("已加入本地收藏") : Lang.t("已取消本地收藏"));
    }

    void submit(String op, String album, boolean on) {
        List<JSONObject> batch = new ArrayList<>(picked);
        JSONArray ids = new JSONArray();
        for (JSONObject f : batch) ids.put(f.optString("id"));
        busy = true;
        g.request(
            (c, gen) -> {
                try {
                    c.call(new JSONObject().put("action", op).put("ids", ids).put("id", album).put("on", on));
                    g.ui(gen, () -> {
                        clear();
                        if (op.equals("uncollect")) {
                            g.load();
                            return;
                        }
                        if (op.equals("discard")) {
                            m.msg(Lang.t("已移入云端回收站"));
                            ArrayList<JSONObject> left = new ArrayList<>(g.photos);
                            left.removeAll(batch);
                            g.photos = left;
                            g.total -= batch.size();
                            if (left.isEmpty() && g.skip > 0) g.skip -= 200;
                            if (!g.child || g.total >= 200) g.load();
                            else if (left.isEmpty()) g.back();
                            else g.render();
                        } else if (op.equals("favorite")) {
                            for (JSONObject f : batch) try {
                                f.put("star", on);
                            } catch (JSONException ignored) {}
                            m.msg(on ? Lang.t("已加入收藏") : Lang.t("已取消收藏"));
                            if (g.mode.equals("star") && !on) g.load();
                            else g.render();
                        } else m.msg(Lang.t("已加入相册"));
                    });
                } finally {
                    g.ui(gen, () -> busy = false);
                }
            },
            null
        );
    }

    void album() {
        LinearLayout panel = m.col();
        m.label(panel, Lang.t("加入相册"), 20, TEXT, true, 0);
        TextView loading = m.label(panel, Lang.t("正在读取相册…"), 13, SECOND, false, 9);
        Dialog d = m.sheet(panel);
        g.request(
            (c, gen) -> {
                JSONArray rows = c.call(new JSONObject().put("action", "summary")).getJSONArray("albums");
                g.ui(gen, () -> {
                    if (!d.isShowing()) return;
                    loading.setText(Lang.t("已选 ") + Lang.count(picked.size(), " 项"));
                    EditText name = new EditText(m);
                    name.setSingleLine(true);
                    name.setHint(Lang.t("新相册名称"));
                    name.setHintTextColor(SECOND);
                    name.setTextColor(TEXT);
                    name.setBackground(m.box(PANEL, 15, HAIR));
                    m.pad(name, 12, 0, 12, 0);
                    LinearLayout create = m.add(panel, m.row(), 46, 14);
                    m.flex(create, name, F);
                    m.gap(create, 8);
                    m.fit(
                        create,
                        m.button(Lang.t("新建"), true, v -> {
                            String title = name.getText().toString().trim();
                            if (title.isEmpty()) {
                                name.setError(Lang.t("请输入名称"));
                                return;
                            }
                            v.setEnabled(false);
                            g.request(
                                (api, token) -> {
                                    try {
                                        String id = api
                                            .call(
                                                new JSONObject().put("action", "newAlbum").put("name", title)
                                            )
                                            .getString("id");
                                        g.ui(token, () -> {
                                            if (d.isShowing()) {
                                                d.dismiss();
                                                submit("collect", id, true);
                                            }
                                        });
                                    } finally {
                                        g.ui(token, () -> v.setEnabled(true));
                                    }
                                },
                                null
                            );
                        }),
                        75,
                        44
                    );
                    for (int i = 0; i < rows.length(); i++) {
                        JSONObject a = rows.optJSONObject(i);
                        if (a.optString("role").equals("viewer")) continue;
                        String audience = a.optString("role").equals("editor")
                            ? Lang.t("投稿给 ") + a.optString("creator")
                            : a.optInt("people") > 0
                                ? Lang.t("与家人共享")
                                : Lang.count(a.optInt("total"), " 项");
                        m.option(panel, "Album", a.optString("name"), audience, v -> {
                            d.dismiss();
                            submit("collect", a.optString("id"), true);
                        });
                    }
                });
            },
            loading
        );
    }

    void share() {
        ArrayList<Uri> uris = new ArrayList<>();
        for (JSONObject f : picked) uris.add(DevicePhotos.uri(f));
        Intent send = new Intent(Intent.ACTION_SEND_MULTIPLE)
            .setType("image/*")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            m.startActivity(Intent.createChooser(send, Lang.t("分享所选照片")));
        } catch (RuntimeException e) {
            m.msg(Lang.t("无法分享，请检查照片权限"));
        }
    }

    void trash() {
        boolean local = g.device.active;
        LinearLayout panel = m.col();
        m.label(panel, local ? Lang.t("移入手机回收站？") : Lang.t("移入云端回收站？"), 20, TEXT, true, 0);
        m.label(
            panel,
            Lang.t("已选 ") +
            Lang.count(picked.size(), " 项。") +
            (local
                    ? Lang.t("请先确认备份。此操作只影响手机，下一步由系统确认。")
                    : Lang.t("手机文件不受影响。可从网页回收站恢复。")),
            14,
            SECOND,
            false,
            12
        );
        Dialog d = m.sheet(panel);
        m
            .add(
                panel,
                m.button(local ? Lang.t("继续到系统确认") : Lang.t("移入云端回收站"), false, v -> {
                    d.dismiss();
                    if (!local) {
                        submit("discard", "", true);
                        return;
                    }
                    if (Build.VERSION.SDK_INT >= 30) try {
                        ArrayList<Uri> uris = new ArrayList<>();
                        for (JSONObject f : picked) uris.add(DevicePhotos.uri(f));
                        m.startIntentSenderForResult(
                            MediaStore.createTrashRequest(
                                m.getContentResolver(),
                                uris,
                                true
                            ).getIntentSender(),
                            MediaActions.TRASH,
                            null,
                            0,
                            0,
                            0
                        );
                    } catch (Exception ex) {
                        m.msg(Lang.t("系统无法处理，请在手机相册中操作"));
                    }
                }),
                48,
                18
            )
            .setTextColor(RED);
        m.add(panel, m.button(Lang.t("取消"), false, v -> d.dismiss()), 46, 8);
    }

    void backup() {
        List<Backup.Item> jobs = new ArrayList<>();
        for (JSONObject f : picked) jobs.add(MediaActions.backupItem(f));
        LinearLayout panel = m.col();
        m.label(panel, Lang.t("备份 ") + Lang.count(jobs.size(), " 项到云端"), 20, TEXT, true, 0);
        m.label(panel, Lang.t("保留手机目录，自动跳过云端已有的相同内容。"), 14, SECOND, false, 10);
        Dialog d = m.sheet(panel);
        m.add(
            panel,
            m.button(Lang.t("开始备份"), true, v -> {
                if (!Backup.active.compareAndSet(false, true)) {
                    m.msg(Lang.t("已有备份正在运行"));
                    return;
                }
                d.dismiss();
                clear();
                int gen = g.generation;
                Backup worker = new Backup(m.getApplicationContext());
                m.msg(Lang.t("正在备份 ") + Lang.count(jobs.size(), " 项"));
                new Thread(
                    () -> {
                        String result = worker.selected(jobs, new HashSet<>(), s -> {}, true);
                        g.ui(gen, () -> {
                            g.device.markers.scan(g.photos);
                            m.msg(result);
                        });
                    },
                    "qiyun-selection"
                ).start();
            }),
            48,
            18
        );
    }
}
