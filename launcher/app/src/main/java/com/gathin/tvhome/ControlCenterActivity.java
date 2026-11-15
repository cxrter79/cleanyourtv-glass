package com.gathin.tvhome;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.app.SearchManager;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Outline;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;

import androidx.dynamicanimation.animation.DynamicAnimation;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.net.Inet4Address;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Control Center (config.xml home_hold_panel): the controls a held Home opens through InputKeyService, from Home or any
 * app, as Google TV's own panel did, laid out like tvOS 26's. No panel behind them: each is its own glass shape in a
 * cluster under Home's top bar. The big square is Now Playing; capsules for Wi-Fi, the audio output, the screensaver and
 * the wallpaper; circles for Search, Accessibility, Display & Sound and Settings; a line with the address, free memory
 * and free storage. Translucent and in a task of its own like {@link QuickSettingsActivity}, so the app behind keeps
 * its place and Back returns to it. It also opens from the round button in Home's top bar (control_center_button),
 * which stays lit while it is up.
 *
 * Wi-Fi switches on and off through the radio-switch helper (addons/radio-switch): this launcher targets SDK 34,
 * where WifiManager.setWifiEnabled is ignored, while the helper targets 28, where it still works. Without the helper
 * the tile opens the Wi-Fi settings. The audio tile lists the paired headphones and asks the helper to connect the
 * one picked; where Android refuses that, it opens the Bluetooth settings, which can.
 *
 * Now Playing shows the same session as Home's player (MediaSessions): focus goes to its previous, play and next
 * buttons, a held OK opens the app, and it reads "Not Playing" while nothing plays (or paused past
 * MediaSessions.PAUSED_KEEP_MS). Its callbacks are registered only while the panel is open.
 */
public final class ControlCenterActivity extends Activity {

    static final String RADIO_PACKAGE = "com.gathin.tvhome.radio";
    private static final String RADIO_RECEIVER = RADIO_PACKAGE + ".RadioReceiver";
    /** The helper's answers (ordered broadcast result codes); no answer leaves NO_ANSWER. */
    private static final int DONE = 1, NO_ANSWER = 0;
    /** The System card's refresh while the panel is open; nothing runs once it closes. */
    private static final long REFRESH_MS = 2000;
    /** How long a Wi-Fi "OK again" warning, or a switch with no news from Android, waits. */
    private static final long CONFIRM_MS = 4000, PENDING_MS = 10000;

    /** The Now Playing card's progress line moves this often while the track plays. */
    private static final long PROGRESS_MS = 500;
    /** Panel entrance: a critically damped spring with Apple's 0.4 s response, (2π / 0.4)². */
    private static final float PANEL_STIFFNESS = 247f;
    /** The controls start this small, in the corner they grow from. */
    private static final float ENTRY_SCALE = 0.9f;

    private static final int WHITE = 0xFFFFFFFF, DARK = 0xFF1C1C1E, BLUE = 0xFF0A84FF;
    /** Over the Liquid Glass: a light veil of black, so white type reads over a bright picture. */
    private static final int GLASS_TINT = 0x2E000000;
    /** The soft shadow under white type on the glass; none on the white focus. */
    private static final int TYPE_SHADOW = 0x66000000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private float density;
    private boolean reducedMotion;
    private SpringAnimation panelY, panelScaleX, panelScaleY;
    /** liquid_glass: the controls are Liquid Glass over the screenshot InputKeyService took (ScreenGlass). */
    private boolean liquidGlass;
    private int glassGeneration;
    private View panel, scrim, tilesPage, audioPage;
    private LinearLayout audioRows;
    private Tile wifiTile, audioTile, wallpaperTile, screensaverTile;
    private TextView status;
    private boolean closing;

    private WifiManager wifi;
    private ConnectivityManager connectivity;
    private AudioManager audio;
    private BluetoothAdapter bluetooth;
    private BluetoothA2dp a2dp;
    private SharedPreferences wallpaperPrefs;
    private Map<String, String> wallpaperNames = Collections.emptyMap();
    private boolean wallpaperOn;

    /** Wi-Fi: OK was pressed once on a tile whose off switch drops the internet. */
    private boolean wifiConfirm;
    /** Wi-Fi: asked the helper for this state (true on, false off) and waiting for Android to report it; null idle. */
    private Boolean wifiPending;
    /** Audio: the headphones asked to connect, until they do or the helper says no. */
    private String connecting;

