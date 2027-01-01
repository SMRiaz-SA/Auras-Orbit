import org.gradle.api.tasks.Copy
import java.security.MessageDigest

plugins {
    kotlin("jvm")
    id("org.jetbrains.compose") version "1.13.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
    alias(libs.plugins.kotlin.serialization)
}

val appVersion =
    providers.gradleProperty("APP_VERSION").orNull
        ?.takeIf(String::isNotBlank)
        ?: error("APP_VERSION must be set in the root gradle.properties file.")
require(appVersion.matches(Regex("\\d+(?:\\.\\d+){2,3}"))) {
    "APP_VERSION must contain three or four numeric components: $appVersion"
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

sourceSets {
    main {
        java.srcDirs("src/main/java")
    }
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile> {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
    }
}

configurations.all {
    exclude(group = "org.slf4j", module = "slf4j-simple")
}

dependencies {
    // CloudStream Library (KMP, JVM target)
    // Contains: MainAPI, extractors, metaproviders, WebViewResolver (JVM actual), etc.
    implementation(project(":library"))
    implementation(libs.kotlinx.serialization.json)

    // ASM Bytecode Scanner
    implementation(libs.asm)
    implementation(libs.asm.tree)

    // Android Stubs
    implementation(project(":android-stubs"))

    implementation(project(":plugin-runtime"))
    implementation(project(":player-abstraction"))
    implementation(project(":common"))

    // HTTP
    implementation(libs.nicehttp)
    implementation(libs.newpipeextractor)
    implementation(libs.desktopOkhttp)
    implementation(libs.desktopOkhttpDns)

    // JSON
    implementation(libs.desktopGson) // Required for plugins using JsonParser.parseString (matches Android app)
    implementation(libs.desktopJackson)
    implementation(kotlin("reflect")) // Required for Jackson to deserialize plugin Kotlin data classes
    implementation(libs.json) // Required for plugins using org.json (natively included on Android)

    // Coroutines (swing provides Dispatchers.Main on desktop JVM)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.desktopCoroutinesSwing)

    // Desktop counterpart of Android's WebView system (now native CDP).
    // Android's built-in AES-GCM crypto is not available on desktop JVM.
    implementation(libs.bcprov)
    implementation("org.conscrypt:conscrypt-openjdk-uber:2.10.0")

    // JNA for MPV
    implementation(libs.jna)
    implementation(libs.jna.platform)

    // Compose Desktop UI
    implementation(compose.desktop.currentOs)
    implementation(libs.desktopMaterial3) // Match the existing Compose plugin alias.
    implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
    implementation(libs.desktopComposeUi)
    implementation(libs.desktopComposeFoundation)
    implementation(libs.desktopComposeResources)
    implementation("dev.chrisbanes.haze:haze:1.3.1")

    // Decompose Navigation
    implementation(libs.decompose)
    implementation(libs.decompose.extensions.compose)

    // Image loading
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.coil.svg)

    // Logging
    implementation(libs.slf4j.api)
    implementation(libs.desktopLogback)

    testImplementation(kotlin("test"))

    // SQLDelight
    implementation(libs.sqldelight.sqlite.driver)
    implementation(libs.sqldelight.coroutines.extensions)
}

compose.resources {
    packageOfResClass = "com.lagradost.cloudstream3.desktop.resources"
}

