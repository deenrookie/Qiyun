package cn.qiyun.home;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.text.*;
import android.util.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

public final class LocalFiles extends Ui {

    static final int TREE = 41, PICK = 42;
    static final String[] columns = {
        Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE,
        Document.COLUMN_SIZE,
        Document.COLUMN_LAST_MODIFIED,
        Document.COLUMN_DOCUMENT_ID,
    };
    static final String[] kinds = { "全部", "图片", "视频", "文档", "其他" };
    final ExecutorService files = Executors.newSingleThreadExecutor(), thumbs = Executors.newFixedThreadPool(
        3
    );
    final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(12 * 1024 * 1024) {
        protected int sizeOf(String key, Bitmap b) {
            return b.getByteCount();
        }
    };
    final LinkedHashMap<Uri, Entry> chosen = new LinkedHashMap<>();
    final ArrayList<Entry> path = new ArrayList<>(), entries = new ArrayList<>(), visible = new ArrayList<>();
    final Rows adapter = new Rows();
    final TextView[] chips = new TextView[kinds.length];
    SharedPreferences prefs;
    Uri tree;
    LinearLayout browser, intro, footer, bar;
    TextView title, where, all, total, send, empty, reviewLink;
    ProgressBar transferLine;
    ImageView back, more;
    EditText query;
    ListView list;
    int filter, generation;
    boolean reviewing, loading;
    private String openedSession;
    static final int UNKNOWN = 0, MISSING = 1, SAVED = 2, UNREADABLE = 3;
    final TextView[] states = new TextView[3];
    final ExecutorService checks = Executors.newSingleThreadExecutor();
    Future<?> scan;
    int stateFilter, unresolved;
    final LruCache<String, Backup.Fingerprint> fingerprints = new LruCache<>(12000);
    long pendingSize;
    boolean photos, checking, offline, paused, asking;
    String album = "";
    TextView photoTab, fileTab, access;
    LinearLayout tabs, albumBar, statusBar;
    HorizontalScrollView typeStrip, albumStrip;
    GridView grid;
    LinearLayout permission;
    final ArrayList<Entry> pending = new ArrayList<>();
    final Tiles tiles = new Tiles();

    static final class Entry {

        final String name, mime;
        final Uri uri;
        final long size, modified;
        final boolean directory;
        final int kind;
        final Backup.Item item;
        String album = "", signature;
        int state;

        Entry(Uri uri, String name, String mime, long size, long modified, List<String> path, String album) {
            this.uri = uri;
            this.name = name;
            this.mime = mime == null ? "image/*" : mime;
            this.size = size;
            this.modified = modified;
            this.album = album;
            directory = false;
            kind = 1;
            item = new Backup.Item(uri, name, path, modified);
        }

