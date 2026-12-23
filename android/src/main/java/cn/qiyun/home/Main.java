package cn.qiyun.home;

import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.io.*;
import java.util.*;
import org.json.*;

public final class Main extends Ui {

    SharedPreferences prefs;
    SignIn signIn;
    Gallery gallery;
    Downloads downloads;
    LinearLayout page, bar;
    FrameLayout root;
    ScrollView scroll;
    Glass dock, orb;
    int tab;
    private TextView result, run;
    TextView queueSummary;
    HomeBar top;
    TransferCard transfer;
    TextView albumBackup;
    int albumCount;
    private String last = "";
    private float pinch, pullStart, pullX;
    private boolean pullReady, pulling;
    private TextView refreshHint;

    boolean pull(MotionEvent event) {
        int a = event.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            pulling = false;
            pullReady =
                gallery != null &&
                gallery.device.active &&
                !gallery.selection.active() &&
                gallery.deck == null &&
                scroll.getScrollY() == 0 &&
                PhotoLibrary.allowed(this) &&
                event.getY() < root.getHeight() - dp(92);
            pullStart = event.getY();
            pullX = event.getX();
            return false;
        }
        if (!pullReady) return false;
        float dist = event.getY() - pullStart;
        if (event.getPointerCount() > 1 || a == MotionEvent.ACTION_CANCEL) {
            pullReady = false;
            if (pulling) resetPull();
            return false;
        }
        if (a == MotionEvent.ACTION_MOVE) {
            if (!pulling) {
                if (dist < -dp(8) || Math.abs(event.getX() - pullX) > dp(22)) {
                    pullReady = false;
                    return false;
                }
                if (dist < dp(13)) return false;
                pulling = true;
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
                refreshHint = overlay(root, single("", 13, SAVED_COLOR, true), F, 38, Gravity.TOP, 0, 0);
                refreshHint.setGravity(C);
                scroll.animate().cancel();
            }
            scroll.setTranslationY(Math.min(dp(62), Math.max(0, dist * .44f)));
            refreshHint.setText(dist >= dp(86) ? Lang.t("松开刷新") : Lang.t("下拉刷新"));
        }
        if (pulling && a == MotionEvent.ACTION_UP) {
            resetPull();
            if (dist >= dp(86)) gallery.load();
            return true;
        }
        return pulling;
    }

    void resetPull() {
        pullReady = pulling = false;
        if (refreshHint != null) root.removeView(refreshHint);
        refreshHint = null;
        scroll.animate().translationY(0).setDuration(150).start();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        if (pull(e)) return true;
        if (gallery != null && !gallery.selection.active() && gallery.canScale()) {
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) pinch = 0;
            if (e.getPointerCount() == 2) {
                float d = (float) Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1));
                if (action == MotionEvent.ACTION_POINTER_DOWN) {
                    pinch = d;
                    MotionEvent cancel = MotionEvent.obtain(e);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);
                    cancel.recycle();
                }
                if (action == MotionEvent.ACTION_MOVE && pinch > 0 && Math.abs(d - pinch) > dp(36)) {
                    gallery.change(gallery.density + (d > pinch ? -1 : 1));
                    pinch = d;
                }
                return true;
            }
            if (pinch != 0) return true;
        }
        return super.dispatchTouchEvent(e);
    }

    private final Handler timer = new Handler(Looper.getMainLooper());
    private final Runnable refresh = new Runnable() {
        public void run() {
            if (seenBackup != Backup.revision) {
                seenBackup = Backup.revision;
                if (gallery != null && gallery.device.active) {
                    gallery.device.markers.scan(gallery.photos);
                } else if (gallery != null && tab == 0 && gallery.mode.equals("timeline") &&
                    gallery.skip == 0 && gallery.deck == null && !gallery.selection.active() &&
                    scroll != null && scroll.getScrollY() == 0 && !pulling) {
                    // Only update an idle first page. Do not reset a preview or scroll position.
                    gallery.load();
                }
            }
            sync();
            timer.postDelayed(this, Backup.preparation == null ? 500 : 120);
        }
    };

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(PAPER);
        getWindow().setNavigationBarColor(PAPER);
        prefs = Client.prefs(this);
        downloads = new Downloads(this);
        MediaActions.clearExpired(getCacheDir());
        show();
        openBackupQueue(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        openBackupQueue(intent);
    }

    private void openBackupQueue(Intent intent) {
        if (gallery != null && BackupService.SHOW_QUEUE.equals(intent.getAction())) {
            intent.setAction(null);
            new BackupSettings(this).tasks();
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        Periodic.recover(this);
        if (gallery != null) gallery.device.resume();
        refresh.run();
    }

    @Override
    public void onPause() {
        timer.removeCallbacks(refresh);
        super.onPause();
    }

    @Override
    public void onDestroy() {
        if (downloads != null) downloads.stop();
        if (gallery != null) gallery.close();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (gallery != null && gallery.back()) return;
        if (tab > 0) open(0);
        else super.onBackPressed();
    }

    void brandMark(LinearLayout row, int size) {
        ImageView logo = fit(row, new ImageView(this), size, size);
        logo.setImageResource(R.drawable.qiyun_mark);
        logo.setBackground(box(PAPER, size / 2, 0));
        pad(logo, 7, 7, 7, 7);
        logo.setClipToOutline(true);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == SpaceCleanup.PERMISSION && gallery != null) new SpaceCleanup(this).granted();
        if (code == PhotoLibrary.PERMISSION && gallery != null) gallery.device.granted();
    }

    @Override
    public void onStop() {
        if (gallery != null) gallery.device.stopped = true;
        if (gallery != null && gallery.deck != null) gallery.deck.pause();
        super.onStop();
    }

    @Override
    public void onPictureInPictureModeChanged(boolean pip, android.content.res.Configuration config) {
        super.onPictureInPictureModeChanged(pip, config);
        if (gallery != null && gallery.deck != null) gallery.deck.pip(pip);
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration config) {
        super.onConfigurationChanged(config);
        if (gallery != null && gallery.deck == null && gallery.canScale()) gallery.render();
    }

    void show() {
        if (!prefs.contains("secret")) {
            login();
            return;
        }
        signIn = null;
        gallery = new Gallery(this);
        open(0);
    }

    void open(int dest) {
        if (dest == 0) gallery.home();
        if (dest == 1) gallery.explore();
        if (dest == 2) vault();
    }

    String pref(String k) {
        String s = prefs.getString(k, "");
        return k.equals("result") ? Lang.report(s) : s;
    }

    private long seenBackup = Backup.revision;

    void sync() {
        if (transfer != null) transfer.update();
        if (albumBackup != null) {
            String label = Backup.preparation != null ? Lang.t("准备中")
                : Backup.active.get() ? Lang.t("备份中")
                : prefs.getBoolean("queuePaused", false) ? Lang.t("已暂停")
                : Lang.t("备份") + " " + albumCount;
            TransferCard.text(albumBackup, label);
        }
        if (top == null) return;
        boolean busy = Backup.active.get(), dir = prefs.contains("dir");
        String log = pref("result");
        boolean issue =
            prefs.getBoolean("queuePaused", false) ||
            Lang.contains(log, "中断") ||
            Lang.contains(log, "备份有未完成项") ||
            Lang.contains(log, "手动备份有未完成项") ||
            Lang.contains(log, "暂停") ||
            Lang.contains(log, "已停止") ||
            (Lang.contains(log, "失败 ") && !Lang.contains(log, "失败 0"));
        boolean complete = !issue && Lang.contains(log, "备份完成");
        String next = busy
            ? Lang.t("备份中")
            : issue
                ? Lang.t("查看备份")
                : Lang.contains(log, "手动备份")
                    ? Lang.t("备份记录")
                    : !dir ? Lang.t("开启备份") : complete ? Lang.t("已备份") : Lang.t("待备份");
        if (!next.equals(last)) {
            last = next;
            top.backup(next, busy, issue, complete);
        }
        if (result != null) {
            if (queueSummary != null) {
                String q = busy ? Lang.t("备份中") : new BackupSettings(this).queueLabel();
                if (!q.contentEquals(queueSummary.getText())) queueSummary.setText(q);
            }
            if (!busy) log = Lang.report(
                prefs.getString("folderResult", Lang.contains(log, "手动备份") ? "" : log)
            );
            if (log.isEmpty()) log = dir
                ? Lang.t("准备就绪，可立即备份已授权的文件夹")
                : Lang.t("选择手机上的相册或文件夹");
            if (!result.getText().toString().equals(log)) result.setText(log);
            run.setEnabled(!busy);
            run.setAlpha(busy ? .55f : 1f);
            TransferCard.text(run, busy ? Lang.t("正在备份…") : dir ? Lang.t("立即备份") : Lang.t("选择备份文件夹"));
        }
    }

    void frost() {
        if (dock != null) {
            dock.postInvalidateOnAnimation();
            orb.postInvalidateOnAnimation();
        }
    }

    void screen(int selected, String title, boolean child) {
        pullReady = pulling = false;
        tab = selected;
        result = null;
        queueSummary = null;
        top = null;
        transfer = null;
        albumBackup = null;
        last = "";
        root = new FrameLayout(this);
        root.setBackgroundColor(PAPER);
        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        page = col();
        pad(page, 0, 0, 0, 116);
        scroll.addView(page);
        root.addView(scroll);
        if (child) {
            bar = add(page, row(), 58, 0);
            pad(bar, 4, 4, 14, 0);
            fit(bar, action("ChevronLeft", Lang.t("返回"), 24, 40, TEXT, v -> gallery.back()), 40, 40);
            TextView heading = single(title, 23, TEXT, true);
            heading.setLetterSpacing(-.03f);
            flex(bar, heading, 46);
        } else {
            top = new HomeBar(this, selected);
            bar = top;
            // Keep Explore's section shortcuts reachable while looking at the map.
            if (selected == 1) {
                ((FrameLayout.LayoutParams) scroll.getLayoutParams()).topMargin = dp(60);
                overlay(root, top, F, 60, Gravity.TOP, 0, 0);
            } else add(page, top, 60, 0);
            sync();
        }
        int wide = Math.min(314, Math.round(width() / getResources().getDisplayMetrics().density) - 32);
        View shade = overlay(root, new View(this), F, 108, Gravity.BOTTOM, 0, 0);
        shade.setBackground(fade(0, 0xb8f9f5ed, 0));
        LinearLayout nav = overlay(root, row(), wide, 64, Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM, 0, 16);
        dock = flex(nav, new Glass(scroll), 62);
        pad(dock, 5, 5, 5, 5);
        String[] names = { Lang.t("时光"), Lang.t("探索"), Lang.t("保险库") }, glyphs = {
            "Aperture",
            "Compass",
            "Shield",
        };
        for (int i = 0; i < 3; i++) {
            final int target = i;
            boolean active = i == tab;
            LinearLayout cell = flex(dock, col(), F);
            cell.setGravity(C);
            if (active) cell.setBackground(box(TEAL, 32, 0));
            int color = active ? ON_COLOR : SECOND;
            fit(cell, icon(glyphs[i], 22, color), 22, 22);
            TextView word = fit(cell, single(names[i], 10.5f, color, active), F, 20);
            fitLabel(word, 10.5f);
            word.setGravity(C);
            click(cell, v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                open(target);
            });
        }
        gap(nav, 11);
        orb = fit(nav, new Glass(scroll), 62, 62);
        fit(orb, icon("Search", 24, TEAL), 25, 25);
        orb.setContentDescription(Lang.t("搜索影像"));
        click(orb, v -> search());
        scroll.setOnScrollChangeListener((v, x, y, ox, oy) -> {
            if (v != scroll) return;
            if (top != null) top.onScroll(y);
            frost();
            gallery.onScroll(y);
        });
        transfer = new TransferCard(this);
        transfer.update();
        setContentView(root);
        if (Backup.active.get()) return;
        page.setAlpha(.65f);
        page.setTranslationY(dp(4));
        page.animate().alpha(1).translationY(0).setDuration(170).start();
    }

    void menu(String glyph, String name, View.OnClickListener fn) {
        if (top != null) {
            top.action(glyph, name, fn);
            return;
        }
        ImageView v = fit(bar, action(glyph, name, 20, 40, TEXT, fn), 40, 40);
        v.setBackground(box(PANEL, 23, HAIR));
    }

    void search() {
        if (gallery.device.active) {
            gallery.device.filters(true);
            return;
        }
        LinearLayout panel = col();
        label(panel, Lang.t("搜索影像"), 24, TEXT, true, 0);
        LinearLayout r = add(panel, row(), 50, 18);
        r.setBackground(box(PANEL, 17, HAIR));
        pad(r, 14, 0, 6, 0);
        fit(r, icon("Search", 19, SECOND), 19, 19);
        gap(r, 9);
        EditText field = flex(r, new EditText(this), F);
        field.setTextSize(15);
        field.setTextColor(TEXT);
        field.setSingleLine();
        field.setBackground(null);
        field.setHintTextColor(SECOND);
        field.setHint(Lang.t("文件名、标签、相机或日期"));
        field.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        final Dialog[] ref = { null };
        Runnable submit = () -> {
            String s = field.getText().toString().trim();
            if (!s.isEmpty()) {
                ref[0].dismiss();
                gallery.filter("search", s, s);
            }
        };
        fit(r, action("ArrowRight", Lang.t("搜索"), 21, 38, TEAL, v -> submit.run()), 38, 38);
        field.setOnEditorActionListener((v, id, e) -> {
            submit.run();
            return true;
        });
        String[][] opts = {
            { "Image", Lang.t("照片"), "image" },
            { "Film", Lang.t("视频"), "video" },
            { "Heart", Lang.t("个人收藏"), "star" },
            { "MapPin", Lang.t("有拍摄位置"), "located" },
        };
        gap(panel, 12);
        LinearLayout choices = add(panel, col(), W, 0);
        LinearLayout matches = add(panel, col(), W, 0);
        for (String[] o : opts) option(choices, o[0], o[1], "", v -> {
            ref[0].dismiss();
            gallery.filter(o[2], o[1], "");
        });
        field.addTextChangedListener(
            new TextWatcher() {
                Runnable pending;

                public void afterTextChanged(Editable str) {
                    if (pending != null) timer.removeCallbacks(pending);
                    String query = str.toString().trim();
                    choices.setVisibility(query.isEmpty() ? View.VISIBLE : View.GONE);
                    matches.removeAllViews();
                    if (query.isEmpty()) return;
                    TextView info = label(matches, Lang.t("搜索中…"), 14, SECOND, false, 8);
                    pending = () -> {
                        if (!ref[0].isShowing()) return;
                        gallery.request(
                            (c, g) -> {
                                java.util.List<JSONObject> rows = Gallery.media(
                                    gallery.list(c, "search", 0, query).getJSONArray("items")
                                );
                                gallery.ui(g, () -> {
                                    if (!info.isAttachedToWindow()) return;
                                    info.setText(
                                        rows.isEmpty() ? Lang.t("本页没有匹配的影像") : Lang.t("匹配影像")
                                    );
                                    for (int i = 0; i < Math.min(3, rows.size()); i++) {
                                        JSONObject item = rows.get(i);
                                        LinearLayout hit = option(
                                            matches,
                                            item.optString("kind").equals("video") ? "Film" : "Image",
                                            item.optString("name"),
                                            date(gallery.time(item), Lang.t("yyyy年M月d日")),
                                            v -> {
                                                ref[0].dismiss();
                                                gallery.openResult(c, item);
                                            }
                                        );
                                        if (item.optString("kind").equals("image")) {
                                            ImageView art = (ImageView) hit.getChildAt(0);
                                            art.getLayoutParams().width =
                                                art.getLayoutParams().height = dp(40);
                                            art.setScaleType(ImageView.ScaleType.CENTER_CROP);
                                            art.setBackground(box(PANEL, 8, 0));
                                            art.setClipToOutline(true);
                                            gallery.loadImage(c, g, item, art, false);
                                        }
                                    }
                                    if (rows.size() > 3) add(
                                        matches,
                                        button(Lang.t("查看全部结果"), false, v -> submit.run()),
                                        44,
                                        8
                                    );
                                });
                            },
                            info
                        );
                    };
                    timer.postDelayed(pending, 260);
                }

                public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

                public void onTextChanged(CharSequence s, int start, int before, int count) {}
            }
        );
        ref[0] = sheet(panel);
        keyboard(field);
    }

    String dirName() {
        return new BackupSettings(this).label();
    }

    void backupSheet() {
        if (Backup.active.get() || prefs.getBoolean("queuePaused", false)) {
            new BackupSettings(this).tasks();
            return;
        }
        LinearLayout panel = col();
        panel.setBackground(box(PAPER, 28, HAIR));
        pad(panel, 20, 15, 20, 17);
        Dialog d = new Dialog(this, android.R.style.Theme_Material_Dialog_NoActionBar);
        Window win = d.getWindow();
        win.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        win.setDimAmount(.46f);
        WindowManager.LayoutParams at = win.getAttributes();
        at.y = dp(9);
        win.setAttributes(at);
        LinearLayout head = add(panel, row(), 38, 0);
        fit(head, icon("CloudUpload", 22, TEAL), 22, 22);
        gap(head, 8);
        flex(head, single(Lang.t("手机备份"), 18, TEXT, true), F);
        fit(head, action("X", Lang.t("收起"), 18, 36, SECOND, v -> d.dismiss()), 36, 36);
        add(panel, single(dirName(), 14, TEAL, false), 22, 6);
        TextView message = label(panel, pref("result"), 14, SECOND, false, 8);
        message.setMaxLines(4);
        message.setEllipsize(TextUtils.TruncateAt.END);
        ScrollView container = new ScrollView(this);
        container.addView(panel);
        d.setContentView(container);
        d.setCanceledOnTouchOutside(true);
        d.show();
        win.setLayout(Math.min(width() - dp(24), dp(420)), W);
        panel.setPivotY(0);
        panel.setScaleX(.75f);
        panel.setScaleY(.52f);
        panel.setAlpha(.3f);
        panel.animate().scaleX(1).scaleY(1).alpha(1).setDuration(220).start();
        Runnable progress = new Runnable() {
            public void run() {
                String s = pref("result");
                message.setText(s.isEmpty() ? Lang.t("开启备份后，手机删除文件不会影响云端原件。") : s);
                if (d.isShowing()) message.postDelayed(this, 550);
            }
        };
        progress.run();
        d.setOnDismissListener(x -> message.removeCallbacks(progress));
        option(panel, "FolderOpen", Lang.t("本机文件"), Lang.t("浏览并勾选要上传的文件"), v -> {
            d.dismiss();
            localFiles();
        });
        add(
            panel,
            button(Lang.t("备份与存储设置"), true, v -> {
                d.dismiss();
                vault();
            }),
            48,
            20
        );
    }

    void localFiles() {
        startActivityForResult(new Intent(this, LocalFiles.class), 2);
    }

    void choose() {
        if (Backup.active.get()) {
            msg(Lang.t("请等本次备份结束"));
            return;
        }
        startActivityForResult(
            new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            ),
            1
        );
    }

    void vault() {
        gallery.leave();
        screen(2, Lang.t("保险库"), false);
        menu("Settings", Lang.t("账号设置"), v -> account());
        LinearLayout b = put(page, col(), F, W, 3, 16, 0);
        LinearLayout usage = add(b, col(), W, 0);
        GradientDrawable g = new GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            new int[] { 0xffdaeae6, 0xffe3f0eb, 0xfff9dfc3 }
        );
        g.setCornerRadius(dp(23));
        g.setStroke(1, HAIR);
        usage.setBackground(g);
        pad(usage, 18, 15, 18, 14);
        LinearLayout head = add(usage, row(), 23, 0);
        fit(head, icon("HardDrive", 20, SAVED_COLOR), 23, 23);
        gap(head, 7);
        flex(head, single(Lang.t("家庭存储"), 14, TEXT, true), F);
        TextView user = fit(head, single(pref("user"), 12, SECOND, false), W, F);
        user.setMaxWidth(dp(88));
        TextView used = label(usage, Lang.t("正在连接…"), 24, TEXT, true, 13);
        ProgressBar progress = add(
            usage,
            new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal),
            8,
            10
        );
        progress.setMax(1000);
        progress.setProgressDrawable(box(HAIR, 6, 0));
        TextView detail = label(usage, Lang.t("主磁盘空间"), 12, SECOND, false, 8);
        gallery.usage(used, progress, detail);
        LinearLayout local = card(b, 12);
        LinearLayout cloud = option(
            local,
            "CloudDownload",
            Lang.t("云端文件"),
            Lang.t("浏览文件夹，下载原件到手机"),
            v -> new CloudFiles(this).open()
        );
        ((ImageView) cloud.getChildAt(0)).setColorFilter(SAVED_COLOR);
        LinearLayout browse = option(
            local,
            "FolderOpen",
            Lang.t("本机文件"),
            Lang.t("查看手机文件，选择备份到云端"),
            v -> localFiles()
        );
        ((ImageView) browse.getChildAt(0)).setColorFilter(TEAL);
        option(local, "Smartphone", Lang.t("释放手机空间"), Lang.t("核验云端原件后移入手机回收站"), v ->
            new SpaceCleanup(this).open()
        );
        if (Backup.active.get()) {
            // Let the storage summary and file controls draw before building the settings below.
            b.postOnAnimation(() -> b.post(() -> {
                if (b.isAttachedToWindow() && b.getParent() == page) vaultBackup(b);
            }));
        } else vaultBackup(b);
    }

    private void vaultBackup(LinearLayout b) {
        BackupSettings manager = new BackupSettings(this);
        LinearLayout backup = card(b, 12);
        pad(backup, 15, 13, 15, 13);
        LinearLayout top = add(backup, row(), 25, 0);
        fit(top, icon("CloudUpload", 21, TEAL), 21, 21);
        gap(top, 8);
        flex(top, single(Lang.t("文件夹备份"), 17, TEXT, true), F);
        TextView help = fit(top, single(Lang.t("记录"), 13, TEAL, false), W, F);
        click(help, v -> backupSheet());
        result = label(backup, "", 13, SECOND, false, 10);
        result.setMaxLines(3);
        result.setEllipsize(TextUtils.TruncateAt.END);
        run = add(
            backup,
            button(Lang.t("立即备份"), true, v -> {
                if (!prefs.contains("dir")) {
                    choose();
                    return;
                }
                manager.startFolders();
            }),
            44,
            14
        );
        sync();
        LinearLayout settings = card(b, 12);
        manager.configure(settings);
        option(settings, "FolderOpen", Lang.t("网页文件管理"), Lang.t("所有文件、私密空间和外链"), v -> web()
        );
        label(b, Lang.t("手动备份可切到后台继续。定期备份和自动重试仅使用非计费网络。"), 12, SECOND, false, 9);
    }

    void web() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(pref("base"))));
        } catch (Exception e) {
            msg(Lang.t("未找到浏览器"));
        }
    }

    void switchLanguage() {
        if (Backup.active.get() || downloads.running || (signIn != null && signIn.busy)) {
            msg(Lang.t("传输中，请稍后再切换语言"));
            return;
        }
        Lang.toggle(this);
    }

    void account() {
        LinearLayout panel = col();
        label(panel, Lang.t("账号与设备"), 22, TEXT, true, 0);
        option(panel, "UserRound", pref("user"), pref("device"), null);
        option(panel, "Server", Lang.t("家庭服务器"), pref("base"), v -> web());
        LinearLayout language = option(panel, "Globe", Lang.t("语言"), Lang.other(), null);
        fit(language, icon("ChevronRight", 16, DIM), 16, 16);
        label(panel, Lang.t("栖云 4.2.4  ·  退出后将取消定期备份并释放目录授权。"), 13, SECOND, false, 12);
        Dialog d = sheet(panel);
        click(language, v -> {
            d.dismiss();
            switchLanguage();
        });
        TextView exit = add(
            panel,
            button(Lang.t("退出登录"), false, v -> {
                if (Backup.active.get()) {
                    msg(Lang.t("请等待备份结束"));
                    return;
                }
                d.dismiss();
                logout();
            }),
            46,
            16
        );
        exit.setTextColor(RED);
    }

    void login() {
        transfer = null;
        albumBackup = null;
        tab = 0;
        top = null;
        result = run = null;
        dock = orb = null;
        root = null;
        page = bar = null;
        scroll = null;
        signIn = new SignIn(this);
        signIn.show();
    }

    void release(String path) {
        if (!path.isEmpty()) try {
            getContentResolver()
                .releasePersistableUriPermission(Uri.parse(path), Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) {}
    }

    void logout() {
        Periodic.cancel(this);
        BackupQueue.get(this).clear();
        for (String dir : BackupQueue.roots(prefs)) release(dir);
        release(pref("browseTree"));
        Client client;
        try {
            client = new Client(prefs);
        } catch (Exception ignored) {
            client = null;
        }
        final Client old = client;
        if (gallery != null) {
            gallery.close();
            gallery = null;
        }
        String recent = pref("base");
        prefs.edit().clear().putString("recentServer", recent).apply();
        BackupSettings.releaseUnused(this);
        show();
        if (old != null) new Thread(() -> {
            try {
                old.call(new org.json.JSONObject().put("action", "logout"));
            } catch (Exception e) {
                runOnUiThread(() -> msg(Lang.t("本地已退出。请在网页移除该设备会话。")));
            }
        }).start();
    }

    @Override
    protected void onActivityResult(int request, int code, Intent data) {
        super.onActivityResult(request, code, data);
        if (request == SpaceCleanup.TRASH) {
            msg(code == RESULT_OK ? Lang.t("已移入手机回收站，云端原件保留") : Lang.t("已取消清理"));
            if (gallery != null && gallery.device.active) gallery.load();
            return;
        }
        if (request == PairScanner.SCAN) {
            if (code == RESULT_OK && data != null && signIn != null) signIn.scanned(
                data.getStringExtra("qr")
            );
            return;
        }
        if (request == Downloads.PICK) {
            if (code == RESULT_OK && data != null && data.getData() != null) downloads.receive(
                data.getData()
            );
            else downloads.pending = null;
            return;
        }
        if (request == MediaActions.TRASH) {
            if (
                gallery != null && gallery.device.active && (code == RESULT_OK || Build.VERSION.SDK_INT < 30)
            ) gallery.load();
            return;
        }
        if (request == 2) {
            if (code == RESULT_OK && gallery != null && tab == 0 && !gallery.child) gallery.home();
            else if (code == RESULT_OK && gallery != null && tab == 2) vault();
            return;
        }
        if (request != 1) return;
        if (code != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            new BackupSettings(this).add(uri);
        } catch (Exception e) {
            msg(Lang.t("无法持续读取，请选择本机文件夹"));
        }
    }
}
