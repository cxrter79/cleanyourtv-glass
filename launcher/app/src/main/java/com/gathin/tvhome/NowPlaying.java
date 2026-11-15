package com.gathin.tvhome;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.TransitionDrawable;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.List;
import java.util.Locale;

/**
 * Now playing on Home (config.xml now_playing). While an app's media session plays or is paused with a track, the
 * artwork, softly blurred, fills the screen behind Home, the dock band takes its colour, and the track sits above
 * the dock with the controls that session supports and the Glass Current ribbon, which seeks 15 seconds per Left or
 * Right while focused. Listen grows the artwork into a full-screen listening view; Back shrinks it back and returns
 * focus to where it was.
 *
 * The sessions come from MediaSessionManager, which hands them only to an enabled notification listener
 * (MediaListener). Without that access nothing is shown.
 */
final class NowPlaying {

    /** What NowPlaying needs from Home. */
    interface Host {
        /** Focus back to the dock tile it was on. */
        void focusDock();

        /** Focus to the first top-bar button. */
        void focusTopBar();

        /** The dock tiles' bounds in root coordinates (layout positions); false before they are laid out. */
        boolean dockTiles(Rect out);

        /** The dock band in this colour; 0 restores its own. */
        void setDockTint(int argb);
    }

    private static final String TAG = "NowPlaying";
    private static final long SEEK_STEP_MS = 15_000;
    /**
     * A seek's position is shown until the session reports a position near it, or for this long: right after a seek
     * an app can still report its old place (Spotify does while it buffers), and showing that made the ribbon jump back.
     */
    private static final long SEEK_HOLD_MS = 6_000;
    /** Presses this close together make one seek: the ribbon moves on each press, the app seeks once they stop. */
    private static final long SEEK_SETTLE_MS = 450;
    /** How far from the target (plus the time since) a reported position may be and still count as the seek's. */
    private static final long SEEK_NEAR_MS = 2_000;
    private static final long TICK_MS = 200;
    /** The dock band's top edge sits this far above its tiles (DockDecoration's pad). */
    private static final float BAND_PAD_DP = 14f;
    /** Glass Current's baseline sits this far above the dock band. */
    private static final float RIBBON_CLEARANCE_DP = 25f;
    /** GlassCurrentView draws its baseline this far above its bottom edge. */
    private static final float RIBBON_BASELINE_INSET_DP = 6f;
    private static final float HOME_ART_RADIUS_DP = 14f;
    private static final float LISTEN_ART_RADIUS_DP = 26f;
    /** Room around the block for the artwork's shadow, which Home's root would otherwise cut at the block's edge. */
    private static final float SHADOW_ROOM_DP = 24f;
    /** The blurred backdrop is worked on this small and stretched over the screen. */
    private static final int BLUR_W = 160, BLUR_H = 90;

    private final Activity activity;
    private final FrameLayout root;
    private final View homeContent;
    private final Host host;
    private final float density;
    private final boolean animations;
    private final boolean overshoot;
    private final MediaSessionManager sessions;
    private final ComponentName listener;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final ImageView backdrop;
    private final View scrim;
    private final View block;
    private final ImageView art;
    private final TextView title, artist, elapsed, remaining;
    private final TextView previous, play, next, listen, open;
    private final View ribbonFrame;
    private final GlassCurrentView ribbon;

    private final View listening;
    private final ImageView listenArt;
    private final View listenInfo;
    private final TextView listenSource, listenTitle, listenArtist, listenAlbum, listenElapsed, listenRemaining;
    private final TextView listenPrevious, listenPlay, listenNext, listenOpen;
    private final View listenRibbonFrame;
    private final GlassCurrentView listenRibbon;

    private MediaController controller;
    private boolean started;
    private boolean shown;
    private boolean inListening;
    private boolean transitioning;
    private ValueAnimator transition;
    private View returnFocus;
    /** The last control focused on Home, which Up from the ribbon goes back to. */
    private View lastControl;
    private String trackKey = "";
    private int dockTint;
    private long seekTarget = -1;
    private long seekAt;
    /** Left/Right moved the target but the app hasn't been asked yet (sendSeek runs once the presses stop). */
    private boolean seekPending;
    /** Title, artist and album of the track shown; a new one drops a seek made in the old one. */
    private String lastTrack = "";
    private final Runnable sendSeek = () -> {
        seekPending = false;
        if (controller == null || seekTarget < 0) return;
        // Where the ribbon shows now: the target moved on by the time since the last press, if it's playing.
        long target = seekTarget + (isPlaying() ? SystemClock.elapsedRealtime() - seekAt : 0);
        long d = duration();
        if (d > 0) target = Math.min(target, d - 1000);
        seekTarget = Math.max(0, target);
        seekAt = SystemClock.elapsedRealtime();
        controller.getTransportControls().seekTo(seekTarget);
    };
    private final Rect placed = new Rect();
    private float artRadius;

    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsChanged = this::choose;
    /** Access granted while Home was already up (the install script grants it after starting Home): try again. */
    private final Runnable retryAccess = () -> {
        if (started) start();
    };

