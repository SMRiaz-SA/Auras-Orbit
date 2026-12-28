$ErrorActionPreference = "Stop"

$javaHome = $env:JAVA_HOME
if ([string]::IsNullOrEmpty($javaHome)) {
    # Try to find it from java.exe
    $javaExe = (Get-Command java.exe -ErrorAction SilentlyContinue).Path
    if ($javaExe) {
        $javaHome = (Get-Item $javaExe).Directory.Parent.FullName
    } else {
        Write-Error "JAVA_HOME is not set and java.exe is not in PATH."
    }
}

$jniInclude = Join-Path $javaHome "include"
$jniWin32 = Join-Path $jniInclude "win32"

if (!(Test-Path (Join-Path $jniInclude "jni.h"))) {
    Write-Error "Could not find jni.h in $jniInclude.`nPlease install a JDK (not a JRE) and ensure the JAVA_HOME environment variable is set correctly (e.g., C:\Program Files\Java\jdk-21)."
}

$cppDir = "desktop-app\src\main\cpp"
$outDir = "desktop-app\build\native\jni"
$objectDir = "desktop-app\build\native\obj"
$webview2Dir = Join-Path $cppDir "webview2\build\native"
$webview2Include = Join-Path $webview2Dir "include"
$webview2Dll = Join-Path $webview2Dir "x64\WebView2Loader.dll"

if (!(Test-Path $outDir)) {
    New-Item -ItemType Directory -Force -Path $outDir | Out-Null
}
if (!(Test-Path $objectDir)) {
    New-Item -ItemType Directory -Force -Path $objectDir | Out-Null
}

# Older local builds placed MSVC intermediates beside the runtime DLL. Remove those stale copies
# so the resource sync does not carry compiler files into the distributable.
foreach ($artifactName in @('player_bridge.obj', 'player_bridge.lib', 'player_bridge.exp')) {
    $staleArtifact = Join-Path $outDir $artifactName
    if (Test-Path -LiteralPath $staleArtifact -PathType Leaf) {
        Remove-Item -LiteralPath $staleArtifact -Force
    }
}

# Copy WebView2Loader.dll to the output directory so it can be loaded at runtime
if (Test-Path $webview2Dll) {
    Copy-Item $webview2Dll -Destination $outDir -Force
}

$outFile = Join-Path $outDir "player_bridge.dll"

$sourceFile = Join-Path $cppDir "player_bridge.cpp"
$gpp = Join-Path $PSScriptRoot 'build/native-toolchain/w64devkit/bin/g++.exe'
$toolchain = ''
$exitCode = 0

if (Test-Path -LiteralPath $gpp -PathType Leaf) {
    Write-Host "Compiling JNI bridge with the pinned w64devkit g++ toolchain..."
    $gppArgs = @(
        "-shared",
        "-m64",
        "-o", $outFile,
        $sourceFile,
        "-I$jniInclude",
        "-I$jniWin32",
        "-I$webview2Include",
        "-std=c++17",
        "-static-libgcc",
        "-static-libstdc++",
        "-Wl,--kill-at",
        "-lole32",
        "-luuid",
        "-lgdi32",
        "-ldwmapi"
    )
    & $gpp @gppArgs
    $exitCode = $LASTEXITCODE
    $toolchain = 'w64devkit-2.10.0'
} elseif ($env:AURAS_OFFLINE_BUILD -eq '1') {
    $vswhere = 'C:\Program Files (x86)\Microsoft Visual Studio\Installer\vswhere.exe'
    if (-not (Test-Path -LiteralPath $vswhere -PathType Leaf)) {
        throw 'Offline JNI compilation needs the pinned w64devkit compiler or Visual Studio C++ Build Tools; no toolchain download was attempted.'
    }
    $installationPath = & $vswhere -latest -products '*' -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
    if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace([string] $installationPath)) {
        throw 'Offline JNI compilation could not locate Visual Studio C++ Build Tools; no toolchain download was attempted.'
    }
    $vcVars = Join-Path ([string] $installationPath) 'VC/Auxiliary/Build/vcvars64.bat'
    $cl = Get-ChildItem -LiteralPath (Join-Path ([string] $installationPath) 'VC/Tools/MSVC') -Filter cl.exe -File -Recurse -ErrorAction SilentlyContinue |
        Where-Object { $_.FullName -match '\\bin\\Hostx64\\x64\\cl\.exe$' } |
        Sort-Object FullName -Descending |
        Select-Object -First 1
    if (-not (Test-Path -LiteralPath $vcVars -PathType Leaf) -or $null -eq $cl) {
        throw 'Offline JNI compilation could not find vcvars64.bat and the x64 MSVC compiler; no toolchain download was attempted.'
    }

    Write-Host "Compiling JNI bridge with the installed Visual Studio C++ toolchain..."
    $clCommand = 'call "{0}" >nul && cl.exe /nologo /LD /MT /EHsc /std:c++17 /utf-8 /DNOMINMAX /I"{1}" /I"{2}" /I"{3}" /Fo"{4}\player_bridge.obj" "{5}" /link /OUT:"{6}" /IMPLIB:"{4}\player_bridge.lib" ole32.lib uuid.lib user32.lib gdi32.lib dwmapi.lib' -f `
        $vcVars, $jniInclude, $jniWin32, $webview2Include, $objectDir, $sourceFile, $outFile
    & $env:ComSpec /d /s /c $clCommand
    $exitCode = $LASTEXITCODE
    $toolchain = "MSVC-$($cl.VersionInfo.FileVersion)"
} else {
    Write-Host "Compiling JNI bridge with the pinned w64devkit g++ toolchain..."
    $compiler = & .\.github\scripts\fetch-native-toolchain.ps1
    if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace([string] $compiler)) {
        throw 'Could not resolve the pinned w64devkit compiler.'
    }
    $gppArgs = @(
        "-shared",
        "-m64",
        "-o", $outFile,
        $sourceFile,
        "-I$jniInclude",
        "-I$jniWin32",
        "-I$webview2Include",
        "-std=c++17",
        "-static-libgcc",
        "-static-libstdc++",
        "-Wl,--kill-at",
        "-lole32",
        "-luuid",
        "-lgdi32",
        "-ldwmapi"
    )
    & $compiler @gppArgs
    $exitCode = $LASTEXITCODE
    $toolchain = 'w64devkit-2.10.0'
}

if ($exitCode -ne 0 -or -not (Test-Path -LiteralPath $outFile -PathType Leaf)) {
    throw "Native JNI bridge compilation failed with exit code $exitCode."
}

$manifest = [ordered]@{
    toolchain = $toolchain
    sourceSha256 = (Get-FileHash -LiteralPath $sourceFile -Algorithm SHA256).Hash
    binarySha256 = (Get-FileHash -LiteralPath $outFile -Algorithm SHA256).Hash
}
$manifest | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $outDir 'native-build.json') -Encoding utf8
Write-Host "Successfully compiled $outFile using $toolchain"
