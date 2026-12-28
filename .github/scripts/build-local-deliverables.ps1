param(
    [switch] $ForceArchives,
    [switch] $SourceArchiveOnly,
    [switch] $PortableArchiveOnly,
    [switch] $SkipPublishedReleaseCheck,
    [switch] $SkipTests,
    [switch] $Offline,
    [switch] $ContinueOnFullTestFailure,
    [string] $CandidateOutputDirectory
)

$ErrorActionPreference = 'Stop'

# Local delivery plan:
# 1. Snapshot the complete tracked and non-ignored working-tree source.
# 2. Run formatting and main-source compilation, run tests unless -SkipTests is set, and build the release portable distribution.
# 3. Compile and verify the versioned Windows installer.
# 4. Build the Android APK, create versioned archives, then verify all deliverables.
# 5. Write a current checksum manifest and print exact artifact paths, sizes, and SHA-256 hashes without publishing a release.
# -SourceArchiveOnly skips release checks, signing setup, builds, and tests; -PortableArchiveOnly rebuilds only the verified portable ZIP.
# -ForceArchives is required to replace an existing ZIP or installer in the selected output directory.
# -SkipPublishedReleaseCheck skips only the GitHub release comparison; local version checks still run.
# -SkipTests omits test tasks and test-source compilation while retaining formatting, main compilation, and packaging.
# -ContinueOnFullTestFailure explicitly permits the native TorrServer build to package after full Go suite failures;
# the native manifest, including the failures, is copied into the candidate output and checksum list.
# -Offline uses installed Gradle distributions and cached dependencies only. It requires local JDK 21, JDK 17, Android SDK,
# the existing Android release signer, pinned MPV files, a local w64devkit or Visual Studio C++ toolchain, Inno Setup 6, and Git. Use -SkipPublishedReleaseCheck
# with -Offline to keep the release-version gate local. The source ZIP inventory uses Git metadata but makes no network calls.

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path

$versionLine = Get-Content -LiteralPath (Join-Path $repoRoot 'android/gradle.properties') |
    Where-Object { $_ -match '^ORBIT_RELEASE_VERSION_NAME=' } |
    Select-Object -First 1
if ($null -eq $versionLine) { throw 'ORBIT_RELEASE_VERSION_NAME was not found in android/gradle.properties.' }
$version = ($versionLine -split '=', 2)[1].Trim()
if ($version -notmatch '^\d+(?:\.\d+){2,3}$') { throw "Invalid ORBIT_RELEASE_VERSION_NAME: $version" }
if ($PortableArchiveOnly -and ($SourceArchiveOnly -or $SkipPublishedReleaseCheck -or $SkipTests -or $Offline)) {
    throw '-PortableArchiveOnly cannot be combined with source-only, release-check, test, or offline switches.'
}
if ($ContinueOnFullTestFailure -and ($SourceArchiveOnly -or $PortableArchiveOnly)) {
    throw '-ContinueOnFullTestFailure only applies to a full local deliverables build.'
}

function Get-InstalledGradle([string] $ProjectDirectory) {
    $wrapperPropertiesPath = Join-Path $ProjectDirectory 'gradle/wrapper/gradle-wrapper.properties'
    if (-not (Test-Path -LiteralPath $wrapperPropertiesPath -PathType Leaf)) {
        throw "Gradle wrapper properties were not found: $wrapperPropertiesPath"
    }
    $distributionUrlLine = Get-Content -LiteralPath $wrapperPropertiesPath |
        Where-Object { $_ -match '^distributionUrl=' } |
        Select-Object -First 1
    if ($null -eq $distributionUrlLine -or $distributionUrlLine -notmatch 'gradle-([0-9]+(?:\.[0-9]+){1,2})-bin\.zip') {
        throw "Could not read the pinned Gradle distribution version from $wrapperPropertiesPath."
    }
    $gradleVersion = $Matches[1]
    $gradleUserHome = if (-not [string]::IsNullOrWhiteSpace($env:GRADLE_USER_HOME)) {
        $env:GRADLE_USER_HOME
    } elseif (-not [string]::IsNullOrWhiteSpace($env:USERPROFILE)) {
        Join-Path $env:USERPROFILE '.gradle'
    } else {
        throw 'GRADLE_USER_HOME or USERPROFILE is required to locate the installed Gradle distribution.'
    }
    $distributionCache = Join-Path $gradleUserHome "wrapper/dists/gradle-$gradleVersion-bin"
    $gradleExecutable = Get-ChildItem -LiteralPath $distributionCache -Filter 'gradle.bat' -File -Recurse -ErrorAction SilentlyContinue |
        Where-Object { $_.FullName -match "\\gradle-$([regex]::Escape($gradleVersion))\\bin\\gradle\.bat$" } |
        Select-Object -First 1
    if ($null -eq $gradleExecutable) {
        throw "Offline mode requires the installed Gradle $gradleVersion distribution under '$distributionCache'; no wrapper download was attempted."
    }
    return $gradleExecutable.FullName
}

function Assert-InstallerVersion([string] $InstallerPath, [string] $ExpectedVersion) {
    if (-not (Test-Path -LiteralPath $InstallerPath -PathType Leaf)) {
        throw "Installer is missing from the selected output directory: $InstallerPath"
    }
    $versionInfo = (Get-Item -LiteralPath $InstallerPath).VersionInfo
    $expectedMatch = [regex]::Match($ExpectedVersion, '\d+(?:\.\d+){2,3}')
    if (-not $expectedMatch.Success) { throw "Invalid expected installer version: $ExpectedVersion" }
    $expectedNormalized = (($expectedMatch.Value -split '\.') | ForEach-Object { [int]$_ }) -join '.'
    $matchesExpected = @($versionInfo.ProductVersion, $versionInfo.FileVersion) |
        Where-Object { -not [string]::IsNullOrWhiteSpace([string] $_) } |
        ForEach-Object {
            $reportedMatch = [regex]::Match([string] $_, '\d+(?:\.\d+){2,3}')
            if ($reportedMatch.Success) {
                (($reportedMatch.Value -split '\.') | ForEach-Object { [int]$_ }) -join '.'
            }
        } |
        Where-Object { $_ -eq $expectedNormalized }
    if ($matchesExpected.Count -eq 0) {
        throw "Installer version metadata does not match $ExpectedVersion. Product='$($versionInfo.ProductVersion)' File='$($versionInfo.FileVersion)'"
    }
}

function Get-LocalMsvcVcVars64 {
    $vswhere = 'C:\Program Files (x86)\Microsoft Visual Studio\Installer\vswhere.exe'
    if (-not (Test-Path -LiteralPath $vswhere -PathType Leaf)) { return $null }
    $installationPath = & $vswhere -latest -products '*' -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
    if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace([string] $installationPath)) { return $null }
    $vcVars = Join-Path ([string] $installationPath) 'VC/Auxiliary/Build/vcvars64.bat'
    if (Test-Path -LiteralPath $vcVars -PathType Leaf) { return $vcVars }
    return $null
}

