package cn.qiyun.home;

import static cn.qiyun.home.Ui.*;

import android.app.Dialog;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;

final class DeviceTimeline {

    final Gallery gallery;
    final Main m;
    final ExecutorService io = Executors.newFixedThreadPool(3);
    private Future<?> scan;
    boolean active, selected, asking, stopped;
    private boolean denied, hadFull;
    private String album = "", query = "";
    private Map<String, DevicePhotos.Album> albums = Collections.emptyMap();
    private int revision;
    final BackupMarkers markers;

    Set<String> likes() {
        return new HashSet<>(m.prefs.getStringSet("deviceLikes", Collections.emptySet()));
    }

    void like(org.json.JSONObject item) {
        Set<String> ids = likes();
        String key = item.optString("id");
        boolean liked = ids.add(key);
        if (!liked) ids.remove(key);
        m.prefs.edit().putStringSet("deviceLikes", ids).apply();
        try {
            item.put("star", liked);
        } catch (org.json.JSONException ignored) {}
        // Refresh covers and totals after the viewer closes.
        likesChanged = true;
    }

    boolean likesChanged;

    void updateAlbums() {
        if (!active || !likesChanged) return;
        likesChanged = false;
        if (DevicePhotos.FAVORITES.equals(album)) {
            gallery.load();
            return;
        }
        int current = revision;
        io.execute(() -> {
            try {
                DevicePhotos result = new DevicePhotos(m.getContentResolver(), "", "", 0, likes());
                m.runOnUiThread(() -> {
                    if (current == revision) albums = result.albums;
                });
            } catch (Exception ignored) {}
        });
    }

    DeviceTimeline(Gallery g) {
        gallery = g;
        m = g.m;
        markers = new BackupMarkers(g);
    }

    void leave() {
        if (scan != null) scan.cancel(true);
        active = false;
        revision++;
        markers.cancel();
    }

    void switcher(boolean device) {
        selected = active = device;
        m.top.segments(false, device ? 1 : 0, index -> {
            boolean local = index == 1;
            gallery.filter(local ? "device" : "timeline", Lang.t("时光"), "");
            if (local && !PhotoLibrary.allowed(m) && !denied) ask();
        });
    }

    void ask() {
        if (asking || !active) return;
        asking = true;
        PhotoLibrary.request(m);
    }

    void granted() {
        asking = false;
        stopped = false;
        denied = !PhotoLibrary.allowed(m);
        if (active) gallery.load();
    }

    void resume() {
        if (stopped && active && !asking && (!hadFull || !PhotoLibrary.full(m))) gallery.load();
        stopped = false;
    }

