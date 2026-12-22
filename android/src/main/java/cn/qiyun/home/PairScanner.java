package cn.qiyun.home;

import android.Manifest;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.net.Uri;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import com.journeyapps.barcodescanner.*;
import java.io.*;
import java.util.Collections;

public final class PairScanner extends Ui {

    static final int SCAN = 91, CAMERA = 92, IMAGE = 93;
    private BarcodeView camera;
    private TextView hint, permit;
    private boolean reading, resumed, finished;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        LinearLayout page = col();
        page.setBackgroundColor(PAPER);
        setContentView(page);
        LinearLayout header = add(page, row(), 60, 0);
        fit(header, action("ChevronLeft", Lang.t("返回"), 23, 48, TEAL, v -> finish()), 48, 48);
        flex(header, single(Lang.t("扫码登录"), 18, TEXT, true), F).setGravity(C);
        gap(header, 48);
        FrameLayout frame = put(page, new FrameLayout(this), F, 0, 4, 20, 1);
        frame.setBackground(box(0xff193538, 24, 0));
        frame.setClipToOutline(true);
        camera = overlay(frame, new BarcodeView(this), F, F, C, 0, 0);
        camera.setDecoderFactory(new DefaultDecoderFactory(Collections.singleton(BarcodeFormat.QR_CODE)));
        camera.setPreviewScalingStrategy(new com.journeyapps.barcodescanner.camera.CenterCropStrategy());
        camera.addStateListener(
            new CameraPreview.StateListener() {
                public void previewSized() {}

                public void previewStarted() {}

                public void previewStopped() {}

                public void cameraClosed() {}

                public void cameraError(Exception e) {
                    hint.setText(Lang.t("无法打开相机，可从相册选择二维码"));
                    permit.setText(Lang.t("重试相机"));
                    permit.setVisibility(View.VISIBLE);
                }
            }
        );
        overlay(
            frame,
            new View(this) {
                @Override
                protected void onDraw(Canvas c) {
                    int size = (Math.min(getWidth(), getHeight()) * 3) / 4;
                    float x = (getWidth() - size) / 2f, y = (getHeight() - size) / 2f;
                    Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                    p.setStyle(Paint.Style.STROKE);
                    p.setColor(0xf0fffefa);
                    p.setStrokeWidth(dp(2));
                    c.drawRoundRect(new RectF(x, y, x + size, y + size), dp(16), dp(16), p);
                }
            },
            F,
            F,
            C,
            0,
            0
        );
        permit = overlay(
            frame,
            button(Lang.t("允许使用相机"), true, v -> {
                if (allowed()) startCamera();
                else startActivity(
                    new Intent(
                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())
                    )
                );
            }),
            162,
            46,
            C,
            0,
            0
        );
        permit.setVisibility(View.GONE);
        hint = put(page, text(Lang.t("将栖云登录二维码放入框内"), 14, SECOND, false), F, W, 20, 24, 0);
        hint.setGravity(C);
        hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        put(
            page,
            button(Lang.t("从相册选择二维码"), false, v -> {
                if (reading || finished) return;
                camera.pause();
                startActivityForResult(
                    new Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("image/*"),
                    IMAGE
                );
            }),
            F,
            50,
            16,
            28,
            0
        );
        put(page, text(Lang.t("仅扫描你信任的栖云服务器"), 12, DIM, false), F, 48, 0, 12, 0).setGravity(C);
        if (!allowed() && state == null) requestPermissions(
            new String[] { Manifest.permission.CAMERA },
            CAMERA
        );
    }

    private boolean allowed() {
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] result) {
        super.onRequestPermissionsResult(code, permissions, result);
        if (code == CAMERA) startCamera();
    }

    private void startCamera() {
        if (!resumed || finished || reading) return;
        if (!allowed()) {
            permit.setVisibility(View.VISIBLE);
            hint.setText(Lang.t("未开启相机，仍可从相册选择二维码"));
            return;
        }
        permit.setVisibility(View.GONE);
        hint.setText(Lang.t("将栖云登录二维码放入框内"));
        camera.decodeSingle(result -> {
            if (!reading && resumed) complete(result.getText());
        });
        camera.resume();
    }

    @Override
    public void onResume() {
        super.onResume();
        resumed = true;
        startCamera();
    }

    @Override
    public void onPause() {
        resumed = false;
        camera.pause();
        super.onPause();
    }

    private void complete(String value) {
        if (finished || isDestroyed() || isFinishing()) return;
        finished = true;
        setResult(RESULT_OK, new Intent().putExtra("qr", value));
        finish();
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != IMAGE || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) return;
        reading = true;
        hint.setText(Lang.t("正在本机识别…"));
        new Thread(
            () -> {
                try {
                    String code = readImage(uri);
                    runOnUiThread(() -> complete(code));
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        if (isDestroyed()) return;
                        reading = false;
                        startCamera();
                        hint.setText(Lang.t("未识别到二维码，请选用清晰的原图"));
                    });
                }
            },
            "qiyun-read-qr"
        ).start();
    }

    private String readImage(Uri uri) throws Exception {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, opts);
        }
        if (opts.outWidth <= 0 || opts.outHeight <= 0) throw new IOException();
        opts.inSampleSize = 1;
        while (Math.max(opts.outWidth, opts.outHeight) / opts.inSampleSize > 2048) opts.inSampleSize *= 2;
        opts.inJustDecodeBounds = false;
        Bitmap bitmap;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            bitmap = BitmapFactory.decodeStream(in, null, opts);
        }
        if (bitmap == null) throw new IOException();
        int w = bitmap.getWidth(), h = bitmap.getHeight();
        int[] rgb = new int[w * h];
        bitmap.getPixels(rgb, 0, w, 0, 0, w, h);
        bitmap.recycle();
        LuminanceSource pixels = new RGBLuminanceSource(w, h, rgb);
        return new QRCodeReader()
            .decode(
                new BinaryBitmap(new HybridBinarizer(pixels)),
                Collections.singletonMap(DecodeHintType.TRY_HARDER, true)
            )
            .getText();
    }
}
