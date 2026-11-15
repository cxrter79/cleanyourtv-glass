# Glass edition: the procedure

This is what an AI coding agent follows to give a TV the Glass edition look: debloated, with an Apple TV / tvOS 26
style Home (Liquid Glass, Now Playing, a hold-Home Control Center). People paste the short prompt from
[README.md](README.md); the agent reads this file and follows it on the real TV.

This file adds to [PROMPT.md](PROMPT.md), it doesn't replace it. **Every safety rule in PROMPT.md and AGENTS.md
still applies.** That covers connecting, backing up, debloating, the Home guard, setupwraith, factory packages and
closing ADB. Where this file and PROMPT.md disagree on the **launcher's design**, this file wins. Don't redesign the
launcher, don't write a new one, and don't change its Java or layouts: the look is already in `launcher/`. For one
person's TV, change only `launcher/app/src/main/res/values/config.xml`, the theme in `work/theme/`, and their own
files in `work/`.

## What the person gets

- **Home:** a black, Apple TV style Home with rotating dark photo wallpapers (30 min, shuffled, dimmed 30%).
  - A glass dock of 5 apps sits at the bottom, with the other apps in a grid below it.
  - The focused tile grows 15%, lifts on a spring, and a glare slides across it. There's no highlight box.
  - The top left shows one line, `4:43 | Saturday, 24 October`, in Inter Display Bold.
  - The top right has a Store pill (Play Store), a Wi-Fi pill, a round Control Center button and a round
    Settings gear.
- **Liquid Glass:** on Android 13 and up, the dock band and every pill refract and frost the wallpaper or album
  art behind them.
- **Now Playing:** while music plays, the blurred album art fills Home. The track, its controls and the "Glass
  Current" progress ribbon sit above the dock (Left/Right seek 15 s), and a full-screen **Listen** view opens from it.
- **Control Center:** hold Home for half a second, from anywhere, or press the top-bar button. Separate glass
  controls appear top right:
  - Now Playing (big square)
  - Wi-Fi switch
  - Audio output (TV speakers or paired headphones)
  - next Wallpaper
  - Clock screensaver
  - Search, Accessibility, Display & Sound and Settings circles
  - a status line (IP, free RAM, free storage)
  
  A short press of Home still goes Home.
