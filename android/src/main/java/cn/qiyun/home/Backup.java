package cn.qiyun.home;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.*;

final class Backup {

    static final AtomicBoolean active = new AtomicBoolean();
    private final ContentResolver resolver;
    private final SharedPreferences prefs;
    private Uri tree;
    private final byte[] block = new byte[1024 * 1024];
    private final Set<String> visited = new HashSet<>();
    private Client client;
    private CloudIndex existing;
    private int uploaded, skipped, failed;
    private String lastError = "";
    volatile boolean stopped;

    static volatile long revision;
    volatile int total, position, percent = -1;
    private boolean manualSelection;
    private long lastWrite;

    static void release() {
        current = null;
        active.set(false);
        revision++;
    }

    String counter() {
        if (position == 0) return Lang.t("正在准备备份…");
        return position + " / " + total + (percent < 0 ? "" : "  ·  " + percent + "%");
    }

    Backup(Context ctx) {
        resolver = ctx.getContentResolver();
        prefs = Client.prefs(ctx);
        context = ctx.getApplicationContext();
        queue = BackupQueue.get(context);
    }

    void check() throws InterruptedException {
        if (stopped || Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }

    void status(String s) {
        SharedPreferences.Editor edit = prefs.edit().putString("result", s);
        if (!manualSelection) edit.putString("folderResult", s);
        edit.apply();
    }

    String result() {
        return (
            Lang.t("新增 ") +
            uploaded +
            Lang.t("   ·   已有 ") +
            skipped +
            Lang.t("   ·   失败 ") +
            failed +
            (lastError.isEmpty() ? "" : "\n" + lastError)
        );
    }

    static final class Item {

        final Uri uri;
        final String name;
        final List<String> path;
        final long modified;

        Item(Uri uri, String name, List<String> path, long modified) {
            this.uri = uri;
            this.name = name;
            this.path = new ArrayList<>(path);
            this.modified = modified;
        }
    }

    private final BackupQueue queue;
    private final Context context;
    private volatile boolean userPaused;
    private final List<Item> staged = new ArrayList<>();
    private int scanned;
    private String batch;
    static volatile Backup current;

    static void requestPause() {
        Backup worker = current;
        if (worker != null) worker.pause();
    }

    void pause() {
        userPaused = true;
        stopped = true;
    }

    // Manual selections never expand into a directory scan, even after process death.
    void selected(List<Item> files, boolean onlyMissing) {
        manualSelection = true;
        current = this;
        batch = UUID.randomUUID().toString();
        try {
            status(Lang.t("正在保存备份任务…"));
            for (Item f : files) {
                if (!DocumentsContract.isTreeUri(f.uri) && DocumentsContract.isDocumentUri(context, f.uri)) {
                    try {
                        resolver.takePersistableUriPermission(f.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } catch (SecurityException ignored) {}
                }
            }
            Periodic.arm(context, false);
            queue.enqueue("", files, onlyMissing, batch);
            if (prefs.getBoolean("queuePaused", false)) pause();
            connect();
            drain(false, batch);
            check();
            report(failed == 0 ? Lang.t("手动备份完成") : Lang.t("手动备份有未完成项"));
        } catch (InterruptedException e) {
            if (userPaused) queue.pause(batch);
            report(Lang.t("手动备份已暂停"));
        } catch (Exception e) {
            lastError = reason(e);
            report(Lang.t("手动备份中断"));
        } finally {
            finish(false, false);
        }
    }

    private void connect() throws Exception {
        check();
        status(Lang.t("正在连接家庭云…"));
        client = new Client(prefs);
        client.call(new JSONObject().put("action", "me"));
    }

    private void report(String label) {
        String report = new java.text.SimpleDateFormat(Lang.t("M月d日 HH:mm"), Lang.locale()).format(
            new Date()
        ) +
        "  ·  " +
        label +
        "\n" +
        result();
        status(report);
    }

    private void finish(boolean folders, boolean job) {
        if (job) release();
        else Periodic.reconcile(context, folders);
    }

    private void checkSelection(Item file) throws Exception {
        boolean media =
            "media".equals(file.uri.getAuthority()) && !DocumentsContract.isDocumentUri(context, file.uri);
        try (Cursor c = resolver.query(file.uri, null, null, null, null)) {
            if (c == null || !c.moveToFirst()) throw new FileNotFoundException();
            int name = c.getColumnIndex("_display_name");
            int time = c.getColumnIndex(media ? "date_modified" : Document.COLUMN_LAST_MODIFIED);
            if (
                (name >= 0 && !c.isNull(name) && !file.name.equals(c.getString(name))) ||
                (time >= 0 &&
                    file.modified > 0 &&
                    !c.isNull(time) &&
                    file.modified != (media ? 1000L : 1L) * c.getLong(time))
            ) throw new IllegalStateException(Lang.t("文件已经变更，请重新选择"));
        }
    }

    private void drain(boolean folders, String only) throws Exception {
        total = queue.remaining(folders, only);
        long cursor = 0;
        int at = 0;
        while (true) {
            check();
            List<BackupQueue.Task> tasks = queue.next(folders, only, cursor);
            if (tasks.isEmpty()) break;
            for (BackupQueue.Task row : tasks) {
                check();
                cursor = row.id;
                Item f = row.file;
                if (row.onlyMissing && existing == null) {
                    status(Lang.t("正在复核云端记录…"));
                    existing = CloudIndex.read(client, this::check);
                }
                percent = -1;
                position = ++at;
                status(counter() + "   ·   " + f.name);
                try {
                    List<String> dest = new ArrayList<>(
                        Arrays.asList("手机备份", prefs.getString("device", "Android"))
                    );
                    dest.addAll(f.path);
                    if (!folders && only == null) checkSelection(f);
                    upload(f.uri, f.name, dest, f.modified / 1000, row.onlyMissing);
                    queue.done(row.id);
                    if (
                        !folders &&
                        !DocumentsContract.isTreeUri(f.uri) &&
                        DocumentsContract.isDocumentUri(context, f.uri)
                    ) {
                        try {
                            resolver.releasePersistableUriPermission(
                                f.uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION
                            );
                        } catch (SecurityException ignored) {}
                    }
                } catch (Client.LoginExpired | InterruptedException e) {
                    throw e;
                } catch (Exception e) {
                    failed++;
                    lastError = f.name + " · " + reason(e);
                    boolean retry = e instanceof IOException && !(e instanceof FileNotFoundException);
                    queue.fail(row, reason(e), retry);
                    if (
                        e instanceof java.net.SocketException ||
                        e instanceof java.net.UnknownHostException ||
                        e instanceof java.net.SocketTimeoutException
                    ) throw e;
                }
            }
        }
    }

    static String reason(Exception e) {
        if (
            e instanceof java.net.SocketException ||
            e instanceof java.net.UnknownHostException ||
            e instanceof java.net.SocketTimeoutException
        ) return Lang.t("无法连接家庭云，请检查 Wi-Fi 和服务端状态");
        if (e instanceof FileNotFoundException || e instanceof SecurityException) return Lang.t(
            "文件已移动或读取权限失效，请重新选择"
        );
        return e.getMessage() == null ? Lang.t("请检查网络或重新选择文件") : e.getMessage();
    }

    // Caller reserves active. Scan markers survive interruption independently of the upload cursor.
    boolean execute(boolean folders, boolean scan, boolean job) {
        current = this;
        manualSelection = !folders;
        try {
            if (!prefs.contains("secret")) return false;
            if (folders && scan) prefs.edit().putBoolean("scanPending", true).commit();
            if (!job) Periodic.arm(context, folders);
            if (prefs.getBoolean("queuePaused", false)) pause();
            check();
            if (folders && prefs.getBoolean("scanPending", false)) {
                boolean complete = scanFolders();
                prefs
                    .edit()
                    .putBoolean("scanPending", !complete)
                    .putLong("lastScan", System.currentTimeMillis())
                    .commit();
            }
            if (queue.pending(folders)) {
                connect();
                drain(folders, null);
            }
            check();
            report(failed == 0 ? Lang.t("备份完成") : Lang.t("备份有未完成项"));
        } catch (InterruptedException e) {
            report(Lang.t("任务已暂停，下次继续"));
        } catch (Client.LoginExpired e) {
            lastError = reason(e);
            report(Lang.t("备份中断"));
            return false;
        } catch (Exception e) {
            lastError = reason(e);
            report(Lang.t("备份中断"));
        } finally {
            finish(folders, job);
        }
        return !prefs.getBoolean("queuePaused", false) && Periodic.pending(context, folders);
    }

    private boolean scanFolders() throws Exception {
        boolean complete = true;
        for (String raw : BackupQueue.roots(prefs)) {
            check();
            tree = Uri.parse(raw);
            visited.clear();
            batch = UUID.randomUUID().toString();
            try {
                String root = DocumentsContract.getTreeDocumentId(tree);
                Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree, root);
                try (
                    Cursor c = resolver.query(
                        doc,
                        new String[] { Document.COLUMN_DISPLAY_NAME },
                        null,
                        null,
                        null
                    )
                ) {
                    if (c == null || !c.moveToFirst()) throw new FileNotFoundException(
                        Lang.t("无法读取备份目录")
                    );
                    walk(root, Collections.singletonList(c.getString(0)));
                }
            } catch (InterruptedException e) {
                throw e;
            } catch (Exception e) {
                failed++;
                lastError = BackupQueue.label(raw) + " · " + reason(e);
                if (!(e instanceof SecurityException || e instanceof FileNotFoundException)) complete = false;
            } finally {
                flush();
            }
        }
        return complete;
    }

    private void flush() {
        if (!staged.isEmpty()) {
            queue.enqueue(tree.toString(), staged, false, batch);
            staged.clear();
        }
    }

    private void walk(String dir, List<String> folders) throws Exception {
        check();
        if (!visited.add(dir)) return;
        if (folders.size() > 62) throw new FileNotFoundException(Lang.t("目录层级超过 64"));
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dir);
        String[] columns = {
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_LAST_MODIFIED,
        };
        try (Cursor c = resolver.query(children, columns, null, null, null)) {
            if (c == null) throw new IOException(Lang.t("无法读取目录"));
            while (c.moveToNext()) {
                check();
                String id = c.getString(0), name = c.getString(1);
                if (id == null || name == null || name.isEmpty()) continue;
                if (Document.MIME_TYPE_DIR.equals(c.getString(2))) {
                    List<String> next = new ArrayList<>(folders);
                    next.add(name);
                    try {
                        walk(id, next);
                    } catch (IOException | SecurityException e) {
                        failed++;
                        lastError = name + " · " + reason(e);
                    }
                } else {
                    staged.add(
                        new Item(
                            DocumentsContract.buildDocumentUriUsingTree(tree, id),
                            name,
                            folders,
                            c.getLong(3)
                        )
                    );
                    if (++scanned % 64 == 0) {
                        status(Lang.t("正在扫描 · ") + Lang.count(scanned, " 项"));
                        flush();
                    }
                }
            }
        }
    }