// Compose Desktop application configuration
compose.desktop {
    application {
        mainClass = "com.lagradost.cloudstream3.desktop.MainKt"
        jvmArgs +=
            listOf(
                // StreamPlay-sized DEX files need more than the JVM's default 25% RAM cap to translate.
                "-XX:MaxRAMPercentage=35.0",
                "-Djava.net.preferIPv6Addresses=true",
                "-Djava.library.path=\$APPDIR/resources/jni",
                "-Djna.library.path=\$APPDIR/resources/mpv",
                "-Dcloudstream.version=$appVersion",
                "-Dfile.encoding=UTF-8",
            )
        buildTypes.release.proguard {
            isEnabled.set(false)
        }

        nativeDistributions {
            // Inno Setup (installer/setup.iss) handles packaging — no native installer format needed here
            packageName = "Auras-Orbit"
            // APP_VERSION is validated as a numeric stable version above.
            packageVersion = appVersion
            description = "Auras Orbit open-source desktop client"
            vendor = "Auras Prime Dynamics"
            includeAllModules = false
            modules(
                "java.base",
                "java.desktop",
                "java.instrument",
                "java.logging",
                "java.management",
                "java.naming",
                "java.net.http",
                "java.prefs",
                "java.scripting",
                "java.sql",
                "java.xml",
                "jdk.dynalink",
                "jdk.unsupported", // Required by JNA & Coroutines Unsafe
                "jdk.crypto.ec", // Required for HTTPS
                "jdk.crypto.cryptoki",
                "jdk.crypto.mscapi", // Required on Windows for some HTTPS cert verifications
                "jdk.management",
                "jdk.charsets", // Required to decode some foreign websites
                "jdk.zipfs", // Required by dex2jar for JAR generation
                "java.compiler", // Required by Rhino JS compiler
                "jdk.compiler", // Required by Rhino JS compiler
                "jdk.localedata", // Required by Rhino JS Date functions
            )
            appResourcesRootDir.set(project.layout.buildDirectory.dir("generated/appResources"))

            windows {
                iconFile.set(project.file("src/main/resources/app_icon.ico"))
                menuGroup = "Auras Orbit"
                upgradeUuid = "d7e9b04f-723a-4467-84df-fcf470c1ae02"
                shortcut = true // Creates a Desktop shortcut during install
                perUserInstall = true // Installs per-user, avoids needing admin rights
            }
        }
    }
}

tasks.matching { it.name == "run" }.configureEach {
    dependsOn("prepareRuntimeResources")
    val runTask = this as JavaExec
    runTask.jvmArgs(
        "-Djna.library.path=${project.file("appResources/windows/mpv").absolutePath}",
        "-Djava.library.path=${project.file("build/native/jni").absolutePath}",
        "-Dcompose.application.resources.dir=${layout.buildDirectory.dir("generated/appResources/windows").get().asFile.absolutePath}",
        "-Dcloudstream.version=$appVersion",
    )
}

val generateInstallerVersion by tasks.registering {
    val versionFile = layout.buildDirectory.file("generated/installer/version.iss").get().asFile
    inputs.property("APP_VERSION", appVersion)
    outputs.file(versionFile)
    doLast {
        versionFile.parentFile.mkdirs()
        versionFile.writeText("#define AppVersion \"$appVersion\"")
    }
}

tasks.named<Copy>("processResources") {
    dependsOn(generateInstallerVersion)
    from(project.rootProject.file("LICENSE")) {
        into("legal")
        rename { "LICENSE.txt" }
    }
    from(project.rootProject.file("NOTICE.md")) {
        into("legal")
        rename { "NOTICE.txt" }
    }
    from(project.rootProject.file("THIRD-PARTY-NOTICES.md")) {
        into("legal")
        rename { "THIRD-PARTY-NOTICES.txt" }
    }
}

tasks.register<Test>("nativeTest") {
    dependsOn("compileNativeBridge")
    dependsOn("prepareRuntimeResources")
    dependsOn("testControlsUrlPolicy")
    description = "Runs native MPV integration checks with bundled runtime libraries."
    group = "verification"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform { includeTags("native") }
    systemProperty("jna.library.path", project.file("appResources/windows/mpv").absolutePath)
    systemProperty("java.library.path", project.file("build/native/jni").absolutePath)
    systemProperty("compose.application.resources.dir", layout.buildDirectory.dir("generated/appResources/windows").get().asFile.absolutePath)
}

tasks.register<Exec>("testControlsUrlPolicy") {
    group = "verification"
    description = "Compiles and runs native WebView controls navigation policy checks."
    workingDir = rootProject.projectDir
    commandLine(
        "pwsh",
        "-NoProfile",
        "-File",
        project.file("src/test/cpp/run_controls_url_policy_tests.ps1").absolutePath,
    )
}

