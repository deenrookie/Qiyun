package cn.qiyun.home;

import android.content.*;
import android.database.Cursor;
import android.graphics.*;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.util.Size;
import java.io.*;
import java.util.*;
import org.json.*;

// The timeline needs only compact metadata. Only the current page is converted to gallery items.
final class DevicePhotos {

    private static final Uri IMAGES = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
    private static final String[] FIELDS = {
        "_id",
        "_display_name",
        "_size",
        "datetaken",
        "date_added",
        "date_modified",
        "width",
        "height",
        "orientation",
        "bucket_display_name",
    };

    final List<JSONObject> items = new ArrayList<>();
    static final String FAVORITES = "/liked";

    static final class Album {

        int count;
        JSONObject cover;

        private Photo newest;

        void add(Photo item) {
            count++;
            if (
                newest == null || item.time > newest.time || (item.time == newest.time && item.id > newest.id)
            ) newest = item;
        }
    }

    final Map<String, Album> albums = new LinkedHashMap<>();
    final int total, offset;
    private final List<Photo> matches = new ArrayList<>();
    final JSONArray months = new JSONArray();

    List<JSONObject> range(int start) throws JSONException {
        List<JSONObject> out = new ArrayList<>();
        for (int i = start; i < Math.min(total, start + 200); i++) out.add(matches.get(i).item());
        return out;
    }

    BackupPlan backupPlan() {
        // matches is immutable once this index is handed to the timeline.
        List<Photo> snapshot = matches;
        return new BackupPlan(snapshot.size(), i -> {
            Photo p = snapshot.get(i);
            return MediaActions.backupItem(ContentUris.withAppendedId(IMAGES, p.id), p.name, p.relative, p.modified);
        });
    }

    private static final class Photo {

        final String name, album, relative;
        boolean liked;
        final long id, time, size, modified;
        final int width, height, angle;

        Photo(Cursor c, String name, String album) {
            this.name = name;
            this.album = album;
            relative = c.getColumnCount() > 10 && !c.isNull(10) ? c.getString(10) : c.getString(9);
            id = c.getLong(0);
            size = c.getLong(2);
            modified = c.getLong(5);
            long shot = c.getLong(3) / 1000;
            time = shot > 0 ? shot : c.getLong(4) > 0 ? c.getLong(4) : modified;
            angle = c.getInt(8);
            boolean swap = angle % 180 != 0;
            width = c.getInt(swap ? 7 : 6);
            height = c.getInt(swap ? 6 : 7);
        }

        String key() {
            return "phone:" + id + ":" + modified + ":" + size;
        }

        JSONObject item() throws JSONException {
            JSONObject f = new JSONObject()
                .put("id", key())
                .put("mediaId", id)
                .put("angle", angle)
                .put("star", liked)
                .put("kind", "image")
                .put("shot", time)
                .put("size", size)
                .put("name", name)
                .put("album", album)
                .put("relative", relative)
                .put("modified", modified);
            if (width > 0 && height > 0) f.put(
                "meta",
                new JSONObject().put("width", width).put("height", height)
            );
            return f;
        }
    }

    DevicePhotos(ContentResolver resolver, String album, String search, int start, Set<String> favorites)
        throws Exception {
        String query = search.toLowerCase(Locale.ROOT);

        String[] columns = FIELDS;
        if (Build.VERSION.SDK_INT >= 29) {
            columns = Arrays.copyOf(FIELDS, FIELDS.length + 1);
            columns[FIELDS.length] = "relative_path";
        }
        try (Cursor c = resolver.query(IMAGES, columns, PhotoLibrary.visibleImages(), null, null)) {
            if (c == null) throw new IOException();
            while (c.moveToNext()) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                if (c.isNull(1) || c.getLong(2) <= 0) continue;
                String bucket = PhotoLibrary.albumName(c.isNull(9) ? "Pictures" : c.getString(9));
                String name = c.getString(1);
                Photo photo = new Photo(c, name, bucket);
                photo.liked = !favorites.isEmpty() && favorites.contains(photo.key());
                albums.computeIfAbsent("", key -> new Album()).add(photo);
                albums.computeIfAbsent(bucket, key -> new Album()).add(photo);
                if (photo.liked) albums.computeIfAbsent(FAVORITES, key -> new Album()).add(photo);
                if (
                    !album.isEmpty() && !(FAVORITES.equals(album) ? photo.liked : album.equals(bucket))
                ) continue;
                if (!query.isEmpty() && !name.toLowerCase(Locale.ROOT).contains(query)) continue;
                matches.add(photo);
            }
        }
        for (Album a : albums.values()) a.cover = a.newest.item();
        matches.sort((a, b) -> a.time != b.time ? Long.compare(b.time, a.time) : Long.compare(b.id, a.id));
        total = matches.size();
        offset = Math.min(start, (Math.max(0, total - 1) / 200) * 200);
        items.addAll(range(offset));
        java.text.SimpleDateFormat format = new java.text.SimpleDateFormat("yyyy-MM", Locale.US);
        String last = "";
        for (int i = 0; i < total; i++) {
            String key = format.format(new Date(matches.get(i).time * 1000));
            if (!last.equals(key)) months.put(new JSONObject().put("key", key).put("offset", i));
            last = key;
        }
    }

    static Uri uri(JSONObject item) {
        return ContentUris.withAppendedId(IMAGES, item.optLong("mediaId"));
    }

    static Bitmap read(ContentResolver resolver, JSONObject item, boolean full) throws IOException {
        Uri uri = uri(item);
        if (!full && Build.VERSION.SDK_INT >= 29) {
            try {
                Bitmap thumb = resolver.loadThumbnail(uri, new Size(480, 480), null);
                if (thumb != null) return thumb;
            } catch (IOException ignored) {}
        }
        int limit = full ? 2560 : 480;
        if (Build.VERSION.SDK_INT >= 28) {
            return ImageDecoder.decodeBitmap(
                ImageDecoder.createSource(resolver, uri),
                (decoder, info, src) -> {
                    int side = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                    decoder.setTargetSampleSize(Math.max(1, (side + limit - 1) / limit));
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                }
            );
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        try (InputStream in = resolver.openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, opts);
        }
        opts.inJustDecodeBounds = false;
        opts.inSampleSize = 1;
        while (Math.max(opts.outWidth, opts.outHeight) / opts.inSampleSize > limit) opts.inSampleSize *= 2;
        try (InputStream in = resolver.openInputStream(uri)) {
            Bitmap bitmap = BitmapFactory.decodeStream(in, null, opts);
            if (bitmap == null) throw new IOException();
            Matrix rotation = new Matrix();
            rotation.setRotate(item.optInt("angle"));
            return Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(), rotation, true);
        }
    }
}
