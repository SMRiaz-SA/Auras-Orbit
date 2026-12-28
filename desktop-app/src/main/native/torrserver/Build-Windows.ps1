[CmdletBinding()]
param(
    [switch] $Offline,
    [switch] $ContinueOnFullTestFailure,
    [string] $SourceCachePath = (Join-Path $env:TEMP 'auras-torrserver-matrix152'),
    [string] $DependencyCachePath = (Join-Path $env:TEMP 'auras-torrent-dependency-v1.2.34')
)

$ErrorActionPreference = 'Stop'

$sourceUri = 'https://github.com/YouROK/TorrServer.git'
$sourceTag = 'MatriX.152'
$sourceCommitExpected = 'cfefc6c99699471d96d781fe3a3e30f300fc56a5'
$dependencyUri = 'https://github.com/tsynik/torrent.git'
$dependencyTag = 'v1.2.34'
$dependencyCommitExpected = '0da80895fafaa007c8814c3d54382cd32b7922ab'
$goVersionExpected = 'go1.25.7'
$goArchiveSha256 = 'c75e5f4ff62d085cc0017be3ad19d5536f46825fa05db06ec468941f847e3228'
$binaryFilename = 'TorrServer-windows-amd64.exe'
$version = 'MatriX.152'
$buildId = 'AurasOrbit-MatriX.152-TrackerDialPrivateV1'

$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..\..\..\..'))
$outputDirectory = Join-Path $repoRoot 'desktop-app\build\native\torrserver'
$sourcePatch = Join-Path $PSScriptRoot 'patches\torrserver-matrix152.patch'
$dependencyPatch = Join-Path $PSScriptRoot 'patches\torrent-v1.2.34.patch'
$tempRoot = [IO.Path]::GetFullPath($env:TEMP)
$workDirectoryName = 'auras-torrserver-matrix152-build-' + [Guid]::NewGuid().ToString('N')
$workDirectory = Join-Path $tempRoot $workDirectoryName
$goInstallRoot = Join-Path $tempRoot 'auras-go1.25.7-win-amd64'
$goExecutable = Join-Path $goInstallRoot 'go\bin\go.exe'
$goArchivePath = Join-Path $tempRoot 'go1.25.7.windows-amd64.zip'
$workSucceeded = $false

function Invoke-GitChecked {
    param([string] $Directory, [string[]] $Arguments)
    $result = & git -C $Directory @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "git $($Arguments -join ' ') failed in '$Directory': $result"
    }
    return ($result | Out-String).Trim()
}

function Invoke-GoChecked {
    param([string] $Directory, [string[]] $Arguments)
    Push-Location $Directory
    try {
        & $goExecutable @Arguments
        if ($LASTEXITCODE -ne 0) {
            throw "go $($Arguments -join ' ') failed in '$Directory' with exit code $LASTEXITCODE"
        }
    } finally {
        Pop-Location
    }
}

function Invoke-GoFullSuite {
    param([string] $Directory, [string[]] $Arguments)
    Push-Location $Directory
    try {
        $output = & $goExecutable @Arguments 2>&1
        $exitCode = $LASTEXITCODE
        $text = ($output | Out-String).TrimEnd()
        if ($text.Length -gt 0) { Write-Host $text }
        $failures = @($text -split "`r?`n" | Where-Object { $_ -match '^(--- FAIL:|FAIL\s)' })
        if ($exitCode -ne 0 -and -not $ContinueOnFullTestFailure) {
            throw "go $($Arguments -join ' ') failed in '$Directory' with exit code $exitCode. Use -ContinueOnFullTestFailure only after reviewing the test failures."
        }
        return [pscustomobject]@{
            Status = if ($exitCode -eq 0) { 'passed' } else { 'failed' }
            ExitCode = $exitCode
            Failures = $failures
        }
    } finally {
        Pop-Location
    }
}

function Copy-PinnedCheckout {
    param(
        [string] $RepositoryUri,
        [string] $Tag,
        [string] $ExpectedCommit,
        [string] $CachePath,
        [string] $DestinationPath
    )

    if ($Offline) {
        if (-not (Test-Path -LiteralPath (Join-Path $CachePath '.git'))) {
            throw "Offline source cache missing: '$CachePath'. No network request was attempted."
        }
        $cachedCommit = Invoke-GitChecked $CachePath @('rev-parse', "$Tag^{commit}")
        if ($cachedCommit -ne $ExpectedCommit) {
            throw "Offline source cache '$CachePath' resolves $Tag to $cachedCommit, expected $ExpectedCommit."
        }
        & git clone --no-hardlinks --single-branch --branch $Tag $CachePath $DestinationPath
    } else {
        & git clone --depth 1 --single-branch --branch $Tag $RepositoryUri $DestinationPath
    }
    if ($LASTEXITCODE -ne 0) {
        throw "Unable to obtain pinned source $RepositoryUri@$Tag."
    }

    $actualCommit = Invoke-GitChecked $DestinationPath @('rev-parse', 'HEAD')
    if ($actualCommit -ne $ExpectedCommit) {
        throw "Checkout '$Tag' resolved to $actualCommit, expected $ExpectedCommit."
    }
    return $actualCommit
}

