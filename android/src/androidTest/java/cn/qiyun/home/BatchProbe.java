package cn.qiyun.home;

import android.app.Instrumentation;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import androidx.core.content.FileProvider;
import java.io.*;
import java.util.*;
import org.json.*;

// Run only on an empty disposable emulator with a local temporary server.
// No test-only receiver, token or test dependencies in the application APK.
public final class BatchProbe extends Instrumentation {
    private Bundle args;
    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        this.args = args;
        start();
    }

    @Override public void onStart() {
        Bundle out = new Bundle();
        try {
            runQueue();
            out.putString("result", "BATCH_PROBE_OK");
            finish(-1, out);
        } catch (Throwable e) {
            out.putString("result", android.util.Log.getStackTraceString(e));
            finish(1, out);
        }
    }

    private void runQueue() throws Exception {
        Context ctx = getTargetContext();
        SharedPreferences prefs = Client.prefs(ctx);
        BackupQueue queue = BackupQueue.get(ctx);
        String port = args.getString("port");
        if (!port.matches("[0-9]{1,5}") || prefs.contains("secret") || queue.count() != 0)
            throw new AssertionError("Use a fresh test emulator");
        Client c = new Client("http://10.0.2.2:" + port);
        c.token = c.call(new JSONObject().put("action", "login").put("name", "admin")
            .put("password", args.getString("password")).put("device", "Local test")).getString("token");
        if (!c.supportsBatch()) throw new AssertionError("Missing batch support");
        prefs.edit().putString("base", c.base).putString("secret", Client.encrypt(c.token)).commit();
        boolean preview = "preview".equals(args.getString("photos"));
        if (preview || "9000".equals(args.getString("photos"))) {
            try { new TimelineProbe(this).run(preview); }
            finally { prefs.edit().remove("secret").remove("base").commit(); }
            return;
        }
        File dir = new File(ctx.getCacheDir(), "exports");
        dir.mkdirs();
        List<Backup.Item> group = new ArrayList<>();
        for (int i = 0; i < 68; i++) {
            String name = "sample-" + i + (i == 66 ? ".mp4" : i == 4 || i == 5 ? ".jpg" : ".txt");
            File sample = new File(dir, name);
            try (OutputStream stream = new FileOutputStream(sample)) {
                if (i == 4 || i == 5) {
                    android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(960, 720, android.graphics.Bitmap.Config.ARGB_8888);
                    b.eraseColor(i == 4 ? 0xff369aa9 : 0xffff9030);
                    if (!b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, stream)) throw new AssertionError();
                } else if (i == 66) {
                    try (InputStream src = new FileInputStream(new File(ctx.getCacheDir(), "poster.mp4"))) {
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = src.read(buf)) > 0) stream.write(buf, 0, n);
                    }
                } else stream.write(i);
                if (i == 67) stream.write(new byte[4194304]);
            }
            Uri uri = FileProvider.getUriForFile(ctx, "cn.qiyun.home.export", sample);
            group.add(new Backup.Item(uri, name, Arrays.asList("Local"), 0));
        }
        // Simulate a previously started legacy task, including a nonzero offset.
        Backup.Item first = group.get(0);
        Backup.Fingerprint fp = new Backup(ctx).fingerprint(first.uri);
        JSONObject start = c.call(new JSONObject().put("action", "begin").put("name", first.name)
            .put("size", fp.size).put("sha256", fp.hash)
            .put("folders", new JSONArray(Arrays.asList("手机备份","Android","Local"))));
        c.request("/chunk/" + start.getString("id") + "?offset=0", new byte[]{0}, 1);
        Backup.active.set(true);
        new Backup(ctx).selected(group.subList(0, 2), false);
        Backup.release();
        if (queue.count() != 0) throw new AssertionError(queue.sample());
        // A paused queue must persist every row, even across a new worker.
        Backup.active.set(true);
        prefs.edit().putBoolean("queuePaused", true).commit();
        new Backup(ctx).selected(group.subList(2, group.size()), false);
        Backup.release();
        if (queue.count() != 66 || queue.pending(false)) throw new AssertionError("Pause lost rows");
        prefs.edit().remove("queuePaused").commit();
        queue.resume();
        Backup.active.set(true);
        new Backup(ctx).execute(false, false, true);
        if (queue.count() != 0) throw new AssertionError(queue.sample());
        Backup.active.set(true);
        new Backup(ctx).selected(group, true);
        Backup.release();
        if (queue.count() != 0) throw new AssertionError(queue.sample());
        CloudIndex hashes = CloudIndex.read(c, () -> {});
        for (Backup.Item item : group) {
            if (!hashes.contains(new Backup(ctx).fingerprint(item.uri))) throw new AssertionError(item.name);
        }
        prefs.edit().remove("secret").remove("base").commit();
    }
}
