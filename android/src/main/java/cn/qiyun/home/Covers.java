package cn.qiyun.home;

import android.content.ContentResolver;
import android.graphics.*;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.util.Size;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.json.JSONObject;

// Optional, bounded cache writes. Never retain an original or a URI after its grant is released.
final class Covers {
    private final Client client;
    private final ByteArrayOutputStream frame = new ByteArrayOutputStream();
    private int count;
    private long cooldown;

    Covers(Client client) { this.client = client; }

    private static Bitmap read(ContentResolver resolver, Uri uri, int side, boolean movie) throws Exception {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                Bitmap b = resolver.loadThumbnail(uri, new Size(side, side), null);
                if (b != null) return b;
            } catch (Exception ignored) {}
        }
        if (movie) {
            if (Build.VERSION.SDK_INT < 27) return null;
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            try (android.content.res.AssetFileDescriptor afd = resolver.openAssetFileDescriptor(uri, "r")) {
                if (afd == null) return null;
                if (afd.getDeclaredLength() < 0) r.setDataSource(afd.getFileDescriptor());
                else r.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getDeclaredLength());
                return r.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, side, side);
            } finally { r.release(); }
        }
        if (Build.VERSION.SDK_INT >= 28) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri), (decoder, info, src) -> {
                int n = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                decoder.setTargetSampleSize(Math.max(1, (n + side - 1) / side));
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            });
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        try (InputStream in = resolver.openInputStream(uri)) { BitmapFactory.decodeStream(in, null, opts); }
        int n = Math.max(opts.outWidth, opts.outHeight);
        if (n <= 0 || n > 30000) return null;
        opts.inJustDecodeBounds = false;
        opts.inSampleSize = 1;
        while (n / opts.inSampleSize > side) opts.inSampleSize *= 2;
        try (InputStream in = resolver.openInputStream(uri)) { return BitmapFactory.decodeStream(in, null, opts); }
    }

    void add(ContentResolver resolver, Uri uri, String name, String id, String hash) {
        JSONObject policy = client.covers;
        if (policy == null || policy.optInt("v") != 1 || cooling()) return;
        String ext = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        boolean movie = ext.matches("mp4|m4v|mov|avi|webm|mkv|mts|m2ts");
        boolean special = ext.matches("heif|heic|hif|avif|dng|raw|arw|nef|cr2|cr3|raf|rw2|orf|pef|srw");
        if (!(movie || special || ext.matches("jpg|jpeg|png|webp|gif|bmp"))) return;
        if (!policy.optBoolean(movie ? "video" : special ? "special" : "client")) return;
        int side = Math.min(420, Math.max(128, policy.optInt("side")));
        try {
            Bitmap b = read(resolver, uri, side, movie);
            if (b != null) append(b, id, hash, side);
        } catch (Exception ignored) {}
    }

    void append(Bitmap b, String id, String hash, int side) {
        if (!id.matches("[0-9a-f]{64}") || !hash.matches("[0-9a-f]{64}") || cooling()) return;
        try {
            int n = Math.max(b.getWidth(), b.getHeight());
            if (n > side) b = Bitmap.createScaledBitmap(b, Math.max(1,b.getWidth()*side/n), Math.max(1,b.getHeight()*side/n),true);
            ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
            if (!b.compress(Bitmap.CompressFormat.JPEG, 78, jpeg) || jpeg.size() > 98304) return;
            if (frame.size() + 132 + jpeg.size() > 2097152 || count >= 32) flush();
            DataOutputStream out = new DataOutputStream(frame);
            out.write((id + hash).getBytes(StandardCharsets.US_ASCII));
            out.writeInt(jpeg.size());
            jpeg.writeTo(out);
            count++;
        } catch (Exception ignored) {}
    }

    private boolean cooling() { return android.os.SystemClock.elapsedRealtime() < cooldown; }

    void flush() {
        try {
            if (count > 0 && !cooling()) client.send("/thumb-batch", frame.size(), frame::writeTo);
        } catch (Exception ignored) {
            cooldown = android.os.SystemClock.elapsedRealtime() + 30000;
        } finally {
            frame.reset();
            count = 0;
        }
    }
}