val compileNativeBridge by tasks.registering(Exec::class) {
    group = "build"
    workingDir = rootProject.projectDir
    inputs.file(rootProject.file("compile_jni.ps1"))
    inputs.file(rootProject.file(".github/scripts/fetch-native-toolchain.ps1"))
    inputs.dir("src/main/cpp")
    outputs.dir(layout.buildDirectory.dir("native/jni"))
    outputs.dir(layout.buildDirectory.dir("native/obj"))
    commandLine("pwsh", "-NoProfile", "-File", rootProject.file("compile_jni.ps1").absolutePath)
}

val compilePluginBrowserHosts by tasks.registering(Exec::class) {
    group = "build"
    workingDir = rootProject.projectDir
    inputs.file("src/main/cpp/windows/build_plugin_hosts.ps1")
    inputs.file("src/main/cpp/windows/plugin_inline_browser_host.cpp")
    inputs.file("src/main/cpp/windows/orbit_worker_host.cpp")
    inputs.file(rootProject.file(".github/scripts/fetch-native-toolchain.ps1"))
    inputs.dir("src/main/cpp/webview2/build/native/include")
    inputs.file("src/main/cpp/webview2/build/native/x64/WebView2Loader.dll")
    outputs.dir(layout.buildDirectory.dir("native/plugin-browser"))
    commandLine(
        "pwsh",
        "-NoProfile",
        "-File",
        project.file("src/main/cpp/windows/build_plugin_hosts.ps1").absolutePath,
        "-RepoRoot",
        rootProject.projectDir.absolutePath,
        "-OutputDirectory",
        layout.buildDirectory.dir("native/plugin-browser").get().asFile.absolutePath,
    )
}

// Keep in sync with .github/scripts/fetch-mpv.ps1 and THIRD-PARTY-NOTICES.md.
val verifyPinnedWindowsMpv by tasks.registering {
    val dll = project.file("appResources/windows/mpv/libmpv-2.dll")
    val expected = "0CDEA144D82472C0FA7B74E6184D30CBEA123D2BCAD9F4F8DEC9BDED4FCCB62A"
    inputs.property("expectedSha256", expected)
    inputs.files(dll)
    doLast {
        check(dll.isFile) {
            "Required pinned Windows MPV runtime is missing: $dll. Run .github/scripts/fetch-mpv.ps1 before packaging."
        }
        val digest = MessageDigest.getInstance("SHA-256")
        dll.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        val actual = digest.digest().joinToString("") { "%02X".format(it) }
        check(actual == expected) {
            "Windows MPV runtime SHA-256 mismatch: expected $expected, received $actual. Run .github/scripts/fetch-mpv.ps1 before packaging."
        }
    }
}

val prepareRuntimeResources by tasks.registering(Sync::class) {
    if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) {
        dependsOn(verifyPinnedWindowsMpv)
    }
    dependsOn(compilePluginBrowserHosts)
    from(layout.buildDirectory.dir("native/plugin-browser")) {
        into("windows/plugin-browser")
        include("OrbitInlineBrowserHost.exe", "OrbitWorkerHost.exe", "WebView2Loader.dll", "plugin-browser-build.json")
    }
    from(layout.buildDirectory.dir("native/torrserver")) {
        into("windows/torrserver")
        include("TorrServer-windows-amd64.exe", "TorrServer-build.json")
    }
    dependsOn(compileNativeBridge)
    from("appResources") { exclude("windows/jni/player_bridge.dll") }
    from(layout.buildDirectory.dir("native/jni")) { into("windows/jni") }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    into(layout.buildDirectory.dir("generated/appResources"))
}

