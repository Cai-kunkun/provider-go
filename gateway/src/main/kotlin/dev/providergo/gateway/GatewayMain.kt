package dev.providergo.gateway

import dev.providergo.core.AppInfo
import dev.providergo.core.credentials.CredentialStore
import dev.providergo.core.credentials.CredentialStoreFactory
import dev.providergo.core.platform.AppPaths
import dev.providergo.core.settings.AppSettings
import dev.providergo.database.DatabaseFactory
import dev.providergo.database.ProviderGoStore
import dev.providergo.gateway.proxy.StoreSnapshotProvider
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory

/** Parsed command line for the gateway process. */
public data class GatewayArgs(
    public val host: String,
    public val port: Int,
    public val instanceFile: Path,
    public val dataDir: Path,
    public val settings: AppSettings,
) {
    public companion object {
        /**
         * Parses positional `host port` plus flags:
         * `--instance-file <path>`, `--data-dir <path>`, `--settings <json>`.
         */
        public fun parse(args: Array<String>, defaultInstanceFile: Path): GatewayArgs {
            val positional = args.filterNot { it.startsWith("--") }
            val flags = args.toList()
            fun flagValue(name: String): String? {
                val index = flags.indexOf(name)
                return if (index >= 0 && index + 1 < flags.size) flags[index + 1] else null
            }
            val settings = AppSettings.from(
                host = positional.getOrNull(0) ?: System.getenv("PROVIDER_GO_GATEWAY_HOST"),
                port = positional.getOrNull(1) ?: System.getenv("PROVIDER_GO_GATEWAY_PORT"),
            )
            return GatewayArgs(
                host = settings.gatewayHost,
                port = settings.gatewayPort,
                instanceFile = flagValue("--instance-file")?.let(Path::of) ?: defaultInstanceFile,
                dataDir = flagValue("--data-dir")?.let(Path::of) ?: AppPaths.resolve().dataDir,
                settings = settings,
            )
        }
    }
}

/**
 * Headless entry point for the gateway.
 *
 * Writes an instance file (host/port/management token/pid) once listening, so a
 * GUI can discover and reconnect to this process.
 */
public fun main(args: Array<String>) {
    val logger = LoggerFactory.getLogger("dev.providergo.gateway.GatewayMain")
    val paths = AppPaths.resolve().ensureDirectories()
    val parsed = GatewayArgs.parse(args, defaultInstanceFile = paths.dataDir.resolve("gateway-instance.json"))
    val dataDir = parsed.dataDir.apply { java.nio.file.Files.createDirectories(this) }
        .takeIf { java.nio.file.Files.isDirectory(it) } ?: paths.dataDir

    val instanceStore = InstanceStore(parsed.instanceFile)
    val token = InstanceStore.newToken()

    val store: ProviderGoStore = DatabaseFactory.open(dataDir.resolve("database").resolve("provider-go.db"))
    // Credentials live beside the database so --data-dir moves the whole profile.
    val credentials: CredentialStore = CredentialStoreFactory.create(dataDir.resolve("secrets"))

    val instance = InstanceInfo(
        host = parsed.host,
        port = parsed.port,
        token = token,
        pid = ProcessHandle.current().pid(),
        version = AppInfo.VERSION,
    )

    val server = embeddedServer(Netty, port = parsed.port, host = parsed.host) {
        installGateway(
            GatewayDependencies(
                snapshotProvider = StoreSnapshotProvider(
                    store = store,
                    signedIn = { channel ->
                        runCatching {
                            credentials.get(
                                CREDENTIAL_SERVICE,
                                dev.providergo.core.freemodel.FreeChannel.credentialAccount(channel.id),
                            )
                        }.getOrNull()?.isNotBlank() == true
                    },
                ),
                credentials = credentials,
                credentialService = CREDENTIAL_SERVICE,
                instance = instance,
                settings = { store.settings.load() },
            ),
        )
    }

    val keepAlive = CountDownLatch(1)
    Runtime.getRuntime().addShutdownHook(
        Thread {
            logger.info("Shutdown signal received")
            runCatching { server.stop(1_000, 3_000) }
            instanceStore.delete()
            runCatching { store.close() }
            keepAlive.countDown()
            logger.info("Gateway stopped")
        },
    )

    try {
        server.start(wait = false)
        instanceStore.write(instance)
        logger.info("Gateway listening on {} (pid {})", instance.baseUrl, instance.pid)
        logger.info("Credential backend: {}", credentials.backendName)
    } catch (error: Exception) {
        logger.error("Failed to start gateway", error)
        runCatching { instanceStore.delete() }
        kotlin.system.exitProcess(1)
    }

    keepAlive.await()
}
