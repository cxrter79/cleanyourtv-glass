# Radio switch

A helper with no screen for the launcher's **Control Center** (hold Home, `home_hold_panel` in the launcher's
`config.xml`). It does the two things the launcher can't do itself because it targets Android 14:

- **Switch Wi-Fi on and off.** Android ignores `WifiManager.setWifiEnabled` from apps that target Android 10 or
  later. This app targets Android 9 (SDK 28), where the call still works.
- **Connect or disconnect paired headphones** (A2DP), so picking your earbuds in the Control Center's audio list
  moves the sound to them, and TV speakers moves it back. Tried on a Google TV Streamer (Android 14), where it works.

The launcher sends it ordered broadcasts (`com.gathin.tvhome.radio.WIFI_ON`, `WIFI_OFF`, `BT_CONNECT`,
`BT_DISCONNECT` with an `address` extra) and reads the result code: 1 done, -1 refused. On a refusal, or when this
app isn't installed, the launcher opens the matching settings page instead.

## Safety

- No activity, no icon, no internet permission, no service running in the background.
- Its receiver is protected by the signature permission `com.gathin.tvhome.permission.RADIO_SWITCH`: only an app
  signed with the same key (the launcher, built on the same PC) can send it orders.
- Bluetooth is never switched off: the Google TV Streamer's remote is Bluetooth.

## Install

`glass\install.ps1 -Helper` (or `glass/install.sh --helper`) builds and installs it. **Play Protect
warns** on install because of the old target version: choose *Install anyway* on the TV. Remove it with
`pm uninstall com.gathin.tvhome.radio`; the Control Center then falls back to the settings pages.

Build by hand: `gradlew assembleRelease` here (JDK 17, Android SDK 34). Lint's expired-target check is turned off for
this project only, since the old target is the point.