- **Remote buttons:** a spare button (Star ☆ on Google's remote) opens an app the person picks. App buttons that died
  with the stock home (YouTube on the Streamer remote) are remapped.
- **Screensaver:** the launcher's clock.
- **Optional:** ad-blocking Private DNS.
- **Undo:** everything is reversible. Packages are disabled, never uninstalled, and `glass/restore` puts the TV back.

The one difference from the original build is the font. The original used Apple's SF Pro Display, which Apple
licenses only for Apple platforms. This edition ships **Inter Display** (SIL Open Font License), the closest open
match. Never add SF Pro or any other font the person has no licence for to this repo or to a build you hand to
someone else.

## Step 0: which TV is it?

Connect as PROMPT.md says, then read the model and the Android version:
`tools/tv.py 'getprop ro.product.model; getprop ro.build.version.sdk; getprop ro.product.device'`. Look for
`examples/<model>/` and read its header. It holds that model's quirks and its tested debloat list.

| The TV | What to tell the person |
|---|---|
| Google TV or Android TV, **Android 13+** (SDK 33+): Google TV Streamer, Chromecast with Google TV 4K, onn 4K, TCL/Hisense/Sony/Philips Google TVs, Nvidia Shield on recent firmware | Everything works: the full look. |
| Android TV / Google TV **Android 8 to 12** (SDK 26-32) | It all works, but without Liquid Glass. The dock and pills are flat frosted glass instead, and the Control Center uses smoky frost. The look is otherwise the same. |
| Android below 8 (SDK < 26) | The launcher can't be installed. Offer the debloat half only (PROMPT.md). |
| Fire TV (Fire OS) | Home can't be taken over. Offer the debloat half only. |
| Samsung (Tizen), LG (webOS), Roku, Apple TV, Vizio | Not Android: none of this works. Say so and stop. |

Also note:

- **Is it a TV set or a streaming box?**
  - A **TV set** has HDMI inputs and often a tuner. Set `show_inputs_pill` to true and set `live_tv_package` to
    the TV's Live TV app (its `examples/` folder names it), or the Inputs pill has nothing to switch to.
  - A **streaming box or dongle** (Streamer, Chromecast, onn, Shield) keeps `show_inputs_pill` false and
    `live_tv_package` empty, as the original did.
- **RAM:** on a 1 GB TV, warn that Liquid Glass and Now Playing cost some memory. Offer `liquid_glass` false if Home
  ever feels slow.

## Step 1: ask before changing anything

Before the first change, send the person **one message** with these questions as checklists. Each question has the
original's choice pre-selected, so "same as the original" is one tap. Change nothing until they answer.

1. **Apps to keep.** Draw the list from what is actually installed (`pm list packages`) and sort it into
   PROMPT.md's categories. The original kept: Play Store, Play Services, Play Games, Gboard, Bluetooth,
   Assistant/Gemini, Chromecast, phone remote, firmware updates, and its streaming apps. The original disabled:
   Google feedback and telemetry, remote usage logging, Privacy Sandbox / federated learning, the Google TV
   (Movies & Shows) app, TalkBack and Ambient mode (`glass/reference-debloat.txt`). Ask especially about
   streaming apps, the voice assistant, Chromecast, the screen reader and the firmware updater.
2. **Dock: which 5 apps, in what order** (4 to 7 slots are possible). The original was YouTube, Stremio, Netflix,
   Disney+, Spotify. Offer only installed apps.
3. **Spare remote button:** which app the Star ☆ button (or the remote's spare app button) opens. The original
   opened Stremio. "Nothing" is fine.
4. **Ad-blocking DNS** (AdGuard Private DNS): yes or no. Say that it doesn't block YouTube ads. Ask whether the
   router already filters DNS (Pi-hole, AdGuard Home, a VPN), as PROMPT.md says.
5. **Control Center:**
   - (a) full (hold Home + top-bar button), (b) top-bar button only, or (c) none.
   - Then: install the **Radio switch helper** too? It lets the Wi-Fi tile switch Wi-Fi and the Audio tile connect
     headphones. Without it, those tiles open the matching Settings page.
   - Warn that Play Protect shows a warning when it installs, because it targets an older Android, and they must
     choose "Install anyway" on the TV.
   - On TVs where a key helper breaks held volume keys (PROMPT.md, TCL G09), (a) costs volume ramping. Say so.
   - Say plainly what the key helper is. Hold-Home and the remapped buttons go through the launcher's
     **accessibility service** (InputKeyService). It filters remote key presses. Each time the Control Center
     opens, it takes **one screenshot** for the glass effect. That screenshot stays in memory on the GPU, is never
     saved, and is released when the panel closes. The launcher has no internet permission. Case (c) with no
     button mappings needs no helper at all.
6. **Wallpapers:**
   - (a) the three included ones (night drive, ice canyon, neon city)
   - (b) their own photos: they put them in a folder and tell you where. Keep them dark, with the subject in the
     top two thirds, because the dock covers the bottom third.
   - (c) plain black

Don't ask for, store or repeat the person's Wi-Fi name, account, email or address. Write `<tv ip>` in anything
you leave behind.

## Step 2: back up (PROMPT.md)

Save the package lists, `getprop` and all settings into `backup/` before any change, exactly as PROMPT.md says.
`glass/restore` reads the screensaver and Private DNS values back from `backup/settings-secure.txt` and
`backup/settings-global.txt`. Save them as `key=value` lines (`settings list secure > backup/settings-secure.txt`).

## Step 3: debloat

- Build the person's list in `work/debloat.txt`. Start from `examples/<model>/debloat.txt` if it exists, otherwise
  from `glass/reference-debloat.txt` (Google TV) or PROMPT.md's categories. Keep only packages the TV has, and
  remove every package the person ticked to keep.
- Apply it with `tools/disable.ps1` / `tools/disable.sh` in small batches, with a screenshot between them
  (PROMPT.md). One `pm` command per shell call. The scripts refuse protected core packages: never work around that.
- **setupwraith** (Google TV setup wizard): disable it only if it takes Home once the stock launcher is gone. Check
  `dumpsys wifi | grep -o 'cname=[^ ]*'` first (PROMPT.md). If it had to be disabled, tell the person:
  - Casting stops working after every reboot until `glass/fix-cast.ps1` (or `.sh`) runs, which needs ADB.
  - Re-enable it (restore) before any factory reset.
  
  Write both into their README.

## Step 4: configure the launcher

Edit `launcher/app/src/main/res/values/config.xml` from the answers. Everything else in it is the original look:
leave it as it is.

| Key | Set it to |
|---|---|
| `dock_apps`, `columns` | the dock answer: package names in order. `columns` = number of dock apps (4 to 7; the original was 5). Put the same values in `work/theme/config.json`, because a theme's values win. |
| `app_keys` | Star button: `313:<package>` on Google's remotes (Streamer, Chromecast). On other remotes, find the keycode first (PROMPT.md, `getevent -lt` / `dumpsys window policy`). Remove the line if they answered "nothing". |
| `app_keys` (dead app buttons) | After the stock launcher is disabled, ask the person to press each app button (YouTube, Netflix, ...). For one that does nothing, `dumpsys window policy \| grep -A12 GlobalKey` shows the keycode the disabled stock home was catching. Add `KEYCODE_...:<package>`. The original needed `KEYCODE_BUTTON_3:com.google.android.youtube.tv`. Remove that line on remotes without a YouTube button. |
| `home_hold_panel` / `control_center_button` | Control Center answer: (a) true / true, (b) false / true, (c) false / false |
| `show_inputs_pill`, `live_tv_package` | as in Step 0: TV set or box |
| `liquid_glass`, `now_playing` | true (the look). `liquid_glass` false only on a slow 1 GB TV |

If `app_keys` stays empty and `home_hold_panel` is false, the key helper isn't needed: install with `-NoKeyService`
/ `--no-key-service`.

## Step 5: wallpapers (theme)

- Copy `glass/theme/` to `work/theme/`, then apply the wallpaper answer:
  - (a) keep the included wallpapers.
  - (b) replace `work/theme/wallpapers/` with the person's photos. Crop them to 1920x1080 JPEG with the subject
    clear of the dock, and use only letters, digits, `-`, `_` and `.` in the file names.
  - (c) delete `work/theme/wallpapers/` and set `"wallpaper": false`.
- Push the theme after the launcher is installed: `tools/theme.ps1 -TvHost <tv ip> work/theme` (or `tools/theme.sh`).

## Step 6: build and install

- Install the build tools first: JDK 17 and the Android SDK (platform 34, build-tools 34.0.0). The main README's "The
  launcher" section shows how on macOS and Linux. On Windows, the agent installs Temurin JDK 17 into
  `%LOCALAPPDATA%\Android\jdk-dl\` and the Android command-line tools and SDK into `%LOCALAPPDATA%\Android\Sdk`,
  with no admin rights needed. `glass\install.ps1` looks there, or uses `JAVA_HOME` and `ANDROID_HOME` if they are
  set. Then create the venv: `python -m venv tools/venv` and install
  `tools/requirements.txt` into it.
- Run the install:
  - Windows: `glass\install.ps1 -TvHost <tv ip>`. Add `-Helper` if they want the Radio switch helper, and
    `-NoKeyService` for case (c) with no button mappings.
  - macOS/Linux: `TV_HOST=<tv ip> glass/install.sh [--helper] [--no-key-service]`.
- It builds the launcher and makes it Home. The Home guard disables the stock launcher only after the new one is
  confirmed. The install also switches on the key helper, grants Now Playing's media access and the Bluetooth
  permission, and pushes and installs the helper if asked.
- If Gradle fails once with "classes.dex in use", run `launcher/gradlew --stop` and then the install again.
- Confirm Home: `dumpsys activity activities | grep mFocusedApp` must name `com.gathin.tvhome`.
- Then:
  - Screensaver: `settings put secure screensaver_components com.gathin.tvhome/.ClockDream`.
  - DNS, if they said yes: `settings put global private_dns_specifier dns.adguard-dns.com`, then
    `settings put global private_dns_mode hostname`. Check that an app still plays.

## Step 7: verify on the real TV

- Screenshot Home (`tools/tv.py --screenshot shots/01-home.png`) and look at it. Then check D-pad movement from
  every edge.
- Ask the person to press the **real remote**. Injected keys never reach the key helper, so they prove nothing.
  - A short Home press goes Home.
  - Holding Home opens the Control Center, over Home and inside an app.
  - The Star button and every app button open their apps.
  - Volume Up held still ramps.
- If the buttons die after a TV power cycle, check
  `settings get secure enabled_accessibility_services`. It must contain `com.gathin.tvhome/.InputKeyService`.
  If it is missing, run:
  `settings put secure enabled_accessibility_services com.gathin.tvhome/.InputKeyService`, then
  `settings put secure accessibility_enabled 1`.
  If the list held other services, keep them and add ours with a `:` between entries.
- Ask them to play music (Spotify, YouTube Music). Now Playing should appear on Home within a few seconds.
- Screenshots of Netflix, Disney+ or Live TV come out black. That's the TV, not a fault.

## Step 8: hand over and close ADB

- Write `work/README.md` for the person, in plain words. Cover:
  - what was disabled, and how to re-enable one app (Settings > Apps > Show system apps > Enable)
  - how to change the dock (`config.xml`, then `glass/install` again)
  - the wallpapers
  - the known limits below
  - how to undo everything
- If setupwraith was disabled, every reboot during the session breaks casting, including PROMPT.md's reboot after
  debloating. **Run `glass/fix-cast` after the last reboot, while ADB is still open**, then ask the person to cast
  from a phone to confirm it works.
- Close ADB as PROMPT.md says, with one exception. **If setupwraith was disabled, skip PROMPT.md's final reboot**,
  or casting stops again until `glass/fix-cast` runs. Turn USB and Wireless debugging off, and check with
  `tools/adb-closed.py <tv ip>`.

### Known limits on Google TV with the stock home disabled

Tell the person about these:

- Voice search for shows and songs doesn't work, because Google shows those results inside the stock home.
  "Open YouTube" works, and YouTube's own mic search works.
- Switching Google profiles needs the stock home. Re-enable `com.google.android.apps.tv.launcherx`, switch,
  then run `glass/install` again and disable it again.
- Run `glass/restore` before any factory reset.
- Casting after a reboot needs `glass/fix-cast` (setupwraith devices only).

## Undo

- Windows: `glass\restore.ps1 -TvHost <tv ip> -List <your debloat list> -Stock <stock launcher> [-RemoveLauncher]`
- macOS/Linux: `TV_HOST=<tv ip> glass/restore.sh <your debloat list> <stock launcher> [--remove-launcher]`

Your debloat list is the one in `work/` that Step 3 applied.

The stock launcher is `com.google.android.apps.tv.launcherx` on Google TV and `com.google.android.tvlauncher` on
Android TV. `backup/home-activities.txt` shows which one it was. The restore:

- switches off the key helper
- re-enables every disabled package
- gives Home back to the stock launcher
- puts the screensaver and Private DNS back from `backup/`
- with the remove option, also uninstalls the launcher and the Radio switch helper

Turning ADB on again for any of this: Settings > System > About > click "Android TV OS build" 7 times, then
Developer options > USB debugging (and Wireless debugging on Wi-Fi).
