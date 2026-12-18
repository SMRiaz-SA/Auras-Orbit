param(
    [string]$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '../../../../..')).Path,
    [string]$OutputDirectory
)
$ErrorActionPreference = 'Stop'
if (!$OutputDirectory) { $OutputDirectory = Join-Path $RepoRoot 'desktop-app/build/native/plugin-browser' }
$compiler = Join-Path $RepoRoot 'build/native-toolchain/w64devkit/bin/g++.exe'
if (!(Test-Path -LiteralPath $compiler -PathType Leaf)) {
    if ($env:AURAS_OFFLINE_BUILD -eq '1') { throw 'Offline browser build requires the pinned w64devkit compiler.' }
    $compiler = & (Join-Path $RepoRoot '.github/scripts/fetch-native-toolchain.ps1')
    if ($LASTEXITCODE -ne 0 -or !(Test-Path -LiteralPath $compiler -PathType Leaf)) { throw 'Pinned compiler unavailable.' }
}
$sdk = Join-Path $RepoRoot 'desktop-app/src/main/cpp/webview2/build/native'
$source = Join-Path $RepoRoot 'desktop-app/src/main/cpp/windows'
$loader = Join-Path $sdk 'x64/WebView2Loader.dll'
foreach ($file in @($loader,(Join-Path $sdk 'include/WebView2.h'),(Join-Path $source 'plugin_inline_browser_host.cpp'),(Join-Path $source 'orbit_worker_host.cpp'))) {
    if (!(Test-Path -LiteralPath $file -PathType Leaf)) { throw "Missing native browser dependency: $file" }
}
New-Item -ItemType Directory -Path $OutputDirectory -Force | Out-Null
$stage = Join-Path $OutputDirectory ('.build-' + [guid]::NewGuid())
New-Item -ItemType Directory -Path $stage | Out-Null
try {
    & $compiler -std=c++17 -O2 -static-libgcc -static-libstdc++ "-I$sdk/include" (Join-Path $source 'plugin_inline_browser_host.cpp') -o (Join-Path $stage 'OrbitInlineBrowserHost.exe') -lole32 -loleaut32 -lshlwapi -luuid -luser32
    if ($LASTEXITCODE -ne 0) { throw 'Plugin browser compilation failed.' }
    & $compiler -std=c++17 -municode -O2 -static-libgcc -static-libstdc++ (Join-Path $source 'orbit_worker_host.cpp') -o (Join-Path $stage 'OrbitWorkerHost.exe') -ladvapi32
    if ($LASTEXITCODE -ne 0) { throw 'Worker host compilation failed.' }
    Copy-Item -LiteralPath $loader -Destination $stage
    foreach ($name in @('OrbitInlineBrowserHost.exe','OrbitWorkerHost.exe','WebView2Loader.dll')) {
        $item = Join-Path $stage $name
        if (!(Test-Path -LiteralPath $item -PathType Leaf) -or (Get-Item -LiteralPath $item).Length -eq 0) { throw "Missing output: $name" }
    }
    $manifest = [ordered]@{
        formatVersion = 1
        sourceSha256 = [ordered]@{
            'plugin_inline_browser_host.cpp' = (Get-FileHash -LiteralPath (Join-Path $source 'plugin_inline_browser_host.cpp')).Hash
            'orbit_worker_host.cpp' = (Get-FileHash -LiteralPath (Join-Path $source 'orbit_worker_host.cpp')).Hash
            'WebView2Loader.dll' = (Get-FileHash -LiteralPath $loader).Hash
        }
        binarySha256 = [ordered]@{
            'OrbitInlineBrowserHost.exe' = (Get-FileHash -LiteralPath (Join-Path $stage 'OrbitInlineBrowserHost.exe')).Hash
            'OrbitWorkerHost.exe' = (Get-FileHash -LiteralPath (Join-Path $stage 'OrbitWorkerHost.exe')).Hash
            'WebView2Loader.dll' = (Get-FileHash -LiteralPath (Join-Path $stage 'WebView2Loader.dll')).Hash
        }
    }
    $manifest | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath (Join-Path $stage 'plugin-browser-build.json') -Encoding utf8
    foreach ($name in @('OrbitInlineBrowserHost.exe','OrbitWorkerHost.exe','WebView2Loader.dll','plugin-browser-build.json')) {
        Move-Item -LiteralPath (Join-Path $stage $name) -Destination (Join-Path $OutputDirectory $name) -Force
    }
    'PLUGIN_BROWSER_HOST_BUILD_PASSED'
} finally {
    Remove-Item -LiteralPath $stage -Recurse -Force
}
