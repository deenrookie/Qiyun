package cn.qiyun.home;

import android.graphics.*;
import android.view.*;
import java.io.*;
import java.util.*;
import org.json.*;

// Equirectangular Natural Earth polygons and local EXIF locations. No tile service.
final class Atlas extends View {

    interface Pick {
        void open(List<JSONObject> rows, String title);
    }

    private final Main m;
    private final Pick pick;
    private static Path land;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final ScaleGestureDetector scale;
    private final GestureDetector touch;
    private final List<Spot> pins = new ArrayList<>();
    private final List<Spot> visible = new ArrayList<>();
    private float lastZoom;
    private float z = 1, x, y;

    private static class Spot {

        final List<JSONObject> photos = new ArrayList<>();
        final float lat, lon;
        float sx, sy;

        Spot(double a, double b) {
            lat = (float) a;
            lon = (float) b;
        }
    }

    Atlas(Main main, List<JSONObject> list, Pick callback) {
        super(main);
        m = main;
        pick = callback;
        setBackground(m.fade(0xffe0efeb, 0xffcce2df, 19));
        setClipToOutline(true);
        setContentDescription(Lang.t("拍摄足迹，拖动或双指缩放，点击标记浏览"));
        if (land == null) {
            land = new Path();
            land.setFillType(Path.FillType.EVEN_ODD);
            try (
                BufferedReader input = new BufferedReader(
                    new InputStreamReader(m.getAssets().open("land.js"))
                )
            ) {
                String s = input.readLine();
                java.util.regex.Matcher it = java.util.regex.Pattern.compile(
                    "([ML])([0-9]+) ([0-9]+)"
                ).matcher(s);
                float previous = -1, first = 0;
                while (it.find()) {
                    float a = Integer.parseInt(it.group(2)), b = Integer.parseInt(it.group(3));
                    if ("M".equals(it.group(1))) {
                        land.close();
                        land.moveTo(a, b);
                        first = a;
                    } else if (Math.abs(previous - a) > 1800) {
                        // Wrap contours at the date line, instead of drawing across the ocean.
                        if (b > 1650) {
                            land.lineTo(3600, 1800);
                            land.lineTo(first, 1800);
                            land.lineTo(a, b);
                        } else {
                            land.close();
                            land.moveTo(a, b);
                        }
                    } else land.lineTo(a, b);
                    previous = a;
                }
                land.close();
            } catch (IOException ignored) {}
        }
        Map<String, Spot> bins = new LinkedHashMap<>();
        for (JSONObject photo : list) {
            JSONObject meta = photo.optJSONObject("meta");
            if (meta == null || !meta.has("lat") || !meta.has("lon")) continue;
            double a = meta.optDouble("lat"), b = meta.optDouble("lon");
            String key = Math.round(a * 10) + "/" + Math.round(b * 10);
            bins.computeIfAbsent(key, k -> new Spot(a, b)).photos.add(photo);
        }
        pins.addAll(bins.values());
        scale = new ScaleGestureDetector(
            m,
            new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                public boolean onScale(ScaleGestureDetector d) {
                    zoom(d.getScaleFactor(), d.getFocusX(), d.getFocusY());
                    return true;
                }
            }
        );
        touch = new GestureDetector(
            m,
            new GestureDetector.SimpleOnGestureListener() {
                public boolean onDown(MotionEvent e) {
                    return true;
                }

                public boolean onDoubleTap(MotionEvent e) {
                    zoom(z < 8 ? 2 : 0, e.getX(), e.getY());
                    return true;
                }

                public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) {
                    if (!scale.isInProgress()) {
                        x -= dx;
                        y -= dy;
                        limit();
                    }
                    return true;
                }

                public boolean onSingleTapConfirmed(MotionEvent e) {
                    Spot best = null;
                    float min = m.dp(22);
                    for (Spot pin : visible) {
                        float dist = (float) Math.hypot(pin.sx - e.getX(), pin.sy - e.getY());
                        if (dist < min) {
                            min = dist;
                            best = pin;
                        }
                    }
                    if (best != null) {
                        if (best.photos.size() > 1 && z < 24 && containsSeparatePins(best)) {
                            x = getWidth() / 2f - best.sx + x;
                            y = getHeight() / 2f - best.sy + y;
                            zoom(5, getWidth() / 2f, getHeight() / 2f);
                        } else pick.open(
                            best.photos,
                            String.format(Locale.ROOT, "%.2f°, %.2f°", best.lat, best.lon)
                        );
                    }
                    return true;
                }
            }
        );
    }

    void zoom(float factor, float cx, float cy) {
        float old = z;
        z = Math.max(1, Math.min(24, z * factor));
        x = (x * z) / old + (cx - getWidth() / 2f) * (1 - z / old);
        y = (y * z) / old + (cy - getHeight() / 2f) * (1 - z / old);
        limit();
    }

    void limit() {
        float mx = getWidth() * (z - 1) * .5f, my = getHeight() * (z - 1) * .5f;
        x = Math.min(mx, Math.max(-mx, x));
        y = Math.min(my, Math.max(-my, y));
        invalidate();
    }

    public boolean onTouchEvent(MotionEvent e) {
        getParent().requestDisallowInterceptTouchEvent(e.getPointerCount() > 1 || z > 1);
        scale.onTouchEvent(e);
        touch.onTouchEvent(e);
        return true;
    }

    boolean containsSeparatePins(Spot s) {
        for (Spot pin : pins) if (pin.lat == s.lat && pin.lon == s.lon) return (
            pin.photos.size() != s.photos.size()
        );
        return false;
    }

    void group(int w, int h) {
        visible.clear();
        for (Spot spot : pins) {
            Spot same = null;
            for (Spot existing : visible) if (
                Math.hypot(
                    ((existing.lon - spot.lon) * w * z) / 360,
                    ((existing.lat - spot.lat) * h * z) / 180
                ) <
                m.dp(27)
            ) {
                same = existing;
                break;
            }
            if (same == null) {
                same = new Spot(spot.lat, spot.lon);
                visible.add(same);
            }
            same.photos.addAll(spot.photos);
        }
        lastZoom = z;
    }

    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        c.save();
        c.translate(w * .5f + x, h * .5f + y);
        c.scale((w * z) / 3600, (h * z) / 1800);
        c.translate(-1800, -900);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xff83b5b5);
        c.drawPath(land, p);
        p.setColor(0xff61999b);
        p.setStrokeWidth(2 / z);
        p.setStyle(Paint.Style.STROKE);
        c.drawPath(land, p);
        c.restore();
        p.setStyle(Paint.Style.FILL);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(m.dp(12));
        p.setTypeface(Typeface.DEFAULT_BOLD);
        if (lastZoom != z) group(w, h);
        for (Spot pin : visible) {
            pin.sx = w * .5f + x + (pin.lon * w * z) / 360;
            pin.sy = h * .5f + y - (pin.lat * h * z) / 180;
            p.setColor(0x55ed8d52);
            c.drawCircle(pin.sx, pin.sy, m.dp(17), p);
            p.setColor(Ui.SUN);
            c.drawCircle(pin.sx, pin.sy, m.dp(12), p);
            p.setColor(0xff96481e);
            c.drawText("" + pin.photos.size(), pin.sx, pin.sy + m.dp(4), p);
        }
        p.setColor(Ui.TEXT);
        p.setTextAlign(Paint.Align.LEFT);
        c.drawText(Lang.count(pins.size(), " 处足迹"), m.dp(14), h - m.dp(14), p);
    }
}
