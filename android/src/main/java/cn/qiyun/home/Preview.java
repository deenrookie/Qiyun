package cn.qiyun.home;

import static cn.qiyun.home.Ui.*;

import android.app.PictureInPictureParams;
import android.graphics.*;
import android.graphics.drawable.*;
import android.media.ExifInterface;
import android.util.*;
import android.view.*;
import android.widget.*;
import androidx.viewpager.widget.*;
import java.io.*;
import java.util.*;
import okhttp3.*;
import org.json.*;

// One live pager. The controls stay anchored while only the media moves.
final class Preview {

    static final OkHttpClient HTTP = new OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build();
    final Gallery gallery;
    final Main m;
    final Client client;
    final FrameLayout stage;
    final ViewPager pager;
    final LinearLayout head, bottom;
    final TextView day, clock;
    final TextView motion, edit;
    final ImageView status, star, trashAction;
    final MediaActions actions;
    final SparseArray<Page> pages = new SparseArray<>();
    final int initialWidth, originalBars;
    final int initialOrientation;
    boolean landscape;
    int index;
    boolean showing = true, dirty;
    volatile boolean closed;
    Movie movie;

    Preview(Gallery g, Client c, int initial) {
        gallery = g;
        m = g.m;
        initialWidth = m.width();
        initialOrientation = m.getRequestedOrientation();
        originalBars = m.getWindow().getDecorView().getSystemUiVisibility();
        client = c;
        index = initial;
        stage = new FrameLayout(m);
        stage.setBackgroundColor(NIGHT);
        m.getWindow().setStatusBarColor(NIGHT);
        m.getWindow().setNavigationBarColor(NIGHT);
        stage.setClickable(true);
        pager = m.overlay(stage, new PhotoPager(), F, F, C, 0, 0);
        pager.setPageMargin(m.dp(10));
        pager.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        head = m.overlay(stage, m.row(), F, 74, Gravity.TOP, 0, 0);
        head.setBackground(
            new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] { 0xce000000, 0x99000000, 0x77000000, 0 }
            )
        );
        m.pad(head, 8, 0, 8, 0);
        m.fit(head, m.action("ChevronLeft", Lang.t("关闭"), 24, 46, LIGHT, v -> back()), 46, 46);
        LinearLayout title = m.flex(head, m.col(), W);
        title.setGravity(C);
        day = m.fit(title, m.single("", 16, LIGHT, true), W, 24);
        clock = m.fit(title, m.single("", 12, 0xffeeeae4, false), W, 17);
        edit = m.fit(head, m.single(Lang.t("编辑"), 14, SEA_LIGHT, true), 48, 46);
        edit.setGravity(C);
        m.click(edit, v -> {
            Page page = pages.get(index);
            if (page == null || page.displayed == null) {
                m.msg(Lang.t("请等待图片加载"));
                return;
            }
            if (movie != null) stopMovie();
            new PhotoEditor(this, page.displayed).open();
        });
        m.fit(
            head,
            m.action("Info", Lang.t("影像信息"), 22, 46, LIGHT, v -> gallery.details(item())),
            46,
            46
        );
        motion = m.overlay(
            stage,
            m.single(Lang.t("动态照片"), 13, LIGHT, true),
            90,
            36,
            Gravity.TOP | Gravity.RIGHT,
            14,
            76
        );
        motion.setBackground(m.box(0xb315292d, 18, 0x40ffffff));
        motion.setGravity(C);
        motion.setVisibility(View.GONE);
        m.click(motion, v -> {
            Page current = pages.get(index);
            if (current == null || current.video) return;
            if (movie != null) {
                stopMovie();
                motion.setText(Lang.t("动态照片"));
            } else {
                current.reset();
                movie = new Movie(this, current);
                motion.setText(Lang.t("静态照片"));
                controls(true);
            }
        });
        actions = new MediaActions(this);
        bottom = m.overlay(
            stage,
            m.new Glass(pager, true),
            Math.min(
                gallery.device.active ? 246 : 290,
                Math.round(m.width() / m.getResources().getDisplayMetrics().density) - 16
            ),
            56,
            Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL,
            0,
            16
        );
        m.pad(bottom, 7, 0, 7, 0);
        m.flex(bottom, m.action("Share2", Lang.t("分享"), 22, 48, LIGHT, v -> actions.share()), 48);
        if (!gallery.device.active) m.flex(
            bottom,
            m.action("Download", Lang.t("下载原件到本地"), 22, 48, SEA_LIGHT, v -> {
                pause();
                m.downloads.ask(Collections.singletonList(item()));
            }),
            48
        );
        star = m.flex(bottom, m.action("Heart", Lang.t("收藏"), 22, 48, LIGHT, v -> favorite()), 48);
        status = m.flex(
            bottom,
            m.action("Cloud", Lang.t("云端备份状态"), 23, 48, SUN, v -> actions.backup()),
            48
        );
        trashAction = m.flex(
            bottom,
            m.action("Trash2", Lang.t("删除"), 21, 48, LIGHT, v -> actions.trash()),
            48
        );
        pager.addOnPageChangeListener(
            new ViewPager.SimpleOnPageChangeListener() {
                public void onPageScrolled(int i, float fraction, int pixels) {
                    bottom.postInvalidateOnAnimation();
                }
            }
        );
    }

    JSONObject item() {
        return gallery.photos.get(index);
    }

    void open() {
        pager.setAdapter(
            new PagerAdapter() {
                public int getCount() {
                    return gallery.photos.size();
                }

                public int getItemPosition(Object page) {
                    return ((Page) page).pos;
                }

                public boolean isViewFromObject(View v, Object o) {
                    return v == o;
                }

                public Object instantiateItem(ViewGroup parent, int pos) {
                    Page page = new Page(pos);
                    pages.put(pos, page);
                    parent.addView(page);
                    return page;
                }

                public void destroyItem(ViewGroup parent, int pos, Object obj) {
                    ((Page) obj).dispose();
                    pages.remove(pos);
                    parent.removeView((Page) obj);
                }
            }
        );
        pager.setCurrentItem(index, false);
        pager.addOnPageChangeListener(
            new ViewPager.SimpleOnPageChangeListener() {
                public void onPageSelected(int pos) {
                    index = pos;
                    update();
                }

                public void onPageScrollStateChanged(int state) {
                    if (state == ViewPager.SCROLL_STATE_IDLE) activate();
                }
            }
        );
        m.overlay(m.root, stage, F, F, C, 0, 0);
        update();
        stage.setAlpha(0);
        stage.animate().alpha(1).setDuration(155).start();
        pager.post(this::activate);
    }

    void showStatus() {
        if (closed) return;
        int state = gallery.device.markers.state(item());
        boolean saved = state == LocalFiles.SAVED, missing = state == LocalFiles.MISSING;
        status.setImageResource(
            saved ? R.drawable.i_cloud : missing ? R.drawable.i_cloudupload : R.drawable.i_cloudalert
        );
        status.setColorFilter(saved ? SUN : missing ? SEA_LIGHT : 0xffc8d2d2);
        status.setContentDescription(
            saved ? Lang.t("已备份到云端") : missing ? Lang.t("未备份，点击备份") : Lang.t("待核对，点击重试")
        );
    }

    void extended(int shift) {
        if (shift != 0) {
            index += shift;
            ArrayList<Page> old = new ArrayList<>();
            for (int i = 0; i < pages.size(); i++) old.add(pages.valueAt(i));
            pages.clear();
            for (Page page : old) {
                page.pos += shift;
                pages.put(page.pos, page);
            }
        }
        pager.getAdapter().notifyDataSetChanged();
        if (pager.getCurrentItem() != index) pager.setCurrentItem(index, false);
        update();
    }

    void update() {
        long time = gallery.time(item());
        day.setText(date(time, Lang.t("yyyy年M月d日")));
        clock.setText(
            date(time, "HH:mm") +
            "   ·   " +
            (gallery.skip + index + 1) +
            " / " +
            (gallery.isContinuous() ? gallery.total : gallery.photos.size() + gallery.skip)
        );
        boolean owned = gallery.device.active || item().optBoolean("mine", true);
        edit.setVisibility(
            owned &&
                !gallery.device.active &&
                !item().optBoolean("lite") &&
                item().optString("kind").equals("image")
                ? View.VISIBLE
                : View.GONE
        );
        star.setVisibility(owned ? View.VISIBLE : View.GONE);
        status.setVisibility(owned ? View.VISIBLE : View.GONE);
        trashAction.setVisibility(owned ? View.VISIBLE : View.GONE);
        boolean liked = item().optBoolean("star");
        star.setContentDescription(liked ? Lang.t("取消收藏") : Lang.t("收藏"));
        star.setColorFilter(liked ? SUN : LIGHT);
        star.setImageResource(liked ? R.drawable.heart_filled : R.drawable.i_heart);
        showStatus();
        if (movie != null && movie.page.pos != index) stopMovie();
        syncMotion();
        gallery.near(index);
    }

    void syncMotion() {
        JSONObject meta = item().optJSONObject("meta");
        boolean has =
            item().optString("motionId", "").matches("[a-f0-9]{64}") ||
            (meta != null && meta.optBoolean("motion"));
        motion.setText(movie == null ? Lang.t("动态照片") : Lang.t("静态照片"));
        motion.setVisibility(has && showing && !landscape ? View.VISIBLE : View.GONE);
    }

    void activate() {
        if (closed) return;
        Page current = pages.get(index);
        if (current == null) return;
        for (int i = 0; i < pages.size(); i++) {
            Page page = pages.valueAt(i);
            if (page != current) page.reset();
        }
        if (!current.video) current.load(true);
        else if (movie == null) {
            movie = new Movie(this, current);
            controls(true);
        }
    }

    void favorite() {
        JSONObject f = item();
        if (gallery.device.active) {
            gallery.device.like(f);
            dirty = true;
            update();
            return;
        }
        star.setEnabled(false);
        gallery.request(
            (c, g) -> {
                try {
                    c.call(new JSONObject().put("action", "star").put("id", f.optString("id")));
                    gallery.ui(g, () -> {
                        try {
                            f.put("star", !f.optBoolean("star"));
                        } catch (JSONException ignored) {}
                        dirty = true;
                        if (!closed) update();
                        else if (gallery.canScale()) gallery.render();
                    });
                } finally {
                    gallery.ui(g, () -> star.setEnabled(true));
                }
            },
            null
        );
    }

    void back() {
        if (landscape) fullscreen(false);
        else close();
    }

    void fullscreen(boolean on) {
        if (movie == null || on == landscape) return;
        landscape = on;
        movie.expand.setImageResource(on ? R.drawable.i_minimize2 : R.drawable.i_maximize2);
        movie.expand.setContentDescription(on ? Lang.t("退出横屏全屏") : Lang.t("横屏全屏"));
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) movie.panel.getLayoutParams();
        p.bottomMargin = m.dp(on ? 12 : 80);
        movie.panel.setLayoutParams(p);
        m.setRequestedOrientation(
            on ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE : initialOrientation
        );
        if (!closed) controls(true);
    }

    void controls(boolean show) {
        showing = show && !m.isInPictureInPictureMode();
        m
            .getWindow()
            .getDecorView()
            .setSystemUiVisibility(
                (showing && !landscape) || m.isInPictureInPictureMode()
                    ? 0
                    : View.SYSTEM_UI_FLAG_FULLSCREEN |
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION |
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            );
        fade(head);
        syncMotion();
        if (landscape) {
            bottom.animate().cancel();
            bottom.setVisibility(View.INVISIBLE);
        } else fade(bottom);
        if (movie != null) {
            fade(movie.panel);
            movie.autoHide();
        }
    }

    void fade(View view) {
        view.animate().cancel();
        if (showing) view.setVisibility(View.VISIBLE);
        view
            .animate()
            .alpha(showing ? 1f : 0f)
            .setDuration(155)
            .withEndAction(() -> {
                if (!showing) view.setVisibility(View.INVISIBLE);
            })
            .start();
    }

    void pip(boolean pip) {
        if (movie == null) return;
        controls(!pip);
    }

    void enterPip() {
        if (
            movie == null || !m.getPackageManager().hasSystemFeature("android.software.picture_in_picture")
        ) return;
        try {
            android.view.View view = movie.surface.getVideoSurfaceView();
            int w = view.getWidth(), h = view.getHeight();
            Rational ratio = w > 0 && h > 0 && w < h * 2.39 && h < w * 2.39
                ? new Rational(w, h)
                : new Rational(16, 9);
            if (
                !m.enterPictureInPictureMode(
                    new PictureInPictureParams.Builder().setAspectRatio(ratio).build()
                )
            ) m.msg(Lang.t("请在系统设置中允许画中画"));
        } catch (RuntimeException ex) {
            m.msg(Lang.t("设备暂不支持画中画"));
        }
    }

    void pause() {
        if (movie != null) movie.player.pause();
    }

    void stopMovie() {
        if (movie != null) {
            if (landscape) fullscreen(false);
            movie.close();
            movie = null;
        }
    }

    void close() {
        if (closed) return;
        closed = true;
        m.getWindow().setStatusBarColor(PAPER);
        m.getWindow().setNavigationBarColor(PAPER);
        m.getWindow().getDecorView().setSystemUiVisibility(originalBars);
        stopMovie();
        pager.setAdapter(null);
        m.root.removeView(stage);
        gallery.deck = null;
        if (gallery.isContinuous() && !m.isDestroyed()) gallery.reveal(index, m.dp(70));
        if (!m.isDestroyed()) gallery.device.updateAlbums();
        if ((dirty || initialWidth != m.width()) && gallery.canScale() && !m.isDestroyed()) gallery.render();
    }

    // Feed the dominant axis into the same pager so both directions share its
    // velocity tracking, edge limits, adjacent pages and settle animation.
    final class PhotoPager extends ViewPager {

        final int slop;
        float downX, downY;
        boolean vertical, deciding, moving;

        PhotoPager() {
            super(Preview.this.m);
            slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
            setPageTransformer(false, this::transform, LAYER_TYPE_NONE);
            addOnPageChangeListener(
                new SimpleOnPageChangeListener() {
                    @Override
                    public void onPageScrollStateChanged(int state) {
                        moving = state != SCROLL_STATE_IDLE;
                    }
                }
            );
        }

        float fittedExtent(Page page, float full) {
            if (page == null || page.video) return full;
            Drawable image = page.image.getDrawable();
            if (image == null) return full;
            float w = image.getIntrinsicWidth(), h = image.getIntrinsicHeight();
            if (w <= 0 || h <= 0) return full;
            return (vertical ? h : w) * Math.min(getWidth() / w, getHeight() / h);
        }

        void transform(View child, float position) {
            Page page = (Page) child;
            float full = vertical ? getHeight() : getWidth();
            float x = position * getWidth();
            float t = x / Math.max(1, getWidth() + getPageMargin());
            float distance = t * (full + getPageMargin());
            // Bring the actual image edges together halfway through a drag.
            // Ease back to full page spacing offscreen so adjacent pages stay hidden.
            if (Math.abs(t) < 1 && !page.video) {
                Page other = pages.get(page.pos + (t > 0 ? -1 : 1));
                if (other != null && !other.video) {
                    float pitch = (fittedExtent(page, full) + fittedExtent(other, full)) / 2;
                    float outer = Math.max(0, 2 * Math.abs(t) - 1);
                    distance -= t * (full - pitch) * (1 - outer * outer);
                }
            }
            child.setTranslationX((vertical ? 0 : distance) - x);
            child.setTranslationY(vertical ? distance : 0);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                downX = e.getX();
                downY = e.getY();
                deciding = !moving && !landscape && !item().optString("kind").equals("video");
                if (!moving) vertical = false;
            }
            if (e.getPointerCount() > 1) {
                deciding = false;
                return false;
            }
            if (deciding && e.getActionMasked() == MotionEvent.ACTION_MOVE) {
                float dx = Math.abs(e.getX() - downX), dy = Math.abs(e.getY() - downY);
                if (Math.max(dx, dy) < slop) return false;
                vertical = dy > dx;
                deciding = false;
            }
            return route(e, true);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (vertical && e.getPointerCount() > 1) return true;
            return route(e, false);
        }

        boolean route(MotionEvent e, boolean intercept) {
            if (!vertical) return intercept ? super.onInterceptTouchEvent(e) : super.onTouchEvent(e);
            // Only the pager sees mapped coordinates. Children keep the real
            // coordinates for double tap, pinch, zoomed pan and media controls.
            // VelocityTracker reads raw coordinates, so an offset on the
            // original event would lose the speed of short vertical flicks.
            float distance = ((e.getY() - downY) * getWidth()) / Math.max(1, getHeight());
            MotionEvent mapped = MotionEvent.obtain(
                e.getDownTime(),
                e.getEventTime(),
                e.getActionMasked(),
                downX + distance,
                downY,
                e.getMetaState()
            );
            try {
                return intercept ? super.onInterceptTouchEvent(mapped) : super.onTouchEvent(mapped);
            } finally {
                mapped.recycle();
            }
        }
    }

    final class Page extends FrameLayout {

        int pos;
        final boolean video;
        final JSONObject data;
        final ImageView image;
        final String id;
        final ProgressBar progress;
        final TextView retry;
        volatile Call task;
        boolean requested;

        Page(int position) {
            super(Preview.this.m);
            pos = position;
            data = gallery.photos.get(pos);
            video = data.optString("kind").equals("video");
            id = data.optString("id");
            image = m.overlay(this, new ImageView(m), F, F, C, 0, 0);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            image.setContentDescription(data.optString("name"));
            progress = m.overlay(this, new ProgressBar(m), 32, 32, C, 0, 0);
            retry = m.overlay(
                this,
                m.button(Lang.t("加载失败 · 重试"), false, v -> load(true)),
                150,
                44,
                C,
                0,
                0
            );
            retry.setVisibility(GONE);
            Bitmap thumb = gallery.cache.get(id);
            if (thumb != null) image.setImageBitmap(thumb);
            progress.setVisibility(thumb == null ? VISIBLE : GONE);
            if (!video && thumb == null && pos != index) load(false);
            if (video) progress.setVisibility(GONE);
            gestures();
        }

        void load(boolean full) { load(full, true); }

        void load(boolean full, boolean allowPreview) {
            if (full && requested) return;
            requested = full;
            retry.setVisibility(GONE);
            if (image.getDrawable() == null) progress.setVisibility(VISIBLE);
            if (gallery.device.active) {
                readLocal(full);
                return;
            }
            if (!id.matches("[0-9a-f]{64}")) return;
            if (task != null) task.cancel();
            JSONObject meta = data.optJSONObject("meta");
            int max = meta == null ? 0 : Math.max(meta.optInt("width"), meta.optInt("height"));
            boolean display = full && data.optBoolean("special");
            boolean preview = full && allowPreview && data.optBoolean("coverV1") && !data.optBoolean("lite") &&
                data.optLong("size") > 524288 && data.optString("name").toLowerCase(Locale.ROOT).matches(".*\\.(jpe?g|png|bmp|webp)");
            boolean original = !preview && (display || (full && max > 0 && max <= 20000));
            Call call = HTTP.newCall(
                new Request.Builder()
                    .url(
                        client.base +
                        (preview ? "/preview/" + id : display ? "/media/" + id + "/display" : (original ? "/file/" : "/thumb/") + id)
                    )
                    .header("Authorization", "Bearer " + client.token)
                    .build()
            );
            task = call;
            call.enqueue(
                new Callback() {
                    public void onFailure(Call c, IOException ex) {
                        m.runOnUiThread(() -> {
                            if (task != c || closed) return;
                            requested = false;
                            progress.setVisibility(GONE);
                            if (preview) load(true, false);
                            else if (full) retry.setVisibility(VISIBLE);
                        });
                    }

                    public void onResponse(Call c, Response response) {
                        try (Response r = response) {
                            if (!r.isSuccessful()) throw new IOException();
                            BitmapFactory.Options options = new BitmapFactory.Options();
                            options.inSampleSize = 1;
                            while (original && max / options.inSampleSize > 2048) options.inSampleSize *= 2;
                            int rotation = 0;
                            boolean flip = false;
                            BufferedInputStream in = new BufferedInputStream(r.body().byteStream());
                            if (
                                original &&
                                data.optString("name").toLowerCase(Locale.ROOT).matches(".*\\.jpe?g")
                            ) {
                                in.mark(1024 * 1024);
                                try {
                                    ExifInterface exif = new ExifInterface(in);
                                    int o = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
                                    rotation = o == 3 || o == 4
                                        ? 180
                                        : o == 5 || o == 6 ? 90 : o == 7 || o == 8 ? 270 : 0;
                                    flip = o == 2 || o == 4 || o == 5 || o == 7;
                                } catch (IOException ignored) {}
                                in.reset();
                            }
                            Bitmap decoded = BitmapFactory.decodeStream(in, null, options);
                            if (decoded == null) throw new IOException();
                            Matrix transform = new Matrix();
                            transform.setRotate(rotation);
                            if (flip) transform.postScale(-1, 1);
                            Bitmap result = transform.isIdentity()
                                ? decoded
                                : Bitmap.createBitmap(
                                    decoded,
                                    0,
                                    0,
                                    decoded.getWidth(),
                                    decoded.getHeight(),
                                    transform,
                                    true
                                );
                            if (!original && !preview) gallery.cache.put(id, result);
                            m.runOnUiThread(() -> {
                                if (task != c || closed) return;
                                showingPreview = preview && max > 0 && max <= 20000;
                                showBitmap(result);
                                if (image.getScaleX() > 1.01f) refine();
                            });
                        } catch (IOException | RuntimeException ex) {
                            onFailure(c, new IOException(ex));
                        }
                    }
                }
            );
        }

        Bitmap displayed;
        boolean showingPreview;

        void refine() {
            if (!showingPreview) return;
            showingPreview = false;
            requested = false;
            load(true, false);
        }

        void showBitmap(Bitmap result) {
            displayed = result;
            bottom.postInvalidateDelayed(160);
            progress.setVisibility(GONE);
            Drawable prior = image.getDrawable();
            if (prior == null) {
                image.setAlpha(0f);
                image.setImageBitmap(result);
                image.animate().alpha(1f).setDuration(135).start();
            } else {
                // Keep the preview visible throughout the transition to full resolution.
                TransitionDrawable blend = new TransitionDrawable(
                    new Drawable[] { prior, new BitmapDrawable(getResources(), result) }
                );
                image.setImageDrawable(blend);
                blend.startTransition(145);
            }
        }

        private java.util.concurrent.Future<?> localLoad;
        private int revision;

        void readLocal(boolean full) {
            if (localLoad != null) localLoad.cancel(true);
            int ticket = ++revision;
            localLoad = gallery.device.io.submit(() -> {
                try {
                    Bitmap result = DevicePhotos.read(m.getContentResolver(), data, full);
                    m.runOnUiThread(() -> {
                        if (closed || ticket != revision) return;
                        if (!full) gallery.cache.put(id, result);
                        showBitmap(result);
                    });
                } catch (Exception e) {
                    m.runOnUiThread(() -> {
                        if (closed || ticket != revision) return;
                        requested = false;
                        progress.setVisibility(GONE);
                        if (full) retry.setVisibility(VISIBLE);
                    });
                }
            });
        }

        void dispose() {
            revision++;
            if (localLoad != null) localLoad.cancel(true);
            Call call = task;
            task = null;
            if (call != null) call.cancel();
            displayed = null;
            image.setImageDrawable(null);
        }

        void reset() {
            image.animate().cancel();
            image.setScaleX(1);
            image.setScaleY(1);
            image.setTranslationX(0);
            image.setTranslationY(0);
            // Use View alpha, not ImageView's integer range of 0..255.
            image.setAlpha(1f);
        }

        float bound(float x, float extent) {
            return Math.max(-extent, Math.min(0, x));
        }

        void gestures() {
            image.setPivotX(0);
            image.setPivotY(0);
            ScaleGestureDetector scale = new ScaleGestureDetector(
                m,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    public boolean onScale(ScaleGestureDetector s) {
                        if (video) return false;
                        image.animate().cancel();
                        float before = image.getScaleX(), after = Math.max(
                            1,
                            Math.min(5, before * s.getScaleFactor())
                        );
                        float x =
                            s.getFocusX() - ((s.getFocusX() - image.getTranslationX()) * after) / before;
                        float y =
                            s.getFocusY() - ((s.getFocusY() - image.getTranslationY()) * after) / before;
                        image.setTranslationX(bound(x, getWidth() * (after - 1)));
                        image.setTranslationY(bound(y, getHeight() * (after - 1)));
                        if (after > 1.01f) refine();
                        image.setScaleX(after);
                        image.setScaleY(after);
                        return true;
                    }
                }
            );
            scale.setQuickScaleEnabled(false);
            GestureDetector touch = new GestureDetector(
                m,
                new GestureDetector.SimpleOnGestureListener() {
                    public boolean onDown(MotionEvent e) {
                        return true;
                    }

                    public boolean onSingleTapConfirmed(MotionEvent e) {
                        if (!closed && pos == index) controls(!showing);
                        return true;
                    }

                    public boolean onDoubleTap(MotionEvent e) {
                        if (video) {
                            if (movie != null) movie.toggle();
                            return true;
                        }
                        float s = image.getScaleX() > 1.01f ? 1 : 2.3f;
                        if (s > 1) refine();
                        image
                            .animate()
                            .scaleX(s)
                            .scaleY(s)
                            .translationX((1 - s) * e.getX())
                            .translationY((1 - s) * e.getY())
                            .setDuration(210)
                            .start();
                        return true;
                    }

                    public boolean onScroll(MotionEvent start, MotionEvent end, float dx, float dy) {
                        if (scale.isInProgress() || image.getScaleX() <= 1) return false;
                        float k = image.getScaleX() - 1;
                        image.setTranslationX(bound(image.getTranslationX() - dx, k * getWidth()));
                        image.setTranslationY(bound(image.getTranslationY() - dy, k * getHeight()));
                        return true;
                    }

                    public boolean onFling(MotionEvent a, MotionEvent b, float vx, float vy) {
                        if (
                            !video ||
                            a == null ||
                            image.getScaleX() > 1.01f ||
                            Math.abs(vy) <= Math.abs(vx) ||
                            Math.abs(a.getY() - b.getY()) < m.dp(56)
                        ) return false;
                        if (vy < 0) gallery.details(data);
                        else back();
                        return true;
                    }
                }
            );
            setOnTouchListener((v, e) -> {
                if (
                    landscape || e.getPointerCount() > 1 || image.getScaleX() > 1.01f
                ) requestDisallowInterceptTouchEvent(true);
                scale.onTouchEvent(e);
                touch.onTouchEvent(e);
                return true;
            });
        }
    }
}
