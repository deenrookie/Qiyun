package cn.qiyun.home;

import android.app.Application;
import android.app.LocaleManager;
import android.content.res.Configuration;
import android.os.Build;
import android.os.LocaleList;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.JSONObject;

/** UI literals only. User names, paths and API identifiers are never translated. */
public final class Lang extends Application {

    private static JSONObject messages;
    private static volatile boolean english;
    private static Lang app;

    @Override
    public void onCreate() {
        super.onCreate();
        app = this;
        try (
            BufferedReader input = new BufferedReader(
                new InputStreamReader(getAssets().open("en.json"), StandardCharsets.UTF_8)
            )
        ) {
            StringBuilder raw = new StringBuilder();
            for (String line; (line = input.readLine()) != null;) raw.append(line);
            messages = new JSONObject(raw.toString());
        } catch (Exception e) {
            throw new IllegalStateException("Missing Qiyun messages", e);
        }
        load();
    }

    private void load() {
        english = getSharedPreferences("display", MODE_PRIVATE).getBoolean("english", false);
        if (Build.VERSION.SDK_INT >= 33) {
            LocaleList list = getSystemService(LocaleManager.class).getApplicationLocales();
            if (!list.isEmpty()) english = "en".equals(list.get(0).getLanguage());
        }
    }

    @Override
    public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        load();
    }

    static boolean en() {
        return english;
    }

    static String other() {
        return english ? "简体中文" : "English";
    }

    static Locale locale() {
        return english ? Locale.US : Locale.CHINA;
    }

    static void toggle(Main m) {
        english = !english;
        app.getSharedPreferences("display", MODE_PRIVATE).edit().putBoolean("english", english).apply();
        if (Build.VERSION.SDK_INT >= 33) {
            app.getSystemService(LocaleManager.class).setApplicationLocales(new LocaleList(locale()));
        }
        m.recreate();
    }

    static String t(String s) {
        if (!english || s == null) return s;
        String key = s.trim();
        return messages.has(key) ? s.replace(key, messages.optString(key)) : s;
    }

    static String count(long n, String unit) {
        String text = t(unit);
        if (english && n == 1) text = text
            .replaceFirst(
                "^(\\s*)(item|photo|group|member|day|file|session|slide|result|time|place|folder|original)s\\b",
                "$1$2"
            )
            .replaceFirst("matches", "match");
        return n + text;
    }

    static String story(String s) {
        if (!english) return s;
        if (s.matches("[0-9]{4} 年度回顾")) return s.substring(0, 4) + " in review";
        if (s.matches("[0-9]{4} 年 [0-9]+ 月 · 足迹")) {
            String[] a = s.split(" ");
            return month(Integer.parseInt(a[2])) + " " + a[0] + " · Places";
        }
        if (s.contains(" · ")) {
            String[] parts = s.split(" · ", 2);
            return parts[0] + " · " + (parts[1].equals("特别喜欢") ? "Favorites" : t(parts[1]));
        }
        return s;
    }

    static String month(int n) {
        return java.time.Month.of(n).getDisplayName(java.time.format.TextStyle.FULL, Locale.US);
    }

    // Stored summaries may predate a change of language. Only convert known status fields.
    static boolean contains(String log, String key) {
        return (
            log.contains(key) ||
            log
                .toLowerCase(Locale.ROOT)
                .contains(messages.optString(key.trim(), key).toLowerCase(Locale.ROOT))
        );
    }

    static String report(String log) {
        if (log == null || log.isEmpty()) return log;
        String[] lines = log.split("\\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.matches(".*[0-9] / [0-9]+ +· +.*")) continue;
            for (String key : new String[] {
                "手动备份完成",
                "手动备份有未完成项",
                "手动备份已暂停",
                "手动备份中断",
                "备份完成",
                "备份有未完成项",
                "任务已暂停，下次继续",
                "备份中断",
                "正在连接家庭云…",
                "正在保存备份任务…",
                "正在复核云端记录…",
                "正在扫描 ·",
                "新增",
                "·   已有",
                "·   失败",
                "已暂停",
                "已停止",
            }) {
                String word = messages.optString(key, key);
                if (english) line = line.replace(key, word);
                else line = line.replace(word, key);
            }
            lines[i] = t(line);
        }
        return String.join("\n", lines);
    }
}
