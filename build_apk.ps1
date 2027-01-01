$ErrorActionPreference = "Stop"

$ProjDir   = $PSScriptRoot
$EngineApk = Join-Path $ProjDir "LUMINAengine-v2.1.1.apk"
$RemoteApk = Join-Path $ProjDir "LUMINAremote-v2.1.1.apk"
$RemoteDir = Join-Path $ProjDir "remote-app"

$SdkDir = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { "$env:LOCALAPPDATA\Android\Sdk" }
if (!(Test-Path $SdkDir)) {
    throw "Android SDK nao encontrado em $SdkDir. Instala o Android SDK ou define ANDROID_HOME."
}

$BtDir = Get-ChildItem "$SdkDir\build-tools" -Directory | Sort-Object Name -Descending | Select-Object -First 1 -ExpandProperty FullName
$AndroidJar = Get-ChildItem "$SdkDir\platforms\android-*\android.jar" | Sort-Object FullName -Descending | Select-Object -First 1 -ExpandProperty FullName
if (!$BtDir -or !$AndroidJar) { throw "Build-tools ou android.jar nao encontrados em $SdkDir." }

if ($env:JAVA_HOME -and (Test-Path "$env:JAVA_HOME\bin\javac.exe")) {
    $JdkBin = "$env:JAVA_HOME\bin"
} else {
    $javacCmd = Get-Command javac.exe -ErrorAction SilentlyContinue
    if (!$javacCmd) { throw "JDK (javac.exe) nao encontrado no PATH." }
    $JdkBin = Split-Path $javacCmd.Source -Parent
}