if ($Offline -and -not $SourceArchiveOnly -and -not $PortableArchiveOnly) {
    if (-not $SkipPublishedReleaseCheck) {
        throw 'Offline mode also requires -SkipPublishedReleaseCheck because the published-release comparison calls GitHub.'
    }
    $desktopGradle = Get-InstalledGradle -ProjectDirectory $repoRoot
    $androidGradle = Get-InstalledGradle -ProjectDirectory (Join-Path $repoRoot 'android')
    $nativeCompiler = Join-Path $repoRoot 'build/native-toolchain/w64devkit/bin/g++.exe'
    $offlineNativeCompilerMode = if (Test-Path -LiteralPath $nativeCompiler -PathType Leaf) {
        'mingw'
    } elseif (Get-LocalMsvcVcVars64) {
        'msvc'
    } else {
        throw "Offline mode requires local w64devkit g++ or Visual Studio C++ build tools; no toolchain download was attempted."
    }
}

if (-not $SourceArchiveOnly -and -not $PortableArchiveOnly) {
    & (Join-Path $PSScriptRoot 'verify-android-release-version.ps1') `
        -ExpectedVersion $version `
        -Repository 'SMRiaz-SA/Auras-Orbit' `
        -SkipPublishedReleaseCheck:$SkipPublishedReleaseCheck
}

if (-not $SourceArchiveOnly -and -not $PortableArchiveOnly) {
    $androidProject = Join-Path $repoRoot 'android'
    $localSigningPropertiesPath = Join-Path $repoRoot 'android-reference/app/build/test-signing/local-signing.properties'
    $localSigningProperties = @{}
    if (Test-Path -LiteralPath $localSigningPropertiesPath -PathType Leaf) {
        foreach ($propertyLine in Get-Content -LiteralPath $localSigningPropertiesPath) {
            if ($propertyLine -match '^\s*([^#!][^=]*)\s*=\s*(.*?)\s*$') {
                $localSigningProperties[$matches[1].Trim()] = $matches[2].Trim()
            }
        }
    }

    $releaseSigningNames = @(
        'AURAS_RELEASE_STORE_FILE',
        'AURAS_RELEASE_STORE_PASSWORD',
        'AURAS_RELEASE_KEY_ALIAS',
        'AURAS_RELEASE_KEY_PASSWORD'
    )
    $providedReleaseSigning = @{}
    foreach ($variableName in $releaseSigningNames) {
        $providedReleaseSigning[$variableName] = [Environment]::GetEnvironmentVariable($variableName, 'Process')
    }
    $storeFileFromEnvironment = [string] $providedReleaseSigning.AURAS_RELEASE_STORE_FILE
    if ([string]::IsNullOrWhiteSpace($storeFileFromEnvironment)) {
        $storeFileFromProperties = [string] $localSigningProperties.storeFile
        if (-not [string]::IsNullOrWhiteSpace($storeFileFromProperties)) {
            if ([System.IO.Path]::IsPathRooted($storeFileFromProperties)) {
                $providedReleaseSigning.AURAS_RELEASE_STORE_FILE = $storeFileFromProperties
            } else {
                $providedReleaseSigning.AURAS_RELEASE_STORE_FILE = Join-Path (Split-Path -Parent $localSigningPropertiesPath) $storeFileFromProperties
            }
        }
    }
    foreach ($propertyName in @(
        @{ Environment = 'AURAS_RELEASE_STORE_PASSWORD'; Property = 'storePassword' },
        @{ Environment = 'AURAS_RELEASE_KEY_ALIAS'; Property = 'keyAlias' },
        @{ Environment = 'AURAS_RELEASE_KEY_PASSWORD'; Property = 'keyPassword' }
    )) {
        if ([string]::IsNullOrWhiteSpace([string] $providedReleaseSigning[$propertyName.Environment])) {
            $providedReleaseSigning[$propertyName.Environment] = [string] $localSigningProperties[$propertyName.Property]
        }
    }
    if (@($providedReleaseSigning.Values | Where-Object { [string]::IsNullOrWhiteSpace([string] $_) }).Count -gt 0) {
        throw 'The signed Android release needs the existing local-signing.properties file or all four AURAS_RELEASE_* environment variables.'
    }
    $localKeystorePath = [string] $providedReleaseSigning.AURAS_RELEASE_STORE_FILE
    if (-not [System.IO.Path]::IsPathRooted($localKeystorePath)) {
        $localKeystorePath = Join-Path $repoRoot $localKeystorePath
    }
    if (-not (Test-Path -LiteralPath $localKeystorePath -PathType Leaf)) {
        throw 'AURAS_RELEASE_STORE_FILE does not point to an existing Android release keystore.'
    }
    $localReleaseSigning = @{
        AURAS_RELEASE_STORE_FILE = (Resolve-Path -LiteralPath $localKeystorePath).Path
        AURAS_RELEASE_STORE_PASSWORD = [string] $providedReleaseSigning.AURAS_RELEASE_STORE_PASSWORD
        AURAS_RELEASE_KEY_ALIAS = [string] $providedReleaseSigning.AURAS_RELEASE_KEY_ALIAS
        AURAS_RELEASE_KEY_PASSWORD = [string] $providedReleaseSigning.AURAS_RELEASE_KEY_PASSWORD
    }

    $androidSdkCandidates = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT)
    if ($env:LOCALAPPDATA) {
        $androidSdkCandidates += Join-Path $env:LOCALAPPDATA 'Android/Sdk'
    }
    $androidSdk = $androidSdkCandidates |
        Where-Object { -not [string]::IsNullOrWhiteSpace($_) -and (Test-Path -LiteralPath $_ -PathType Container) } |
        Select-Object -First 1
    if ($null -eq $androidSdk) { throw 'Android SDK was not found. Set ANDROID_HOME or ANDROID_SDK_ROOT.' }
    $androidSdk = (Resolve-Path -LiteralPath $androidSdk).Path
    $env:ANDROID_HOME = $androidSdk
    $env:ANDROID_SDK_ROOT = $androidSdk

    $androidJavaCandidates = @($env:JAVA_HOME_17_X64, (Join-Path $repoRoot 'build/tools/temurin-17'))
    if (Test-Path -LiteralPath 'C:\Program Files\Eclipse Adoptium') {
        $androidJavaCandidates += Get-ChildItem -LiteralPath 'C:\Program Files\Eclipse Adoptium' -Directory -Filter 'jdk-17*' | Select-Object -ExpandProperty FullName
    }
    if ($env:LOCALAPPDATA) {
        $userTemurin = Join-Path $env:LOCALAPPDATA 'Programs/Eclipse Adoptium'
        if (Test-Path -LiteralPath $userTemurin) {
            $androidJavaCandidates += Get-ChildItem -LiteralPath $userTemurin -Directory -Filter 'jdk-17*' | Select-Object -ExpandProperty FullName
        }
    }
    $androidJavaHome = $androidJavaCandidates |
        Where-Object {
            -not [string]::IsNullOrWhiteSpace($_) -and
                (Test-Path -LiteralPath (Join-Path $_ 'bin/java.exe') -PathType Leaf) -and
                (Get-Content -Raw -LiteralPath (Join-Path $_ 'release')) -match 'JAVA_VERSION="17\.'
        } |
        Select-Object -First 1
    if ($null -eq $androidJavaHome) { throw 'Android APK builds require a JDK 17 installation. Set JAVA_HOME_17_X64.' }
}

$distribution = Join-Path $repoRoot 'desktop-app/build/compose/binaries/main/app/Auras-Orbit'
$defaultOutputDirectory = Join-Path $repoRoot 'desktop-app/build/outputs'
if ([string]::IsNullOrWhiteSpace($CandidateOutputDirectory)) {
    $outputDirectory = $defaultOutputDirectory
} else {
    $candidatePath = if ([System.IO.Path]::IsPathRooted($CandidateOutputDirectory)) {
        $CandidateOutputDirectory
    } else {
        Join-Path $repoRoot $CandidateOutputDirectory
    }
    $outputDirectory = [System.IO.Path]::GetFullPath($candidatePath)
    $defaultOutputPath = [System.IO.Path]::GetFullPath($defaultOutputDirectory)
    if ($outputDirectory.TrimEnd('\') -eq $defaultOutputPath.TrimEnd('\')) {
        throw '-CandidateOutputDirectory must name a new candidate folder, not the existing desktop-app/build/outputs directory.'
    }
    if (Test-Path -LiteralPath $outputDirectory) {
        if (-not (Test-Path -LiteralPath $outputDirectory -PathType Container)) {
            throw "Candidate output path already exists as a file: $outputDirectory"
        }
        if (@(Get-ChildItem -LiteralPath $outputDirectory -Force).Count -ne 0) {
            throw "Candidate output directory must be empty so no existing deliverables can be overwritten: $outputDirectory"
        }
    }
}
$portableZip = Join-Path $outputDirectory "Auras-Orbit-Portable-$version.zip"
$sourceZip = Join-Path $outputDirectory "Auras-Orbit-Source-$version.zip"
$androidApk = Join-Path $outputDirectory 'Auras-Orbit.apk'
$versionedAndroidApk = Join-Path $outputDirectory "$version.apk"
New-Item -ItemType Directory -Path $outputDirectory -Force | Out-Null

$bcCatalog = [IO.File]::ReadAllText((Join-Path $repoRoot 'gradle/libs.versions.toml'))
$bcVersions = [regex]::Matches($bcCatalog, '(?m)^[ \t]*bouncycastle[ \t]*=[ \t]*"([^"]+)"')
if ($bcVersions.Count -ne 1) { throw 'Expected one Bouncy Castle version in the Gradle catalog.' }
$script:portableBcVersion = $bcVersions[0].Groups[1].Value
$portableRequiredEntries = @(
    'Auras-Orbit/Auras-Orbit.exe',
    'Auras-Orbit/legal/AURAS-ORBIT-LICENSE.txt',
    'Auras-Orbit/legal/AURAS-ORBIT-NOTICE.txt',
    'Auras-Orbit/legal/THIRD-PARTY-NOTICES.txt',
    'Auras-Orbit/legal/CLOUDSTREAM-UPSTREAM-LICENSE.txt',
    'Auras-Orbit/legal/WEBVIEW2-SDK-LICENSE.txt',
    'Auras-Orbit/legal/WEBVIEW2-SDK-NOTICE.txt',
    'Auras-Orbit/legal/MPV-LICENSE.GPL.txt',
    'Auras-Orbit/legal/MPV-PROVENANCE.txt'
)

Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

if (-not ('AurasOrbitPortableZipCrc32' -as [type])) {
    Add-Type -TypeDefinition @'
using System;
using System.IO;

public static class AurasOrbitPortableZipCrc32 {
    private static readonly uint[] Table = BuildTable();

    private static uint[] BuildTable() {
        var table = new uint[256];
        for (uint i = 0; i < table.Length; i++) {
            uint value = i;
            for (int bit = 0; bit < 8; bit++) {
                value = (value & 1) == 1 ? 0xedb88320U ^ (value >> 1) : value >> 1;
            }
            table[i] = value;
        }
        return table;
    }

    public static uint Compute(Stream stream, out long byteCount) {
        uint crc = 0xffffffffU;
        byteCount = 0;
        byte[] buffer = new byte[81920];
        int read;
        while ((read = stream.Read(buffer, 0, buffer.Length)) != 0) {
            byteCount += read;
            for (int i = 0; i < read; i++) {
                crc = Table[(int)((crc ^ buffer[i]) & 0xff)] ^ (crc >> 8);
            }
        }
        return ~crc;
    }
}
'@
}

function Assert-ZipIntegrity([string] $ArchivePath) {
    # Windows PowerShell uses .NET Framework, where ZipArchiveEntry.Crc32 is not public.
    # Retain full CRC verification through the installed 7-Zip integrity tester.
    if ($null -eq [System.IO.Compression.ZipArchiveEntry].GetProperty('Crc32')) {
        $sevenZip = Get-Command 7z.exe -ErrorAction SilentlyContinue
        $sevenZipPath = if ($sevenZip) { $sevenZip.Source } else { Join-Path $env:ProgramFiles '7-Zip/7z.exe' }
        if (-not (Test-Path -LiteralPath $sevenZipPath -PathType Leaf)) {
            throw 'ZIP CRC verification requires 7-Zip on Windows PowerShell.'
        }
        & $sevenZipPath t -tzip -bso0 -bsp0 $ArchivePath
        if ($LASTEXITCODE -ne 0) { throw "ZIP CRC verification failed with exit code $LASTEXITCODE." }
        return
    }
    $archive = [System.IO.Compression.ZipFile]::OpenRead($ArchivePath)
    try {
        foreach ($entry in $archive.Entries) {
            $stream = $entry.Open()
            [long] $actualLength = 0
            try {
                try {
                    $actualCrc32 = [AurasOrbitPortableZipCrc32]::Compute($stream, [ref] $actualLength)
                } catch {
                    throw "ZIP entry '$($entry.FullName)' failed CRC validation: $($_.Exception.Message)"
                }
            } finally {
                $stream.Dispose()
            }
            if ($actualLength -ne $entry.Length) {
                throw "ZIP entry '$($entry.FullName)' has $actualLength extracted bytes; central directory reports $($entry.Length)."
            }
            if ($actualCrc32 -ne $entry.Crc32) {
                throw ("ZIP entry '{0}' has CRC-32 {1:X8}; central directory reports {2:X8}." -f
                    $entry.FullName, $actualCrc32, $entry.Crc32)
            }
        }
    } finally {
        $archive.Dispose()
    }
}

function Assert-PortableArchive([string] $ArchivePath, [string] $DistributionDirectory) {
    $archive = [System.IO.Compression.ZipFile]::OpenRead($ArchivePath)
    try {
        $entryNames = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)
        $entries = @($archive.Entries | ForEach-Object { $_.FullName })
        foreach ($entryName in $entries) {
            if (-not $entryNames.Add($entryName)) { throw "Portable ZIP contains duplicate entry '$entryName'." }
            if ($entryName -cne 'Auras-Orbit/' -and -not $entryName.StartsWith('Auras-Orbit/', [System.StringComparison]::Ordinal)) {
                throw "Portable ZIP entry is outside the Auras-Orbit root: '$entryName'."
            }
        }
        if ($entries -notcontains 'Auras-Orbit/') { throw 'Portable ZIP is missing its Auras-Orbit/ root directory.' }
        $portableMarker = $archive.GetEntry('Auras-Orbit/portable.txt')
        if ($null -eq $portableMarker -or $portableMarker.Length -ne 0) { throw 'Portable ZIP must contain an empty portable.txt marker.' }
        if ($entries -contains 'META-INF/MANIFEST.MF') { throw 'Portable ZIP contains an injected root JAR manifest.' }
        $bcEntries = @($entries | Where-Object { $_ -match '^Auras-Orbit/app/bcprov-jdk18on-[^/]+\.jar$' })
        $bcPattern = '^Auras-Orbit/app/bcprov-jdk18on-' + [regex]::Escape($script:portableBcVersion) + '(?:-[0-9a-fA-F]{32})?\.jar$'
        if ($bcEntries.Count -ne 1 -or $bcEntries[0] -notmatch $bcPattern) {
            throw "Portable ZIP must contain exactly one Bouncy Castle provider matching version $script:portableBcVersion."
        }
        foreach ($requiredEntry in $script:portableRequiredEntries) {
            if ($entries -notcontains $requiredEntry) { throw "Portable ZIP is missing $requiredEntry" }
        }

        $expectedEntries = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)
        $expectedEntries.Add('Auras-Orbit/') | Out-Null
        $distributionRoot = [System.IO.Path]::GetFullPath($DistributionDirectory).TrimEnd('\', '/') + [System.IO.Path]::DirectorySeparatorChar
        foreach ($item in Get-ChildItem -LiteralPath $DistributionDirectory -Force -Recurse) {
            $relativePath = $item.FullName.Substring($distributionRoot.Length).Replace('\', '/')
            $expectedEntry = 'Auras-Orbit/' + $relativePath
            if ($item.PSIsContainer) { $expectedEntry += '/' }
            if (-not $expectedEntries.Add($expectedEntry)) { throw "Portable distribution contains duplicate path '$expectedEntry'." }
        }
        $expectedEntries.Add('Auras-Orbit/portable.txt') | Out-Null
        foreach ($expectedEntry in $expectedEntries) {
            if (-not $entryNames.Contains($expectedEntry)) { throw "Portable ZIP is missing distribution entry '$expectedEntry'." }
        }
        foreach ($entryName in $entryNames) {
            if (-not $expectedEntries.Contains($entryName)) { throw "Portable ZIP has an unexpected entry '$entryName'." }
        }
    } finally {
        $archive.Dispose()
    }
}

function Get-JarExecutable {
    if (-not [string]::IsNullOrWhiteSpace($env:JAVA_HOME)) {
        $javaHomeJar = Join-Path $env:JAVA_HOME 'bin/jar.exe'
        if (Test-Path -LiteralPath $javaHomeJar -PathType Leaf) { return $javaHomeJar }
    }
    $jarCommand = Get-Command jar.exe -ErrorAction SilentlyContinue
    if ($null -ne $jarCommand -and -not [string]::IsNullOrWhiteSpace($jarCommand.Source)) {
        return $jarCommand.Source
    }
    throw 'A JDK jar.exe executable is required to create the portable ZIP.'
}

function New-PortableDistributionArchive([string] $DistributionDirectory, [string] $ArchivePath) {
    if (-not (Test-Path -LiteralPath $DistributionDirectory -PathType Container)) {
        throw "Portable distribution directory was not found: $DistributionDirectory"
    }
    $directoryName = Split-Path -Leaf $DistributionDirectory
    if ($directoryName -cne 'Auras-Orbit') { throw "Expected the portable distribution root to be Auras-Orbit; found '$directoryName'." }

    $archiveDirectory = Split-Path -Parent $ArchivePath
    $archiveToken = [guid]::NewGuid().ToString('N')
    $archiveFileName = [System.IO.Path]::GetFileName($ArchivePath)
    $temporaryArchive = Join-Path $archiveDirectory ('.' + $archiveFileName + '.' + $archiveToken + '.tmp')
    $replacementBackup = Join-Path $archiveDirectory ('.' + $archiveFileName + '.' + $archiveToken + '.bak')
    $replacementCompleted = $false
    $jarExecutable = Get-JarExecutable
    try {
        & $jarExecutable --create --file $temporaryArchive --no-manifest -C (Split-Path -Parent $DistributionDirectory) $directoryName
        if ($LASTEXITCODE -ne 0) { throw "JDK jar failed to create the portable ZIP (exit code $LASTEXITCODE)." }

        $markerArchive = [System.IO.Compression.ZipFile]::Open($temporaryArchive, [System.IO.Compression.ZipArchiveMode]::Update)
        try {
            if ($null -eq $markerArchive.GetEntry('Auras-Orbit/portable.txt')) {
                $markerArchive.CreateEntry('Auras-Orbit/portable.txt') | Out-Null
            }
        } finally {
            $markerArchive.Dispose()
        }
        Assert-PortableArchive -ArchivePath $temporaryArchive -DistributionDirectory $DistributionDirectory
        Assert-ZipIntegrity $temporaryArchive
        if ([System.IO.File]::Exists($ArchivePath)) {
            [System.IO.File]::Replace($temporaryArchive, $ArchivePath, $replacementBackup)
        } else {
            [System.IO.File]::Move($temporaryArchive, $ArchivePath)
        }
        $replacementCompleted = $true
    } finally {
        if (Test-Path -LiteralPath $temporaryArchive -PathType Leaf) {
            Remove-Item -LiteralPath $temporaryArchive -Force
        }
        if ($replacementCompleted -and (Test-Path -LiteralPath $replacementBackup -PathType Leaf)) {
            try {
                Remove-Item -LiteralPath $replacementBackup -Force -ErrorAction Stop
            } catch {
                Write-Warning "The validated portable ZIP replaced the prior archive, but its temporary replacement backup remains at '$replacementBackup': $($_.Exception.Message)"
            }
        }
    }
}

$archiveTargets = if ($SourceArchiveOnly) {
    @($sourceZip)
} elseif ($PortableArchiveOnly) {
    @($portableZip)
} else {
    @($portableZip, $sourceZip)
}
foreach ($archive in $archiveTargets) {
    if ((Test-Path -LiteralPath $archive -PathType Leaf) -and -not $ForceArchives) {
        throw "Output already exists; move it aside or rerun with -ForceArchives: $archive"
    }
}

if ($PortableArchiveOnly) {
    & (Join-Path $PSScriptRoot 'verify-distribution.ps1') -ExpectedVersion $version
    New-PortableDistributionArchive -DistributionDirectory $distribution -ArchivePath $portableZip
    $portableFile = Get-Item -LiteralPath $portableZip
    $portableHash = (Get-FileHash -LiteralPath $portableZip -Algorithm SHA256).Hash
    Write-Host ("Portable archive: {0} | {1:N0} bytes | SHA-256 {2}" -f $portableFile.FullName, $portableFile.Length, $portableHash)
    return
}

$sourceItems = [System.Collections.Generic.List[object]]::new()
$seenSourcePaths = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)
# Keep the source bundle focused; omit archived project material, local evidence, and generated artifacts.
$excludedPath = '(^|/)(\.git|\.gradle|\.kotlin|build|build-local-\d+(?:\.\d+){2,3}|out|dist|node_modules|\.idea|AurasOrbitData|shared_prefs|Independence|artifacts)(/|$)'
$excludedLocalEvidence = '(^|/)(Independence|artifacts)(/|$)'
# These two top-level paths are local decompiler residue, not source inputs.
$excludedTopLevelResidue = '^(?:app-debug|-)(?:/|$)'
$excludedSecret = '(^|/)(\.env(?:\..*)?|local\.properties|keystore\.properties|settings\.json|auth_tokens(?:\..*)?|tracker_credentials(?:\..*)?|[^/]*\.(?:db|sqlite|sqlite3)(?:-shm|-wal)?|[^/]*\.(?:jks|keystore|p12|pfx|pem|key))$'
$excludedLocalOnlyMarkdown = '(^|/)(?:(?:[^/]*(?:PLAN|DESIGN|EXECUTION|DIRECTION|INTEGRATIONS)[^/]*)|RESEARCH_CHECKLIST|PLUGIN_INLINE_BROWSER|[^/]*LOCAL_NOTE[^/]*)\.md$'
$excludedStatusReport = '(^|/)(?:PROJECT_STATUS_REPORT_\d{4}-\d{2}-\d{2}|[^/]*-LOCAL-STATUS)\.md$'

function Add-SourceFile([string] $BaseDirectory, [string] $RelativePath, [string] $ArchivePrefix) {
    $normalizedRelativePath = $RelativePath.Replace('\', '/')
    $isBundledWebView2Sdk = $normalizedRelativePath.StartsWith(
        'desktop-app/src/main/cpp/webview2/build/',
        [System.StringComparison]::OrdinalIgnoreCase
    )
    # This checked-in .p12 is a synthetic Jellyfin instrumentation fixture, not release signing material.
    $isJellyfinInstrumentationFixtureKeystore = $normalizedRelativePath -eq
        'android/app/src/androidTest/assets/jellyfin-fixture-keystore.p12'
    if (($normalizedRelativePath -match $script:excludedPath -and -not $isBundledWebView2Sdk) -or
        ($normalizedRelativePath -match $script:excludedSecret -and -not $isJellyfinInstrumentationFixtureKeystore) -or
        $normalizedRelativePath -match $script:excludedLocalOnlyMarkdown -or
        $normalizedRelativePath -match $script:excludedStatusReport -or
        $normalizedRelativePath -match $script:excludedTopLevelResidue) {
        return
    }

    $fullPath = [System.IO.Path]::GetFullPath((Join-Path $BaseDirectory $RelativePath))
    if (-not (Test-Path -LiteralPath $fullPath -PathType Leaf)) { return }
    $repoRootWithSeparator = $script:repoRoot.TrimEnd('\') + '\'
    if (-not $fullPath.StartsWith($repoRootWithSeparator, [System.StringComparison]::OrdinalIgnoreCase)) {
        throw "Source path escaped the repository root: $fullPath"
    }

    $archivePath = "$ArchivePrefix$normalizedRelativePath"
    if ($script:seenSourcePaths.Add($archivePath)) {
        $script:sourceItems.Add([pscustomobject]@{ FullPath = $fullPath; ArchivePath = $archivePath })
    }
}

$rootSourcePaths = @(& git -C $repoRoot ls-files --cached --others --exclude-standard)
if ($LASTEXITCODE -ne 0) { throw 'Could not enumerate working-tree source files.' }
foreach ($relativePath in $rootSourcePaths) {
    Add-SourceFile -BaseDirectory $repoRoot -RelativePath $relativePath -ArchivePrefix "Auras-Orbit-Source-$version/"
}

if ($sourceItems.Count -eq 0) { throw 'The source package file list is empty.' }
$requiredPackageSources = @(
    "Auras-Orbit-Source-$version/gradle.properties",
    "Auras-Orbit-Source-$version/gradlew.bat",
    "Auras-Orbit-Source-$version/desktop-app/build.gradle.kts",
    "Auras-Orbit-Source-$version/desktop-app/src/main/cpp/webview2/build/native/include/WebView2.h",
    "Auras-Orbit-Source-$version/desktop-app/src/main/cpp/webview2/build/native/x64/WebView2Loader.dll",
    "Auras-Orbit-Source-$version/desktop-app/src/main/kotlin/com/lagradost/cloudstream3/desktop/ui/screens/home/HomeDiscovery.kt",
    "Auras-Orbit-Source-$version/.github/scripts/build-local-deliverables.ps1",
    "Auras-Orbit-Source-$version/.github/scripts/verify-android-apk.ps1",
    "Auras-Orbit-Source-$version/.github/scripts/verify-android-release-version.ps1",
    "Auras-Orbit-Source-$version/android-reference/app/build.gradle.kts",
    "Auras-Orbit-Source-$version/android-reference/library/build.gradle.kts",
    "Auras-Orbit-Source-$version/android-reference/library/src/commonMain/kotlin/com/lagradost/cloudstream3/MainAPI.kt",
    "Auras-Orbit-Source-$version/android/README.md",
    "Auras-Orbit-Source-$version/android/THIRD-PARTY-NOTICES.md",
    "Auras-Orbit-Source-$version/android/gradlew.bat",
    "Auras-Orbit-Source-$version/android/gradle/wrapper/gradle-wrapper.jar",
    "Auras-Orbit-Source-$version/android/settings.gradle.kts",
    "Auras-Orbit-Source-$version/android/gradle.properties",
    "Auras-Orbit-Source-$version/android/app/build.gradle.kts",
    "Auras-Orbit-Source-$version/android/app/libs/torrentserver-orbit-loopback.aar",
    "Auras-Orbit-Source-$version/android/app/src/androidTest/assets/jellyfin-fixture-keystore.p12"
)
foreach ($requiredSource in $requiredPackageSources) {
    if (-not ($sourceItems.ArchivePath -contains $requiredSource)) {
        throw "Required source file is absent from the source package plan: $requiredSource"
    }
}

# Copy public Markdown verbatim. Private workspace records are excluded before packaging.
function Get-SourceArchiveText([object] $SourceItem) {
    return [System.IO.File]::ReadAllText($SourceItem.FullPath)
}

function Add-SourceArchiveItem([object] $Archive, [object] $SourceItem) {
    $relativePath = $SourceItem.FullPath.Substring($script:repoRoot.TrimEnd('\').Length + 1).Replace('\', '/')
    if ($relativePath -notmatch '\.md$') {
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
            $Archive,
            $SourceItem.FullPath,
            $SourceItem.ArchivePath,
            [System.IO.Compression.CompressionLevel]::Optimal
        ) | Out-Null
        return
    }

    $content = Get-SourceArchiveText -SourceItem $SourceItem
    $entry = $Archive.CreateEntry($SourceItem.ArchivePath, [System.IO.Compression.CompressionLevel]::Optimal)
    $entry.LastWriteTime = (Get-Item -LiteralPath $SourceItem.FullPath).LastWriteTime
    $entryStream = $entry.Open()
    $writer = [System.IO.StreamWriter]::new($entryStream, [System.Text.UTF8Encoding]::new($false))
    try { $writer.Write($content) } finally { $writer.Dispose() }
}

if ($SourceArchiveOnly) {
    if (Test-Path -LiteralPath $sourceZip -PathType Leaf) {
        if (-not $ForceArchives) {
            throw "Source ZIP already exists; rerun with -ForceArchives to replace it: $sourceZip"
        }
        Remove-Item -LiteralPath $sourceZip -Force
    }

    Add-Type -AssemblyName System.IO.Compression
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $sourceArchive = [System.IO.Compression.ZipFile]::Open(
        $sourceZip,
        [System.IO.Compression.ZipArchiveMode]::Create
    )
    try {
        foreach ($sourceItem in ($sourceItems | Sort-Object ArchivePath)) {
            Add-SourceArchiveItem -Archive $sourceArchive -SourceItem $sourceItem
        }
    } finally {
        $sourceArchive.Dispose()
    }

    $sourceArchiveCheck = [System.IO.Compression.ZipFile]::OpenRead($sourceZip)
    try {
        $sourceEntries = @($sourceArchiveCheck.Entries | ForEach-Object { $_.FullName })
        foreach ($requiredSource in $requiredPackageSources) {
            if ($sourceEntries -notcontains $requiredSource) { throw "Source ZIP is missing $requiredSource" }
        }
        $forbiddenEntries = @($sourceEntries | Where-Object {
            $_ -match $script:excludedLocalEvidence -or $_ -match $script:excludedStatusReport
        })
        $privateMarkdown = @($sourceEntries | Where-Object {
            $_ -match $script:excludedLocalOnlyMarkdown
        })
        if ($forbiddenEntries.Count -gt 0 -or $privateMarkdown.Count -gt 0) {
            $excludedEntries = @($forbiddenEntries + $privateMarkdown)
            throw "Source ZIP includes local project/evidence files: $($excludedEntries -join ', ')"
        }
        foreach ($entry in $sourceArchiveCheck.Entries) {
            $stream = $entry.Open()
            try { $stream.CopyTo([System.IO.Stream]::Null) }
            finally { $stream.Dispose() }
        }
    } finally {
        $sourceArchiveCheck.Dispose()
    }

    $sourceZipFile = Get-Item -LiteralPath $sourceZip
    $sourceZipHash = (Get-FileHash -LiteralPath $sourceZip -Algorithm SHA256).Hash
    Write-Host ("Source archive: {0} | {1:N0} bytes | SHA-256 {2}" -f $sourceZipFile.FullName, $sourceZipFile.Length, $sourceZipHash)
    Write-Host ("Source package files: {0}" -f $sourceItems.Count)
    return
}

$mpvDll = Join-Path $repoRoot 'desktop-app/appResources/windows/mpv/libmpv-2.dll'
$mpvHashExpected = '0CDEA144D82472C0FA7B74E6184D30CBEA123D2BCAD9F4F8DEC9BDED4FCCB62A'
$mpvLicense = Join-Path $repoRoot 'desktop-app/appResources/legal/mpv-LICENSE.GPL.txt'
$mpvProvenance = Join-Path $repoRoot 'desktop-app/appResources/legal/MPV-PROVENANCE.txt'
$mpvReady = (Test-Path -LiteralPath $mpvDll -PathType Leaf) -and
    (Test-Path -LiteralPath $mpvLicense -PathType Leaf) -and
    (Test-Path -LiteralPath $mpvProvenance -PathType Leaf)
$mpvHashMatches = $mpvReady -and (Get-FileHash -LiteralPath $mpvDll -Algorithm SHA256).Hash -eq $mpvHashExpected
if (-not $mpvReady -or -not $mpvHashMatches) {
    if ($Offline) {
        throw 'Offline mode requires the existing pinned MPV DLL, license, and provenance files; no MPV/GitHub download was attempted.'
    }
    & (Join-Path $PSScriptRoot 'fetch-mpv.ps1')
    if ($LASTEXITCODE -ne 0) { throw 'Pinned MPV runtime retrieval/verification failed.' }
}

$nativeTorrServerBuildScript = Join-Path $repoRoot 'desktop-app/src/main/native/torrserver/Build-Windows.ps1'
if (-not (Test-Path -LiteralPath $nativeTorrServerBuildScript -PathType Leaf)) {
    throw "Pinned Windows TorrServer build script is missing: $nativeTorrServerBuildScript"
}
$nativePowerShell = Get-Command pwsh -ErrorAction SilentlyContinue
if ($null -eq $nativePowerShell) {
    throw 'The pinned Windows TorrServer build requires PowerShell 7 (pwsh).'
}
$nativeTorrServerArguments = [System.Collections.Generic.List[string]]::new()
$nativeTorrServerArguments.Add('-NoProfile')
$nativeTorrServerArguments.Add('-File')
$nativeTorrServerArguments.Add($nativeTorrServerBuildScript)
if ($Offline) { $nativeTorrServerArguments.Add('-Offline') }
if ($ContinueOnFullTestFailure) { $nativeTorrServerArguments.Add('-ContinueOnFullTestFailure') }
& $nativePowerShell.Source @nativeTorrServerArguments
if ($LASTEXITCODE -ne 0) { throw "Pinned Windows TorrServer build failed with exit code $LASTEXITCODE." }

$nativeTorrServerOutput = Join-Path $repoRoot 'desktop-app/build/native/torrserver'
$nativeTorrServerExecutable = Join-Path $nativeTorrServerOutput 'TorrServer-windows-amd64.exe'
$nativeTorrServerManifestPath = Join-Path $nativeTorrServerOutput 'TorrServer-build.json'
if (-not (Test-Path -LiteralPath $nativeTorrServerExecutable -PathType Leaf) -or
    -not (Test-Path -LiteralPath $nativeTorrServerManifestPath -PathType Leaf)) {
    throw 'Pinned Windows TorrServer build did not produce both the executable and build manifest.'
}
$nativeTorrServerManifest = Get-Content -Raw -LiteralPath $nativeTorrServerManifestPath | ConvertFrom-Json
if ($nativeTorrServerManifest.formatVersion -ne 1 -or
    $nativeTorrServerManifest.version -ne 'MatriX.152' -or
    $nativeTorrServerManifest.binaryFilename -ne 'TorrServer-windows-amd64.exe' -or
    $nativeTorrServerManifest.sourceCommit -ne 'cfefc6c99699471d96d781fe3a3e30f300fc56a5' -or
    $nativeTorrServerManifest.dependencyCommit -ne '0da80895fafaa007c8814c3d54382cd32b7922ab' -or
    [string]::IsNullOrWhiteSpace([string] $nativeTorrServerManifest.buildId)) {
    throw 'Pinned Windows TorrServer build manifest has an unsupported version or incomplete provenance.'
}
$nativeFullTestFailures = @($nativeTorrServerManifest.fullNativeTestFailures)
if ($nativeTorrServerManifest.dependencyFullTestStatus -notin @('passed', 'failed') -or
    $nativeTorrServerManifest.serverFullTestStatus -notin @('passed', 'failed') -or
    $nativeTorrServerManifest.dependencyFullTestExitCode -isnot [valuetype] -or
    $nativeTorrServerManifest.serverFullTestExitCode -isnot [valuetype] -or
    $nativeTorrServerManifest.fullNativeTestsPassed -isnot [bool] -or
    $nativeFullTestFailures.Where({ $_ -isnot [string] }).Count -gt 0) {
    throw 'Pinned Windows TorrServer full-suite evidence is missing or has an unsupported schema.'
}
$nativeSuitesPassed =
    $nativeTorrServerManifest.dependencyFullTestStatus -eq 'passed' -and
    $nativeTorrServerManifest.dependencyFullTestExitCode -eq 0 -and
    $nativeTorrServerManifest.serverFullTestStatus -eq 'passed' -and
    $nativeTorrServerManifest.serverFullTestExitCode -eq 0
if ($nativeSuitesPassed -ne $nativeTorrServerManifest.fullNativeTestsPassed -or
    ($nativeSuitesPassed -and $nativeFullTestFailures.Count -gt 0) -or
    (-not $nativeSuitesPassed -and $nativeFullTestFailures.Count -eq 0)) {
    throw 'Pinned Windows TorrServer full-suite status does not match its exit codes or failure list.'
}
if (-not $nativeSuitesPassed -and -not $ContinueOnFullTestFailure) {
    throw 'Pinned Windows TorrServer full suites failed without -ContinueOnFullTestFailure.'
}
if ($nativeSuitesPassed) {
    Write-Host 'Windows TorrServer full native suites: PASSED.'
} else {
    Write-Warning 'Windows TorrServer full native suites: FAILED; continuation was explicitly requested.'
    foreach ($failure in $nativeFullTestFailures) { Write-Warning "Native test failure: $failure" }
}
$nativeTorrServerActualHash = (Get-FileHash -LiteralPath $nativeTorrServerExecutable -Algorithm SHA256).Hash.ToLowerInvariant()
$nativeTorrServerActualSize = (Get-Item -LiteralPath $nativeTorrServerExecutable).Length
if ([string] $nativeTorrServerManifest.sha256 -notmatch '^[0-9a-f]{64}$' -or
    [string] $nativeTorrServerManifest.sha256 -ne $nativeTorrServerActualHash -or
    [long] $nativeTorrServerManifest.sizeBytes -ne $nativeTorrServerActualSize -or
    $nativeTorrServerActualSize -lt 1 -or
    $nativeTorrServerActualSize -gt 256MB) {
    throw 'Pinned Windows TorrServer executable does not match its build manifest.'
}

Push-Location $repoRoot
try {
    $desktopGradleArguments = [System.Collections.Generic.List[string]]::new()
    if (-not $SkipTests) {
        $testDataDirectory = Join-Path $repoRoot 'build/local-deliverable-test-data'
        $testDataDirectoryForGradle = $testDataDirectory.Replace('\', '/')
        $testDataInitScript = Join-Path $repoRoot 'build/local-deliverables-test-data.init.gradle'
        $testDataInitContents = @"
allprojects {
    tasks.withType(org.gradle.api.tasks.testing.Test).configureEach {
        systemProperty 'auras.data.dir', '$testDataDirectoryForGradle'
    }
}
"@
        [IO.File]::WriteAllText($testDataInitScript, $testDataInitContents, [Text.UTF8Encoding]::new($false))

        # Keep persistence and plugin-worker tests away from the developer's real app data.
        $desktopGradleArguments.Add('--init-script')
        $desktopGradleArguments.Add($testDataInitScript)
    }
    $desktopGradleArguments.Add('spotlessCheck')
    $desktopGradleArguments.Add(':desktop-app:compileKotlin')
    if (-not $SkipTests) {
        $desktopGradleArguments.Add(':desktop-app:compileTestKotlin')
        $desktopGradleArguments.Add('test')
        $desktopGradleArguments.Add(':library:jvmTest')
        $desktopGradleArguments.Add(':desktop-app:nativeTest')
    }
    $desktopGradleArguments.Add(':desktop-app:createDistributable')
    $desktopGradleArguments.Add("-PAPP_VERSION=$version")
    $desktopGradleArguments.Add('-PorbitDistribution=release')
    $desktopGradleArguments.Add('--rerun-tasks')
    $desktopGradleArguments.Add('--no-daemon')
    if ($Offline) { $desktopGradleArguments.Add('--offline') }
    $desktopGradleExecutable = if ($Offline) { $desktopGradle } else { Join-Path $repoRoot 'gradlew.bat' }
    $previousOfflineNativeBuild = $env:AURAS_OFFLINE_BUILD
    if ($Offline) { $env:AURAS_OFFLINE_BUILD = '1' }
    try {
        & $desktopGradleExecutable @desktopGradleArguments
    } finally {
        if ($null -eq $previousOfflineNativeBuild) {
            Remove-Item Env:AURAS_OFFLINE_BUILD -ErrorAction SilentlyContinue
        } else {
            $env:AURAS_OFFLINE_BUILD = $previousOfflineNativeBuild
        }
    }
    if ($LASTEXITCODE -ne 0) { throw "Desktop Gradle release build failed with exit code $LASTEXITCODE." }
} finally {
    Pop-Location
}

$previousJavaHome = $env:JAVA_HOME
$previousReleaseSigning = @{}
foreach ($variableName in $localReleaseSigning.Keys) {
    $previousReleaseSigning[$variableName] = [Environment]::GetEnvironmentVariable($variableName, 'Process')
}

try {
    $env:JAVA_HOME = $androidJavaHome
    foreach ($variableName in $localReleaseSigning.Keys) {
        [Environment]::SetEnvironmentVariable($variableName, $localReleaseSigning[$variableName], 'Process')
    }
    Push-Location $androidProject
    try {
        $androidGradleArguments = @(
            ':app:assembleRelease',
            "-PORBIT_RELEASE_VERSION_NAME=$version",
            '--rerun-tasks',
            '--no-build-cache',
            '--no-daemon',
            '--no-configuration-cache',
            '--console=plain',
            '--stacktrace',
            '--max-workers=2'
        )
        if ($Offline) { $androidGradleArguments += '--offline' }
        $androidGradleExecutable = if ($Offline) { $androidGradle } else { '.\gradlew.bat' }
        & $androidGradleExecutable @androidGradleArguments
        if ($LASTEXITCODE -ne 0) { throw "Orbit Android APK build failed with exit code $LASTEXITCODE." }
    } finally {
        Pop-Location
    }

    $androidReleaseDirectory = Join-Path $androidProject 'app/build/outputs/apk/release'
    $androidMetadataPath = Join-Path $androidReleaseDirectory 'output-metadata.json'
    if (-not (Test-Path -LiteralPath $androidMetadataPath -PathType Leaf)) {
        throw "Orbit Android release metadata was not found: $androidMetadataPath"
    }
    $androidMetadata = Get-Content -Raw -LiteralPath $androidMetadataPath | ConvertFrom-Json
    $androidReleaseElements = @($androidMetadata.elements)
    if ($androidMetadata.variantName -ne 'release' -or $androidReleaseElements.Count -ne 1) {
        throw "Expected one Orbit Android release APK in $androidMetadataPath."
    }
    $androidOutputFile = [string] $androidReleaseElements[0].outputFile
    if ([string]::IsNullOrWhiteSpace($androidOutputFile) -or
        [System.IO.Path]::GetFileName($androidOutputFile) -ne $androidOutputFile) {
        throw "Invalid Orbit Android APK output filename in $androidMetadataPath."
    }
    $builtAndroidApk = Join-Path $androidReleaseDirectory $androidOutputFile
    if (-not (Test-Path -LiteralPath $builtAndroidApk -PathType Leaf)) {
        throw "Orbit Android release APK was not found: $builtAndroidApk"
    }
    & (Join-Path $repoRoot '.github/scripts/verify-android-apk.ps1') -ExpectedVersion $version -ApkPath $builtAndroidApk
    Copy-Item -LiteralPath $builtAndroidApk -Destination $androidApk -Force
    Copy-Item -LiteralPath $builtAndroidApk -Destination $versionedAndroidApk -Force
    $namedApkHash = (Get-FileHash -LiteralPath $androidApk -Algorithm SHA256).Hash
    $versionedApkHash = (Get-FileHash -LiteralPath $versionedAndroidApk -Algorithm SHA256).Hash
    if ($namedApkHash -ne $versionedApkHash) {
        throw 'The named and numeric Android updater APK copies do not have matching SHA-256 hashes.'
    }
} finally {
    if ([string]::IsNullOrWhiteSpace($previousJavaHome)) {
        Remove-Item Env:JAVA_HOME -ErrorAction SilentlyContinue
    } else {
        $env:JAVA_HOME = $previousJavaHome
    }
    foreach ($variableName in $localReleaseSigning.Keys) {
        [Environment]::SetEnvironmentVariable($variableName, $previousReleaseSigning[$variableName], 'Process')
    }
}

$isccCandidates = [System.Collections.Generic.List[string]]::new()
$isccCandidates.Add((Join-Path $repoRoot 'build/tools/innosetup/install/ISCC.exe'))
if ($env:LOCALAPPDATA) {
    $isccCandidates.Add((Join-Path $env:LOCALAPPDATA 'Programs/Inno Setup 6/ISCC.exe'))
}
if (${env:ProgramFiles(x86)}) {
    $isccCandidates.Add((Join-Path ${env:ProgramFiles(x86)} 'Inno Setup 6/ISCC.exe'))
}
if ($env:ProgramFiles) {
    $isccCandidates.Add((Join-Path $env:ProgramFiles 'Inno Setup 6/ISCC.exe'))
}
$iscc = $isccCandidates | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } | Select-Object -First 1
if ($null -eq $iscc) {
    throw 'Inno Setup 6 compiler was not found. Install it or place ISCC.exe at build/tools/innosetup/install/ISCC.exe.'
}
$installerPath = Join-Path $outputDirectory 'Auras-Orbit-Setup.exe'
if ((Test-Path -LiteralPath $installerPath -PathType Leaf) -and -not $ForceArchives) {
    throw "Installer already exists in the selected output directory; rerun with -ForceArchives to replace it: $installerPath"
}
& $iscc "/O$outputDirectory" (Join-Path $repoRoot 'installer/setup.iss')
if ($LASTEXITCODE -ne 0) { throw "Inno Setup failed with exit code $LASTEXITCODE." }

& (Join-Path $PSScriptRoot 'verify-distribution.ps1') -ExpectedVersion $version
if ($LASTEXITCODE -ne 0) { throw 'Portable distribution verification failed.' }
Assert-InstallerVersion -InstallerPath $installerPath -ExpectedVersion $version

if (Test-Path -LiteralPath $sourceZip) { Remove-Item -LiteralPath $sourceZip -Force }
New-PortableDistributionArchive -DistributionDirectory $distribution -ArchivePath $portableZip

$sourceArchive = [System.IO.Compression.ZipFile]::Open(
    $sourceZip,
    [System.IO.Compression.ZipArchiveMode]::Create
)
try {
    foreach ($sourceItem in ($sourceItems | Sort-Object ArchivePath)) {
        Add-SourceArchiveItem -Archive $sourceArchive -SourceItem $sourceItem
    }
} finally {
    $sourceArchive.Dispose()
}

Assert-PortableArchive -ArchivePath $portableZip -DistributionDirectory $distribution

$sourceArchiveCheck = [System.IO.Compression.ZipFile]::OpenRead($sourceZip)
try {
    $sourceEntries = @($sourceArchiveCheck.Entries | ForEach-Object { $_.FullName })
    foreach ($requiredSource in $requiredPackageSources) {
        if ($sourceEntries -notcontains $requiredSource) { throw "Source ZIP is missing $requiredSource" }
    }
    $privateMarkdown = @($sourceEntries | Where-Object {
        $_ -match '(^|/)[^/]*(?:PLAN|DESIGN|EXECUTION|DIRECTION|INTEGRATIONS)[^/]*\.md$'
    })
    $localProjectAndEvidence = @($sourceEntries | Where-Object {
        $_ -match $script:excludedLocalEvidence -or $_ -match $script:excludedStatusReport
    })
    if ($privateMarkdown.Count -gt 0 -or $localProjectAndEvidence.Count -gt 0) {
        $excludedDesign = @($privateMarkdown + $localProjectAndEvidence)
        throw "Source ZIP includes local-only planning/design documents: $($excludedDesign -join ', ')"
    }
} finally {
    $sourceArchiveCheck.Dispose()
}

Assert-ZipIntegrity $sourceZip

$candidateTorrServerEvidenceManifest = $null
if (-not [string]::IsNullOrWhiteSpace($CandidateOutputDirectory)) {
    $candidateTorrServerEvidenceManifest = Join-Path $outputDirectory 'TorrServer-build.json'
    if (Test-Path -LiteralPath $candidateTorrServerEvidenceManifest) {
        throw "Candidate TorrServer evidence manifest already exists: $candidateTorrServerEvidenceManifest"
    }
    Copy-Item -LiteralPath $nativeTorrServerManifestPath -Destination $candidateTorrServerEvidenceManifest
}

$finalArtifacts = @(
    $installerPath,
    $portableZip,
    $sourceZip,
    $versionedAndroidApk,
    $androidApk
)
if ($null -ne $candidateTorrServerEvidenceManifest) { $finalArtifacts += $candidateTorrServerEvidenceManifest }
$checksumManifest = Join-Path $outputDirectory 'SHA256SUMS.txt'
$checksumLines = foreach ($artifact in $finalArtifacts) {
    $file = Get-Item -LiteralPath $artifact
    $hash = (Get-FileHash -LiteralPath $artifact -Algorithm SHA256).Hash.ToLowerInvariant()
    "$hash  $($file.Name)"
}
[System.IO.File]::WriteAllLines($checksumManifest, [string[]] $checksumLines, [System.Text.UTF8Encoding]::new($false))

Write-Host "Portable directory: $distribution"
Write-Host "Checksum manifest: $checksumManifest"
foreach ($artifact in $finalArtifacts) {
    $file = Get-Item -LiteralPath $artifact
    $hash = (Get-FileHash -LiteralPath $artifact -Algorithm SHA256).Hash
    Write-Host ("Artifact: {0} | {1:N0} bytes | SHA-256 {2}" -f $file.FullName, $file.Length, $hash)
}
Write-Host ("Source package files: {0}" -f $sourceItems.Count)
