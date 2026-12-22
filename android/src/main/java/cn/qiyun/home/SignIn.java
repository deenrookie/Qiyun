package cn.qiyun.home;

import static cn.qiyun.home.Ui.*;

import android.app.Dialog;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.Build;
import android.text.*;
import android.text.method.PasswordTransformationMethod;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.json.*;

final class SignIn {

    final Main m;
    EditText address, account, password;
    String deviceName = Build.MODEL.replace('/', '-');
    TextView submit, hint;
    View dot, scan, settings;
    ImageView eye;
    LinearLayout fields;
    boolean busy;

    SignIn(Main m) {
        this.m = m;
    }

    EditText field(
        LinearLayout parent,
        String glyph,
        String name,
        String value,
        String placeholder,
        int type
    ) {
        LinearLayout line = m.add(parent, m.row(), 48, 0);
        m.pad(line, 14, 0, 4, 0);
        if (!glyph.isEmpty()) {
            m.fit(line, m.icon(glyph, 19, SECOND), 19, 19);
            m.gap(line, 10);
        }
        EditText input = m.flex(line, new EditText(m), F);
        input.setSingleLine();
        input.setTextSize(16);
        input.setBackground(null);
        input.setTextColor(TEXT);
        input.setInputType(InputType.TYPE_CLASS_TEXT | type);
        input.setHintTextColor(DIM);
        input.setHint(placeholder);
        input.setContentDescription(name);
        input.setText(value);
        input.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        return input;
    }

    LinearLayout panel(int top) {
        LinearLayout l = m.add(fields, m.col(), W, top);
        l.setBackground(m.box(Color.WHITE, 12, HAIR));
        l.setElevation(m.dp(5));
        if (Build.VERSION.SDK_INT >= 28) {
            l.setOutlineSpotShadowColor(0xcc70523d);
            l.setOutlineAmbientShadowColor(0xaa70523d);
        }
        return l;
    }

    private GradientDrawable glow(int color) {
        GradientDrawable g = new GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            new int[] { color, color & 0x00ffffff }
        );
        g.setGradientType(GradientDrawable.RADIAL_GRADIENT);

