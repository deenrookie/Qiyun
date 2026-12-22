package cn.qiyun.home;

import static cn.qiyun.home.Ui.*;

import android.app.Dialog;
import android.content.*;
import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;
import android.widget.*;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.TimeUnit;
import okhttp3.*;
import org.json.JSONObject;

// One foreground queue. Publish each item only after checking the original bytes.
final class Downloads {

    static final int PICK = 86;
    static final OkHttpClient HTTP = Preview.HTTP.newBuilder().readTimeout(60, TimeUnit.SECONDS).build();
    final Main m;
    List<JSONObject> pending;
    volatile boolean cancelled;
    volatile Call active;
    boolean running;
    Dialog progress;
    TextView detail, count;
    ProgressBar bar;

    Downloads(Main m) {
        this.m = m;
    }

    static String folder(JSONObject f) {
        switch (f.optString("kind")) {
            case "image":
                return "Pictures";
            case "video":
                return "Movies";
            default:
                return "Download";
        }
    }

    void ask(List<JSONObject> selected) {
        if (running || pending != null) {
            m.msg(Lang.t("已有下载正在进行"));
            return;
        }
        if (selected.isEmpty()) return;
        List<JSONObject> files = new ArrayList<>(selected);
        long total = 0;
        Set<String> paths = new LinkedHashSet<>();
        for (JSONObject f : files) {
            total += f.optLong("size");
            paths.add(folder(f) + "/栖云");
        }
        LinearLayout pane = m.col();
        boolean modern = Build.VERSION.SDK_INT >= 29;
        m.label(pane, Lang.t("下载到本地"), 21, TEXT, true, 0);
        m.label(
            pane,
            (files.size() == 1
                    ? files.get(0).optString("name")
                    : Lang.t("已选 ") + Lang.count(files.size(), " 项")) +
            "  ·  " +
            m.bytes(total),
            15,
            TEXT,
            false,
            12
        );
        m.label(
            pane,
            modern ? String.join("  ·  ", paths) : Lang.t("请在系统文件管理器中选择保存目录"),
            14,
            SAVED_COLOR,
            false,
            9
        );
        m.label(
            pane,
            Lang.t("保留原始画质，逐个校验文件。同名文件自动另存。下载时请保持应用在前台。"),
            13,
            SECOND,
            false,
            10
        );
        Dialog d = m.sheet(pane);
        m.add(
            pane,
            m.button(modern ? Lang.t("下载原件") : Lang.t("选择保存目录"), true, v -> {
                d.dismiss();
                if (running || pending != null) return;
                pending = files;
                if (modern) receive(null);
                else try {
                    m.startActivityForResult(
                        new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION
                        ),
                        PICK
                    );
                } catch (RuntimeException e) {
                    pending = null;
                    m.msg(Lang.t("无法打开系统文件管理器"));
                }
            }),
            48,
            18
        );
        m.add(pane, m.button(Lang.t("取消"), false, v -> d.dismiss()), 44, 8);
    }

    void receive(Uri tree) {
        if (pending == null || running) return;
        List<JSONObject> files = pending;
        pending = null;
        running = true;
        cancelled = false;
        LinearLayout pane = m.col();
        count = m.label(pane, Lang.t("准备下载…"), 20, TEXT, true, 0);
        detail = m.add(pane, m.single("", 14, SECOND, false), 24, 8);
        bar = m.add(pane, new ProgressBar(m, null, android.R.attr.progressBarStyleHorizontal), 10, 14);
        bar.setMax(1000);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(SAVED_COLOR));
        progress = m.sheet(pane);
        progress.setCanceledOnTouchOutside(false);
        progress.setOnCancelListener(d -> stop());
        m.add(
            pane,
            m.button(Lang.t("停止下载"), false, v -> {
                stop();
                v.setEnabled(false);
                count.setText(Lang.t("正在停止…"));
            }),
            46,
            18
        );
        new Thread(
            () -> {
                int done = 0, failed = 0;
                String reason = "";
                try {
                    Client client = new Client(m.prefs);
                    for (int i = 0; i < files.size() && !cancelled; i++) {
                        try {
                            save(client, files.get(i), tree, i, files.size());
                            done++;
                        } catch (Exception e) {
                            if (cancelled) break;
                            failed++;
                            reason = e instanceof Client.LoginExpired
                                ? Lang.t("会话已失效，请重新登录")
                                : e instanceof InvalidFile
                                    ? e.getMessage()
                                    : Lang.t("请检查连接、存储空间和目录权限");
                            if (e instanceof Client.LoginExpired) break;
                        }
                    }
                } catch (Exception e) {
                    reason = Lang.t("请重新登录后重试");
                    failed = files.size();
                }
                boolean complete = done == files.size();
                String result =
                    (cancelled
                            ? Lang.t("已停止")
                            : failed > 0 ? Lang.t("下载未全部完成") : Lang.t("下载完成")) +
                    Lang.t("  ·  已保存 ") +
                    done +
                    " / " +
                    Lang.count(files.size(), " 项") +
                    (reason.isEmpty() ? "" : "\n" + reason);
                m.runOnUiThread(() -> {
                    running = false;
                    if (m.isDestroyed()) return;
                    progress.dismiss();
                    m.msg(result);
                    if (
                        complete && m.gallery != null && m.gallery.selection.picked.containsAll(files)
                    ) m.gallery.selection.clear();
                });
            },
            "qiyun-download"
        ).start();
    }

    void stop() {
        cancelled = true;
        Call call = active;
        if (call != null) call.cancel();
    }

    static final class InvalidFile extends IOException {

        InvalidFile(String message) {
            super(message);
        }
    }

    void save(Client client, JSONObject file, Uri tree, int index, int total) throws Exception {
        String id = file.getString("id"), name = file.getString("name");
        long size = file.getLong("size");
        if (
            !id.matches("[0-9a-f]{64}") ||
            name.isEmpty() ||
            name.contains("/") ||
            name.contains("\\") ||
            name.equals(".") ||
            name.equals("..") ||
            size < 0
        ) throw new InvalidFile(Lang.t("文件名称或大小无效"));
        String expected = file.getString("hash");
        m.runOnUiThread(() -> {
            detail.setText(name);
            count.setText(Lang.t("正在下载  ") + (index + 1) + " / " + total);
            bar.setProgress(0);
        });
        Request req = new Request.Builder()
            .url(client.base + "/file/" + id + "?download")
            .header("Authorization", "Bearer " + client.token)
            .header("Accept-Encoding", "identity")
            .build();
        Call call = HTTP.newCall(req);
        active = call;
        ContentResolver resolver = m.getContentResolver();
        Uri uri = null;
        boolean published = false;
        try {
            if (cancelled) throw new InterruptedIOException();
            try (Response response = call.execute()) {
                if (response.code() == 401) throw new Client.LoginExpired();
                if (response.code() != 200 || response.body() == null) throw new InvalidFile(
                    Lang.t("原件不可用，请刷新云端列表")
                );
                String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
                String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
                if (mime == null) mime = "application/octet-stream";
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                    values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                    values.put(MediaStore.MediaColumns.RELATIVE_PATH, folder(file) + "/栖云");
                    values.put(MediaStore.MediaColumns.IS_PENDING, 1);
                    Uri collection = folder(file).equals("Pictures")
                        ? MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                        : folder(file).equals("Movies")
                            ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                            : MediaStore.Downloads.EXTERNAL_CONTENT_URI;
                    uri = resolver.insert(collection, values);
                } else {
                    Uri parent = DocumentsContract.buildDocumentUriUsingTree(
                        tree,
                        DocumentsContract.getTreeDocumentId(tree)
                    );
                    uri = DocumentsContract.createDocument(resolver, parent, mime, name);
                }
                if (uri == null) throw new IOException();
                MessageDigest sha = MessageDigest.getInstance("SHA-256");
                long saved = 0, last = 0;
                try (
                    InputStream in = response.body().byteStream();
                    OutputStream out = resolver.openOutputStream(uri, "w")
                ) {
                    if (out == null) throw new IOException();
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        if (cancelled) throw new InterruptedIOException();
                        saved += n;
                        if (saved > size) throw new InvalidFile(Lang.t("原件长度异常"));
                        out.write(buf, 0, n);
                        sha.update(buf, 0, n);
                        long now = android.os.SystemClock.elapsedRealtime();
                        if (now - last > 110) {
                            last = now;
                            int value = (int) ((saved * 1000d) / Math.max(1, size));
                            m.runOnUiThread(() -> bar.setProgress(value));
                        }
                    }
                }
                StringBuilder hash = new StringBuilder();
                for (byte b : sha.digest()) hash
                    .append(Character.forDigit((b & 255) >>> 4, 16))
                    .append(Character.forDigit(b & 15, 16));
                if (saved != size || !expected.equals(hash.toString())) throw new InvalidFile(
                    Lang.t("原件校验失败，请重新扫描云端文件")
                );
                if (cancelled) throw new InterruptedIOException();
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues ready = new ContentValues();
                    ready.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    if (resolver.update(uri, ready, null, null) != 1) throw new IOException();
                }
                published = true;
            }
        } finally {
            active = null;
            if (!published && uri != null) try {
                if (Build.VERSION.SDK_INT >= 29) resolver.delete(uri, null, null);
                else DocumentsContract.deleteDocument(resolver, uri);
            } catch (Exception ignored) {}
        }
    }
}
