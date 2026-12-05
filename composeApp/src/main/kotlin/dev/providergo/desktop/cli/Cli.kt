package dev.providergo.desktop.cli

import dev.providergo.core.platform.AppPaths
import dev.providergo.gateway.InstanceStore
import dev.providergo.gateway.supervisor.GatewayState
import dev.providergo.gateway.supervisor.GatewaySupervisor
import java.nio.file.Path
import kotlinx.coroutines.runBlocking

/**
 * Command-line surface for the `provider-go` launcher.
 *
 * Subcommands:
 * - (none) / `ui`     start the desktop UI; the gateway is spawned automatically
 * - `gateway`         run the gateway in the foreground (no UI)
 * - `status`          report whether a gateway instance is running
 * - `stop`            stop a running gateway instance
 *
 * The default form is what the launcher and the AUR package use.
 */
public object Cli {
    /** Runs the CLI and returns a process exit code. */
    public fun run(args: Array<String>): Int {
        val command = args.firstOrNull()?.lowercase()
        return when (command) {
            null, "ui", "start", "run" -> {
                // Hand control to the desktop entry point in the same JVM.
                dev.providergo.desktop.runDesktop()
                0
            }
            "gateway" -> {
                dev.providergo.gateway.main(args.drop(1).toTypedArray())
                0
            }
            "status" -> status()
            "stop" -> stop()
            "help", "--help", "-h" -> {
                printHelp()
                0
            }
            else -> {
                System.err.println("Unknown command: $command")
                printHelp()
                2
            }
        }
    }

    private fun status(): Int {
        val store = InstanceStore(instanceFile())
        val instance = store.read()
        if (instance == null) {
            println("gateway: not running (no instance file)")
            return 1
        }
        val reachable = runCatching {
            val url = java.net.URI("${instance.managementUrl}/health").toURL()
            val connection = url.openConnection() as java.net.HttpURLConnection
            connection.requestMethod = "GET"
            connection.setRequestProperty("Authorization", "Bearer ${instance.token}")
            connection.connectTimeout = 1500
            connection.readTimeout = 1500
            try {
                connection.responseCode == 200
            } finally {
                connection.disconnect()
            }
        }.getOrDefault(false)

        return if (reachable) {
            println("gateway: running at ${instance.baseUrl} (pid ${instance.pid})")
            0
        } else {
            println("gateway: stale instance file, not reachable at ${instance.baseUrl}")
            1
        }
    }

    private fun stop(): Int {
        @Suppress("SimplifyBooleanWithConstants")
        return runBlocking {
            stopBlocking()
        }
    }

    private suspend fun stopBlocking(): Int {
        val store = InstanceStore(instanceFile())
        val instance = store.read()
        if (instance == null) {
            println("gateway: not running")
            return 1
        }
        // Ask the gateway to terminate; it removes its own instance file on shutdown.
        val pid = instance.pid
        val killed = ProcessHandle.of(pid).map { handle ->
            handle.destroy()
            handle.onExit().orTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            true
        }.orElse(false)
        return if (killed) {
            println("gateway: stopped (pid $pid)")
            0
        } else {
            println("gateway: process $pid not found; removing stale instance file")
            store.delete()
            0
        }
    }

    private fun instanceFile(): Path = AppPaths.resolve().dataDir.resolve("gateway-instance.json")

    private fun printHelp() {
        println(
            """
            provider-go - manage AI providers and run a local gateway

            Usage:
              provider-go            start the desktop application (and gateway)
              provider-go gateway    run only the gateway, in the foreground
              provider-go status     show gateway status
              provider-go stop       stop a running gateway
              provider-go help       show this message
            """.trimIndent(),
        )
    }
}