val copyDistributionLegalNotices by tasks.registering(Copy::class) {
    val requiredFiles =
        listOf(
            rootProject.file("LICENSE"),
            rootProject.file("NOTICE.md"),
            rootProject.file("THIRD-PARTY-NOTICES.md"),
            rootProject.file("android-reference/LICENSE"),
            project.file("src/main/cpp/webview2/LICENSE.txt"),
            project.file("src/main/cpp/webview2/NOTICE.txt"),
            project.file("appResources/legal/mpv-LICENSE.GPL.txt"),
            project.file("appResources/legal/MPV-PROVENANCE.txt"),
        )
    inputs.files(requiredFiles)
    into(layout.buildDirectory.dir("compose/binaries/main/app/Auras-Orbit"))

    from(rootProject.file("LICENSE")) {
        into("legal")
        rename { "AURAS-ORBIT-LICENSE.txt" }
    }
    from(rootProject.file("NOTICE.md")) {
        into("legal")
        rename { "AURAS-ORBIT-NOTICE.txt" }
    }
    from(rootProject.file("THIRD-PARTY-NOTICES.md")) {
        into("legal")
        rename { "THIRD-PARTY-NOTICES.txt" }
    }
    from(rootProject.file("android-reference/LICENSE")) {
        into("legal")
        rename { "CLOUDSTREAM-UPSTREAM-LICENSE.txt" }
    }
    from(project.file("src/main/cpp/webview2/LICENSE.txt")) {
        into("legal")
        rename { "WEBVIEW2-SDK-LICENSE.txt" }
    }
    from(project.file("src/main/cpp/webview2/NOTICE.txt")) {
        into("legal")
        rename { "WEBVIEW2-SDK-NOTICE.txt" }
    }
    from(project.file("appResources/legal/mpv-LICENSE.GPL.txt")) {
        into("legal")
        rename { "MPV-LICENSE.GPL.txt" }
    }
    from(project.file("appResources/legal/MPV-PROVENANCE.txt")) {
        into("legal")
        rename { "MPV-PROVENANCE.txt" }
    }

    doFirst {
        val missing = requiredFiles.filterNot(File::isFile)
        check(missing.isEmpty()) {
            "Required distribution legal/provenance files are missing: ${missing.joinToString()}. Run .github/scripts/fetch-mpv.ps1 first."
        }
    }
}

tasks.matching { it.name == "createDistributable" || it.name == "prepareAppResources" }.configureEach {
    dependsOn(prepareRuntimeResources)
    if (name == "createDistributable") {
        // Compose's distributable task does not reliably fingerprint this generated
        // runtime-resource directory. Track it so a rebuilt JNI bridge cannot leave
        // a stale player_bridge.dll in an otherwise up-to-date app image.
        inputs.dir(layout.buildDirectory.dir("generated/appResources"))
        finalizedBy(copyDistributionLegalNotices)
    }
}

// Compose's implementation task owns the image outputs. Fingerprint the generated
// resources there as well so an incremental build includes updated native libraries.
tasks.matching { it.name == "createDistributableImpl" }.configureEach {
    dependsOn(prepareRuntimeResources)
    inputs.dir(layout.buildDirectory.dir("generated/appResources"))
}

tasks.named<Test>("test") {
    useJUnitPlatform {
        // Exclude integration tests that require native binaries (e.g. libmpv-2.dll)
        // Run them manually with: ./gradlew :desktop-app:nativeTest
        excludeTags("native")
    }
}

tasks.register<JavaExec>("runTestWebViewPlayer") {
    dependsOn(compileNativeBridge)
    mainClass.set("com.lagradost.cloudstream3.desktop.test.TestWebViewPlayerKt")
    classpath = sourceSets["main"].runtimeClasspath
    jvmArgs("-Djava.library.path=build/native/jni", "-Djna.library.path=appResources/windows/mpv")
}

tasks.register<JavaExec>("runTestMpvPlayer") {
    mainClass.set("com.lagradost.cloudstream3.desktop.test.TestMpvPlayerKt")
    classpath = sourceSets["main"].runtimeClasspath
    jvmArgs("-Djna.library.path=appResources/windows/mpv")
}

/** Explicit local native-browser fixture; never runs during a release or ordinary test task. */
tasks.register<JavaExec>("verifyInlineAndroidWebView") {
    group = "verification"
    description = "Runs the experimental Android inline WebView contract against a locally compiled browser host."
    dependsOn("testClasses")
    mainClass.set("com.lagradost.cloudstream3.desktop.pluginbrowser.InlineAndroidWebViewProof")
    classpath = sourceSets["test"].runtimeClasspath
    dependsOn(prepareRuntimeResources)
    val binaries =
        providers.gradleProperty("inlineBrowserHostDirectory").orElse(
            layout.buildDirectory.dir("generated/appResources/windows/plugin-browser").map { it.asFile.absolutePath },
        )
    doFirst {
        require(binaries.isPresent) { "Set -PinlineBrowserHostDirectory to the verified native host directory." }
        args(file(binaries.get()).absolutePath)
    }
}

