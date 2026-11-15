# Glass edition: undo everything. Switches off the launcher's remote-button helper, re-enables every package in
# your debloat list and gives Home back to the stock launcher (tools\restore.ps1, from the record disable.ps1
# wrote), and puts the screensaver and Private DNS back to what backup\ recorded before the first change.
# -RemoveLauncher also uninstalls the launcher and the Radio switch helper (your own apps, not system packages).
#
# Usage: glass\restore.ps1 -TvHost <tv ip> -List work\debloat.txt -Stock <stock launcher package> [-RemoveLauncher]
#   -Stock: com.google.android.apps.tv.launcherx on Google TV, com.google.android.tvlauncher on Android TV
#           (backup\home-activities.txt shows which one owned Home).
param(
    [string]$TvHost = $env:TV_HOST,
    [Parameter(Mandatory = $true)][string]$List,
    [string]$Stock = 'com.google.android.apps.tv.launcherx',
    [switch]$RemoveLauncher
)
$ErrorActionPreference = 'Stop'
$OutputEncoding = New-Object System.Text.UTF8Encoding $false
if (-not $TvHost) { throw 'pass -TvHost <tv ip> or set $env:TV_HOST' }
$env:TV_HOST = $TvHost
$repo = Split-Path -Parent $PSScriptRoot
$py = Join-Path $repo 'tools\venv\Scripts\python.exe'
$tv = Join-Path $repo 'tools\tv.py'
function Tv([string]$cmd) { & $py -I $tv $cmd }
function Backed([string]$file, [string]$key) {
    $path = Join-Path $repo "backup\$file"
    if (-not (Test-Path $path)) { return $null }
    $line = Select-String -Path $path -Pattern "^$([regex]::Escape($key))=" | Select-Object -First 1
    if ($line) { return $line.Line.Substring($key.Length + 1) } else { return 'null' }
}

# The helper first: with it gone nothing can grab keys while the stock home comes back.
'settings put secure enabled_accessibility_services "$(settings get secure enabled_accessibility_services | tr '':'' ''\n'' | grep -v com.gathin.tvhome | paste -sd: -)"' |
    & $py -I $tv --batch | Out-Null

& (Join-Path $repo 'tools\restore.ps1') -TvHost $TvHost $List -Stock $Stock

foreach ($s in @(@('settings-secure.txt', 'secure', 'screensaver_components'),
                 @('settings-global.txt', 'global', 'private_dns_mode'),
                 @('settings-global.txt', 'global', 'private_dns_specifier'))) {
    $v = Backed $s[0] $s[2]
    if ($null -eq $v) { Write-Warning "backup\$($s[0]) not found: $($s[2]) left as it is"; continue }
    if ($v -eq 'null' -or $v -eq '') { Tv "settings delete $($s[1]) $($s[2])" | Out-Null }
    else { Tv "settings put $($s[1]) $($s[2]) '$v'" | Out-Null }
}

if ($RemoveLauncher) {
    Tv 'pm uninstall com.gathin.tvhome'
    Tv 'pm uninstall com.gathin.tvhome.radio'
}
Tv 'input keyevent HOME'
Start-Sleep 3
Write-Host ((Tv 'dumpsys activity activities | grep -m1 mFocusedApp') -join '')
Write-Host 'Restored. If Home is not the stock screen, reboot the TV once.'
