package com.gathin.tvhome.radio;

import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.lang.reflect.Method;

/**
 * Does what the launcher's Control Center can't since it targets SDK 34: switches Wi-Fi on or off, and asks the
 * Bluetooth stack to connect or disconnect a pair of paired headphones. Orders come as ordered broadcasts from apps
 * holding the signature permission RADIO_SWITCH (the launcher); the result code says whether Android took the order:
 * {@link #DONE}, or {@link #REFUSED} so the launcher opens the settings page instead.
 */
public class RadioReceiver extends BroadcastReceiver {
    private static final String TAG = "RadioSwitch";
    static final int DONE = 1, REFUSED = -1;
    /** A Bluetooth order gives up after this long; a broadcast receiver has about 10 s in all. */
    private static final long BLUETOOTH_TIMEOUT_MS = 6000;

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = String.valueOf(intent.getAction());
        String order = action.substring(action.lastIndexOf('.') + 1);
        switch (order) {
            case "WIFI_ON":
            case "WIFI_OFF":
                setResultCode(wifi(context, order.equals("WIFI_ON")) ? DONE : REFUSED);
                break;
            case "BT_CONNECT":
            case "BT_DISCONNECT":
                headphones(context, intent.getStringExtra("address"), order.equals("BT_CONNECT"));
                break;
            default:
                setResultCode(REFUSED);
        }
    }

    private static boolean wifi(Context context, boolean on) {
        WifiManager wm = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        try {
            boolean ok = wm != null && wm.setWifiEnabled(on);
            Log.i(TAG, "Wi-Fi " + (on ? "on" : "off") + ": " + (ok ? "done" : "refused"));
            return ok;
        } catch (SecurityException e) {
            Log.w(TAG, "Wi-Fi refused", e);
            return false;
        }
    }

    /**
     * BluetoothA2dp.connect / disconnect are hidden: reached by reflection, as Android allows for apps that target
     * SDK 28. Newer Android may still refuse them without a system permission; the answer says so either way.
     */
    private void headphones(Context context, String address, boolean connect) {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || address == null || !BluetoothAdapter.checkBluetoothAddress(address)) {
            setResultCode(REFUSED);
            return;
        }
        PendingResult pending = goAsync();
        Handler handler = new Handler(Looper.getMainLooper());
        boolean[] answered = {false};
        Runnable giveUp = () -> {
            if (answered[0]) return;
            answered[0] = true;
            Log.w(TAG, "A2DP proxy never came");
            pending.setResultCode(REFUSED);
            pending.finish();
        };
        handler.postDelayed(giveUp, BLUETOOTH_TIMEOUT_MS);
        boolean asked = adapter.getProfileProxy(context.getApplicationContext(), new BluetoothProfile.ServiceListener() {
            @Override
            public void onServiceConnected(int profile, BluetoothProfile proxy) {
                if (answered[0]) {
                    adapter.closeProfileProxy(BluetoothProfile.A2DP, proxy);
                    return;
                }
                answered[0] = true;
                handler.removeCallbacks(giveUp);
                boolean ok = false;
                try {
                    BluetoothDevice device = adapter.getRemoteDevice(address);
                    Method m = BluetoothA2dp.class.getMethod(connect ? "connect" : "disconnect", BluetoothDevice.class);
                    ok = Boolean.TRUE.equals(m.invoke(proxy, device));
                } catch (ReflectiveOperationException | RuntimeException e) {
                    Log.w(TAG, "A2DP " + (connect ? "connect" : "disconnect") + " refused", e);
                }
                Log.i(TAG, "A2DP " + (connect ? "connect" : "disconnect") + ": " + (ok ? "done" : "refused"));
                adapter.closeProfileProxy(BluetoothProfile.A2DP, proxy);
                pending.setResultCode(ok ? DONE : REFUSED);
                pending.finish();
            }

            @Override
            public void onServiceDisconnected(int profile) {
            }
        }, BluetoothProfile.A2DP);
        if (!asked) {
            handler.removeCallbacks(giveUp);
            answered[0] = true;
            pending.setResultCode(REFUSED);
            pending.finish();
        }
    }
}
