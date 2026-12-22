package cn.qiyun.home;

import static cn.qiyun.home.Ui.*;

import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;

// Only a confirmed miss gets a badge. An unavailable or incomplete cloud list is inconclusive.
final class BackupMarkers {

    final Gallery gallery;
    final Main m;
    final ExecutorService worker = Executors.newSingleThreadExecutor();
    final Map<String, ImageView> badges = new HashMap<>();
    final Map<String, Integer> states = new HashMap<>();
    Future<?> job;
    int request;
    boolean checking;

    BackupMarkers(Gallery g) {
        gallery = g;
        m = g.m;
    }

    void clearViews() {
        badges.clear();
    }

    void cancel() {
        request++;
        if (job != null) job.cancel(true);
        states.clear();
        clearViews();
        checking = false;
    }

    void close() {
        cancel();
        worker.shutdownNow();
    }

    int state(JSONObject file) {
        if (!gallery.device.active) return LocalFiles.SAVED;
        return states.getOrDefault(file.optString("id"), LocalFiles.UNKNOWN);
    }

    void bind(JSONObject item, FrameLayout tile) {
        ImageView badge = m.overlay(
            tile,
            m.icon("CloudOff", 13, LIGHT),
            21,
            21,
            Gravity.TOP | Gravity.RIGHT,
            5,
            5
        );
        badge.setBackground(m.box(0x71040d14, 11, 0));
        m.pad(badge, 4, 4, 4, 4);
        badge.setContentDescription(Lang.t("未备份"));
        badge.setVisibility(state(item) == LocalFiles.MISSING ? View.VISIBLE : View.GONE);
        badges.put(item.optString("id"), badge);
    }

    void display(JSONObject file, int state) {
        String key = file.optString("id");
        states.put(key, state);
        ImageView badge = badges.get(key);
        if (badge != null) badge.setVisibility(state == LocalFiles.MISSING ? View.VISIBLE : View.GONE);
        if (gallery.deck != null && gallery.deck.item() == file) gallery.deck.showStatus();
    }

    void scan(List<JSONObject> items) {
        if (job != null) job.cancel(true);
        int token = ++request;
        checking = true;
        states.clear();
        for (ImageView b : badges.values()) b.setVisibility(View.GONE);
        job = worker.submit(() -> {
            try {
                Backup reader = new Backup(m.getApplicationContext());
                CloudIndex index = CloudIndex.read(new Client(m.prefs), reader::check);
                for (JSONObject f : items) {
                    reader.check();
                    try {
                        boolean present =
                            index.mayContain(f.optLong("size", -1)) &&
                            index.contains(reader.fingerprint(DevicePhotos.uri(f)));
                        m.runOnUiThread(() -> {
                            if (token == request) display(f, present ? LocalFiles.SAVED : LocalFiles.MISSING);
                        });
                    } catch (InterruptedException e) {
                        return;
                    } catch (Exception unreadable) {}
                }
            } catch (Exception unavailable) {} finally {
                m.runOnUiThread(() -> {
                    if (token != request) return;
                    checking = false;
                    if (gallery.deck != null) gallery.deck.showStatus();
                });
            }
        });
    }
}
