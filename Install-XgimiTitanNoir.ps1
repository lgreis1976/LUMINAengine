param(
    [string]$ProjectorIp = "",
    [int]$AdbPort = 5555,
    [int]$PairPort = 0,
    [string]$PairCode = ""
)

$ErrorActionPreference = "Stop"
$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$EngineApk = Join-Path $ScriptDir "LUMINAengine-v1.0.apk"

function Find-Adb {
    $cmd = Get-Command "adb.exe" -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    $wingetAdb = Get-ChildItem "$env:LOCALAPPDATA\Microsoft\WinGet\Packages\Google.PlatformTools_*\platform-tools\adb.exe" -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty FullName
    $candidates = @(
        (Join-Path $ScriptDir "adb.exe"),
        (Join-Path $ScriptDir "platform-tools\adb.exe"),
        $wingetAdb,
        (Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"),
        "C:\platform-tools\adb.exe",
        "C:\adb\adb.exe"
    )
    foreach ($c in $candidates) {
        if ($c -and (Test-Path $c)) { return $c }
    }
    return $null
}

Write-Host "============================================================" -ForegroundColor Cyan
Write-Host "  LUMINAengine v1.0 (Titan Noir + BLE + iPhone Web) - Installer" -ForegroundColor Cyan
Write-Host "============================================================" -ForegroundColor Cyan

if (-not (Test-Path $EngineApk)) { throw "Missing APK: $EngineApk" }

$Adb = Find-Adb
if (-not $Adb) { throw "adb.exe not found. Put adb.exe in PATH or this folder." }
Write-Host "[OK] Using ADB: $Adb" -ForegroundColor Green

if (-not $ProjectorIp) {
    $ProjectorIp = Read-Host "Enter your XGIMI Titan Noir IP address (e.g. 192.168.7.164)"
}
$ProjectorIp = $ProjectorIp.Trim()
if (-not $ProjectorIp) { throw "Projector IP address is required." }
$Device = "${ProjectorIp}:${AdbPort}"

if ($PairPort -gt 0 -and $PairCode) {
    & $Adb pair "${ProjectorIp}:${PairPort}" $PairCode
    if ($LASTEXITCODE -ne 0) { throw "ADB wireless pairing failed." }
}

Write-Host "[1/5] Connecting to $Device..." -ForegroundColor Cyan
& $Adb connect $Device
$state = (& $Adb -s $Device get-state 2>$null)
if ($state -ne "device") { throw "Could not connect to $Device." }

Write-Host "[2/5] Removing legacy EBL if present..." -ForegroundColor Cyan
& $Adb -s $Device uninstall com.xgimi.eblcontrol 2>$null | Out-Null

Write-Host "[3/5] Installing $(Split-Path $EngineApk -Leaf)..." -ForegroundColor Cyan
& $Adb -s $Device install -r $EngineApk
if ($LASTEXITCODE -ne 0) {
    Write-Host "Upgrade failed (likely signature change); reinstalling cleanly..." -ForegroundColor Yellow
    & $Adb -s $Device uninstall com.xgimi.dynamicengine 2>$null | Out-Null
    & $Adb -s $Device install -r $EngineApk
    if ($LASTEXITCODE -ne 0) { throw "Failed to install APK." }
}

Write-Host "[4/5] Granting Overlay, BLE Remote, Notifications, Android 14 UID Restricted Settings & Hotkey permissions..." -ForegroundColor Cyan
& $Adb -s $Device shell "pm grant com.xgimi.dynamicengine android.permission.POST_NOTIFICATIONS" 2>$null | Out-Null
& $Adb -s $Device shell "pm grant com.xgimi.dynamicengine android.permission.BLUETOOTH_CONNECT" 2>$null | Out-Null
& $Adb -s $Device shell "pm grant com.xgimi.dynamicengine android.permission.BLUETOOTH_ADVERTISE" 2>$null | Out-Null
& $Adb -s $Device shell "appops set com.xgimi.dynamicengine SYSTEM_ALERT_WINDOW allow"
& $Adb -s $Device shell "appops set --uid com.xgimi.dynamicengine SYSTEM_ALERT_WINDOW allow" 2>$null | Out-Null
& $Adb -s $Device shell "appops set --uid com.xgimi.dynamicengine ACCESS_RESTRICTED_SETTINGS allow" 2>$null | Out-Null
& $Adb -s $Device shell "appops set com.xgimi.dynamicengine ACCESS_RESTRICTED_SETTINGS allow" 2>$null | Out-Null

$targetSvc = "com.xgimi.dynamicengine/com.xgimi.dynamicengine.RemoteHotkeyService"
$curAcc = (& $Adb -s $Device shell "settings get secure enabled_accessibility_services" 2>$null)
if ($curAcc) { $curAcc = (($curAcc -join "") -replace "[\r\n\s']", "") }
if (-not $curAcc -or $curAcc -eq "null") {
    $newAcc = $targetSvc
} elseif ($curAcc -like "*$targetSvc*") {
    $newAcc = $curAcc
} else {
    $newAcc = "${curAcc}:${targetSvc}"
}
$safeAcc = "'" + ($newAcc -replace "[\r\n\s']", "") + "'"
& $Adb -s $Device shell "settings put secure enabled_accessibility_services $safeAcc"
& $Adb -s $Device shell "settings put secure accessibility_enabled 1"
Start-Sleep -Milliseconds 750

$accDump = (& $Adb -s $Device shell "dumpsys accessibility" 2>$null) -join "`n"
if ($accDump -notmatch "RemoteHotkeyService") {
    Write-Host "Re-triggering Android 14 Accessibility service bind..." -ForegroundColor Yellow
    & $Adb -s $Device shell "settings put secure accessibility_enabled 0"
    Start-Sleep -Milliseconds 400
    & $Adb -s $Device shell "settings put secure enabled_accessibility_services $safeAcc"
    & $Adb -s $Device shell "settings put secure accessibility_enabled 1"
    Start-Sleep -Milliseconds 750
}

Write-Host "[5/5] Launching LUMINAengine..." -ForegroundColor Cyan
& $Adb -s $Device shell "am start -n com.xgimi.dynamicengine/.MainActivity" | Out-Null

Write-Host "`nINSTALL COMPLETE!" -ForegroundColor Green
Write-Host "  iPhone / Browser Web Remote: http://${ProjectorIp}:8765" -ForegroundColor Cyan