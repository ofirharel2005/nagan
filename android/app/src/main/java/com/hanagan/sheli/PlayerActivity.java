package com.hanagan.sheli;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.graphics.Bitmap;
import android.widget.ImageView;
import androidx.media3.ui.DefaultTimeBar;
import androidx.media3.ui.TimeBar;
import java.util.Collections;
import androidx.media3.common.ColorInfo;
import java.util.HashMap;
import android.widget.TextView;
import android.widget.FrameLayout;
import android.text.TextUtils;
import android.widget.ArrayAdapter;
import android.widget.ListView;
import android.view.ViewGroup;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.io.InputStream;
import android.graphics.BitmapFactory;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.Gravity;
import android.util.Base64;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

import androidx.annotation.OptIn;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.ForwardingPlayer;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.CaptionStyleCompat;
import androidx.media3.ui.PlayerView;
import androidx.media3.common.Format;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import android.graphics.Typeface;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Full-screen playback of one channel, film or episode, with previous/next inside the list it came from. */
@OptIn(markerClass = UnstableApi.class)
public class PlayerActivity extends Activity {
    static String request; // set by MainActivity: can be far too long for an Intent
    static String result;  // positions reached, read by MainActivity on return
    private View episodesPanel;  // the list of the episodes on the right, opened by the copy button
    private final Map<String, Bitmap> pictures = new ConcurrentHashMap<>();  // the episodes' pictures, once fetched
    private ListView episodesList;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final JSONObject positions = new JSONObject();
    private ExoPlayer player;
    private int hideMs; // from the page's request; 0 keeps the player's own time
    private PlayerView view;
    private TextView title, subline, errorText, skipIntro;
    private final Runnable tick = this::checkIntro;
    private long introStart = -1, introEnd = -1;
    // the same button at the closing credits: it goes to the next episode, by itself after a few seconds
    private static final int NONE = 0, INTRO = 1, NEXT = 2, NEXT_AUTO = 3;
    private static final long NEXT_WAIT = 10_000, NEXT_LAST = 45_000; // the wait; the last seconds, when no credits are known
    private long creditsStart = -1, creditsEnd;
    private boolean creditsScene, creditsStay, watched; // stay: Back was pressed, the credits go on
    private int skipMode = NONE;
    private long nextLeft, nextSeen;
    private String introKey = "", introFrom = "", creditsFrom = "";
    // the series' own songs, learned from the sound (SongEar); they are surer than the sites
    private SongEar.Factory sound;
    private SongEar ear;
    private Songs.Hit introSong, creditsSong;
    private boolean knowsEnding;
    private int creditsVotes, earOff;
    private final List<Found> introsFound = new ArrayList<>(), creditsFound = new ArrayList<>(); // every site's answer
    private boolean timesAsked = true;
    private long sideKeyAt = -10_000; // when left or right was last pressed
    private View error;
    private JSONArray items;
    private int index, source, failures;
    private boolean live;
    private long start;
    // the picture above the seek bar while the remote moves along it
    private View previewBox;
    private TextView previewTime;
    private volatile String currentUrl = "";

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        try {
            JSONObject r = new JSONObject(request);
            items = r.getJSONArray("items");
            index = state != null ? state.getInt("index") : r.getInt("index");
            live = r.optBoolean("live");
            picked = state != null ? state.getString("picked", "") : r.optString("picked");
            hideMs = r.optInt("hide", 0);
            start = state != null ? state.getLong("start") : items.getJSONObject(index).optLong("start");
        } catch (JSONException | NullPointerException e) {
            items = null;
            finish(); // Android restarted the app without its data
            return;
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.player);
        view = findViewById(R.id.view);
        title = findViewById(R.id.title);
        subline = findViewById(R.id.subline);
        loadLogo();
        error = findViewById(R.id.error);
        errorText = findViewById(R.id.error_text);
        skipIntro = findViewById(R.id.skip_intro);
        skipIntro.setOnClickListener(v -> skip());
        findViewById(R.id.retry).setOnClickListener(v -> {
            failures = 0;
            source = 0;
            load();
        });
        // the seek bar and the fast forward / rewind move 10 seconds at a time, with a picture of the place on the bar
        previewBox = view.findViewById(R.id.preview);
        previewTime = view.findViewById(R.id.preview_time);
        TimeBar bar = view.findViewById(androidx.media3.ui.R.id.exo_progress);
        if (bar instanceof DefaultTimeBar) ((DefaultTimeBar) bar).setKeyTimeIncrement(10_000);
        if (bar != null) bar.addListener(new TimeBar.OnScrubListener() {
            @Override public void onScrubStart(TimeBar b, long position) { showPreview(b, position); }
            @Override public void onScrubMove(TimeBar b, long position) { showPreview(b, position); }
            @Override public void onScrubStop(TimeBar b, long position, boolean canceled) {
                if (previewBox != null) previewBox.setVisibility(View.GONE);
            }
        });
        // the subtitles: white, with a black edge, as on the TV player
        view.getSubtitleView().setStyle(new CaptionStyleCompat(0xFFFFFFFF, 0x00000000, 0x00000000, CaptionStyleCompat.EDGE_TYPE_OUTLINE, 0xFF000000, null));
        // the buttons of the TV-style controls that are not in the player itself
        View.OnClickListener pip = v -> note("לא זמין במכשיר הזה");
        findViewById(R.id.custom_pip).setOnClickListener(pip);
        findViewById(R.id.custom_pip2).setOnClickListener(pip);
        findViewById(R.id.custom_group).setOnClickListener(v -> note("לא זמין במכשיר הזה"));
        quality = findViewById(R.id.custom_quality);
        quality.setOnClickListener(v -> showSide("quality"));
        findViewById(R.id.custom_night).setOnClickListener(v -> showSide("night"));
        openNight();
        findViewById(R.id.custom_next).setOnClickListener(v -> move(1));
        findViewById(R.id.custom_copy).setOnClickListener(v -> toggleEpisodes());
        episodesPanel = findViewById(R.id.episodes_panel);
        episodesList = findViewById(R.id.episodes_list);
        ViewGroup.LayoutParams panelSize = episodesPanel.getLayoutParams();
        panelSize.width = Math.round(getResources().getDisplayMetrics().widthPixels * 0.5f);
        episodesPanel.setLayoutParams(panelSize);
        findViewById(R.id.episodes_close).setOnClickListener(v -> hideEpisodes());
        episodesList.setOnItemClickListener((parent, row, position, id) -> playEpisode(position));
        findViewById(R.id.custom_info).setOnClickListener(v -> Toast.makeText(this, live ? title.getText() : timesText(), Toast.LENGTH_LONG).show());
        // the subtitles (CC) and the dubbing (the speaker) open their lists, and the speed opens its own list
        findViewById(R.id.exo_subtitle).setOnClickListener(v -> showSide("subs"));
        findViewById(R.id.exo_settings).setOnClickListener(v -> showSide("audio"));
        findViewById(R.id.custom_speed).setOnClickListener(v -> showSide("speed"));
        sidePanel = findViewById(R.id.side_panel);
        sideTitle = findViewById(R.id.side_title);
        sideList = findViewById(R.id.side_list);
        sideList2 = findViewById(R.id.side_list2);
        sideList.setDivider(null);
        sideList2.setDivider(null);
        sideList.setOnItemClickListener((parent, row, position, id) -> pickRow(leftRows.get(position)));
        sideList2.setOnItemClickListener((parent, row, position, id) -> pickRow(rightRows.get(position)));
        findViewById(R.id.custom_close).setOnClickListener(v -> finish());
        findViewById(R.id.custom_compress).setOnClickListener(v -> finish());
        view.setShowRewindButton(!live);
        view.setShowFastForwardButton(!live);
        // gone at once: the library's own hiding first slid the bar down and took another couple of seconds
        view.setControllerAnimationEnabled(false);
        // the controls go by themselves: on a TV 10 seconds after the last key, on a phone after the page's time
        if (getPackageManager().hasSystemFeature("android.software.leanback")) view.setControllerShowTimeoutMs(10_000);
        else if (hideMs > 0) view.setControllerShowTimeoutMs(hideMs);
        if (isPhone() && !live) view.setOnTouchListener(new SideTaps(this, view, new SideTaps.Skipper() {
            @Override
            public boolean ready() {
                return player != null && player.isCurrentMediaItemSeekable() && error.getVisibility() != View.VISIBLE;
            }

            @Override
            public void skip(int side, int seconds) {
                long end = player.getDuration(), to = Math.max(0, player.getCurrentPosition() + side * SideTaps.STEP * 1000L);
                player.seekTo(end > 0 ? Math.min(to, Math.max(0, end - 1000)) : to);
                showSkip(side, seconds);
            }
        }));
        hideBars();
    }

    private boolean isPhone() {
        int type = getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_TYPE_MASK;
        return type != android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
                && !getPackageManager().hasSystemFeature("android.software.leanback")
                && getPackageManager().hasSystemFeature("android.hardware.touchscreen");
    }

    // ---- "10 seconds" on the side of the screen that was tapped twice
    private TextView skipNote;
    private final Runnable skipGone = () -> skipNote.animate().alpha(0).setDuration(200).start();

    private void showSkip(int side, int seconds) {
        float dp = getResources().getDisplayMetrics().density;
        if (skipNote == null) {
            skipNote = new TextView(this);
            skipNote.setTextColor(0xFFFFFFFF);
            skipNote.setTextSize(18);
            skipNote.setTypeface(Typeface.DEFAULT_BOLD);
            skipNote.setGravity(Gravity.CENTER);
            android.graphics.drawable.GradientDrawable round = new android.graphics.drawable.GradientDrawable();
            round.setColor(0xA6000000);
            round.setCornerRadius(100 * dp);
            skipNote.setBackground(round);
            skipNote.setPadding(Math.round(24 * dp), Math.round(14 * dp), Math.round(24 * dp), Math.round(14 * dp));
            ((ViewGroup) view.getParent()).addView(skipNote, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        FrameLayout.LayoutParams place = (FrameLayout.LayoutParams) skipNote.getLayoutParams();
        place.gravity = Gravity.CENTER_VERTICAL | (side > 0 ? Gravity.RIGHT : Gravity.LEFT);
        place.leftMargin = place.rightMargin = Math.round(getResources().getDisplayMetrics().widthPixels * 0.1f);
        skipNote.setLayoutParams(place);
        skipNote.setTextDirection(View.TEXT_DIRECTION_LTR);
        skipNote.setText(side > 0 ? "+" + seconds + "  ▶▶" : "◀◀  -" + seconds);
        handler.removeCallbacks(skipGone);
        skipNote.animate().cancel();
        skipNote.setAlpha(1);
        handler.postDelayed(skipGone, 700);
    }

    @SuppressWarnings("deprecation") // the one call that behaves the same from Android 5 up
    private void hideBars() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    @Override
    public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) hideBars();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (items == null) return;
        awake(); // whoever opened the player is here
        openPlayer();
        load();
    }

    private void openPlayer() {
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent(MainActivity.USER_AGENT)
                .setConnectTimeoutMs(15000)
                .setReadTimeoutMs(20000)
                .setAllowCrossProtocolRedirects(true);
        sound = new SongEar.Factory(this);
        player = new ExoPlayer.Builder(this, sound)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(new DefaultDataSource.Factory(this, live ? http : Seen.over(this, http))))
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
                .setHandleAudioBecomingNoisy(true)
                .setLoadControl(new KeepBehind())
                .setSeekBackIncrementMs(10000)
                .setSeekForwardIncrementMs(30000)
                .build();
        player.addListener(new Player.Listener() {
            @Override
            public void onPlayerError(PlaybackException e) {
                failed(e);
            }

            @Override
            public void onPositionDiscontinuity(Player.PositionInfo from, Player.PositionInfo to, int reason) {
                if (live || reason != Player.DISCONTINUITY_REASON_SEEK) return;
                start = to.positionMs; // if the server refuses, it is tried again at the new place
                failures = 0;
                seekTries = 0;
                seekWaits(true);
            }

            @Override
            public void onRenderedFirstFrame() {
                seekPicture = true;
            }

            @Override
            public void onVideoSizeChanged(VideoSize size) {
                paintQuality();
            }

            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY && live) failures = 0;
                if (state == Player.STATE_ENDED) {
                    if (live) failed(null); // a live stream only ends when the server drops it
                    else if (index + 1 < items.length()) move(1);
                    else finish();
                }
            }
        });
        view.setPlayer(new Controls(player));
    }

    // ---- after the viewer moved along the film: when nothing comes for long, a new player is opened at the new place
    private static final long SEEK_STUCK = 9000;
    private long seekSince, seekBuffered; // since: when something last came; 0 when nothing is waited for
    private int seekTries;
    private boolean seekPicture;

    private void seekWaits(boolean on) {
        seekSince = on ? SystemClock.elapsedRealtime() : 0;
        seekBuffered = 0;
        seekPicture = false;
    }

    /** Whether a new player was opened. */
    private boolean seekStuck() {
        if (seekSince == 0) return false;
        int state = player.getPlaybackState();
        long now = SystemClock.elapsedRealtime();
        if (error.getVisibility() == View.VISIBLE || state == Player.STATE_ENDED || seekPicture && state == Player.STATE_READY) {
            seekWaits(false);
            return false;
        }
        // an error is tried again by failed(); a film that is paused, or that has no picture at all, is not waiting
        if (state == Player.STATE_IDLE || state == Player.STATE_READY && (!player.isPlaying() || player.getVideoSize().width == 0)) {
            seekSince = now;
            return false;
        }
        long buffered = player.getTotalBufferedDuration();
        if (state == Player.STATE_BUFFERING && buffered > seekBuffered) {
            seekBuffered = buffered;
            seekSince = now;
        }
        if (now - seekSince < SEEK_STUCK) return false;
        if (++seekTries > 2) {
            seekWaits(false);
            return false;
        }
        seekWaits(true);
        reopen();
        return true;
    }

    private void reopen() {
        if (player == null) return;
        boolean paused = !player.getPlayWhenReady();
        TrackSelectionParameters tracks = player.getTrackSelectionParameters();
        PlaybackParameters speed = player.getPlaybackParameters();
        if (!live && player.getCurrentPosition() > 0) start = player.getCurrentPosition();
        view.setPlayer(null);
        player.release();
        openPlayer();
        player.setTrackSelectionParameters(tracks);
        player.setPlaybackParameters(speed);
        load();
        if (paused) player.pause();
    }

    // ---- the quality: what the picture really is, and the other copies of the same film that the provider has. A copy is only
    // another file; nothing here changes the picture itself.
    private TextView quality;
    private String picked = ""; // the copy the viewer chose; empty: the one of this entry

    private static String sizeName(int w, int h) {
        if (w <= 0 && h <= 0) return "";
        if (w >= 3200 || h >= 1800) return "4K";
        if (w >= 2300 || h >= 1300) return "2K";
        if (w >= 1700 || h >= 1000) return "1080p";
        if (w >= 1200 || h >= 700) return "720p";
        if (h >= 560) return "576p";
        if (w >= 800 || h >= 460) return "480p";
        return Math.max(h, 1) + "p";
    }

    private static String codecName(Format f) {
        String m = f == null || f.sampleMimeType == null ? "" : f.sampleMimeType;
        if (m.endsWith("hevc")) return "H.265";
        if (m.endsWith("avc")) return "H.264";
        if (m.endsWith("av01")) return "AV1";
        if (m.endsWith("dolby-vision")) return "Dolby Vision";
        return "";
    }

    private void paintQuality() {
        if (quality == null || player == null) return;
        VideoSize v = player.getVideoSize();
        String name = sizeName(v.width, v.height);
        JSONObject now = versions().optJSONObject(version());
        if (now != null && v.width > 0) try { // what was seen once is known from now on
            now.put("w", v.width).put("h", v.height);
        } catch (JSONException ignored) { /* only the label */ }
        quality.setText(name.isEmpty() ? "איכות" : name);
        quality.setContentDescription("איכות " + name);
    }

    private JSONArray versions() {
        JSONObject item = items.optJSONObject(index);
        JSONArray all = item == null ? null : item.optJSONArray("versions");
        return all == null ? new JSONArray() : all;
    }

    /** The addresses of what should play now: those of the chosen copy when this item has it, otherwise its own. */
    private JSONArray addresses(JSONObject item) throws JSONException {
        JSONArray all = versions();
        for (int i = 1; i < all.length() && !picked.isEmpty(); i++)
            if (picked.equals(all.getJSONObject(i).optString("id"))) return all.getJSONObject(i).getJSONArray("urls");
        return item.getJSONArray("urls");
    }

    /** Which of the copies is playing: 0 is the one of this entry. */
    private int version() {
        JSONArray all = versions();
        for (int i = 1; i < all.length() && !picked.isEmpty(); i++)
            if (picked.equals(all.optJSONObject(i).optString("id"))) return i;
        return 0;
    }

    private void pickVersion(String id) {
        if (!live && player.getCurrentPosition() > 0) start = player.getCurrentPosition();
        boolean paused = !player.getPlayWhenReady();
        picked = id;
        source = 0;
        failures = 0;
        seekWaits(false);
        load();
        if (paused) player.pause();
    }

    private void qualityRows() {
        VideoSize v = player.getVideoSize();
        Format f = player.getVideoFormat();
        String name = sizeName(v.width, v.height);
        sideTitle.setText("איכות");
        JSONArray all = versions();
        // one stream with several qualities in it (some channels)
        for (Tracks.Group g : player.getCurrentTracks().getGroups()) {
            int n = g.getMediaTrackGroup().length;
            if (g.getType() != C.TRACK_TYPE_VIDEO || n < 2) continue;
            boolean forced = player.getTrackSelectionParameters().overrides.containsKey(g.getMediaTrackGroup());
            leftRows.add(new Row("אוטומטי", !forced, false, () -> player.setTrackSelectionParameters(
                    player.getTrackSelectionParameters().buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO).build())));
            for (int i = 0; i < n; i++) {
                if (!g.isTrackSupported(i)) continue;
                final Tracks.Group group = g;
                final int track = i;
                Format t = g.getTrackFormat(i);
                leftRows.add(new Row(sizeName(t.width, t.height) + (t.bitrate > 0 ? "  " + Math.round(t.bitrate / 100000f) / 10f + " Mbps" : ""),
                        forced && g.isTrackSelected(i), false, () -> chooseTrack(group, track)));
            }
        }
        List<String> facts = new ArrayList<>();
        if (!name.isEmpty()) facts.add(v.width + "\u00D7" + v.height);
        if (!codecName(f).isEmpty()) facts.add(codecName(f));
        if (f != null && ColorInfo.isTransferHdr(f.colorInfo)) facts.add("HDR");
        if (all.length() > 1) {
            int now = version();
            for (int i = 0; i < all.length(); i++) {
                JSONObject o = all.optJSONObject(i);
                String size = i == now ? name : sizeName(o.optInt("w"), o.optInt("h"));
                final String id = i == 0 ? "" : o.optString("id");
                leftRows.add(new Row("גרסה " + (i + 1) + (size.isEmpty() ? "" : ":  " + size), i == now, false,
                        i == now ? null : () -> pickVersion(id)));
            }
        } else if (leftRows.isEmpty()) {
            leftRows.add(new Row(name.isEmpty() ? "עוד לא ידוע" : name, !name.isEmpty(), true, null));
            leftRows.add(new Row(live ? "לערוץ הזה יש איכות אחת" : "אצל הספק יש רק את הגרסה הזאת", false, true, null));
        }
        if (!facts.isEmpty()) leftRows.add(new Row("\u200Fמתנגן עכשיו: \u2066" + String.join(" · ", facts) + "\u2069", false, true, null));
    }

    // ---- the night mode: a levelled sound (NightSound), warmer and darker colours, and a question when nobody touched the
    // remote for long. With no answer the player closes, and the place kept is the one where the viewer was last awake.
    private static final long NIGHT_LASTS = 10 * 3600_000L; // it goes off by itself by the next evening
    private static final long ASK_FOR = 60_000;
    private View warm;
    private TextView asking;
    private boolean night, slept;
    private int nightCheck = 60; // minutes, 0: never asks
    private long touchedAt, askedAt;
    private int quiet; // the key that answered the question does nothing else until it is let go
    private int awakeIndex = -1;
    private long awakePos, awakeDur;

    private void openNight() {
        android.content.SharedPreferences kept = getSharedPreferences("player", MODE_PRIVATE);
        night = kept.getLong("nightUntil", 0) > System.currentTimeMillis();
        nightCheck = kept.getInt("nightCheck", 60);
        FrameLayout over = view.getOverlayFrameLayout();
        warm = new View(this);
        warm.setBackgroundColor(0x38582400);
        if (over != null) over.addView(warm, new FrameLayout.LayoutParams(-1, -1));
        asking = new TextView(this);
        asking.setTextSize(22);
        asking.setTextColor(0xFFFFFFFF);
        asking.setGravity(Gravity.CENTER);
        asking.setBackgroundColor(0xE6101418);
        asking.setPadding(dp(34), dp(24), dp(34), dp(24));
        asking.setVisibility(View.GONE);
        addContentView(asking, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        paintNight();
        awake();
    }

    private void setNight(boolean on) {
        night = on;
        getSharedPreferences("player", MODE_PRIVATE).edit()
                .putLong("nightUntil", on ? System.currentTimeMillis() + NIGHT_LASTS : 0).apply();
        paintNight();
        if (on && sound != null && sound.packed)
            Toast.makeText(this, "הצבעים והעצירה פועלים. את הקול של הסרטון הזה אי אפשר לאזן: הוא עובר ישר לטלוויזיה (Dolby)", Toast.LENGTH_LONG).show();
    }

    private void paintNight() {
        NightSound.on = night;
        warm.setVisibility(night ? View.VISIBLE : View.GONE);
        ((ImageView) findViewById(R.id.custom_night)).setImageResource(night ? R.drawable.ic_night : R.drawable.ic_night_off);
    }

    /** Someone touched the remote or the screen: this is where the viewer is surely awake. */
    private void awake() {
        touchedAt = SystemClock.elapsedRealtime();
        askedAt = 0;
        if (asking != null) asking.setVisibility(View.GONE);
        if (player == null || player.getDuration() <= 0) return;
        awakeIndex = index;
        awakePos = player.getCurrentPosition();
        awakeDur = player.getDuration();
    }

    private void checkSleep() {
        if (!night || nightCheck <= 0 || slept) {
            if (askedAt > 0) awake();
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (askedAt == 0) {
            if (!player.isPlaying()) return;
            // the first place is known only when the film has begun
            if (awakeIndex < 0 && player.getDuration() > 0) {
                awakeIndex = index;
                awakePos = player.getCurrentPosition();
                awakeDur = player.getDuration();
            }
            if (now - touchedAt < nightCheck * 60_000L) return;
            askedAt = now;
            asking.setVisibility(View.VISIBLE);
        }
        long left = ASK_FOR - (now - askedAt);
        if (left > 0) {
            asking.setText("עדיין צופה?\nלחץ על כפתור כלשהו כדי להמשיך (" + (left + 999) / 1000 + ")");
            return;
        }
        fellAsleep();
    }

    private void fellAsleep() {
        slept = true;
        try {
            if (!live && awakeIndex >= 0) {
                // the episodes that went on alone do not count as seen
                for (int i = awakeIndex + 1; i <= index; i++) positions.remove(items.getJSONObject(i).getString("key"));
                JSONObject p = new JSONObject();
                p.put("pos", awakePos);
                p.put("dur", awakeDur);
                positions.put(items.getJSONObject(awakeIndex).getString("key"), p);
            }
        } catch (JSONException ignored) {
            // the regular place is kept
        }
        finish();
    }

    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent e) {
        boolean asked = askedAt > 0;
        if (e.getAction() == android.view.MotionEvent.ACTION_DOWN && items != null) awake();
        return asked || super.dispatchTouchEvent(e);
    }

    // ---- the speed, audio and subtitles panels: a dark panel at the side, the chosen item in gold with a tick.
    // The speed panel is on the left, the others on the right, as on the computer. The audio delay is not on this player.

    /** One row of a panel. A row that does not keep the panel open closes it when it is picked. */
    private static final class Row {
        final String label;
        final boolean on, keepOpen;
        final Runnable pick;

        Row(String label, boolean on, boolean keepOpen, Runnable pick) {
            this.label = label;
            this.on = on;
            this.keepOpen = keepOpen;
            this.pick = pick;
        }
    }

    private class RowAdapter extends ArrayAdapter<Row> {
        RowAdapter(List<Row> rows) {
            super(PlayerActivity.this, 0, rows);
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            TextView row = convertView instanceof TextView ? (TextView) convertView : new TextView(PlayerActivity.this);
            Row r = getItem(position);
            row.setPadding(dp(18), dp(14), dp(18), dp(14));
            row.setTextSize(20);
            row.setText(r.on ? r.label + "  \u2713" : r.label);
            row.setTypeface(null, r.on ? Typeface.BOLD : Typeface.NORMAL);
            row.setTextColor(r.on ? 0xFF000000 : (r.pick == null ? 0xFF9A9A9A : 0xFFFFFFFF));
            row.setBackgroundResource(r.on ? R.drawable.bg_choice_on : 0);
            return row;
        }
    }

    private String sideKind = "";
    private String subLang;  // the language picked in the subtitles panel (null: none)
    private View sidePanel;
    private TextView sideTitle;
    private ListView sideList, sideList2;
    private List<Row> leftRows = new ArrayList<>(), rightRows = new ArrayList<>();

    /** Opens the speed ("speed"), audio ("audio") or subtitles ("subs") panel. */
    private void showSide(String kind) {
        if (player == null) return;
        sideKind = kind;
        boolean subs = kind.equals("subs");
        FrameLayout.LayoutParams size = (FrameLayout.LayoutParams) sidePanel.getLayoutParams();
        size.width = Math.round(getResources().getDisplayMetrics().widthPixels * (subs ? 0.56f : 0.36f));
        size.gravity = (kind.equals("speed") ? Gravity.START : Gravity.END) | Gravity.FILL_VERTICAL;
        sidePanel.setLayoutParams(size);
        if (subs) subLang = selectedTextLanguage();
        sidePanel.setVisibility(View.VISIBLE);
        buildSide();
        sideList.setSelection(0);
        sideList.requestFocus();
    }

    private void hideSide() {
        sidePanel.setVisibility(View.GONE);
    }

    private void pickRow(Row r) {
        if (r.pick != null) r.pick.run();
        if (r.keepOpen) buildSide(); else hideSide();
    }

    /** Fills the panel with the rows of its kind, the chosen ones marked. */
    private void buildSide() {
        leftRows = new ArrayList<>();
        rightRows = new ArrayList<>();
        boolean two = sideKind.equals("subs");
        sideList2.setVisibility(two ? View.VISIBLE : View.GONE);
        if (sideKind.equals("speed")) {
            sideTitle.setText("Playback speed");
            float now = player.getPlaybackParameters().speed;
            for (float v : new float[]{0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f}) {
                final float speed = v;
                String name = (v == (int) v ? String.valueOf((int) v) : String.valueOf(v)) + "x";
                leftRows.add(new Row(name, Math.abs(now - v) < 0.01f, false,
                        () -> player.setPlaybackParameters(new PlaybackParameters(speed))));
            }
        } else if (sideKind.equals("quality")) {
            qualityRows();
        } else if (sideKind.equals("night")) {
            sideTitle.setText("מצב לילה");
            leftRows.add(new Row("פועל", night, true, () -> setNight(true)));
            leftRows.add(new Row("כבוי", !night, true, () -> setNight(false)));
            if (night) {
                leftRows.add(new Row("אם נרדמתי, לשאול אחרי:", false, true, null));
                for (int m : new int[]{30, 60, 90, 0}) {
                    final int minutes = m;
                    leftRows.add(new Row(m == 0 ? "לא לשאול" : m + " דקות בלי לגעת בשלט", nightCheck == m, true, () -> {
                        nightCheck = minutes;
                        getSharedPreferences("player", MODE_PRIVATE).edit().putInt("nightCheck", minutes).apply();
                    }));
                }
            }
        } else if (sideKind.equals("audio")) {
            sideTitle.setText("Audio Tracks");
            for (Tracks.Group g : player.getCurrentTracks().getGroups()) {
                if (g.getType() == C.TRACK_TYPE_AUDIO) addTrackRows(g, leftRows);
            }
        } else {
            sideTitle.setText("Subtitles");
            List<String> langs = new ArrayList<>();
            for (Tracks.Group g : textGroups()) {
                String l = languageOf(g);
                if (!langs.contains(l)) langs.add(l);
            }
            boolean none = selectedTextLanguage() == null;
            leftRows.add(new Row("None", none, true, () -> {
                player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build());
                subLang = null;
            }));
            for (String l : langs) {
                final String lang = l;
                leftRows.add(new Row(lang, lang.equals(subLang), true, () -> subLang = lang));
            }
            if (subLang == null) {
                rightRows.add(new Row("None", false, true, null));
            } else {
                for (Tracks.Group g : textGroups()) {
                    if (languageOf(g).equals(subLang)) addTrackRows(g, rightRows);
                }
            }
            sideList2.setAdapter(new RowAdapter(rightRows));
        }
        int at = sideList.getSelectedItemPosition();
        sideList.setAdapter(new RowAdapter(leftRows));
        if (sideKind.equals("night") && at > 0) sideList.setSelection(Math.min(at, leftRows.size() - 1)); // the remote stays where it was
    }

    /** The rows of the tracks of one group (audio or subtitles that the player can play). */
    private void addTrackRows(Tracks.Group g, List<Row> rows) {
        for (int i = 0; i < g.getMediaTrackGroup().length; i++) {
            if (!g.isTrackSupported(i)) continue;
            final Tracks.Group group = g;
            final int track = i;
            rows.add(new Row(trackName(g.getTrackFormat(i), g.getType()), g.isTrackSelected(i), false,
                    () -> chooseTrack(group, track)));
        }
    }

    /** Plays the track chosen in a panel, and turns its kind back on when it was off. */
    private void chooseTrack(Tracks.Group g, int track) {
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .setOverrideForType(new TrackSelectionOverride(g.getMediaTrackGroup(), track))
                .setTrackTypeDisabled(g.getType(), false)
                .build());
    }

    private List<Tracks.Group> textGroups() {
        List<Tracks.Group> out = new ArrayList<>();
        for (Tracks.Group g : player.getCurrentTracks().getGroups()) {
            if (g.getType() == C.TRACK_TYPE_TEXT) out.add(g);
        }
        return out;
    }

    private String languageOf(Tracks.Group g) {
        String l = g.getMediaTrackGroup().length > 0 ? g.getTrackFormat(0).language : null;
        return l == null || l.isEmpty() ? "und" : l;
    }

    /** The language of the subtitles now showing, or null when there are none. */
    private String selectedTextLanguage() {
        for (Tracks.Group g : textGroups()) {
            for (int i = 0; i < g.getMediaTrackGroup().length; i++) {
                if (g.isTrackSelected(i)) return languageOf(g);
            }
        }
        return null;
    }

    /** A track's name: its language, then its channels and codec in brackets. */
    private String trackName(Format f, int type) {
        String lang = f.language == null || f.language.isEmpty() ? "" : f.language;
        List<String> extra = new ArrayList<>();
        if (type == C.TRACK_TYPE_AUDIO) {
            if (f.channelCount > 0) extra.add(f.channelCount + "ch");
            if (f.codecs != null) extra.add(f.codecs.startsWith("mp4a") ? "AAC" : f.codecs);
        }
        String name = lang.isEmpty() ? (f.label != null ? f.label : "track") : lang;
        if (type == C.TRACK_TYPE_TEXT && f.label != null && !f.label.isEmpty()) name = f.label;
        return extra.isEmpty() ? name : name + " (" + String.join(", ", extra) + ")";
    }

    /** The time of the place the viewer moves to, above the seek bar. */
    private void showPreview(TimeBar bar, long position) {
        if (previewBox == null || player == null) return;
        previewBox.setVisibility(View.VISIBLE);
        long s = position / 1000;
        previewTime.setText(String.format("%d:%02d", s / 60, s % 60));
        View parent = (View) previewBox.getParent();
        int[] barAt = new int[2], rootAt = new int[2];
        ((View) bar).getLocationOnScreen(barAt);
        parent.getLocationOnScreen(rootAt);
        long duration = player.getDuration();
        float frac = duration > 0 ? Math.min(1f, Math.max(0f, (float) position / duration)) : 0f;
        float x = (barAt[0] - rootAt[0]) + frac * ((View) bar).getWidth();
        float left = Math.max(0, Math.min(parent.getWidth() - previewBox.getWidth(), x - previewBox.getWidth() / 2f));
        previewBox.setTranslationX(left);
    }

    /** The episodes of the list this one came from, on the right: a picture, the episode, its name and a short description.
     *  The one that plays is in gold. */
    private void toggleEpisodes() {
        if (items == null || items.length() < 2) { note("אין פרקים נוספים בניגון הזה"); return; }
        if (episodesPanel.getVisibility() == View.VISIBLE) { hideEpisodes(); return; }
        final List<String> labels = new ArrayList<>();
        final List<String> names = new ArrayList<>();
        final List<String> plots = new ArrayList<>();
        final List<String> thumbs = new ArrayList<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject it = items.optJSONObject(i);
            int season = it == null ? 0 : it.optInt("season", 0);
            int episode = it == null ? 0 : it.optInt("episode", 0);
            String line = it == null ? "" : it.optString("line2", "");
            // the top line is the season and episode alone; the name comes below it
            labels.add(season > 0 && episode > 0 ? "S" + season + " E" + episode : (line.isEmpty() && it != null ? it.optString("title") : line));
            names.add(it == null ? "" : it.optString("ename", ""));
            plots.add(it == null ? "" : it.optString("eplot", ""));
            // the picture at the size of the panel (the page keeps the big one)
            thumbs.add(it == null ? "" : it.optString("thumb", "").replace("/original/", "/w300/"));
        }
        episodesList.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                LinearLayout row;
                ImageView picture;
                LinearLayout texts;
                TextView label, name, plot;
                if (convertView instanceof LinearLayout) {
                    row = (LinearLayout) convertView;
                    picture = (ImageView) row.getChildAt(0);
                    texts = (LinearLayout) row.getChildAt(1);
                    label = (TextView) texts.getChildAt(0);
                    name = (TextView) texts.getChildAt(1);
                    plot = (TextView) texts.getChildAt(2);
                } else {
                    // the picture on the left, the text on the right
                    row = new LinearLayout(PlayerActivity.this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(8), dp(8), dp(12), dp(8));
                    picture = new ImageView(PlayerActivity.this);
                    picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    picture.setBackgroundColor(0xFF222222);
                    row.addView(picture, new LinearLayout.LayoutParams(dp(180), dp(101)));
                    texts = new LinearLayout(PlayerActivity.this);
                    texts.setOrientation(LinearLayout.VERTICAL);
                    texts.setGravity(Gravity.END);
                    texts.setPadding(dp(16), 0, 0, 0);
                    label = new TextView(PlayerActivity.this);
                    label.setTextSize(18);
                    label.setTypeface(null, Typeface.BOLD);
                    label.setGravity(Gravity.END);
                    name = new TextView(PlayerActivity.this);
                    name.setTextSize(17);
                    name.setTextColor(0xFFFFFFFF);
                    name.setGravity(Gravity.END);
                    name.setMaxLines(1);
                    name.setEllipsize(TextUtils.TruncateAt.END);
                    plot = new TextView(PlayerActivity.this);
                    plot.setTextSize(14);
                    plot.setTextColor(0xFFC8C8C8);
                    plot.setGravity(Gravity.END);
                    plot.setMaxLines(3);
                    plot.setEllipsize(TextUtils.TruncateAt.END);
                    texts.addView(label);
                    texts.addView(name);
                    texts.addView(plot);
                    row.addView(texts, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                }
                label.setText(labels.get(position));
                label.setTextColor(position == index ? 0xFFF5B301 : 0xFFFFFFFF);
                name.setText(names.get(position));
                name.setVisibility(names.get(position).isEmpty() ? View.GONE : View.VISIBLE);
                plot.setText(plots.get(position));
                plot.setVisibility(plots.get(position).isEmpty() ? View.GONE : View.VISIBLE);
                loadPicture(thumbs.get(position), picture);
                return row;
            }
        });
        episodesList.setSelection(index);
        episodesPanel.setVisibility(View.VISIBLE);
        episodesList.requestFocus();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    /** Fetches an episode's picture in the background, and shows it in its row when it has come. */
    private void loadPicture(String address, ImageView into) {
        into.setTag(address);
        if (address == null || address.isEmpty()) { into.setImageDrawable(null); return; }
        Bitmap cached = pictures.get(address);
        if (cached != null) { into.setImageBitmap(cached); return; }
        into.setImageDrawable(null);
        new Thread(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                try (InputStream in = c.getInputStream()) {
                    Bitmap b = BitmapFactory.decodeStream(in);
                    if (b == null) return;
                    pictures.put(address, b);
                    into.post(() -> { if (address.equals(into.getTag())) into.setImageBitmap(b); });
                } finally {
                    c.disconnect();
                }
            } catch (Exception ignored) {
                // no picture: the row shows the episode alone
            }
        }).start();
    }

    /** The drawn name of the title, as on its poster, in place of the name in letters. The first address that has a picture is used. */
    private void loadLogo() {
        JSONArray urls;
        try {
            urls = new JSONObject(request).optJSONArray("logos");
        } catch (JSONException | NullPointerException e) {
            return;
        }
        if (urls == null || urls.length() == 0) return;
        ImageView into = findViewById(R.id.logo);
        String first = urls.optString(0);
        if (first.startsWith("data:")) { // the page already has the picture: it is there from the first moment
            try {
                byte[] bytes = Base64.decode(first.substring(first.indexOf(',') + 1), Base64.DEFAULT);
                if (showLogo(into, BitmapFactory.decodeByteArray(bytes, 0, bytes.length))) return;
            } catch (RuntimeException | OutOfMemoryError ignored) {
                // from the net, then
            }
        }
        // the name in letters waits, so that it is not seen changing into the logo
        title.setVisibility(View.INVISIBLE);
        Runnable letters = () -> {
            if (into.getVisibility() != View.VISIBLE) title.setVisibility(View.VISIBLE);
        };
        into.postDelayed(letters, 3000);
        new Thread(() -> {
            for (int i = 0; i < urls.length(); i++) {
                if (urls.optString(i).startsWith("data:")) continue;
                HttpURLConnection c = null;
                try {
                    c = (HttpURLConnection) new URL(urls.optString(i)).openConnection();
                    c.setRequestProperty("User-Agent", MainActivity.USER_AGENT);
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(8000);
                    if (c.getResponseCode() != 200) continue;
                    Bitmap b;
                    try (InputStream in = c.getInputStream()) {
                        b = BitmapFactory.decodeStream(in);
                    }
                    Bitmap logo = b == null ? null : drawLogo(b);
                    if (logo == null) continue;
                    into.post(() -> putLogo(into, logo));
                    return;
                } catch (Exception | OutOfMemoryError ignored) {
                    // the next address, or the name in letters
                } finally {
                    if (c != null) c.disconnect();
                }
            }
            into.post(letters);
        }).start();
    }

    private boolean showLogo(ImageView into, Bitmap from) {
        Bitmap logo = from == null ? null : drawLogo(from);
        if (logo != null) putLogo(into, logo);
        return logo != null;
    }

    private void putLogo(ImageView into, Bitmap logo) {
        into.setImageBitmap(logo);
        into.setVisibility(View.VISIBLE);
        title.setVisibility(View.GONE);
    }

    /**
     * Cuts the empty edges away and, when a part of the letters is dark, puts a soft light behind them so that they show on the
     * film. The colours stay as they are.
     */
    private static Bitmap drawLogo(Bitmap from) {
        Bitmap b = from.getWidth() > 900 ? Bitmap.createScaledBitmap(from, 900, Math.max(1, from.getHeight() * 900 / from.getWidth()), true) : from;
        int w = b.getWidth(), h = b.getHeight(), x0 = w, x1 = -1, y0 = h, y1 = -1, solid = 0, dark = 0;
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int p = px[y * w + x], a = p >>> 24;
            if (a < 24) continue;
            x0 = Math.min(x0, x);
            x1 = Math.max(x1, x);
            y0 = Math.min(y0, y);
            y1 = y;
            if (a < 128) continue;
            solid++;
            if ((p >> 16 & 255) * 0.21 + (p >> 8 & 255) * 0.72 + (p & 255) * 0.07 < 60) dark++;
        }
        if (x1 - x0 < 20 || y1 - y0 < 8) return null;
        Bitmap cut = Bitmap.createBitmap(b, x0, y0, x1 - x0 + 1, y1 - y0 + 1);
        int pad = Math.max(6, Math.round(cut.getHeight() * 0.09f));
        Bitmap out = Bitmap.createBitmap(cut.getWidth() + 2 * pad, cut.getHeight() + 2 * pad, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        if (dark > solid * 0.45) {
            Paint blur = new Paint(Paint.ANTI_ALIAS_FLAG);
            blur.setMaskFilter(new BlurMaskFilter(pad * 0.7f, BlurMaskFilter.Blur.NORMAL));
            int[] at = new int[2];
            Bitmap glow = cut.extractAlpha(blur, at);
            Paint light = new Paint();
            light.setColor(0xE6FFFFFF);
            for (int i = 0; i < 2; i++) canvas.drawBitmap(glow, pad + at[0], pad + at[1], light);
        }
        canvas.drawBitmap(cut, pad, pad, null);
        return out;
    }

    private void hideEpisodes() {
        episodesPanel.setVisibility(View.GONE);
    }

    /** Plays the episode picked in the panel, from its start. */
    private void playEpisode(int to) {
        hideEpisodes();
        if (to == index) return;
        remember();
        seekWaits(false);
        creditsStay = false;
        index = to;
        source = 0;
        failures = 0;
        start = 0;
        load();
        view.showController();
    }

    private void note(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    private void load() {
        // the viewer chose this one: the place where he is awake is in it, and not in the one he left
        if (SystemClock.elapsedRealtime() - touchedAt < 3000) awakeIndex = -1;
        handler.removeCallbacksAndMessages(null);
        closeEar();
        try {
            JSONObject item = items.getJSONObject(index);
            JSONArray urls = addresses(item);
            paintQuality();
            title.setText(item.optString("show", item.optString("title")));
            subline.setText(item.optString("line2"));
            error.setVisibility(View.GONE);
            // the button of the next episode is there only when there is one
            View next = findViewById(R.id.custom_next);
            boolean more = !live && index + 1 < items.length(), held = next.isFocused();
            next.setVisibility(more ? View.VISIBLE : View.GONE);
            if (held && !more) findViewById(androidx.media3.ui.R.id.exo_play_pause).requestFocus();
            currentUrl = urls.getString(source % urls.length());
            Downloads.hold(!currentUrl.startsWith("file:")); // a download waits while the film comes from the server
            MediaItem media = MediaItem.fromUri(currentUrl);
            if (live) player.setMediaItem(media);
            else player.setMediaItem(media, Math.max(0, start));
            player.prepare();
            player.play();
            findIntro(item);
        } catch (JSONException e) {
            finish();
        }
    }

    /** The times of the last episode are forgotten; the new ones are asked for once the length of the episode is known. */
    private void findIntro(JSONObject item) {
        introStart = -1;
        introEnd = -1;
        creditsStart = -1;
        introsFound.clear();
        creditsFound.clear();
        introSong = creditsSong = null;
        knowsEnding = false;
        creditsVotes = 0;
        introFrom = creditsFrom = "";
        skipMode = NONE;
        skipIntro.setVisibility(View.GONE);
        introKey = item.optString("key");
        timesAsked = item.optInt("season") <= 0 || item.optInt("episode") <= 0;
        handler.post(tick);
    }

    /** Four free sites, filled in by viewers, are asked at once; after every answer the best is chosen again. */
    private void askTimes(JSONObject item, long dur) {
        timesAsked = true;
        listen(item, dur);
        String at = "&season=" + item.optInt("season") + "&episode=" + item.optInt("episode");
        String imdb = item.optString("imdb");
        if (imdb.matches("tt\\d+")) {
            ask("https://api.theintrodb.org/v4/media?imdb_id=" + imdb + at + "&duration_ms=" + dur, 1, "TheIntroDB", dur);
            ask("https://api.introdb.app/segments?imdb_id=" + imdb + at, 2, "IntroDB", dur);
            ask("https://api.skipdb.tv/api/segments?imdb_id=" + imdb + at + "&duration=" + dur / 1000, 3, "SkipDB", dur);
        }
        if (item.optInt("tmdb") > 0)
            ask("https://api.theintrodb.org/v4/media?tmdb_id=" + item.optInt("tmdb") + at + "&duration_ms=" + dur, 4, "TheIntroDB", dur);
        JSONArray mal = item.optJSONArray("mal"); // the anime's number and the episode's place in it
        if (mal != null) for (String type : new String[]{"op", "ed"})
            ask("https://api.aniskip.com/v2/skip-times/" + mal.optInt(0) + "/" + mal.optInt(1) + "?types=" + type + "&episodeLength=0", 5, "AniSkip", dur);
        if (mal != null && mal.optInt(2) > 0) {
            int show = mal.optInt(2), number = mal.optInt(1);
            String id = item.optString("askip");
            if (!id.isEmpty()) ask(() -> animeSkip(id, show, number), 5, "Anime Skip", dur);
        }
    }

    private interface Fetch {
        JSONObject get() throws Exception;
    }

    private void ask(String address, int rank, String site, long dur) {
        ask(() -> fetchTimes(address, null, null), rank, site, dur);
    }

    /** Anime Skip gives marks and not parts: a part goes on to the next mark. The answer is made like AniSkip's. */
    private static JSONObject animeSkip(String id, int show, int number) throws JSONException {
        JSONObject d = askAnimeSkip(id, "{findShowsByExternalId(service:ANILIST,serviceId:\"" + show + "\"){id externalLinks{serviceId}}}");
        JSONArray shows = d == null ? null : d.optJSONArray("findShowsByExternalId");
        JSONArray results = new JSONArray();
        for (int i = 0, tried = 0; shows != null && i < shows.length() && tried < 3 && results.length() == 0; i++) {
            JSONObject s = shows.getJSONObject(i);
            JSONArray links = s.optJSONArray("externalLinks"); // the search also returns longer numbers that begin the same
            boolean exact = false;
            for (int k = 0; links != null && k < links.length(); k++) exact |= String.valueOf(show).equals(links.getJSONObject(k).optString("serviceId"));
            if (!exact) continue;
            tried++;
            d = askAnimeSkip(id, "{findEpisodesByShowId(showId:\"" + s.getString("id") + "\"){number absoluteNumber baseDuration timestamps{at type{name}}}}");
            JSONArray all = d == null ? null : d.optJSONArray("findEpisodesByShowId");
            for (int k = 0; all != null && k < all.length(); k++) {
                JSONObject e = all.getJSONObject(k);
                String n = e.isNull("number") ? e.optString("absoluteNumber") : e.optString("number");
                if (!n.trim().equals(String.valueOf(number)) || e.optDouble("baseDuration", 0) <= 0) continue;
                List<JSONObject> marks = new ArrayList<>();
                JSONArray t = parts(e, "timestamps");
                for (int m = 0; m < t.length(); m++) marks.add(t.getJSONObject(m));
                Collections.sort(marks, (x, y) -> Double.compare(x.optDouble("at", 0), y.optDouble("at", 0)));
                for (int m = 0; m < marks.size(); m++) {
                    String name = markName(marks, m), next = markName(marks, m + 1);
                    boolean op = name.equals("Intro") || name.equals("New Intro"), ed = name.equals("Credits") || name.equals("New Credits");
                    if (!op && !ed || op && m + 1 >= marks.size()) continue;
                    double end = m + 1 < marks.size() ? marks.get(m + 1).optDouble("at") : e.optDouble("baseDuration");
                    results.put(new JSONObject().put("skipType", op ? "op" : "ed").put("episodeLength", e.optDouble("baseDuration"))
                            .put("more", ed && (next.equals("Canon") || next.equals("Must Watch")))
                            .put("interval", new JSONObject().put("startTime", marks.get(m).optDouble("at")).put("endTime", end)));
                }
            }
        }
        return results.length() == 0 ? null : new JSONObject().put("results", results);
    }

    private static String markName(List<JSONObject> marks, int i) {
        JSONObject type = i < marks.size() ? marks.get(i).optJSONObject("type") : null;
        return type == null ? "" : type.optString("name");
    }

    private static JSONObject askAnimeSkip(String id, String query) throws JSONException {
        JSONObject d = fetchTimes("https://api.anime-skip.com/graphql", id, new JSONObject().put("query", query).toString());
        return d == null ? null : d.optJSONObject("data");
    }

    private void ask(Fetch from, int rank, String site, long dur) {
        String key = introKey;
        new Thread(() -> {
            JSONObject d;
            try {
                d = from.get();
            } catch (Exception e) {
                return;
            }
            if (d == null) return;
            // the opening's start and end, the credits' start and end, and whether a scene follows them
            // and by how much later to take them when no other site agrees
            long[] f = {-1, -1, -1, 0, 0, 0};
            int r = rank;
            try {
                if (d.has("results")) r = Math.min(readAnime(d, f, dur, "op"), readAnime(d, f, dur, "ed"));
                else readTimes(d.optJSONObject("segments") != null ? d.getJSONObject("segments") : d, f);
            } catch (JSONException e) {
                return;
            }
            int good = r;
            handler.post(() -> {
                if (!key.equals(introKey)) return;
                if (f[1] > 0) introsFound.add(new Found(f[0], f[1], 0, false, good, site));
                if (f[2] > 0) creditsFound.add(new Found(f[2], f[3], f[5], f[4] > 0, good, site));
                Found a = choose(introsFound, false), c = choose(creditsFound, true);
                if (a != null && introSong == null) {
                    introStart = a.start;
                    introEnd = a.end;
                    introFrom = votes(introsFound, a, false) > 1 ? votes(introsFound, a, false) + " מאגרים" : a.site;
                }
                if (c != null && creditsSong == null) {
                    int votes = votes(creditsFound, c, true);
                    creditsVotes = votes;
                    creditsStart = c.start + (votes > 1 ? 0 : c.late);
                    creditsEnd = c.end;
                    creditsScene = c.scene;
                    creditsFrom = votes > 1 ? votes + " מאגרים" : c.site;
                }
            });
        }).start();
    }

    private void listen(JSONObject item, long dur) {
        closeEar();
        String key = item.optString("key");
        int cut = key.lastIndexOf(':');
        if (live || cut <= 0) return;
        ear = new SongEar(this, key.substring(0, cut), key, dur, new SongEar.Listener() {
            @Override
            public void ready(boolean ending) {
                if (key.equals(introKey)) knowsEnding = ending;
            }

            @Override
            public void heard(Songs.Hit hit) {
                if (!key.equals(introKey) || player == null) return;
                if (hit.tail) {
                    if (hit.start < dur / 2) return;
                    creditsSong = hit;
                    creditsStart = hit.start;
                    creditsEnd = hit.end;
                    creditsScene = dur - hit.start > 240_000; // the same music in the middle of the story
                    creditsFrom = "לפי השיר";
                } else {
                    introSong = hit;
                    introStart = hit.start;
                    introEnd = hit.end;
                    introFrom = "לפי השיר";
                }
            }
        });
        sound.to = ear;
    }

    private void closeEar() {
        if (ear == null) return;
        if (sound != null) sound.to = null;
        ear.close(introEnd > 0 ? introStart : -1, introEnd, creditsStart);
        ear = null;
    }

    private static final class Found {
        final long start, end, late;
        final boolean scene;
        final int rank; // 0: for a copy of exactly this length
        final String site;

        Found(long start, long end, long late, boolean scene, int rank, String site) {
            this.start = start;
            this.end = end;
            this.late = late;
            this.scene = scene;
            this.rank = rank;
            this.site = site;
        }
    }

    /** How many sites give about the same time: of the credits' start, or of the opening's end. */
    private static int votes(List<Found> all, Found t, boolean credits) {
        List<String> sites = new ArrayList<>();
        for (Found o : all) {
            boolean near = credits ? Math.abs(o.start - t.start) <= 8000 : Math.abs(o.end - t.end) <= 5000;
            if (near && !sites.contains(o.site)) sites.add(o.site);
        }
        return sites.size();
    }

    /**
     * The sites do not always agree, and one of them can be a minute off. A time that more sites give wins. Then the one for
     * a copy of exactly this length. Then, for the credits, the latest, so that nothing of the story is cut, and for the
     * opening the surest site.
     */
    private static Found choose(List<Found> all, boolean credits) {
        Found best = null;
        for (Found t : all) {
            if (best == null) {
                best = t;
                continue;
            }
            long by = votes(all, t, credits) - votes(all, best, credits);
            if (by == 0) by = (t.rank == 0 ? 1 : 0) - (best.rank == 0 ? 1 : 0);
            if (by == 0) by = credits ? t.start + t.late - best.start - best.late : best.rank - t.rank;
            if (by > 0) best = t;
        }
        return best;
    }

    private static JSONObject fetchTimes(String address, String client, String body) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(address).openConnection();
            c.setRequestProperty("User-Agent", MainActivity.USER_AGENT);
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            if (body != null) {
                c.setRequestProperty("X-Client-ID", client);
                c.setRequestProperty("Content-Type", "application/json");
                c.setDoOutput(true);
                c.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
            }
            if (c.getResponseCode() != 200) return null;
            StringBuilder text = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = r.readLine()) != null; ) text.append(line);
            }
            return new JSONObject(text.toString());
        } catch (Exception e) {
            return null; // no times from this site
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** The parts a site reports with enough confidence, in milliseconds. */
    private static void readTimes(JSONObject d, long[] found) throws JSONException {
        JSONArray intro = parts(d, "intro");
        for (int i = 0; i < intro.length() && found[1] < 0; i++) {
            JSONObject seg = intro.optJSONObject(i);
            if (seg == null || seg.isNull("end_ms") || seg.optDouble("confidence", 1) < 0.7) continue;
            long start = seg.isNull("start_ms") ? 0 : seg.getLong("start_ms");
            long end = seg.getLong("end_ms");
            if (end <= start) continue;
            found[0] = start;
            found[1] = end;
        }
        JSONArray credits = parts(d, d.isNull("credits") ? "outro" : "credits");
        for (int i = credits.length() - 1; i >= 0 && found[2] < 0; i--) {
            JSONObject seg = credits.optJSONObject(i);
            if (seg == null || seg.optLong("start_ms") <= 0 || seg.optDouble("confidence", 1) < 0.7) continue;
            found[2] = seg.getLong("start_ms");
            // what follows is only a look at the next episode: as if the credits went on to the end
            found[3] = seg.isNull("end_ms") || parts(d, "preview").length() > 0 ? 0 : seg.getLong("end_ms");
            found[4] = parts(d, "post_credits").length();
        }
    }

    /** The anime site: the answer for the copy whose length is nearest to this one. Returns how good it is. */
    private static int readAnime(JSONObject d, long[] found, long dur, String type) {
        JSONArray all = parts(d, "results");
        JSONObject best = null;
        double off = 0;
        for (int i = 0; i < all.length(); i++) {
            JSONObject s = all.optJSONObject(i), t = s == null ? null : s.optJSONObject("interval");
            if (t == null || !type.equals(s.optString("skipType")) || t.optDouble("endTime", 0) <= t.optDouble("startTime", 0)) continue;
            double o = dur - s.optDouble("episodeLength", 0) * 1000;
            if (best != null && Math.abs(o) >= Math.abs(off)) continue;
            best = s;
            off = o;
        }
        if (best == null) return 9;
        boolean same = Math.abs(off) <= 2000;
        long start = Math.round(best.optJSONObject("interval").optDouble("startTime") * 1000);
        long end = Math.round(best.optJSONObject("interval").optDouble("endTime") * 1000);
        if ("op".equals(best.optString("skipType"))) {
            found[0] = start;
            found[1] = end;
        } else {
            // in a longer copy the credits are taken later, so that nothing of the story is cut
            found[2] = start;
            found[5] = same ? 0 : Math.max(0, Math.round(off));
            found[4] = Math.abs(off) > 30_000 || best.optBoolean("more") ? 1 : 0;
        }
        return same ? 0 : 5;
    }

    private String timesText() {
        return title.getText() + "\n"
                + (introEnd > 0 ? "פתיח: " + clock(introStart) + " עד " + clock(introEnd) + " (" + introFrom + ")" : "פתיח: לא נמצא זמן") + "\n"
                + (creditsStart > 0 ? "סוף התוכן: " + clock(creditsStart) + " (" + creditsFrom + ")" : "סוף התוכן: לא נמצא זמן");
    }

    private static String clock(long ms) {
        return String.format("%d:%02d", ms / 60_000, ms / 1000 % 60);
    }

    /** One site sends a list of parts, the other a single one. */
    private static JSONArray parts(JSONObject d, String name) {
        Object got = d.opt(name);
        if (got instanceof JSONArray) return (JSONArray) got;
        return got instanceof JSONObject ? new JSONArray().put(got) : new JSONArray();
    }

    /** What the button is for at this place of the episode. */
    private int skipUse() {
        if (sidePanel.getVisibility() == View.VISIBLE || episodesPanel.getVisibility() == View.VISIBLE
                || error.getVisibility() == View.VISIBLE) return NONE;
        long now = player.getCurrentPosition(), dur = player.getDuration();
        if (introEnd > 0 && now >= introStart && now < introEnd - 1000) return INTRO;
        JSONObject item = items.optJSONObject(index);
        if (live || creditsStay || dur <= 0 || index + 1 >= items.length() || item == null || item.optInt("episode") <= 0) return NONE;
        // times that do not fit this copy of the episode are not used
        if (creditsStart > dur / 2 && creditsStart < dur - 3000) {
            if (now < creditsStart) return NONE;
            // one site alone is not enough when the closing song is known and was not heard yet
            if (creditsSong == null && creditsVotes < 2 && knowsEnding) return NEXT;
            return creditsScene || creditsEnd > 0 && dur - creditsEnd > 40_000 ? NEXT : NEXT_AUTO;
        }
        return dur > 300_000 && dur - now < NEXT_LAST ? NEXT : NONE;
    }

    /** Shows the button while there is a use for it; checks twice a second. */
    private void checkIntro() {
        if (player == null || seekStuck()) return; // a new player starts this again
        handler.postDelayed(tick, 500);
        checkSleep();
        if (slept) return;
        if (!timesAsked && player.getDuration() > 0) askTimes(items.optJSONObject(index), player.getDuration());
        // the sound comes a little before it is heard; a far place means that the times are counted differently here
        if (ear != null && ear.place >= 0 && player.isPlaying() && SystemClock.elapsedRealtime() - sideKeyAt > 5000
                && Math.abs(ear.place - player.getCurrentPosition()) > 8000 && ++earOff > 6) {
            sound.to = null;
            ear = null;
            introSong = creditsSong = null;
        } else if (ear != null && Math.abs(ear.place - player.getCurrentPosition()) <= 8000) earOff = 0;
        int use = skipUse();
        if (use != skipMode) {
            skipMode = use;
            nextLeft = NEXT_WAIT;
            nextSeen = SystemClock.elapsedRealtime();
            skipIntro.setText(use == INTRO ? "דלג על הפתיח" : "לפרק הבא");
            showSkip(use != NONE);
        }
        if (use != NEXT_AUTO) return;
        long at = SystemClock.elapsedRealtime();
        if (at - sideKeyAt < 3000) nextLeft = NEXT_WAIT; // the viewer is still moving along the bar
        else if (player.isPlaying()) nextLeft -= at - nextSeen; // the seconds pass only while the film does
        nextSeen = at;
        if (nextLeft <= 0) skip();
        else skipIntro.setText("לפרק הבא (" + (nextLeft + 999) / 1000 + ")");
    }

    private void skip() {
        if (player == null) return;
        if (skipMode == INTRO) player.seekTo(introEnd);
        else if (skipMode != NONE) {
            watched = true; // the credits were left out, so the episode counts as seen to its end
            move(1);
            watched = false;
            view.hideController();
            return;
        }
        skipMode = NONE;
        showSkip(false);
    }

    /** On the TV the button takes the focus when it appears, so OK skips even while the controls are on screen. */
    private void showSkip(boolean on) {
        boolean had = skipIntro.isFocused();
        // not while the viewer is moving along the seek bar
        boolean seeking = SystemClock.elapsedRealtime() - sideKeyAt < 3000;
        View bar = view.findViewById(androidx.media3.ui.R.id.exo_progress);
        skipIntro.setVisibility(on ? View.VISIBLE : View.GONE);
        if (on && !seeking && (skipMode == INTRO || creditsStart > 0)) skipIntro.requestFocus();
        if (!on && had && view.isControllerFullyVisible() && bar != null) bar.requestFocus();
    }

    /** Tries the item's other address, waits and tries again, and only then gives up with a message. */
    private void failed(PlaybackException e) {
        if (!live && player.getCurrentPosition() > 0) start = player.getCurrentPosition();
        failures++;
        source++;
        if (failures <= (live ? 6 : 2)) {
            handler.postDelayed(this::load, failures == 1 ? 0 : 2000);
            return;
        }
        if (version() > 0) { // the other copy does not play: back to the one of this entry
            note("הגרסה הזאת לא עובדת, חזרנו לגרסה הראשונה");
            picked = "";
            source = 0;
            failures = 0;
            load();
            return;
        }
        String why = "הניגון נכשל.";
        if (e != null && e.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
            why = "השרת סירב לשדר. ייתכן שהמנוי פתוח כבר במכשיר אחר, או שהשידור לא זמין כרגע.";
        else if (e != null && e.errorCode >= 2000 && e.errorCode < 3000)
            why = "אין חיבור לשרת. בדוק את האינטרנט ונסה שוב.";
        else if (e != null && e.errorCode >= 4000 && e.errorCode < 5000)
            why = "המכשיר לא תומך בפורמט של הסרטון הזה.";
        errorText.setText(why);
        error.setVisibility(View.VISIBLE);
        view.hideController();
        findViewById(R.id.retry).requestFocus();
    }

    private void remember() {
        if (player == null || live || player.getDuration() <= 0) return;
        start = player.getCurrentPosition();
        try {
            JSONObject p = new JSONObject();
            p.put("pos", watched || player.getPlaybackState() == Player.STATE_ENDED ? player.getDuration() : start);
            p.put("dur", player.getDuration());
            positions.put(items.getJSONObject(index).getString("key"), p);
        } catch (JSONException ignored) {
            // nothing to remember for this item
        }
    }

    private void move(int step) {
        int to = index + step;
        if (live) to = (to + items.length()) % items.length();
        if (to < 0 || to >= items.length()) return;
        remember();
        index = to;
        source = 0;
        failures = 0;
        start = 0;
        creditsStay = false;
        seekWaits(false);
        load();
        view.showController();
    }

    @Override
    protected void onStop() {
        super.onStop();
        Downloads.hold(false);
        if (player == null) return;
        handler.removeCallbacksAndMessages(null);
        closeEar();
        view.setPlayer(null);
        player.release();
        player = null;
    }

    @Override
    protected void onPause() {
        // Runs before MainActivity.onResume, which reads the result.
        if (player != null) {
            if (!slept) remember();
            player.pause();
            try {
                JSONObject r = new JSONObject();
                r.put("last", items.getJSONObject(slept && !live && awakeIndex >= 0 ? awakeIndex : index).getString("key"));
                if (slept) r.put("slept", true);
                r.put("positions", positions);
                r.put("picked", picked);
                result = r.toString();
            } catch (JSONException ignored) {
                // the lists simply keep the older positions
            }
        }
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("index", index);
        out.putLong("start", start);
        out.putString("picked", picked);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (items == null) return super.dispatchKeyEvent(e);
        if (askedAt > 0) { // the key only says that someone is here
            if (e.getAction() == KeyEvent.ACTION_DOWN) quiet = e.getKeyCode();
            if (quiet == e.getKeyCode()) awake();
            return true;
        }
        if (quiet == e.getKeyCode()) {
            if (e.getAction() == KeyEvent.ACTION_UP) quiet = 0;
            return true;
        }
        awake();
        int k = e.getKeyCode();
        // with a panel open, Back closes it and the other keys move through its list
        if (sidePanel.getVisibility() == View.VISIBLE) {
            if (k == KeyEvent.KEYCODE_BACK) {
                if (e.getAction() == KeyEvent.ACTION_UP) hideSide();
                return true;
            }
            return super.dispatchKeyEvent(e);
        }
        if (episodesPanel.getVisibility() == View.VISIBLE) {
            if (k == KeyEvent.KEYCODE_BACK) {
                if (e.getAction() == KeyEvent.ACTION_UP) hideEpisodes();
                return true;
            }
            return super.dispatchKeyEvent(e);
        }
        // Back first takes the controls off the screen and stays on the film or episode; with nothing on screen it leaves
        if (k == KeyEvent.KEYCODE_BACK) {
            if (skipMode == NEXT_AUTO) { // stay with the credits
                if (e.getAction() == KeyEvent.ACTION_UP) {
                    creditsStay = true;
                    skipMode = NONE;
                    showSkip(false);
                }
                return true;
            }
            if (view.isControllerFullyVisible()) {
                if (e.getAction() == KeyEvent.ACTION_UP) view.hideController();
            } else if (e.getAction() == KeyEvent.ACTION_UP) {
                finish();
            }
            return true;
        }
        boolean failedNow = error.getVisibility() == View.VISIBLE;
        if (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT) sideKeyAt = SystemClock.elapsedRealtime();
        // Up from the controls goes to the skip button
        if (k == KeyEvent.KEYCODE_DPAD_UP && skipIntro.getVisibility() == View.VISIBLE && !skipIntro.isFocused()) {
            skipIntro.requestFocus();
            return true;
        }
        // Left or right with nothing on screen: the controls come up with the seek bar in focus, and the key moves the film
        if ((k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT) && !live && !failedNow
                && !view.isControllerFullyVisible()) {
            view.showController();
            View bar = view.findViewById(androidx.media3.ui.R.id.exo_progress);
            if (bar != null) {
                bar.requestFocus();
                bar.dispatchKeyEvent(e);
                return true;
            }
        }
        // While watching live TV with nothing on screen, up/down on the remote zaps.
        boolean zap = live && !failedNow && !view.isControllerFullyVisible();
        int step = 0;
        if (k == KeyEvent.KEYCODE_CHANNEL_UP || zap && k == KeyEvent.KEYCODE_DPAD_UP) step = 1;
        if (k == KeyEvent.KEYCODE_CHANNEL_DOWN || zap && k == KeyEvent.KEYCODE_DPAD_DOWN) step = -1;
        if (step != 0) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                move(step);
                view.hideController();
            }
            return true;
        }
        // On the TV remote, OK skips while the button is in focus, or on screen with the controls hidden.
        if ((k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER)
                && skipIntro.getVisibility() == View.VISIBLE && (skipIntro.isFocused() || !view.isControllerFullyVisible() && (skipMode == INTRO || creditsStart > 0))) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) skip();
            return true;
        }
        // OK while the time line is in focus stops the film or goes on with it. A place that is just being chosen is jumped to first
        View line = view.findViewById(androidx.media3.ui.R.id.exo_progress);
        if ((k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER)
                && !failedNow && player != null && line != null && line.isFocused() && view.isControllerFullyVisible()) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                super.dispatchKeyEvent(e);
                androidx.media3.common.util.Util.handlePlayPauseButtonAction(player);
                view.showController();
            }
            return true;
        }
        if (super.dispatchKeyEvent(e)) return true;
        return k != KeyEvent.KEYCODE_BACK && !failedNow && view.dispatchKeyEvent(e);
    }

    /** Points the previous/next buttons at the channel or episode list. */
    private class Controls extends ForwardingPlayer {
        Controls(Player p) {
            super(p);
        }

        @Override
        public void seekBack() {
            seekTo(Math.max(0, getCurrentPosition() - 10_000));
        }

        @Override
        public void seekForward() {
            seekTo(getCurrentPosition() + 10_000);
        }

        @Override
        public Player.Commands getAvailableCommands() {
            return super.getAvailableCommands().buildUpon()
                    .addIf(COMMAND_SEEK_TO_NEXT, isCommandAvailable(COMMAND_SEEK_TO_NEXT))
                    .addIf(COMMAND_SEEK_TO_PREVIOUS, isCommandAvailable(COMMAND_SEEK_TO_PREVIOUS))
                    .build();
        }

        @Override
        public boolean isCommandAvailable(int command) {
            if (command == COMMAND_SEEK_TO_NEXT) return live ? items.length() > 1 : index + 1 < items.length();
            if (command == COMMAND_SEEK_TO_PREVIOUS) return live ? items.length() > 1 : index > 0;
            return super.isCommandAvailable(command);
        }

        @Override
        public void seekToNext() {
            move(1);
        }

        @Override
        public void seekToPrevious() {
            move(-1);
        }
    }
}
