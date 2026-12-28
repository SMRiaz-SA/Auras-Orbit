param(
    [string]$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..\..\..')).Path,
    [string]$Compiler,
    [string]$SdkRoot
)
$ErrorActionPreference='Stop'
if(!$Compiler){$Compiler=Join-Path $RepoRoot 'build\native-toolchain\w64devkit\bin\g++.exe'}
if(!$SdkRoot){$SdkRoot=Join-Path $RepoRoot 'desktop-app\src\main\cpp\webview2\build\native'}
$native=Join-Path $RepoRoot 'desktop-app\src\main\cpp\windows\plugin_inline_browser_host.cpp'
$client=Join-Path $RepoRoot 'desktop-app\src\main\java\com\lagradost\cloudstream3\desktop\pluginbrowser\InlineBrowserSession.java'
$proof=Join-Path $PSScriptRoot 'InlineBrowserSessionProof.java'
$loader=Join-Path $SdkRoot 'x64\WebView2Loader.dll'
foreach($required in @($Compiler,$native,$client,$proof,$loader,(Join-Path $SdkRoot 'include\WebView2.h'))){
    if(!(Test-Path -LiteralPath $required -PathType Leaf)){throw "Required local dependency is missing: $required"}
}
$work=Join-Path ([IO.Path]::GetTempPath()) ('orbit-inline-verification-'+[guid]::NewGuid())
New-Item -ItemType Directory $work|Out-Null
try{
    $bin=Join-Path $work 'bin';$classes=Join-Path $work 'classes'
    New-Item -ItemType Directory $bin,$classes|Out-Null
    Copy-Item -LiteralPath $loader -Destination $bin
    & $Compiler -std=c++17 -O2 -static-libgcc -static-libstdc++ "-I$SdkRoot\include" $native -o (Join-Path $bin 'OrbitInlineBrowserHost.exe') -lole32 -loleaut32 -lshlwapi -luuid -luser32
    if($LASTEXITCODE -ne 0){throw "Native compilation failed: $LASTEXITCODE"}
    $workerHost=Join-Path $RepoRoot 'desktop-app/src/main/cpp/windows/orbit_worker_host.cpp'
    & $Compiler -std=c++17 -municode -O2 -static-libgcc -static-libstdc++ $workerHost -o (Join-Path $bin 'OrbitWorkerHost.exe')
    if($LASTEXITCODE -ne 0){throw "Worker host compilation failed: $LASTEXITCODE"}
    & javac -encoding UTF-8 -d $classes (Join-Path $PSScriptRoot 'WorkerHostLifecycleProof.java')
    if($LASTEXITCODE -ne 0){throw "Worker host proof compilation failed: $LASTEXITCODE"}
    & java -cp $classes WorkerHostLifecycleProof (Join-Path $bin 'OrbitWorkerHost.exe')
    if($LASTEXITCODE -ne 0){throw "Worker lifecycle proof failed: $LASTEXITCODE"}
    & (Join-Path $PSScriptRoot 'run_plugin_inline_browser_host_tests.ps1') -HostDirectory $bin
    & javac -encoding UTF-8 -d $classes $client $proof
    if($LASTEXITCODE -ne 0){throw "Java compilation failed: $LASTEXITCODE"}
    & java -cp $classes InlineBrowserSessionProof $bin
    if($LASTEXITCODE -ne 0){throw "JVM browser proof failed: $LASTEXITCODE"}
    Push-Location $RepoRoot
    try{
        & .\gradlew.bat :desktop-app:verifyInlineAndroidWebView :desktop-app:verifyOrdinaryWebView :desktop-app:verifyNetworkWebView :desktop-app:verifyBrowserWorkerIntegration :desktop-app:verifyJavaScriptBridge :desktop-app:verifyWebResourceInterception :desktop-app:verifySharedBrowserProfile :desktop-app:verifyPluginCrashRecovery "-PinlineBrowserHostDirectory=$bin" --offline --console=plain
        if($LASTEXITCODE -ne 0){throw "Android adapter proof failed: $LASTEXITCODE"}
    }finally{Pop-Location}
    'LOCAL_INLINE_BROWSER_VERIFICATION_PASSED'
}finally{
    Remove-Item -LiteralPath $work -Recurse -Force -ErrorAction Stop
}
