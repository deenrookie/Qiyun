package cn.qiyun.home;

import static cn.qiyun.home.Ui.*;

import android.app.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.*;
import android.util.LruCache;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

final class Gallery {

    final Main m;
    final Selection selection;
    final DeviceTimeline device;
    final ExecutorService io = Executors.newFixedThreadPool(4);
    final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(16 * 1024 * 1024) {
        protected int sizeOf(String k, Bitmap v) {
            return v.getByteCount();
        }
    };
    volatile int generation;
    private Client client;
    int density, skip, source, total;
    String mode = "timeline", title = Lang.t("时光"), param = "";
    boolean child;
    String ownedAlbum = "";
    List<JSONObject> photos = new ArrayList<>();
    private LinearLayout content;
    private TextView thumb;
    private final ArrayList<View> anchors = new ArrayList<>();
    private final ArrayList<ImageView> tilesOnPage = new ArrayList<>();
    final Map<String, String> durations = new HashMap<>();

    Gallery(Main main) {
        m = main;
        device = new DeviceTimeline(this);
        selection = new Selection(this);
        density = m.prefs.getInt("density", 0);
    }

    void close() {
        leave();
        io.shutdownNow();
        device.io.shutdownNow();
        device.markers.close();
        cache.evictAll();
        photos = Collections.emptyList();
        client = null;
    }

    Preview deck;

    void leave() {
        selection.clear();
        selection.resetViews();
        if (deck != null) {
            device.likesChanged = false;
            deck.close();
        }
        generation++;
        device.leave();
        thumb = null;
        continuous = fetching = false;
        localIndex = null;
        months = new JSONArray();
        draggingMonth = -1;
        anchors.clear();
        tilesOnPage.clear();
        child = false;
        content = null;
    }

    void ui(int gen, Runnable r) {
        m.runOnUiThread(() -> {
            if (gen == generation && !m.isDestroyed()) r.run();
        });
    }

    interface Job {
        void run(Client c, int gen) throws Exception;
    }

    void request(Job job, TextView error) {
        final int gen = generation;
        io.execute(() -> {
            try {
                Client c = new Client(m.prefs);
                job.run(c, gen);
            } catch (Exception e) {
                ui(gen, () -> {
                    if (error != null) {
                        error.setVisibility(View.VISIBLE);
                        error.setText(Lang.t("无法加载，点此重试\n") + e.getMessage());
                        error.setTextSize(14);
                        m.click(error, v -> request(job, error));
                    } else m.msg(e.getMessage() == null ? Lang.t("请求失败") : e.getMessage());
                });
            }
        });
    }

    void usage(TextView used, ProgressBar bar, TextView detail) {
        request(
            (c, g) -> {
                JSONObject data = c.call(new JSONObject().put("action", "me"));
                long size = data.getLong("total"), free = data.getLong("free"), mine = data.getLong("used");
                ui(g, () -> {
                    used.setText(m.bytes(free) + Lang.t(" 可用"));
                    ClipDrawable fill = new ClipDrawable(
                        m.box(TEAL, 8, 0),
                        Gravity.START,
                        ClipDrawable.HORIZONTAL
                    );
                    bar.setProgressDrawable(
                        new LayerDrawable(new Drawable[] { m.box(0x35355b5a, 8, 0), fill })
                    );
                    fill.setLevel((int) ((10000.0 * (size - free)) / Math.max(1, size)));
                    detail.setText(
                        ("router".equals(data.optString("profile"))
                                ? Lang.t("轻量模式 · 已用 ")
                                : Lang.t("主盘已用 ")) +
                        m.bytes(size - free) +
                        " / " +
                        m.bytes(size) +
                        Lang.t("    ·    个人 ") +
                        m.bytes(mine)
                    );
                });
            },
            detail
        );
    }

    void home() {
        filter(device.selected ? "device" : "timeline", Lang.t("时光"), "");
    }

    boolean back() {
        if (deck != null) {
            deck.back();
            return true;
        }
        if (selection.active()) {
            selection.clear();
            return true;
        }
        if (!child) return false;
        if (source == 1) explore();
        else if (source == 2) m.vault();
        else home();
        return true;
    }

    private boolean continuous, fetching;

    boolean isContinuous() {
        return continuous;
    }

    private int jump = -1;
    private JSONArray months = new JSONArray();
    DevicePhotos localIndex;
    private int draggingMonth = -1;

    private String monthLabel(int i) {
        String key = months.optJSONObject(i).optString("key");
        return key.replace("-", " · ");
    }

    void monthPicker(LinearLayout pane, Dialog dialog) {
        if (months.length() < 2) return;
        int current = 0;
        for (int i = 0; i < months.length(); i++) if (
            months.optJSONObject(i).optInt("offset") <= skip
        ) current = i;
        TextView label = m.label(pane, monthLabel(current), 15, TEAL, true, 14);
        SeekBar bar = m.add(pane, new SeekBar(m), 44, 4);
        bar.setContentDescription(Lang.t("按年月定位"));
        bar.setMax(months.length() - 1);
        bar.setProgress(current);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(TEAL));
        bar.setThumbTintList(android.content.res.ColorStateList.valueOf(TEAL));
        bar.setOnSeekBarChangeListener(
            new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar b, int n, boolean user) {
                    label.setText(monthLabel(n));
                }

                public void onStartTrackingTouch(SeekBar b) {}