if (-not (Test-Path -LiteralPath $sourcePatch -PathType Leaf)) { throw "Missing native patch: $sourcePatch" }
if (-not (Test-Path -LiteralPath $dependencyPatch -PathType Leaf)) { throw "Missing dependency patch: $dependencyPatch" }

New-Item -ItemType Directory -Path $workDirectory -Force | Out-Null
$sourceDirectory = Join-Path $workDirectory 'torrserver'
$dependencyDirectory = Join-Path $workDirectory 'torrent'

$originalGoEnv = @{}
foreach ($name in @('GOOS', 'GOARCH', 'CGO_ENABLED', 'GOTOOLCHAIN', 'GOPROXY', 'GOSUMDB')) {
    $originalGoEnv[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
}

try {
    if (-not (Test-Path -LiteralPath $goExecutable -PathType Leaf)) {
        if ($Offline) {
            throw "Go $goVersionExpected missing at '$goExecutable'. Offline mode did not download a toolchain."
        }
        Invoke-WebRequest -Uri 'https://go.dev/dl/go1.25.7.windows-amd64.zip' -OutFile $goArchivePath
        $downloadHash = (Get-FileHash -LiteralPath $goArchivePath -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($downloadHash -ne $goArchiveSha256) {
            throw "Go toolchain archive SHA-256 mismatch: got $downloadHash."
        }
        New-Item -ItemType Directory -Path $goInstallRoot -Force | Out-Null
        Expand-Archive -LiteralPath $goArchivePath -DestinationPath $goInstallRoot -Force
    }
    if (-not (Test-Path -LiteralPath $goExecutable -PathType Leaf)) {
        throw "Pinned Go toolchain was not extracted to '$goExecutable'."
    }
    $goVersionOutput = (& $goExecutable version 2>&1 | Out-String).Trim()
    if ($LASTEXITCODE -ne 0 -or -not $goVersionOutput.Contains($goVersionExpected)) {
        throw "Expected $goVersionExpected, got '$goVersionOutput'."
    }

    $env:GOTOOLCHAIN = 'local'
    if ($Offline) {
        $env:GOPROXY = 'off'
        $env:GOSUMDB = 'off'
    }

    $sourceCommit = Copy-PinnedCheckout $sourceUri $sourceTag $sourceCommitExpected $SourceCachePath $sourceDirectory
    $dependencyCommit = Copy-PinnedCheckout $dependencyUri $dependencyTag $dependencyCommitExpected $DependencyCachePath $dependencyDirectory

    Invoke-GitChecked $sourceDirectory @('apply', '--check', $sourcePatch) | Out-Null
    Invoke-GitChecked $sourceDirectory @('apply', $sourcePatch) | Out-Null
    Invoke-GitChecked $dependencyDirectory @('apply', '--check', $dependencyPatch) | Out-Null
    Invoke-GitChecked $dependencyDirectory @('apply', $dependencyPatch) | Out-Null

    $serverDirectory = Join-Path $sourceDirectory 'server'
    Invoke-GoChecked $dependencyDirectory @('test', './tracker', '-count=1')
    Invoke-GoChecked $serverDirectory @('mod', 'edit', "-replace=github.com/anacrolix/torrent@v1.59.1=$dependencyDirectory")
    Invoke-GoChecked $serverDirectory @('test', './torr/utils', './torr', '-count=1')
    $dependencyFullTest = Invoke-GoFullSuite $dependencyDirectory @('test', './...', '-count=1')
    $serverFullTest = Invoke-GoFullSuite $serverDirectory @('test', './...', '-count=1')

    $env:GOOS = 'windows'
    $env:GOARCH = 'amd64'
    $env:CGO_ENABLED = '0'
    $env:GOTOOLCHAIN = 'local'
    if ($Offline) {
        $env:GOPROXY = 'off'
        $env:GOSUMDB = 'off'
    }

    $builtBinary = Join-Path $workDirectory $binaryFilename
    Invoke-GoChecked $serverDirectory @(
        'build', '-tags=nosqlite', '-trimpath', '-buildvcs=false',
        '-ldflags=-s -w -checklinkname=0', '-o', $builtBinary, './cmd'
    )
    if (-not (Test-Path -LiteralPath $builtBinary -PathType Leaf)) {
        throw 'Go build returned successfully without producing the TorrServer executable.'
    }

    $binaryInfo = Get-Item -LiteralPath $builtBinary
    $binarySha256 = (Get-FileHash -LiteralPath $builtBinary -Algorithm SHA256).Hash.ToLowerInvariant()
    $sourcePatchSha256 = (Get-FileHash -LiteralPath $sourcePatch -Algorithm SHA256).Hash.ToLowerInvariant()
    $dependencyPatchSha256 = (Get-FileHash -LiteralPath $dependencyPatch -Algorithm SHA256).Hash.ToLowerInvariant()
    $fullNativeTestsPassed = $dependencyFullTest.ExitCode -eq 0 -and $serverFullTest.ExitCode -eq 0
    $fullNativeTestFailures = @($dependencyFullTest.Failures + $serverFullTest.Failures)
    $manifest = [ordered]@{
        formatVersion = 1
        version = $version
        sha256 = $binarySha256
        sizeBytes = [long]$binaryInfo.Length
        sourceCommit = $sourceCommit
        dependencyCommit = $dependencyCommit
        buildId = $buildId
        binaryFilename = $binaryFilename
        sourceTag = $sourceTag
        sourceRepository = $sourceUri
        dependencyTag = $dependencyTag
        dependencyRepository = $dependencyUri
        goVersion = $goVersionOutput
        goArchiveSha256 = $goArchiveSha256
        sourcePatchSha256 = $sourcePatchSha256
        dependencyPatchSha256 = $dependencyPatchSha256
        dependencyFullTestStatus = $dependencyFullTest.Status
        dependencyFullTestExitCode = $dependencyFullTest.ExitCode
        serverFullTestStatus = $serverFullTest.Status
        serverFullTestExitCode = $serverFullTest.ExitCode
        fullNativeTestsPassed = $fullNativeTestsPassed
        fullNativeTestFailures = $fullNativeTestFailures
        buildFlags = @('GOOS=windows', 'GOARCH=amd64', 'CGO_ENABLED=0', '-tags=nosqlite', '-trimpath', '-buildvcs=false', '-ldflags=-s -w -checklinkname=0')
        builtUtc = [DateTime]::UtcNow.ToString('o')
    }
    $manifestJson = $manifest | ConvertTo-Json -Depth 4

    New-Item -ItemType Directory -Path $outputDirectory -Force | Out-Null
    $outputBinary = Join-Path $outputDirectory $binaryFilename
    $outputManifest = Join-Path $outputDirectory 'TorrServer-build.json'
    Copy-Item -LiteralPath $builtBinary -Destination $outputBinary -Force
    [IO.File]::WriteAllText($outputManifest, $manifestJson + [Environment]::NewLine, [Text.UTF8Encoding]::new($false))

    $copiedHash = (Get-FileHash -LiteralPath $outputBinary -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($copiedHash -ne $binarySha256 -or (Get-Item -LiteralPath $outputBinary).Length -ne $binaryInfo.Length) {
        throw 'Copied native output does not match the built executable.'
    }
    $writtenManifest = Get-Content -LiteralPath $outputManifest -Raw | ConvertFrom-Json
    if ($writtenManifest.formatVersion -ne 1 -or $writtenManifest.version -ne $version -or
        $writtenManifest.binaryFilename -ne $binaryFilename -or $writtenManifest.sha256 -ne $binarySha256) {
        throw 'Written TorrServer-build.json does not match the executable.'
    }

    $workSucceeded = $true
    Write-Host "Built $outputBinary"
    Write-Host "SHA-256 $binarySha256"
    Write-Host "Full dependency Go suite: $($dependencyFullTest.Status)"
    Write-Host "Full server Go suite: $($serverFullTest.Status)"
    Write-Host "Manifest $outputManifest"
} finally {
    foreach ($name in $originalGoEnv.Keys) {
        [Environment]::SetEnvironmentVariable($name, $originalGoEnv[$name], 'Process')
    }
    if ($workSucceeded) {
        $resolvedWorkDirectory = [IO.Path]::GetFullPath($workDirectory)
        $resolvedTempRoot = [IO.Path]::GetFullPath($tempRoot).TrimEnd('\') + '\'
        if (-not $resolvedWorkDirectory.StartsWith($resolvedTempRoot, [StringComparison]::OrdinalIgnoreCase) -or
            -not (Split-Path -Leaf $resolvedWorkDirectory).StartsWith('auras-torrserver-matrix152-build-', [StringComparison]::Ordinal)) {
            throw "Refusing to clean unexpected build path '$resolvedWorkDirectory'."
        }
        Remove-Item -LiteralPath $resolvedWorkDirectory -Recurse -Force
    } else {
        Write-Warning "Build failed; temporary inputs retained at '$workDirectory'."
    }
}
