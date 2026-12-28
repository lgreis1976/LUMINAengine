<#
.SYNOPSIS
    Cleanly stops LUMINAengine (restoring factory laser & flat LUT),
    removes the RemoteHotkeyService accessibility hook, and uninstalls the app.

.EXAMPLE
    .\Uninstall-XgimiTitanNoir.ps1
    .\Uninstall-XgimiTitanNoir.ps1 -ProjectorIp 192.168.7.164
#>
param(
    [string]$ProjectorIp = "",
    [int]$AdbPort = 5555
)

$ErrorActionPreference = "Stop"
$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path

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

Write-Host "============================================================" -ForegroundColor Yellow
Write-Host "  LUMINAengine v2.0 (Titan Noir) - Uninstaller" -ForegroundColor Yellow
Write-Host "============================================================" -ForegroundColor Yellow
Write-Host ""

$Adb = Find-Adb
if (-not $Adb) { throw "adb.exe not found. Put adb.exe in PATH or this folder and re-run." }

if (-not $ProjectorIp) {
    $ProjectorIp = Read-Host "Enter your XGIMI Titan Noir IP address (e.g. 192.168.7.164)"
}
$ProjectorIp = $ProjectorIp.Trim()
if (-not $ProjectorIp) { throw "Projector IP address is required." }
$Device = "${ProjectorIp}:${AdbPort}"

Write-Host "[1/4] Connecting to $Device..." -ForegroundColor Cyan
& $Adb connect $Device
$state = (& $Adb -s $Device get-state 2>$null)
if ($state -ne "device") { throw "Could not connect to $Device." }

Write-Host "[2/4] Stopping service and restoring factory laser/LUT..." -ForegroundColor Cyan
& $Adb -s $Device shell "am start-foreground-service -a com.xgimi.dynamicengine.STOP -n com.xgimi.dynamicengine/.DynamicEngineService" 2>$null | Out-Null
for ($w = 0; $w -lt 14; $w++) {
    Start-Sleep -Milliseconds 250
    $svcOut = (& $Adb -s $Device shell "dumpsys activity services com.xgimi.dynamicengine" 2>$null) -join "`n"
    if ($svcOut -notmatch "DynamicEngineService") { break }
}
& $Adb -s $Device shell "am stopservice com.xgimi.dynamicengine/.DynamicEngineService" 2>$null | Out-Null
Start-Sleep -Milliseconds 300

Write-Host "[3/4] Removing RemoteHotkeyService from Accessibility..." -ForegroundColor Cyan
$targetSvc = "com.xgimi.dynamicengine/com.xgimi.dynamicengine.RemoteHotkeyService"
$curAcc = (& $Adb -s $Device shell "settings get secure enabled_accessibility_services" 2>$null)
if ($curAcc) { $curAcc = (($curAcc -join "") -replace "[\r\n\s']", "") }
if ($curAcc -and $curAcc -ne "null" -and $curAcc -like "*$targetSvc*") {
    $parts = $curAcc.Split(':') | Where-Object { $_ -and $_ -ne $targetSvc }
    $newAcc = ($parts -join ':')
    if ($newAcc) {
        $safeAcc = "'" + ($newAcc -replace "[\r\n\s']", "") + "'"
        & $Adb -s $Device shell "settings put secure enabled_accessibility_services $safeAcc"
    } else {
        & $Adb -s $Device shell "settings delete secure enabled_accessibility_services"
    }
}

Write-Host "[4/4] Uninstalling com.xgimi.dynamicengine..." -ForegroundColor Cyan
$uninstOut = (& $Adb -s $Device uninstall com.xgimi.dynamicengine 2>&1) -join "`n"
$uninstExit = $LASTEXITCODE
if ($uninstOut) { Write-Host $uninstOut }
if ($uninstExit -ne 0 -or $uninstOut -match "Failure") {
    if ($uninstOut -match "Unknown package" -or $uninstOut -match "DELETE_FAILED_INTERNAL_ERROR") {
        Write-Host "Note: com.xgimi.dynamicengine was not installed on $Device." -ForegroundColor Yellow
    } else {
        throw "ADB uninstall failed (exit $uninstExit): $uninstOut"
    }
}

Write-Host ""
Write-Host "============================================================" -ForegroundColor Green
Write-Host "  UNINSTALL COMPLETE - Factory settings restored." -ForegroundColor Green
Write-Host "============================================================" -ForegroundColor Green
Write-Host ""
