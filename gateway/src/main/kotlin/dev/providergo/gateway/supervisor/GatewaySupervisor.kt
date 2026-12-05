package dev.providergo.gateway.supervisor

import dev.providergo.gateway.InstanceInfo
import dev.providergo.gateway.InstanceStore
import java.io.File
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

/** Lifecycle state of the background gateway as seen by the supervisor. */
public sealed interface GatewayState {
    public data object Stopped : GatewayState
    public data object Starting : GatewayState
    public data class Running(
        val info: InstanceInfo,
        val owned: Boolean,
    ) : GatewayState

    public data class Failed(val message: String) : GatewayState
    public data object Stopping : GatewayState
}

/**
 * Manages a gateway that runs as its own process.
 *
 * Responsibilities:
 * - adopt an already-running gateway when its instance file is valid;
 * - spawn a new gateway process otherwise;
 * - monitor liveness and surface unexpected termination;
 * - stop the gateway on request (only if this supervisor owns the process).
 *
 * The gateway is never tied to the GUI process lifetime, so closing the window
 * leaves it running.
 */
public class GatewaySupervisor(
    private val instanceFile: Path,
    private val javaCommand: String = defaultJavaCommand(),
    private val classpath: String = System.getProperty("java.class.path"),
    private val mainClass: String = "dev.providergo.gateway.GatewayMainKt",
    private val extraArgs: List<String> = emptyList(),
    private val workingDirectory: File? = null,
) : AutoCloseable {
    private val log = LoggerFactory.getLogger(GatewaySupervisor::class.java)
    private val instanceStore = InstanceStore(instanceFile)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<GatewayState>(GatewayState.Stopped)
    public val state: StateFlow<GatewayState> = _state.asStateFlow()

    private var process: Process? = null
    private var monitorJob: Job? = null
    private var inProcess: InProcessGateway.Handle? = null

    /** Returns the running instance info, if any. */
    public fun current(): InstanceInfo? = (_state.value as? GatewayState.Running)?.info

    /**
     * Starts the gateway, or adopts one already running.
     *
     * @param host bind address
     * @param port bind port
     * @param autoStartDataDir data directory passed to the child process
     */
    public suspend fun start(
        host: String,
        port: Int,
        autoStartDataDir: Path? = null,
    ) {
        if (_state.value is GatewayState.Running) return
        _state.value = GatewayState.Starting

        // 1) Adopt an existing healthy gateway if the instance file is current.
        val existing = instanceStore.read()
        if (existing != null && isAlive(existing)) {
            log.info("Adopting running gateway at {}", existing.baseUrl)
            _state.value = GatewayState.Running(existing, owned = false)
            beginMonitoring()
            return
        }

        // 2) Spawn a new gateway process (or host it in-process when packaged).
        runCatching {
            instanceStore.delete()

            // `setsid` puts the child in a new session and process group, so signals
            // aimed at the GUI (Ctrl+C, terminal teardown) never reach the gateway.
            val baseCommand = buildCommand(host, port, autoStartDataDir)
            val command = resolveOnPath("setsid")?.let { listOf(it) + baseCommand } ?: baseCommand
            log.info("Spawning gateway: exe={} args={}", File(baseCommand.first()).name, baseCommand.size - 1)

            val logFile = gatewayLogFile()
            val builder = ProcessBuilder(command)
                .redirectErrorStream(true)
                // Write the child's output to a file rather than a pipe: if the GUI
                // exits, a pipe would close, the child would get SIGPIPE on its next
                // log write and die. A file keeps the gateway fully detached.
                .redirectOutput(ProcessBuilder.Redirect.appendTo(logFile))
                // PIPE + immediate close gives the child EOF on stdin without a
                // POSIX-only /dev/null path. (Redirect.DISCARD is output-only.)
                .redirectInput(ProcessBuilder.Redirect.PIPE)
            workingDirectory?.let(builder::directory)
            val spawned = builder.start()
            runCatching { spawned.outputStream.close() }

            process = spawned

            val info = awaitInstanceFile(spawned)
                ?: throw IllegalStateException(
                    "Gateway did not publish an instance file in time; see $logFile",
                )

            _state.value = GatewayState.Running(info, owned = true)
            beginMonitoring()
        }.onFailure { error ->
            log.error("Failed to start gateway", error)
            process?.destroyForcibly()
            process = null
            _state.value = GatewayState.Failed(error.message ?: "Gateway failed to start")
        }
    }

    /** Stops the owned gateway process; an adopted gateway is left untouched. */
    public suspend fun stop(force: Boolean = false) {
        val running = _state.value as? GatewayState.Running ?: return
        _state.value = GatewayState.Stopping
        monitorJob?.cancel()

        if (!running.owned && !force) {
            log.info("Gateway was adopted (not owned), leaving it running")
            _state.value = GatewayState.Stopped
            return
        }

        val child = process
        if (child != null) {
            child.destroy()
            withContext(Dispatchers.IO) {
                if (!child.waitFor(STOP_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    child.destroyForcibly()
                }
            }
        }
        inProcess?.let { handle ->
            runCatching { handle.stop() }
            inProcess = null
        }
        process = null
        instanceStore.delete()
        _state.value = GatewayState.Stopped
    }

    /** Stops and starts the gateway with the same parameters. */
    public suspend fun restart(host: String, port: Int, dataDir: Path?) {
        stop(force = true)
        start(host, port, dataDir)
    }

    override fun close() {
        monitorJob?.cancel()
        scope.cancel()
    }

    private fun beginMonitoring() {
        monitorJob?.cancel()
        monitorJob = scope.launch {
            while (isActive) {
                delay(MONITOR_INTERVAL_MILLIS)
                val running = _state.value as? GatewayState.Running ?: break
                val stillAlive = isAlive(running.info)
                if (!stillAlive) {
                    log.warn("Gateway at {} is no longer reachable", running.info.baseUrl)
                    _state.value = GatewayState.Failed("Gateway process terminated unexpectedly")
                    process?.takeIf { !it.isAlive }?.let { process = null }
                    break
                }
            }
        }
    }

    /** Path of the gateway child's log file, next to the instance file. */
    private fun gatewayLogFile(): File {
        val dir = instanceFile.toAbsolutePath().parent ?: Path.of(".")
        return dir.resolve("gateway.log").toFile().apply {
            parentFile?.let { java.nio.file.Files.createDirectories(it.toPath()) }
        }
    }

    private fun isAlive(info: InstanceInfo): Boolean {
        // A gateway process we spawned: prefer the process handle.
        process?.let { if (!it.isAlive) return false }
        return runCatching {
            val url = java.net.URL("${info.managementUrl}/health")
            val connection = url.openConnection() as java.net.HttpURLConnection
            connection.requestMethod = "GET"
            connection.setRequestProperty("Authorization", "Bearer ${info.token}")
            connection.connectTimeout = 1500
            connection.readTimeout = 1500
            try {
                connection.responseCode == 200
            } finally {
                connection.disconnect()
            }
        }.getOrDefault(false)
    }

    /**
     * Builds the command that launches the gateway as an independent process.
     *
     * Order of preference:
     * 1. a `java` next to this runtime (developer runs, jlink images with a launcher)
     * 2. `java` on `PATH` (system JDK; the normal case for an AUR install, where the
     *    package depends on `jre-openjdk` and the app image ships its own jars)
     * 3. the application launcher re-invoked with `--gateway`
     *
     * A separate process is required for the gateway to outlive the GUI; an
     * in-process fallback is used only when no JVM can be launched at all.
     */
    private fun buildCommand(host: String, port: Int, dataDir: Path?): List<String> {
        val command = buildList {
            add(host)
            add(port.toString())
            add("--instance-file")
            add(instanceFile.toAbsolutePath().toString())
            dataDir?.let {
                add("--data-dir")
                add(it.toAbsolutePath().toString())
            }
            addAll(extraArgs)
        }
        val gatewayClasspath = gatewayClasspath()

        // 1) java shipped with the current runtime.
        val binName = if (isWindows()) "java.exe" else "java"
        System.getProperty("java.home")?.let(::File)
            ?.resolve("bin")?.resolve(binName)
            ?.takeIf { it.canExecute() }
            ?.let { javaBin ->
                return listOf(javaBin.absolutePath, "-cp", gatewayClasspath, mainClass) + command
            }

        // 2) java on PATH.
        resolveOnPath("java")?.let { javaBin ->
            return listOf(javaBin, "-cp", gatewayClasspath, mainClass) + command
        }

        // 3) Re-run the launcher in gateway mode.
        packagedLauncherPath()?.let { launcher ->
            return listOf(launcher, "--gateway") + command
        }

        return listOf("java", "-cp", gatewayClasspath, mainClass) + command
    }

    /**
     * Classpath for the gateway child process.
     *
     * When running from a jpackage image the app's classpath contains the whole
     * UI stack; the gateway only needs the application jars, but reusing the full
     * classpath keeps a single source of truth and avoids missing transitive
     * dependencies. A system JVM can load those jars directly.
     */
    private fun gatewayClasspath(): String = classpath

    /** Looks up an executable on `PATH`, honouring `PATHEXT` on Windows. */
    private fun resolveOnPath(name: String): String? {
        val path = System.getenv("PATH") ?: return null
        val candidates = if (isWindows()) {
            val exts = (System.getenv("PATHEXT") ?: ".EXE;.CMD;.BAT")
                .split(';').filter { it.isNotBlank() }
            listOf(name) + exts.map { name + it.lowercase() } + exts.map { name + it }
        } else {
            listOf(name)
        }
        return path.split(File.pathSeparator)
            .asSequence()
            .filter { it.isNotBlank() }
            .map { File(it, "") }
            .flatMap { dir -> candidates.asSequence().map { c -> File(dir, c) } }
            .firstOrNull { it.isFile && it.canExecute() }
            ?.absolutePath
    }

    /**
     * `true` when running inside a jpackage app image rather than a plain JDK.
     *
     * A packaged runtime has no `bin/java`; that is the reliable marker.
     */
    private fun isPackagedApp(): Boolean {
        val javaHome = System.getProperty("java.home") ?: return false
        val javaBin = File(File(javaHome, "bin"), if (isWindows()) "java.exe" else "java")
        return !javaBin.canExecute()
    }

    /** Locates the app launcher inside a jpackage image, if running from one. */
    private fun packagedLauncherPath(): String? {
        // jpackage sets this for Java-based launchers.
        System.getProperty("jpackage.app-path")?.let { path ->
            if (File(path).canExecute()) return path
        }
        // Native launcher: derive from the running command line.
        val command = ProcessHandle.current().info().command().orElse(null) ?: return null
        val self = File(command)
        if (self.name == "provider-go" || self.name.endsWith("provider-go.exe")) return self.absolutePath
        // app/bin/provider-go relative to lib/runtime is the conventional layout.
        val binDir = File(System.getProperty("java.home").orEmpty()).parentFile?.parentFile
        val candidate = binDir?.resolve("bin")?.resolve(if (isWindows()) "provider-go.exe" else "provider-go")
        return candidate?.takeIf { it.canExecute() }?.absolutePath
    }

    private fun isWindows(): Boolean = System.getProperty("os.name").lowercase().contains("win")

    private suspend fun awaitInstanceFile(child: Process): InstanceInfo? =
        withContext(Dispatchers.IO) {
            repeat(STARTUP_POLL_ATTEMPTS) {
                if (!child.isAlive) {
                    log.warn("Gateway process exited during startup with code {}", child.exitValue())
                    return@withContext null
                }
                val info = instanceStore.read()
                if (info != null && isAlive(info)) return@withContext info
                Thread.sleep(STARTUP_POLL_MILLIS)
            }
            null
        }

    private companion object {
        const val MONITOR_INTERVAL_MILLIS = 3_000L
        const val STARTUP_POLL_MILLIS = 250L
        const val STARTUP_POLL_ATTEMPTS = 80 // ~20s
        const val STOP_TIMEOUT_SECONDS = 10L

        fun defaultJavaCommand(): String {
            val home = System.getProperty("java.home") ?: return "java"
            val exe = if (System.getProperty("os.name").lowercase().contains("win")) "java.exe" else "java"
            return File(File(home, "bin"), exe).absolutePath
        }
    }
}
