package cn.qiyun.home;

import static cn.qiyun.home.Ui.*;

import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import org.json.*;

final class PhotoEditor extends View {

    final Main m;
    final Preview preview;
    final Bitmap image;
    final String id;
    final Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    final String[] presets = { "natural", "warm", "cool", "mono", "fade" };
    final String[] ratios = { "original", "square", "portrait", "landscape", "wide" };
    final SeekBar[] bars = new SeekBar[4];
    int turns, look, crop;

    PhotoEditor(Preview deck, Bitmap bitmap) {
        super(deck.m);
        preview = deck;
        m = deck.m;
        image = bitmap;
        id = deck.item().optString("id");
        setBackground(m.box(NIGHT, 18, 0));
        setClipToOutline(true);
    }

    void open() {
        LinearLayout p = m.col();
        LinearLayout header = m.add(p, m.row(), 38, 0);
        m.flex(header, m.single(Lang.t("编辑照片"), 20, TEXT, true), F);
        m
            .fit(
                header,
                m.action("RotateCcw", Lang.t("向右旋转 90 度"), 20, 38, TEAL, v -> {
                    turns = (turns + 1) % 4;
                    invalidate();
                }),
                40,
                38
            )
            .setRotationY(180);
        TextView reset = m.fit(header, m.single(Lang.t("重置"), 14, TEAL, true), 52, F);
        reset.setGravity(C);
        m.add(
            p,
            this,
            Math.min(300, Math.max(150, m.getResources().getConfiguration().screenHeightDp - 455)),
            10
        );
        LinearLayout ratiosRow = segments(
            p,
            new String[] { Lang.t("原比例"), "1:1", "4:5", "4:3", "16:9" },
            true
        );
        LinearLayout looks = segments(
            p,
            new String[] { Lang.t("原色"), Lang.t("暖阳"), Lang.t("清冽"), Lang.t("黑白"), Lang.t("柔雾") },
            false
        );
        slider(p, 0, Lang.t("裁剪缩放"), 300, 0);
        slider(p, 1, Lang.t("水平位置"), 100, 50);
        slider(p, 2, Lang.t("垂直位置"), 100, 50);
        slider(p, 3, Lang.t("亮度"), 120, 60);
        m.click(reset, v -> {
            turns = 0;
            ratiosRow.getChildAt(0).performClick();
            looks.getChildAt(0).performClick();
            for (int i = 0; i < 4; i++) bars[i].setProgress(new int[] { 0, 50, 50, 60 }[i]);
            invalidate();
        });
        m.label(p, Lang.t("保存到原目录，原图不变。动态照片只导出静态画面。"), 12, SECOND, false, 8);
        Dialog d = m.sheet(p);
        m.add(p, m.button(Lang.t("另存 JPEG 副本"), true, v -> save(d, v)), 48, 12);
    }

    LinearLayout segments(LinearLayout p, String[] labels, boolean ratio) {
        LinearLayout row = m.add(p, m.row(), 38, 10);
        row.setBackground(m.box(SOFT, 18, 0));
        m.pad(row, 3, 3, 3, 3);
        for (int i = 0; i < labels.length; i++) {
            int n = i;
            TextView cell = m.flex(row, m.single(labels[i], 13, TEXT, true), F);
            cell.setGravity(C);
            m.click(cell, v -> {
                if (ratio) crop = n;
                else look = n;
                for (int j = 0; j < row.getChildCount(); j++) {
                    TextView item = (TextView) row.getChildAt(j);
                    item.setSelected(j == n);
                    item.setBackground(j == n ? m.box(TEAL, 16, 0) : null);
                    item.setTextColor(j == n ? ON_COLOR : TEXT);
                }
                invalidate();
            });
        }
        row.getChildAt(0).performClick();
        return row;
    }

    void slider(LinearLayout p, int i, String label, int max, int value) {
        LinearLayout row = m.add(p, m.row(), 35, 2);
        m.fit(row, m.single(label, 13, TEXT, false), 64, F);
        SeekBar s = bars[i] = m.flex(row, new SeekBar(m), F);
        s.setContentDescription(label);
        s.setMax(max);
        s.setProgress(value);
        s.setThumbTintList(ColorStateList.valueOf(TEAL));
        s.setProgressTintList(ColorStateList.valueOf(TEAL));
        s.setOnSeekBarChangeListener(
            new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar b, int n, boolean user) {
                    invalidate();
                }

                public void onStartTrackingTouch(SeekBar b) {}

                public void onStopTrackingTouch(SeekBar b) {}
            }
        );
    }

    float position(int i) {
        return bars[i].getProgress() / 100f;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = turns % 2 == 0 ? image.getWidth() : image.getHeight(), h = turns % 2 == 0
            ? image.getHeight()
            : image.getWidth();
        float ratio = new float[] { w / (float) h, 1, .8f, 4f / 3, 16f / 9 }[crop], zoom = 1 + position(0);
        float cw = Math.min(w, h * ratio) / zoom, ch = Math.min(h, w / ratio) / zoom;
        bars[1].setEnabled(w - cw > .5f);
        bars[2].setEnabled(h - ch > .5f);
        float scale = Math.min(getWidth() / cw, getHeight() / ch);
        float left = (getWidth() - cw * scale) / 2, top = (getHeight() - ch * scale) / 2;
        ColorMatrix matrix = new ColorMatrix();
        if (look == 3) matrix.setSaturation(0);
        else if (look == 4) matrix.setScale(.82f, .82f, .82f, 1);
        int light = bars[3].getProgress() - 60;
        float[] coeff = matrix.getArray();
        coeff[4] += light + new int[] { 0, 14, -12, 0, 25 }[look];
        coeff[9] += light + new int[] { 0, 4, 3, 0, 25 }[look];
        coeff[14] += light + new int[] { 0, -12, 15, 0, 25 }[look];
        brush.setColorFilter(new ColorMatrixColorFilter(matrix));
        canvas.save();
        canvas.translate(left, top);
        canvas.scale(scale, scale);
        canvas.clipRect(0, 0, cw, ch);
        canvas.translate(w / 2f - (w - cw) * position(1), h / 2f - (h - ch) * position(2));
        canvas.rotate(turns * 90f);
        canvas.drawBitmap(image, -image.getWidth() / 2f, -image.getHeight() / 2f, brush);
        canvas.restore();
    }

    void save(Dialog d, View button) {
        JSONObject request;
        try {
            request = new JSONObject()
                .put("action", "editPhoto")
                .put("id", id)
                .put("turns", turns)
                .put("ratio", ratios[crop])
                .put("preset", presets[look])
                .put("zoom", 1 + position(0))
                .put("x", position(1))
                .put("y", position(2))
                .put("light", bars[3].getProgress() - 60);
        } catch (JSONException bad) {
            return;
        }
        button.setEnabled(false);
        preview.gallery.request(
            (client, gen) -> {
                try {
                    JSONObject saved = client.call(request);
                    preview.gallery.ui(gen, () -> {
                        d.dismiss();
                        m.msg(Lang.t("已保存 ") + saved.optString("name"));
                        if (!preview.closed) {
                            preview.close();
                            if (preview.gallery.isContinuous()) preview.gallery.load();
                        }
                    });
                } finally {
                    preview.gallery.ui(gen, () -> button.setEnabled(true));
                }
            },
            null
        );
    }
}
