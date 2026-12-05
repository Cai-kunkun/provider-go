package dev.providergo.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toPainter
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.isTraySupported
import androidx.compose.ui.window.rememberTrayState
import androidx.compose.ui.window.rememberWindowState
import dev.providergo.core.AppInfo
import dev.providergo.core.platform.AppPaths
import dev.providergo.core.settings.AppSettings
import dev.providergo.core.settings.ThemeMode
import dev.providergo.desktop.state.AppState
import dev.providergo.desktop.i18n.LocalStrings
import dev.providergo.desktop.i18n.stringsFor
import dev.providergo.desktop.theme.ProviderGoTheme
import dev.providergo.desktop.ui.AppRoot
import dev.providergo.gateway.supervisor.GatewayState
import dev.providergo.gateway.supervisor.GatewaySupervisor
import java.awt.Color
import java.awt.GraphicsEnvironment
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import kotlin.system.exitProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Desktop entry point.
 *
 * The gateway runs in its own JVM process managed by [GatewaySupervisor], so
 * closing this window never stops it and relaunching the app reconnects to the
 * already-running instance (discovered via the instance file).
 *
 * When packaged by jpackage there is no separate `bin/java`, so the supervisor
 * re-invokes this same executable with `--gateway`; that branch delegates to the
 * headless gateway entry point.
 */
public fun main(argv: Array<String>) {
    // The packaged launcher re-invokes this executable with --gateway to host the
    // gateway as a separate process; handle that before the CLI dispatch.
    if (argv.firstOrNull() == "--gateway") {
        dev.providergo.gateway.main(argv.drop(1).toTypedArray())
        return
    }
    kotlin.system.exitProcess(dev.providergo.desktop.cli.Cli.run(argv))
}

/**
 * Starts the desktop application in the current JVM.
 *
 * Called by [dev.providergo.desktop.cli.Cli] for the default `provider-go`
 * invocation, so `provider-go` on a terminal starts the GUI and, through the
 * supervisor, the gateway.
 */
internal fun runDesktop() {
    val paths = AppPaths.resolve().ensureDirectories()
    val appState = AppState.open(paths)
    val supervisor = GatewaySupervisor(instanceFile = appState.instanceFile)

    // Mirror supervisor state into AppState so composables can observe it.
    val mirror = kotlinx.coroutines.CoroutineScope(Dispatchers.Default + kotlinx.coroutines.SupervisorJob())
    mirror.launch { supervisor.state.collect { appState.publishGatewayState(it) } }

    // Deliberately NO shutdown hook that stops the gateway.
    //
    // The gateway must outlive the GUI. A shutdown hook runs on every JVM exit —
    // window close, SIGTERM, a terminal going away — and calling stop() there was
    // exactly what killed the gateway when the window closed. The gateway is only
    // stopped by the explicit Quit action, or by running the `provider-go stop`
    // helper from a terminal.
    Runtime.getRuntime().addShutdownHook(
        Thread {
            // Close only the GUI's own database handle; leave the gateway running.
            runCatching { appState.close() }
        },
    )

    if (GraphicsEnvironment.isHeadless()) {
        println("No display detected; starting gateway only.")
        runBlocking {
            supervisor.start(
                host = appState.settings.value.gatewayHost,
                port = appState.settings.value.gatewayPort,
                autoStartDataDir = paths.dataDir,
            )
        }
        runBlocking { kotlinx.coroutines.awaitCancellation() }
        return
    }

    application {
        var windowVisible by remember { mutableStateOf(true) }
        var settings by remember { mutableStateOf(appState.settings.value) }
        val gatewayState by appState.gateway.collectAsState()
        val trayAvailable = isTraySupported
        val windowState = rememberWindowState(width = 1280.dp, height = 820.dp)
        val scope = rememberCoroutineScope()

        val isDark = when (settings.theme) {
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
            ThemeMode.SYSTEM -> !isSystemDark()
        }

        LaunchedEffect(Unit) {
            appState.refresh()
            appState.settings.collect { settings = it }
        }

        LaunchedEffect(Unit) {
            if (appState.settings.value.autoStartGateway) {
                supervisor.start(
                    host = appState.settings.value.gatewayHost,
                    port = appState.settings.value.gatewayPort,
                    autoStartDataDir = paths.dataDir,
                )
            }
        }

        // Quitting the UI does not stop the gateway: it is a service that is
        // expected to keep serving agent tools. Stopping it is an explicit action,
        // available from the Gateway page or `provider-go stop`.
        fun quitUi() {
            windowVisible = false
            appState.close()
            exitApplication()
        }

        Window(
            onCloseRequest = {
                // Never stop the gateway here; the window is just a view.
                if (trayAvailable) {
                    windowVisible = false
                } else {
                    windowState.isMinimized = true
                }
            },
            state = windowState,
            visible = windowVisible,
            title = AppInfo.NAME,
        ) {
            ProviderGoTheme(darkTheme = isDark, seedColor = settings.seedColor) {
                androidx.compose.runtime.CompositionLocalProvider(
                    LocalStrings provides stringsFor(settings.language),
                ) {
                AppRoot(
                    state = appState,
                    supervisor = supervisor,
                    gatewayState = gatewayState,
                    settings = settings,
                    isDarkTheme = isDark,
                    onSettingsChange = { updated: AppSettings ->
                        scope.launch { appState.saveSettings(updated) }
                    },
                    onQuit = ::quitUi,
                )
                }
            }
        }

        if (trayAvailable) {
            Tray(
                icon = remember { providerGoIcon().toPainter() },
                state = rememberTrayState(),
                tooltip = AppInfo.NAME,
                onAction = { windowVisible = true },
                menu = {
                    Item("Show window", onClick = { windowVisible = true })
                    Separator()
                    Item("Quit ${AppInfo.NAME}", onClick = ::quitUi)
                },
            )
        }
    }

    // The composition has ended. The gateway is deliberately left running: it is a
    // separate process (or was started deliberately) and must survive the window.
    // Only the explicit Quit action above stops it.
    appState.close()
}

private fun isSystemDark(): Boolean {
    val value = System.getenv("PROVIDER_GO_THEME")
    if (value.equals("dark", ignoreCase = true)) return true
    if (value.equals("light", ignoreCase = true)) return false
    return true
}

/** Draws a simple app icon so the tray entry does not depend on bundled assets. */
private fun providerGoIcon(size: Int = 64): BufferedImage {
    val image = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
    val graphics = image.createGraphics()
    try {
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        graphics.color = Color(0x49, 0x56, 0xA3)
        graphics.fillRoundRect(0, 0, size, size, size / 4, size / 4)
        graphics.color = Color.WHITE
        val inset = size / 4
        val bar = size / 8
        graphics.fillRoundRect(inset, size / 2 - bar / 2, size - inset * 2, bar, bar, bar)
        graphics.fillOval(size / 2 - bar, size / 2 - bar, bar * 2, bar * 2)
    } finally {
        graphics.dispose()
    }
    return image
}
