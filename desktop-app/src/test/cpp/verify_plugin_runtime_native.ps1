param([Parameter(Mandatory=$true)][string]$HostDirectory)
$ErrorActionPreference='Stop'
$bin=(Resolve-Path -LiteralPath $HostDirectory).Path
$work=Join-Path ([IO.Path]::GetTempPath()) ('orbit-native-runtime-proof-'+[guid]::NewGuid())
New-Item -ItemType Directory -Path $work | Out-Null
try {
    & pwsh -NoProfile -File (Join-Path $PSScriptRoot 'run_plugin_inline_browser_host_tests.ps1') -HostDirectory $bin
    if($LASTEXITCODE -ne 0){throw 'Native browser verification failed'}
    $client=Join-Path $PSScriptRoot '../../main/java/com/lagradost/cloudstream3/desktop/pluginbrowser/InlineBrowserSession.java'
    $metadata=Join-Path (Split-Path $client) 'NativeResourceRequest.java'
    $android=Join-Path $PSScriptRoot '../../../../android-stubs/src/main/java/android'
    & javac -encoding UTF-8 -d $work $client $metadata (Join-Path $android 'annotation/Implemented.java') (Join-Path $android 'net/Uri.java') (Join-Path $android 'webkit/WebResourceRequest.java') (Join-Path $PSScriptRoot 'InlineBrowserSessionProof.java') (Join-Path $PSScriptRoot 'WorkerHostLifecycleProof.java')
    if($LASTEXITCODE -ne 0){throw 'Native runtime proof compilation failed'}
    & java -cp $work WorkerHostLifecycleProof (Join-Path $bin 'OrbitWorkerHost.exe')
    if($LASTEXITCODE -ne 0){throw 'Native worker supervision proof failed'}
    & java -cp $work InlineBrowserSessionProof $bin
    if($LASTEXITCODE -ne 0){throw 'JVM browser session proof failed'}
    'NATIVE_RUNTIME_VERIFICATION_PASSED'
} finally {
    Remove-Item -LiteralPath $work -Recurse -Force
}
