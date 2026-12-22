package cn.qiyun.home;

import static cn.qiyun.home.Ui.*;

import android.app.Dialog;
import android.content.*;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.view.*;
import android.widget.*;
import androidx.core.content.FileProvider;
import java.io.*;
import java.net.*;
import java.util.*;
import org.json.*;

final class MediaActions {

    final Preview preview;
    final Gallery gallery;
    final Main m;
    boolean exporting, deleting;
    static final int TRASH = 74;

    MediaActions(Preview p) {
        preview = p;
        gallery = p.gallery;
        m = p.m;
    }

    void send(Uri uri, boolean video) {
        try {
            String mime = m.getContentResolver().getType(uri);
            Intent share = new Intent(Intent.ACTION_SEND)
                .setType(mime != null ? mime : video ? "video/*" : "image/*")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            share.setClipData(ClipData.newRawUri(Lang.t("栖云"), uri));
            m.startActivity(Intent.createChooser(share, Lang.t("分享原件")));
        } catch (RuntimeException e) {
            m.msg(Lang.t("无法分享，请检查文件权限"));
        }
    }

    static void clearExpired(File cache) {
        File[] exports = new File(cache, "exports").listFiles();
        if (exports == null) return;
        long cutoff = System.currentTimeMillis() - 86400000L;
        for (File file : exports) if (file.isFile() && file.lastModified() < cutoff) file.delete();
    }

    void share() {
        if (exporting) return;
        JSONObject item = preview.item();
        if (gallery.device.active) {
            send(DevicePhotos.uri(item), false);
            return;
        }
        String id = item.optString("id");
        if (!id.matches("[a-f0-9]{64}")) return;
        boolean video = "video".equals(item.optString("kind"));
        if (video) preview.pause();
        exporting = true;
        m.msg(Lang.t("正在准备分享原件…"));
        gallery.request(
            (client, g) -> {
                File output = null;
                try {
                    File folder = new File(m.getCacheDir(), "exports");
                    if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException(
                        Lang.t("无法创建分享缓存")
                    );
                    String name = item.optString("name");
                    String ext = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
                    if (!ext.matches("[a-z0-9]{2,6}")) ext = video ? "mp4" : "jpg";
                    long size = item.getLong("size");
                    if (size > folder.getUsableSpace() - 16 * 1024 * 1024) throw new IOException(
                        Lang.t("手机空间不足，无法分享原件")
                    );
                    output = File.createTempFile("qiyun-", "." + ext, folder);
                    HttpURLConnection conn = (HttpURLConnection) new URL(
                        client.base + "/file/" + id
                    ).openConnection();
                    try {
                        conn.setInstanceFollowRedirects(false);
                        conn.setConnectTimeout(10000);
                        conn.setReadTimeout(30000);
                        conn.setRequestProperty("Authorization", "Bearer " + client.token);
                        if (conn.getResponseCode() != 200) throw new IOException(Lang.t("无法下载原件"));
                        try (
                            InputStream in = conn.getInputStream();
                            OutputStream out = new FileOutputStream(output)
                        ) {
                            byte[] b = new byte[65536];
                            int n;
                            long saved = 0;
                            while ((n = in.read(b)) != -1) {
                                if (preview.closed || Thread.currentThread().isInterrupted()) return;
                                saved += n;
                                if (saved > size) throw new IOException(Lang.t("文件大小不符"));
                                out.write(b, 0, n);
                            }
                            if (saved != size) throw new IOException(Lang.t("原件下载不完整"));
                        }
                    } finally {
                        conn.disconnect();
                    }
                    Uri uri = FileProvider.getUriForFile(m, m.getPackageName() + ".export", output);
                    output = null;
                    gallery.ui(g, () -> {
                        if (!preview.closed && preview.item() == item) send(uri, video);
                    });
                } finally {
                    if (output != null) output.delete();
                    gallery.ui(g, () -> exporting = false);
                }
            },
            null
        );
    }

    static Backup.Item backupItem(JSONObject file) {
        List<String> folders = new ArrayList<>();
        for (String part : file.optString("relative", "").split("/")) if (
            !part.isEmpty() && !part.equals(".") && !part.equals("..")
        ) folders.add(part);
        if (folders.isEmpty()) folders.add("Pictures");
        return new Backup.Item(
            DevicePhotos.uri(file),
            file.optString("name"),
            folders,
            file.optLong("modified") * 1000
        );
    }

