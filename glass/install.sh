#!/usr/bin/env bash
# Glass edition: build the launcher from launcher/app/src/main/res/values/config.xml and install it as Home, with
# the remote-button helper (InputKeyService: hold-Home Control Center, Star and app buttons) switched on, Now
# Playing unlocked, and the Control Center's headphone list allowed. Run it again after any config.xml change.
#
# Usage: TV_HOST=<tv ip> glass/install.sh [--helper] [--no-key-service]
#   --helper          also build and install the Radio switch helper (addons/radio-switch): the Control Center's
#                     Wi-Fi switch and headphone connect. Play Protect shows a warning on the TV: choose "Install anyway".
#   --no-key-service  don't switch on InputKeyService (no hold-Home panel and no remapped buttons). Use it on TVs
#                     where a key-filtering helper breaks held volume keys (see PROMPT.md, TCL G09).
set -euo pipefail
: "${TV_HOST:?set TV_HOST to the TV IP address, e.g. TV_HOST=192.168.1.50 $0}"
HELPER=0; KEYS=1
for a in "$@"; do
  case "$a" in
    --helper) HELPER=1 ;;
    --no-key-service) KEYS=0 ;;
    *) echo "unknown option $a" >&2; exit 2 ;;
  esac
done
REPO="$(cd "$(dirname "$0")/.." && pwd)"
PY="$REPO/tools/venv/bin/python"
[ -x "$PY" ] || PY="$REPO/tools/venv/Scripts/python.exe"
[ -x "$PY" ] || { echo "run: python3 -m venv tools/venv && tools/venv/bin/pip install -r tools/requirements.txt" >&2; exit 1; }
export MSYS_NO_PATHCONV=1
tv() { "$PY" -I "$REPO/tools/tv.py" "$1"; }

if [ "$KEYS" = 1 ]; then
  INPUT_KEY_SERVICE=1 RESTORE_KEY_SERVICES=1 "$REPO/launcher/build-and-install.sh"
else
  "$REPO/launcher/build-and-install.sh"
fi
# Now Playing: Android shares what's playing only with an enabled notification listener. MediaListener never
# reads a notification (and the launcher has no internet permission); this only unlocks the media sessions.
tv "cmd notification allow_listener com.gathin.tvhome/com.gathin.tvhome.MediaListener && echo now-playing-enabled"
# Control Center audio tile: list paired headphones (Android 12 and up; older TVs answer that it is unknown).
tv "pm grant com.gathin.tvhome android.permission.BLUETOOTH_CONNECT 2>/dev/null && echo bluetooth-granted || echo bluetooth-grant-not-needed"

if [ "$HELPER" != 1 ]; then
  echo "Radio switch helper not touched (pass --helper to build and install it)."
  exit 0
fi
HELPER_DIR="$REPO/addons/radio-switch"
# The launcher's build already found ANDROID_HOME and wrote launcher/local.properties: reuse it.
[ -f "$HELPER_DIR/local.properties" ] || cp "$REPO/launcher/local.properties" "$HELPER_DIR/local.properties"
if [ -z "${JAVA_HOME:-}" ]; then
  JAVA_HOME="$(/usr/libexec/java_home -v 17 2>/dev/null || true)"
  [ -n "$JAVA_HOME" ] || { [ -d /opt/homebrew/opt/openjdk@17 ] && JAVA_HOME=/opt/homebrew/opt/openjdk@17; } || true
  export JAVA_HOME
fi
(cd "$HELPER_DIR" && ./gradlew assembleRelease -q --console=plain)
"$PY" -I "$REPO/tools/b64push.py" "$HELPER_DIR/app/build/outputs/apk/release/app-release.apk" /data/local/tmp/radio.apk
echo 'Installing the Radio switch helper: if Play Protect asks on the TV, choose "Install anyway".'
tv 'pm install -r /data/local/tmp/radio.apk; rm -f /data/local/tmp/radio.apk'
