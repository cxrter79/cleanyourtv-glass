#!/usr/bin/env bash
# Glass edition: undo everything. Switches off the launcher's remote-button helper, re-enables every package in
# your debloat list and gives Home back to the stock launcher (tools/restore.sh, from the record disable.sh
# wrote), and puts the screensaver and Private DNS back to what backup/ recorded before the first change.
# --remove-launcher also uninstalls the launcher and the Radio switch helper (your own apps, not system packages).
#
# Usage: TV_HOST=<tv ip> glass/restore.sh <debloat list> <stock launcher package> [--remove-launcher]
#   stock launcher: com.google.android.apps.tv.launcherx on Google TV, com.google.android.tvlauncher on Android TV
#   (backup/home-activities.txt shows which one owned Home).
set -euo pipefail
: "${TV_HOST:?set TV_HOST to the TV IP address}"
LIST="${1:?usage: restore.sh <debloat list> <stock launcher package> [--remove-launcher]}"
STOCK="${2:?usage: restore.sh <debloat list> <stock launcher package> [--remove-launcher]}"
REMOVE="${3:-}"
REPO="$(cd "$(dirname "$0")/.." && pwd)"
PY="$REPO/tools/venv/bin/python"
[ -x "$PY" ] || PY="$REPO/tools/venv/Scripts/python.exe"
export MSYS_NO_PATHCONV=1
tv() { "$PY" -I "$REPO/tools/tv.py" "$1"; }
backed() {  # backed <file> <key>: the value backup/ recorded, "null" when unset, nothing when there is no backup
  local f="$REPO/backup/$1"
  [ -f "$f" ] || return 1
  local v; v=$(grep -m1 "^$2=" "$f" | cut -d= -f2- | tr -d '\r' || true)
  echo "${v:-null}"
}

# The helper first: with it gone nothing can grab keys while the stock home comes back.
echo 'settings put secure enabled_accessibility_services "$(settings get secure enabled_accessibility_services | tr '"':'"' '"'\n'"' | grep -v com.gathin.tvhome | paste -sd: -)"' \
  | "$PY" -I "$REPO/tools/tv.py" --batch >/dev/null

"$REPO/tools/restore.sh" "$LIST" "$STOCK"

for s in "settings-secure.txt secure screensaver_components" "settings-global.txt global private_dns_mode" \
         "settings-global.txt global private_dns_specifier"; do
  set -- $s
  if ! v=$(backed "$1" "$3"); then echo "backup/$1 not found: $3 left as it is" >&2; continue; fi
  if [ "$v" = null ]; then tv "settings delete $2 $3" >/dev/null; else tv "settings put $2 $3 '$v'" >/dev/null; fi
done

if [ "$REMOVE" = --remove-launcher ]; then
  tv 'pm uninstall com.gathin.tvhome'
  tv 'pm uninstall com.gathin.tvhome.radio'
fi
tv 'input keyevent HOME'
sleep 3
tv 'dumpsys activity activities | grep -m1 mFocusedApp'
echo 'Restored. If Home is not the stock screen, reboot the TV once.'
