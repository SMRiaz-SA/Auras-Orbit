param(
    [Parameter(Mandatory = $true)][string] $PortableZip,
    [Parameter(Mandatory = $true)][string] $TestClasses,
    [Parameter(Mandatory = $true)][string] $EvidenceDirectory,
    [ValidateRange(1, 3600)][int] $TimeoutSeconds = 900
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zipPath = (Resolve-Path -LiteralPath $PortableZip).Path
$classesPath = (Resolve-Path -LiteralPath $TestClasses).Path
$classFolder = 'com/lagradost/cloudstream3/desktop/repo'
$entryClasses = @(Get-ChildItem -LiteralPath (Join-Path $classesPath $classFolder) -Filter 'AurasRepoPortableQualification*.class' -File)
if (-not ($entryClasses | Where-Object Name -eq 'AurasRepoPortableQualification.class')) {
    throw 'Compiled qualification entry point is missing. Compile desktop-app test classes first.'
}

$id = [Guid]::NewGuid().ToString('N')
$tempParent = [IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd([IO.Path]::DirectorySeparatorChar)
$work = [IO.Path]::GetFullPath((Join-Path $tempParent "auras-portable-qualification-$id"))
$evidence = [IO.Path]::GetFullPath((Join-Path $EvidenceDirectory "auras-portable-qualification-$id"))
if ($evidence.StartsWith($work + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Evidence must be outside the disposable work directory.'
}
[IO.Directory]::CreateDirectory($evidence) | Out-Null
[IO.Directory]::CreateDirectory($work) | Out-Null
$zipHash = (Get-FileHash -LiteralPath $zipPath -Algorithm SHA256).Hash
"ZIP SHA-256: $zipHash`nDisposable launcher configuration modified for qualification." |
    Set-Content -LiteralPath (Join-Path $evidence 'input.txt') -Encoding UTF8
$process = $null
$previousProfile = $env:AURAS_QUALIFICATION_PROFILE
try {
    $extract = Join-Path $work 'portable'
    [IO.Compression.ZipFile]::ExtractToDirectory($zipPath, $extract)
    $launchers = @(Get-ChildItem -LiteralPath $extract -Filter 'Auras-Orbit.exe' -File -Recurse)
    if ($launchers.Count -ne 1) { throw 'Expected exactly one packaged launcher.' }
    $launcher = $launchers[0].FullName
    $appDir = Join-Path $launchers[0].DirectoryName 'app'
    $cfg = Join-Path $appDir 'Auras-Orbit.cfg'
    if (-not (Test-Path -LiteralPath $cfg -PathType Leaf)) { throw 'Packaged launcher configuration is missing.' }
    $config = [IO.File]::ReadAllText($cfg)
    $mainLine = '(?m)^app\.mainclass=com\.lagradost\.cloudstream3\.desktop\.MainKt\r?$'
    if ([regex]::Matches($config, $mainLine).Count -ne 1) { throw 'Unexpected packaged main class.' }
    $config = [regex]::Replace($config, $mainLine, "app.mainclass=com.lagradost.cloudstream3.desktop.repo.AurasRepoPortableQualification`r`napp.classpath=`$APPDIR\qualification.jar")
    [IO.File]::WriteAllText($cfg, $config, [Text.UTF8Encoding]::new($false))

    $jar = [IO.Compression.ZipFile]::Open((Join-Path $appDir 'qualification.jar'), [IO.Compression.ZipArchiveMode]::Create)
    try {
        foreach ($class in $entryClasses) {
            [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($jar, $class.FullName, "$classFolder/$($class.Name)") | Out-Null
        }
    } finally { $jar.Dispose() }

    $profile = Join-Path $work 'profile'
    [IO.Directory]::CreateDirectory($profile) | Out-Null
    $env:AURAS_QUALIFICATION_PROFILE = $profile
    $process = Start-Process -FilePath $launcher -ArgumentList '--qualify-auras-repo' -WindowStyle Hidden -PassThru
    if (-not $process.WaitForExit($TimeoutSeconds * 1000)) {
        try { $process.Kill($true) } catch { $process.Kill() }
        $process.WaitForExit()
        throw 'Packaged qualification timed out.'
    }
    foreach ($name in @('qualification-result.txt', 'qualification-failure.txt')) {
        $source = Join-Path $profile $name
        if (Test-Path -LiteralPath $source -PathType Leaf) { Copy-Item -LiteralPath $source -Destination $evidence }
    }
    $result = Join-Path $evidence 'qualification-result.txt'
    if ($process.ExitCode -ne 0 -or -not (Test-Path -LiteralPath $result -PathType Leaf)) {
        throw "Qualification failed or produced no result (exit $($process.ExitCode))."
    }
    if (-not ([IO.File]::ReadAllText($result)).StartsWith("PASS`n")) { throw 'Invalid qualification result.' }
    "ZIP SHA-256: $zipHash`nLauncher exit: $($process.ExitCode)`nDisposable launcher configuration modified for qualification." |
        Set-Content -LiteralPath (Join-Path $evidence 'run.txt') -Encoding UTF8
    Write-Output "Qualification passed. Evidence: $evidence"
} catch {
    $_ | Out-String | Set-Content -LiteralPath (Join-Path $evidence 'runner-failure.txt') -Encoding UTF8
    if ($profile) {
        $failure = Join-Path $profile 'qualification-failure.txt'
        if (Test-Path -LiteralPath $failure -PathType Leaf) { Copy-Item -LiteralPath $failure -Destination $evidence -Force }
    }
    throw "Qualification failed. Evidence: $evidence. $($_.Exception.Message)"
} finally {
    $env:AURAS_QUALIFICATION_PROFILE = $previousProfile
    if ($null -eq $process -or $process.HasExited) {
        # Only remove the GUID-named directory created above, directly under the OS temp directory.
        if ((Split-Path -Parent $work) -eq $tempParent -and (Split-Path -Leaf $work) -eq "auras-portable-qualification-$id") {
            Remove-Item -LiteralPath $work -Recurse -Force
        }
    } else {
        Write-Warning "Qualification process remains active. Preserving $work"
    }
}
