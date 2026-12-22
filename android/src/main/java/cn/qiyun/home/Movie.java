package cn.qiyun.home;

import static cn.qiyun.home.Ui.*;

import android.content.res.ColorStateList;
import android.view.*;
import android.widget.*;
import androidx.media3.common.*;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.ui.PlayerView;
import java.util.*;

final class Movie implements Player.Listener {

    final Preview deck;
    final Preview.Page page;
    final Main m;
    final ExoPlayer player;
    final PlayerView surface;
    final LinearLayout panel;
    final SeekBar seek;
    final TextView time, speed, error;
    final ImageView play, expand;
    boolean scrubbing, released;
    int rate;
    final float[] rates = { 1, 1.25f, 1.5f, 2, .75f };
    final Runnable hide = () -> hideControls();
    final Runnable tick = new Runnable() {
        public void run() {
            if (released) return;
            long duration = player.getDuration();
            if (!scrubbing) {
                long pos = player.getCurrentPosition();
                seek.setProgress(duration > 0 ? (int) ((pos * 10000) / duration) : 0);
                time.setText(stamp(pos) + " / " + stamp(duration));
            }
            seek.setEnabled(duration > 0 && player.isCurrentMediaItemSeekable());
            seek.setSecondaryProgress(player.getBufferedPercentage() * 100);
            panel.postDelayed(this, 320);
        }
    };