    /** Now Playing: the session shown (MediaSessions.choose), null while the card is hidden. */
    private MediaSessionManager sessions;
    private ComponentName mediaListener;
    private MediaController controller;
    private View nowPlaying;
    private ImageView npArt, npPrevious, npPlay, npNext;
    private TextView npTitle, npArtist;
    private View npProgress, npTransport;
    private GradientDrawable npTrack, npFill;
    private FrostDrawable npGlass;
    private String npArtKey = "";
    /** A track is shown (not "Not Playing"), and whether one of its buttons has focus. */
    private boolean npActive, npFocused;
    /** OK flipped play/pause and the app hasn't reported it yet: the glyph shows the new state meanwhile. */
    private Boolean npPlayingShown;

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            updateSystem();
            handler.postDelayed(this, REFRESH_MS);
        }
    };
    private final Runnable endConfirm = () -> {
        wifiConfirm = false;
        updateWifi();
    };
    private final Runnable endPending = () -> {
        wifiPending = null;
        connecting = null;
        updateWifi();
        updateAudio();
    };

    /** Wi-Fi and Bluetooth news while open. */
    private final BroadcastReceiver radios = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (wifiPending != null && wifi != null && wifi.isWifiEnabled() == wifiPending
                    && WifiManager.WIFI_STATE_CHANGED_ACTION.equals(intent.getAction())) {
                wifiPending = null;
            }
            updateWifi();
            updateAudio();
        }
    };
    private final ConnectivityManager.NetworkCallback networks = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
            handler.post(() -> {
                updateWifi();
                updateSystem();
            });
        }

        @Override
        public void onLost(Network network) {
            handler.post(() -> {
                updateWifi();
                updateSystem();
            });
        }
    };
    private final AudioDeviceCallback outputs = new AudioDeviceCallback() {
        @Override
        public void onAudioDevicesAdded(AudioDeviceInfo[] added) {
            connecting = null;
            updateAudio();
        }

        @Override
        public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
            updateAudio();
        }
    };
    private final SharedPreferences.OnSharedPreferenceChangeListener wallpaperChanged =
            (prefs, key) -> updateWallpaper();

    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsChanged =
            list -> setController(MediaSessions.choose(list));
    private final MediaController.Callback media = new MediaController.Callback() {
        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            npPlayingShown = null;
            updateNowPlaying();
        }

        @Override
        public void onMetadataChanged(MediaMetadata metadata) {
            updateNowPlaying();
        }

        @Override
        public void onSessionDestroyed() {
            setController(MediaSessions.choose(MediaSessions.active(sessions, mediaListener)));
        }
    };
    private final Runnable progress = new Runnable() {
        @Override
        public void run() {
            updateProgress();
            if (controller != null && MediaSessions.isPlaying(controller.getPlaybackState())) {
                handler.postDelayed(this, PROGRESS_MS);
            }
        }
    };

    /** The panel is up (between onCreate and onDestroy). */
    private static boolean shown;

    /**
     * Opens the panel, or closes it when it is already up (Home held again). With liquid_glass on, InputKeyService
     * first takes the screenshot its glass bends (ScreenGlass), which adds a few frames before it appears.
     */
    static void toggle(Context context) {
        InputKeyService keys = InputKeyService.running;
        if (!shown && keys != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && context.getResources().getBoolean(R.bool.liquid_glass)) {
            keys.capture(() -> start(context));
        } else {
            start(context);
        }
    }

    private static void start(Context context) {
        try {
            context.startActivity(new Intent(context, ControlCenterActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException | SecurityException ignored) {
        }
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        overridePendingTransition(0, 0);
        setContentView(R.layout.activity_control_center);
        density = getResources().getDisplayMetrics().density;
        shown = true;
        liquidGlass = getResources().getBoolean(R.bool.liquid_glass)
                && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU;
        if (liquidGlass && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            glassGeneration = ScreenGlass.generation();
        }
        wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        connectivity = getSystemService(ConnectivityManager.class);
        audio = getSystemService(AudioManager.class);
        BluetoothManager bm = getSystemService(BluetoothManager.class);
        bluetooth = bm == null ? null : bm.getAdapter();

        scrim = findViewById(R.id.scrim);
        panel = findViewById(R.id.panel);
        tilesPage = findViewById(R.id.tiles);
        audioPage = findViewById(R.id.audioPage);
        audioRows = findViewById(R.id.audioRows);
        Config config = Config.load(this);
        reducedMotion = config.reducedMotion;
        // No panel behind the controls (tvOS 26): each one is its own glass. A light scrim towards them keeps the
        // white type readable where the glass shows something bright.
        scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] {0x00000000, 0x1F000000, 0x80000000}));
        scrim.setOnClickListener(v -> close());
        place();

        wifiTile = new Tile(findViewById(R.id.tileWifi), getString(R.string.wifi));
        audioTile = new Tile(findViewById(R.id.tileAudio), getString(R.string.cc_audio));
        wallpaperTile = new Tile(findViewById(R.id.tileWallpaper), getString(R.string.cc_wallpaper));
        screensaverTile = new Tile(findViewById(R.id.tileScreensaver), getString(R.string.cc_screensaver));
        wifiTile.view.setOnClickListener(v -> toggleWifi());
        wifiTile.view.setOnLongClickListener(v -> open(SystemSettings.intent(this, Settings.ACTION_WIFI_SETTINGS)));
        audioTile.view.setOnClickListener(v -> showAudioPage(true));
        audioTile.view.setOnLongClickListener(v -> open(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)));
        wallpaperTile.view.setOnClickListener(v -> sendBroadcast(
                new Intent(MainActivity.ACTION_NEXT_WALLPAPER).setPackage(getPackageName())));
        screensaverTile.view.setOnClickListener(v -> {
            RemoteKeys.launch(this, "screensaver");
            finish();
        });
        screensaverTile.set(R.drawable.ic_cc_moon, false, getString(R.string.cc_screensaver_hint));

        circle(R.id.btnSearch, new Intent(SearchManager.INTENT_ACTION_GLOBAL_SEARCH));
        circle(R.id.btnAccessibility, SystemSettings.intent(this, Settings.ACTION_ACCESSIBILITY_SETTINGS));
        circle(R.id.btnDisplay, SystemSettings.intent(this, Settings.ACTION_SOUND_SETTINGS));
        circle(R.id.btnSettings, SystemSettings.intent(this, Settings.ACTION_SETTINGS));
        status = findViewById(R.id.status);
        status.setBackground(glass(11));   // its own small capsule: it can land on a bright dock tile

        setUpNowPlaying();

        wallpaperOn = config.wallpaperEnabled && !config.wallpapers.isEmpty();
        if (wallpaperOn) wallpaperNames = WallpaperCaptions.read(config.wallpapers.get(0).getParentFile());
        wallpaperPrefs = getSharedPreferences("wallpaper_rotation", MODE_PRIVATE);

        if (bluetooth != null && bluetoothAllowed()) {
            try {
                bluetooth.getProfileProxy(this, new BluetoothProfile.ServiceListener() {
                    @Override
                    public void onServiceConnected(int profile, BluetoothProfile proxy) {
                        a2dp = (BluetoothA2dp) proxy;
                        updateAudio();
                    }

                    @Override
                    public void onServiceDisconnected(int profile) {
                        a2dp = null;
                    }
                }, BluetoothProfile.A2DP);
            } catch (SecurityException ignored) {
            }
        }

        updateWifi();
        updateAudio();
        updateWallpaper();
        updateSystem();
        setController(MediaSessions.choose(MediaSessions.active(sessions, mediaListener)));
        // Start on what's playing, as tvOS does; otherwise the first tile.
        (npActive ? npPlay : wifiTile.view).requestFocus();
        announce(true);
        slideIn();
    }

    /**
     * Over an app the cluster hangs from its own small header near the top of the screen, as tvOS's does; over Home
     * that header would repeat Home's top bar (its time and the lit button), so it hides and the cluster sits just
     * under the bar instead.
     */
    private void place() {
        boolean overHome = MainActivity.inFront;
        View header = findViewById(R.id.header);
        header.setVisibility(overHome ? View.GONE : View.VISIBLE);
        android.widget.FrameLayout.LayoutParams lp = (android.widget.FrameLayout.LayoutParams) panel.getLayoutParams();
        lp.topMargin = Math.round((overHome ? 92 : 22) * density);
        panel.setLayoutParams(lp);
        ImageView lit = findViewById(R.id.ccLit);
        GradientDrawable plate = new GradientDrawable();
        plate.setShape(GradientDrawable.OVAL);
        plate.setColor(0xD9F2F4F8);
        lit.setBackground(plate);
        lit.setColorFilter(0xFF2C6FE0);
    }

    /** Home's Control Center button stays lit while the panel is open, as tvOS lights its own. */
    private void announce(boolean open) {
        sendBroadcast(new Intent(MainActivity.ACTION_CONTROL_CENTER).setPackage(getPackageName())
                .putExtra(MainActivity.EXTRA_OPEN, open));
    }

    /** One of the circles: glass at rest, white with a dark glyph when focused, and it opens {@code target}. */
    private void circle(int id, Intent target) {
        ImageView button = findViewById(id);
        FrostDrawable glass = glass(26);
        button.setBackground(glass);
        button.setColorFilter(WHITE);
        button.setOnFocusChangeListener((v, focused) -> {
            glass.setFocused(focused);
            button.setColorFilter(focused ? DARK : WHITE);
            lift(v, focused, 1.1f);
        });
        button.setOnClickListener(v -> open(target));
    }

    @Override
    protected void onResume() {
        super.onResume();
        IntentFilter filter = new IntentFilter(WifiManager.WIFI_STATE_CHANGED_ACTION);
        filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        filter.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        filter.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(radios, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(radios, filter);
        }
        if (connectivity != null) connectivity.registerDefaultNetworkCallback(networks);
        if (audio != null) audio.registerAudioDeviceCallback(outputs, handler);
        wallpaperPrefs.registerOnSharedPreferenceChangeListener(wallpaperChanged);
        if (sessions != null) {
            try {
                sessions.addOnActiveSessionsChangedListener(sessionsChanged, mediaListener, handler);
            } catch (SecurityException ignored) {
                // no notification access yet: the card stays hidden
            }
        }
        if (controller != null) {
            controller.unregisterCallback(media);
            controller.registerCallback(media, handler);
        }
        handler.postDelayed(refresh, REFRESH_MS);
        handler.post(progress);
    }

    /** Anything else taking the screen (Home, an app, a settings page, a screensaver) closes the panel. */
    @Override
    protected void onPause() {
        super.onPause();
        unregisterReceiver(radios);
        if (connectivity != null) connectivity.unregisterNetworkCallback(networks);
        if (audio != null) audio.unregisterAudioDeviceCallback(outputs);
        wallpaperPrefs.unregisterOnSharedPreferenceChangeListener(wallpaperChanged);
        if (sessions != null) {
            try {
                sessions.removeOnActiveSessionsChangedListener(sessionsChanged);
            } catch (RuntimeException ignored) {
                // never registered
            }
        }
        if (controller != null) controller.unregisterCallback(media);
        handler.removeCallbacksAndMessages(null);
        finish();
        overridePendingTransition(0, 0);
    }

    @Override
    protected void onDestroy() {
        announce(false);
        shown = false;
        if (liquidGlass && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) ScreenGlass.release(glassGeneration);
        if (a2dp != null && bluetooth != null) bluetooth.closeProfileProxy(BluetoothProfile.A2DP, a2dp);
        super.onDestroy();
    }

    /** Home held again while the panel is up. */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        close();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (audioPage.getVisibility() == View.VISIBLE) showAudioPage(false);
            else close();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    // ----- Opening and closing

    /**
     * The controls arrive as a material rather than a fade: they grow out of the top-right corner, where Home's Control
     * Center button sits, on critically damped springs (no bounce: nothing was thrown). Reduced motion fades only.
     */
    private void slideIn() {
        panel.setAlpha(0f);
        scrim.setAlpha(0f);
        panel.animate().alpha(1f).setDuration(reducedMotion ? Motion.REDUCED_MS : 180)
                .setInterpolator(new DecelerateInterpolator()).start();
        scrim.animate().alpha(1f).setDuration(reducedMotion ? Motion.REDUCED_MS : 280).start();
        if (reducedMotion) return;
        // Grow from the corner the cluster hangs from (and the button that opens it), not from its middle.
        panel.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                v.removeOnLayoutChangeListener(this);
                v.setPivotX(r - l);
                v.setPivotY(0f);
            }
        });
        panelY = spring(DynamicAnimation.TRANSLATION_Y, -12 * density, 0f);
        panelScaleX = spring(DynamicAnimation.SCALE_X, ENTRY_SCALE, 1f);
        panelScaleY = spring(DynamicAnimation.SCALE_Y, ENTRY_SCALE, 1f);
    }

    private SpringAnimation spring(DynamicAnimation.ViewProperty property, float from, float to) {
        SpringAnimation s = new SpringAnimation(panel, property);
        s.setSpring(new SpringForce(to).setStiffness(PANEL_STIFFNESS).setDampingRatio(SpringForce.DAMPING_RATIO_NO_BOUNCY));
        s.setStartValue(from);
        s.start();
        return s;
    }

    /** Back into the corner it came from, from wherever the entrance had got to. */
    private void close() {
        if (closing) return;
        closing = true;
        for (SpringAnimation s : new SpringAnimation[] {panelY, panelScaleX, panelScaleY}) {
            if (s != null) s.cancel();
        }
        panel.animate().cancel();
        panel.animate().translationY(-12 * density).scaleX(ENTRY_SCALE).scaleY(ENTRY_SCALE).alpha(0f)
                .setDuration(reducedMotion ? Motion.REDUCED_MS : 200)
                .setInterpolator(new AccelerateInterpolator(1.5f)).withEndAction(() -> {
                    finish();
                    overridePendingTransition(0, 0);
                }).start();
        scrim.animate().alpha(0f).setDuration(200).start();
    }

    /** Starts a settings page or app over the panel, which closes in onPause. Always true, for long-click listeners. */
    private boolean open(Intent intent) {
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, R.string.not_available, Toast.LENGTH_SHORT).show();
        }
        return true;
    }

    // ----- Now Playing

    private void setUpNowPlaying() {
        sessions = getSystemService(MediaSessionManager.class);
        mediaListener = MediaSessions.listener(this);
        nowPlaying = findViewById(R.id.nowPlaying);
        npArt = findViewById(R.id.ccArt);
        npTitle = findViewById(R.id.ccTitle);
        npArtist = findViewById(R.id.ccArtist);
        npProgress = findViewById(R.id.ccProgress);
        npPrevious = findViewById(R.id.ccPrevious);
        npPlay = findViewById(R.id.ccPlay);
        npNext = findViewById(R.id.ccNext);
        npTransport = findViewById(R.id.ccTransport);
        npGlass = glass(24);
        nowPlaying.setBackground(npGlass);
        float artRadius = 10 * density;
        npArt.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), artRadius);
            }
        });
        npArt.setClipToOutline(true);
        npTrack = new GradientDrawable();
        npTrack.setCornerRadius(1.5f * density);
        npFill = new GradientDrawable();
        npFill.setCornerRadius(1.5f * density);
        npProgress.setBackground(new LayerDrawable(new Drawable[] {
                npTrack, new ClipDrawable(npFill, Gravity.START, ClipDrawable.HORIZONTAL)}));

        npPrevious.setOnClickListener(v -> skip(true));
        npPlay.setOnClickListener(v -> togglePlay());
        npNext.setOnClickListener(v -> skip(false));
        for (ImageView glyph : new ImageView[] {npPrevious, npPlay, npNext}) {
            GradientDrawable ring = new GradientDrawable();
            ring.setShape(GradientDrawable.OVAL);
            ring.setColor(0);
            glyph.setBackground(ring);
            glyph.setOnLongClickListener(v -> openPlayingApp());
            glyph.setOnFocusChangeListener((v, focused) -> {
                ring.setColor(focused ? 0x241C1C1E : 0);
                lift(v, focused, 1.15f);
                // After the move: focus going from one button to the next keeps the square lit.
                handler.post(this::onTransportFocus);
            });
        }
        paintNowPlaying(false);
    }

    /** The square is white and lifted while any of its buttons has focus, as one module. */
    private void onTransportFocus() {
        boolean focused = nowPlaying.hasFocus();
        if (focused == npFocused) return;
        npFocused = focused;
        paintNowPlaying(focused);
        lift(nowPlaying, focused, 1.03f);
    }

    private void setController(MediaController c) {
        boolean same = c != null && controller != null && c.getSessionToken().equals(controller.getSessionToken());
        if (!same) {
            if (controller != null) controller.unregisterCallback(media);
            controller = c;
            npPlayingShown = null;
            if (controller != null) controller.registerCallback(media, handler);
        }
        updateNowPlaying();
    }

    private void updateNowPlaying() {
        boolean show = MediaSessions.showable(controller);
        if (!show) {
            showIdle();
            return;
        }
        MediaMetadata meta = controller.getMetadata();
        PlaybackState state = controller.getPlaybackState();
        String title = meta.getString(MediaMetadata.METADATA_KEY_TITLE);
        String artist = MediaSessions.artist(meta);
        if (artist == null) artist = appLabel(controller.getPackageName());
        if (!title.contentEquals(npTitle.getText())) npTitle.setText(title);
        if (!artist.contentEquals(npArtist.getText())) npArtist.setText(artist);

        String key = title + '\n' + artist;
        if (!key.equals(npArtKey)) {
            npArtKey = key;
            Bitmap cover = MediaSessions.artwork(this, meta);
            npArt.clearColorFilter();
            if (cover != null) {
                npArt.setImageBitmap(cover);
                npArt.setBackground(null);
                npArt.setPadding(0, 0, 0, 0);
            } else {
                // No artwork: the app's icon on a dark square.
                try {
                    npArt.setImageDrawable(getPackageManager().getApplicationIcon(controller.getPackageName()));
                } catch (PackageManager.NameNotFoundException e) {
                    npArt.setImageDrawable(null);
                }
                GradientDrawable plate = new GradientDrawable();
                plate.setColor(0xFF2C2C30);
                npArt.setBackground(plate);
                int pad = Math.round(10 * density);
                npArt.setPadding(pad, pad, pad, pad);
            }
        }

        long actions = state.getActions();
        boolean canPrevious = (actions & PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0;
        boolean canNext = (actions & PlaybackState.ACTION_SKIP_TO_NEXT) != 0;
        npPrevious.setAlpha(canPrevious ? 1f : 0.3f);
        npNext.setAlpha(canNext ? 1f : 0.3f);
        npPrevious.setFocusable(canPrevious);
        npNext.setFocusable(canNext);
        npPlay.setFocusable(true);
        boolean playing = npPlayingShown != null ? npPlayingShown : MediaSessions.isPlaying(state);
        npPlay.setImageResource(playing ? R.drawable.ic_np_pause : R.drawable.ic_np_play);
        npPlay.setContentDescription(getString(playing ? R.string.now_playing_pause : R.string.now_playing_play)
                + ", " + title + ", " + artist);

        if (!npActive) {
            npActive = true;
            nowPlaying.setAlpha(1f);
            npTransport.setVisibility(View.VISIBLE);
            npArtist.setVisibility(View.VISIBLE);
        }
        updateProgress();
        handler.removeCallbacks(progress);
        if (playing && !isFinishing()) handler.postDelayed(progress, PROGRESS_MS);
    }

    /**
     * Nothing playing: the square stays, as tvOS keeps its Now Playing module, dimmed with "Not Playing" and out of
     * the focus order, so the cluster's shape never jumps.
     */
    private void showIdle() {
        handler.removeCallbacks(progress);
        npArtKey = "";
        npActive = false;
        boolean hadFocus = nowPlaying.hasFocus();
        for (View glyph : new View[] {npPrevious, npPlay, npNext}) glyph.setFocusable(false);
        if (hadFocus) wifiTile.view.requestFocus();
        nowPlaying.setAlpha(0.7f);
        npTransport.setVisibility(View.INVISIBLE);
        npArtist.setVisibility(View.GONE);
        npProgress.setVisibility(View.INVISIBLE);
        npTitle.setText(R.string.cc_not_playing);
        npArt.setImageResource(R.drawable.ic_np_listen);
        npArt.setColorFilter(0xB3FFFFFF);
        GradientDrawable plate = new GradientDrawable();
        plate.setColor(0x33FFFFFF);
        npArt.setBackground(plate);
        int pad = Math.round(13 * density);
        npArt.setPadding(pad, pad, pad, pad);
        paintNowPlaying(false);
    }

    private void updateProgress() {
        if (controller == null || !npActive) return;
        long d = MediaSessions.duration(controller.getMetadata());
        npProgress.setVisibility(d > 0 ? View.VISIBLE : View.INVISIBLE);
        if (d <= 0) return;
        long pos = MediaSessions.position(controller.getPlaybackState(), d);
        npProgress.getBackground().setLevel((int) (10000L * pos / d));
    }

    /** White glass with dark type when focused, like the tiles; the progress line follows. */
    private void paintNowPlaying(boolean focused) {
        npGlass.setFocused(focused);
        npTitle.setTextColor(focused ? DARK : WHITE);
        npArtist.setTextColor(focused ? 0xB31C1C1E : 0xD9FFFFFF);
        shadow(focused, npTitle, npArtist);
        npTitle.setSelected(focused);   // long names scroll while focused
        npArtist.setSelected(focused);
        int glyph = focused ? DARK : WHITE;
        npPrevious.setColorFilter(glyph);
        npPlay.setColorFilter(glyph);
        npNext.setColorFilter(glyph);
        npTrack.setColor(focused ? 0x331C1C1E : 0x40FFFFFF);
        npFill.setColor(focused ? DARK : WHITE);
        npProgress.invalidate();
    }

    /** Play or pause, with the glyph flipping at once (the app's own report follows and wins). */
    private void togglePlay() {
        if (controller == null) return;
        PlaybackState state = controller.getPlaybackState();
        boolean playing = npPlayingShown != null ? npPlayingShown : MediaSessions.isPlaying(state);
        MediaController.TransportControls t = controller.getTransportControls();
        if (playing) t.pause();
        else t.play();
        npPlayingShown = !playing;
        FocusSpring.tap(npPlay, reducedMotion);
        updateNowPlaying();
    }

    private void skip(boolean back) {
        if (controller == null) return;
        PlaybackState state = controller.getPlaybackState();
        long need = back ? PlaybackState.ACTION_SKIP_TO_PREVIOUS : PlaybackState.ACTION_SKIP_TO_NEXT;
        if (state == null || (state.getActions() & need) == 0) return;
        if (back) controller.getTransportControls().skipToPrevious();
        else controller.getTransportControls().skipToNext();
        FocusSpring.tap(back ? npPrevious : npNext, reducedMotion);
    }

    /** OK held on a Now Playing button: the app itself, through its session's own page when it has one. Always true, for the long-click. */
    private boolean openPlayingApp() {
        if (controller == null) return true;
        PendingIntent page = controller.getSessionActivity();
        if (page != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    // Android 14: the panel is in front, so it lends the app its right to start an activity.
                    ActivityOptions o = ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(
                            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
                    page.send(this, 0, null, null, null, null, o.toBundle());
                } else {
                    page.send();
                }
                return true;
            } catch (PendingIntent.CanceledException ignored) {
                // fall back to the launch intent
            }
        }
        PackageManager pm = getPackageManager();
        String pkg = controller.getPackageName();
        Intent launch = pm.getLeanbackLaunchIntentForPackage(pkg);
        if (launch == null) launch = pm.getLaunchIntentForPackage(pkg);
        if (launch != null) open(launch);
        return true;
    }

    private String appLabel(String pkg) {
        try {
            PackageManager pm = getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (PackageManager.NameNotFoundException e) {
            return pkg;
        }
    }

    // ----- Wi-Fi

    private void updateWifi() {
        boolean enabled = wifi != null && wifi.isWifiEnabled();
        String state;
        int icon = R.drawable.ic_wifi;
        if (wifiPending != null) {
            state = getString(wifiPending ? R.string.cc_turning_on : R.string.cc_turning_off);
        } else if (wifiConfirm) {
            state = getString(R.string.cc_wifi_confirm);
        } else if (!enabled) {
            state = getString(R.string.cc_wifi_off);
            icon = R.drawable.ic_cc_wifi_off;
        } else if (onEthernet()) {
            state = getString(R.string.ethernet);
        } else {
            String ssid = ssid();
            state = ssid != null ? ssid : getString(R.string.cc_not_connected);
        }
        wifiTile.set(icon, enabled, state);
    }

    /** OK on the Wi-Fi tile: off or on through the helper, after a second OK when off would drop the internet. */
    private void toggleWifi() {
        if (wifiPending != null || wifi == null) return;
        if (!radioHelper()) {
            open(SystemSettings.intent(this, Settings.ACTION_WIFI_SETTINGS));
            return;
        }
        boolean on = !wifi.isWifiEnabled();
        if (!on && !onEthernet() && !wifiConfirm) {
            wifiConfirm = true;
            handler.removeCallbacks(endConfirm);
            handler.postDelayed(endConfirm, CONFIRM_MS);
            updateWifi();
            return;
        }
        wifiConfirm = false;
        handler.removeCallbacks(endConfirm);
        wifiPending = on;
        updateWifi();
        handler.removeCallbacks(endPending);
        handler.postDelayed(endPending, PENDING_MS);
        askHelper(on ? "WIFI_ON" : "WIFI_OFF", null, ok -> {
            if (ok) return;   // the state broadcast ends the wait
            wifiPending = null;
            updateWifi();
            open(SystemSettings.intent(this, Settings.ACTION_WIFI_SETTINGS));
        });
    }

    private boolean onEthernet() {
        if (connectivity == null) return false;
        NetworkCapabilities caps = connectivity.getNetworkCapabilities(connectivity.getActiveNetwork());
        return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
    }

    /** The Wi-Fi network's name, or null when not connected or the location grant is missing. */
    private String ssid() {
        try {
            WifiInfo info = wifi.getConnectionInfo();
            String ssid = info != null ? info.getSSID() : null;
            if (ssid == null) return null;
            ssid = ssid.replace("\"", "").trim();
            return ssid.isEmpty() || ssid.contains("unknown") || ssid.equals("0x") ? null : ssid;
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ----- Audio output

    private boolean bluetoothAllowed() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S
                || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    /** The Bluetooth output Android plays media through now, or null for the TV itself. */
    private AudioDeviceInfo bluetoothOutput() {
        if (audio == null) return null;
        for (AudioDeviceInfo d : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            int t = d.getType();
            if (t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || t == AudioDeviceInfo.TYPE_HEARING_AID
                    || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    && (t == AudioDeviceInfo.TYPE_BLE_HEADSET || t == AudioDeviceInfo.TYPE_BLE_SPEAKER))) {
                return d;
            }
        }
        return null;
    }

    private void updateAudio() {
        AudioDeviceInfo out = bluetoothOutput();
        if (out != null) {
            String name = String.valueOf(out.getProductName()).trim();
            audioTile.set(R.drawable.ic_cc_headphones, true, name.isEmpty() ? getString(R.string.cc_connected) : name);
        } else {
            audioTile.set(R.drawable.ic_cc_speaker, false, getString(
                    connecting != null ? R.string.cc_connecting : R.string.cc_tv_speakers));
        }
        if (audioPage.getVisibility() == View.VISIBLE) buildAudioRows();
    }

    private void showAudioPage(boolean show) {
        audioPage.setVisibility(show ? View.VISIBLE : View.GONE);
        tilesPage.setVisibility(show ? View.GONE : View.VISIBLE);
        if (show) {
            buildAudioRows();
            if (audioRows.getChildCount() > 0) audioRows.getChildAt(0).requestFocus();
        } else {
            audioTile.view.requestFocus();
        }
    }

    /** TV speakers, the paired headphones and speakers, and the way to pair more. Focus stays on its row. */
    private void buildAudioRows() {
        int focused = audioRows.indexOfChild(audioRows.getFocusedChild());
        audioRows.removeAllViews();
        AudioDeviceInfo out = bluetoothOutput();
        // Android 8 has no output address: the headphones playing then just get no check mark.
        String current = out == null ? null : Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? out.getAddress() : "";
        Set<String> connected = connectedAudio();

        Row speakers = new Row(R.drawable.ic_cc_speaker, getString(R.string.cc_tv_speakers), null, current == null);
        speakers.view.setOnClickListener(v -> {
            if (connected.isEmpty()) return;
            // Back to the TV: the headphones let go. Where Android refuses, the Bluetooth settings can.
            String address = connected.iterator().next();
            askHelper("BT_DISCONNECT", address, ok -> {
                if (!ok) open(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
            });
        });

        if (bluetooth != null && !bluetooth.isEnabled()) {
            Row off = new Row(R.drawable.ic_cc_bluetooth, getString(R.string.cc_bluetooth_off), null, false);
            off.view.setOnClickListener(v -> open(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)));
        } else {
            for (BluetoothDevice d : pairedAudio()) {
                String address = d.getAddress();
                boolean on = connected.contains(address);
                String state;
                if (address.equals(connecting) && !on) {
                    state = getString(R.string.cc_connecting);
                } else if (on) {
                    int battery = batteryLevel(d);
                    state = battery >= 0 ? getString(R.string.cc_connected_battery, battery) : getString(R.string.cc_connected);
                } else {
                    state = getString(R.string.cc_not_connected);
                }
                boolean playing = address.equalsIgnoreCase(current == null ? "" : current);
                Row row = new Row(R.drawable.ic_cc_headphones, name(d), state, playing);
                row.view.setOnClickListener(v -> {
                    if (on) return;
                    connecting = address;
                    updateAudio();
                    handler.removeCallbacks(endPending);
                    handler.postDelayed(endPending, PENDING_MS);
                    askHelper("BT_CONNECT", address, ok -> {
                        if (ok) return;   // the audio callback reports the new output
                        connecting = null;
                        updateAudio();
                        open(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
                    });
                });
            }
        }
        Row pair = new Row(R.drawable.ic_cc_bluetooth, getString(R.string.cc_pair), getString(R.string.cc_pair_hint), false);
        pair.view.setOnClickListener(v -> open(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)));

        View keep = focused >= 0 && focused < audioRows.getChildCount() ? audioRows.getChildAt(focused) : null;
        if (keep != null && audioPage.getVisibility() == View.VISIBLE) keep.requestFocus();
    }

    private List<BluetoothDevice> pairedAudio() {
        List<BluetoothDevice> out = new ArrayList<>();
        if (bluetooth == null || !bluetoothAllowed()) return out;
        try {
            for (BluetoothDevice d : bluetooth.getBondedDevices()) {
                BluetoothClass c = d.getBluetoothClass();
                if (c != null && c.getMajorDeviceClass() == BluetoothClass.Device.Major.AUDIO_VIDEO) out.add(d);
            }
        } catch (SecurityException ignored) {
        }
        Collections.sort(out, (a, b) -> name(a).compareToIgnoreCase(name(b)));
        return out;
    }

    private Set<String> connectedAudio() {
        Set<String> out = new HashSet<>();
        if (a2dp == null || !bluetoothAllowed()) return out;
        try {
            for (BluetoothDevice d : a2dp.getConnectedDevices()) out.add(d.getAddress());
        } catch (SecurityException ignored) {
        }
        return out;
    }

    private String name(BluetoothDevice d) {
        try {
            String name = bluetoothAllowed() ? d.getName() : null;
            return name == null || name.trim().isEmpty() ? d.getAddress() : name.trim();
        } catch (SecurityException e) {
            return d.getAddress();
        }
    }

    /** Not public API; many devices report it, some refuse. -1 hides it. */
    private static int batteryLevel(BluetoothDevice d) {
        try {
            Object v = BluetoothDevice.class.getMethod("getBatteryLevel").invoke(d);
            return v instanceof Integer ? (Integer) v : -1;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return -1;
        }
    }

    // ----- The radio-switch helper

    private interface Answer {
        void done(boolean ok);
    }

    private boolean radioHelper() {
        try {
            getPackageManager().getPackageInfo(RADIO_PACKAGE, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /** Asks the helper to do {@code action}; the answer arrives on the main thread. A missing helper answers false. */
    private void askHelper(String action, String address, Answer answer) {
        if (!radioHelper()) {
            answer.done(false);
            return;
        }
        Intent ask = new Intent(RADIO_PACKAGE + "." + action)
                .setComponent(new ComponentName(RADIO_PACKAGE, RADIO_RECEIVER))
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
        if (address != null) ask.putExtra("address", address);
        sendOrderedBroadcast(ask, null, new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (!isFinishing()) answer.done(getResultCode() == DONE);
            }
        }, handler, NO_ANSWER, null, null);
    }

    // ----- Wallpaper

    private void updateWallpaper() {
        String file = wallpaperPrefs.getString("image", "");
        String name = !wallpaperOn || file.isEmpty() ? getString(R.string.cc_wallpaper_none)
                : wallpaperNames.containsKey(file) ? wallpaperNames.get(file) : niceName(file);
        wallpaperTile.set(R.drawable.ic_cc_wallpaper, false, name);
    }

    /** "01-night-drive.jpg" reads "Night drive". */
    static String niceName(String file) {
        String name = file.replaceFirst("\\.[A-Za-z0-9]+$", "").replaceFirst("^[0-9]+[-_ .]*", "")
                .replace('-', ' ').replace('_', ' ').trim();
        if (name.isEmpty()) return file;
        return name.substring(0, 1).toUpperCase(Locale.ROOT) + name.substring(1);
    }

    // ----- System

    /** The quiet line under the circles: "192.168.1.50 · 1.3 GB RAM · 22.6 GB storage free". */
    private void updateSystem() {
        long memory = -1, storage = -1;
        ActivityManager am = getSystemService(ActivityManager.class);
        if (am != null) {
            ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(info);
            memory = info.availMem;
        }
        try {
            storage = new StatFs(Environment.getDataDirectory().getPath()).getAvailableBytes();
        } catch (IllegalArgumentException ignored) {
        }
        String line = getString(R.string.cc_status, size(memory), size(storage));
        String ip = address();
        if (!ip.isEmpty()) line = ip + " · " + line;
        if (!line.contentEquals(status.getText())) status.setText(line);
    }

    private String size(long bytes) {
        if (bytes < 0) return "–";
        return bytes >= 1_000_000_000L ? getString(R.string.cc_gb, bytes / 1e9)
                : getString(R.string.cc_mb, (int) (bytes / 1_000_000L));
    }

    /** The active network's IPv4 address, or nothing while offline. */
    private String address() {
        if (connectivity == null) return "";
        LinkProperties link = connectivity.getLinkProperties(connectivity.getActiveNetwork());
        if (link == null) return "";
        for (LinkAddress a : link.getLinkAddresses()) {
            if (a.getAddress() instanceof Inet4Address) return a.getAddress().getHostAddress();
        }
        return "";
    }

    // ----- Views

    private FrostDrawable glass(float radiusDp) {
        // Liquid Glass over the screenshot when there is one, lightly darkened so white type holds on bright
        // pictures. Without one (no screenshot, Android 12 and older), smoky frost: with no blur on this TV a heavier
        // material is what keeps the type legible over a bright dock tile or a film.
        FrostDrawable glass = new FrostDrawable(radiusDp * density, 1.2f * density, 0x75505058, 0x8C34343C,
                0x8CFFFFFF, 0xF5FFFFFF);
        if (liquidGlass) glass.useScreenGlass(density, GLASS_TINT);
        return glass;
    }

    /** White type on the glass gets a soft shadow (vibrancy without a blur behind it); dark type on the focus none. */
    private void shadow(boolean focused, TextView... texts) {
        for (TextView t : texts) {
            if (focused) t.setShadowLayer(0f, 0f, 0f, 0);
            else t.setShadowLayer(4f * density, 0f, 0.5f * density, TYPE_SHADOW);
        }
    }

    /** The lift used on Home's tiles (FocusSpring): a spring grow on focus and a quicker way back. */
    private void lift(View v, boolean focused, float scale) {
        FocusSpring.lift(v, focused, scale, reducedMotion);
    }

    /** A chip that is blue while its thing is on, grey glass otherwise; dark on the white focus. */
    private static void paintChip(ImageView chip, boolean on, boolean focused) {
        GradientDrawable circle = chip.getBackground() instanceof GradientDrawable
                ? (GradientDrawable) chip.getBackground() : new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(on ? BLUE : focused ? 0x1F1C1C1E : 0x33FFFFFF);
        chip.setBackground(circle);
        chip.setColorFilter(on || !focused ? WHITE : DARK);
    }

    /** One of the capsules. */
    private final class Tile {
        final View view;
        final ImageView chip;
        final TextView title, subtitle;
        final FrostDrawable glass = glass(28);   // a full capsule: half the 56dp height
        boolean on;

        Tile(View view, String name) {
            this.view = view;
            chip = view.findViewById(R.id.chip);
            title = view.findViewById(R.id.title);
            subtitle = view.findViewById(R.id.subtitle);
            title.setText(name);
            view.setBackground(glass);
            view.setOnFocusChangeListener((v, focused) -> {
                paint(focused);
                lift(v, focused, 1.04f);
            });
            paint(false);
        }

        void set(int icon, boolean on, String state) {
            this.on = on;
            chip.setImageResource(icon);
            if (!state.contentEquals(subtitle.getText())) subtitle.setText(state);
            view.setContentDescription(title.getText() + ", " + state);
            paint(view.isFocused());
        }

        void paint(boolean focused) {
            glass.setFocused(focused);
            title.setTextColor(focused ? DARK : WHITE);
            subtitle.setTextColor(focused ? 0xB31C1C1E : 0xD9FFFFFF);
            shadow(focused, title, subtitle);
            subtitle.setSelected(focused);   // a long state scrolls while focused
            paintChip(chip, on, focused);
        }
    }

    /** One row of the audio output list, added to it. */
    private final class Row {
        final View view;

        Row(int icon, String name, String state, boolean current) {
            view = getLayoutInflater().inflate(R.layout.item_cc_row, audioRows, false);
            ImageView chip = view.findViewById(R.id.chip);
            TextView title = view.findViewById(R.id.title);
            TextView subtitle = view.findViewById(R.id.subtitle);
            ImageView check = view.findViewById(R.id.check);
            chip.setImageResource(icon);
            title.setText(name);
            if (state == null) subtitle.setVisibility(View.GONE);
            else subtitle.setText(state);
            check.setVisibility(current ? View.VISIBLE : View.INVISIBLE);
            FrostDrawable glass = glass(28);
            view.setBackground(glass);
            view.setContentDescription(state == null ? name : name + ", " + state);
            View.OnFocusChangeListener paint = (v, focused) -> {
                glass.setFocused(focused);
                title.setTextColor(focused ? DARK : WHITE);
                subtitle.setTextColor(focused ? 0xB31C1C1E : 0xD9FFFFFF);
                shadow(focused, title, subtitle);
                check.setColorFilter(focused ? BLUE : WHITE);
                paintChip(chip, current, focused);
            };
            paint.onFocusChange(view, false);
            view.setOnFocusChangeListener((v, focused) -> {
                paint.onFocusChange(v, focused);
                lift(v, focused, 1.03f);
            });
            audioRows.addView(view);
        }
    }
}
