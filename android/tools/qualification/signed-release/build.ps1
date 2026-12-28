param([string]$Checkout = (Join-Path $env:TEMP ("orbit-release-qualification-" + [guid]::NewGuid().ToString("N"))))
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../../../..')).Path
$android = Join-Path $repo 'android'
if (Test-Path -LiteralPath $Checkout) { throw 'Checkout must be a new directory' }
New-Item -ItemType Directory $Checkout | Out-Null
foreach ($file in @('build.gradle.kts','settings.gradle.kts','gradle.properties','gradlew.bat')) {
    Copy-Item -LiteralPath (Join-Path $android $file) -Destination $Checkout
}
Copy-Item -LiteralPath (Join-Path $android 'gradle') -Destination $Checkout -Recurse
$app = Join-Path $Checkout 'app'
New-Item -ItemType Directory (Join-Path $app 'src') -Force | Out-Null
foreach ($file in @('build.gradle.kts','lint-baseline.xml','libs')) {
    Copy-Item -LiteralPath (Join-Path $android "app/$file") -Destination $app -Recurse
}
foreach ($dir in @('main','debug','release','queueRender','metaBenchmark','webviewFixture')) {
    $source = Join-Path $android "app/src/$dir"
    if (Test-Path $source) { Copy-Item -LiteralPath $source -Destination (Join-Path $app 'src') -Recurse }
}
$gradle = Join-Path $app 'build.gradle.kts'
$config = Get-Content -LiteralPath $gradle -Raw
$kotlinRepo = $repo.Replace('\','/').Replace('"','\"').Replace('$','\$')
$config = $config.Replace('rootProject.projectDir.parentFile', ('file("' + $kotlinRepo + '")'))
$config = $config.Replace('else -> "debug"', 'else -> "release"')
$replacement = '        testApplicationId = "com.auras.orbit.qualification.test"' + [char]10 +
    '        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"' + [char]10 + '        minSdk ='
$config = [regex]::Replace($config, '(?s)        testApplicationId = when \{.*?        minSdk =', $replacement)
Set-Content -LiteralPath $gradle -Value $config -Encoding utf8
$test = Join-Path $app 'src/androidTest/java/com/auras/orbit'
foreach ($dir in @('performance','ui')) {
    New-Item -ItemType Directory (Join-Path $test $dir) -Force | Out-Null
    Copy-Item -Path (Join-Path $PSScriptRoot "src/$dir/*.java") -Destination (Join-Path $test $dir)
}
$playerFixtureSource = Join-Path $android 'app/src/androidTest/java/com/auras/orbit/player'
$playerFixtureTarget = Join-Path $test 'player'
New-Item -ItemType Directory $playerFixtureTarget -Force | Out-Null
foreach ($file in @('OrbitTorrentEngineFileSelectionInstrumentationTest.java','OrbitTorrentServerSecurityInstrumentationTest.java','OriginBoundPlaybackRedirectInstrumentationTest.java','OrbitTorrentMagnetCompatibilityInstrumentationTest.java','OrbitPublicTorrentPlaybackInstrumentationTest.java','OrbitPublicTorrentPlayerActivityInstrumentationTest.java','OrbitTamilLocalFilePlaybackQualificationTest.java','OrbitTorrentBackCancellationInstrumentationTest.java','ProviderSourceSelectionInstrumentationTest.java')) {
    Copy-Item -LiteralPath (Join-Path $playerFixtureSource $file) -Destination $playerFixtureTarget
}
$tamilFixtureName = 'WIKITONGUES-Sai-speaking-Tamil.webm'
$tamilFixtureSha256 = '90f123e6953ada0b3f902bef9ad7d2218c4a28b7891f5cf11bb1d73864a59a28'
$tamilFixtureSource = Join-Path $android "app/src/androidTest/assets/$tamilFixtureName"
$actualTamilFixtureSha256 = (Get-FileHash -LiteralPath $tamilFixtureSource -Algorithm SHA256).Hash.ToLowerInvariant()
if ($actualTamilFixtureSha256 -ne $tamilFixtureSha256) {
    throw "Tamil playback fixture SHA-256 mismatch: expected $tamilFixtureSha256, got $actualTamilFixtureSha256"
}
$tamilFixtureTargetDirectory = Join-Path $app 'src/androidTest/assets'
New-Item -ItemType Directory $tamilFixtureTargetDirectory -Force | Out-Null
$tamilFixtureTarget = Join-Path $tamilFixtureTargetDirectory $tamilFixtureName
Copy-Item -LiteralPath $tamilFixtureSource -Destination $tamilFixtureTarget
if ((Get-FileHash -LiteralPath $tamilFixtureTarget -Algorithm SHA256).Hash.ToLowerInvariant() -ne $tamilFixtureSha256) {
    throw 'Tamil playback fixture changed while staging the isolated AndroidTest checkout.'
}
$providerFixtureSource = Join-Path $android 'app/src/androidTest/java/com/auras/orbit/providers/LiveAurasRepoPluginQualificationInstrumentationTest.kt'
$providerFixtureTarget = Join-Path $test 'providers'
New-Item -ItemType Directory $providerFixtureTarget -Force | Out-Null
Copy-Item -LiteralPath $providerFixtureSource -Destination $providerFixtureTarget
$releaseLine = Get-Content -LiteralPath (Join-Path $Checkout 'gradle.properties') | Where-Object { $_ -match '^ORBIT_RELEASE_VERSION_NAME=\d+\.\d+\.\d+\.\d+$' }
if (@($releaseLine).Count -ne 1) { throw 'Exactly one numeric release version is required' }
$releaseVersion = $releaseLine.Split('=')[1]
Push-Location $Checkout
try {
    & .\gradlew.bat :app:assembleReleaseAndroidTest --offline --no-daemon --max-workers=2 '-Dorg.gradle.jvmargs=-Xmx2g -Dfile.encoding=UTF-8' ("-PORBIT_RELEASE_VERSION_NAME=" + $releaseVersion)
    if ($LASTEXITCODE -ne 0) { throw 'Gradle build failed' }
} finally { Pop-Location }
Write-Output (Join-Path $Checkout 'app/build/outputs/apk/androidTest/release/app-release-androidTest.apk')
