package cn.qiyun.home;

import android.content.*;
import android.security.keystore.*;
import android.util.Base64;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import org.json.*;

final class Client {

    static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("home", Context.MODE_PRIVATE);
    }

    static SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias("session")) return (SecretKey) store.getKey("session", null);
        KeyGenerator gen = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        gen.init(
            new KeyGenParameterSpec.Builder(
                "session",
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes("GCM")
                .setEncryptionPaddings("NoPadding")
                .build()
        );
        return gen.generateKey();
    }

    static String encode(byte[] data) {
        return Base64.encodeToString(data, Base64.NO_WRAP);
    }

    static String encrypt(String token) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key());
        return encode(c.getIV()) + "." + encode(c.doFinal(token.getBytes(StandardCharsets.UTF_8)));
    }

    final String base;
    String token;
    private Boolean batchSupport;
    JSONObject covers;

    boolean supportsBatch() throws Exception {
        if (batchSupport == null) {
            JSONObject profile = call(new JSONObject().put("action", "me"));
            batchSupport = profile.optBoolean("batchV1");
            covers = profile.optJSONObject("thumbnails");
        }
        return batchSupport;
    }

    Client(SharedPreferences p) throws Exception {
        base = p.getString("base", "");
        String[] parts = p.getString("secret", "").split("\\.");
        if (parts.length != 2) throw new IOException(Lang.t("请重新登录"));
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(parts[0], 0)));
        token = new String(c.doFinal(Base64.decode(parts[1], 0)), StandardCharsets.UTF_8);
    }

    Client(String url) throws IOException {
        URL u = new URL(url);
        if (
            !(u.getProtocol().equals("http") || u.getProtocol().equals("https")) ||
            u.getHost().isEmpty() ||
            u.getUserInfo() != null ||
            u.getQuery() != null ||
            u.getRef() != null ||
            !u.getPath().matches("/?")
        ) throw new IOException(Lang.t("请输入完整的服务地址，不要附加路径"));
        base = u.getProtocol() + "://" + u.getAuthority();
    }

    JSONObject call(JSONObject json) throws Exception {
        byte[] bytes = json.toString().getBytes(StandardCharsets.UTF_8);
        return request("/api", bytes, bytes.length);
    }

    JSONObject request(String path, byte[] data, int length) throws Exception {
        return send(path, length, out -> out.write(data, 0, length));
    }

    interface Body {
        void write(OutputStream out) throws Exception;
    }

    JSONObject send(String path, int length, Body body) throws Exception {
        boolean api = path.equals("/api");
        HttpURLConnection conn = (HttpURLConnection) new URL(base + path).openConnection();
        try {
            conn.setInstanceFollowRedirects(false);
            boolean optional = path.equals("/thumb-batch");
            conn.setConnectTimeout(optional ? 2500 : 10000);
            conn.setReadTimeout(optional ? 5000 : api && token == null ? 15000 : 180000);
            conn.setRequestMethod(api ? "POST" : "PUT");
            conn.setRequestProperty("X-Qiyun", "1");
            conn.setRequestProperty("Content-Type", api ? "application/json" : "application/octet-stream");
            if (token != null) conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(length);
            try (OutputStream out = conn.getOutputStream()) {
                body.write(out);
            }
            int code = conn.getResponseCode();
            if (code == 401) throw new LoginExpired();
            try (InputStream in = code == 200 ? conn.getInputStream() : conn.getErrorStream()) {
                if (in == null) throw new IOException(Lang.t("服务返回 ") + code);
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] block = new byte[4096];
                int n;
                while ((n = in.read(block)) != -1) {
                    if (buf.size() > 2097152) throw new IOException(Lang.t("服务响应过大"));
                    buf.write(block, 0, n);
                }
                JSONObject obj = new JSONObject(buf.toString("UTF-8"));
                if (code != 200) throw new IOException(
                    Lang.t(obj.optString("error", Lang.t("请求失败 ") + code))
                );
                return obj;
            }
        } finally {
            conn.disconnect();
        }
    }

    static class LoginExpired extends IOException {

        LoginExpired() {
            super(Lang.t("会话已失效，请退出并重新登录"));
        }
    }
}
