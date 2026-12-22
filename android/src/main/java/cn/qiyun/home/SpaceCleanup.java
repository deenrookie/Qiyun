package cn.qiyun.home;

import static cn.qiyun.home.Ui.*;

import android.app.Dialog;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.widget.*;
import java.util.*;
import org.json.*;

final class SpaceCleanup {

    static final int PERMISSION = 92, TRASH = 93;
    private final Main m;
    private final String session;
    private final ContentResolver resolver;
    private static final int LIMIT = 100;

    SpaceCleanup(Main main) {
        m = main;
        resolver = m.getContentResolver();
        session = m.pref("secret");
    }

    boolean allowed(String name) {
        return m.checkSelfPermission("android.permission." + name) == PackageManager.PERMISSION_GRANTED;
    }

    void open() {
        if (Build.VERSION.SDK_INT < 30) {
            m.msg(Lang.t("系统回收站需要 Android 11 或更新版本"));
            return;
        }
        LinearLayout p = m.col();
        m.label(p, Lang.t("释放手机空间"), 22, TEXT, true, 0);
        m.label(
            p,
            Lang.t(
                "仅在授权范围内检查照片与视频，跳过收藏。先在本机比对内容摘要，确认时由服务器复读原件。只发送文件编号、摘要和大小。"
            ),
            14,
            SECOND,
            false,
            12
        );
        m.label(
            p,
            Lang.t("每次最多核对 100 项。移入手机回收站后，实际可用空间以系统清理时间为准。"),
            13,
            SECOND,
            false,
            8
        );
        Dialog d = m.sheet(p);
        m.add(
            p,
            m.button(Lang.t("选择检查范围"), true, v -> {
                d.dismiss();
                if (
                    Build.VERSION.SDK_INT >= 33 &&
                    (!allowed("READ_MEDIA_IMAGES") || !allowed("READ_MEDIA_VIDEO"))
                ) {
                    List<String> names = new ArrayList<>(
                        Arrays.asList(
                            "android.permission.READ_MEDIA_IMAGES",
                            "android.permission.READ_MEDIA_VIDEO"
                        )
                    );
                    if (Build.VERSION.SDK_INT >= 34) names.add(
                        "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"
                    );
                    m.requestPermissions(names.toArray(new String[0]), PERMISSION);
                } else if (
                    Build.VERSION.SDK_INT < 33 && !allowed("READ_EXTERNAL_STORAGE")
                ) m.requestPermissions(
                    new String[] { "android.permission.READ_EXTERNAL_STORAGE" },
                    PERMISSION
                );
                else granted();
            }),
            48,
            16
        );
    }

    void granted() {
        if (
            !(allowed("READ_MEDIA_IMAGES") ||
                allowed("READ_MEDIA_VIDEO") ||
                allowed("READ_MEDIA_VISUAL_USER_SELECTED") ||
                allowed("READ_EXTERNAL_STORAGE"))
        ) {
            m.msg(Lang.t("请先允许读取照片或视频"));
            return;
        }
        LinearLayout p = m.col();
        m.label(p, Lang.t("检查范围"), 20, TEXT, true, 0);
        Dialog d = m.sheet(p);
        m.option(p, "Clock3", Lang.t("30 天前"), Lang.t("按添加与修改时间筛选"), v -> {
            d.dismiss();
            run(true, null);
        });
        m.option(p, "Smartphone", Lang.t("全部已授权媒体"), Lang.t("包含最近添加的照片和视频"), v -> {
            d.dismiss();
            run(false, null);
        });
    }

    static final class Match {

        final String name, id;
        final Uri uri;
        final Backup.Fingerprint file;

        Match(Uri u, String n, String key, Backup.Fingerprint f) {
            uri = u;
            name = n;
            id = key;
            file = f;
        }
    }

    void check() throws InterruptedException {
        if (
            Thread.currentThread().isInterrupted() || session.isEmpty() || !session.equals(m.pref("secret"))
        ) throw new InterruptedException();
    }

