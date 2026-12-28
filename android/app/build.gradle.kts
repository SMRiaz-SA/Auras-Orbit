plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
}

// AniList client IDs are public OAuth configuration supplied by the Orbit owner.
// The generated field stays empty unless a build property or environment variable is set.
val configuredAniListClientId = providers.gradleProperty("ORBIT_ANILIST_CLIENT_ID")
    .orElse(providers.environmentVariable("ORBIT_ANILIST_CLIENT_ID"))
    .getOrElse("")
val orbitAniListClientId = configuredAniListClientId
    .takeIf { it.matches(Regex("[0-9]{1,20}")) }
    .orEmpty()

// Trakt's client ID is public app-owned API configuration. The legacy APK has
// no usable value, so requests stay disabled until a valid value is supplied.
val configuredTraktClientId = providers.gradleProperty("ORBIT_TRAKT_CLIENT_ID")
    .orElse(providers.environmentVariable("ORBIT_TRAKT_CLIENT_ID"))
    .getOrElse("")
    .trim()
val orbitTraktClientId = configuredTraktClientId
    .takeIf {
        it.matches(Regex("[A-Za-z0-9_-]{1,256}")) &&
            !it.equals("null", ignoreCase = true)
    }
    .orEmpty()

// This isolated release shares the legacy app ID and updater. Keep its
// user-facing numeric version independent from the legacy source's version.
val orbitReleaseVersionName = providers.gradleProperty("ORBIT_RELEASE_VERSION_NAME")
    .orNull
    ?.trim()
    ?: error("ORBIT_RELEASE_VERSION_NAME must be set for the release variant.")
val orbitReleaseVersionParts = orbitReleaseVersionName.split(".")
require(orbitReleaseVersionParts.size in 3..4) {
    "ORBIT_RELEASE_VERSION_NAME must have three or four numeric components."
}
val orbitReleaseVersionNumbers = orbitReleaseVersionParts.map { part ->
    part.toIntOrNull() ?: error("ORBIT_RELEASE_VERSION_NAME must contain only numeric components.")
}
val (orbitVersionMajor, orbitVersionMinor, orbitVersionPatch, orbitVersionBuild) =
    if (orbitReleaseVersionNumbers.size == 3) orbitReleaseVersionNumbers + 0 else orbitReleaseVersionNumbers
require(
    orbitVersionMajor in 0..21 && orbitVersionMinor in 0..99 &&
        orbitVersionPatch in 0..99 && orbitVersionBuild in 0..9999
) {
    "ORBIT_RELEASE_VERSION_NAME components exceed the Android versionCode allocation."
}
val orbitReleaseVersionCode =
    orbitVersionMajor * 100_000_000 + orbitVersionMinor * 1_000_000 +
        orbitVersionPatch * 10_000 + orbitVersionBuild
require(orbitReleaseVersionCode in 1..2_100_000_000) {
    "ORBIT_RELEASE_VERSION_NAME exceeds Android's versionCode range."
}

// CI can supply credentials through the environment. Local builds load the
// existing update-compatible signer from this ignored properties file, so a
// fresh Gradle process does not depend on credentials copied into its parent shell.
val orbitLocalSigningPropertiesFile = rootProject.projectDir.parentFile
    .resolve("android-reference/app/build/test-signing/local-signing.properties")
val orbitLocalSigningProperties = mutableMapOf<String, String>().apply {
    if (orbitLocalSigningPropertiesFile.isFile) {
        orbitLocalSigningPropertiesFile.forEachLine { line ->
            val trimmedLine = line.trim()
            val separatorIndex = line.indexOf('=')
            if (trimmedLine.isNotEmpty() && !trimmedLine.startsWith('#') &&
                !trimmedLine.startsWith('!') && separatorIndex > 0) {
                put(line.substring(0, separatorIndex).trim(), line.substring(separatorIndex + 1).trim())
            }
        }
    }
}
fun orbitSigningValue(environmentName: String, propertyName: String): String? =
    providers.environmentVariable(environmentName).orNull?.takeIf { it.isNotBlank() }
        ?: orbitLocalSigningProperties[propertyName]?.trim()?.takeIf { it.isNotBlank() }

val orbitEnvironmentStoreFile = providers.environmentVariable("AURAS_RELEASE_STORE_FILE")
    .orNull?.takeIf { it.isNotBlank() }
val orbitLocalStoreFile = orbitLocalSigningProperties["storeFile"]
    ?.trim()?.takeIf { it.isNotBlank() }
