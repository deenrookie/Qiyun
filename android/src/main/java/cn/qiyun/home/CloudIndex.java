package cn.qiyun.home;

import java.io.IOException;
import java.util.*;
import org.json.*;

// Scoped to the signed-in user and discarded with the browser. Never use a partial list as proof of absence.
final class CloudIndex {

    interface Check {
        void check() throws InterruptedException;
    }

    private final Set<Long> sizes = new HashSet<>();
    private final Map<String, String> contents = new HashMap<>();

    String id(Backup.Fingerprint f) {
        return contents.get(f.size + ":" + f.hash);
    }

    void add(long size, String hash) {
        sizes.add(size);
        contents.putIfAbsent(size + ":" + hash, "");
    }

    boolean contains(Backup.Fingerprint file) {
        return contents.containsKey(file.size + ":" + file.hash);
    }

    boolean mayContain(long size) {
        return size < 0 || sizes.contains(size);
    }

    private static CloudIndex compact(Client client, Check check) throws Exception {
        CloudIndex index = new CloudIndex();
        long cursor = 0;
        while (true) {
            check.check();
            JSONObject page = client.call(new JSONObject().put("action", "backupIndex").put("cursor", cursor));
            JSONArray rows = page.getJSONArray("items");
            for (int i = 0; i < rows.length(); i++) {
                JSONObject item = rows.getJSONObject(i);
                String hash = item.getString("hash"), id = item.getString("id");
                long size = item.getLong("size");
                if (size < 0 || !hash.matches("[a-f0-9]{64}") || !id.matches("[a-f0-9]{64}"))
                    throw new IOException(Lang.t("云端摘要不完整，请刷新"));
                index.sizes.add(size);
                index.contents.put(size + ":" + hash, id);
            }
            if (!page.getBoolean("more")) return index;
            long next = page.getLong("cursor");
            if (next <= cursor || rows.length() == 0)
                throw new IOException(Lang.t("云端文件正在变化，请稍后刷新"));
            cursor = next;
        }
    }

    static CloudIndex read(Client client, Check check) throws Exception {
        if (client.supportsBatch()) return compact(client, check);
        for (int attempt = 0; attempt < 2; attempt++) {
            CloudIndex index = new CloudIndex();
            int skip = 0, expected = -1;
            String previous = null;
            while (true) {
                check.check();
                JSONObject response = client.call(
                    new JSONObject()
                        .put("action", "list")
                        .put("mode", "search")
                        .put("search", "")
                        .put("sort", "size")
                        .put("skip", skip)
                );
                int total = response.getInt("total");
                if (expected != -1 && expected != total) break;
                expected = total;
                JSONArray rows = response.getJSONArray("items");
                if (rows.length() == 0 && skip < total) break;
                if (
                    skip > 0 && rows.length() > 0 && rows.getJSONObject(0).getString("id").equals(previous)
                ) break;
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject f = rows.getJSONObject(i);
                    previous = f.getString("id");
                    if (
                        !f.getBoolean("mine") ||
                        f.optLong("trash") != 0 ||
                        "folder".equals(f.optString("kind")) ||
                        "sealed".equals(f.optString("kind"))
                    ) continue;
                    String hash = f.getString("hash");
                    if (hash.length() != 64) throw new IOException(Lang.t("云端摘要不完整，请刷新"));
                    index.add(f.getLong("size"), hash);
                    index.contents.put(f.getLong("size") + ":" + hash, previous);
                }
                skip += rows.length();
                if (skip == total) return index;
                if (skip > total) break;
            }
        }
        throw new IOException(Lang.t("云端文件正在变化，请稍后刷新"));
    }
}