    static final String FILTER = "is_pending=0 AND is_trashed=0 AND is_favorite=0 AND _size>0";

    boolean favorite(long id, long modified, long size) {
        return m.prefs
            .getStringSet("deviceLikes", Collections.emptySet())
            .contains("phone:" + id + ":" + modified + ":" + size);
    }

    List<Match> scan(Client client, Backup reader, boolean older, TextView progress) throws Exception {
        CloudIndex index = CloudIndex.read(client, this::check);
        List<Match> result = new ArrayList<>();
        long cutoff = System.currentTimeMillis() / 1000 - 30L * 86400;
        String filter =
            FILTER +
            " AND media_type IN (1,3)" +
            (older
                    ? " AND date_modified<" +
                    cutoff +
                    " AND date_added<" +
                    cutoff +
                    " AND date_added>0 AND date_modified>0"
                    : "");
        try (
            Cursor c = resolver.query(
                MediaStore.Files.getContentUri("external"),
                new String[] {
                    "_id",
                    "_display_name",
                    "_size",
                    "date_modified",
                    "media_type",
                    "relative_path",
                },
                filter,
                null,
                "date_added ASC"
            )
        ) {
            if (c == null) throw new java.io.IOException(Lang.t("暂时无法读取媒体库"));
            while (result.size() < LIMIT && c.moveToNext()) {
                check();
                long id = c.getLong(0), size = c.getLong(2);
                if (!index.mayContain(size) || favorite(id, c.getLong(3), size)) continue;
                Uri u = ContentUris.withAppendedId(
                    c.getInt(4) == 3
                        ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                        : MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    id
                );
                int pos = c.getPosition() + 1;
                progress.post(() -> progress.setText(Lang.t("正在比对第 ") + Lang.count(pos, " 项…")));
                try {
                    Backup.Fingerprint f = reader.fingerprint(u);
                    String key = index.id(f);
                    if (key != null && f.size == size) result.add(
                        new Match(u, c.getString(5) + c.getString(1), key, f)
                    );
                } catch (java.io.IOException | SecurityException ignored) {}
            }
        }
        return result;
    }

    void verify(Client client, Backup reader, List<Match> chosen, TextView progress) throws Exception {
        for (int i = 0; i < chosen.size(); i += 64) {
            JSONArray batch = new JSONArray();
            Set<String> required = new HashSet<>();
            for (int j = i; j < Math.min(chosen.size(), i + 64); j++) {
                check();
                Match item = chosen.get(j);
                try (
                    Cursor c = resolver.query(
                        item.uri,
                        new String[] { "_id", "date_modified", "_size" },
                        FILTER,
                        null,
                        null
                    )
                ) {
                    if (
                        c == null || !c.moveToFirst() || favorite(c.getLong(0), c.getLong(1), c.getLong(2))
                    ) throw changed();
                }
                Backup.Fingerprint f = reader.fingerprint(item.uri);
                if (f.size != item.file.size || !f.hash.equals(item.file.hash)) throw changed();
                required.add(item.id);
                batch.put(new JSONObject().put("id", item.id).put("size", f.size).put("hash", f.hash));
            }
            check();
            progress.post(() -> progress.setText(Lang.t("服务器正在核验原件…")));
            JSONArray ids = client
                .call(new JSONObject().put("action", "verifiedCopies").put("copies", batch))
                .getJSONArray("verified");
            for (int j = 0; j < ids.length(); j++) required.remove(ids.getString(j));
            if (!required.isEmpty()) throw changed();
        }
    }

    java.io.IOException changed() {
        return new java.io.IOException(Lang.t("部分原件已变化或无法核验，已取消本次清理"));
    }