val orbitReleaseStoreFile = orbitEnvironmentStoreFile ?: orbitLocalStoreFile?.let { configuredPath ->
    val candidate = File(configuredPath)
    if (candidate.isAbsolute) candidate.path else File(orbitLocalSigningPropertiesFile.parentFile, configuredPath).path
}
val orbitReleaseStorePassword = orbitSigningValue("AURAS_RELEASE_STORE_PASSWORD", "storePassword")
val orbitReleaseKeyAlias = orbitSigningValue("AURAS_RELEASE_KEY_ALIAS", "keyAlias")
val orbitReleaseKeyPassword = orbitSigningValue("AURAS_RELEASE_KEY_PASSWORD", "keyPassword")
val orbitReleaseSigningValues = listOf(
    orbitReleaseStoreFile,
    orbitReleaseStorePassword,
    orbitReleaseKeyAlias,
    orbitReleaseKeyPassword
)
val hasOrbitReleaseSigning = orbitReleaseSigningValues.all { !it.isNullOrBlank() }
val verifyOrbitReleaseSigningInputs = tasks.register("verifyOrbitReleaseSigningInputs") {
    doLast {
        require(hasOrbitReleaseSigning) {
            "Provide the existing release signer through AURAS_RELEASE_* variables or the ignored local-signing.properties file."
        }
        require(!hasOrbitReleaseSigning || File(orbitReleaseStoreFile!!).isFile) {
            "AURAS_RELEASE_STORE_FILE must refer to an existing keystore."
        }
    }
}

// Modern Jackson and Guava are now the default for every build. Retain the
// historical comparison switch only as an isolated test-variant selector.
val orbitModernSecurityAndroidTest =
    providers.gradleProperty("orbitModernSecurityAndroidTest").orNull == "true"
val orbitLan37AndroidTest =
    providers.gradleProperty("orbitLan37AndroidTest").orNull == "true"
require(!orbitLan37AndroidTest || orbitModernSecurityAndroidTest) {
    "Target 37 qualification requires the isolated modern-security queueRender lane."
}
require(!orbitModernSecurityAndroidTest || providers.gradleProperty("orbitQueueRenderAndroidTest").orNull == "true") {
    "The modern security comparison may only be built with the isolated queueRender AndroidTest variant."
}

dependencies {
    // Match CloudStream's shared Compose runtime for standard plugin settings callbacks.
    implementation(libs.bundles.compose)
    implementation(libs.activity.compose)

    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.exoplayer.dash)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media3.inspector.frame)

    // Runtime surfaces observed in the pinned 11-archive CS3 contract. This is
    // a selected direct runtime set, not a claim that arbitrary plugin graphs close.
    implementation(libs.androidx.annotation)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.recyclerview)
    implementation(libs.jackson.annotations)
    implementation(libs.jackson.core)
    implementation(libs.jackson.databind)
    implementation(libs.jackson.kotlin)
    implementation(libs.guava.android)
    implementation(libs.ksoup.android)
    implementation(libs.nicehttp)
    implementation(libs.newpipe.extractor)
    implementation(libs.material)
    implementation(libs.gson)
    implementation(libs.okhttp.android)
    implementation(libs.retrofit)
    implementation(libs.retrofit.converter.gson)
    implementation(libs.tmdb.java)
    implementation(libs.ktor.http)
    implementation(libs.ktor.utils)
    implementation(libs.jetbrains.annotations)
    // Align the runtime stdlib with the Kotlin 2.5.0 compiler/plugins; keep it
    // runtime-only because the compiler supplies the compile-time stdlib.
    runtimeOnly(libs.kotlin.stdlib)
    implementation(libs.kotlinx.coroutines.core)
    // Narrow runtime DEX normalization for one historical CS3 coroutine owner mismatch.
    implementation(libs.smali.dexlib2)
    implementation(libs.kotlinx.datetime)
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    implementation(libs.serialization.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.jsoup)
    // Orbit-only Torrentserver build: HTTP routes are loopback-bound and token-gated.
    implementation(files("libs/torrentserver-orbit-loopback.aar"))

    androidTestImplementation(libs.android.test.runner)
    androidTestImplementation(libs.android.test.ext.junit)
    testImplementation(libs.junit4)
    constraints {
        implementation("org.json:json:${libs.versions.json.get()}") {
            because("Use the patched JSON dependency already selected in the version catalog")
        }
    }
    testImplementation(libs.json)
}

val metaBenchmarkAndroidTest = providers.gradleProperty("metaBenchmarkAndroidTest").orNull == "true"
val orbitQueueRenderAndroidTest =
    providers.gradleProperty("orbitQueueRenderAndroidTest").orNull == "true"