    InputStream open(Uri uri) throws Exception {
        InputStream in = resolver.openInputStream(uri);
        if (in == null) throw new IOException(Lang.t("文件不可读"));
        return in;
    }

    static final class Fingerprint {

        final long size;
        final String hash;

        Fingerprint(long size, String hash) {
            this.size = size;
            this.hash = hash;
        }
    }

    Fingerprint fingerprint(Uri uri) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        long size = 0;
        try (InputStream in = open(uri)) {
            int n;
            while ((n = in.read(block)) != -1) {
                check();
                sha.update(block, 0, n);
                size += n;
            }
        }
        StringBuilder hex = new StringBuilder(64);
        for (byte b : sha.digest()) {
            hex.append(Character.forDigit((b & 255) >>> 4, 16));
            hex.append(Character.forDigit(b & 15, 16));
        }
        check();
        return new Fingerprint(size, hex.toString());
    }

    void upload(Uri uri, String name, List<String> folders, long modified, boolean onlyMissing)
        throws Exception {
        Fingerprint file = fingerprint(uri);
        long size = file.size;
        if (onlyMissing && existing != null && existing.contains(file)) {
            skipped++;
            return;
        }
        JSONObject info = client.call(
            new JSONObject()
                .put("action", "begin")
                .put("folders", new JSONArray(folders))
                .put("name", name)
                .put("modified", modified)
                .put("size", size)
                .put("sha256", file.hash)
        );
        if (info.getBoolean("done")) {
            if (existing != null) existing.add(size, file.hash);
            skipped++;
            return;
        }
        long pos = info.getLong("offset");
        String id = info.getString("id");
        if (pos < 0 || pos > size || !id.matches("[a-f0-9]{64}")) throw new IOException(
            Lang.t("服务返回的上传位置无效")
        );
        try (DataInputStream in = new DataInputStream(open(uri))) {
            long left = pos;
            while (left > 0) {
                check();
                long n = in.skip(left);
                if (n == 0) {
                    in.readByte();
                    n = 1;
                }
                left -= n;
            }
            while (pos < size) {
                check();
                int n = (int) Math.min(size - pos, block.length);
                in.readFully(block, 0, n);
                long end = client.request("/chunk/" + id + "?offset=" + pos, block, n).getLong("offset");
                if (end != pos + n) throw new IOException(Lang.t("上传位置不一致"));
                pos = end;
                percent = (int) (100 * pos / size);
                long now = android.os.SystemClock.elapsedRealtime();
                if (now - lastWrite >= 450) {
                    lastWrite = now;
                    status(counter() + "   ·   " + name + "\n" + result());
                }
            }
        }
        check();
        String remote = client
            .call(new JSONObject().put("action", "finish").put("id", id))
            .getString("sha256");
        if (!remote.equals(file.hash)) throw new IOException(Lang.t("摘要不一致"));
        if (existing != null) existing.add(size, file.hash);
        uploaded++;
    }
}
