param([string]$RepoRoot=(Resolve-Path (Join-Path $PSScriptRoot '../../../..')).Path)
$ErrorActionPreference='Stop'
$compiler=Join-Path $RepoRoot 'build/native-toolchain/w64devkit/bin/g++.exe'
if(!(Test-Path -LiteralPath $compiler -PathType Leaf)){throw 'Pinned local compiler is required'}
$out=Join-Path ([IO.Path]::GetTempPath()) ('orbit-job-proof-'+[guid]::NewGuid())
New-Item -ItemType Directory -Path $out|Out-Null
try {
    $binary=Join-Path $out 'job-proof.exe'
    & $compiler -std=c++17 -O2 -static-libgcc -static-libstdc++ (Join-Path $PSScriptRoot 'windows_job_object_proof.cpp') -o $binary
    if($LASTEXITCODE -ne 0){throw 'Job proof compilation failed'}
    & $binary
    if($LASTEXITCODE -ne 0){throw 'Job proof failed'}
} finally {
    Remove-Item -LiteralPath $out -Recurse -Force
}