val orbitCs3CanaryAndroidTest =
    providers.gradleProperty("orbitCs3CanaryAndroidTest").orNull == "true"
require(!orbitCs3CanaryAndroidTest) {
    "The CS3 Canary build and AndroidTest variant are disabled; use cs3Acceptance."
}
val orbitWebViewResolverAndroidTest =
    providers.gradleProperty("orbitWebViewResolverAndroidTest").orNull == "true"
val orbitIncomingRequestAndroidTest =
    providers.gradleProperty("orbitIncomingRequestAndroidTest").orNull == "true"
val orbitCs3AcceptanceAndroidTest =
    providers.gradleProperty("orbitCs3AcceptanceAndroidTest").orNull == "true"
val orbitArchiveRecoveryAndroidTest =
    providers.gradleProperty("orbitArchiveRecoveryAndroidTest").orNull == "true"
val orbitReleaseQualificationAndroidTest =
    providers.gradleProperty("orbitReleaseQualificationAndroidTest").orNull == "true"

require(!(orbitArchiveRecoveryAndroidTest &&
    (orbitQueueRenderAndroidTest || orbitWebViewResolverAndroidTest ||
        orbitIncomingRequestAndroidTest || orbitCs3AcceptanceAndroidTest || orbitReleaseQualificationAndroidTest))) {
    "orbitArchiveRecoveryAndroidTest cannot be combined with another isolated AndroidTest variant"
}

require(!(orbitIncomingRequestAndroidTest &&
    (orbitQueueRenderAndroidTest || orbitWebViewResolverAndroidTest || orbitCs3AcceptanceAndroidTest ||
        orbitReleaseQualificationAndroidTest))) {
    "orbitIncomingRequestAndroidTest cannot be combined with another isolated AndroidTest variant"
}
require(!(orbitCs3AcceptanceAndroidTest &&
    (orbitQueueRenderAndroidTest || orbitWebViewResolverAndroidTest || orbitReleaseQualificationAndroidTest))) {
    "orbitCs3AcceptanceAndroidTest cannot be combined with another isolated AndroidTest variant"
}
require(!orbitReleaseQualificationAndroidTest ||
    !(metaBenchmarkAndroidTest || orbitQueueRenderAndroidTest || orbitWebViewResolverAndroidTest ||
        orbitIncomingRequestAndroidTest || orbitCs3AcceptanceAndroidTest || orbitArchiveRecoveryAndroidTest)) {
    "orbitReleaseQualificationAndroidTest cannot be combined with another isolated AndroidTest variant"
}

