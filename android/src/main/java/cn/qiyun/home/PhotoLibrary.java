package cn.qiyun.home;

import android.Manifest;
import android.app.Activity;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import java.io.IOException;
import java.util.*;

final class PhotoLibrary {

    static final int PERMISSION = 43;

    private static String permission() {
        return Build.VERSION.SDK_INT >= 33
            ? Manifest.permission.READ_MEDIA_IMAGES
            : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    static boolean full(Activity m) {
        return m.checkSelfPermission(permission()) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean allowed(Activity m) {
        return (
            full(m) ||
            (Build.VERSION.SDK_INT >= 34 &&
                m.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) ==
                PackageManager.PERMISSION_GRANTED)
        );
    }

    static void request(Activity m) {
        String[] permissions = Build.VERSION.SDK_INT >= 34
            ? new String[] { permission(), Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED }
            : new String[] { permission() };
        m.requestPermissions(permissions, PERMISSION);
    }

    static String albumName(String folder) {
        switch (folder.toLowerCase(Locale.ROOT)) {
            case "camera":
            case "dcim":
                return Lang.t("相机");
            case "screenshots":
            case "screenshot":
                return Lang.t("截图");
            case "weixin":
            case "wechat":
            case "micromsg":
                return Lang.t("微信");
            case "download":
            case "downloads":
                return Lang.t("下载");
            case "pictures":
                return Lang.t("图片");
            default:
                return folder;
        }
    }

    static String visibleImages() {
        if (Build.VERSION.SDK_INT >= 30) return "is_pending=0 AND is_trashed=0";
        return Build.VERSION.SDK_INT >= 29 ? "is_pending=0" : null;
    }

    static List<LocalFiles.Entry> read(Context context) throws Exception {
        ContentResolver resolver = context.getContentResolver();
        Map<String, String> versions = new HashMap<>();
        Uri collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        ArrayList<String> cols = new ArrayList<>(
            Arrays.asList(
                "_id",
                "_display_name",
                "mime_type",
                "_size",
                "date_modified",
                "bucket_display_name"
            )
        );
        if (Build.VERSION.SDK_INT >= 29) cols.add("relative_path");
        if (Build.VERSION.SDK_INT >= 30) {
            cols.add("volume_name");
            cols.add("generation_modified");
        }
        List<LocalFiles.Entry> images = new ArrayList<>();
        String filter = visibleImages();
        try (
            Cursor c = resolver.query(
                collection,
                cols.toArray(new String[0]),
                filter,
                null,
                "date_added DESC, _id DESC"
            )
        ) {
            if (c == null) throw new IOException(Lang.t("无法读取照片"));
            while (c.moveToNext()) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                if (c.isNull(1) || c.getLong(3) <= 0) continue;
                ArrayList<String> path = new ArrayList<>();
                if (Build.VERSION.SDK_INT >= 29 && !c.isNull(6)) {
                    for (String part : c.getString(6).split("/")) if (
                        !part.isEmpty() && !part.equals(".") && !part.equals("..")
                    ) path.add(part);
                }
                if (path.isEmpty()) path.add(c.isNull(5) ? "Pictures" : c.getString(5));
                Uri uri = ContentUris.withAppendedId(collection, c.getLong(0));
                LocalFiles.Entry photo = new LocalFiles.Entry(
                    uri,
                    c.getString(1),
                    c.getString(2),
                    c.getLong(3),
                    c.getLong(4) * 1000L,
                    path,
                    albumName(path.get(path.size() - 1))
                );
                // A MediaStore generation is meaningful only within its volume's current database version.
                if (Build.VERSION.SDK_INT >= 30 && !c.isNull(7) && !c.isNull(8) && c.getLong(8) > 0) {
                    String volume = c.getString(7);
                    if (!versions.containsKey(volume)) {
                        try {
                            versions.put(volume, MediaStore.getVersion(context, volume));
                        } catch (RuntimeException unavailable) {
                            versions.put(volume, null);
                        }
                    }
                    String version = versions.get(volume);
                    if (version != null) photo.signature =
                        volume +
                        ":" +
                        version +
                        ":" +
                        c.getLong(8) +
                        ":" +
                        uri +
                        ":" +
                        photo.size +
                        ":" +
                        photo.modified;
                }
                images.add(photo);
            }
        }
        return images;
    }
}