        Entry(Uri uri, Cursor c, List<String> folders, String type) {
            this.uri = uri;
            int n = c.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME), t = c.getColumnIndex(
                Document.COLUMN_MIME_TYPE
            );
            int sz = c.getColumnIndex(Document.COLUMN_SIZE), mod = c.getColumnIndex(
                Document.COLUMN_LAST_MODIFIED
            );
            name = c.isNull(n) ? Lang.t("未命名文件") : c.getString(n);
            mime = t < 0 || c.isNull(t) ? (type == null ? "application/octet-stream" : type) : c.getString(t);
            size = sz < 0 || c.isNull(sz) ? -1 : c.getLong(sz);
            modified = mod < 0 ? 0 : c.getLong(mod);
            directory = Document.MIME_TYPE_DIR.equals(mime);
            kind = directory
                ? 0
                : mime.startsWith("image/")
                    ? 1
                    : mime.startsWith("video/")
                        ? 2
                        : mime.startsWith("text/") ||
                            mime.contains("pdf") ||
                            mime.contains("office") ||
                            name
                                .toLowerCase(Locale.ROOT)
                                .matches(".*\\.(docx?|xlsx?|pptx?|md|csv|txt|rtf|pdf)")
                            ? 3
                            : 4;
            item = new Backup.Item(uri, name, folders, modified);
        }
    }

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = Client.prefs(this);
        openedSession = prefs.getString("secret", null);
        if (!prefs.contains("secret")) {
            finish();
            return;
        }
        getWindow().setStatusBarColor(PAPER);
        getWindow().setNavigationBarColor(PAPER);
        LinearLayout body = col();
        body.setBackgroundColor(PAPER);
        setContentView(body);
        bar = add(body, row(), 64, 0);
        pad(bar, 6, 0, 10, 0);
        back = fit(bar, action("ChevronLeft", Lang.t("返回"), 23, 44, TEXT, v -> onBackPressed()), 44, 44);
        title = flex(bar, single(Lang.t("本机文件"), 22, TEXT, true), F);
        fit(bar, action("RefreshCw", Lang.t("刷新本机和云端状态"), 19, 42, SECOND, v -> reload()), 42, 42);
        gap(bar, 3);
        more = fit(bar, action("Plus", Lang.t("选择其他文件或文件夹"), 21, 44, TEXT, v -> sources()), 44, 44);
        more.setBackground(box(PANEL, 22, HAIR));
        tabs = put(body, row(), F, 43, 0, 16, 0);
        tabs.setBackground(box(PANEL, 16, HAIR));
        pad(tabs, 4, 4, 4, 4);
        photoTab = flex(tabs, single(Lang.t("手机相册"), 14, TEXT, true), F);
        fileTab = flex(tabs, single(Lang.t("文件夹"), 14, TEXT, true), F);
        photoTab.setGravity(C);
        fileTab.setGravity(C);
        click(photoTab, v -> switchTo(true));
        click(fileTab, v -> switchTo(false));
        permission = put(body, col(), F, 0, 0, 0, 1);
        permission.setGravity(C);
        pad(permission, 26, 4, 26, 36);
        ImageView pic = fit(permission, icon("Images", 40, TEAL), 80, 80);
        pic.setBackground(box(MIST, 26, HAIR));
        pad(pic, 19, 19, 19, 19);
        label(permission, Lang.t("看看手机里的照片"), 22, TEXT, true, 20).setGravity(C);
        TextView message = label(
            permission,
            Lang.t("按相机、截图、微信等相册浏览照片，\n核对哪些还没备份。"),
            14,
            SECOND,
            false,
            10
        );
        message.setGravity(C);
        message.setLineSpacing(dp(4), 1);
        add(permission, button(Lang.t("允许访问照片"), true, v -> ask()), 50, 24);
        add(permission, button(Lang.t("选择文件夹"), false, v -> pick(TREE)), 48, 10);
        label(permission, Lang.t("只读取授权内容，扫描不会上传照片"), 12, SECOND, false, 13).setGravity(C);
        intro = put(body, col(), F, 0, 0, 0, 1);
        intro.setGravity(C);
        pad(intro, 26, 0, 26, 44);
        ImageView icon = fit(intro, icon("FolderOpen", 38, TEAL), 78, 78);
        icon.setBackground(box(MIST, 26, HAIR));
        pad(icon, 19, 19, 19, 19);
        label(intro, Lang.t("从手机挑选文件"), 22, TEXT, true, 20).setGravity(C);
        TextView tip = label(
            intro,
            Lang.t("授权一个文件夹，预览并勾选要备份的内容。\n也可以直接从系统选择多个文件。"),
            14,
            SECOND,
            false,
            10
        );
        tip.setLineSpacing(dp(4), 1);
        tip.setGravity(C);
        add(intro, button(Lang.t("浏览文件夹"), true, v -> pick(TREE)), 50, 28);
        add(intro, button(Lang.t("直接选择文件"), false, v -> pick(PICK)), 50, 12);
        label(intro, Lang.t("只读访问  ·  不会开启自动备份"), 12, SECOND, false, 18).setGravity(C);
        browser = put(body, col(), F, 0, 0, 0, 1);
        LinearLayout search = put(browser, row(), F, 42, 12, 16, 0);
        search.setBackground(box(PANEL, 14, HAIR));
        pad(search, 13, 0, 0, 0);
        fit(search, icon("Search", 18, SECOND), 18, 18);
        gap(search, 6);
        query = flex(search, new EditText(this), F);
        query.setSingleLine();
        query.setTextSize(14);
        query.setBackground(null);
        query.setTextColor(TEXT);
        query.setHintTextColor(SECOND);
        query.setHint(Lang.t("搜索当前文件夹"));
        query.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        query.addTextChangedListener(
            new TextWatcher() {
                public void beforeTextChanged(CharSequence s, int a, int b, int c) {}

                public void onTextChanged(CharSequence s, int a, int b, int c) {}

                public void afterTextChanged(Editable e) {
                    applyFilter();
                }
            }
        );
        fit(search, action("X", Lang.t("清除搜索"), 16, 42, SECOND, v -> query.setText("")), 42, 42);
        HorizontalScrollView strip = add(browser, new HorizontalScrollView(this), 38, 12);
        typeStrip = strip;
        strip.setHorizontalScrollBarEnabled(false);
        LinearLayout row = row();
        strip.addView(row);
        gap(row, 16);
        for (int i = 0; i < chips.length; i++) {
            int k = i;
            TextView chip = chips[i] = fit(row, single(Lang.t(kinds[i]), 13, TEXT, false), 58, 34);
            chip.setGravity(C);
            click(chip, v -> {
                filter = k;
                applyFilter();
            });
            gap(row, 7);
        }
        albumStrip = add(browser, new HorizontalScrollView(this), 38, 10);
        albumStrip.setHorizontalScrollBarEnabled(false);
        albumBar = row();
        albumStrip.addView(albumBar);
        access = put(
            browser,
            single(Lang.t("仅可见已授权照片  ·  调整权限  ›"), 12, TEAL, false),
            F,
            31,
            0,
            16,
            0
        );
        click(access, v -> ask());
        statusBar = put(browser, row(), F, 35, 7, 16, 0);
        for (int i = 0; i < states.length; i++) {
            int k = i;
            if (i > 0) gap(statusBar, 4);
            TextView chip = states[i] = flex(statusBar, single("", 13, TEXT, true), F);
            chip.setGravity(C);
            click(chip, v -> {
                stateFilter = k;
                applyFilter();
            });
        }
        LinearLayout crumbs = put(browser, row(), F, 39, 0, 16, 0);
        where = flex(crumbs, single("", 13, SECOND, false), F);
        where.setEllipsize(TextUtils.TruncateAt.START);
        click(where, v -> {
            if (offline) reload();
            else if (!photos && !reviewing && path.size() > 1) onBackPressed();
        });
        all = fit(crumbs, single("", 13, TEAL, true), W, F);
        click(all, v -> toggleAll());
        FrameLayout stage = put(browser, new FrameLayout(this), F, 0, 0, 0, 1);
        list = overlay(stage, new ListView(this), F, F, C, 0, 0);
        list.setDivider(null);
        list.setVerticalScrollBarEnabled(false);
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, v, i, id) -> {
            if (loading || i >= visible.size()) return;
            Entry e = visible.get(i);
            if (e.directory) {
                path.add(e);
                changeDirectory();
            } else toggle(e);
        });
        list.setOnItemLongClickListener((parent, v, i, id) -> {
            if (i < visible.size() && !visible.get(i).directory) preview(visible.get(i));
            return true;
        });
        grid = overlay(stage, new GridView(this), F, F, C, 0, 0);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(dp(94));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(dp(4));
        grid.setVerticalSpacing(dp(4));
        pad(grid, 10, 1, 10, 8);
        grid.setClipToPadding(false);
        grid.setVerticalScrollBarEnabled(false);
        grid.setAdapter(tiles);
        grid.setOnItemClickListener((p, v, i, id) -> {
            if (i < visible.size()) preview(visible.get(i));
        });
        grid.setOnItemLongClickListener((p, v, i, id) -> {
            if (i < visible.size()) toggle(visible.get(i));
            return true;
        });
        empty = overlay(stage, text("", 14, SECOND, false), F, W, C, 0, 0);
        empty.setGravity(C);
        pad(empty, 20, 10, 20, 10);
        transferLine = add(body, TransferCard.progress(this), 6, 0);
        transferLine.setVisibility(View.GONE);
        footer = add(body, row(), 88, 0);
        footer.setBackgroundColor(PANEL);
        pad(footer, 18, 9, 16, 13);
        LinearLayout summary = flex(footer, col(), W);
        total = add(summary, single("", 15, TEXT, true), 23, 0);
        reviewLink = add(summary, single("", 12, TEAL, false), 20, 2);
        click(summary, v -> {
            if (chosen.isEmpty() && showingTransfer) startActivity(BackupService.queueIntent(this));
            else if (!loading && !chosen.isEmpty() && (tree != null || photos)) review(!reviewing);
        });
        send = fit(
            footer,
            button(Lang.t("备份所选"), true, v -> {
                if (prefs.getBoolean("queuePaused", false) || (Backup.active.get() && !chosen.isEmpty()))
                    startActivity(BackupService.queueIntent(this));
                else if (Backup.active.get()) {
                    BackupPlan plan = Backup.preparation;
                    if (plan != null) plan.cancel();
                    else BackupService.pause(this);
                    transferFooter();
                }
                else if (chosen.isEmpty()) oneTap();
                else confirm();
            }),
            124,
            48
        );
        String saved = prefs.getString("browseTree", prefs.getString("dir", ""));
        if (!saved.isEmpty()) tree = Uri.parse(saved);
        photos = PhotoLibrary.allowed(this) || tree == null;
        reload();
    }

    boolean inPhotos() {
        return photos && !reviewing;
    }

    void display() {
        boolean grant = inPhotos() && !PhotoLibrary.allowed(this);
        boolean start = !photos && tree == null && !reviewing;
        boolean show = !start && !grant;
        permission.setVisibility(grant ? View.VISIBLE : View.GONE);
        intro.setVisibility(start ? View.VISIBLE : View.GONE);
        browser.setVisibility(show ? View.VISIBLE : View.GONE);
        footer.setVisibility(show ? View.VISIBLE : View.GONE);
        more.setVisibility(View.VISIBLE);
        title.setText(reviewing ? Lang.t("已选文件") : Lang.t("本机文件"));
        query.setHint(
            reviewing ? Lang.t("搜索已选文件") : photos ? Lang.t("搜索照片名称") : Lang.t("搜索当前文件夹")
        );
        tabs.setVisibility(reviewing ? View.GONE : View.VISIBLE);
        photoTab.setTextColor(photos ? TEXT : SECOND);
        fileTab.setTextColor(photos ? SECOND : TEXT);
        photoTab.setBackground(box(photos ? MIST : 0, 12, 0));
        fileTab.setBackground(box(!photos ? MIST : 0, 12, 0));
        grid.setVisibility(inPhotos() ? View.VISIBLE : View.GONE);
        list.setVisibility(inPhotos() ? View.GONE : View.VISIBLE);
        typeStrip.setVisibility(inPhotos() ? View.GONE : View.VISIBLE);
        albumStrip.setVisibility(inPhotos() ? View.VISIBLE : View.GONE);
        access.setVisibility(inPhotos() && !PhotoLibrary.full(this) ? View.VISIBLE : View.GONE);
    }

    void ask() {
        if (asking) return;
        asking = true;
        PhotoLibrary.request(this);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != PhotoLibrary.PERMISSION) return;
        asking = false;
        paused = false;
        if (!PhotoLibrary.allowed(this)) {
            display();
            LinearLayout pane = col();
            label(pane, Lang.t("未获得照片访问权限"), 19, TEXT, true, 0);
            label(
                pane,
                Lang.t("可以在系统设置中允许访问照片，或通过「文件夹」手动选择要备份的内容。"),
                14,
                SECOND,
                false,
                12
            );
            Dialog d = sheet(pane);
            add(
                pane,
                button(Lang.t("打开系统设置"), true, v -> {
                    d.dismiss();
                    startActivity(
                        new Intent(
                            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + getPackageName())
                        )
                    );
                }),
                46,
                18
            );
            return;
        }
        readPhotos();
    }

    @Override
    public void onStop() {
        paused = true;
        if (total != null) total.removeCallbacks(poll);
        super.onStop();
    }

    @Override
    public void onResume() {
        super.onResume();
        if (total == null || openedSession == null || !openedSession.equals(prefs.getString("secret", null))) {
            finish();
            return;
        }
        total.removeCallbacks(poll);
        poll.run();
        if (paused && !asking && !loading && !reviewing && !Backup.active.get()) {
            if (photos) readPhotos();
            else if (tree != null) openFolder();
        }
        paused = false;
    }

    void switchTo(boolean showPhotos) {
        if (loading || reviewing || photos == showPhotos) return;
        photos = showPhotos;
        stateFilter = filter = 0;
        query.setText("");
        reload();
    }

    void reload() {
        if (asking || loading) return;
        if (reviewing) {
            compareCloud();
            return;
        }
        if (photos) readPhotos();
        else if (tree != null) openFolder();
        else {
            cancelCheck();
            entries.clear();
            display();
        }
    }

    void readPhotos() {
        cancelCheck();
        int token = ++generation;
        entries.clear();
        display();
        if (!PhotoLibrary.allowed(this)) {
            chosen.values().removeIf(e -> !e.album.isEmpty());
            cache.evictAll();
            fingerprints.evictAll();
            return;
        }
        loading = true;
        filter = 0;
        applyFilter();
        files.execute(() -> {
            try {
                List<Entry> images = PhotoLibrary.read(getApplicationContext());
                runOnUiThread(() -> {
                    if (token != generation || isDestroyed()) return;
                    loading = false;
                    entries.addAll(images);
                    Set<Uri> accessible = new HashSet<>();
                    for (Entry e : images) {
                        accessible.add(e.uri);
                        if (chosen.containsKey(e.uri)) chosen.put(e.uri, e);
                    }
                    chosen.values().removeIf(e -> !e.album.isEmpty() && !accessible.contains(e.uri));
                    albums();
                    applyFilter();
                    compareCloud();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (token != generation || isDestroyed()) return;
                    loading = false;
                    applyFilter();
                    empty.setText(Lang.t("无法读取相册，请检查权限并刷新"));
                });
            }
        });
    }

    void albums() {
        LinkedHashSet<String> buckets = new LinkedHashSet<>();
        for (Entry e : entries) buckets.add(e.album);
        if (!album.isEmpty()) buckets.add(album);
        ArrayList<String> names = new ArrayList<>();
        names.add("");
        for (String common : new String[] {
            Lang.t("相机"),
            Lang.t("截图"),
            Lang.t("微信"),
            Lang.t("下载"),
            Lang.t("图片"),
        }) if (buckets.remove(common)) names.add(common);
        names.addAll(buckets);
        albumBar.removeAllViews();
        gap(albumBar, 16);
        for (String key : names) {
            TextView chip = fit(
                albumBar,
                single(key.isEmpty() ? Lang.t("全部相册") : key, 13, TEXT, false),
                W,
                34
            );
            chip.setMaxWidth(dp(155));
            chip.setGravity(C);
            pad(chip, 15, 0, 15, 0);
            chip.setTag(key);
            click(chip, v -> {
                if (loading) return;
                album = key;
                styleAlbums();
                applyFilter();
            });
            gap(albumBar, 7);
        }
        styleAlbums();
    }

    void styleAlbums() {
        for (int i = 0; i < albumBar.getChildCount(); i++) {
            View v = albumBar.getChildAt(i);
            if (!(v instanceof TextView)) continue;
            boolean active = album.equals(v.getTag());
            v.setSelected(active);
            v.setBackground(box(active ? TEAL : PANEL, 18, 0));
            ((TextView) v).setTextColor(active ? ON_COLOR : SECOND);
        }
    }

    private volatile int revision;

    void cancelCheck() {
        revision++;
        if (scan != null) scan.cancel(true);
        checking = offline = false;
    }

    boolean backedUp(CloudIndex index, Backup reader, Entry e) throws Exception {
        if (!index.mayContain(e.size)) return false;
        Backup.Fingerprint file = e.signature == null ? null : fingerprints.get(e.signature);
        if (file == null) {
            file = reader.fingerprint(e.uri);
            if (e.signature != null && file.size == e.size) fingerprints.put(e.signature, file);
        }
        return index.contains(file);
    }

    void compareCloud() {
        cancelCheck();
        int rev = revision;
        ArrayList<Entry> rows = new ArrayList<>();
        for (Entry e : reviewing ? chosen.values() : entries) {
            if (!e.directory) {
                e.state = UNKNOWN;
                rows.add(e);
            }
        }
        checking = !rows.isEmpty();
        applyFilter(false);
        if (!checking) return;
        scan = checks.submit(() -> {
            try {
                Backup reader = new Backup(getApplicationContext());
                CloudIndex index = CloudIndex.read(new Client(prefs), reader::check);
                int[] states = new int[rows.size()];
                int published = 0;
                long last = SystemClock.uptimeMillis();
                for (int i = 0; i < rows.size(); i++) {
                    if (rev != revision) return;
                    Entry e = rows.get(i);
                    try {
                        states[i] = backedUp(index, reader, e) ? SAVED : MISSING;
                    } catch (InterruptedException interrupted) {
                        return;
                    } catch (Exception ex) {
                        states[i] = UNREADABLE;
                    }
                    if (SystemClock.uptimeMillis() - last >= 750) {
                        int start = published, position = i + 1;
                        published = position;
                        runOnUiThread(() -> {
                            if (rev != revision || isDestroyed()) return;
                            for (int n = start; n < position; n++) rows.get(n).state = states[n];
                            applyFilter(false);
                            if (unresolved > 0) where.setText(
                                Lang.t("核对中  ") + position + " / " + rows.size()
                            );
                        });
                        last = SystemClock.uptimeMillis();
                    }
                }
                runOnUiThread(() -> {
                    if (rev != revision || isDestroyed()) return;
                    for (int i = 0; i < rows.size(); i++) rows.get(i).state = states[i];
                    checking = false;
                    applyFilter(false);
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (rev != revision || isDestroyed()) return;
                    checking = false;
                    offline = true;
                    applyFilter(false);
                    if (e instanceof Client.LoginExpired) msg(Lang.t("登录已过期，请重新登录"));
                });
            }
        });
    }

    final class Tile extends FrameLayout {

        final ImageView image, check;
        final TextView badge;

        Tile() {
            super(LocalFiles.this);
            setBackground(box(PANEL, 11, 0));
            setClipToOutline(true);
            image = overlay(this, new ImageView(LocalFiles.this), F, F, C, 0, 0);
            overlay(this, new View(LocalFiles.this), F, 40, Gravity.BOTTOM, 0, 0).setBackground(
                fade(0, 0xa5000000, 0)
            );
            check = overlay(this, new ImageView(LocalFiles.this), 43, 43, Gravity.RIGHT | Gravity.TOP, 0, 0);
            pad(check, 14, 14, 14, 14);
            badge = overlay(this, single("", 10, TEXT, true), W, 19, Gravity.LEFT | Gravity.BOTTOM, 6, 6);
            pad(badge, 6, 0, 6, 0);
        }

        @Override
        protected void onMeasure(int w, int h) {
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(w), MeasureSpec.EXACTLY));
        }

        void show(Entry e) {
            bind(image, e);
            boolean picked = chosen.containsKey(e.uri);
            badge.setText(status(e));
            badge.setBackground(box(0xf5fffefa, 9, 0));
            badge.setTextColor(tint(e));
            setContentDescription(e.name + "，" + status(e));
            setForeground(picked ? box(0x2a6faab2, 11, TEAL) : null);
            check.setBackground(
                new android.graphics.drawable.InsetDrawable(
                    box(picked ? TEAL : 0x55000000, 13, picked ? 0 : 0xecffffff),
                    dp(10)
                )
            );
            check.setImageResource(picked ? R.drawable.i_check : 0);
            check.setColorFilter(ON_COLOR);
            check.setContentDescription((picked ? Lang.t("取消选择 ") : Lang.t("选择 ")) + e.name);
            check.setOnClickListener(v -> toggle(e));
            check.setFocusable(false);
        }
    }

    final class Tiles extends BaseAdapter {

        public int getCount() {
            return inPhotos() ? visible.size() : 0;
        }

        public Entry getItem(int position) {
            return visible.get(position);
        }

        public long getItemId(int pos) {
            return pos;
        }

        public View getView(int position, View old, ViewGroup parent) {
            Tile t = old == null ? new Tile() : (Tile) old;
            t.show(getItem(position));
            return t;
        }
    }

    void sources() {
        if (loading) return;
        LinearLayout p = col();
        label(p, Lang.t("添加本机文件"), 21, TEXT, true, 0);
        Dialog d = sheet(p);
        option(p, "FolderOpen", Lang.t("浏览其他文件夹"), Lang.t("只读访问，不更改定期备份"), v -> {
            d.dismiss();
            if (!chosen.isEmpty()) {
                LinearLayout warn = col();
                label(warn, Lang.t("切换后将清空已选列表"), 18, TEXT, true, 0);
                label(warn, Lang.t("手机和云端文件均会保留。"), 14, SECOND, false, 8);
                Dialog w = sheet(warn);
                add(
                    warn,
                    button(Lang.t("选择其他文件夹"), true, x -> {
                        w.dismiss();
                        pick(TREE);
                    }),
                    48,
                    18
                );
            } else pick(TREE);
        });
        option(p, "Plus", Lang.t("直接选择文件"), Lang.t("从系统选择器添加多项"), v -> {
            d.dismiss();
            pick(PICK);
        });
        if (tree != null && !photos) option(p, "RefreshCw", Lang.t("刷新目录"), "", v -> {
            d.dismiss();
            openFolder();
        });
        if (!chosen.isEmpty()) option(p, "X", Lang.t("清空选择"), "", v -> {
            d.dismiss();
            chosen.clear();
            review(false);
        });
    }

    void pick(int mode) {
        Intent intent = new Intent(
            mode == TREE ? Intent.ACTION_OPEN_DOCUMENT_TREE : Intent.ACTION_OPEN_DOCUMENT
        );
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        intent.putExtra(Intent.EXTRA_LOCAL_ONLY, true);
        intent.addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        if (mode != TREE) intent
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(intent, mode);
        } catch (ActivityNotFoundException e) {
            msg(Lang.t("未找到系统文件选择器"));
        }
    }

    @Override
    protected void onActivityResult(int mode, int code, Intent data) {
        super.onActivityResult(mode, code, data);
        if (code != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        if (mode == TREE && uri != null) {
            try {
                getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                String old = prefs.getString("browseTree", "");
                prefs.edit().putString("browseTree", uri.toString()).apply();
                if (
                    !old.isEmpty() &&
                    !Backup.active.get() &&
                    !BackupQueue.roots(prefs).contains(old) &&
                    !BackupQueue.get(this).usesTree(old) &&
                    !old.equals(uri.toString())
                ) try {
                    getContentResolver()
                        .releasePersistableUriPermission(
                            Uri.parse(old),
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                        );
                } catch (SecurityException ignored) {}
                chosen.clear();
                openRoot(uri);
            } catch (Exception e) {
                msg(Lang.t("无法读取这个文件夹，请重新选择"));
            }
        } else if (mode == PICK) {
            ArrayList<Uri> uris = new ArrayList<>();
            ClipData clip = data.getClipData();
            if (clip != null) for (int i = 0; i < clip.getItemCount(); i++) uris.add(
                clip.getItemAt(i).getUri()
            );
            else if (uri != null) uris.add(uri);
            addDocuments(uris);
        }
    }

    void addDocuments(List<Uri> uris) {
        cancelCheck();
        int token = ++generation;
        loading = true;
        files.execute(() -> {
            List<Entry> added = new ArrayList<>();
            for (Uri u : uris) {
                if (u == null || !"content".equals(u.getScheme())) continue;
                try (Cursor c = getContentResolver().query(u, null, null, null, null)) {
                    if (c == null || !c.moveToFirst()) continue;
                    String type = getContentResolver().getType(u);
                    Entry e = new Entry(u, c, Collections.singletonList(Lang.t("手动选择")), type);
                    if (!e.directory) added.add(e);
                } catch (Exception ignored) {}
            }
            runOnUiThread(() -> {
                if (token != generation || isDestroyed()) return;
                loading = false;
                for (Entry e : added) chosen.put(e.uri, e);
                if (added.size() < uris.size()) msg(Lang.t("部分文件无法读取，请重新选择"));
                if (!chosen.isEmpty()) review(true);
                else {
                    display();
                    compareCloud();
                }
            });
        });
    }

    void openRoot(Uri uri) {
        photos = false;
        stateFilter = 0;
        tree = uri;
        path.clear();
        changeDirectory();
    }

    void changeDirectory() {
        stateFilter = filter = 0;
        query.setText("");
        openFolder();
    }

    void openFolder() {
        cancelCheck();
        int token = ++generation;
        loading = true;
        reviewing = false;
        display();
        entries.clear();
        applyFilter();
        Uri current = tree;
        ArrayList<Entry> trail = new ArrayList<>(path);
        files.execute(() -> {
            ArrayList<Entry> found = new ArrayList<>();
            try {
                if (trail.isEmpty()) {
                    Uri root = DocumentsContract.buildDocumentUriUsingTree(
                        current,
                        DocumentsContract.getTreeDocumentId(current)
                    );
                    try (Cursor c = getContentResolver().query(root, columns, null, null, null)) {
                        if (c == null || !c.moveToFirst()) throw new IOException();
                        trail.add(new Entry(root, c, Collections.emptyList(), Document.MIME_TYPE_DIR));
                    }
                }
                ArrayList<String> folders = new ArrayList<>();
                for (Entry e : trail) folders.add(e.name);
                String id = DocumentsContract.getDocumentId(trail.get(trail.size() - 1).uri);
                Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(current, id);
                try (Cursor c = getContentResolver().query(children, columns, null, null, null)) {
                    if (c == null) throw new IOException();
                    while (c.moveToNext()) {
                        if (Thread.currentThread().isInterrupted()) return;
                        Uri doc = DocumentsContract.buildDocumentUriUsingTree(current, c.getString(4));
                        found.add(new Entry(doc, c, folders, null));
                    }
                }
                found.sort((a, b) ->
                    a.directory != b.directory
                        ? (a.directory ? -1 : 1)
                        : a.directory || a.modified == b.modified
                            ? a.name.compareToIgnoreCase(b.name)
                            : Long.compare(b.modified, a.modified)
                );
                runOnUiThread(() -> {
                    if (isDestroyed() || token != generation) return;
                    loading = false;
                    path.clear();
                    path.addAll(trail);
                    entries.addAll(found);
                    applyFilter();
                    compareCloud();
                });
            } catch (Exception ex) {
                runOnUiThread(() -> {
                    if (isDestroyed() || token != generation) return;
                    loading = false;
                    applyFilter();
                    empty.setText(Lang.t("无法读取文件夹\n请点右上角 ＋ 重新授权"));
                });
            }
        });
    }

    void review(boolean on) {
        reviewing = on;
        stateFilter = 0;
        display();
        filter = 0;
        query.setText("");
        applyFilter();
        compareCloud();
    }

    void applyFilter() {
        applyFilter(true);
    }

    void applyFilter(boolean reset) {
        visible.clear();
        pending.clear();
        pendingSize = 0;
        int saved = 0, unknown = 0, count = 0;
        String q = query.getText().toString().trim().toLowerCase(Locale.ROOT);
        for (Entry e : reviewing ? chosen.values() : entries) {
            if (
                inPhotos() ? !album.isEmpty() && !album.equals(e.album) : filter != 0 && e.kind != filter
            ) continue;
            if (!e.name.toLowerCase(Locale.ROOT).contains(q)) continue;
            if (!e.directory) {
                count++;
                if (e.state == SAVED) saved++;
                else if (e.state == MISSING) {
                    if (stateFilter != SAVED) {
                        pending.add(e);
                        if (e.size < 0) pendingSize = -1;
                        else if (pendingSize >= 0) pendingSize += e.size;
                    }
                } else unknown++;
            }
            if (stateFilter == 0 || (!e.directory && e.state == stateFilter)) visible.add(e);
        }
        unresolved = unknown;
        String[] labels = {
            Lang.t("全部 ") + count,
            Lang.t("未备份 ") + (count - saved - unknown),
            Lang.t("已备份 ") + saved,
        };
        for (int i = 0; i < states.length; i++) {
            boolean active = i == stateFilter;
            states[i].setText(labels[i]);
            states[i].setTextColor(active ? (i == SAVED ? SAVED_COLOR : TEAL) : SECOND);
            states[i].setBackground(
                    box(active ? (i == SAVED ? 0xffdceee3 : MIST) : 0, 12, active ? HAIR : 0)
                );
            states[i].setSelected(active);
        }
        for (int i = 0; i < chips.length; i++) {
            chips[i].setTextColor(i == filter ? ON_COLOR : SECOND);
            chips[i].setBackground(box(i == filter ? TEAL : PANEL, 18, 0));
            chips[i].setSelected(i == filter);
        }
        StringJoiner trail = new StringJoiner("  /  ");
        for (Entry e : path) trail.add(e.name);
        String scope = reviewing
            ? Lang.t("已选文件")
            : inPhotos()
                ? (album.isEmpty() ? Lang.t("全部照片") : album)
                : (path.size() > 1 ? "‹  " : "") + trail;
        where.setTextColor(offline ? RED : SECOND);
        where.setText(
            offline
                ? Lang.t("云端未连接 · 点击重试")
                : checking && unresolved > 0
                    ? Lang.t("正在核对云端…")
                    : scope +
                    "  ·  " +
                    Lang.count(visible.size(), " 项") +
                    (unknown > 0 ? "  ·  " + unknown + Lang.t(" 待核对") : "")
        );
        empty.setText(
            loading
                ? Lang.t("正在读取…")
                : checking && unresolved > 0
                    ? Lang.t("正在核对云端…")
                    : offline
                        ? Lang.t("无法核对，请刷新重试")
                        : stateFilter == MISSING && count > 0 && unknown == 0
                            ? Lang.t("当前范围已全部备份")
                            : stateFilter != 0 && unknown > 0
                                ? Lang.t("部分文件无法核对，请刷新")
                                : entries.isEmpty() && !reviewing
                                    ? (photos ? Lang.t("没有可访问的照片") : Lang.t("文件夹为空"))
                                    : Lang.t("没有匹配的文件")
        );
        empty.setVisibility(visible.isEmpty() ? View.VISIBLE : View.GONE);
        if (reset) {
            list.setSelection(0);
            grid.setSelection(0);
        }
        refresh();
    }

    void toggle(Entry e) {
        if (loading) return;
        if (chosen.remove(e.uri) == null) chosen.put(e.uri, e);
        if (reviewing && chosen.isEmpty()) review(false);
        else if (reviewing) applyFilter(false);
        else refresh();
    }

    void toggleAll() {
        if (loading) return;
        boolean clear = true;
        for (Entry e : visible) if (!e.directory && !chosen.containsKey(e.uri)) {
            clear = false;
            break;
        }
        for (Entry e : visible) if (!e.directory) {
            if (clear) chosen.remove(e.uri);
            else chosen.put(e.uri, e);
        }
        if (reviewing) review(!chosen.isEmpty());
        else refresh();
    }

    String amount() {
        long sum = 0;
        for (Entry e : chosen.values()) {
            if (e.size < 0) return Lang.t("大小未知");
            sum += e.size;
        }
        return bytes(sum);
    }

    void refresh() {
        tiles.notifyDataSetChanged();
        adapter.notifyDataSetChanged();
        boolean any = false, checked = true;
        for (Entry e : visible) if (!e.directory) {
            any = true;
            if (!chosen.containsKey(e.uri)) {
                checked = false;
                break;
            }
        }
        all.setVisibility(any ? View.VISIBLE : View.INVISIBLE);
        all.setText(checked ? Lang.t("取消全选") : Lang.t("全选文件"));
        if (transferFooter()) return;
        boolean has = !chosen.isEmpty();
        boolean waiting = checking && unresolved > 0;
        boolean ready = !waiting && !loading && !offline && !pending.isEmpty();
        if (has) {
            total.setText(Lang.t("已选 ") + Lang.count(chosen.size(), " 项  ·  ") + amount());
            reviewLink.setText(
                tree != null || photos
                    ? (reviewing ? Lang.t("返回浏览  ›") : Lang.t("查看已选  ›"))
                    : Lang.t("轻触缩略图预览")
            );
            send.setText(Lang.t("备份所选"));
        } else {
            total.setText(
                offline
                    ? Lang.t("云端状态未知")
                    : waiting
                        ? Lang.t("正在核对…")
                        : loading
                            ? Lang.t("正在读取…")
                            : ready
                                ? Lang.t("待备份 ") +
                                Lang.count(pending.size(), " 项") +
                                (pendingSize < 0 ? "" : " · " + bytes(pendingSize))
                                : unresolved > 0
                                    ? Lang.count(unresolved, " 项待核对")
                                    : Lang.t("没有待备份项")
            );
            reviewLink.setText(
                offline
                    ? Lang.t("请检查网络并刷新")
                    : ready ? Lang.t("仅备份当前筛选结果") : Lang.t("轻触缩略图预览")
            );
            send.setText(Lang.t("一键备份"));
        }
        reviewLink.setTextColor(has ? TEAL : SECOND);
        send.setEnabled(!loading && (has || ready));
        send.setAlpha(send.isEnabled() ? 1f : .42f);
    }

    String status(Entry e) {
        if (e.state == SAVED) return Lang.t("已备份");
        if (e.state == MISSING) return Lang.t("未备份");
        if (e.state == UNREADABLE) return Lang.t("不可读");
        return checking ? Lang.t("核对中") : Lang.t("待核对");
    }

    int tint(Entry e) {
        return e.state == SAVED ? SAVED_COLOR : e.state == MISSING ? AMBER : SECOND;
    }

    final class Holder {

        LinearLayout row;
        ImageView image, check;
        TextView title, detail, badge;

        Holder() {
            row = row();
            pad(row, 16, 9, 10, 9);
            image = fit(row, new ImageView(LocalFiles.this), 50, 50);
            image.setClipToOutline(true);
            gap(row, 12);
            LinearLayout text = flex(row, col(), W);
            title = add(text, single("", 15, TEXT, false), 23, 0);
            title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            detail = add(text, single("", 12, SECOND, false), 20, 2);
            gap(row, 5);
            badge = fit(row, single("", 11, SECOND, false), W, 26);
            check = fit(row, new ImageView(LocalFiles.this), 42, 42);
            pad(check, 10, 10, 10, 10);
            row.setTag(this);
        }
    }

    final class Rows extends BaseAdapter {

        public int getCount() {
            return inPhotos() ? 0 : visible.size();
        }

        public Entry getItem(int i) {
            return visible.get(i);
        }

        public long getItemId(int i) {
            return i;
        }

        public View getView(int i, View recycled, ViewGroup parent) {
            Holder h = recycled == null ? new Holder() : (Holder) recycled.getTag();
            Entry e = visible.get(i);
            boolean selected = chosen.containsKey(e.uri);
            h.title.setText(e.name);
            h.badge.setText(e.directory ? "" : status(e));
            h.badge.setTextColor(tint(e));
            h.row.setBackgroundColor(selected ? MIST : PAPER);
            h.row.setSelected(selected);
            h.detail.setText(
                e.directory
                    ? Lang.t("文件夹")
                    : (e.size < 0 ? Lang.t("未知大小") : bytes(e.size)) +
                    (reviewing
                            ? "  ·  " + String.join("/", e.item.path)
                            : e.modified <= 0 ? "" : "  ·  " + date(e.modified / 1000, "yyyy.MM.dd"))
            );
            ImageView check = h.check;
            check.setImageResource(
                e.directory ? R.drawable.i_chevronright : selected ? R.drawable.i_check : 0
            );
            check.setColorFilter(selected ? ON_COLOR : SECOND);
            android.graphics.drawable.InsetDrawable inset = new android.graphics.drawable.InsetDrawable(
                box(selected ? TEAL : 0, 12, selected ? 0 : DIM),
                dp(10)
            );
            check.setBackground(e.directory ? null : inset);
            int margin = e.directory ? 10 : 14;
            pad(check, margin, margin, margin, margin);
            check.setContentDescription(
                e.directory ? Lang.t("打开") : selected ? Lang.t("已选中") : Lang.t("未选中")
            );
            ImageView image = h.image;
            image.setOnClickListener(
                e.directory
                    ? null
                    : v -> {
                        preview(e);
                    }
            );
            image.setClickable(!e.directory);
            image.setContentDescription(e.directory ? null : Lang.t("预览 ") + e.name);
            bind(image, e);
            return h.row;
        }
    }

    void bind(ImageView image, Entry e) {
        String key = e.signature != null ? e.signature : e.uri.toString() + "#" + e.modified;
        if (key.equals(image.getTag())) return;
        int[] icons = {
            R.drawable.i_folder,
            R.drawable.i_image,
            R.drawable.i_film,
            R.drawable.i_bookimage,
            R.drawable.i_layers,
        };
        int[] colors = { TEAL, SAVED_COLOR, 0xff427385, AMBER, SECOND };
        int color = colors[e.kind];
        image.setBackground(box(0x23000000 | (color & 0xffffff), 13, 0));
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setImageResource(icons[e.kind]);
        image.setColorFilter(color);
        pad(image, 13, 13, 13, 13);
        image.setTag(key);
        if (e.kind != 1 && e.kind != 2) return;
        Bitmap cached = cache.get(key);
        if (cached != null) {
            showThumb(image, cached);
            return;
        }
        thumbs.execute(() -> {
            if (!key.equals(image.getTag())) return;
            try {
                Bitmap b = Build.VERSION.SDK_INT >= 29
                    ? getContentResolver().loadThumbnail(e.uri, new Size(320, 320), null)
                    : !e.album.isEmpty()
                        ? android.provider.MediaStore.Images.Thumbnails.getThumbnail(
                            getContentResolver(),
                            ContentUris.parseId(e.uri),
                            android.provider.MediaStore.Images.Thumbnails.MINI_KIND,
                            null
                        )
                        : DocumentsContract.getDocumentThumbnail(
                            getContentResolver(),
                            e.uri,
                            new Point(180, 180),
                            null
                        );
                if (b == null) return;
                cache.put(key, b);
                runOnUiThread(() -> {
                    if (!isDestroyed() && key.equals(image.getTag())) showThumb(image, b);
                });
            } catch (Exception ignored) {}
        });
    }

    void showThumb(ImageView image, Bitmap b) {
        image.clearColorFilter();
        pad(image, 0, 0, 0, 0);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setImageBitmap(b);
    }

    void preview(Entry e) {
        if (e.kind != 1 || Build.VERSION.SDK_INT < 28) {
            try {
                startActivity(
                    new Intent(Intent.ACTION_VIEW)
                        .setDataAndType(e.uri, e.mime)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                );
            } catch (Exception ex) {
                msg(Lang.t("没有可打开此格式的应用"));
            }
            return;
        }
        LinearLayout pane = col();
        label(pane, e.name, 17, TEXT, true, 0);
        ImageView pic = add(
            pane,
            new ImageView(this),
            Math.min(420, getResources().getConfiguration().screenHeightDp / 2),
            14
        );
        pic.setScaleType(ImageView.ScaleType.FIT_CENTER);
        Dialog d = sheet(pane);
        add(
            pane,
            button(chosen.containsKey(e.uri) ? Lang.t("取消选择") : Lang.t("选中这张照片"), true, v -> {
                d.dismiss();
                toggle(e);
            }),
            48,
            16
        );
        thumbs.execute(() -> {
            try {
                Bitmap b = ImageDecoder.decodeBitmap(
                    ImageDecoder.createSource(getContentResolver(), e.uri),
                    (decoder, info, src) -> {
                        int n = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                        decoder.setTargetSampleSize(Math.max(1, (n + 1599) / 1600));
                    }
                );
                runOnUiThread(() -> {
                    if (d.isShowing()) pic.setImageBitmap(b);
                });
            } catch (Exception ex) {
                runOnUiThread(() -> {
                    if (d.isShowing()) {
                        d.dismiss();
                        msg(Lang.t("无法预览该图片"));
                    }
                });
            }
        });
    }

    void confirm() {
        if (chosen.isEmpty() || loading) return;
        LinearLayout p = col();
        label(p, Lang.t("备份 ") + Lang.count(chosen.size(), " 个文件"), 22, TEXT, true, 0);
        label(p, Lang.t("合计 ") + amount() + "   ·   " + prefs.getString("user", ""), 14, SECOND, false, 6);
        LinearLayout location = card(p, 16);
        pad(location, 14, 12, 14, 12);
        label(location, Lang.t("保存至家庭云"), 12, SECOND, false, 0);
        label(location, Lang.t("手机备份 / ") + prefs.getString("device", "Android"), 16, TEXT, true, 5);
        List<String> first = chosen.values().iterator().next().item.path;
        boolean same = true;
        for (Entry e : chosen.values()) if (!e.item.path.equals(first)) {
            same = false;
            break;
        }
        label(
            location,
            same ? String.join(" / ", first) : Lang.t("保留各自的文件夹结构"),
            13,
            TEAL,
            false,
            4
        );
        label(
            p,
            Lang.t("仅上传已选文件。同一路径下同名且内容相同的文件会跳过。手机原件和定期备份设置保持不变。"),
            13,
            SECOND,
            false,
            14
        );
        Dialog d = sheet(p);
        add(
            p,
            button(Lang.t("开始备份"), true, v -> {
                d.dismiss();
                start(false);
            }),
            50,
            20
        );
        add(p, button(Lang.t("继续挑选"), false, v -> d.dismiss()), 44, 8);
    }

    private long seenRevision = Backup.revision;
    private boolean showingTransfer;

    private boolean transferFooter() {
        boolean active = Backup.active.get();
        boolean paused = prefs.getBoolean("queuePaused", false);
        transferLine.setVisibility(active ? View.VISIBLE : View.GONE);
        if (!active && !paused) return false;
        showingTransfer = true;
        Backup worker = Backup.current;
        BackupPlan plan = Backup.preparation;
        transferLine.setProgress(TransferCard.fraction(plan, worker));
        if (plan != null && chosen.isEmpty()) {
            TransferCard.text(total, plan.title());
            TransferCard.text(reviewLink, plan.counter() + "   ·   " + Lang.t("可切换页面"));
        } else if (chosen.isEmpty()) {
            TransferCard.text(total, paused ? Lang.t("已暂停") : worker == null
                ? Lang.t("正在准备备份…") : worker.position == 0 ? worker.counter()
                : Lang.t("备份中") + "  " + worker.processed + " / " + worker.total);
            TransferCard.text(reviewLink, !paused && worker != null && !worker.rate.isEmpty()
                ? worker.rate.trim().replaceFirst("^·\\s*", "") : Lang.t("查看备份队列  ›"));
        } else {
            total.setText(Lang.t("已选 ") + Lang.count(chosen.size(), " 项"));
            reviewLink.setText(Lang.t("查看已选  ›"));
        }
        reviewLink.setTextColor(TEAL);
        TransferCard.text(send, paused || !chosen.isEmpty() ? Lang.t("备份队列")
            : plan != null ? Lang.t("取消") : Lang.t("暂停全部"));
        send.setEnabled(plan == null || (!plan.cancelled && !plan.committed));
        send.setAlpha(1f);
        return true;
    }

    private final Runnable poll = new Runnable() {
        public void run() {
            if (isDestroyed() || isFinishing()) return;
            if (!transferFooter() && (showingTransfer || seenRevision != Backup.revision)) {
                showingTransfer = false;
                if (seenRevision != Backup.revision) {
                    String summary = prefs.getString("result", "");
                    if (!summary.isEmpty()) msg(Lang.report(summary).split("\n")[0]);
                }
                seenRevision = Backup.revision;
                if (!loading) compareCloud();
                else refresh();
            }
            total.postDelayed(this, Backup.preparation == null ? 500 : 120);
        }
    };

    void oneTap() {
        if (
            !chosen.isEmpty() ||
            loading ||
            (checking && unresolved > 0) ||
            offline ||
            pending.isEmpty()
        ) return;
        start(true);
    }

    void start(boolean onlyMissing) {
        if (loading || (onlyMissing ? pending : chosen.values()).isEmpty()) return;
        BackupPlan plan = BackupPlan.entries(onlyMissing ? pending : chosen.values());
        if (!BackupService.selected(this, plan, onlyMissing)) return;
        chosen.clear();
        transferFooter();
        setResult(RESULT_OK);
        if (reviewing) {
            reviewing = false;
            stateFilter = filter = 0;
            query.setText("");
            display();
            reload();
        } else if (!onlyMissing) refresh();
    }

    @Override
    public void onBackPressed() {
        if (!query.getText().toString().isEmpty()) {
            query.setText("");
            return;
        }
        if (reviewing && (tree != null || photos)) {
            review(false);
            return;
        }
        if (!photos && path.size() > 1) {
            path.remove(path.size() - 1);
            changeDirectory();
            return;
        }
        if (!chosen.isEmpty()) {
            LinearLayout p = col();
            label(p, Lang.t("放弃 ") + Lang.count(chosen.size(), " 项选择？"), 20, TEXT, true, 0);
            label(p, Lang.t("退出后将清空勾选，手机文件不会删除。"), 14, SECOND, false, 8);
            Dialog d = sheet(p);
            add(p, button(Lang.t("继续挑选"), true, v -> d.dismiss()), 46, 18);
            add(
                p,
                button(Lang.t("放弃选择并退出"), false, v -> {
                    d.dismiss();
                    finish();
                }),
                46,
                8
            );
        } else finish();
    }

    @Override
    protected void onDestroy() {
        generation++;

        if (total != null) total.removeCallbacks(poll);
        cancelCheck();
        checks.shutdownNow();
        files.shutdownNow();
        thumbs.shutdownNow();
        super.onDestroy();
    }
}
