package cn.qiyun.home;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.util.*;
import org.json.*;

// A row is removed only after a server acknowledgement or an explicit cancellation.
// The DB contains references, never credentials or the actual files.
final class BackupQueue extends SQLiteOpenHelper {

    private static BackupQueue instance;

    static synchronized BackupQueue get(Context ctx) {
        if (instance == null) instance = new BackupQueue(ctx.getApplicationContext());
        return instance;
    }

    private BackupQueue(Context ctx) {
        super(ctx, "backup-queue.db", null, 1);
        setWriteAheadLoggingEnabled(true);
    }

    public void onCreate(SQLiteDatabase db) {
        db.execSQL(
            "CREATE TABLE queue(id INTEGER PRIMARY KEY AUTOINCREMENT, origin TEXT NOT NULL, uri TEXT NOT NULL, path TEXT NOT NULL, name TEXT NOT NULL, modified INTEGER NOT NULL, missing INTEGER NOT NULL, batch TEXT NOT NULL, attempts INTEGER DEFAULT 0, reason TEXT DEFAULT '', paused INTEGER DEFAULT 0, UNIQUE(origin,uri))"
        );
        db.execSQL("CREATE INDEX pending ON queue(paused,id)");
    }

    public void onUpgrade(SQLiteDatabase db, int from, int to) {
        throw new IllegalStateException(Lang.t("未知队列版本"));
    }

    static List<String> roots(SharedPreferences prefs) {
        List<String> out = new ArrayList<>();
        String first = prefs.getString("dir", "");
        if (!first.isEmpty()) out.add(first);
        out.addAll(new TreeSet<>(prefs.getStringSet("moreDirs", Collections.emptySet())));
        return out;
    }

    static void saveRoots(SharedPreferences prefs, List<String> roots) {
        SharedPreferences.Editor e = prefs
            .edit()
            .remove("dir")
            .remove("moreDirs")
            .remove("folderResult")
            .remove("lastScan");
        if (!roots.isEmpty()) e
            .putString("dir", roots.get(0))
            .putStringSet("moreDirs", new HashSet<>(roots.subList(1, roots.size())));
        else e.putBoolean("auto", false).remove("scanPending");
        e.apply();
    }

    static String label(String raw) {
        String s = Uri.parse(raw).getLastPathSegment();
        if (s == null || s.isEmpty()) return Lang.t("已授权目录");
        return s.substring(s.indexOf(':') + 1);
    }

    void enqueue(String root, List<Backup.Item> items, boolean missing, String batch) {
        enqueue(root, items, missing, batch, null);
    }

