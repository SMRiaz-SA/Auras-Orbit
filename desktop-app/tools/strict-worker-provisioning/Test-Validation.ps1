param([Parameter(Mandatory=$true)][string]$ProvisionerDll)
$ErrorActionPreference = 'Stop'
$root = Join-Path ([IO.Path]::GetTempPath()) ('orbit-provision-test-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $root | Out-Null
try {
    $runtime = Join-Path $root 'source'
    $paths = @('Auras-Orbit.exe', 'app/Auras-Orbit.cfg', 'app/example.jar',
        'runtime/bin/server/jvm.dll', 'runtime/lib/jvm.cfg',
        'app/resources/plugin-browser/OrbitWorkerHost.exe',
        'app/resources/plugin-browser/OrbitInlineBrowserHost.exe',
        'app/resources/plugin-browser/WebView2Loader.dll')
    $hash = { param($p) (Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant() }
    foreach ($path in $paths) {
        $file = Join-Path $runtime $path
        New-Item -ItemType Directory -Path ([IO.Path]::GetDirectoryName($file)) -Force | Out-Null
        [IO.File]::WriteAllText($file, 'fixture ' + $path)
    }
    [IO.File]::WriteAllText((Join-Path $runtime 'app/Auras-Orbit.cfg'), 'app.classpath=$APPDIR\example.jar')
    $plugin = Join-Path $root 'plugin.cs3'
    [IO.File]::WriteAllText($plugin, 'plugin fixture')
    $manifest = [ordered]@{
        Files = @($paths | ForEach-Object @{ }) # Replaced below with exact inventory.
        PluginSha256 = (& $hash $plugin)
        ProfileCanonicalPath = 'C:\OrbitFixture\profile'
        Origins = @('https://example.com')
        InstallId = [guid]::NewGuid().ToString('N')
    }
    $manifest.Files = @($paths | ForEach-Object { @{ Path = $_; Sha256 = (& $hash (Join-Path $runtime $_)) } })
    $manifestPath = Join-Path $root 'manifest.json'
    $save = {
        [IO.File]::WriteAllText($manifestPath, ($manifest | ConvertTo-Json -Depth 5))
        & $hash $manifestPath
    }
    $digest = & $save
    $sid = 'S-1-5-21-111-222-333-1001'
    & dotnet $ProvisionerDll validate $manifestPath $digest $runtime $plugin $sid
    if ($LASTEXITCODE -ne 0) { throw 'Valid inventory rejected' }
    & dotnet $ProvisionerDll validate $manifestPath ('0' * 64) $runtime $plugin $sid
    if ($LASTEXITCODE -eq 0) { throw 'Invalid manifest hash accepted' }
    $original = $manifest.Files
    $manifest.Files = @($original | Where-Object { $_.Path -ne 'Auras-Orbit.exe' })
    $digest = & $save
    & dotnet $ProvisionerDll validate $manifestPath $digest $runtime $plugin $sid
    if ($LASTEXITCODE -eq 0) { throw 'Missing application accepted' }
    $manifest.Files = $original
    $digest = & $save
    [IO.File]::WriteAllText((Join-Path $runtime 'app/example.jar'), 'tampered')
    & dotnet $ProvisionerDll validate $manifestPath $digest $runtime $plugin $sid
    if ($LASTEXITCODE -eq 0) { throw 'Tampered runtime accepted' }
    Write-Host 'Dry-run validation checks passed.'
} finally {
    $full = [IO.Path]::GetFullPath($root)
    $temp = [IO.Path]::GetFullPath([IO.Path]::GetTempPath())
    if ($full.StartsWith($temp, [StringComparison]::OrdinalIgnoreCase) -and
        [IO.Path]::GetFileName($full) -match '^orbit-provision-test-[a-f0-9]{32}$') {
        Remove-Item -LiteralPath $full -Recurse -Force
    }
}
