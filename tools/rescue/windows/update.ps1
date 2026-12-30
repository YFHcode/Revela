# Copies the history out of the old Revela, keeps a second copy on this PC,
# then installs the new Revela. It never uninstalls or clears anything.
param([string]$Adb = '', [string]$Backup = '', [int]$WaitSeconds = 180)

$ErrorActionPreference = 'Continue'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$old = 'com.revela.app'
$new = 'com.yfhcode.revela'
$newCode = 3
$apk = Join-Path $here 'revela-0.3.0.apk'
$dex = Join-Path $here 'revela-rescue.dex'
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
if (-not $Backup) { $Backup = Join-Path $env:USERPROFILE 'Revela-backup' }
New-Item -ItemType Directory -Force -Path $Backup | Out-Null
$log = Join-Path $Backup "log-$stamp.txt"

function Say([string]$text, [string]$color = 'Gray') {
    Write-Host $text -ForegroundColor $color
    Add-Content -Path $log -Value $text
}
function Stop-Here([string]$text) {
    Say ''
    Say "STOPPED: $text" 'Red'
    Say 'Nothing was removed from the phone. Send Claude this file:' 'Yellow'
    Say $log 'Yellow'
    exit 1
}
$script:serial = $null
function Adb([string[]]$arguments) {
    $all = @()
    if ($script:serial) { $all += @('-s', $script:serial) }
    $all += $arguments
    $out = & $Adb @all 2>&1 | ForEach-Object { "$_".TrimEnd() }
    $script:code = $LASTEXITCODE
    $text = ($out -join "`n").Trim()
    Add-Content -Path $log -Value ("> adb " + ($arguments -join ' ') + "`n" + $text)
    return $text
}
function Has-App([string]$name) {
    return ((Adb @('shell', "pm list packages --user 0 $name")) -split "`n") -contains "package:$name"
}
function Version-Of([string]$name) {
    if ((Adb @('shell', "dumpsys package $name")) -match 'versionCode=(\d+)') { return [int]$Matches[1] }
    return 0
}

Say 'Revela: save the history, then install the new version' 'Cyan'
foreach ($file in @($apk, $dex)) {
    if (-not (Test-Path $file)) { Stop-Here "$file is missing. Extract the whole zip first." }
}

