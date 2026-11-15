# Glass edition: build the launcher from launcher\app\src\main\res\values\config.xml and install it as Home, with
# the remote-button helper (InputKeyService: hold-Home Control Center, Star and app buttons) switched on, Now
# Playing unlocked, and the Control Center's headphone list allowed. Run it again after any config.xml change.
#
# Usage: glass\install.ps1 -TvHost <tv ip> [-Helper] [-NoKeyService]
#   -Helper        also build and install the Radio switch helper (addons\radio-switch): the Control Center's
#                  Wi-Fi switch and headphone connect. Play Protect shows a warning on the TV: choose "Install anyway".
#                  Without -Helper the script leaves an installed helper alone and installs none.
#   -NoKeyService  don't switch on InputKeyService (no hold-Home panel and no remapped buttons). Use it on TVs
#                  where a key-filtering helper breaks held volume keys (see PROMPT.md, TCL G09).
param([string]$TvHost = $env:TV_HOST, [switch]$Helper, [switch]$NoKeyService)
$ErrorActionPreference = 'Stop'
$OutputEncoding = New-Object System.Text.UTF8Encoding $false
if (-not $TvHost) { throw 'pass -TvHost <tv ip> or set $env:TV_HOST' }
$repo = Split-Path -Parent $PSScriptRoot
$py = Join-Path $repo 'tools\venv\Scripts\python.exe'
$tv = Join-Path $repo 'tools\tv.py'
if (-not (Test-Path $py)) { throw 'run: python -m venv tools\venv; tools\venv\Scripts\pip install -r tools\requirements.txt' }
# JDK 17 and the Android SDK: set JAVA_HOME and ANDROID_HOME yourself, or install them into %LOCALAPPDATA%\Android\
# (jdk-dl\jdk-17* and Sdk, no admin rights needed), where this looks for them.
if (-not $env:JAVA_HOME) {
    $jdk = Get-ChildItem "$env:LOCALAPPDATA\Android\jdk-dl" -Directory -Filter 'jdk-17*' -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($jdk) { $env:JAVA_HOME = $jdk.FullName }
}
if (-not $env:ANDROID_HOME -and (Test-Path "$env:LOCALAPPDATA\Android\Sdk")) { $env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk" }

if ($NoKeyService) {
    & (Join-Path $repo 'launcher\build-and-install.ps1') -TvHost $TvHost
} else {
    & (Join-Path $repo 'launcher\build-and-install.ps1') -TvHost $TvHost -InputKeyService -RestoreKeyServices
}
$env:TV_HOST = $TvHost
# Now Playing: Android shares what's playing only with an enabled notification listener. MediaListener never
# reads a notification (and the launcher has no internet permission); this only unlocks the media sessions.
& $py -I $tv "cmd notification allow_listener com.gathin.tvhome/com.gathin.tvhome.MediaListener && echo now-playing-enabled"
# Control Center audio tile: list paired headphones (Android 12 and up; older TVs answer that it is unknown).
& $py -I $tv "pm grant com.gathin.tvhome android.permission.BLUETOOTH_CONNECT 2>/dev/null && echo bluetooth-granted || echo bluetooth-grant-not-needed"

if (-not $Helper) {
    Write-Host 'Radio switch helper not touched (pass -Helper to build and install it).'
    return
}
$helperDir = Join-Path $repo 'addons\radio-switch'
if (-not $env:ANDROID_HOME) { $env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk" }
if (-not (Test-Path (Join-Path $helperDir 'local.properties'))) {
    "sdk.dir=$($env:ANDROID_HOME -replace '\\', '/')" | Out-File -Encoding ascii (Join-Path $helperDir 'local.properties')
}
Push-Location $helperDir
try {
    .\gradlew.bat assembleRelease -q --console=plain
    if ($LASTEXITCODE -ne 0) { throw 'radio-switch build failed' }
} finally { Pop-Location }
& $py -I (Join-Path $repo 'tools\b64push.py') (Join-Path $helperDir 'app\build\outputs\apk\release\app-release.apk') /data/local/tmp/radio.apk
if ($LASTEXITCODE -ne 0) { throw 'radio-switch upload failed' }
Write-Host 'Installing the Radio switch helper: if Play Protect asks on the TV, choose "Install anyway".'
$out = & $py -I $tv 'pm install -r /data/local/tmp/radio.apk; rm -f /data/local/tmp/radio.apk'
Write-Host "radio-switch: $out"