    private final MediaController.Callback callback = new MediaController.Callback() {
        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            if (state != null && seekTarget >= 0 && !seekPending && state.getLastPositionUpdateTime() > seekAt
                    && seekArrived(state)) seekTarget = -1;
            refresh();
        }

        @Override
        public void onMetadataChanged(MediaMetadata metadata) {
            refresh();
        }

        @Override
        public void onSessionDestroyed() {
            setController(null);
            if (started) choose(activeSessions());
        }
    };

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (pausedTooLong(controller == null ? null : controller.getPlaybackState())) {
                refresh();
                return;
            }
            updateProgress();
            if (shown) handler.postDelayed(this, TICK_MS);
        }
    };

    NowPlaying(Activity activity, FrameLayout root, View homeContent, View insertAbove, Host host,
               boolean animations, boolean overshoot) {
        this.activity = activity;
        this.root = root;
        this.homeContent = homeContent;
        this.host = host;
        this.animations = animations;
        this.overshoot = overshoot;
        density = activity.getResources().getDisplayMetrics().density;
        sessions = activity.getSystemService(MediaSessionManager.class);
        listener = MediaSessions.listener(activity);

        // The backdrop and its scrim go just above the wallpaper, under everything Home draws.
        int at = root.indexOfChild(insertAbove);
        backdrop = new ImageView(activity);
        backdrop.setScaleType(ImageView.ScaleType.FIT_XY);
        backdrop.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        backdrop.setVisibility(View.GONE);
        root.addView(backdrop, at, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        scrim = new View(activity);
        scrim.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        scrim.setVisibility(View.GONE);
        root.addView(scrim, at + 1, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LayoutInflater inflater = LayoutInflater.from(activity);
        block = inflater.inflate(R.layout.now_playing, root, false);
        root.addView(block, root.indexOfChild(homeContent) + 1);
        art = block.findViewById(R.id.npArt);
        title = block.findViewById(R.id.npTitle);
        artist = block.findViewById(R.id.npArtist);
        elapsed = block.findViewById(R.id.npElapsed);
        remaining = block.findViewById(R.id.npRemaining);
        previous = block.findViewById(R.id.npPrevious);
        play = block.findViewById(R.id.npPlay);
        next = block.findViewById(R.id.npNext);
        listen = block.findViewById(R.id.npListen);
        open = block.findViewById(R.id.npOpen);
        ribbonFrame = block.findViewById(R.id.npRibbonFrame);
        ribbon = block.findViewById(R.id.npRibbon);

        listening = inflater.inflate(R.layout.listening, root, false);
        root.addView(listening);
        listenArt = listening.findViewById(R.id.lvArt);
        listenInfo = listening.findViewById(R.id.lvInfo);
        listenSource = listening.findViewById(R.id.lvSource);
        listenTitle = listening.findViewById(R.id.lvTitle);
        listenArtist = listening.findViewById(R.id.lvArtist);
        listenAlbum = listening.findViewById(R.id.lvAlbum);
        listenElapsed = listening.findViewById(R.id.lvElapsed);
        listenRemaining = listening.findViewById(R.id.lvRemaining);
        listenPrevious = listening.findViewById(R.id.lvPrevious);
        listenPlay = listening.findViewById(R.id.lvPlay);
        listenNext = listening.findViewById(R.id.lvNext);
        listenOpen = listening.findViewById(R.id.lvOpen);
        listenRibbonFrame = listening.findViewById(R.id.lvRibbonFrame);
        listenRibbon = listening.findViewById(R.id.lvRibbon);

        artRadius = HOME_ART_RADIUS_DP * density;
        art.setOutlineProvider(rounded(() -> HOME_ART_RADIUS_DP * density));
        art.setClipToOutline(true);
        // The listening artwork's corners follow the transition (artRadius), so they stay continuous while it grows.
        listenArt.setOutlineProvider(rounded(() -> artRadius / Math.max(0.01f, listenArt.getScaleX())));
        listenArt.setClipToOutline(true);

        wireHome();
        wireListening();
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (shown) place();
        });
    }

    private interface Radius {
        float px();
    }

    private static ViewOutlineProvider rounded(Radius radius) {
        return new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius.px());
            }
        };
    }

    // ---- lifecycle -------------------------------------------------------------------------------

    void start() {
        started = true;
        if (sessions == null) return;
        try {
            sessions.addOnActiveSessionsChangedListener(sessionsChanged, listener, handler);
        } catch (SecurityException e) {
            Log.i(TAG, "no notification access for MediaListener yet; now playing waits for it");
            handler.removeCallbacks(retryAccess);
            handler.postDelayed(retryAccess, 5_000);
            return;
        }
        choose(activeSessions());
        if (shown) {
            ribbon.setRunning(!inListening);
            handler.removeCallbacks(tick);
            handler.post(tick);
        }
    }

    void stop() {
        started = false;
        handler.removeCallbacks(retryAccess);
        if (sessions != null) {
            try {
                sessions.removeOnActiveSessionsChangedListener(sessionsChanged);
            } catch (RuntimeException ignored) {
                // never registered
            }
        }
        if (controller != null) controller.unregisterCallback(callback);
        controller = null;
        closeListeningNow();
        ribbon.setRunning(false);
        listenRibbon.setRunning(false);
        handler.removeCallbacks(tick);
    }

    private List<MediaController> activeSessions() {
        return MediaSessions.active(sessions, listener);
    }

    /** The session to show (MediaSessions.choose, which the Control Center's tile uses too). */
    private void choose(List<MediaController> list) {
        setController(MediaSessions.choose(list));
    }

    private void setController(MediaController c) {
        boolean same = c != null && controller != null && c.getSessionToken().equals(controller.getSessionToken());
        if (!same) {
            if (controller != null) controller.unregisterCallback(callback);
            controller = c;
            cancelSeek();
            if (controller != null) controller.registerCallback(callback, handler);
        }
        refresh();
    }

    private static boolean pausedTooLong(PlaybackState s) {
        return MediaSessions.pausedTooLong(s);
    }

    // ---- state -----------------------------------------------------------------------------------

    private void refresh() {
        PlaybackState state = controller == null ? null : controller.getPlaybackState();
        MediaMetadata meta = controller == null ? null : controller.getMetadata();
        if (!started || !MediaSessions.showable(controller)) {
            hide();
            return;
        }
        bindMetadata(meta);
        bindState(state);
        show();
        updateProgress();
    }

    private void bindMetadata(MediaMetadata meta) {
        String t = meta.getString(MediaMetadata.METADATA_KEY_TITLE);
        String a = MediaSessions.artist(meta);
        String album = meta.getString(MediaMetadata.METADATA_KEY_ALBUM);
        title.setText(t);
        artist.setText(a);
        artist.setVisibility(a == null ? View.GONE : View.VISIBLE);
        listenTitle.setText(t);
        listenArtist.setText(a);
        listenArtist.setVisibility(a == null ? View.GONE : View.VISIBLE);
        listenAlbum.setText(album);
        listenAlbum.setVisibility(album == null ? View.GONE : View.VISIBLE);
        String app = appLabel();
        listenSource.setText(activity.getString(R.string.now_playing_source, app));
        open.setText(app);
        listenOpen.setText(app);

        String track = t + '\n' + a + '\n' + album;
        if (!track.equals(lastTrack)) {
            if (!lastTrack.isEmpty()) cancelSeek();
            lastTrack = track;
        }
        Bitmap cover = artwork(meta);
        String key = t + '\n' + a + '\n' + album + '\n' + (cover != null);
        if (key.equals(trackKey)) return;
        trackKey = key;
        if (cover == null) cover = iconArt();
        art.setImageBitmap(cover);
        listenArt.setImageBitmap(cover);
        if (cover == null) return;
        Bitmap blurred = blurred(cover);
        int[] colours = colours(blurred);
        setBackdrop(blurred);
        scrim.setBackground(scrimFor(colours[2]));
        int accent = blend(colours[1], 0xFFFFFFFF, 0.55f);
        ribbon.setAccent(accent);
        listenRibbon.setAccent(accent);
        dockTint = (0xA6 << 24) | (blend(colours[0], 0xFF000000, 0.45f) & 0xFFFFFF);
        if (shown) host.setDockTint(dockTint);
    }

    private void bindState(PlaybackState state) {
        long actions = state.getActions();
        boolean playing = state.getState() == PlaybackState.STATE_PLAYING
                || state.getState() == PlaybackState.STATE_BUFFERING;
        boolean canToggle = (actions & PlaybackState.ACTION_PLAY_PAUSE) != 0
                || (actions & (playing ? PlaybackState.ACTION_PAUSE : PlaybackState.ACTION_PLAY)) != 0;
        for (TextView b : new TextView[] {play, listenPlay}) {
            b.setVisibility(canToggle ? View.VISIBLE : View.GONE);
            b.setCompoundDrawablesRelativeWithIntrinsicBounds(playing ? R.drawable.ic_np_pause : R.drawable.ic_np_play, 0, 0, 0);
            b.setContentDescription(activity.getString(playing ? R.string.now_playing_pause : R.string.now_playing_play));
        }
        int prev = (actions & PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0 ? View.VISIBLE : View.GONE;
        int nxt = (actions & PlaybackState.ACTION_SKIP_TO_NEXT) != 0 ? View.VISIBLE : View.GONE;
        previous.setVisibility(prev);
        listenPrevious.setVisibility(prev);
        next.setVisibility(nxt);
        listenNext.setVisibility(nxt);
        // The app pill shows only in the full-screen Listen view; Home's row keeps just the controls and Listen.
        int openable = launchIntent() != null ? View.VISIBLE : View.GONE;
        open.setVisibility(View.GONE);
        listenOpen.setVisibility(openable);
        boolean seekable = canSeek();
        ribbon.setFocusable(seekable);
        listenRibbon.setFocusable(seekable);
        firstMargin(previous, play, next, listen);
        firstMargin(listenPrevious, listenPlay, listenNext, listenOpen);
        if (!seekable && (ribbon.isFocused() || listenRibbon.isFocused())) focusControl(inListening);
    }

    /** The first shown button of a row starts flush with the artwork's column. */
    private void firstMargin(View... row) {
        boolean first = true;
        for (View v : row) {
            if (v.getVisibility() != View.VISIBLE) continue;
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) v.getLayoutParams();
            int want = first ? 0 : Math.round((v == listen || v == listenOpen ? 18 : 10) * density);
            if (lp.getMarginStart() != want) {
                lp.setMarginStart(want);
                v.setLayoutParams(lp);
            }
            first = false;
        }
    }

    private boolean canSeek() {
        PlaybackState s = controller == null ? null : controller.getPlaybackState();
        return s != null && (s.getActions() & PlaybackState.ACTION_SEEK_TO) != 0 && duration() > 0;
    }

    private long duration() {
        MediaMetadata m = controller == null ? null : controller.getMetadata();
        return m == null ? 0 : Math.max(0, m.getLong(MediaMetadata.METADATA_KEY_DURATION));
    }

    /** Where the track is now: the session's last position moved on by the time since, at its speed. */
    private long position() {
        PlaybackState s = controller == null ? null : controller.getPlaybackState();
        if (s == null) return 0;
        long now = SystemClock.elapsedRealtime();
        boolean playing = s.getState() == PlaybackState.STATE_PLAYING;
        long pos;
        if (seekTarget >= 0 && (seekPending || now - seekAt < SEEK_HOLD_MS)) {
            pos = seekTarget + (playing ? now - seekAt : 0);
        } else {
            seekTarget = -1;
            pos = s.getPosition();
            if (playing && s.getLastPositionUpdateTime() > 0) {
                pos += (long) ((now - s.getLastPositionUpdateTime()) * s.getPlaybackSpeed());
            }
        }
        long d = duration();
        return Math.max(0, d > 0 ? Math.min(pos, d) : pos);
    }

    private void updateProgress() {
        if (controller == null) return;
        long d = duration();
        long pos = position();
        float p = d > 0 ? pos / (float) d : -1f;
        ribbon.setProgress(p);
        listenRibbon.setProgress(p);
        String e = clock(pos);
        String r = d > 0 ? "-" + clock(d - pos) : "";
        setIfChanged(elapsed, e);
        setIfChanged(listenElapsed, e);
        setIfChanged(remaining, r);
        setIfChanged(listenRemaining, r);
    }

    private static void setIfChanged(TextView v, String text) {
        if (!text.contentEquals(v.getText())) v.setText(text);
    }

    private static String clock(long ms) {
        long s = Math.max(0, ms) / 1000;
        return s >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
                : String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }

    // ---- actions ---------------------------------------------------------------------------------

    private void togglePlay() {
        if (controller == null) return;
        PlaybackState s = controller.getPlaybackState();
        boolean playing = s != null && (s.getState() == PlaybackState.STATE_PLAYING
                || s.getState() == PlaybackState.STATE_BUFFERING);
        if (playing) controller.getTransportControls().pause();
        else controller.getTransportControls().play();
    }

    /**
     * One 15-second step back (-1) or forward (1), held to the track. The ribbon moves at once; the app is asked once
     * the presses stop, so several presses make one seek instead of one rebuffer each.
     */
    private void seek(int direction) {
        if (!canSeek()) return;
        long d = duration();
        long target = Math.max(0, Math.min(position() + direction * SEEK_STEP_MS, d - 1000));
        seekTarget = target;
        seekAt = SystemClock.elapsedRealtime();
        seekPending = true;
        handler.removeCallbacks(sendSeek);
        handler.postDelayed(sendSeek, SEEK_SETTLE_MS);
        updateProgress();
    }

    private void cancelSeek() {
        handler.removeCallbacks(sendSeek);
        seekPending = false;
        seekTarget = -1;
    }

    private boolean isPlaying() {
        PlaybackState s = controller == null ? null : controller.getPlaybackState();
        return s != null && s.getState() == PlaybackState.STATE_PLAYING;
    }

    /**
     * The session reports the seek's position: between just before the target and the target plus the time since
     * (it may have been buffering), so its old place, at least a step away, doesn't count.
     */
    private boolean seekArrived(PlaybackState state) {
        long now = SystemClock.elapsedRealtime();
        long reported = state.getPosition();
        if (state.getState() == PlaybackState.STATE_PLAYING && state.getLastPositionUpdateTime() > 0) {
            reported += (long) ((now - state.getLastPositionUpdateTime()) * state.getPlaybackSpeed());
        }
        return reported >= seekTarget - SEEK_NEAR_MS && reported <= seekTarget + (now - seekAt) + SEEK_NEAR_MS;
    }

    private Intent launchIntent() {
        if (controller == null) return null;
        PackageManager pm = activity.getPackageManager();
        String pkg = controller.getPackageName();
        Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
        return i != null ? i : pm.getLaunchIntentForPackage(pkg);
    }

    private void openApp() {
        Intent i = launchIntent();
        if (i == null) return;
        try {
            activity.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) {
            Log.w(TAG, "could not open " + controller.getPackageName(), e);
        }
    }

    private String appLabel() {
        if (controller == null) return "";
        PackageManager pm = activity.getPackageManager();
        try {
            ApplicationInfo info = pm.getApplicationInfo(controller.getPackageName(), 0);
            return pm.getApplicationLabel(info).toString();
        } catch (PackageManager.NameNotFoundException e) {
            return controller.getPackageName();
        }
    }

    // ---- showing and hiding ----------------------------------------------------------------------

    private void show() {
        if (shown) return;
        shown = true;
        place();
        for (View v : new View[] {backdrop, scrim, block}) {
            v.animate().cancel();
            v.setVisibility(View.VISIBLE);
            if (animations) {
                v.setAlpha(0f);
                v.animate().alpha(1f).setDuration(v == block ? 360 : 600).setListener(null).start();
            } else {
                v.setAlpha(1f);
            }
        }
        host.setDockTint(dockTint);
        ribbon.setRunning(started && !inListening);
        handler.removeCallbacks(tick);
        handler.post(tick);
    }

    private void hide() {
        if (!shown) return;
        shown = false;
        closeListeningNow();
        boolean hadFocus = block.hasFocus();
        for (View v : new View[] {backdrop, scrim, block}) {
            v.animate().cancel();
            if (animations) {
                v.animate().alpha(0f).setDuration(400).setListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        if (!shown) v.setVisibility(View.GONE);
                    }
                }).start();
            } else {
                v.setVisibility(View.GONE);
            }
        }
        host.setDockTint(0);
        ribbon.setRunning(false);
        handler.removeCallbacks(tick);
        trackKey = "";
        if (hadFocus) host.focusDock();
    }

    /** Over the dock tiles' width, with Glass Current's baseline RIBBON_CLEARANCE_DP above the dock band. */
    private void place() {
        Rect tiles = new Rect();
        if (!host.dockTiles(tiles) || root.getHeight() == 0) {
            root.postDelayed(() -> {
                if (shown && placed.isEmpty()) place();
            }, 100);
            return;
        }
        float bandTop = tiles.top - BAND_PAD_DP * density;
        float baseline = bandTop - RIBBON_CLEARANCE_DP * density;
        int bottom = Math.round(baseline + RIBBON_BASELINE_INSET_DP * density);
        Rect want = new Rect(tiles.left, 0, tiles.right, bottom);
        if (want.equals(placed)) return;
        placed.set(want);
        int room = Math.round(SHADOW_ROOM_DP * density);
        // Room below too: root clips the block at its bottom, which is the ribbon's, and the focused playhead's halo
        // reaches past it at the start of a track, where the ribbon sits lowest.
        block.setPadding(room, 0, room, room);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) block.getLayoutParams();
        lp.gravity = Gravity.BOTTOM | Gravity.START;
        lp.leftMargin = tiles.left - room;
        lp.width = tiles.width() + 2 * room;
        lp.bottomMargin = root.getHeight() - bottom - room;
        block.setLayoutParams(lp);
    }

    // ---- focus -----------------------------------------------------------------------------------

    boolean isShown() {
        return shown;
    }

    /** Up from the dock: the ribbon when it can seek, else the controls. */
    boolean focusFromDock() {
        if (!shown || inListening) return false;
        if (ribbon.isFocusable()) return ribbon.requestFocus();
        return focusControl(false);
    }

    /** Down from the top bar: the controls. */
    boolean focusFromTopBar() {
        if (!shown || inListening) return false;
        return focusControl(false) || (ribbon.isFocusable() && ribbon.requestFocus());
    }

    private boolean focusControl(boolean inView) {
        View[] row = inView ? new View[] {listenPlay, listenNext, listenPrevious, listenOpen}
                : new View[] {lastControl, play, next, previous, listen, open};
        for (View v : row) {
            if (v != null && v.getVisibility() == View.VISIBLE && v.requestFocus()) return true;
        }
        return false;
    }

    private void wireHome() {
        View[] row = {previous, play, next, listen, open};
        for (View v : row) {
            v.setOnKeyListener((view, keyCode, event) -> rowKey(row, view, keyCode, event, false));
            v.setOnFocusChangeListener(liftListener(() -> lastControl = v));
        }
        previous.setOnClickListener(v -> {
            if (controller != null) controller.getTransportControls().skipToPrevious();
        });
        next.setOnClickListener(v -> {
            if (controller != null) controller.getTransportControls().skipToNext();
        });
        play.setOnClickListener(v -> togglePlay());
        listen.setOnClickListener(v -> openListening());
        open.setOnClickListener(v -> openApp());
        ribbon.setOnKeyListener((v, keyCode, event) -> ribbonKey(keyCode, event, false));
        ribbon.setOnClickListener(v -> togglePlay());
    }

    private void wireListening() {
        View[] row = {listenPrevious, listenPlay, listenNext, listenOpen};
        for (View v : row) {
            v.setOnKeyListener((view, keyCode, event) -> rowKey(row, view, keyCode, event, true));
            v.setOnFocusChangeListener(liftListener(null));
        }
        listenPrevious.setOnClickListener(v -> {
            if (controller != null) controller.getTransportControls().skipToPrevious();
        });
        listenNext.setOnClickListener(v -> {
            if (controller != null) controller.getTransportControls().skipToNext();
        });
        listenPlay.setOnClickListener(v -> togglePlay());
        listenOpen.setOnClickListener(v -> openApp());
        listenRibbon.setOnKeyListener((v, keyCode, event) -> ribbonKey(keyCode, event, true));
        listenRibbon.setOnClickListener(v -> togglePlay());
    }

    /** The controls: Up to the top bar (nothing in the listening view), Down to the ribbon, ends hold focus. */
    private boolean rowKey(View[] row, View view, int keyCode, KeyEvent event, boolean inView) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) {
            return keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN;
        }
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (!inView) host.focusTopBar();
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN: {
                GlassCurrentView r = inView ? listenRibbon : ribbon;
                if (r.isFocusable()) r.requestFocus();
                else if (!inView) host.focusDock();
                return true;
            }
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT: {
                View first = null, last = null;
                for (View v : row) {
                    if (v.getVisibility() != View.VISIBLE) continue;
                    if (first == null) first = v;
                    last = v;
                }
                return view == (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? last : first);
            }
            default:
                return false;
        }
    }

    /** Glass Current focused: Left and Right seek 15 seconds, Up goes to the controls, Down to the dock. */
    private boolean ribbonKey(int keyCode, KeyEvent event, boolean inView) {
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down) seek(keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (down) focusControl(inView);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down && !inView) host.focusDock();
                return true;
            default:
                return false;
        }
    }

    /** The top bar's focus motion: grow 8% and rise over a shadow, with a hint of spring. */
    private View.OnFocusChangeListener liftListener(Runnable onFocus) {
        float z = 10f * density;
        return (view, focused) -> {
            if (focused && onFocus != null) onFocus.run();
            view.animate().cancel();
            if (!animations) return;
            view.animate().scaleX(focused ? 1.08f : 1f).scaleY(focused ? 1.08f : 1f)
                    .translationZ(focused ? z : 0f)
                    .setDuration(focused ? 320 : 220)
                    .setInterpolator(focused && overshoot ? new OvershootInterpolator(0.8f)
                            : new DecelerateInterpolator(focused ? 2f : 1.5f))
                    .setListener(null).start();
        };
    }

    // ---- listening view --------------------------------------------------------------------------

    /** Back closes the listening view; every key waits while it moves. */
    boolean dispatchKey(KeyEvent event) {
        if (!inListening) return false;
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled() && !transitioning) closeListening();
            return true;
        }
        return transitioning && code != KeyEvent.KEYCODE_HOME;
    }

    private void openListening() {
        if (inListening || transitioning || !shown) return;
        inListening = true;
        returnFocus = activity.getCurrentFocus();
        listening.setVisibility(View.VISIBLE);
        listening.setAlpha(1f);
        listenRibbon.setRunning(true);
        // Measure the targets once the view is laid out, then run the transition from Home's artwork and ribbon.
        listening.post(() -> runTransition(true));
    }

    private void closeListening() {
        if (!inListening || transitioning) return;
        homeContent.setVisibility(View.VISIBLE);
        block.setVisibility(View.VISIBLE);
        runTransition(false);
    }

    /**
     * Grows (opening) or shrinks the listening artwork between Home's artwork and its own place, uniformly so the crop
     * stays the same, with the corner radius moving from Home's to its own; the ribbon morphs between the two ribbons'
     * places the same way. Home fades out under it, and the listening view's text and controls fade in after.
     */
    private void runTransition(boolean opening) {
        transitioning = true;
        if (transition != null) transition.cancel();
        Rect from = boundsInRoot(art);
        Rect to = boundsInRoot(listenArt);
        Rect ribbonFrom = boundsInRoot(ribbonFrame);
        Rect ribbonTo = boundsInRoot(listenRibbonFrame);
        float startScale = to.width() > 0 ? from.width() / (float) to.width() : 1f;
        float dx = from.left - to.left, dy = from.top - to.top;
        float rScaleX = ribbonTo.width() > 0 ? ribbonFrom.width() / (float) ribbonTo.width() : 1f;
        float rdx = ribbonFrom.left - ribbonTo.left, rdy = ribbonFrom.top - ribbonTo.top;
        float r0 = HOME_ART_RADIUS_DP * density, r1 = LISTEN_ART_RADIUS_DP * density;
        listenArt.setPivotX(0f);
        listenArt.setPivotY(0f);
        listenRibbonFrame.setPivotX(0f);
        listenRibbonFrame.setPivotY(0f);
        art.setAlpha(0f);
        ribbonFrame.setAlpha(0f);
        ribbon.setRunning(false);

        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(animations ? (opening ? 520 : 440) : 0);
        a.setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f));
        a.addUpdateListener(anim -> {
            float f = (float) anim.getAnimatedValue();
            float t = opening ? f : 1f - f;
            float s = lerp(startScale, 1f, t);
            listenArt.setScaleX(s);
            listenArt.setScaleY(s);
            listenArt.setTranslationX(lerp(dx, 0f, t));
            listenArt.setTranslationY(lerp(dy, 0f, t));
            artRadius = lerp(r0, r1, t);
            listenArt.invalidateOutline();
            listenRibbonFrame.setScaleX(lerp(rScaleX, 1f, t));
            listenRibbonFrame.setTranslationX(lerp(rdx, 0f, t));
            listenRibbonFrame.setTranslationY(lerp(rdy, 0f, t));
            // The ribbon's times would stretch with it: they fade in once it is nearly in place.
            float late = clamp01((t - 0.55f) / 0.45f);
            listenElapsed.setAlpha(late);
            listenRemaining.setAlpha(late);
            float home = 1f - clamp01(t / 0.6f);
            homeContent.setAlpha(home);
            block.setAlpha(home);
            listenInfo.setAlpha(late);
            listenInfo.setTranslationY((1f - late) * 16f * density);
        });
        a.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (cancelled) return;
                transitioning = false;
                if (opening) {
                    // Invisible, Home's views can't take focus while the listening view is up.
                    homeContent.setVisibility(View.INVISIBLE);
                    block.setVisibility(View.INVISIBLE);
                    if (!(listenPlay.getVisibility() == View.VISIBLE && listenPlay.requestFocus())) focusControl(true);
                } else {
                    finishClose();
                }
            }
        });
        transition = a;
        a.start();
    }

    private void finishClose() {
        inListening = false;
        transitioning = false;
        listening.setVisibility(View.GONE);
        listenRibbon.setRunning(false);
        homeContent.setVisibility(View.VISIBLE);
        homeContent.setAlpha(1f);
        block.setVisibility(shown ? View.VISIBLE : View.GONE);
        block.setAlpha(1f);
        art.setAlpha(1f);
        ribbonFrame.setAlpha(1f);
        ribbon.setRunning(shown && started);
        View back = returnFocus;
        returnFocus = null;
        if (back != null && back.isShown() && back.isFocusable() && back.requestFocus()) return;
        if (!focusFromTopBar()) host.focusDock();
    }

    /** Leaving Home (or the music stopping) with the listening view up: back to Home at once. */
    private void closeListeningNow() {
        if (!inListening) return;
        if (transition != null) transition.cancel();
        transition = null;
        finishClose();
    }

    private Rect boundsInRoot(View v) {
        Rect r = new Rect(0, 0, v.getWidth(), v.getHeight());
        root.offsetDescendantRectToMyCoords(v, r);
        return r;
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    // ---- artwork and colour ----------------------------------------------------------------------

    /** The session's artwork: a bitmap in the metadata, else a local (content, file or resource) artwork URI. */
    private Bitmap artwork(MediaMetadata meta) {
        return MediaSessions.artwork(activity, meta);
    }

    /** No artwork: the app's icon, drawn into a square, so the block and the backdrop still have a picture. */
    private Bitmap iconArt() {
        if (controller == null) return null;
        try {
            Drawable icon = activity.getPackageManager().getApplicationIcon(controller.getPackageName());
            int size = Math.round(160 * density);
            Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            c.drawColor(0xFF1C1C22);
            int inset = size / 5;
            icon.setBounds(inset, inset, size - inset, size - inset);
            icon.draw(c);
            return b;
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    private void setBackdrop(Bitmap blurred) {
        Drawable next = new BitmapDrawable(activity.getResources(), blurred);
        Drawable current = backdrop.getDrawable();
        if (current instanceof TransitionDrawable) current = ((TransitionDrawable) current).getDrawable(1);
        if (current == null || !animations || !shown) {
            backdrop.setImageDrawable(next);
            return;
        }
        TransitionDrawable fade = new TransitionDrawable(new Drawable[] {current, next});
        fade.setCrossFadeEnabled(true);
        backdrop.setImageDrawable(fade);
        fade.startTransition(700);
    }

    /**
     * The artwork as a soft full-screen blur: centre-cropped to 16:9, taken down to BLUR_W x BLUR_H and box-blurred
     * three times (close to a Gaussian), then stretched over the screen by the ImageView's filtering. Colours and
     * brightness are left as they are.
     */
    static Bitmap blurred(Bitmap src) {
        if (src.getConfig() == Bitmap.Config.HARDWARE) src = src.copy(Bitmap.Config.ARGB_8888, false);
        int sw = src.getWidth(), sh = src.getHeight();
        int cw = sw, ch = Math.round(sw * 9f / 16f);
        if (ch > sh) {
            ch = sh;
            cw = Math.round(sh * 16f / 9f);
        }
        Bitmap crop = Bitmap.createBitmap(src, (sw - cw) / 2, (sh - ch) / 2, Math.max(1, cw), Math.max(1, ch));
        // Two steps down, so the small picture averages the artwork instead of sampling a few of its pixels.
        Bitmap mid = Bitmap.createScaledBitmap(crop, BLUR_W * 2, BLUR_H * 2, true);
        Bitmap small = Bitmap.createScaledBitmap(mid, BLUR_W, BLUR_H, true);
        int[] px = new int[BLUR_W * BLUR_H];
        small.getPixels(px, 0, BLUR_W, 0, 0, BLUR_W, BLUR_H);
        int[] tmp = new int[px.length];
        for (int pass = 0; pass < 3; pass++) {
            boxBlur(px, tmp, BLUR_W, BLUR_H, 6, true);
            boxBlur(tmp, px, BLUR_W, BLUR_H, 6, false);
        }
        return Bitmap.createBitmap(px, BLUR_W, BLUR_H, Bitmap.Config.ARGB_8888);
    }

    /** One box-blur pass of radius r along rows (horizontal) or columns, edges clamped, from in to out. */
    private static void boxBlur(int[] in, int[] out, int w, int h, int r, boolean horizontal) {
        int lines = horizontal ? h : w, len = horizontal ? w : h;
        int win = 2 * r + 1;
        for (int line = 0; line < lines; line++) {
            int sr = 0, sg = 0, sb = 0;
            for (int i = -r; i <= r; i++) {
                int c = in[index(line, Math.max(0, Math.min(len - 1, i)), w, horizontal)];
                sr += (c >> 16) & 0xFF;
                sg += (c >> 8) & 0xFF;
                sb += c & 0xFF;
            }
            for (int i = 0; i < len; i++) {
                out[index(line, i, w, horizontal)] = 0xFF000000 | (sr / win) << 16 | (sg / win) << 8 | (sb / win);
                int add = in[index(line, Math.min(len - 1, i + r + 1), w, horizontal)];
                int drop = in[index(line, Math.max(0, i - r), w, horizontal)];
                sr += ((add >> 16) & 0xFF) - ((drop >> 16) & 0xFF);
                sg += ((add >> 8) & 0xFF) - ((drop >> 8) & 0xFF);
                sb += (add & 0xFF) - (drop & 0xFF);
            }
        }
    }

    private static int index(int line, int i, int w, boolean horizontal) {
        return horizontal ? line * w + i : i * w + line;
    }

    /**
     * From the blurred picture: {its average colour, its most vivid colour, its average brightness 0 to 255}. The
     * average tints the dock band, the vivid colour lights the ribbon, and the brightness sets how much scrim the
     * text needs.
     */
    private static int[] colours(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        long r = 0, g = 0, bl = 0;
        int vivid = 0xFFFFFFFF;
        float best = -1f;
        float[] hsv = new float[3];
        for (int i = 0; i < px.length; i += 3) {
            int c = px[i];
            r += (c >> 16) & 0xFF;
            g += (c >> 8) & 0xFF;
            bl += c & 0xFF;
            Color.colorToHSV(c, hsv);
            float score = hsv[1] * hsv[2];
            if (score > best) {
                best = score;
                vivid = c;
            }
        }
        int n = (px.length + 2) / 3;
        int avg = 0xFF000000 | (int) (r / n) << 16 | (int) (g / n) << 8 | (int) (bl / n);
        int lum = (int) ((r / n) * 0.299 + (g / n) * 0.587 + (bl / n) * 0.114);
        if (best < 0.12f) vivid = 0xFFFFFFFF;   // a grey cover: white light
        return new int[] {avg, vivid, lum};
    }

    /**
     * Just enough shade for white text: a light cover gets more, a dark one hardly any, so the artwork keeps its
     * colour and brightness. A little more at the bottom settles the dock into it.
     */
    private static Drawable scrimFor(int luminance) {
        float s = Math.max(0.06f, Math.min(0.30f, 0.06f + (luminance - 80) / 175f * 0.24f));
        int top = Math.round(s * 0.85f * 255), middle = Math.round(s * 0.55f * 255),
                bottom = Math.round(Math.min(0.42f, s + 0.12f) * 255);
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {top << 24, middle << 24, bottom << 24});
    }

    private static int blend(int a, int b, float t) {
        int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        return 0xFF000000 | Math.round(ar + (br - ar) * t) << 16 | Math.round(ag + (bg - ag) * t) << 8
                | Math.round(ab + (bb - ab) * t);
    }
}