                public void onStopTrackingTouch(SeekBar b) {
                    dialog.dismiss();
                    seekMonth(b.getProgress());
                }
            }
        );
        m.click(label, v -> {
            dialog.dismiss();
            seekMonth(bar.getProgress());
        });
    }

    void seekMonth(int i) {
        if (i < 0 || i >= months.length()) return;
        int at = months.optJSONObject(i).optInt("offset");
        if (at >= skip && at < skip + photos.size()) {
            reveal(at - skip, 0);
            return;
        }
        if (selection.active()) {
            m.msg(Lang.t("请先完成多选"));
            return;
        }
        skip = (at / 200) * 200;
        jump = at;
        load();
    }

    int tileY(int index) {
        View tile = (View) tilesOnPage.get(index).getParent();
        return tile.getTop() + ((View) tile.getParent()).getTop() + content.getTop();
    }

    void reveal(int idx, int offset) {
        LinearLayout grid = content;
        if (grid == null) return;
        grid
            .getViewTreeObserver()
            .addOnPreDrawListener(
                new ViewTreeObserver.OnPreDrawListener() {
                    public boolean onPreDraw() {
                        grid.getViewTreeObserver().removeOnPreDrawListener(this);
                        if (content == grid && idx >= 0 && idx < tilesOnPage.size()) {
                            m.scroll.scrollTo(0, Math.max(0, tileY(idx) - offset));
                            loadVisible();
                        }
                        return true;
                    }
                }
            );
        grid.requestLayout();
    }

    void near(int position) {
        if (!continuous || fetching) return;
        if (position < 8 && skip > 0) extend(true);
        else if (position >= photos.size() - 8 && skip + photos.size() < total) extend(false);
    }

    void extend(boolean before) {
        if (fetching || !continuous || content == null) return;
        int start = before ? skip - 200 : skip + photos.size();
        if (start < 0 || start >= total) return;
        final int gen = generation;
        String kind = mode, arg = param;
        DevicePhotos index = localIndex;
        int expected = total;
        fetching = true;
        io.execute(() -> {
            try {
                List<JSONObject> more;
                if (index != null) more = index.range(start);
                else {
                    JSONObject rows = list(new Client(m.prefs), kind, start, arg);
                    if (rows.getInt("total") != expected) throw new IOException(
                        Lang.t("图库已变化，请下拉刷新")
                    );
                    more = media(rows.getJSONArray("items"));
                }
                if (more.isEmpty()) throw new IOException(Lang.t("请刷新图库"));
                ui(gen, () -> merge(before, more));
            } catch (Exception e) {
                ui(gen, () -> {
                    fetching = false;
                    m.msg(Lang.t("加载相邻照片失败，请刷新重试"));
                });
            }
        });
    }

    private void merge(boolean before, List<JSONObject> more) {
        fetching = false;
        if (content == null || photos.isEmpty()) return;
        Set<String> seen = new HashSet<>();
        for (JSONObject f : photos) seen.add(f.optString("id"));
        for (JSONObject f : more) if (!seen.add(f.optString("id"))) {
            m.msg(Lang.t("图库已变化，请刷新"));
            return;
        }
        int y = m.scroll.getScrollY(), anchor = 0;
        for (int i = 0; i < tilesOnPage.size(); i++) if (tileY(i) <= y) anchor = i;
        int delta = tileY(anchor) - y;
        List<JSONObject> next = new ArrayList<>(photos);
        int shift = 0;
        if (before) {
            next.addAll(0, more);
            shift = more.size();
        } else next.addAll(more);
        if (next.size() > 600 && deck == null && !selection.active()) {
            if (before) next.subList(next.size() - 200, next.size()).clear();
            else {
                next.subList(0, 200).clear();
                shift = -200;
            }
        }
        skip -= shift;
        photos = next;
        if (deck != null) deck.extended(shift);
        render();
        reveal(anchor + shift, delta);
        if (device.active) device.markers.scan(photos);
    }

    static JSONObject dateArgs(JSONObject args) throws JSONException {
        long now = System.currentTimeMillis();
        return args
            .put("utcMinutes", TimeZone.getDefault().getOffset(now) / 60000)
            .put("today", date(now / 1000, "yyyy-MM-dd"));
    }

    static JSONObject calendar(Client client, String key) throws Exception {
        return client.call(dateArgs(new JSONObject().put("action", "calendar").put("mode", key)));
    }

    void filter(String key, String caption, String value) {
        jump = -1;
        source = key.equals("timeline") || key.equals("device") ? 0 : m.tab;
        mode = key;
        title = caption;
        param = value;
        skip = 0;
        load();
    }

    TextView loading() {
        TextView t = m.label(m.page, Lang.t("正在加载…"), 14, SECOND, false, 48);
        t.setGravity(C);
        m.pad(t, 20, 12, 20, 12);
        return t;
    }

    static List<JSONObject> media(JSONArray rows) {
        List<JSONObject> data = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject item = rows.optJSONObject(i);
            if (item != null && item.optString("kind").matches("image|video")) data.add(item);
        }
        return data;
    }

    JSONObject list(Client c, String kind, int offset, String query) throws Exception {
        JSONObject request = new JSONObject()
            .put("action", "list")
            .put("mode", kind)
            .put("skip", offset)
            .put("sort", "shot");
        if (kind.equals("period")) dateArgs(request.put("mode", "image").put("period", query));
        if (kind.matches("album|semantic|ocr|person|category|best")) request.put("parent", query);
        if (kind.equals("search")) request.put("search", query);
        return c.call(request);
    }

    void load() {
        leave();
        continuous = mode.matches(
            "device|image|video|timeline|period|album|semantic|ocr|person|category|best"
        );
        boolean local = mode.equals("device");
        child = !mode.equals("timeline") && !local;
        m.screen(source, title, child);
        m.menu("SlidersHorizontal", Lang.t("筛选与刷新"), v -> {
            if (local) device.filters(false);
            else filterSheet();
        });
        if (!child) device.switcher(local);
        if (mode.equals("album")) {
            SharedAlbum shared = new SharedAlbum(this, param);
            m.option(m.page, "Share2", Lang.t("共享与留言"), Lang.t("家人权限与只读链接"), v -> shared.open()
            );
        }
        photos = Collections.emptyList();
        client = null;
        if (local) {
            device.load(generation);
            return;
        }
        TextView wait = loading();
        String key = mode, q = param;
        int offset = skip;
        request(
            (c, g) -> {
                JSONObject result = list(c, key, offset, q);
                JSONArray buckets = new JSONArray();
                if (key.matches("timeline|image|video")) try {
                    buckets = calendar(c, key).getJSONArray("months");
                } catch (IOException ignored) {}
                JSONArray dates = buckets;
                List<JSONObject> images = media(result.getJSONArray("items"));
                ui(g, () -> {
                    wait.setVisibility(View.GONE);
                    client = c;
                    photos = images;
                    months = dates;
                    if (offset > 0 && images.isEmpty()) {
                        skip = 0;
                        jump = -1;
                        load();
                        return;
                    }
                    total = result.optInt("total");
                    draw();
                });
            },
            wait
        );
    }

    void filterSheet() {
        LinearLayout pane = m.col();
        m.label(pane, Lang.t("浏览方式"), 21, TEXT, true, 0);
        Dialog d = m.sheet(pane);
        selector(pane, d);
        monthPicker(pane, d);
        m.gap(pane, 10);
        String[][] filters = {
            { "Aperture", Lang.t("全部影像"), "timeline" },
            { "Image", Lang.t("照片"), "image" },
            { "Film", Lang.t("视频"), "video" },
            { "Heart", Lang.t("个人收藏"), "star" },
            { "RefreshCw", Lang.t("刷新当前页面"), "refresh" },
        };
        for (String[] f : filters) {
            LinearLayout line = m.option(pane, f[0], f[1], "", v -> {
                d.dismiss();
                if (f[2].equals("refresh")) load();
                else filter(f[2], f[1], "");
            });
            if (mode.equals(f[2])) line.setBackground(m.box(MIST, 15, 0));
        }
    }

    long time(JSONObject f) {
        return f.optLong("shot", f.optLong("created"));
    }

    String day(long t) {
        String day = date(t, "yyyyMMdd");
        long now = System.currentTimeMillis() / 1000;
        if (day.equals(date(now, "yyyyMMdd"))) return Lang.t("今天");
        if (day.equals(date(now - 86400, "yyyyMMdd"))) return Lang.t("昨天");
        return date(t, date(t, "yyyy").equals(date(now, "yyyy")) ? Lang.t("M月d日") : Lang.t("yyyy年M月d日"));
    }

    void selector(LinearLayout pane, Dialog dialog) {
        if (!child) m.option(pane, "FolderOpen", Lang.t("本机文件"), Lang.t("浏览文件夹，选择备份"), v -> {
            dialog.dismiss();
            m.localFiles();
        });
        if (!photos.isEmpty()) m.option(
            pane,
            "SquareCheckBig",
            Lang.t("选择多项"),
            Lang.t("也可以长按缩略图"),
            v -> {
                dialog.dismiss();
                if (!selection.active()) selection.start();
                selection.refresh();
            }
        );
        LinearLayout strip = m.add(pane, m.row(), 46, 14);
        strip.setBackground(m.box(SOFT, 16, HAIR));
        m.pad(strip, 3, 3, 3, 3);
        String[] icons = { "Columns2", "Grid2X2", "Grid3X3" }, names = {
            Lang.t("瀑布流"),
            Lang.t("网格"),
            Lang.t("紧凑"),
        };
        for (int i = 0; i < 3; i++) {
            int target = i;
            boolean on = i == density;
            LinearLayout cell = m.flex(strip, m.row(), F);
            cell.setGravity(C);
            cell.setSelected(on);
            if (on) cell.setBackground(m.box(PANEL, 13, 0));
            m.fit(cell, m.icon(icons[i], 16, on ? TEAL : SECOND), 16, 16);
            m.gap(cell, 5);
            m.fit(cell, m.single(names[i], 13, on ? TEAL : SECOND, on), W, F);
            m.click(cell, v -> {
                dialog.dismiss();
                change(target);
            });
        }
    }

    void change(int next) {
        if (next < 0 || next > 2 || next == density) return;
        density = next;
        m.prefs.edit().putInt("density", next).apply();
        if (content == null) return;
        content.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        int pos = m.scroll.getScrollY();
        int index = -1;
        for (int i = 0; i < anchors.size(); i++) if (
            anchors.get(i).getTop() + content.getTop() + anchors.get(i).getHeight() > pos
        ) {
            index = i;
            break;
        }
        // Match visible cells across layouts. Keep the current date section in view.
        Map<Integer, Rect> old = new HashMap<>();
        for (int i = 0; i < tilesOnPage.size(); i++) {
            View cell = (View) tilesOnPage.get(i).getParent();
            Rect bounds = new Rect(0, 0, cell.getWidth(), cell.getHeight());
            m.scroll.offsetDescendantRectToMyCoords(cell, bounds);
            if (bounds.bottom > pos && bounds.top < pos + m.scroll.getHeight()) old.put(i, bounds);
        }
        int section = index;
        int target = density;
        LinearLayout grid = content;
        render();
        grid
            .getViewTreeObserver()
            .addOnPreDrawListener(
                new ViewTreeObserver.OnPreDrawListener() {
                    public boolean onPreDraw() {
                        grid.getViewTreeObserver().removeOnPreDrawListener(this);
                        if (grid != content || density != target) return true;
                        if (pos > m.dp(80) && section >= 0 && section < anchors.size()) m.scroll.scrollTo(
                            0,
                            anchors.get(section).getTop() + grid.getTop()
                        );
                        loadVisible();
                        int y = m.scroll.getScrollY();
                        for (int i = 0; i < tilesOnPage.size(); i++) {
                            View cell = (View) tilesOnPage.get(i).getParent();
                            Rect end = new Rect(0, 0, cell.getWidth(), cell.getHeight());
                            m.scroll.offsetDescendantRectToMyCoords(cell, end);
                            if (end.bottom <= y || end.top >= y + m.scroll.getHeight()) continue;
                            Rect start = old.get(i);
                            if (start == null) {
                                cell.setAlpha(0f);
                                cell.setScaleX(.94f);
                                cell.setScaleY(.94f);
                            } else {
                                cell.setTranslationX(start.centerX() - end.centerX());
                                cell.setTranslationY(start.centerY() - end.centerY() + y - pos);
                                float scale = start.width() / (float) Math.max(1, end.width());
                                cell.setScaleX(scale);
                                cell.setScaleY(scale);
                            }
                            cell
                                .animate()
                                .translationX(0)
                                .translationY(0)
                                .scaleX(1)
                                .scaleY(1)
                                .alpha(1)
                                .setDuration(265)
                                .setInterpolator(
                                    new android.view.animation.PathInterpolator(.22f, .8f, .2f, 1)
                                )
                                .start();
                        }
                        return true;
                    }
                }
            );
    }

    void draw() {
        if (photos.isEmpty()) {
            LinearLayout blank = m.put(m.page, m.col(), F, W, 72, 24, 0);
            blank.setGravity(C);
            m.fit(blank, m.icon("Images", 46, TEAL), 46, 46);
            m.gap(blank, 17);
            m.fit(
                blank,
                m.text(child ? Lang.t("本页没有匹配的影像") : Lang.t("把第一张照片存进栖云"), 18, TEXT, true),
                W,
                W
            );
            m.gap(blank, 16);
            m.fit(
                blank,
                m.button(child ? Lang.t("返回") : Lang.t("选择本机文件"), true, v -> {
                    if (child) back();
                    else m.localFiles();
                }),
                164,
                46
            );
        } else {
            content = m.add(m.page, m.col(), W, 0);
            render();
            thumb = m.overlay(m.root, m.single("", 11, TEXT, true), 82, 34, RIGHT, 6, 0);
            thumb.setBackground(m.box(0xf9fffefa, 18, HAIR));
            thumb.setGravity(C);
            thumb.setAlpha(0);
            thumb.setOnTouchListener(
                new View.OnTouchListener() {
                    public boolean onTouch(View v, MotionEvent e) {
                        if (v.getAlpha() < .2f && draggingMonth < 0) return false;
                        switch (e.getActionMasked()) {
                            case MotionEvent.ACTION_DOWN:
                                v.animate().cancel();
                                v.setAlpha(1);
                                return true;
                            case MotionEvent.ACTION_MOVE:
                                float pct = Math.max(
                                    0,
                                    Math.min(
                                        1,
                                        (e.getRawY() - m.dp(90)) /
                                        Math.max(1, m.scroll.getHeight() - m.dp(180))
                                    )
                                );
                                if (months.length() > 1) {
                                    int dest = Math.round(pct * (months.length() - 1));
                                    if (dest != draggingMonth) v.performHapticFeedback(
                                        HapticFeedbackConstants.CLOCK_TICK
                                    );
                                    draggingMonth = dest;
                                    thumb.setText(monthLabel(dest));
                                    v.setTranslationY((pct - .5f) * (m.scroll.getHeight() - m.dp(194)));
                                } else m.scroll.scrollTo(
                                    0,
                                    (int) (pct * Math.max(0, m.page.getHeight() - m.scroll.getHeight()))
                                );
                                return true;
                            case MotionEvent.ACTION_CANCEL:
                            case MotionEvent.ACTION_UP:
                                int target = draggingMonth;
                                draggingMonth = -1;
                                v.animate().alpha(0).setStartDelay(700).setDuration(180).start();
                                if (e.getActionMasked() == MotionEvent.ACTION_UP) seekMonth(target);
                        }
                        return true;
                    }
                }
            );
        }
        if (continuous) {
            if (jump >= 0) {
                int pos = jump - skip;
                jump = -1;
                reveal(pos, 0);
            }
            if (skip > 0 && !photos.isEmpty()) {
                int gen = generation;
                content.postDelayed(
                    () -> {
                        if (gen == generation && m.scroll.getScrollY() < m.dp(640)) extend(true);
                    },
                    300
                );
            }
            return;
        }
        if (total > 200 || skip > 0) {
            LinearLayout nav = m.put(m.page, m.row(), F, 46, 15, 18, 0);
            if (skip > 0) m.flex(
                nav,
                m.button(Lang.t("上一页"), false, v -> {
                    skip -= 200;
                    load();
                }),
                F
            );
            TextView c = m.flex(
                nav,
                m.single(
                    (skip / 200 + 1) + " / " + Math.max(skip / 200 + 1, (total + 199) / 200),
                    13,
                    SECOND,
                    false
                ),
                F
            );
            c.setGravity(C);
            if (skip + 200 < total) m.flex(
                nav,
                m.button(Lang.t("下一页"), false, v -> {
                    skip += 200;
                    load();
                }),
                F
            );
        }
    }

    void onScroll(int y) {
        loadVisible();
        if (thumb == null || anchors.isEmpty() || draggingMonth >= 0) return;
        if (deck == null && continuous && !fetching) {
            if (y < m.dp(640) && skip > 0) extend(true);
            else if (
                y + m.scroll.getHeight() + m.dp(900) > m.page.getHeight() && skip + photos.size() < total
            ) extend(false);
        }
        String s = "";
        for (View v : anchors) {
            if (v.getTop() + content.getTop() > y + m.dp(150) && !s.isEmpty()) break;
            s = (String) v.getTag();
        }
        thumb.setText(s);
        thumb.animate().cancel();
        thumb.setAlpha(.96f);
        int height = m.scroll.getHeight();
        float fraction = y / (float) Math.max(1, m.page.getHeight() - height);
        thumb.setTranslationY((fraction - .5f) * (height - m.dp(194)));
        thumb.animate().alpha(0).setStartDelay(800).setDuration(220).start();
    }

    void loadVisible() {
        int h = m.scroll.getHeight(), y = m.scroll.getScrollY();
        if (h == 0 || content == null) return;
        for (int index = 0; index < tilesOnPage.size(); index++) {
            ImageView tile = tilesOnPage.get(index);
            View parent = (View) tile.getParent();
            if (parent == null || !(parent.getParent() instanceof View)) continue;
            int top = parent.getTop() + ((View) parent.getParent()).getTop() + content.getTop() - y;
            if (top < h * 1.6f && top + parent.getHeight() > -h * .6f) {
                if (tile.getTag() instanceof JSONObject) {
                    JSONObject item = (JSONObject) tile.getTag();
                    tile.setTag(null);
                    if (device.active) {
                        // Bind changing overlays only for tiles that are approaching the viewport.
                        FrameLayout frame = (FrameLayout) parent;
                        device.markers.bind(item, frame);
                        selection.bind(frame, item, index);
                        localThumbnail(item, tile, generation);
                    }
                    else if (item.optString("kind").equals("video")) poster(item, tile);
                    else loadImage(client, generation, item, tile, false);
                }
            }
        }
    }

    void localThumbnail(JSONObject item, ImageView tile, int gen) {
        String id = item.optString("id");
        Bitmap cached = cache.get(id);
        if (cached != null) {
            tile.setImageBitmap(cached);
            return;
        }
        device.io.execute(() -> {
            if (gen != generation) return;
            try {
                Bitmap image = DevicePhotos.read(m.getContentResolver(), item, false);
                ui(gen, () -> {
                    cache.put(id, image);
                    tile.setImageBitmap(image);
                    m.frost();
                });
            } catch (Exception ignored) {
                ui(gen, () -> tile.setImageResource(R.drawable.i_image));
            }
        });
    }

    void render() {
        content.removeAllViews();
        selection.resetViews();
        device.markers.clearViews();
        anchors.clear();
        tilesOnPage.clear();
        int i = 0;
        java.util.TimeZone zone = java.util.TimeZone.getDefault();
        while (i < photos.size()) {
            long t = time(photos.get(i));
            int first = i;
            long firstMillis = t * 1000;
            long key = Math.floorDiv(firstMillis + zone.getOffset(firstMillis), 86400000L);
            while (++i < photos.size()) {
                long ms = time(photos.get(i)) * 1000;
                if (Math.floorDiv(ms + zone.getOffset(ms), 86400000L) != key) break;
            }
            LinearLayout r = m.put(content, m.row(), F, 37, first == 0 ? 0 : 6, 15, 0);
            r.setTag(date(t, "yyyy · MM"));
            anchors.add(r);
            TextView dayTitle = m.fit(r, m.single(day(t), 17, TEXT, true), W, F);
            dayTitle.setMaxWidth(m.width() / 2);
            m.fitLabel(dayTitle, 15);
            m.gap(r, 7);
            TextView dayCount = m.flex(
                r,
                m.single(
                    (day(t).length() <= 2 ? date(t, Lang.t("M月d日")) + "  ·  " : "") +
                    Lang.count((i - first), " 项"),
                    12,
                    SECOND,
                    false
                ),
                F
            );
            m.fitLabel(dayCount, 11);
            if (first == 0 && device.active) device.permissionLink(r);
            selection.bindDay(r, first, i);
            mosaic(first, i);
        }
        selection.refresh();
        content.post(this::loadVisible);
        m.frost();
    }

    void mosaic(int from, int end) {
        int count = density == 0 ? 2 : density == 1 ? 3 : 5;
        if (density == 0 && m.width() > m.dp(560)) count += 2;
        int gap = m.dp(density == 0 ? 3 : 1.5f), side = m.dp(density == 0 ? 4 : 2);
        int w = (m.width() - side * 2 - (count - 1) * gap) / count;
        int[] heights = new int[count];
        FrameLayout tiles = new FrameLayout(m);
        for (int i = from; i < end; i++) {
            final int index = i;
            JSONObject f = photos.get(i);
            boolean video = f.optString("kind").equals("video");
            int col = density == 0 ? 0 : (i - from) % count;
            if (density == 0) for (int j = 1; j < count; j++) if (heights[j] < heights[col]) col = j;
            JSONObject meta = f.optJSONObject("meta");
            float ratio = meta == null
                ? 1
                : meta.optInt("height") / (float) Math.max(1, meta.optInt("width"));
            int h = density == 0
                ? Math.round(w * (video ? .75f : Math.max(.71f, Math.min(1.46f, ratio))))
                : w;
            FrameLayout tile = new FrameLayout(m);
            tile.setBackground(m.box(SOFT, density == 0 ? 9 : 3, 0));
            tile.setClipToOutline(true);
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(w, h);
            p.leftMargin = side + col * (w + gap);
            p.topMargin = density == 0 ? heights[col] : ((i - from) / count) * (w + gap);
            heights[col] += h + gap;
            tiles.addView(tile, p);
            tile.setContentDescription(f.optString("name"));
            tile.setClipChildren(true);
            tile.setFocusable(true);
            ImageView im = m.overlay(tile, new ImageView(m), F, F, C, 0, 0);
            im.setScaleType(ImageView.ScaleType.CENTER_CROP);
            tilesOnPage.add(im);
            im.setTag(f);
            if (video) {
                im.setBackground(m.fade(0xff628c91, 0xff304f55, 0));
                String duration = durations.get(f.optString("id"));
                TextView mark = m.overlay(
                    tile,
                    m.single(duration == null ? "--:--" : duration, density == 2 ? 10 : 11, LIGHT, true),
                    W,
                    19,
                    Gravity.BOTTOM | Gravity.RIGHT,
                    5,
                    5
                );
                mark.setTag("time");
                mark.setBackground(m.box(0xb0000000, 9, 0));
                m.pad(mark, 6, 0, 6, 0);
            }
            if (f.optBoolean("star")) {
                m
                    .overlay(tile, new View(m), F, 38, Gravity.BOTTOM, 0, 0)
                    .setBackground(m.fade(0, 0x66000000, 0));
                m.overlay(tile, m.icon("Heart", 16, SUN), 16, 16, Gravity.LEFT | Gravity.BOTTOM, 8, 7);
            }
            if (!device.active) selection.bind(tile, f, index);
        }
        int max = 0;
        for (int n : heights) max = Math.max(max, n);
        content.addView(tiles, new LinearLayout.LayoutParams(F, max));
    }

    void local(DevicePhotos index) {
        localIndex = index;
        months = index.months;
    }

    void explore() {
        leave();
        source = 1;
        m.screen(1, Lang.t("探索"), false);
        m.top.explore();
        m.menu("RefreshCw", Lang.t("刷新"), v -> explore());
        TextView wait = loading();
        request(
            (c, g) -> {
                JSONObject cal = calendar(c, "image");
                boolean lite = "router".equals(cal.optString("profile"));
                JSONArray stories = lite
                    ? new JSONArray()
                    : c.call(dateArgs(new JSONObject().put("action", "stories"))).getJSONArray("stories");
                JSONArray dates = cal.getJSONArray("months");
                List<JSONObject> images = new ArrayList<>();
                if (!cal.isNull("today")) images.add(cal.getJSONObject("today"));
                for (int i = 0; i < dates.length(); i++) images.add(dates.getJSONObject(i));
                List<JSONObject> locations = lite ? null : locations(c, g);
                JSONArray albums = c.call(new JSONObject().put("action", "summary")).getJSONArray("albums");
                ui(g, () -> {
                    wait.setVisibility(View.GONE);
                    client = c;
                    discover(images, locations, albums, stories);
                });
            },
            wait
        );
    }

    void subhead(String title, int top) {
        m.put(m.page, m.text(title, 19, TEXT, true), F, 33, top, 17, 0);
    }

    List<JSONObject> locations(Client c, int g) throws Exception {
        List<JSONObject> locations = new ArrayList<>();
        while (g == generation) {
            JSONObject batch = list(c, "located", locations.size(), "");
            List<JSONObject> points = media(batch.getJSONArray("items"));
            if (points.isEmpty()) break;
            locations.addAll(points);
            if (locations.size() >= batch.optInt("total")) break;
        }
        return locations;
    }

    void drawMap(LinearLayout box, List<JSONObject> places) {
        box.removeAllViews();
        m.put(box, new Atlas(m, places, this::subset), F, 196, 8, 15, 0);
        if (places.isEmpty()) m.put(
            box,
            m.text(Lang.t("带有拍摄坐标的原图将显示在这里"), 12, SECOND, false),
            F,
            W,
            8,
            17,
            0
        );
    }

    void discover(List<JSONObject> images, List<JSONObject> places, JSONArray albums, JSONArray stories) {
        if (places != null) {
            m.option(m.page, "Search", Lang.t("人物与智能搜索"), Lang.t("查找人物、画面与照片中的文字"), v ->
                new Vision(this).open()
            );
            m.option(m.page, "Images", Lang.t("智能整理"), Lang.t("每日优选、智能分类与相似照片"), v ->
                new Curation(this).open(0)
            );
            Story.shelf(this, client, stories);
        }
        subhead(Lang.t("按月浏览"), 14);
        HorizontalScrollView strip = m.add(m.page, new HorizontalScrollView(m), 172, 9);
        strip.setHorizontalScrollBarEnabled(false);
        LinearLayout line = m.row();
        m.pad(line, 15, 0, 6, 0);
        strip.addView(line);
        for (JSONObject f : images) {
            String key = f.optString("key");
            boolean today = "today".equals(key);
            String month = today
                ? Lang.t("那年今日")
                : Lang.en()
                    ? Lang.month(Integer.parseInt(key.substring(5)))
                    : Integer.parseInt(key.substring(5)) + Lang.t(" 月的光影");
            String heading = today
                ? month
                : Lang.en()
                    ? month + " " + key.substring(0, 4)
                    : key.substring(0, 4) + Lang.t("年") + Integer.parseInt(key.substring(5)) + Lang.t("月");
            FrameLayout card = m.fit(
                line,
                new FrameLayout(m),
                Math.min(300, m.getResources().getConfiguration().screenWidthDp - 76),
                F
            );
            card.setBackground(m.box(PANEL, 20, 0));
            card.setClipToOutline(true);
            ImageView cover = m.overlay(card, new ImageView(m), F, F, C, 0, 0);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cover.setTag(f);
            m.overlay(card, new View(m), F, F, C, 0, 0).setBackground(m.fade(0x08000000, 0xc8000000, 0));
            m.overlay(
                card,
                m.single(
                    (today ? Lang.t("往年同日") : key.substring(0, 4) + (Lang.en() ? "" : Lang.t(" 年"))) +
                    "   /   " +
                    Lang.count(f.optInt("count"), " 张"),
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
            m.overlay(card, m.single(month, 24, LIGHT, true), W, 36, Gravity.BOTTOM, 16, 13);
            m.overlay(
                card,
                m.icon("ArrowUpRight", 20, LIGHT),
                20,
                20,
                Gravity.RIGHT | Gravity.BOTTOM,
                16,
                20
            );
            card.setOnClickListener(v -> filter("period", heading, key));
            m.gap(line, 10);
        }
        final int version = generation;
        Runnable covers = () -> {
            if (generation != version) return;
            for (int i = 0; i < line.getChildCount(); i++) {
                View child = line.getChildAt(i);
                if (
                    !(child instanceof FrameLayout) ||
                    child.getRight() < strip.getScrollX() - strip.getWidth() ||
                    child.getLeft() > strip.getScrollX() + strip.getWidth() * 2
                ) continue;
                ImageView img = (ImageView) ((FrameLayout) child).getChildAt(0);
                if (img.getTag() instanceof JSONObject) {
                    JSONObject cover = (JSONObject) img.getTag();
                    img.setTag(null);
                    loadImage(client, version, cover, img, false);
                }
            }
        };
        strip.setOnScrollChangeListener((v, x, y, ox, oy) -> covers.run());
        strip.post(covers);
        if (images.isEmpty()) {
            strip.setVisibility(View.GONE);
            m.put(
                m.page,
                m.text(Lang.t("备份照片后，会按月份整理回忆。"), 14, SECOND, false),
                F,
                W,
                8,
                18,
                0
            );
        }
        m.top.setFootprint(m.put(m.page, m.text(Lang.t("拍摄足迹"), 19, TEXT, true), F, 33, 18, 17, 0));
        LinearLayout mapBox = m.add(m.page, m.col(), W, 0);
        if (places != null) drawMap(mapBox, places);
        else {
            m.option(
                mapBox,
                "MapPin",
                Lang.t("加载拍摄足迹"),
                Lang.t("轻量模式仅在查看时读取照片位置"),
                v -> {
                    mapBox.removeAllViews();
                    TextView progress = m.put(
                        mapBox,
                        m.text(Lang.t("正在读取足迹…"), 14, SECOND, false),
                        F,
                        W,
                        8,
                        17,
                        0
                    );
                    request(
                        (c, g) -> {
                            List<JSONObject> points = locations(c, g);
                            ui(g, () -> drawMap(mapBox, points));
                        },
                        progress
                    );
                }
            );
        }
        subhead(Lang.t("我的相册"), 17);
        LinearLayout books = m.put(m.page, m.col(), F, W, 4, 16, 0);
        for (int i = 0; i < albums.length(); i++) {
            JSONObject a = albums.optJSONObject(i);
            LinearLayout r = m.add(books, m.row(), 64, 0);
            String id = a.optString("cover", "");
            ImageView cover = m.fit(r, m.icon("Album", 22, SECOND), 49, 49);
            cover.setBackground(m.box(PANEL, 10, 0));
            cover.setClipToOutline(true);
            if (id.length() == 64) {
                cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
                try {
                    loadImage(client, generation, new JSONObject().put("id", id), cover, false);
                } catch (JSONException ignored) {}
            }
            m.gap(r, 13);
            LinearLayout title = m.flex(r, m.col(), W);
            m.add(title, m.single(a.optString("name"), 15, TEXT, true), 23, 0);
            String role = a.optString("role", "owner");
            String hint = role.equals("owner")
                ? (a.optInt("people") > 0
                        ? Lang.t("已共享 · ") + Lang.count(a.optInt("people"), " 位家人")
                        : Lang.t("我的相册"))
                : a.optString("creator") +
                " · " +
                (role.equals("editor") ? Lang.t("可投稿") : Lang.t("只读"));
            m.add(title, m.single(hint, 12, SECOND, false), 18, 2);
            m.fit(r, m.single(a.optInt("total") + "", 13, SECOND, false), W, F);
            m.gap(r, 8);
            m.fit(r, m.icon("ChevronRight", 16, DIM), 16, 16);
            m.click(r, v -> {
                ownedAlbum = role.equals("owner") ? a.optString("id") : "";
                filter("album", a.optString("name"), a.optString("id"));
            });
        }
        m.option(books, "Album", Lang.t("新建相册"), Lang.t("创建后可以邀请家人"), v ->
            new SharedAlbum(this, "").create()
        );
    }

    void subset(List<JSONObject> entries, String name) {
        leave();
        child = true;
        source = 1;
        m.screen(1, name, true);
        photos = entries;
        skip = 0;
        total = entries.size();
        draw();
    }

    // Read a bounded set of ranges to avoid transferring a movie just for a poster.
    private void poster(JSONObject f, ImageView tile) {
        String id = f.optString("id");
        Client c = client;
        int gen = generation;
        if (!id.matches("[0-9a-f]{64}")) return;
        Bitmap cached = cache.get(id);
        if (cached != null) {
            tile.setImageBitmap(cached);
            if (durations.containsKey(id)) return;
        }
        boolean metered = m.getSystemService(android.net.ConnectivityManager.class).isActiveNetworkMetered();
        io.execute(() -> {
            if (gen != generation) return;
            boolean needsFrame = cached == null;
            if (needsFrame) {
                HttpURLConnection conn = null;
                try {
                    conn = (HttpURLConnection) new URL(c.base + "/thumb/" + id).openConnection();
                    conn.setInstanceFollowRedirects(false);
                    conn.setRequestProperty("Authorization", "Bearer " + c.token);
                    conn.setConnectTimeout(7000);
                    conn.setReadTimeout(15000);
                    if (conn.getResponseCode() == 200) {
                        try (InputStream in = conn.getInputStream()) {
                            Bitmap b = BitmapFactory.decodeStream(in);
                            if (b != null) {
                                cache.put(id, b);
                                ui(gen, () -> tile.setImageBitmap(b));
                                needsFrame = false;
                            }
                        }
                    } else if (conn.getResponseCode() != 415) return;
                } catch (Exception ignored) { return; }
                finally { if (conn != null) conn.disconnect(); }
            }
            if (metered || generation != gen) return;
            android.media.MediaMetadataRetriever media = new android.media.MediaMetadataRetriever();
            try {
                media.setDataSource(
                    new android.media.MediaDataSource() {
                        int left = 2 * 1024 * 1024;
                        long start = -1;
                        byte[] chunk = new byte[128 * 1024];
                        int len = 0;

                        public long getSize() {
                            return f.optLong("size");
                        }

                        public void close() {}

                        public int readAt(long pos, byte[] out, int off, int size) throws IOException {
                            if (pos < 0 || pos >= getSize() || generation != gen) return -1;
                            if (pos < start || pos >= start + len) {
                                if (left <= 0) return -1;
                                HttpURLConnection con = (HttpURLConnection) new URL(
                                    c.base + "/file/" + id
                                ).openConnection();
                                con.setInstanceFollowRedirects(false);
                                con.setConnectTimeout(4000);
                                con.setReadTimeout(5000);
                                con.setRequestProperty("Authorization", "Bearer " + c.token);
                                con.setRequestProperty(
                                    "Range",
                                    "bytes=" + pos + "-" + Math.min(getSize() - 1, pos + chunk.length - 1)
                                );
                                try {
                                    if (con.getResponseCode() != 206) return -1;
                                    try (InputStream in = con.getInputStream()) {
                                        start = pos;
                                        len = 0;
                                        int n;
                                        while (
                                            len < chunk.length &&
                                            (n = in.read(chunk, len, chunk.length - len)) > 0
                                        ) len += n;
                                        left -= len;
                                        if (len == 0) return -1;
                                    }
                                } finally {
                                    con.disconnect();
                                }
                            }
                            int i = (int) (pos - start), n = Math.min(size, len - i);
                            System.arraycopy(chunk, i, out, off, n);
                            return n;
                        }
                    }
                );
                String raw = media.extractMetadata(
                    android.media.MediaMetadataRetriever.METADATA_KEY_DURATION
                );
                if (raw != null) {
                    String stamp = Movie.stamp(Long.parseLong(raw));
                    ui(gen, () -> {
                        durations.put(id, stamp);
                        if (tile.getParent() instanceof ViewGroup) {
                            TextView time = ((ViewGroup) tile.getParent()).findViewWithTag("time");
                            if (time != null) time.setText(stamp);
                        }
                    });
                }
                if (needsFrame && Build.VERSION.SDK_INT >= 27) {
                    Bitmap frame = media.getScaledFrameAtTime(
                        0,
                        android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        420,
                        420
                    );
                    if (frame != null) {
                        cache.put(id, frame);
                        ui(gen, () -> tile.setImageBitmap(frame));
                        if (f.optBoolean("mine") && f.optBoolean("coverV1") && generation == gen) {
                            Covers repair = new Covers(c);
                            repair.append(frame, id, f.optString("hash"), 320);
                            repair.flush();
                        }
                    }
                }
            } catch (Exception ignored) {} finally {
                try {
                    media.release();
                } catch (Exception ignored) {}
            }
        });
    }

    void openResult(Client c, JSONObject item) {
        leave();
        child = true;
        source = m.tab;
        client = c;
        m.screen(source, Lang.t("搜索结果"), true);
        photos = Collections.singletonList(item);
        skip = 0;
        total = 1;
        draw();
        preview(0);
    }

    void loadImage(Client c, int gen, JSONObject f, ImageView tile, boolean full) {
        String id = f.optString("id");
        if (!id.matches("[0-9a-f]{64}")) return;
        Bitmap cached = cache.get(id);
        tile.clearColorFilter();
        if (cached != null) {
            tile.setImageBitmap(cached);
            if (!full) return;
        }
        io.execute(() -> {
            if (gen != generation) return;
            try {
                JSONObject meta = f.optJSONObject("meta");
                int n = meta == null ? 0 : Math.max(meta.optInt("width"), meta.optInt("height"));
                boolean original = full && n > 0 && n <= 20000;
                HttpURLConnection conn = (HttpURLConnection) new URL(
                    c.base + (original ? "/file/" : "/thumb/") + id
                ).openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("Authorization", "Bearer " + c.token);
                conn.setConnectTimeout(7000);
                conn.setReadTimeout(30000);
                try (InputStream in = conn.getInputStream()) {
                    BitmapFactory.Options opt = new BitmapFactory.Options();
                    opt.inSampleSize = 1;
                    if (!original) opt.inPreferredConfig = Bitmap.Config.RGB_565;
                    while (original && n / opt.inSampleSize > 2048) opt.inSampleSize *= 2;
                    Bitmap img = BitmapFactory.decodeStream(in, null, opt);
                    if (img == null) throw new IOException();
                    if (!full) cache.put(id, img);
                    ui(gen, () -> {
                        tile.setImageBitmap(img);
                        if (!full) {
                            tile.setAlpha(0f);
                            tile.animate().alpha(1).setDuration(175).withEndAction(m::frost).start();
                        }
                    });
                } finally {
                    conn.disconnect();
                }
            } catch (Exception e) {
                ui(gen, () -> {
                    if (full) m.msg(Lang.t("无法预览，可点下载保存原件"));
                    else {
                        tile.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                        tile.setImageDrawable(m.icon("Image", 24, DIM).getDrawable());
                    }
                });
            }
        });
    }

    void details(JSONObject f) {
        LinearLayout panel = m.col();
        m.label(panel, date(time(f), Lang.t("yyyy年M月d日  HH:mm")), 21, TEXT, true, 0);
        m.label(panel, f.optString("name"), 14, SECOND, false, 7);
        if (device.active) m.label(panel, Lang.t("本地相册  ·  ") + f.optString("album"), 13, TEAL, false, 6);
        JSONObject meta = f.optJSONObject("meta");
        m.gap(panel, 12);
        if (meta != null) {
            if (meta.has("camera")) m.option(
                panel,
                "Camera",
                meta.optString("camera"),
                meta.optString("lens"),
                null
            );
            List<String> fields = new ArrayList<>();
            if (meta.has("focal")) fields.add(meta.optString("focal") + " mm");
            if (meta.has("f")) fields.add("ƒ/" + meta.optString("f").replaceFirst("^[fF]/?", ""));
            if (meta.has("exposure")) fields.add(meta.optString("exposure") + " s");
            if (meta.has("iso")) fields.add("ISO " + meta.optString("iso"));
            if (!fields.isEmpty()) m.label(panel, String.join("   ·   ", fields), 13, TEAL, false, 4);
            if (meta.has("lat")) m.option(
                panel,
                "MapPin",
                Lang.t("拍摄坐标"),
                String.format(Locale.ROOT, "%.5f, %.5f", meta.optDouble("lat"), meta.optDouble("lon")),
                null
            );
        }
        m.option(
            panel,
            "Image",
            Lang.t("原件"),
            (meta != null && meta.has("width")
                    ? meta.optInt("width") + " × " + meta.optInt("height") + "  ·  "
                    : "") +
            m.bytes(f.optLong("size")),
            null
        );
        if (!f.isNull("hash")) {
            m.label(panel, "SHA-256", 12, TEXT, true, 12);
            TextView hash = m.label(panel, f.optString("hash"), 12, SECOND, false, 8);
            hash.setTypeface(Typeface.MONOSPACE);
            hash.setTextIsSelectable(true);
        }
        m.sheet(panel);
    }

    void remove(JSONObject item) {
        ArrayList<JSONObject> left = new ArrayList<>(photos);
        if (!left.remove(item)) return;
        photos = left;
        total = Math.max(0, total - 1);
        if (left.isEmpty()) {
            if (skip >= 200) {
                skip -= 200;
                load();
            } else if (!back()) home();
        } else if (!child || total >= 200) load();
        else render();
    }

    void preview(int idx) {
        if (deck != null || idx < 0 || idx >= photos.size()) return;
        deck = new Preview(this, client, idx);
        deck.open();
    }

    boolean canScale() {
        return deck == null && content != null && !anchors.isEmpty();
    }
}