android {
    // Local APKs omit Play-encrypted dependency metadata for reproducible signing.
    // Bundles retain it for Google Play dependency inspection.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = true
    }
    namespace = "com.auras.orbit"
    ndkVersion = "28.2.13676358"
    compileSdk {
        version = release(libs.versions.compileSdk.get().toInt()) {
            minorApiLevel = libs.versions.compileSdkMinorApiLevel.get().toInt()
        }
    }
    testBuildType = when {
        orbitReleaseQualificationAndroidTest -> "release"
        metaBenchmarkAndroidTest -> "metaBenchmark"
        orbitQueueRenderAndroidTest -> "queueRender"
        orbitWebViewResolverAndroidTest -> "webviewFixture"
        orbitIncomingRequestAndroidTest -> "incomingRequestFixture"
        orbitArchiveRecoveryAndroidTest -> "archiveRecoveryFixture"
        orbitCs3AcceptanceAndroidTest -> "cs3Acceptance"
        else -> "debug"
    }

    defaultConfig {
        applicationId = "com.auras.orbit"
        val metaMode = providers.gradleProperty("META_LOOKAHEAD").orElse("buffered").get()
        require(metaMode in listOf("baseline", "fixed", "adaptive", "predictive", "buffered"))
        buildConfigField("String", "META_LOOKAHEAD", "\"$metaMode\"")
        testApplicationId = when {
            metaBenchmarkAndroidTest -> "com.auras.orbit.metabench.test"
            orbitWebViewResolverAndroidTest -> "com.auras.orbit.webviewfixture.test"
            orbitIncomingRequestAndroidTest -> "com.auras.orbit.debug.test"
            orbitArchiveRecoveryAndroidTest -> "com.auras.orbit.archivefixture.test"
            orbitReleaseQualificationAndroidTest -> "com.auras.orbit.release.test"
            else -> "com.auras.orbit.meta.test"
        }
        testInstrumentationRunner = "com.auras.orbit.testing.OrbitIsolatedAndroidJUnitRunner"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = if (orbitLan37AndroidTest) 37 else libs.versions.targetSdk.get().toInt()
        versionCode = orbitReleaseVersionCode
        versionName = orbitReleaseVersionName
        buildConfigField("boolean", "CS3_CANARY_BUILD", "false")
        buildConfigField("boolean", "CS3_ACCEPTANCE_BUILD", "false")
        buildConfigField("String", "ORBIT_ANILIST_CLIENT_ID", "\"$orbitAniListClientId\"")
        buildConfigField("String", "ORBIT_TRAKT_CLIENT_ID", "\"$orbitTraktClientId\"")
    }

    signingConfigs {
        if (hasOrbitReleaseSigning) {
            create("stableRelease") {
                storeFile = File(orbitReleaseStoreFile!!)
                storePassword = orbitReleaseStorePassword
                keyAlias = orbitReleaseKeyAlias
                keyPassword = orbitReleaseKeyPassword
            }
        }
    }

    buildTypes {
        getByName("debug") {
            applicationIdSuffix = ".meta"
            versionNameSuffix = "-Meta"
        }
        getByName("release") {
            isDebuggable = false
            isMinifyEnabled = false
            isShrinkResources = false
            if (hasOrbitReleaseSigning) {
                signingConfig = signingConfigs.getByName("stableRelease")
            }
        }
        // Non-debuggable release-equivalent, signed only for isolated local benchmarking.
        create("metaBenchmark") {
            initWith(getByName("release"))
            applicationIdSuffix = ".metabench"
            versionNameSuffix = "-MetaBenchmark"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
        create("queueRender") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".queuerender"
        }
        create("webviewFixture") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".webviewfixture"
            buildConfigField("boolean", "CS3_CANARY_BUILD", "false")
        }
        if (orbitIncomingRequestAndroidTest) {
            create("incomingRequestFixture") {
                initWith(getByName("debug"))
                applicationIdSuffix = ".debug"
                buildConfigField("boolean", "CS3_CANARY_BUILD", "false")
            }
        }
        if (orbitArchiveRecoveryAndroidTest) {
            create("archiveRecoveryFixture") {
                initWith(getByName("debug"))
                applicationIdSuffix = ".archivefixture"
            }
        }
        create("cs3Acceptance") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".cs3acceptance"
            buildConfigField("boolean", "CS3_CANARY_BUILD", "false")
            buildConfigField("boolean", "CS3_ACCEPTANCE_BUILD", "true")
        }
    }

    if (orbitLan37AndroidTest) {
        sourceSets.getByName("queueRender").manifest.srcFile("src/queueRenderLan37Manifest.xml")
    }

    buildFeatures { buildConfig = true }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        // No legacy dependency advisory suppressions: Android now requires API 26.
        baseline = file("lint-baseline.xml")
        // Android 17 target SDK adds a runtime LAN permission needed by network provider plugins.
        disable += "OldTargetApi"
    }
}

// Apply the updater-facing numeric version to the production release APK only;
// Debug and isolated fixture variants keep their existing development version.
androidComponents {
    beforeVariants(selector().all()) { variant ->
        if (orbitModernSecurityAndroidTest && variant.buildType != "queueRender") variant.enable = false
    }
    onVariants(selector().withBuildType("release")) { variant ->
        variant.lifecycleTasks.registerPreBuild(verifyOrbitReleaseSigningInputs)
        variant.outputs.forEach { output ->
            output.versionCode.set(orbitReleaseVersionCode)
            output.versionName.set(orbitReleaseVersionName)
        }
    }
}

// Meta-only in-process benchmark harness: AGP generates independent shrunk L8
// runtimes for the target and test APK. The instrumentation classloader can
// select the test runtime first, so trace both sets of DEX references when
// generating it. This changes only the instrumentation APK, not the target.
if (metaBenchmarkAndroidTest) {
    gradle.projectsEvaluated {
        val appL8 = tasks.named(
            "l8DexDesugarLibMetaBenchmark",
            com.android.build.gradle.internal.tasks.L8DexDesugarLibTask::class.java
        ).get()
        tasks.named(
            "l8DexDesugarLibMetaBenchmarkAndroidTest",
            com.android.build.gradle.internal.tasks.L8DexDesugarLibTask::class.java
        ).configure {
            dexFiles.from(appL8.dexFiles)
            dependsOn(appL8)
        }
    }
}
