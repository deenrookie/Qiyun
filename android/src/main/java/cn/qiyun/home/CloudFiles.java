package cn.qiyun.home;

import static cn.qiyun.home.Ui.*;

import android.app.Dialog;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.json.*;

// The same server listing used by the web file browser, paged at 200 entries.
final class CloudFiles {

    final Main m;
    final LinearLayout pane;
    Dialog sheet;
    int revision;
    String parent = "", up = "";

    CloudFiles(Main m) {
        this.m = m;
        pane = m.col();
    }

    void open() {
        pane.setMinimumHeight(Math.min(m.dp(420), m.getResources().getDisplayMetrics().heightPixels / 2));
        sheet = m.sheet(pane);
        sheet.setOnKeyListener((d, key, e) -> {
            if (key != KeyEvent.KEYCODE_BACK || parent.isEmpty()) return false;
            if (e.getAction() == KeyEvent.ACTION_UP) load(up, 0);
            return true;
        });
        load("", 0);
    }

    void load(String id, int skip) {
        int token = ++revision;
        pane.removeAllViews();
        LinearLayout top = m.add(pane, m.row(), 46, 0);
        ImageView back = m.fit(
            top,
            m.action("ChevronLeft", Lang.t("上一级"), 22, 42, TEXT, v -> load(up, 0)),
            42,
            42
        );
        back.setVisibility(id.isEmpty() ? View.GONE : View.VISIBLE);
        back.setEnabled(false);
        TextView title = m.flex(top, m.single(Lang.t("云端文件"), 20, TEXT, true), F);
        m.fit(top, m.action("X", Lang.t("关闭"), 21, 42, TEXT, v -> sheet.dismiss()), 42, 42);
        TextView note = m.label(pane, Lang.t("正在读取…"), 13, SECOND, false, 4);
        m.gallery.request(
            (client, gen) -> {
                JSONObject result = client.call(
                    new JSONObject()
                        .put("action", "list")
                        .put("mode", "all")
                        .put("parent", id)
                        .put("sort", "name")
                        .put("skip", skip)
                );
                m.gallery.ui(gen, () -> {
                    if (!sheet.isShowing() || token != revision) return;
                    parent = id;
                    back.setEnabled(true);
                    JSONArray path = result.optJSONArray("path"), rows = result.optJSONArray("items");
                    int depth = path.length(), total = result.optInt("total");
                    up = depth > 1 ? path.optJSONObject(depth - 2).optString("id") : "";
                    if (depth > 0) title.setText(path.optJSONObject(depth - 1).optString("name"));
                    note.setText(
                        total == 0
                            ? Lang.t("空文件夹")
                            : Lang.t("共 ") + Lang.count(total, " 项  ·  点击文件下载原件")
                    );
                    for (int i = 0; i < rows.length(); i++) {
                        JSONObject f = rows.optJSONObject(i);
                        String kind = f.optString("kind");
                        boolean folder = kind.equals("folder"), privateFile = kind.equals("sealed");
                        String icon = folder
                            ? "Folder"
                            : privateFile
                                ? "Lock"
                                : kind.equals("image") ? "Image" : kind.equals("video") ? "Film" : "FileText";
                        LinearLayout row = m.option(
                            pane,
                            icon,
                            f.optString("name"),
                            folder
                                ? ""
                                : privateFile ? Lang.t("密封包 · 请在网页解锁") : m.bytes(f.optLong("size")),
                            privateFile
                                ? null
                                : v -> {
                                    if (folder) load(f.optString("id"), 0);
                                    else m.downloads.ask(Collections.singletonList(f));
                                }
                        );
                        ((ImageView) row.getChildAt(0)).setColorFilter(
                                folder ? TEAL : privateFile ? DIM : SECOND
                            );
                        if (!folder && !privateFile) {
                            ImageView action = (ImageView) row.getChildAt(row.getChildCount() - 1);
                            action.setImageResource(R.drawable.i_download);
                            action.setColorFilter(SAVED_COLOR);
                        }
                    }
                    if (skip > 0) m.add(
                        pane,
                        m.button(Lang.t("上一页"), false, v -> load(id, skip - 200)),
                        44,
                        8
                    );
                    if (skip + 200 < total) m.add(
                        pane,
                        m.button(Lang.t("下一页"), false, v -> load(id, skip + 200)),
                        44,
                        8
                    );
                    pane.post(() -> pane.requestRectangleOnScreen(new android.graphics.Rect(0, 0, 1, 1), true)
                    );
                });
            },
            note
        );
    }
}