/** Ordinary Android WebView ABI proof, only in an explicitly configured fixture JVM. */
tasks.register<JavaExec>("verifyOrdinaryWebView") {
    group = "verification"
    description = "Verifies ordinary WebView ABI and scoped inline browser ownership."
    dependsOn("testClasses")
    mainClass.set("com.lagradost.cloudstream3.desktop.pluginbrowser.OrdinaryWebViewProof")
    classpath = sourceSets["test"].runtimeClasspath
    dependsOn(prepareRuntimeResources)
    val binaries =
        providers.gradleProperty("inlineBrowserHostDirectory").orElse(
            layout.buildDirectory.dir("generated/appResources/windows/plugin-browser").map { it.asFile.absolutePath },
        )
    doFirst {
        require(binaries.isPresent) { "Set -PinlineBrowserHostDirectory to the verified native host directory." }
        args(file(binaries.get()).absolutePath)
    }
}
/** Explicit network development fixture; uses only a loopback HTTP server. */
tasks.register<JavaExec>("verifyNetworkWebView") {
    group = "verification"
    dependsOn("testClasses")
    mainClass.set("com.lagradost.cloudstream3.desktop.pluginbrowser.NetworkWebViewProof")
    classpath = sourceSets["test"].runtimeClasspath
    dependsOn(prepareRuntimeResources)
    val binaries =
        providers.gradleProperty("inlineBrowserHostDirectory").orElse(
            layout.buildDirectory.dir("generated/appResources/windows/plugin-browser").map { it.asFile.absolutePath },
        )
    doFirst {
        require(binaries.isPresent) { "Set -PinlineBrowserHostDirectory to the verified native host directory." }
        args(file(binaries.get()).absolutePath)
    }
}

/** Explicit packaged synthetic plugin against the ordinary worker protocol. */
tasks.register<JavaExec>("verifyBrowserWorkerIntegration") {
    group = "verification"
    dependsOn("testClasses")
    mainClass.set("com.lagradost.cloudstream3.desktop.pluginbrowser.BrowserWorkerIntegrationProof")
    classpath = sourceSets["test"].runtimeClasspath
    dependsOn(prepareRuntimeResources)
    val binaries =
        providers.gradleProperty("inlineBrowserHostDirectory").orElse(
            layout.buildDirectory.dir("generated/appResources/windows/plugin-browser").map { it.asFile.absolutePath },
        )
    doFirst {
        require(binaries.isPresent) { "Set -PinlineBrowserHostDirectory to the verified native host directory." }
        args(file(binaries.get()).absolutePath)
    }
}

/** Opt-in native browser validation through a long portable installation path. */
tasks.register<JavaExec>("verifyLongPathPluginInstall") {
    group = "verification"
    dependsOn("testClasses", prepareRuntimeResources)
    mainClass.set("com.lagradost.cloudstream3.desktop.repo.LongPathPluginInstallProof")
    classpath = sourceSets["test"].runtimeClasspath
    val binaries =
        providers.gradleProperty("inlineBrowserHostDirectory").orElse(
            layout.buildDirectory.dir("generated/appResources/windows/plugin-browser").map { it.asFile.absolutePath },
        )
    doFirst {
        args(file(binaries.get()).absolutePath)
    }
}

tasks.register<JavaExec>("verifyOriginalPluginBootstrap") {
    group = "verification"
    dependsOn("testClasses")
    mainClass.set("com.lagradost.cloudstream3.desktop.pluginbrowser.OriginalPluginBootstrapProof")
    classpath = sourceSets["test"].runtimeClasspath
    dependsOn(prepareRuntimeResources)
    val binaries =
        providers.gradleProperty("inlineBrowserHostDirectory").orElse(
            layout.buildDirectory.dir("generated/appResources/windows/plugin-browser").map { it.asFile.absolutePath },
        )
    val inputs = providers.gradleProperty("compatibilityInputs")
    val report = layout.buildDirectory.file("reports/original-plugin-bootstrap.json")
    doFirst {
        require(binaries.isPresent && inputs.isPresent)
        val output = report.get().asFile
        output.parentFile.mkdirs()
        args(file(binaries.get()).absolutePath, file(inputs.get()).absolutePath, output.absolutePath)
    }
}