    void run(boolean older, List<Match> chosen) {
        LinearLayout p = m.col();
        TextView progress = m.label(
            p,
            chosen == null ? Lang.t("正在读取云端索引…") : Lang.t("正在重新核对手机原件…"),
            18,
            TEXT,
            true,
            0
        );
        Dialog d = m.sheet(p);
        m.add(p, m.button(Lang.t("取消"), false, v -> d.dismiss()), 44, 14);
        Thread worker = new Thread(
            () -> {
                try {
                    check();
                    Client client = new Client(m.prefs);
                    Backup reader = new Backup(m.getApplicationContext());
                    List<Match> result;
                    if (chosen == null) result = scan(client, reader, older, progress);
                    else {
                        verify(client, reader, chosen, progress);
                        result = chosen;
                    }
                    check();
                    m.runOnUiThread(() -> {
                        if (!d.isShowing() || m.isDestroyed() || !session.equals(m.pref("secret"))) return;
                        d.dismiss();
                        if (chosen == null) review(result);
                        else try {
                            ArrayList<Uri> files = new ArrayList<>();
                            for (Match item : result) files.add(item.uri);
                            m.startIntentSenderForResult(
                                MediaStore.createTrashRequest(resolver, files, true).getIntentSender(),
                                TRASH,
                                null,
                                0,
                                0,
                                0
                            );
                        } catch (Exception e) {
                            m.msg(Lang.t("系统未能打开回收站，请重新检查权限"));
                        }
                    });
                } catch (InterruptedException ignored) {} catch (Exception e) {
                    m.runOnUiThread(() -> {
                        if (d.isShowing() && !m.isDestroyed()) {
                            d.dismiss();
                            m.msg(Lang.t("未清理 · ") + Backup.reason(e));
                        }
                    });
                }
            },
            "qiyun-verify"
        );
        d.setOnDismissListener(x -> worker.interrupt());
        worker.start();
    }

    void review(List<Match> matches) {
        LinearLayout p = m.col();
        m.label(p, Lang.t("找到 ") + Lang.count(matches.size(), " 项匹配记录"), 20, TEXT, true, 0);
        m.label(
            p,
            matches.isEmpty()
                ? Lang.t("没有可清理的已备份媒体。")
                : Lang.t("核对后勾选。再次验证通过后，还需在系统窗口确认。"),
            14,
            SECOND,
            false,
            9
        );
        Dialog d = m.sheet(p);
        if (matches.isEmpty()) return;
        Set<Match> selected = new LinkedHashSet<>();
        TextView go = m.add(
            p,
            m.button(Lang.t("请先选择"), true, v -> {
                if (selected.isEmpty()) return;
                d.dismiss();
                run(false, new ArrayList<>(selected));
            }),
            48,
            16
        );
        go.setEnabled(false);
        ArrayList<CheckBox> rows = new ArrayList<>();
        CheckBox all = m.add(p, new CheckBox(m), 44, 6);
        all.setButtonTintList(android.content.res.ColorStateList.valueOf(TEAL));
        all.setText(Lang.t("全选本批"));
        all.setTextColor(TEAL);
        all.setOnClickListener(v -> {
            boolean on = all.isChecked();
            for (CheckBox row : rows) row.setChecked(on);
        });
        for (Match item : matches) {
            CheckBox cb = m.add(p, new CheckBox(m), W, 6);
            cb.setButtonTintList(android.content.res.ColorStateList.valueOf(TEAL));
            rows.add(cb);
            cb.setTextColor(TEXT);
            cb.setText(item.name + "  ·  " + m.bytes(item.file.size));
            cb.setMinHeight(m.dp(46));
            cb.setOnCheckedChangeListener((v, on) -> {
                if (on) selected.add(item);
                else selected.remove(item);
                all.setChecked(selected.size() == matches.size());
                long bytes = 0;
                for (Match s : selected) bytes += s.file.size;
                go.setEnabled(!selected.isEmpty());
                go.setText(
                    selected.isEmpty()
                        ? Lang.t("请先选择")
                        : Lang.t("核验并移入回收站 · ") + Lang.count(selected.size(), " 项 ") + m.bytes(bytes)
                );
            });
        }
    }
}