    Movie(Preview preview, Preview.Page target) {
        deck = preview;
        page = target;
        m = deck.m;
        surface = m.overlay(page, new PlayerView(m), F, F, C, 0, 0);
        surface.setUseController(false);
        surface.setClickable(false);
        surface.setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING);
        surface.setKeepContentOnPlayerReset(false);
        page.image.bringToFront();
        error = m.overlay(
            page,
            m.button(Lang.t("无法播放 · 点击重试"), false, v -> retry()),
            230,
            46,
            C,
            0,
            0
        );
        error.setVisibility(View.GONE);
        panel = m.overlay(deck.stage, m.col(), F, W, Gravity.BOTTOM, 0, 80);
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) panel.getLayoutParams();
        params.leftMargin = params.rightMargin = m.dp(14);
        panel.setBackground(m.box(0xd810191f, 23, 0x27ffffff));
        m.pad(panel, 10, 3, 10, 4);
        seek = m.add(panel, new SeekBar(m), 30, 0);
        seek.setMax(10000);
        seek.setThumbTintList(ColorStateList.valueOf(LIGHT));
        seek.setProgressTintList(ColorStateList.valueOf(SEA_LIGHT));
        seek.setSecondaryProgressTintList(ColorStateList.valueOf(0x77ffffff));
        LinearLayout row = m.add(panel, m.row(), 40, 0);
        play = m.fit(row, m.action("Play", Lang.t("播放"), 21, 40, LIGHT, v -> toggle()), 40, 40);
        time = m.flex(row, m.single("00:00 / --:--", 12, LIGHT, false), F);
        time.setAutoSizeTextTypeUniformWithConfiguration(9, 12, 1, 2);
        quality = m.fit(row, m.single(Lang.t("原画"), 12, SEA_LIGHT, true), 46, 40);
        quality.setContentDescription(Lang.t("切换视频画质"));
        quality.setGravity(C);
        if (page.video && page.data.optBoolean("transcode")) m.click(quality, v -> showQuality());
        else quality.setVisibility(View.GONE);
        speed = m.fit(row, m.single("1×", 14, LIGHT, true), 52, 40);
        speed.setGravity(C);
        speed.setContentDescription(Lang.t("切换倍速"));
        m.click(speed, v -> {
            rate = (rate + 1) % rates.length;
            playerSpeed();
            autoHide();
        });
        if (m.getPackageManager().hasSystemFeature("android.software.picture_in_picture")) {
            m.fit(
                row,
                m.action("PictureInPicture2", Lang.t("画中画"), 19, 40, LIGHT, v -> deck.enterPip()),
                40,
                40
            );
        }
        expand = m.fit(
            row,
            m.action("Maximize2", Lang.t("横屏全屏"), 20, 42, LIGHT, v -> deck.fullscreen(!deck.landscape)),
            42,
            42
        );
        player = new ExoPlayer.Builder(m).build();
        player.setAudioAttributes(AudioAttributes.DEFAULT, true);
        player.setHandleAudioBecomingNoisy(true);
        surface.setPlayer(player);
        player.addListener(this);
        seek.setOnSeekBarChangeListener(
            new SeekBar.OnSeekBarChangeListener() {
                public void onStartTrackingTouch(SeekBar b) {
                    scrubbing = true;
                    panel.removeCallbacks(hide);
                }

                public void onProgressChanged(SeekBar b, int value, boolean user) {
                    if (user) {
                        long d = player.getDuration();
                        time.setText(stamp((d * value) / 10000) + " / " + stamp(d));
                        if (!scrubbing && d > 0) player.seekTo((d * value) / 10000);
                    }
                }

                public void onStopTrackingTouch(SeekBar b) {
                    scrubbing = false;
                    long d = player.getDuration();
                    if (d > 0) player.seekTo((d * b.getProgress()) / 10000);
                    autoHide();
                }
            }
        );
        // Only this authenticated object can be fetched. Never follow redirects or switch origins.

        data.setDefaultRequestProperties(
            Collections.singletonMap("Authorization", "Bearer " + deck.client.token)
        );
        if (page.id.matches("[0-9a-f]{64}")) {
            String pair = page.data.optString("motionId", "");
            source(
                page.video
                    ? "/file/" + page.id
                    : pair.matches("[a-f0-9]{64}") ? "/file/" + pair : "/media/" + page.id + "/motion",
                true
            );
        }
        panel.post(tick);
    }

    final OkHttpDataSource.Factory data = new OkHttpDataSource.Factory(Preview.HTTP);
    final TextView quality;
    volatile int revision;

    void source(String path, boolean initial) {
        long pos = initial ? 0 : player.getCurrentPosition();
        boolean play = initial || player.getPlayWhenReady();
        MediaItem item = MediaItem.fromUri(deck.client.base + path);
        player.setMediaSource(new ProgressiveMediaSource.Factory(data).createMediaSource(item), pos);
        error.setVisibility(View.GONE);
        player.prepare();
        player.setPlayWhenReady(play);
    }

    void showQuality() {
        panel.removeCallbacks(hide);
        LinearLayout p = m.col();
        m.label(p, Lang.t("视频画质"), 20, TEXT, true, 0);
        android.app.Dialog dialog = m.sheet(p);
        for (String label : new String[] { Lang.t("自动"), Lang.t("原画"), "1080p", "720p" }) {
            String tip = label.equals(Lang.t("自动"))
                ? Lang.t("计费网络选 720p，其他网络选 1080p")
                : label.equals(Lang.t("原画")) ? Lang.t("直接播放原件") : Lang.t("首次需等待本地服务器转码");
            m.option(p, "Film", label, tip, v -> {
                dialog.dismiss();
                choose(label);
            });
        }
        dialog.setOnDismissListener(v -> autoHide());
    }

    void choose(String label) {
        final int token = ++revision;
        if (label.equals(Lang.t("原画"))) {
            quality.setText(label);
            source("/file/" + page.id, false);
            return;
        }
        String mode = label.equals(Lang.t("自动"))
            ? (m.getSystemService(android.net.ConnectivityManager.class).isActiveNetworkMetered()
                    ? "720"
                    : "1080")
            : label.replace("p", "");
        quality.setText(Lang.t("准备中"));
        deck.gallery.io.execute(() -> {
            try {
                while (revision == token) {
                    org.json.JSONObject result = deck.client.call(
                        new org.json.JSONObject()
                            .put("action", "prepareMedia")
                            .put("id", page.id)
                            .put("quality", mode)
                    );
                    if (result.optBoolean("ready")) {
                        m.runOnUiThread(() -> {
                            if (revision != token || released) return;
                            quality.setText(label);
                            source("/media/" + page.id + "/" + mode, false);
                        });
                        return;
                    }
                    Thread.sleep(1500);
                }
            } catch (Exception e) {
                m.runOnUiThread(() -> {
                    if (revision != token || released) return;
                    quality.setText(Lang.t("原画"));
                    m.msg(Backup.reason(e));
                    source("/file/" + page.id, false);
                });
            }
        });
    }

    void retry() {
        error.setVisibility(View.GONE);
        player.prepare();
        player.play();
    }

    void playerSpeed() {
        player.setPlaybackSpeed(rates[rate]);
        speed.setText(Float.toString(rates[rate]).replace(".0", "") + "×");
    }

    static String stamp(long ms) {
        if (ms < 0) return "--:--";
        long s = ms / 1000;
        return s < 3600
            ? String.format(Locale.ROOT, "%02d:%02d", s / 60, s % 60)
            : String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
    }

    void toggle() {
        if (player.getPlayWhenReady() && player.getPlaybackState() != Player.STATE_ENDED) player.pause();
        else {
            if (player.getPlaybackState() == Player.STATE_ENDED) player.seekTo(0);
            if (player.getPlayerError() != null) retry();
            else player.play();
        }
    }

    void autoHide() {
        panel.removeCallbacks(hide);
        if (deck.showing && player.isPlaying() && !scrubbing) panel.postDelayed(hide, 3200);
    }

    void hideControls() {
        if (!released) deck.controls(false);
    }

    @Override
    public void onRenderedFirstFrame() {
        page.image.setVisibility(View.INVISIBLE);
    }

    @Override
    public void onIsPlayingChanged(boolean active) {
        play.setImageResource(active ? R.drawable.playback_pause : R.drawable.i_play);
        play.setContentDescription(active ? Lang.t("暂停") : Lang.t("播放"));
        surface.setKeepScreenOn(active);
        if (!active && !player.getPlayWhenReady() && !released) deck.controls(true);
        autoHide();
    }

    @Override
    public void onPlaybackStateChanged(int state) {
        if (state == Player.STATE_ENDED) deck.controls(true);
    }

    @Override
    public void onPlayerError(PlaybackException problem) {
        deck.controls(true);
        error.setVisibility(View.VISIBLE);
        error.setText(
            problem.errorCode >= 4000 && problem.errorCode < 5000
                ? Lang.t("设备不支持此编码 · 重试")
                : Lang.t("播放失败 · 点此重试")
        );
    }

    void close() {
        revision++;
        released = true;
        panel.removeCallbacks(tick);
        panel.removeCallbacks(hide);
        player.removeListener(this);
        surface.setPlayer(null);
        player.release();
        page.image.setVisibility(View.VISIBLE);
        page.removeView(surface);
        page.removeView(error);
        deck.stage.removeView(panel);
    }
}
