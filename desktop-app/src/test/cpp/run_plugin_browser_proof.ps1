param(
    [string]$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..\..\..')).Path
)
$ErrorActionPreference = 'Stop'
$compiler = Join-Path $RepoRoot 'build\native-toolchain\w64devkit\bin\g++.exe'
$sdk = Join-Path $RepoRoot 'desktop-app\src\main\cpp\webview2\build\native'
$source = Join-Path $PSScriptRoot 'plugin_browser_proof.cpp'
$loader = Join-Path $sdk 'x64\WebView2Loader.dll'
$header = Join-Path $sdk 'include\WebView2.h'
foreach ($required in @($compiler, $source, $loader, $header)) {
    if (!(Test-Path -LiteralPath $required -PathType Leaf)) {
        throw "Required local proof dependency is missing: $required"
    }
}
$work = Join-Path ([IO.Path]::GetTempPath()) ('orbit-browser-proof-' + [guid]::NewGuid())
New-Item -ItemType Directory -Path $work | Out-Null
try {
    Copy-Item -LiteralPath $loader -Destination $work
    $exe = Join-Path $work 'BrowserProof.exe'
    & $compiler -std=c++17 -O2 -static-libgcc -static-libstdc++ "-I$sdk\include" $source -o $exe -lole32 -luuid -luser32
    if ($LASTEXITCODE -ne 0) { throw "Native browser proof compilation failed: $LASTEXITCODE" }
    Push-Location $work
    try {
        & $exe
        if ($LASTEXITCODE -ne 0) { throw "Native browser proof failed: $LASTEXITCODE" }
    } finally { Pop-Location }
} finally {
    # The proof creates only an isolated temporary browser profile.
    # A transient browser handle can delay removal on Windows.
    for ($attempt = 0; $attempt -lt 10 -and (Test-Path -LiteralPath $work); $attempt++) {
        Remove-Item -LiteralPath $work -Recurse -Force -ErrorAction SilentlyContinue
        if (Test-Path -LiteralPath $work) { Start-Sleep -Milliseconds 200 }
    }
    if (Test-Path -LiteralPath $work) { Write-Warning "Isolated proof files remain at $work" }
}
