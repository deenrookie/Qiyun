package cn.qiyun.home;

import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.*;
import android.text.*;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.text.SimpleDateFormat;
import java.util.*;

abstract class Ui extends Activity {

    // Paper and cloud are the two base surfaces. Keep imagery on a separate dark palette.
    static final int PAPER = 0xfff9f5ed, PANEL = 0xfffffefa, SOFT = 0xffefece4, MIST = 0xffdcecea, TEXT =
        0xff203e42, SECOND = 0xff526b6d, DIM = 0xff617476, TEAL = 0xff246971, SAVED_COLOR = 0xff26705f, SUN =
        0xfff2aa76, AMBER = 0xff9e4b21, RED = 0xffb33f37, HAIR = 0x25304e4e, ON_COLOR = 0xffffffff, NIGHT =
        0xff000000, LIGHT = 0xfffffdfa, SEA_LIGHT = 0xff9ddde1;
    static final int W = -2, F = -1, C = Gravity.CENTER, LEFT =
        Gravity.START | Gravity.CENTER_VERTICAL, RIGHT = Gravity.END | Gravity.CENTER_VERTICAL;

    int dp(float n) {
        return Math.round(n * getResources().getDisplayMetrics().density);
    }

    int px(float n) {
        return n < 0 ? (int) n : dp(n);
    }

    int width() {
        return getResources().getDisplayMetrics().widthPixels;
    }

