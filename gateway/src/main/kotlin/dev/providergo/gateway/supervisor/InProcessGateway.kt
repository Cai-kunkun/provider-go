package dev.providergo.gateway.supervisor

import dev.providergo.core.AppInfo
import dev.providergo.core.credentials.CredentialStoreFactory
import dev.providergo.core.platform.AppPaths
import dev.providergo.database.DatabaseFactory
import dev.providergo.gateway.CREDENTIAL_SERVICE
import dev.providergo.gateway.GatewayDependencies
import dev.providergo.gateway.InstanceInfo
import dev.providergo.gateway.InstanceStore
import dev.providergo.gateway.installGateway
import dev.providergo.gateway.proxy.StoreSnapshotProvider
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import java.nio.file.Path
import org.slf4j.LoggerFactory

/**
 * Runs the gateway inside the current JVM.
 *
 * Used when the application is a jpackage image: the bundled runtime has no
 * `bin/java` and the native launcher cannot reliably fork a second JVM. The
 * gateway is still independent of the window (it is stopped only on explicit
 * Quit), and it publishes the same instance file a separate process would.
 */
public object InProcessGateway {
    private val log = LoggerFactory.getLogger(InProcessGateway::class.java)

    /** Handle to a running in-process gateway. */
    public fun interface Handle {
        public fun stop()
    }

    /** A started gateway plus its lifecycle handle. */
    public data class Started(
        public val info: InstanceInfo,
        public val handle: Handle,
    )

    /**
     * Starts the gateway on [host]:[port] and returns once it is listening.
     *
     * @throws IllegalStateException if the server cannot be started.
     */
    public fun run(host: String, port: Int, instanceFile: Path, dataDir: Path?): Started {
        val paths = AppPaths.resolve().ensureDirectories()
        val effectiveDataDir = (dataDir ?: paths.dataDir).also { java.nio.file.Files.createDirectories(it) }

        val store = DatabaseFactory.open(effectiveDataDir.resolve("database").resolve("provider-go.db"))
        val credentials = CredentialStoreFactory.create(effectiveDataDir.resolve("secrets"))
        val token = InstanceStore.newToken()
        val instance = InstanceInfo(
            host = host,
            port = port,
            token = token,
            pid = ProcessHandle.current().pid(),
            version = AppInfo.VERSION,
        )

        val server = embeddedServer(Netty, port = port, host = host) {
            installGateway(
                GatewayDependencies(
                    snapshotProvider = StoreSnapshotProvider(store),
                    credentials = credentials,
                    credentialService = CREDENTIAL_SERVICE,
                    instance = instance,
                    settings = { store.settings.load() },
                ),
            )
        }
        server.start(wait = false)

        runCatching { InstanceStore(instanceFile).write(instance) }
            .onFailure { log.warn("Could not publish the instance file", it) }

        log.info("In-process gateway listening on {}", instance.baseUrl)
        return Started(
            info = instance,
            handle = Handle {
                runCatching { server.stop(gracePeriodMillis = 1_000, timeoutMillis = 3_000) }
                runCatching { store.close() }
            },
        )
    }
}