$Keystore = if ($env:XGIMI_KS_PATH) { $env:XGIMI_KS_PATH } else { "$ProjDir\xgimi-dynamic-engine.jks" }
$KsPass   = if ($env:XGIMI_KS_PASS) { $env:XGIMI_KS_PASS } else { "xgimi123" }
$KsAlias  = if ($env:XGIMI_KS_ALIAS) { $env:XGIMI_KS_ALIAS } else { "xgimi_dyn" }
if (!(Test-Path $Keystore)) {
    & "$JdkBin\keytool.exe" -genkeypair -v `
        -keystore "$Keystore" `
        -alias $KsAlias `
        -keyalg RSA -keysize 2048 -validity 10000 `
        -storepass $KsPass -keypass $KsPass `
        -dname "CN=LUMINAengine, OU=Projector, O=Local, C=PT"
    if ($LASTEXITCODE -ne 0) { throw "keytool failed" }
}

function Build-AndroidApk {
    param(
        [string]$Label,
        [string]$ResDir,
        [string]$ManifestPath,
        [string]$SrcDir,
        [string]$WorkDir,
        [string]$OutApkPath
    )

    New-Item -ItemType Directory -Force -Path "$WorkDir\gen","$WorkDir\classes","$WorkDir\dex" | Out-Null

    Write-Host "[$Label] Compiling resources with aapt2..."
    & "$BtDir\aapt2.exe" compile --dir $ResDir -o "$WorkDir\res.zip"
    if ($LASTEXITCODE -ne 0) { throw "[$Label] aapt2 compile failed" }

    Write-Host "[$Label] Linking APK and generating R.java..."
    & "$BtDir\aapt2.exe" link `
        -I "$AndroidJar" `
        --manifest $ManifestPath `
        -o "$WorkDir\base.apk" `
        --java "$WorkDir\gen" `
        "$WorkDir\res.zip"
    if ($LASTEXITCODE -ne 0) { throw "[$Label] aapt2 link failed" }

    Write-Host "[$Label] Compiling Java sources..."
    $JavaFiles = @(Get-ChildItem -Path "$WorkDir\gen",$SrcDir -Filter "*.java" -Recurse | ForEach-Object { $_.FullName })
    & "$JdkBin\javac.exe" -source 11 -target 11 -Xlint:-options -encoding UTF-8 `
        -cp "$AndroidJar" `
        -d "$WorkDir\classes" `
        @JavaFiles
    if ($LASTEXITCODE -ne 0) { throw "[$Label] javac failed" }

    Write-Host "[$Label] Dexing bytecode with d8..."
    $ClassFiles = @(Get-ChildItem -Path "$WorkDir\classes" -Filter "*.class" -Recurse | ForEach-Object { $_.FullName })
    & "$JdkBin\java.exe" -Xmx1024M -cp "$BtDir\lib\d8.jar" com.android.tools.r8.D8 --min-api 26 --lib "$AndroidJar" --output "$WorkDir\dex" @ClassFiles
    if ($LASTEXITCODE -ne 0) { throw "[$Label] d8 failed" }

    Write-Host "[$Label] Aligning & signing APK..."
    Copy-Item "$WorkDir\base.apk" "$WorkDir\unaligned.apk" -Force
    & "$JdkBin\jar.exe" uf "$WorkDir\unaligned.apk" -C "$WorkDir\dex" classes.dex
    if ($LASTEXITCODE -ne 0) { throw "[$Label] jar uf classes.dex failed" }

    & "$BtDir\zipalign.exe" -f -p 4 "$WorkDir\unaligned.apk" "$WorkDir\aligned.apk"
    if ($LASTEXITCODE -ne 0) { throw "[$Label] zipalign failed" }

    & "$JdkBin\java.exe" -cp "$BtDir\lib\apksigner.jar" com.android.apksigner.ApkSignerTool sign `
        --v1-signing-enabled false `
        --v2-signing-enabled true `
        --v3-signing-enabled true `
        --v4-signing-enabled false `
        --ks "$Keystore" `
        --ks-key-alias $KsAlias `
        --ks-pass "pass:$KsPass" `
        --key-pass "pass:$KsPass" `
        --out $OutApkPath `
        "$WorkDir\aligned.apk"
    if ($LASTEXITCODE -ne 0) { throw "[$Label] apksigner sign failed" }

    & "$JdkBin\java.exe" -cp "$BtDir\lib\apksigner.jar" com.android.apksigner.ApkSignerTool verify --verbose $OutApkPath
    if ($LASTEXITCODE -ne 0) { throw "[$Label] apksigner verify failed" }
}

$BuildDir = "$ProjDir\build"
if (Test-Path $BuildDir) { Remove-Item -Recurse -Force $BuildDir }
New-Item -ItemType Directory -Force -Path "$BuildDir\test-classes" | Out-Null

# 1. Build Projector Engine APK (LUMINAengine-v2.1.1.apk)
Build-AndroidApk `
    -Label "1/2 LUMINAengine v2.1.1" `
    -ResDir "$ProjDir\res" `
    -ManifestPath "$ProjDir\AndroidManifest.xml" `
    -SrcDir "$ProjDir\src" `
    -WorkDir "$BuildDir\engine" `
    -OutApkPath $EngineApk

# 2. Build Phone BLE Companion APK (LUMINAremote-v2.1.1.apk)
Build-AndroidApk `
    -Label "2/2 LUMINAremote v2.1.1" `
    -ResDir "$RemoteDir\res" `
    -ManifestPath "$RemoteDir\AndroidManifest.xml" `
    -SrcDir "$RemoteDir\src" `
    -WorkDir "$BuildDir\remote" `
    -OutApkPath $RemoteApk

# 3. Run Cross-APK JVM Unit Test Suite (strict gate — aborts on any failure)
Write-Host "`n[Tests] Running Cross-APK JVM Unit Tests..."
$CpBuild = "$BuildDir\engine\classes;$BuildDir\remote\classes"
& "$JdkBin\javac.exe" -source 11 -target 11 -Xlint:-options -encoding UTF-8 `
    -cp $CpBuild `
    -d "$BuildDir\test-classes" `
    "$ProjDir\test\com\xgimi\dynamicengine\DynamicEngineUnitTests.java"
if ($LASTEXITCODE -ne 0) { throw "unit test compile failed" }

& "$JdkBin\java.exe" -cp "$CpBuild;$BuildDir\test-classes" com.xgimi.dynamicengine.DynamicEngineUnitTests *>&1 | Tee-Object -FilePath "$BuildDir\unit-tests.log"
if ($LASTEXITCODE -ne 0) { throw "unit tests failed (see $BuildDir\unit-tests.log)" }

# Clean up any superseded older version APKs / .idsig files in root folder
$KeepNames = @(
    (Split-Path $EngineApk -Leaf),
    (Split-Path $RemoteApk -Leaf)
)
Get-ChildItem -Path $ProjDir -File -ErrorAction SilentlyContinue |
    Where-Object {
        ($_.Name -like "XgimiDynamicEngine-v*.apk*" -or $_.Name -like "XgimiDynamicRemote-v*.apk*" -or $_.Name -like "LUMINA*.apk*") -and
        ($KeepNames -notcontains $_.Name)
    } |
    Remove-Item -Force -ErrorAction SilentlyContinue

Write-Host "`nBUILD SUCCESS:" -ForegroundColor Green
Write-Host "  Projector APK: $EngineApk" -ForegroundColor Green
Write-Host "  Phone BLE APK: $RemoteApk" -ForegroundColor Green
