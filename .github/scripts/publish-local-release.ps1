[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidatePattern('^v\d+\.\d+\.\d+(?:\.\d+)?$')]
    [string]$Tag,

    [Parameter(Mandatory = $true)]
    [ValidateNotNullOrEmpty()]
    [string]$BundleDirectory
)

$ErrorActionPreference = 'Stop'

if (-not $env:GITHUB_REPOSITORY) {
    throw 'GITHUB_REPOSITORY is missing; run this script from the repository publishing workflow.'
}
if (-not $env:GH_TOKEN) {
    throw 'GH_TOKEN is missing; the workflow must grant contents: write.'
}
if ($env:GITHUB_REF -cne 'refs/heads/main') {
    throw 'Local release publishing must be dispatched from main.'
}

$ghCommand = Get-Command gh -ErrorAction SilentlyContinue
if ($ghCommand) {
    $gh = $ghCommand.Source
} elseif (Test-Path -LiteralPath 'C:\Program Files\GitHub CLI\gh.exe') {
    $gh = 'C:\Program Files\GitHub CLI\gh.exe'
} else {
    throw 'GitHub CLI is not installed on this self-hosted runner.'
}

function Invoke-Gh {
    param([Parameter(Mandatory = $true)][string[]]$Arguments)
    $output = & $script:gh @Arguments 2>&1
    $exitCode = $LASTEXITCODE
    if ($exitCode -ne 0) {
        throw "GitHub CLI failed ($exitCode): $($output -join [Environment]::NewLine)"
    }
    return ($output -join [Environment]::NewLine)
}

$version = $Tag.Substring(1)
$tagSource = Invoke-Gh -Arguments @('api', "repos/$env:GITHUB_REPOSITORY/git/ref/tags/$Tag")
$tagRef = $tagSource | ConvertFrom-Json
$tagObjectSha = $tagRef.object.sha
if ($tagRef.object.type -eq 'tag') {
    $tagObject = Invoke-Gh -Arguments @('api', "repos/$env:GITHUB_REPOSITORY/git/tags/$tagObjectSha") | ConvertFrom-Json
    $tagCommit = $tagObject.object.sha
} elseif ($tagRef.object.type -eq 'commit') {
    $tagCommit = $tagObjectSha
} else {
    throw "Tag '$Tag' does not resolve to a commit."
}

& git fetch --force origin main --tags
if ($LASTEXITCODE -ne 0) {
    throw 'Could not fetch main and release tags from origin.'
}
$mainCommit = (& git rev-parse 'refs/remotes/origin/main').Trim()
if ($LASTEXITCODE -ne 0) {
    throw 'Could not resolve origin/main.'
}
& git merge-base --is-ancestor $tagCommit $mainCommit
if ($LASTEXITCODE -ne 0) {
    throw "Release tag '$Tag' does not point to a commit on main."
}

$tagGradleProperties = Invoke-Gh -Arguments @('api', "repos/$env:GITHUB_REPOSITORY/contents/android/gradle.properties?ref=$Tag") | ConvertFrom-Json
$tagGradleText = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String(($tagGradleProperties.content -replace '\s', '')))
$androidVersion = [regex]::Match($tagGradleText, '(?m)^ORBIT_RELEASE_VERSION_NAME=(.+)$').Groups[1].Value.Trim()
if ($androidVersion -cne $version) {
    throw "Tag '$Tag' does not match its Android release version metadata."
}

$bundlePath = (Resolve-Path -LiteralPath $BundleDirectory).Path
$assetNames = @(
    'Auras-Orbit-Setup.exe',
    "Auras-Orbit-Portable-$version.zip",
    "Auras-Orbit-Source-$version.zip",
    "$version.apk",
    'Auras-Orbit.apk',
    'SHA256SUMS.txt',
    'TorrServer-build.json'
)
$manifestPath = Join-Path $bundlePath 'SHA256SUMS.txt'
if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) {
    throw "The bundle has no SHA256SUMS.txt: $bundlePath"
}

$manifest = @{}
foreach ($line in Get-Content -LiteralPath $manifestPath) {
    if ($line -notmatch '^([0-9a-fA-F]{64})\s{2,}(.+)$') {
        throw "Invalid checksum manifest line: $line"
    }
    $manifest[$Matches[2].Trim()] = $Matches[1].ToLowerInvariant()
}
$expectedHashedAssets = @($assetNames | Where-Object { $_ -cne 'SHA256SUMS.txt' } | Sort-Object)
$manifestNames = @($manifest.Keys | Sort-Object)
if (Compare-Object -ReferenceObject $expectedHashedAssets -DifferenceObject $manifestNames) {
    throw 'The checksum manifest entries do not match the release bundle asset list.'
}

$localAssets = @{}
foreach ($name in $assetNames) {
    $path = Join-Path $bundlePath $name
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
        throw "Release asset is missing: $name"
    }
    $file = Get-Item -LiteralPath $path
    $hash = (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($name -cne 'SHA256SUMS.txt' -and $hash -cne $manifest[$name]) {
        throw "Local checksum does not match SHA256SUMS.txt: $name"
    }
    $localAssets[$name] = [pscustomobject]@{
        Path = $path
        Size = [long]$file.Length
        Digest = "sha256:$hash"
    }
    Write-Host ("Verified local asset: {0} ({1} bytes, {2})" -f $name, $file.Length, $hash)
}

