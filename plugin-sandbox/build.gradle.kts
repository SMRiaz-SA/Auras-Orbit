plugins {
    kotlin("jvm")
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile> {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
    }
}

dependencies {
    // Needs library to know what a plugin is
    implementation(project(":library"))
    implementation(project(":plugin-runtime"))
    implementation(project(":android-stubs"))

    // Needs desktop-app to scan your Android stubs
    implementation(project(":desktop-app"))
    implementation(project(":common"))
    implementation(project(":player-abstraction"))
    implementation(libs.bcprov)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // ASM for bytecode analysis
    implementation(libs.asm)
    implementation(libs.asm.tree)
    implementation(libs.asm.commons)

    // JSON and Coroutines
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin:2.18.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")

    // For command line arguments (optional, but good for testers)
    implementation("com.github.ajalt.clikt:clikt:4.2.2")
}

application {
    mainClass.set("PluginTesterKt")
}

tasks.named<JavaExec>("run") {
    val pluginPath = providers.gradleProperty("pluginPath")
    if (pluginPath.isPresent) {
        args = listOf(pluginPath.get())
    } else if (project.hasProperty("args")) {
        args = listOf(project.property("args") as String)
    }
}

tasks.register<JavaExec>("runFetcher") {
    group = "application"
    description = "Runs the RepoFetcher script to download plugins."
    mainClass.set("RepoFetcherKt")
    classpath = sourceSets["main"].runtimeClasspath

    // Pass along arguments
    if (project.hasProperty("args")) {
        args(project.property("args") as String)
    }
}

/** Offline static compatibility laboratory: no plugin execution or provider network requests. */
tasks.register<JavaExec>("runCompatibilityLab") {
    group = "verification"
    description = "Assesses local plugin packages and writes a static compatibility JSON report."
    mainClass.set("CompatibilityLabKt")
    classpath = sourceSets["main"].runtimeClasspath
    val inputsFile = providers.gradleProperty("compatibilityInputs")
    val report = layout.buildDirectory.file("reports/plugin-compatibility/report.json")
    doFirst {
        require(inputsFile.isPresent) { "Set -PcompatibilityInputs to a UTF-8 file of absolute package paths, one per line." }
        args(file(inputsFile.get()).absolutePath, report.get().asFile.absolutePath)
    }
}