# 1. adb, Google's tool for talking to the phone
if (-not $Adb) {
    $known = Get-Command adb -ErrorAction SilentlyContinue
    if ($known) { $Adb = $known.Source } else { $Adb = Join-Path $here 'platform-tools\adb.exe' }
    if (-not (Test-Path $Adb)) {
        Say "Downloading Google's phone tools..."
        try {
            [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
            $ProgressPreference = 'SilentlyContinue'
            $zip = Join-Path $here 'platform-tools.zip'
            Invoke-WebRequest -UseBasicParsing 'https://dl.google.com/android/repository/platform-tools-latest-windows.zip' -OutFile $zip
            Expand-Archive -Path $zip -DestinationPath $here -Force
        } catch { Stop-Here "The download failed: $_" }
    }
    # Started on its own: inside a pipeline the background server would keep the window waiting.
    $server = Start-Process -FilePath $Adb -ArgumentList 'start-server' -WindowStyle Hidden -PassThru
    $server.WaitForExit()
}

# 2. The phone
$end = (Get-Date).AddSeconds($WaitSeconds)
$hint = ''
while ($true) {
    $lines = @((Adb @('devices')) -split "`n" | Where-Object { $_ -match "\t" })
    $ready = @($lines | Where-Object { $_ -match "\tdevice$" })
    if ($ready.Count -eq 1) { $script:serial = ($ready[0] -split "\t")[0]; break }
    if ($ready.Count -gt 1) { Stop-Here 'More than one phone is connected. Leave only the one with Revela plugged in.' }
    if ($lines -match 'unauthorized') { $next = 'Unlock the phone and accept "Allow USB debugging?".' }
    else { $next = 'No phone yet. Plug it in and turn on Developer options > USB debugging.' }
    if ($next -ne $hint) { Say $next 'Yellow'; $hint = $next }
    if ((Get-Date) -gt $end) { Stop-Here 'The phone did not answer.' }
    Start-Sleep -Seconds 2
}
Say ('Phone found: ' + (Adb @('shell', 'getprop ro.product.model')) + ', Android ' + (Adb @('shell', 'getprop ro.build.version.release'))) 'Green'

# 3. Copy the history out of the old app, which is only read
$saved = $null
if (Has-App $old) {
    Say 'Old Revela found. Copying its history (keep the phone connected)...'
    $tool = '/data/local/tmp/revela-rescue.dex'
    $saved = "revela-history-$stamp.zip"
    Adb @('shell', "rm -f $tool") | Out-Null
    Adb @('push', $dex, $tool) | Out-Null
    if ($script:code -ne 0) { Stop-Here 'The copying tool could not be put on the phone.' }
    Adb @('shell', "chmod 444 $tool") | Out-Null
    $result = Adb @('shell', "run-as $old sh -c 'CLASSPATH=$tool exec app_process /system/bin Rescue /data/user/0/$old' | cat > /sdcard/Download/$saved")
    Adb @('shell', "rm -f $tool") | Out-Null
    if ($result -notmatch 'RESCUE OK: (.+)') { Stop-Here "The history could not be copied. $result" }
    Say $Matches[1] 'Green'

    # A second copy on this PC, compared with the one on the phone
    $local = Join-Path $Backup $saved
    Adb @('pull', "/sdcard/Download/$saved", $local) | Out-Null
    if (-not (Test-Path $local)) { Stop-Here 'The copy did not arrive on this PC.' }
    $there = ((Adb @('shell', "sha256sum /sdcard/Download/$saved")) -split '\s')[0]
    $mine = (Get-FileHash -Algorithm SHA256 -Path $local).Hash
    if ($there -ne $mine) { Stop-Here 'The copy on this PC differs from the one on the phone.' }
    try {
        Add-Type -AssemblyName System.IO.Compression.FileSystem
        $archive = [IO.Compression.ZipFile]::OpenRead($local)
        $names = @($archive.Entries | ForEach-Object { $_.FullName })
        $archive.Dispose()
    } catch { Stop-Here "The copy cannot be opened: $_" }
    foreach ($name in @('passphrase', 'revela.db', 'complete')) {
        if ($names -notcontains $name) { Stop-Here "The copy is not complete ($name is missing)." }
    }
    Say "Second copy, checked: $local" 'Green'
} else {
    Say 'The old Revela is not on this phone, so there is nothing to copy.' 'Yellow'
}

# 4. The new version: installs next to the old app, or over an earlier new one, keeping its data
if ((Has-App $new) -and ((Version-Of $new) -ge $newCode)) {
    Say 'Revela 0.3.0 is already installed.' 'Green'
} else {
    Say 'Installing Revela 0.3.0. If the phone asks, tap Install...'
    $result = Adb @('install', '-r', $apk)
    if (-not ((Has-App $new) -and ((Version-Of $new) -ge $newCode))) {
        if ($result -match 'USER_RESTRICTED|canceled') {
            Adb @('push', $apk, '/sdcard/Download/revela-0.3.0.apk') | Out-Null
            Stop-Here 'Xiaomi blocked the installation. Either turn on Developer options > Install via USB and run this again, or open revela-0.3.0.apk in Downloads on the phone. Your history is already saved.'
        }
        Stop-Here "The installation failed. $result"
    }
    Say 'Revela 0.3.0 is installed.' 'Green'
}
Adb @('shell', "am start -n $new/com.revela.app.MainActivity") | Out-Null

Say ''
Say 'DONE. Now on the phone:' 'Cyan'
if ($saved) {
    Say '1. In the new Revela, tap "Restore my history".'
    Say "2. Choose Downloads > $saved, then tap Restore."
    Say '3. Check that your past weeks are there. Keep the old Revela until then.'
    Say '(If the new Revela already shows your past weeks, there is nothing to restore.)'
    Say 'The saved files also hold the key to your history: keep them private.' 'Yellow'
}
