package com.gathin.tvhome;

import android.accessibilityservice.AccessibilityService;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Bitmap;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;

import java.util.Collections;
import java.util.Map;

/**
 * Maps the remote's Input button to the system input switcher, from any app. Remotes such as the Chromecast voice
 * remote send KEYCODE_TV for it, others (KTC and Kalley Realtek Google TV remotes) KEYCODE_TV_INPUT; on Google TV
 * the stock launcher handles both, so with the stock launcher disabled the button does nothing. Buttons listed in
 * input_key_keycodes (config.xml or a theme) open the input switcher the same way, and app_keys start an app (a
 * YouTube button that only the stock launcher answered). Every other key passes through untouched.
 * Opt-in: INPUT_KEY_SERVICE=1 build-and-install.sh (or -InputKeyService on Windows) enables it.
 */
public class InputKeyService extends AccessibilityService {

    private static final String ACTION_VIEW_INPUTS = "com.android.tv.action.VIEW_INPUTS";
    /** The Control Center opens this long after asking for its screenshot even when none has come. */
    private static final long CAPTURE_WAIT_MS = 350;

    /** The connected service, for the Control Center's screenshot; null while it is off. Main thread only. */
    static InputKeyService running;

    private int[] inputKeycodes = new int[0];
    private Map<Integer, String> appKeys = Collections.emptyMap();
    private Map<Integer, String> appScancodes = Collections.emptyMap();
    private Map<Integer, String> holdAppKeys = Collections.emptyMap();
    private Map<Integer, String> holdAppScancodes = Collections.emptyMap();
    /** restore_key_services was on when the config was read: this helper is noted for ServiceRepair. */
    private boolean repairRecord;
    /** consume_volume_keys: Volume Up/Down go to VolumeKeys instead of on to the firmware. */
    private boolean consumeVolumeKeys;
    /** Stops key filtering while a game controller is connected; null unless gamepad_passthrough and key_filter. */
    private GamepadPassthrough gamepads;
    /** home_hold_panel: a held Home opens the Control Center, a short press still goes Home. */
    private boolean homeHoldPanel;
    private final Handler handler = new Handler(Looper.getMainLooper());
    /** The current Home press already opened (or closed) the Control Center, so its release does nothing. */
    private boolean homeHeld;
    private final Runnable openControlCenter = () -> {
        homeHeld = true;
        ControlCenterActivity.toggle(this);
    };

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        running = this;
        // From config.xml or a theme's config.json; theme.sh rebinds this service after a push.
        Config config = Config.load(this);
        // restore_key_services: note that this helper runs, so Home can put it back after a force stop.
        repairRecord = config.restoreKeyServices;
        if (repairRecord) ServiceRepair.connected(this, getClass());
        inputKeycodes = config.inputKeycodes;
        consumeVolumeKeys = config.consumeVolumeKeys;
        homeHoldPanel = getResources().getBoolean(R.bool.home_hold_panel);
        appKeys = RemoteKeys.parseAppKeys(config.appKeys);
        appScancodes = RemoteKeys.parseAppScancodes(config.appKeys);
        RemoteKeys.applyKeyFilter(this, config.keyFilter);
        holdAppKeys = RemoteKeys.parseHoldAppKeys(config.appKeys);
        holdAppScancodes = RemoteKeys.parseHoldAppScancodes(config.appKeys);
        // gamepad_passthrough, off by default. Only with key_filter on: off, the service never filters keys.
        if (config.gamepadPassthrough && config.keyFilter && gamepads == null) {
            gamepads = new GamepadPassthrough(this);
            gamepads.start();
        }
    }

    private boolean isInputKey(int keyCode) {
        if (keyCode == KeyEvent.KEYCODE_TV || keyCode == KeyEvent.KEYCODE_TV_INPUT) return true;
        for (int code : inputKeycodes) if (keyCode == code) return true;
        return false;
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        if (homeHoldPanel && event.getKeyCode() == KeyEvent.KEYCODE_HOME) {
            handleHome(event);
            return true;
        }
        if (consumeVolumeKeys && VolumeKeys.handle(this, event)) return true;
        // A scancode entry is more specific than any keycode, so it goes first.
        if (RemoteKeys.handle(this, event, appScancodes.get(event.getScanCode()),
                holdAppScancodes.get(event.getScanCode()))) return true;
        if (RemoteKeys.handle(this, event, appKeys.get(event.getKeyCode()),
                holdAppKeys.get(event.getKeyCode()))) return true;
        if (!isInputKey(event.getKeyCode())) return false;
        if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
            try {
                startActivity(new Intent(ACTION_VIEW_INPUTS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (ActivityNotFoundException ignored) {
            }
        }
        return true;
    }

    /**
     * home_hold_panel. Key repeats never reach an accessibility filter (HomeKeyService.redirectHomeKey), so a timer
     * started on the press decides: still down after HOLD_MS opens the Control Center (or closes it when it is up);
     * released before that goes Home, as the button did before.
     */
    private void handleHome(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (event.getRepeatCount() > 0) return;
            homeHeld = false;
            handler.removeCallbacks(openControlCenter);
            handler.postDelayed(openControlCenter, RemoteKeys.HOLD_MS);
        } else if (event.getAction() == KeyEvent.ACTION_UP) {
            handler.removeCallbacks(openControlCenter);
            if (!homeHeld && !event.isCanceled()) performGlobalAction(GLOBAL_ACTION_HOME);
            homeHeld = false;
        }
    }

    /**
     * Takes one screenshot for the Control Center's Liquid Glass (ScreenGlass), then runs {@code then}: as soon as
     * the picture is in, or after CAPTURE_WAIT_MS without it (the panel then draws its plain frost). Needs
     * canTakeScreenshot in xml/input_key_service.xml.
     */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    void capture(Runnable then) {
        boolean[] done = {false};
        Runnable go = () -> {
            if (done[0]) return;
            done[0] = true;
            then.run();
        };
        handler.postDelayed(go, CAPTURE_WAIT_MS);
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                @Override
                public void onSuccess(@NonNull ScreenshotResult result) {
                    HardwareBuffer buffer = result.getHardwareBuffer();
                    if (done[0]) {
                        buffer.close();   // too late: the panel is already up and must not be in its own glass
                        return;
                    }
                    Bitmap screen = Bitmap.wrapHardwareBuffer(buffer, result.getColorSpace());
                    if (screen != null) ScreenGlass.set(screen, buffer);
                    else buffer.close();
                    handler.removeCallbacks(go);
                    go.run();
                }

                @Override
                public void onFailure(int errorCode) {
                    handler.removeCallbacks(go);
                    go.run();
                }
            });
        } catch (RuntimeException e) {
            handler.removeCallbacks(go);
            go.run();
        }
    }

    /** Unbound by Android: the user turned the helper off, so Home doesn't put it back (ServiceRepair). */
    @Override
    public boolean onUnbind(Intent intent) {
        if (repairRecord) ServiceRepair.disconnected(this, getClass());
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        if (running == this) running = null;
        handler.removeCallbacks(openControlCenter);
        if (gamepads != null) gamepads.stop();
        if (consumeVolumeKeys) VolumeKeys.stop();
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
    }

    @Override
    public void onInterrupt() {
    }
}