    void enqueue(String root, List<Backup.Item> items, boolean missing, String batch, BackupPlan plan) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransactionNonExclusive();
        try (SQLiteStatement stmt = db.compileStatement(
            "INSERT OR REPLACE INTO queue(origin,uri,path,name,modified,missing,batch) VALUES(?,?,?,?,?,?,?)"
        )) {
            stmt.bindString(1, root);
            stmt.bindLong(6, missing ? 1 : 0);
            stmt.bindString(7, batch);
            int i = 0;
            for (Backup.Item item : items) {
                if (plan != null && i % BackupPlan.PAGE == 0) plan.check();
                stmt.bindString(2, item.uri.toString());
                stmt.bindString(3, new JSONArray(item.path).toString());
                stmt.bindString(4, item.name);
                stmt.bindLong(5, item.modified);
                if (stmt.executeInsert() < 0) throw new SQLiteException(Lang.t("任务未保存"));
                i++;
                if (plan != null && (i % BackupPlan.PAGE == 0 || i == items.size())) plan.saved = i;
            }
            if (plan != null) plan.commit();
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    static final class Task {

        final long id;
        final int attempts;
        final Backup.Item file;
        final boolean onlyMissing;

        Task(Cursor c) throws JSONException {
            id = c.getLong(0);
            List<String> path = new ArrayList<>();
            JSONArray parts = new JSONArray(c.getString(3));
            for (int i = 0; i < parts.length(); i++) path.add(parts.getString(i));
            file = new Backup.Item(Uri.parse(c.getString(1)), c.getString(2), path, c.getLong(4));
            onlyMissing = c.getInt(5) != 0;
            attempts = c.getInt(6);
        }
    }

    List<Task> next(boolean folders, String batch, long after) throws JSONException {
        String where = folders ? "origin<>''" : "origin=''";
        String[] args = batch == null ? new String[] { "" + after } : new String[] { "" + after, batch };
        List<Task> rows = new ArrayList<>();
        try (
            Cursor c = getReadableDatabase()
                .rawQuery(
                    "SELECT id,uri,name,path,modified,missing,attempts FROM queue WHERE paused=0 AND " +
                    where +
                    " AND id>?" +
                    (batch == null ? "" : " AND batch=?") +
                    " ORDER BY id LIMIT 64",
                    args
                )
        ) {
            while (c.moveToNext()) rows.add(new Task(c));
        }
        return rows;
    }

    void done(List<Task> tasks) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (Task task : tasks) done(task.id);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    void done(long id) {
        getWritableDatabase().delete("queue", "id=?", new String[] { "" + id });
    }

    void fail(Task task, String reason, boolean retry) {
        getWritableDatabase()
            .execSQL(
                "UPDATE queue SET attempts=attempts+1, reason=?,paused=? WHERE id=?",
                new Object[] { reason, retry && task.attempts < 4 ? 0 : 1, task.id }
            );
    }

    void pause(String batch) {
        getWritableDatabase()
            .execSQL("UPDATE queue SET paused=1,reason='已暂停' WHERE batch=?", new Object[] { batch });
    }

    void resume() {
        getWritableDatabase().execSQL("UPDATE queue SET paused=0,attempts=0,reason=''");
    }

    void removeRoot(String root) {
        getWritableDatabase().delete("queue", "origin=?", new String[] { root });
    }

    void clear() {
        getWritableDatabase().delete("queue", null, null);
    }

    int count(String filter) {
        return (int) android.database.DatabaseUtils.longForQuery(
            getReadableDatabase(),
            "SELECT count(*) FROM queue WHERE " + filter,
            null
        );
    }

    int remaining(boolean folders, String batch) {
        if (batch == null) return count((folders ? "origin<>''" : "origin=''") + " AND paused=0");
        return (int) android.database.DatabaseUtils.longForQuery(
            getReadableDatabase(),
            "SELECT count(*) FROM queue WHERE origin='' AND paused=0 AND batch=?",
            new String[] { batch }
        );
    }

    int count() {
        return count("1");
    }

    boolean pending(boolean folders) {
        return (
            android.database.DatabaseUtils.longForQuery(
                getReadableDatabase(),
                "SELECT EXISTS(SELECT 1 FROM queue WHERE paused=0 AND origin" +
                (folders ? "<>" : "=") +
                "'')",
                null
            ) !=
            0
        );
    }

    boolean usesTree(String raw) {
        if (raw.isEmpty()) return false;
        Uri tree = Uri.parse(raw);
        try (Cursor c = getReadableDatabase().rawQuery("SELECT uri FROM queue WHERE origin=''", null)) {
            while (c.moveToNext()) {
                Uri file = Uri.parse(c.getString(0));
                if (
                    DocumentsContract.isTreeUri(file) &&
                    Objects.equals(tree.getAuthority(), file.getAuthority()) &&
                    DocumentsContract.getTreeDocumentId(tree).equals(
                        DocumentsContract.getTreeDocumentId(file)
                    )
                ) return true;
            }
        }
        return false;
    }

    String sample() {
        StringBuilder b = new StringBuilder();
        try (
            Cursor c = getReadableDatabase()
                .rawQuery("SELECT name,reason FROM queue ORDER BY paused DESC,attempts DESC,id LIMIT 6", null)
        ) {
            while (c.moveToNext()) {
                if (b.length() > 0) b.append("\n");
                b.append(c.getString(0));
                if (!c.getString(1).isEmpty()) b.append("  ·  ").append(c.getString(1));
            }
        }
        return b.toString();
    }
}