    void msg(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    static String date(long t, String pattern) {
        return new SimpleDateFormat(pattern, Lang.locale()).format(new Date(t * 1000));
    }

    String bytes(long x) {
        return android.text.format.Formatter.formatShortFileSize(this, x);
    }

    void pad(View v, int l, int t, int r, int b) {
        v.setPadding(dp(l), dp(t), dp(r), dp(b));
    }

    GradientDrawable box(int color, int radius, int border) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(radius));
        g.setColor(color);
        if (border != 0) g.setStroke(Math.max(1, dp(.55f)), border);
        return g;
    }

    GradientDrawable fade(int a, int b, int radius) {
        GradientDrawable g = new GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            new int[] { a, b }
        );
        g.setCornerRadius(dp(radius));
        return g;
    }

    void click(View v, View.OnClickListener fn) {
        v.setOnClickListener(fn);
        v.setFocusable(true);
        v.setForeground(new RippleDrawable(ColorStateList.valueOf(0x336faab2), null, box(TEXT, 20, 0)));
    }

    LinearLayout col() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(LEFT);
        return l;
    }

    <T extends View> T put(LinearLayout l, T v, float w, float h, int top, int side, float weight) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(px(w), px(h), weight);
        p.setMargins(dp(side), dp(top), dp(side), 0);
        l.addView(v, p);
        return v;
    }

    <T extends View> T add(LinearLayout l, T v, float h, int top) {
        return put(l, v, F, h, top, 0, 0);
    }

    <T extends View> T fit(LinearLayout l, T v, float w, float h) {
        return put(l, v, w, h, 0, 0, 0);
    }

    <T extends View> T flex(LinearLayout l, T v, float h) {
        return put(l, v, 0, h, 0, 0, 1);
    }

    void gap(LinearLayout l, int n) {
        fit(l, new Space(this), n, n);
    }

    <T extends View> T overlay(FrameLayout parent, T v, float w, float h, int gravity, int x, int y) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(px(w), px(h), gravity);
        if ((gravity & Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.RIGHT) p.rightMargin = dp(x);
        else p.leftMargin = dp(x);
        if ((gravity & Gravity.VERTICAL_GRAVITY_MASK) == Gravity.BOTTOM) p.bottomMargin = dp(y);
        else p.topMargin = dp(y);
        parent.addView(v, p);
        return v;
    }

    TextView text(String s, float sp, int color, boolean bold) {
        TextView v = new TextView(this);
        v.setText(s);
        v.setFontFeatureSettings("'tnum' 1");
        v.setTextColor(color);
        v.setTextSize(sp);
        v.setGravity(LEFT);
        v.setIncludeFontPadding(false);
        if (bold) v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL), Typeface.BOLD);
        return v;
    }

    TextView single(String s, float sp, int color, boolean bold) {
        TextView v = text(s, sp, color, bold);
        v.setSingleLine();
        v.setEllipsize(TextUtils.TruncateAt.END);
        return v;
    }

    // Preserve the user's font scale until a single-line control runs out of space.
    void fitLabel(TextView label, float minDp) {
        int min = dp(minDp), max = Math.round(label.getTextSize());
        if (max <= min) return;
        label.setHorizontallyScrolling(false);
        label.setAutoSizeTextTypeUniformWithConfiguration(
            min,
            max,
            1,
            android.util.TypedValue.COMPLEX_UNIT_PX
        );
    }

    TextView label(LinearLayout l, String s, float sp, int color, boolean bold, int top) {
        return add(l, text(s, sp, color, bold), W, top);
    }

    ImageView icon(String name, int size, int color) {
        ImageView i = new ImageView(this);
        i.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int id = getResources()
            .getIdentifier("i_" + name.toLowerCase(Locale.ROOT), "drawable", getPackageName());
        if (id != 0) i.setImageResource(id);
        i.setColorFilter(color);
        i.setAdjustViewBounds(true);
        i.setMaxWidth(dp(size));
        i.setMaxHeight(dp(size));
        return i;
    }

    ImageView action(String name, String label, int size, int target, int color, View.OnClickListener fn) {
        ImageView i = icon(name, size, color);
        int inset = (target - size) / 2;
        pad(i, inset, inset, inset, inset);
        i.setContentDescription(label);
        click(i, fn);
        return i;
    }

    TextView button(String title, boolean primary, View.OnClickListener fn) {
        TextView v = single(title, 15, primary ? ON_COLOR : TEXT, true);
        v.setGravity(C);
        v.setBackground(box(primary ? TEAL : MIST, 30, 0));
        if (Lang.en()) fitLabel(v, 11);
        click(v, fn);
        return v;
    }

    LinearLayout option(LinearLayout l, String icon, String title, String subtitle, View.OnClickListener fn) {
        LinearLayout r = add(l, row(), W, 0);
        r.setMinimumHeight(dp(54));
        pad(r, 14, 10, 14, 10);
        fit(r, icon(icon, 21, TEAL), 21, 21);
        gap(r, 12);
        LinearLayout lines = flex(r, col(), W);
        add(lines, text(title, 15, TEXT, false), W, 0).setMinHeight(dp(22));
        if (!subtitle.isEmpty()) add(lines, text(subtitle, 12, SECOND, false), W, 1).setMinHeight(dp(18));
        if (fn != null) {
            click(r, fn);
            fit(r, icon("ChevronRight", 16, DIM), 16, 16);
        }
        return r;
    }

    LinearLayout card(LinearLayout l, int top) {
        LinearLayout group = add(l, col(), W, top);
        group.setBackground(box(PANEL, 20, HAIR));
        return group;
    }

    Dialog sheet(LinearLayout panel) {
        Dialog d = new Dialog(this, android.R.style.Theme_Material_Light_Dialog_NoActionBar);
        Window win = d.getWindow();
        win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        win.setGravity(Gravity.BOTTOM);
        win.setDimAmount(.34f);
        win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        ScrollView s = new ScrollView(this);
        s.setVerticalScrollBarEnabled(false);
        LinearLayout body = col();
        body.setBackground(box(PAPER, 28, 0));
        pad(body, 18, 9, 18, 24);
        View handle = fit(body, new View(this), 35, 4);
        handle.setBackground(box(0xffbccac6, 4, 0));
        ((LinearLayout.LayoutParams) handle.getLayoutParams()).gravity = C;
        add(body, panel, W, 16);
        s.addView(body);
        d.setContentView(s);
        d.setCanceledOnTouchOutside(true);
        d.show();
        win.setLayout(Math.min(width(), dp(540)), W);
        body.setTranslationY(dp(52));
        body.animate().translationY(0).setDuration(210).start();
        return d;
    }

    void keyboard(EditText field) {
        field.requestFocus();
        field.postDelayed(
            () ->
                getSystemService(InputMethodManager.class).showSoftInput(
                    field,
                    InputMethodManager.SHOW_IMPLICIT
                ),
            180
        );
    }

    // Sample just the strip below the dock, then blur the small bitmap in two passes.
    final class Glass extends LinearLayout {

        private final View source;
        private final boolean media;
        private Shader rim;
        private final Paint brush = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private Bitmap sample;
        private int[] data, tmp;
        private final int[] a = new int[2], b = new int[2];
        private final RectF rect = new RectF();
        private long last;

        Glass(View scroll) {
            this(scroll, false);
        }

        Glass(View scroll, boolean dark) {
            super(Ui.this);
            source = scroll;
            media = dark;
            setWillNotDraw(false);
            setGravity(C);
            setBackground(box(0x45fffefa, 40, 0));
            setElevation(dp(9));
            if (Build.VERSION.SDK_INT >= 28) {
                setOutlineAmbientShadowColor(0x66314d4d);
                setOutlineSpotShadowColor(0x78314d4d);
            }
            setClipToOutline(true);
        }

        void blur(int[] from, int[] to, int w, int h, boolean horizontal) {
            int stride = horizontal ? 1 : w;
            for (int i = 0; i < from.length; i++) {
                int x = horizontal ? i % w : i / w, lim = horizontal ? w : h, rs = 0, gs = 0, bs = 0;
                for (int j = Math.max(-3, -x); j <= Math.min(3, lim - 1 - x); j++) {
                    int p = from[i + j * stride];
                    rs += Color.red(p);
                    gs += Color.green(p);
                    bs += Color.blue(p);
                }
                int count = 1 + Math.min(3, x) + Math.min(3, lim - 1 - x);
                to[i] = Color.rgb(rs / count, gs / count, bs / count);
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w == 0 || h == 0) return;
            int sw = Math.max(1, w / 8), sh = Math.max(1, h / 8);
            if (sample == null || sample.getWidth() != sw || sample.getHeight() != sh) {
                rim = new LinearGradient(
                    0,
                    0,
                    0,
                    h,
                    new int[] { 0xfaffffff, 0x80fffefa, 0x54ffffff, 0x40fffefa },
                    new float[] { 0, .24f, .72f, 1 },
                    Shader.TileMode.CLAMP
                );
                sample = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
                data = new int[sw * sh];
                tmp = new int[data.length];
                last = 0;
            }
            long tick = SystemClock.uptimeMillis();
            // Both floating controls otherwise redraw the entire ScrollView in
            // software during each scroll. Freeze the tint during bulk work.
            boolean bulk = !media && Backup.active.get();
            if (!bulk && tick - last >= 30 && source.isLaidOut()) {
                last = tick;
                getLocationInWindow(a);
                source.getLocationInWindow(b);
                Canvas mini = new Canvas(sample);
                mini.drawColor(media ? NIGHT : PAPER);
                mini.scale(sw / (float) w, sh / (float) h);
                mini.translate(b[0] - a[0] - source.getScrollX(), b[1] - a[1] - source.getScrollY());
                source.draw(mini);
                sample.getPixels(data, 0, sw, 0, 0, sw, sh);
                blur(data, tmp, sw, sh, true);
                blur(tmp, data, sw, sh, false);
                sample.setPixels(data, 0, sw, 0, 0, sw, sh);
            }
            rect.set(0, 0, w, h);
            brush.setStyle(Paint.Style.FILL);
            brush.setColor(LIGHT);
            if (!bulk) c.drawBitmap(sample, null, rect, brush);
            brush.setColor(media ? 0xd01b3134 : bulk ? 0xfafffcf5 : 0xe6fffcf5);
            c.drawRoundRect(rect, h / 2f, h / 2f, brush);
            rect.inset(.5f, .5f);
            brush.setStyle(Paint.Style.STROKE);
            brush.setStrokeWidth(1f);
            brush.setColor(LIGHT);
            brush.setShader(rim);
            c.drawRoundRect(rect, h / 2f, h / 2f, brush);
            brush.setShader(null);
        }
    }
}
