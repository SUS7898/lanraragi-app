# Boots the test AVD the way this PC needs (docs/TROUBLESHOOTING.md F-7) and makes it look like a keyboardless tablet.
param([string]$Avd = 'lrr-tablet', [int]$Memory = 2048)
$sdk = "$env:LOCALAPPDATA\Android\Sdk"
$adb = "$sdk\platform-tools\adb.exe"
$env:PATH = "$sdk\platform-tools;" + (($env:PATH -split ';' | Where-Object { $_ -notmatch 'Nox' }) -join ';')
$env:ANDROID_SDK_ROOT = $sdk
$env:ANDROID_ADB_SERVER_PORT = "5099"
& $adb start-server | Out-Null
$log = Join-Path $PSScriptRoot "out"
New-Item -ItemType Directory -Force $log | Out-Null
$p = Start-Process -FilePath "$sdk\emulator\emulator.exe" -ArgumentList '-avd',$Avd,'-no-window','-no-audio','-no-boot-anim','-no-snapshot','-gpu','swiftshader_indirect','-memory',"$Memory",'-cores','4','-port','5560' -RedirectStandardOutput "$log\emu.out.log" -RedirectStandardError "$log\emu.err.log" -WindowStyle Hidden -PassThru
"emulator pid $($p.Id)"
$deadline = (Get-Date).AddSeconds(240)
do {
    Start-Sleep -Seconds 4
    $b = & $adb -s emulator-5560 shell getprop sys.boot_completed 2>$null
    $w = & $adb -s emulator-5560 shell wm size 2>$null
} until (($b -match '1' -and $w -match 'Physical') -or (Get-Date) -gt $deadline)
"boot=$b; $w"
& $adb -s emulator-5560 root | Out-Null
Start-Sleep -Seconds 4
& $adb -s emulator-5560 wait-for-device
# No built-in keyboard (a Galaxy tablet has none), no "Viewing full screen" window stealing the keys.
& $adb -s emulator-5560 shell "rm /dev/input/event1; settings put secure immersive_mode_confirmations confirmed; sleep 1; am get-config | head -1 | grep -o 'nokeys'"