tasks.register<JavaExec>("verifyJavaScriptBridge") {
    group = "verification"
    dependsOn("testClasses")
    mainClass.set("com.lagradost.cloudstream3.desktop.pluginbrowser.JavaScriptBridgeProof")
    classpath = sourceSets["test"].runtimeClasspath
    dependsOn(prepareRuntimeResources)
    val binaries =
        providers.gradleProperty("inlineBrowserHostDirectory").orElse(
            layout.buildDirectory.dir("generated/appResources/windows/plugin-browser").map { it.asFile.absolutePath },
        )
    doFirst {
        require(binaries.isPresent)
        args(file(binaries.get()).absolutePath)
    }
}

tasks.register<JavaExec>("verifyPluginCrashRecovery") {
    group = "verification"
    dependsOn("testClasses")
    mainClass.set("com.lagradost.cloudstream3.desktop.repo.PluginCrashRecoveryProof")
    classpath = sourceSets["test"].runtimeClasspath
}
tasks.register<JavaExec>("verifyWebResourceInterception") {
    group = "verification"
    dependsOn("testClasses")
    mainClass.set("com.lagradost.cloudstream3.desktop.pluginbrowser.WebResourceInterceptionProof")
    classpath = sourceSets["test"].runtimeClasspath
    dependsOn(prepareRuntimeResources)
    val binaries =
        providers.gradleProperty("inlineBrowserHostDirectory").orElse(
            layout.buildDirectory.dir("generated/appResources/windows/plugin-browser").map { it.asFile.absolutePath },
        )
    doFirst {
        require(binaries.isPresent)
        args(file(binaries.get()).absolutePath)
    }
}
tasks.register<JavaExec>("verifySharedBrowserProfile") {
    group = "verification"
    dependsOn("testClasses")
    mainClass.set("com.lagradost.cloudstream3.desktop.pluginbrowser.SharedBrowserProfileProof")
    classpath = sourceSets["test"].runtimeClasspath
    dependsOn(prepareRuntimeResources)
    val binaries =
        providers.gradleProperty("inlineBrowserHostDirectory").orElse(
            layout.buildDirectory.dir("generated/appResources/windows/plugin-browser").map { it.asFile.absolutePath },
        )
    doFirst {
        require(binaries.isPresent)
        args(file(binaries.get()).absolutePath)
    }
}
// Public CI fixtures require only the application-owned native resources, not
// the developer's private original-package corpus.
tasks.register<JavaExec>("verifySharedDataConsistency") {
    group = "verification"
    dependsOn("testClasses")
    mainClass.set("com.lagradost.cloudstream3.desktop.SharedDataConsistencyProof")
    classpath = sourceSets["test"].runtimeClasspath
}

val verifyNativePluginRuntime by tasks.registering(Exec::class) {
    group = "verification"
    dependsOn(prepareRuntimeResources)
    commandLine(
        "pwsh",
        "-NoProfile",
        "-File",
        project.file("src/test/cpp/verify_plugin_runtime_native.ps1").absolutePath,
        "-HostDirectory",
        layout.buildDirectory.dir("generated/appResources/windows/plugin-browser").get().asFile.absolutePath,
    )
}

val browserVerificationTasks =
    listOf(
        "verifyInlineAndroidWebView",
        "verifyOrdinaryWebView",
        "verifyNetworkWebView",
        "verifyBrowserWorkerIntegration",
        "verifyJavaScriptBridge",
        "verifyWebResourceInterception",
        "verifySharedBrowserProfile",
    )
tasks.register("verifyDesktopRuntime") {
    group = "verification"
    description = "Verifies desktop plugin/browser contracts, shared data and crash recovery using local fixtures."
    dependsOn(verifyNativePluginRuntime)
    dependsOn(browserVerificationTasks)
    dependsOn("verifyPluginCrashRecovery", "verifySharedDataConsistency", "verifyLongPathPluginInstall")
}