    void permission() {
        LinearLayout group = m.put(m.page, m.col(), F, W, 60, 28, 0);
        group.setGravity(C);
        ImageView icon = m.fit(group, m.icon("Images", 36, TEAL), 78, 78);
        icon.setBackground(m.box(MIST, 26, HAIR));
        m.pad(icon, 19, 19, 19, 19);
        m.label(group, Lang.t("在时光里看手机照片"), 21, TEXT, true, 20).setGravity(C);
        TextView tip = m.label(group, Lang.t("只展示你授权的照片，浏览不会上传。"), 14, SECOND, false, 10);
        tip.setGravity(C);
        m.add(group, m.button(Lang.t("允许访问照片"), true, v -> ask()), 48, 24);
        if (denied) m.add(
            group,
            m.button(Lang.t("打开系统设置"), false, v ->
                m.startActivity(
                    new Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + m.getPackageName())
                    )
                )
            ),
            46,
            10
        );
    }

    void load(int generation) {
        hadFull = PhotoLibrary.full(m);
        if (!PhotoLibrary.allowed(m)) {
            albums = Collections.emptyMap();
            permission();
            return;
        }
        String bucket = album, name = query;
        int start = gallery.skip;
        if (!bucket.isEmpty() || !name.isEmpty()) {
            LinearLayout summary = m.put(m.page, m.row(), F, 31, 0, 15, 0);
            m.flex(
                summary,
                m.single(label(bucket) + (name.isEmpty() ? "" : "  ·  " + name), 13, TEAL, true),
                F
            );
            m.fit(
                summary,
                m.action("X", Lang.t("清除本地筛选"), 15, 32, SECOND, v -> select("", "")),
                32,
                32
            );
        }
        TextView wait = gallery.loading();
        scan = io.submit(() -> {
            try {
                DevicePhotos result = new DevicePhotos(m.getContentResolver(), bucket, name, start, likes());
                gallery.ui(generation, () -> {
                    wait.setVisibility(View.GONE);
                    albums = result.albums;
                    gallery.skip = result.offset;
                    gallery.total = result.total;
                    gallery.local(result);
                    gallery.photos = result.items;
                    if (result.total > 0) {
                        backupBar(result, bucket, name);
                        gallery.draw();
                        markers.scan(result.items);
                    } else {
                        wait.setVisibility(View.VISIBLE);
                        if (!hadFull) permissionLink(m.page);
                        wait.setText(
                            bucket.isEmpty() && name.isEmpty()
                                ? Lang.t("没有可见的本地照片，点此刷新")
                                : Lang.t("没有匹配的照片，点此清除筛选")
                        );
                        m.click(wait, v -> select("", ""));
                    }
                });
            } catch (Exception e) {
                gallery.ui(generation, () -> {
                    wait.setText(Lang.t("无法读取本地相册，点此重试"));
                    m.click(wait, v -> gallery.load());
                });
            }
        });
    }

    private void backupBar(DevicePhotos index, String bucket, String name) {
        LinearLayout row = m.put(m.page, m.row(), F, 46, 0, 15, 0);
        String scope = name.isEmpty() ? label(bucket) : Lang.t("当前筛选结果");
        m.flex(row, m.single(scope, 15, TEXT, true), F);
        m.albumCount = index.total;
        TextView button = m.albumBackup = m.fit(row, m.single("", 14, TEAL, true), W, 42);
        button.setGravity(C);
        button.setBackground(m.box(MIST, 21, 0));
        m.pad(button, 16, 0, 16, 0);
        m.click(button, v -> {
            if (Backup.active.get() || m.prefs.getBoolean("queuePaused", false)) {
                new BackupSettings(m).tasks();
                return;
            }
            if (gallery.selection.active() || gallery.localIndex != index) return;
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            BackupService.selected(m, index.backupPlan(), true);
        });
        m.sync();
    }

    void select(String bucket, String name) {
        album = bucket;
        query = name;
        gallery.skip = 0;
        gallery.load();
    }

    void permissionLink(LinearLayout parent) {
        if (hadFull) return;
        TextView link = m.fit(parent, m.single(Lang.t("部分授权 · 调整"), 12, TEAL, false), W, 34);
        link.setGravity(C);
        m.click(link, v -> ask());
    }

    String label(String key) {
        return key.isEmpty()
            ? Lang.t("全部相册")
            : DevicePhotos.FAVORITES.equals(key) ? Lang.t("本地收藏") : key;
    }

    void filters(boolean focusSearch) {
        if (focusSearch && !PhotoLibrary.allowed(m)) {
            ask();
            return;
        }
        LinearLayout pane = m.col();
        m.label(pane, focusSearch ? Lang.t("搜索本地照片") : Lang.t("本地相册"), 21, TEXT, true, 0);
        Dialog d = m.sheet(pane);
        if (!focusSearch) {
            gallery.selector(pane, d);
            gallery.monthPicker(pane, d);
        }
        if (!PhotoLibrary.allowed(m)) {
            m.option(pane, "Images", Lang.t("允许访问照片"), Lang.t("选择可在时光中浏览的照片"), v -> {
                d.dismiss();
                ask();
            });
            return;
        }
        LinearLayout search = m.add(pane, m.row(), 46, 14);
        search.setBackground(m.box(PANEL, 16, HAIR));
        m.pad(search, 12, 0, 5, 0);
        m.fit(search, m.icon("Search", 18, SECOND), 18, 18);
        m.gap(search, 8);
        EditText field = m.flex(search, new EditText(m), F);
        field.setBackground(null);
        field.setSingleLine();
        field.setHint(focusSearch ? Lang.t("搜索本地照片名称") : Lang.t("搜索相册名称"));
        field.setHintTextColor(SECOND);
        field.setTextColor(TEXT);
        field.setTextSize(15);
        field.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        if (focusSearch) {
            field.setText(query);
            field.setSelection(query.length());
            Runnable apply = () -> {
                d.dismiss();
                select(album, field.getText().toString().trim());
            };
            m.fit(search, m.action("ArrowRight", Lang.t("搜索"), 21, 40, TEAL, v -> apply.run()), 40, 40);
            field.setOnEditorActionListener((v, id, event) -> {
                apply.run();
                return true;
            });
            m.label(pane, Lang.t("搜索范围  ·  ") + label(album), 13, SECOND, false, 13);
            m.keyboard(field);
            return;
        }
        m.fit(search, m.action("X", Lang.t("清除搜索"), 16, 40, SECOND, v -> field.setText("")), 40, 40);
        Set<String> ordered = new LinkedHashSet<>();
        for (String key : new String[] {
            "",
            DevicePhotos.FAVORITES,
            Lang.t("相机"),
            Lang.t("截图"),
            Lang.t("微信"),
            Lang.t("下载"),
            Lang.t("图片"),
        }) if (albums.containsKey(key)) ordered.add(key);
        ordered.addAll(albums.keySet());
        List<LinearLayout> cells = new ArrayList<>();
        m.gap(pane, 10);
        for (String key : ordered) {
            DevicePhotos.Album a = albums.get(key);
            boolean on = key.equals(album);
            LinearLayout cell = m.add(pane, m.row(), 61, 0);
            cells.add(cell);
            m.pad(cell, 10, 0, 12, 0);
            if (on) cell.setBackground(m.box(MIST, 16, 0));
            ImageView cover = m.fit(cell, new ImageView(m), 43, 43);
            cover.setBackground(m.box(PANEL, 10, 0));
            cover.setClipToOutline(true);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            gallery.localThumbnail(a.cover, cover, gallery.generation);
            m.gap(cell, 13);
            String name = label(key);
            cell.setTag(name.toLowerCase(Locale.ROOT));
            m.flex(cell, m.single(name, 15, on ? TEAL : TEXT, on), F);
            m.fit(cell, m.single(Integer.toString(a.count), 14, SECOND, false), W, F);
            m.gap(cell, 12);
            m.fit(cell, m.icon(on ? "Check" : "ChevronRight", 16, on ? SAVED_COLOR : DIM), 16, 16);
            m.click(cell, v -> {
                d.dismiss();
                select(key, "");
            });
        }
        TextView empty = m.label(pane, Lang.t("没有匹配的相册"), 14, SECOND, false, 12);
        empty.setGravity(C);
        empty.setVisibility(cells.isEmpty() ? View.VISIBLE : View.GONE);
        field.addTextChangedListener(
            new android.text.TextWatcher() {
                public void beforeTextChanged(CharSequence s, int a, int b, int c) {}

                public void onTextChanged(CharSequence s, int a, int b, int c) {}

                public void afterTextChanged(android.text.Editable s) {
                    String q = s.toString().trim().toLowerCase(Locale.ROOT);
                    boolean any = false;
                    for (LinearLayout cell : cells) {
                        boolean show = cell.getTag().toString().contains(q);
                        any |= show;
                        cell.setVisibility(show ? View.VISIBLE : View.GONE);
                    }
                    empty.setVisibility(any ? View.GONE : View.VISIBLE);
                }
            }
        );
    }
}
