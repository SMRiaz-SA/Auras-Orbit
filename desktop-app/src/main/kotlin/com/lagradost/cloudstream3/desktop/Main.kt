@file:OptIn(com.lagradost.cloudstream3.Prerelease::class, com.lagradost.cloudstream3.UnsafeSSL::class, androidx.compose.animation.ExperimentalAnimationApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.lagradost.cloudstream3.desktop

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.arkivanov.decompose.DefaultComponentContext
import com.arkivanov.essenty.lifecycle.LifecycleRegistry
import com.arkivanov.essenty.lifecycle.destroy
import com.arkivanov.essenty.lifecycle.resume
import com.lagradost.cloudstream3.desktop.init.initCoil
import com.lagradost.cloudstream3.desktop.init.initCrashHandler
import com.lagradost.cloudstream3.desktop.init.initNetwork
import com.lagradost.cloudstream3.desktop.init.initPlugins
import com.lagradost.cloudstream3.desktop.init.initProviders
import com.lagradost.cloudstream3.desktop.init.initProxy
import com.lagradost.cloudstream3.desktop.init.initSecurity
import com.lagradost.cloudstream3.desktop.init.initWindowsEnvironment
import com.lagradost.cloudstream3.desktop.init.launchAutoUpdater
import com.lagradost.cloudstream3.desktop.init.launchPeriodicPluginUpdater
import com.lagradost.cloudstream3.desktop.init.rememberFullscreenHelper
import com.lagradost.cloudstream3.desktop.init.setupWindowBackgroundAndListeners
import com.lagradost.cloudstream3.desktop.player.ShaderManager
import com.lagradost.cloudstream3.desktop.resources.Res
import com.lagradost.cloudstream3.desktop.resources.app_icon_small
import com.lagradost.cloudstream3.desktop.ui.CloudstreamApp
import com.lagradost.cloudstream3.desktop.ui.LocalFullscreenController
import com.lagradost.cloudstream3.desktop.ui.navigation.DefaultRootComponent
import com.lagradost.common.logging.AppLogger
import com.lagradost.common.platform.PlatformPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import java.awt.Toolkit

/**
 * Single unified entry point for Auras Orbit.
 */
fun main(args: Array<String> = emptyArray()) {
    if (args.firstOrNull() == com.lagradost.cloudstream3.desktop.reset.FactoryResetWorker.MODE) {
        val complete = com.lagradost.cloudstream3.desktop.reset.FactoryResetWorker.run(args.drop(1).toTypedArray())
        kotlin.system.exitProcess(if (complete) 0 else 1)
    }

    if (args.firstOrNull() == "--auras-dex-conversion-worker") {
        com.lagradost.runtime.loader.DexConversionWorker.main(args.drop(1).toTypedArray())
        return
    }

    if (args.firstOrNull() == "--auras-plugin-worker") {
        com.lagradost.cloudstream3.desktop.pluginworker.PluginProviderWorkerMain.run(args.drop(1).toTypedArray())
        // Worker RPC and owned browser cleanup are finished. Do not let
        // abandoned plugin-owned non-daemon threads hold the child alive.
        kotlin.system.exitProcess(0)
    }

    try {
        com.lagradost.cloudstream3.desktop.reset.AppDataLifecycle.enterApplication()?.let { warning ->
            javax.swing.JOptionPane.showMessageDialog(null, warning, "Auras Orbit", javax.swing.JOptionPane.WARNING_MESSAGE)
        }
    } catch (failure: Exception) {
        val message = failure.message ?: "Application data is unavailable"
        System.err.println(message)
        runCatching {
            javax.swing.JOptionPane.showMessageDialog(null, message, "Auras Orbit", javax.swing.JOptionPane.ERROR_MESSAGE)
        }
        kotlin.system.exitProcess(1)
    }

    System.setProperty("auras.logs.dir", PlatformPaths.logsDir.absolutePath.replace('\\', '/'))
    initCrashHandler()
    initWindowsEnvironment()

    AppLogger.i("Launching Auras Orbit...")
    AppLogger.i("Platform: ${PlatformPaths.currentOS}")
    AppLogger.i("App data directory: ${PlatformPaths.appDataDir.absolutePath}")

    ShaderManager.extractBundledShaders()
    com.lagradost.cloudstream3.desktop.ui.theme.CustomFontManager.extractBundledFonts()
    com.lagradost.cloudstream3.desktop.player.webview.NativePlayerBridge.preloadAsync()
    com.lagradost.cloudstream3.desktop.discord.DiscordRpcManager.init()

    // Initialize SQLite Database, Profiles, AppearanceConfig & MetadataConfig synchronously before Compose starts
    com.lagradost.common.storage.DesktopDataStore.init()
    com.lagradost.cloudstream3.desktop.profile.ProfileManager.init()
    com.lagradost.cloudstream3.desktop.ui.theme.AppearanceConfig.reloadFromDataStore()
    com.lagradost.cloudstream3.desktop.metadata.MetadataConfig.reloadFromDataStore()

    // Pre-warm theme presets, search indexes, and custom font cache on background thread
    kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
        com.lagradost.cloudstream3.desktop.ui.theme.CustomFontManager.getAvailableFonts()
        com.lagradost.cloudstream3.desktop.ui.theme.BuiltInPresets.presets.size
        com.lagradost.cloudstream3.desktop.ui.screens.settings.SettingsSearchIndex.searchIndex.size
    }

    Runtime.getRuntime().addShutdownHook(
        Thread {
            com.lagradost.cloudstream3.desktop.pluginworker.PluginProviderWorkerRegistry.closeAll()
            com.lagradost.cloudstream3.desktop.discord.DiscordRpcManager.shutdown()
        },
    )

    application {
        initCoil()
        launchPeriodicPluginUpdater()

        val screenSize = Toolkit.getDefaultToolkit().screenSize
        val windowWidth = (screenSize.width * 0.7).toInt().coerceAtLeast(1000).dp
        val windowHeight = (screenSize.height * 0.7).toInt().coerceAtLeast(700).dp
        val state = rememberWindowState(
            width = windowWidth,
            height = windowHeight,
            position = WindowPosition.Aligned(Alignment.Center),
            placement = WindowPlacement.Maximized,
        )

        val fullscreenHelper = rememberFullscreenHelper()
        val isPipMode by com.lagradost.cloudstream3.desktop.ui.PipState.isPipMode.collectAsState()

        Window(
            onCloseRequest = {
                com.lagradost.cloudstream3.desktop.discord.DiscordRpcManager.shutdown()
                exitApplication()
            },
            title = "Auras Orbit",
            state = state,
            icon = painterResource(Res.drawable.app_icon_small),
            onKeyEvent = fullscreenHelper.onKeyEvent,
        ) {
            LaunchedEffect(isPipMode) {
                com.lagradost.cloudstream3.desktop.init.setNativePipMode(window, isPipMode)
            }

            window.minimumSize = if (isPipMode) java.awt.Dimension(280, 180) else java.awt.Dimension(980, 640)
            fullscreenHelper.attachToWindow(window)
            setupWindowBackgroundAndListeners(fullscreenHelper.controller)
            CompositionLocalProvider(
                com.lagradost.cloudstream3.desktop.ui.LocalWindowState provides state,
                LocalFullscreenController provides fullscreenHelper.controller,
                com.lagradost.cloudstream3.desktop.ui.LocalComposeWindow provides window,
            ) {
                var isAppReady by remember { mutableStateOf(false) }

                LaunchedEffect(Unit) {
                    launch(Dispatchers.IO) {
                        val proxyJob = async { initProxy() }

                        // Strict dependency: Security (DataStore, Conscrypt) must init first
                        initSecurity()

                        // Network and Providers can initialize simultaneously
                        val networkJob = async { initNetwork() }
                        val providersJob = async { initProviders() }

                        networkJob.await()
                        providersJob.await()

                        // Plugins require network and providers to be ready
                        initPlugins()

                        // API and Repository init can run simultaneously
                        val repoJob = async { com.lagradost.cloudstream3.desktop.repo.DesktopRepositoryManager.initialize() }
                        val apiJob = async { com.lagradost.cloudstream3.APIHolder.initAll() }

                        repoJob.await()
                        apiJob.await()
                        com.lagradost.cloudstream3.desktop.pluginworker.PluginProviderWorkerRegistry.applyProviderOverrides()
                        proxyJob.await()

                        // Pre-warm settings and appearance classes in background
                        try {
                            Class.forName("com.lagradost.cloudstream3.desktop.ui.screens.settings.SettingsSession")
                            Class.forName("com.lagradost.cloudstream3.desktop.ui.screens.settings.AppearanceConfig")
                        } catch (_: Throwable) {}
                    }.join()

                    isAppReady = true

                    // Run updates in the background so they don't block the UI if the network is down or slow
                    launch(Dispatchers.IO) {
                        launchAutoUpdater()
                        try {
                            com.lagradost.cloudstream3.desktop.updates.UnifiedUpdateManager.checkAllUpdates()
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            com.lagradost.common.logging.AppLogger.e(
                                "Startup update checks failed; continuing without update results",
                                error,
                            )
                        }
                    }
                }

                Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
                    Crossfade<Boolean>(
                        targetState = isAppReady,
                        animationSpec = tween(500),
                    ) { ready ->
                        if (ready) {
                            val (root, rootLifecycle) = remember {
                                val lifecycle = LifecycleRegistry()
                                lifecycle.resume() // Start it immediately
                                Pair(DefaultRootComponent(DefaultComponentContext(lifecycle)), lifecycle)
                            }

                            DisposableEffect(rootLifecycle) {
                                onDispose {
                                    rootLifecycle.destroy()
                                }
                            }

                            Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
                                CloudstreamApp(rootComponent = root)
                            }
                        } else {
                            com.lagradost.cloudstream3.desktop.ui.components.AppStartupSplashScreen()
                        }
                    }
                }
            }
        }
    }
}
