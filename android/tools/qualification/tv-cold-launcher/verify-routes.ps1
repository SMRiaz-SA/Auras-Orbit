param(
    [Parameter(Mandatory)][string]$Serial,
    [Parameter(Mandatory)][string]$ExpectedAvd,
    [Parameter(Mandatory)][string]$Runner,
    [Parameter(Mandatory)][string]$ServerLog,
    [Parameter(Mandatory)][string]$EvidenceDirectory,
    [string]$Adb = "adb",
    [switch]$CaptureScreens
)
$ErrorActionPreference = "Stop"
$package = "com.auras.orbit.queuerender"
$avdLines = @(& $Adb -s $Serial emu avd name)
$avd = $avdLines[0]
if ($LASTEXITCODE -ne 0 -or $avd.Trim() -ne $ExpectedAvd) {
    throw "The selected emulator does not match ExpectedAvd."
}
if (!(Test-Path -LiteralPath $ServerLog)) { throw "Start the fixture server and capture its log first." }
New-Item -ItemType Directory -Force -Path $EvidenceDirectory | Out-Null
function Invoke-FixturePhase([string]$Phase, [string]$Label) {
    $log = Join-Path $EvidenceDirectory "$Label.log"
    & $Adb -s $Serial shell am instrument -w -r -e class com.auras.orbit.tvhome.TvHomeStremioColdFixtureTest -e orbitTvStremioFixture true -e orbitTvStremioPhase $Phase $Runner *> $log
    if ($LASTEXITCODE -ne 0 -or (Get-Content -LiteralPath $log -Raw) -notmatch 'OK \(1 test\)') {
        throw "Fixture phase $Label failed. See $log"
    }
}
$routes = @{
    "watch-MOVIE" = "/stream/movie/orbit-cold-movie.json"
    "watch-SERIES" = "/stream/series/orbit-cold-episode.json"
    "featured-MOVIE" = "/stream/movie/orbit-featured-movie.json"
    "featured-SERIES" = "/stream/series/orbit-featured-episode.json"
}
$results = @()
try {
    & $Adb -s $Serial reverse tcp:18765 tcp:18765 | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "Could not connect the fixture server." }
    foreach ($kind in @("watch-MOVIE","watch-SERIES","featured-MOVIE","featured-SERIES")) {
        $seeded = $false
        try {
            Invoke-FixturePhase "seed" "$kind-seed"
            $seeded = $true
            Invoke-FixturePhase "verify" "$kind-before"
            $lines = @(& $Adb -s $Serial logcat -d -s OrbitTvStremioCold:I | Select-Object -Last 4)
            $key = $null
            foreach ($line in $lines) {
                if ($line -match '(watch|featured) (MOVIE|SERIES) (orbit_tv_[0-9a-f]{64})' -and "$($matches[1])-$($matches[2])" -eq $kind) {
                    $key = $matches[3]
                }
            }
            if (!$key) { throw "Published key missing for $kind" }
            $before = @(Get-Content -LiteralPath $ServerLog).Count
            & $Adb -s $Serial shell am force-stop $package
            & $Adb -s $Serial shell am start -W -a android.intent.action.VIEW -d "aurasorbit://tv-home/$key" -n "$package/com.auras.orbit.ui.OrbitShellActivity" *> (Join-Path $EvidenceDirectory "$kind-launch.log")
            if ($LASTEXITCODE -ne 0) { throw "Launch failed for $kind" }
            $stream = $false
            $media = $false
            for ($attempt = 0; $attempt -lt 30; $attempt++) {
                Start-Sleep -Seconds 1
                $new = @(Get-Content -LiteralPath $ServerLog | Select-Object -Skip $before)
                $stream = [bool]($new -match ([regex]::Escape($routes[$kind])))
                $media = [bool]($new -match '/fixture\.mp4')
                if ($stream -and $media) { break }
            }
            $results += [pscustomobject]@{ Route=$kind; StreamRequested=$stream; MediaRequested=$media }
            if (!$stream -or !$media) { throw "Playback request missing for $kind" }
            if ($CaptureScreens) {
                foreach ($stage in @("player","back")) {
                    if ($stage -eq "back") {
                        & $Adb -s $Serial shell input keyevent 4
                        Start-Sleep -Seconds 2
                    }
                    & $Adb -s $Serial shell screencap -p /sdcard/Download/orbit-route-check.png
                    if ($LASTEXITCODE -ne 0) { throw "Screenshot capture failed." }
                    & $Adb -s $Serial pull /sdcard/Download/orbit-route-check.png (Join-Path $EvidenceDirectory "$kind-$stage.png") | Out-Null
                    if ($LASTEXITCODE -ne 0) { throw "Screenshot pull failed." }
                }
                & $Adb -s $Serial shell rm /sdcard/Download/orbit-route-check.png
            }
        } finally {
            & $Adb -s $Serial shell am force-stop $package
            if ($seeded) { Invoke-FixturePhase "cleanup" "$kind-cleanup" }
        }
    }
} finally {
    $results | Export-Csv -NoTypeInformation -Path (Join-Path $EvidenceDirectory "routes.csv")
    & $Adb -s $Serial reverse --remove tcp:18765 2>$null | Out-Null
}
