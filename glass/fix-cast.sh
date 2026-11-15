#!/usr/bin/env bash
# Bring Chromecast back after a reboot, on a Google TV device whose setup wizard (setupwraith) had to be disabled
# so the new launcher keeps Home (the Google TV Streamer 4K needs this; most TVs do not, see GLASS.md).
# The Cast receiver reads its factory credentials from a provider inside the setup wizard. This briefly
# re-enables the wizard, waits for the receiver to load the credentials ("Created singleton instance of
# ClientAuthSigner"), then disables the wizard again. Casting then works until the next reboot.
# Needs ADB on the TV. Don't touch the remote while it runs.
#
# Usage: TV_HOST=<tv ip> glass/fix-cast.sh
set -uo pipefail
: "${TV_HOST:?set TV_HOST to the TV IP address}"
REPO="$(cd "$(dirname "$0")/.." && pwd)"
PY="$REPO/tools/venv/bin/python"
[ -x "$PY" ] || PY="$REPO/tools/venv/Scripts/python.exe"
export MSYS_NO_PATHCONV=1
tv() { "$PY" -I "$REPO/tools/tv.py" "$1"; }
WIZARD=com.google.android.tungsten.setupwraith

wait_signer() {
  local i
  for i in $(seq 1 $(( $1 / 3 ))); do
    sleep 3
    # Into a variable first: grep -q exiting early can SIGPIPE tv.py, which pipefail would report as a miss.
    local log; log=$(tv 'logcat -d -s cast_shell' 2>/dev/null || true)
    case "$log" in *'Created singleton instance of ClientAuthSigner'*) return 0 ;; esac
  done
  return 1
}
cleanup() {
  # Always disable the wizard again: left enabled, its RecoveryActivity can take Home and crash-loop some builds.
  tv "pm disable-user --user 0 $WIZARD"
  tv 'cmd package set-home-activity --user 0 com.gathin.tvhome/.MainActivity' >/dev/null
}
trap cleanup EXIT

tv 'logcat -c' >/dev/null
tv "pm enable --user 0 $WIZARD"
OK=1
# The receiver retries "Loading factory credentials" once a minute, so waiting is usually enough.
if ! wait_signer 75; then
  # Fallback: restart it; Android brings it back by itself. Never start CastReceiverService with
  # start-foreground-service: Android kills the receiver 30 s later, credentials and all.
  tv 'am force-stop com.google.android.apps.mediashell' >/dev/null
  wait_signer 45 || OK=0
fi
cleanup; trap - EXIT
if [ "$OK" = 1 ]; then
  P1=$(tv 'pidof com.google.android.apps.mediashell' | tr -d '\r\n ')
  sleep 45
  P2=$(tv 'pidof com.google.android.apps.mediashell' | tr -d '\r\n ')
  if [ -n "$P1" ] && [ "$P1" = "$P2" ]; then echo "Cast credentials loaded (receiver pid $P1 still running): casting works until the next reboot."
  else echo "WARNING: the Cast receiver restarted ($P1 -> $P2) and lost the credentials. Run this script again." >&2; fi
else
  echo 'WARNING: no ClientAuthSigner line within 2 minutes. Run this again; see docs/TROUBLESHOOTING.md ("Untrusted device").' >&2
fi
tv 'dumpsys activity activities | grep -m1 mFocusedApp'