    void backup() {
        JSONObject file = preview.item();
        boolean local = gallery.device.active;
        int state = gallery.device.markers.state(file);
        if (!local || state == LocalFiles.SAVED) {
            m.msg(local ? Lang.t("云端已有相同内容") : Lang.t("原件已保存在云端"));
            return;
        }
        if (state != LocalFiles.MISSING) {
            if (!gallery.device.markers.checking) gallery.device.markers.scan(gallery.photos);
            m.msg(Lang.t("正在核对云端备份，请稍后查看"));
            return;
        }
        LinearLayout panel = m.col();
        Backup.Item item = backupItem(file);
        List<String> folders = item.path;
        m.label(panel, Lang.t("备份这张照片"), 20, TEXT, true, 0);
        m.label(
            panel,
            file.optString("name") + "  ·  " + m.bytes(file.optLong("size")),
            14,
            SECOND,
            false,
            10
        );
        m.label(
            panel,
            Lang.t("手机备份 / ") + m.pref("device") + " / " + String.join(" / ", folders),
            14,
            TEAL,
            false,
            10
        );
        Dialog d = m.sheet(panel);
        m.add(
            panel,
            m.button(Lang.t("备份到云端"), true, v -> {
                d.dismiss();
                if (!Backup.active.compareAndSet(false, true)) {
                    m.msg(Lang.t("已有备份正在运行"));
                    return;
                }
                Uri uri = DevicePhotos.uri(file);
                Backup backup = new Backup(m.getApplicationContext());
                int current = gallery.generation;
                m.msg(Lang.t("正在备份照片…"));
                new Thread(
                    () -> {
                        Set<Uri> done = new HashSet<>();
                        String report = backup.selected(
                            Collections.singletonList(item),
                            done,
                            status -> {},
                            true
                        );
                        gallery.ui(current, () -> {
                            if (done.contains(uri)) {
                                gallery.device.markers.scan(gallery.photos);
                                gallery.device.markers.display(file, LocalFiles.SAVED);
                                m.msg(Lang.t("照片已备份"));
                            } else m.msg(report);
                        });
                    },
                    "qiyun-one-photo"
                ).start();
            }),
            48,
            20
        );
    }

    void trash() {
        if (deleting) return;
        preview.pause();
        JSONObject file = preview.item();
        boolean local = gallery.device.active;
        boolean old = local && Build.VERSION.SDK_INT < 30;
        LinearLayout pane = m.col();
        m.label(
            pane,
            old
                ? Lang.t("在系统相册中管理")
                : local ? Lang.t("移入手机回收站？") : Lang.t("移入云端回收站？"),
            20,
            TEXT,
            true,
            0
        );
        m.label(pane, file.optString("name"), 14, SECOND, false, 9);
        String tip = local
            ? Lang.t("只处理手机上的照片，云端文件保持不变。")
            : Lang.t("手机原件会保留，可在栖云网页的回收站中恢复。");
        if (local && gallery.device.markers.state(file) != LocalFiles.SAVED) tip =
            Lang.t("尚未确认云端有备份。") + tip;
        m.label(pane, tip, 14, SECOND, false, 10);
        Dialog d = m.sheet(pane);
        TextView action = m.add(
            pane,
            m.button(
                old ? Lang.t("打开系统相册") : local ? Lang.t("继续到系统确认") : Lang.t("移入云端回收站"),
                false,
                v -> {
                    d.dismiss();
                    if (local) {
                        try {
                            Uri uri = DevicePhotos.uri(file);
                            if (Build.VERSION.SDK_INT >= 30) {
                                m.startIntentSenderForResult(
                                    MediaStore.createTrashRequest(
                                        m.getContentResolver(),
                                        Collections.singletonList(uri),
                                        true
                                    ).getIntentSender(),
                                    TRASH,
                                    null,
                                    0,
                                    0,
                                    0
                                );
                            } else {
                                m.startActivityForResult(
                                    new Intent(Intent.ACTION_VIEW)
                                        .setDataAndType(uri, "image/*")
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                                    TRASH
                                );
                            }
                        } catch (Exception ex) {
                            m.msg(Lang.t("系统无法移动照片，请在手机相册中操作"));
                        }
                        return;
                    }
                    deleting = true;
                    gallery.request(
                        (client, g) -> {
                            try {
                                client.call(
                                    new JSONObject().put("action", "trash").put("id", file.getString("id"))
                                );
                                gallery.ui(g, () -> {
                                    if (gallery.deck != null) gallery.deck.close();
                                    gallery.remove(file);
                                    m.msg(Lang.t("已移入云端回收站"));
                                });
                            } finally {
                                gallery.ui(g, () -> deleting = false);
                            }
                        },
                        null
                    );
                }
            ),
            48,
            20
        );
        action.setTextColor(RED);
        m.add(pane, m.button(Lang.t("取消"), false, v -> d.dismiss()), 46, 8);
    }
}
