# Bring Chromecast back after a reboot, on a Google TV device whose setup wizard (setupwraith) had to be disabled
# so the new launcher keeps Home (the Google TV Streamer 4K needs this; most TVs do not, see GLASS.md).
# The Cast receiver reads its factory credentials from a provider inside the setup wizard
# (com.google.android.tungsten.setupwraith), which has to stay disabled so the new launcher keeps Home.
# This briefly re-enables the wizard, restarts the receiver so it loads the credentials, waits for
# "Created singleton instance of ClientAuthSigner", then disables the wizard again. The receiver keeps
# the credentials in memory until the next reboot (or until it is restarted).
#
# Needs ADB on the TV (Developer options > USB debugging on). Don't touch the remote while it runs.
# Usage: glass\fix-cast.ps1 -TvHost <tv ip>
param([string]$TvHost = $env:TV_HOST)
$ErrorActionPreference = 'Stop'
$OutputEncoding = New-Object System.Text.UTF8Encoding $false
if (-not $TvHost) { throw 'pass -TvHost <tv ip> or set $env:TV_HOST' }
$env:TV_HOST = $TvHost
$repo = Split-Path -Parent $PSScriptRoot
$py = Join-Path $repo 'tools\venv\Scripts\python.exe'
$tv = Join-Path $repo 'tools\tv.py'
function Tv([string]$cmd) { & $py -I $tv $cmd }

$wizard = 'com.google.android.tungsten.setupwraith'
Tv 'logcat -c' | Out-Null
Tv "pm enable --user 0 $wizard"
function Wait-Signer([int]$seconds) {
    for ($i = 0; $i -lt $seconds / 3; $i++) {
        Start-Sleep 3
        if (((Tv 'logcat -d -s cast_shell') -join "`n") -match 'Created singleton instance of ClientAuthSigner') { return $true }
    }
    return $false
}
try {
    # The receiver retries "Loading factory credentials" once a minute, so waiting is usually enough.
    $ok = Wait-Signer 75
    if (-not $ok) {
        # Fallback: restart it; Android brings it straight back by itself. Do NOT start CastReceiverService
        # with start-foreground-service: on this build it never calls startForeground() and Android kills
        # the receiver 30 s later (ForegroundServiceDidNotStartInTimeException), credentials and all.
        Tv 'am force-stop com.google.android.apps.mediashell' | Out-Null
        $ok = Wait-Signer 45
    }
} finally {
    # Always disable the wizard again: left enabled, its RecoveryActivity can take Home and crash-loop
    # the system on some builds.
    Tv "pm disable-user --user 0 $wizard"
    Tv 'cmd package set-home-activity --user 0 com.gathin.tvhome/.MainActivity' | Out-Null
}
if ($ok) {
    # The credentials live only in this process: make sure it survives the next minute.
    $pid1 = ((Tv 'pidof com.google.android.apps.mediashell') -join '').Trim()
    Start-Sleep 45
    $pid2 = ((Tv 'pidof com.google.android.apps.mediashell') -join '').Trim()
    if ($pid1 -and $pid1 -eq $pid2) { Write-Host "Cast credentials loaded (receiver pid $pid1 still running): casting works until the next reboot." }
    else { Write-Warning "The Cast receiver restarted ($pid1 -> $pid2) and lost the credentials. Run this script again." }
}
else { Write-Warning 'No ClientAuthSigner line within 2 minutes. Run this again; if it keeps failing, see docs/TROUBLESHOOTING.md ("Casting from a phone fails with Untrusted device").' }
$focus = (Tv 'dumpsys activity activities | grep -m1 mFocusedApp') -join ''
Write-Host "Focused: $focus"