$releaseEndpoint = "repos/$env:GITHUB_REPOSITORY/releases/tags/$Tag"
$existingReleasesJson = Invoke-Gh -Arguments @('api', "repos/$env:GITHUB_REPOSITORY/releases?per_page=100")
$existingReleases = @($existingReleasesJson | ConvertFrom-Json)
$matchingRelease = @($existingReleases | Where-Object { $_.tag_name -ceq $Tag } | Select-Object -First 1)
if ($matchingRelease.Count -gt 0) {
    $release = $matchingRelease[0]
    if ($release.tag_name -cne $Tag) {
        throw "GitHub returned a release for an unexpected tag: $($release.tag_name)"
    }
    if (-not $release.draft) {
        throw "Release '$Tag' is already public; refusing to modify published assets."
    }
} else {
    $notes = @'
## What's changed

- Provider source discovery can match results through a verified IMDb identity after TMDB confirms the expected media type, even when a provider returns different title, year, or overview text.
- Conflicting IMDb identities and mismatched media types are still rejected.
- Added and updated Android identity matching coverage.

## Validation

- GitHub Actions main workflow passed on the release commit.
- Release Tag Validation passed for this tag.
- 517 Android unit tests passed; desktop runtime and native checks passed.
- TV emulator source discovery was exercised with Eclipsia, EclipsiaIMDb, and StreamPlay enabled; links were returned from all three providers.

See `SHA256SUMS.txt` for checksums of the downloadable bundle files.
'@
    $title = "Auras Orbit $version"
    Invoke-Gh -Arguments @('release', 'create', $Tag, '--draft', '--verify-tag', '--title', $title, '--notes', $notes) | Write-Host
    $createdReleasesJson = Invoke-Gh -Arguments @('api', "repos/$env:GITHUB_REPOSITORY/releases?per_page=100")
    $createdReleases = @($createdReleasesJson | ConvertFrom-Json)
    $createdRelease = @($createdReleases | Where-Object { $_.tag_name -ceq $Tag } | Select-Object -First 1)
    if ($createdRelease.Count -eq 0) {
        throw "GitHub did not return the new draft release for '$Tag'."
    }
    $release = $createdRelease[0]
}
$releaseByIdEndpoint = "repos/$env:GITHUB_REPOSITORY/releases/$($release.id)"

$assetsByName = @{}
foreach ($asset in $release.assets) {
    $assetsByName[$asset.name] = $asset
}
$toUpload = @()
foreach ($name in $assetNames) {
    if (-not $assetsByName.ContainsKey($name)) {
        $toUpload += $localAssets[$name].Path
        continue
    }
    $asset = $assetsByName[$name]
    $local = $localAssets[$name]
    if ([long]$asset.size -ne $local.Size) {
        throw "The draft already has an asset named '$name' with a different size; leaving it untouched."
    }
    if (-not $asset.digest -or $asset.digest.ToLowerInvariant() -cne $local.Digest) {
        throw "The draft asset '$name' does not have a matching GitHub SHA-256 digest; leaving it untouched."
    }
}

if ($toUpload.Count -gt 0) {
    $uploadBase = $release.upload_url -replace '\{\?name,label\}$', ''
    if (-not $uploadBase) {
        throw "The draft release for '$Tag' has no asset upload URL."
    }
    foreach ($path in $toUpload) {
        $assetName = [IO.Path]::GetFileName($path)
        $uploadUrl = "${uploadBase}?name=$([uri]::EscapeDataString($assetName))"
        Invoke-Gh -Arguments @('api', $uploadUrl, '--method', 'POST', '--header', 'Content-Type: application/octet-stream', '--input', $path) | Out-Null
        Write-Host "Uploaded GitHub asset: $assetName"
    }
}

$releaseJson = Invoke-Gh -Arguments @('api', $releaseByIdEndpoint)
$release = $releaseJson | ConvertFrom-Json
$remoteAssets = @($release.assets)
if ($remoteAssets.Count -ne $assetNames.Count) {
    throw "GitHub has $($remoteAssets.Count) assets; expected exactly $($assetNames.Count). The release remains a draft."
}
$remoteByName = @{}
foreach ($asset in $remoteAssets) {
    $remoteByName[$asset.name] = $asset
}
foreach ($name in $assetNames) {
    if (-not $remoteByName.ContainsKey($name)) {
        throw "GitHub is missing release asset '$name'. The release remains a draft."
    }
    $remote = $remoteByName[$name]
    $local = $localAssets[$name]
    if ([long]$remote.size -ne $local.Size -or -not $remote.digest -or $remote.digest.ToLowerInvariant() -cne $local.Digest) {
        throw "GitHub release asset '$name' does not match the local bundle. The release remains a draft."
    }
    Write-Host ("Verified GitHub asset: {0} ({1} bytes, {2})" -f $name, $remote.size, $remote.digest)
}

if ($release.draft) {
    Invoke-Gh -Arguments @('api', $releaseByIdEndpoint, '--method', 'PATCH', '--field', 'draft=false', '--field', 'prerelease=false', '--field', 'make_latest=true') | Out-Null
}
$publishedJson = Invoke-Gh -Arguments @('api', $releaseEndpoint)
$published = $publishedJson | ConvertFrom-Json
if ($published.draft -or $published.prerelease -or $published.tag_name -cne $Tag) {
    throw 'GitHub did not report the expected stable published release.'
}
Write-Host "Published and verified release: $($published.html_url)"