        return g;
    }

    void show() {
        LinearLayout l = m.col();
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout bar = m.add(l, m.row(), 48, 2);
        m.flex(bar, new Space(m), 1);
        TextView language = m.fit(bar, m.text(Lang.other(), 14, TEAL, true), W, 44);
        m.pad(language, 16, 0, 20, 0);
        m.click(language, v -> m.switchLanguage());
        m.put(l, new Space(m), F, 0, 0, 0, 1);
        GradientDrawable cloudGlow = glow(0x426faab2);
        GradientDrawable sunGlow = glow(0x42f2aa76);
        FrameLayout hero = m.add(
            l,
            new FrameLayout(m) {
                @Override
                protected void onSizeChanged(int w, int h, int oldW, int oldH) {
                    super.onSizeChanged(w, h, oldW, oldH);
                    // Keep both halos inside the artwork when the keyboard is open.
                    float offset = (.18f * h) / Math.max(1, w);
                    cloudGlow.setGradientCenter(.5f - offset, .58f);
                    sunGlow.setGradientCenter(.5f + offset, .40f);
                    cloudGlow.setGradientRadius(h * .40f);
                    sunGlow.setGradientRadius(h * .40f);
                }
            },
            174,
            0
        );
        ImageView mark = m.overlay(hero, new ImageView(m), 140, F, C, 0, 0);
        mark.setScaleType(ImageView.ScaleType.FIT_CENTER);
        m.pad(mark, 0, 12, 0, 0);
        mark.setImageResource(R.drawable.qiyun_mark);
        mark.setContentDescription(Lang.t("栖云"));
        hero.setBackground(new LayerDrawable(new Drawable[] { cloudGlow, sunGlow }));
        ScrollView body = new ScrollView(m) {
            @Override
            protected void onMeasure(int width, int height) {
                // When the IME reduces the viewport, shrink the artwork before scrolling the form.
                int viewport = MeasureSpec.getSize(height);
                int room = viewport - m.dp(360);
                int artworkHeight = viewport < m.dp(340) ? 0 : Math.max(m.dp(56), Math.min(m.dp(174), room));
                if (hero.getLayoutParams().height != artworkHeight) {
                    hero.getLayoutParams().height = artworkHeight;
                    hero.forceLayout();
                }
                super.onMeasure(width, height);
            }
        };
        body.setVerticalScrollBarEnabled(false);
        body.setBackgroundColor(PAPER);
        body.setFillViewport(true);
        body.addView(l);
        m.setContentView(body);
        fields = m.put(
            l,
            new LinearLayout(m) {
                @Override
                protected void onMeasure(int w, int h) {
                    super.onMeasure(
                        MeasureSpec.makeMeasureSpec(
                            Math.min(m.dp(480), MeasureSpec.getSize(w)),
                            MeasureSpec.EXACTLY
                        ),
                        h
                    );
                }
            },
            F,
            W,
            0,
            0,
            0
        );
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setGravity(Gravity.CENTER_HORIZONTAL);
        fields.setClipToPadding(false);
        m.pad(fields, 30, 0, 30, 0);

        LinearLayout server = m.fit(fields, m.row(), W, 48);
        server.setBackground(new InsetDrawable(m.box(0xfff1ebe1, 20, 0), 0, m.dp(6), 0, m.dp(6)));
        FrameLayout check = m.fit(server, new FrameLayout(m), 36, 48);
        dot = m.overlay(check, new View(m), 9, 9, C, 0, 0);
        dot.setBackground(m.box(0xff94a5a2, 6, 0));
        check.setContentDescription(Lang.t("测试连接"));
        check.setTooltipText(Lang.t("测试连接"));
        m.click(check, v -> connect(true));
        address = new EditText(m);
        address.setBackground(null);
        address.setSingleLine();
        address.setTextSize(12.5f);
        address.setFontFeatureSettings("'tnum' 1");
        address.setLetterSpacing(.015f);
        address.setTextColor(TEXT);
        address.setHintTextColor(SECOND);
        address.setContentDescription(Lang.t("服务器地址"));
        address.setHint(Lang.t("输入服务器地址"));
        address.setInputType(
            InputType.TYPE_CLASS_TEXT |
            InputType.TYPE_TEXT_VARIATION_URI |
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        );
        address.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        address.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        address.setMinWidth(m.dp(112));
        address.setMaxWidth(Math.max(m.dp(95), Math.min(m.dp(228), m.width() - m.dp(162))));
        address.setText(displayAddress(m.pref("recentServer")));
        address.setSelection(address.length());
        m.pad(address, 0, 0, 0, 0);
        m.fit(server, address, W, F);
        m.gap(server, 8);
        m.fit(server, new View(m), 1, 16).setBackgroundColor(HAIR);
        scan = m.fit(
            server,
            m.action("QrCode", Lang.t("扫码登录"), 19, 48, SECOND, v -> {
                if (!busy) m.startActivityForResult(
                    new android.content.Intent(m, PairScanner.class),
                    PairScanner.SCAN
                );
            }),
            48,
            48
        );
        scan.setTooltipText(Lang.t("扫码登录"));

        hint = m.label(fields, "", 13, SECOND, false, 6);
        hint.setGravity(C);
        hint.setVisibility(View.GONE);
        hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout login = panel(13);
        account = field(
            login,
            "",
            Lang.t("账号"),
            "",
            Lang.t("账号"),
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        );
        account.setAutofillHints(View.AUTOFILL_HINT_USERNAME);
        m.put(login, new View(m), F, 0.6f, 0, 0, 0).setBackgroundColor(HAIR);
        password = field(
            login,
            "",
            Lang.t("密码"),
            "",
            Lang.t("密码"),
            InputType.TYPE_TEXT_VARIATION_PASSWORD
        );
        password.setTypeface(Typeface.DEFAULT);
        password.setAutofillHints(View.AUTOFILL_HINT_PASSWORD);
        password.setImeOptions(EditorInfo.IME_ACTION_DONE);
        password.setSaveEnabled(false);
        eye = m.fit(
            (LinearLayout) password.getParent(),
            m.action("Eye", Lang.t("显示密码"), 19, 42, SECOND, v -> {
                boolean show = password.getTransformationMethod() != null;
                password.setTransformationMethod(show ? null : PasswordTransformationMethod.getInstance());
                password.setSelection(password.length());
                eye.setImageResource(show ? R.drawable.i_eyeoff : R.drawable.i_eye);
                eye.setContentDescription(show ? Lang.t("隐藏密码") : Lang.t("显示密码"));
            }),
            42,
            42
        );
        submit = m.add(fields, m.button(Lang.t("登录"), true, v -> connect(false)), 48, 17);
        submit.setBackground(m.box(0xff254f51, 12, 0));
        submit.setTextSize(16);

        m.put(l, new Space(m), F, 0, 0, 0, 1);
        LinearLayout footer = m.fit(l, m.row(), W, 56);
        m.pad(footer, 8, 0, 8, 14);
        TextView note = m.fit(footer, m.single(Lang.t("远程连接请使用 HTTPS"), 11, DIM, false), W, F);
        m.fitLabel(note, 10);
        m.gap(footer, 6);
        m.fit(footer, m.icon("Settings", 14, DIM), 14, 14);
        settings = footer;
        settings.setContentDescription(Lang.t("连接设置，远程连接请使用 HTTPS"));
        m.click(settings, v -> connectionSettings());

        address.setOnEditorActionListener((v, id, e) -> {
            if (id != EditorInfo.IME_ACTION_NEXT) return false;
            account.requestFocus();
            return true;
        });
        account.setOnEditorActionListener((v, id, e) -> {
            if (id != EditorInfo.IME_ACTION_NEXT) return false;
            password.requestFocus();
            return true;
        });
        TextView.OnEditorActionListener done = (v, id, e) -> {
            connect(false);
            return true;
        };
        password.setOnEditorActionListener(done);
        address.addTextChangedListener(
            new TextWatcher() {
                public void beforeTextChanged(CharSequence s, int a, int b, int c) {}

                public void onTextChanged(CharSequence s, int a, int b, int c) {}

                public void afterTextChanged(Editable s) {
                    if (!busy) message("", DIM);
                }
            }
        );
    }

    void connectionSettings() {
        if (busy) return;
        LinearLayout panel = m.col();
        m.label(panel, Lang.t("连接设置"), 21, TEXT, true, 0);
        m.label(panel, Lang.t("设备名称"), 13, SECOND, false, 15);
        LinearLayout name = m.add(panel, m.col(), W, 7);
        name.setBackground(m.box(PANEL, 12, HAIR));
        EditText device = field(
            name,
            "Laptop",
            Lang.t("设备名称"),
            deviceName,
            Lang.t("为这台设备命名"),
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        );
        device.setImeOptions(EditorInfo.IME_ACTION_DONE);
        device.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        Dialog dialog = m.sheet(panel);
        Runnable save = () -> {
            String value = device.getText().toString().trim();
            if (
                value.isEmpty() ||
                value.length() > 48 ||
                value.contains("/") ||
                value.contains("\\") ||
                value.equals(".") ||
                value.equals("..")
            ) {
                device.setError(Lang.t("请填写有效的设备名称"));
                return;
            }
            deviceName = value;
            dialog.dismiss();
        };
        device.setOnEditorActionListener((v, id, e) -> {
            save.run();
            return true;
        });
        m.option(panel, "Wifi", Lang.t("测试连接"), address.getText().toString().trim(), v -> {
            save.run();
            if (!dialog.isShowing()) connect(true);
        });
        m.option(panel, "Server", Lang.t("如何填写服务器地址？"), "", v -> {
            dialog.dismiss();
            help();
        });
        m.add(panel, m.button(Lang.t("完成"), true, v -> save.run()), 48, 8);
    }

    void help() {
        LinearLayout p = m.col();
        m.label(p, Lang.t("找到家庭服务器"), 21, TEXT, true, 0);
        m.label(
            p,
            Lang.t("让手机和电脑连接同一个家庭 Wi-Fi，打开电脑上的栖云，查看启动窗口里的服务地址。"),
            14,
            SECOND,
            false,
            12
        );
        m.option(p, "Wifi", Lang.t("家庭网络"), Lang.t("例如 192.168.1.10 或 192.168.1.10:8787"), null);
        m.option(p, "Lock", Lang.t("安全连接"), Lang.t("例如 https://cloud.example.com"), null);
        m.label(
            p,
            Lang.t("请使用电脑的局域网地址。localhost 和 127.0.0.1 在手机上指向手机自己。"),
            13,
            SECOND,
            false,
            12
        );
        m.sheet(p);
    }

    private static boolean isLocalHost(String host) throws IOException {
        boolean lan =
            host.matches("(?:10|192\\.168|172\\.(?:1[6-9]|2[0-9]|3[01]))\\..+") &&
            host.matches("[0-9]{1,3}(?:\\.[0-9]{1,3}){3}");
        if (lan) for (String part : host.split("\\.")) if (
            Integer.parseInt(part) > 255
        ) throw new IOException(Lang.t("请检查 IP 地址"));
        return lan || host.endsWith(".local");
    }

    static String normalize(String input) throws IOException {
        String s = input.trim();
        if (s.isEmpty()) throw new IOException(Lang.t("请填写家庭服务器地址"));
        if (s.matches(".*[\\s\\\\].*")) throw new IOException(Lang.t("服务器地址格式不正确"));
        if (!s.contains("://")) {
            String host = new URL("http://" + s).getHost().toLowerCase(Locale.ROOT);
            if (!isLocalHost(host)) throw new IOException(
                Lang.t("请填写完整地址，例如 https://cloud.example.com")
            );
            s = "http://" + s;
            if (new URL(s).getPort() == -1) s = s.replaceFirst("/$", "") + ":8787";
        }
        URL u = new URL(s);
        if (u.getAuthority() == null || u.getHost().isEmpty()) throw new IOException(
            Lang.t("请检查服务地址")
        );
        if (u.getPort() == 0 || u.getPort() > 65535 || u.getAuthority().endsWith(":")) throw new IOException(
            Lang.t("请检查服务端口")
        );
        return new Client(s).base;
    }

    static void probe(String base) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(base + "/").openConnection();
        try {
            c.setConnectTimeout(5000);
            c.setReadTimeout(5000);
            c.setInstanceFollowRedirects(false);
            if (c.getResponseCode() != 200) throw new IOException(
                Lang.t("地址未返回栖云页面，请检查协议和端口")
            );
            try (
                BufferedReader r = new BufferedReader(
                    new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8)
                )
            ) {
                char[] buf = new char[8192];
                int n = 0;
                while (n < buf.length) {
                    int k = r.read(buf, n, buf.length - n);
                    if (k < 0) break;
                    n += k;
                    if (new String(buf, 0, n).contains("<title>栖云")) return;
                }
            }
            throw new IOException(Lang.t("未找到栖云页面，请检查服务地址"));
        } finally {
            c.disconnect();
        }
    }

    void message(String text, int color) {
        dot.setBackground(m.box(color, 6, 0));
        hint.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
        hint.setText(text);
        hint.setTextColor(color);
    }

    void waitForServer(boolean running, boolean check) {
        busy = running;
        for (View v : new View[] { settings, submit, address, account, password, eye, scan }) v.setEnabled(
            !running
        );
        submit.setText(running && !check ? Lang.t("正在登录…") : Lang.t("登录"));
        submit.setAlpha(running ? .72f : 1f);
    }

    static String displayAddress(String base) {
        if (base.startsWith("http://")) {
            String shortAddress = base.substring(7);
            try {
                if (normalize(shortAddress).equals(base)) return shortAddress;
            } catch (IOException ignored) {}
        }
        return base;
    }

    void scanned(String raw) {
        if (busy || raw == null) return;
        String[] parts = raw.split("\\|", -1);
        if (parts.length != 3 || !"QY1".equals(parts[0]) || !parts[2].matches("[0-9a-f]{64}")) {
            message(Lang.t("请扫描栖云生成的登录二维码"), RED);
            return;
        }
        try {
            String base = normalize(parts[1]);
            if (
                !base.equals(parts[1]) ||
                base.length() > 240 ||
                !base.matches("[ -~]+") ||
                base.contains("%") ||
                (base.startsWith("http://") && !isLocalHost(new URL(base).getHost().toLowerCase(Locale.ROOT)))
            ) throw new IOException();
            new URI(base).parseServerAuthority();
            password.setText("");
            account.setText("");
            address.setText(displayAddress(base));
            address.setSelection(address.length());
            connect(false, parts[2]);
        } catch (Exception e) {
            message(Lang.t("请使用局域网地址或有效的 HTTPS 配对码"), RED);
        }
    }

    void connect(boolean check) {
        connect(check, null);
    }

    private void connect(boolean check, String code) {
        if (busy) return;
        String name = account.getText().toString().trim(), pass = password.getText().toString(), model =
            deviceName;
        String base;
        try {
            base = normalize(address.getText().toString());
        } catch (Exception ex) {
            message(
                ex instanceof MalformedURLException ? Lang.t("请检查服务器地址格式") : ex.getMessage(),
                RED
            );
            address.requestFocus();
            return;
        }
        if (!check) {
            if (code == null && name.isEmpty()) {
                account.setError(Lang.t("请输入账号"));
                account.requestFocus();
                return;
            }
            if (code == null && pass.isEmpty()) {
                password.setError(Lang.t("请输入密码"));
                password.requestFocus();
                return;
            }
        }
        m.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(submit.getWindowToken(), 0);
        waitForServer(true, check);
        message(
            check
                ? Lang.t("正在检查服务器…")
                : code != null ? Lang.t("正在配对手机…") : Lang.t("正在连接家庭云…"),
            SECOND
        );
        new Thread(
            () -> {
                try {
                    if (check) {
                        probe(base);
                        m.runOnUiThread(() -> {
                            if (m.isDestroyed()) return;
                            waitForServer(false, true);
                            message("", SAVED_COLOR);
                            m.msg(Lang.t("已连接栖云"));
                        });
                        return;
                    }
                    Client client = new Client(base);
                    JSONObject request = new JSONObject().put("device", model);
                    if (code != null) request.put("action", "pairLogin").put("code", code);
                    else request.put("action", "login").put("name", name).put("password", pass);
                    JSONObject session = client.call(request);
                    String signedIn = code == null ? name : session.getString("name");
                    String encrypted = Client.encrypt(session.getString("token"));
                    m.runOnUiThread(() -> {
                        if (m.isDestroyed() || m.isFinishing()) return;
                        m.prefs
                            .edit()
                            .putString("secret", encrypted)
                            .putString("base", base)
                            .putString("user", signedIn)
                            .putString("device", model)
                            .apply();
                        password.setText("");
                        m.show();
                    });
                } catch (Exception ex) {
                    m.runOnUiThread(() -> {
                        if (m.isDestroyed()) return;
                        waitForServer(false, check);
                        String error = ex instanceof javax.net.ssl.SSLException
                            ? Lang.t("无法验证 HTTPS 连接，请检查证书和网址")
                            : ex instanceof UnknownHostException
                                ? Lang.t("找不到主机，请检查地址和网络")
                                : ex instanceof SocketException || ex instanceof SocketTimeoutException
                                    ? Lang.t("连接失败，请检查家庭 Wi-Fi、地址和端口")
                                    : ex instanceof Client.LoginExpired
                                        ? Lang.t("请检查账号和密码")
                                        : ex instanceof IOException && ex.getMessage() != null
                                            ? ex.getMessage()
                                            : Lang.t("未能登录，请检查服务器和账号");
                        message(error, RED);
                    });
                }
            },
            "qiyun-login"
        ).start();
    }
}
