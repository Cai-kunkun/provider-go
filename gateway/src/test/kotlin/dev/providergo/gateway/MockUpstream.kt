package dev.providergo.gateway

import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Minimal OpenAI-compatible mock upstream built on a raw TCP socket.
 *
 * A hand-written HTTP/1.1 server is used deliberately: it gives exact control
 * over status codes, headers and SSE chunk timing, and avoids running a second
 * server engine inside the test JVM.
 */
internal class MockUpstream : AutoCloseable {
    data class Recorded(
        val path: String,
        val authorization: String?,
        val body: String,
        val headers: Map<String, String> = emptyMap(),
    )

    sealed interface Scripted {
        data class Json(val status: Int, val body: String) : Scripted
        data class Sse(val chunks: List<String>, val delayMillis: Long = 5) : Scripted
    }

    val requests = ConcurrentLinkedQueue<Recorded>()
    val streamingCalls = AtomicInteger()

    /** Status returned by GET /models; set to a non-2xx value to test fallback. */
    @Volatile
    var modelsStatus: Int = 200

    /** Model ids this upstream advertises. */
    @Volatile
    var modelIds: List<String> = listOf("upstream-model-a", "upstream-model-b")

    /**
     * A verbatim body for `GET .../models`.
     *
     * Set when a test needs a shape the generated listing cannot express (a
     * `builtinModels` object, a `free` array, a `categories` tree).
     */
    @Volatile
    var modelsBody: String? = null
    private val script = ConcurrentLinkedQueue<Scripted>()

    private val socket = ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
    val port: Int get() = socket.localPort
    @Volatile private var running = true

    init {
        thread(isDaemon = true, name = "mock-upstream") {
            while (running) {
                val client = runCatching { socket.accept() }.getOrNull() ?: continue
                thread(isDaemon = true) { runCatching { serve(client) } }
            }
        }
    }

    fun script(vararg responses: Scripted): MockUpstream = apply {
        script.clear()
        script.addAll(responses)
    }

    fun count(): Int = requests.size

    private fun serve(client: Socket): Unit = client.use { socket ->
        val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.ISO_8859_1))
        val requestLine = reader.readLine() ?: return
        val parts = requestLine.split(' ')
        val path = parts.getOrNull(1) ?: "/"
        val method = parts.getOrNull(0) ?: "GET"
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
        }
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        val body = if (length > 0) {
            val buffer = CharArray(length)
            var read = 0
            while (read < length) {
                val n = reader.read(buffer, read, length - read)
                if (n < 0) break
                read += n
            }
            String(buffer, 0, read)
        } else {
            ""
        }

        requests += Recorded(path, headers["authorization"], body, headers)

        if (method == "GET" && path.contains("/models")) {
            if (modelsStatus != 200) {
                val err = """{"error":{"message":"listing failed"}}"""
                val bytes = err.toByteArray(Charsets.UTF_8)
                val out = BufferedOutputStream(socket.getOutputStream())
                writeHead(out, modelsStatus, "application/json", bytes.size)
                out.write(bytes)
                out.flush()
                return
            }
            val listing = modelsBody ?: run {
                val items = modelIds.joinToString(",") {
                    "{\"id\":\"$it\",\"object\":\"model\",\"context_window\":1000}"
                }
                "{\"object\":\"list\",\"data\":[$items]}"
            }
            val bytes = listing.toByteArray(Charsets.UTF_8)
            val out = BufferedOutputStream(socket.getOutputStream())
            writeHead(out, 200, "application/json", bytes.size)
            out.write(bytes)
            out.flush()
            return
        }

        val out = BufferedOutputStream(socket.getOutputStream())
        val next = script.poll() ?: Scripted.Json(200, DEFAULT_BODY)
        when (next) {
            is Scripted.Json -> {
                val bytes = next.body.toByteArray(Charsets.UTF_8)
                writeHead(out, next.status, "application/json", bytes.size)
                out.write(bytes)
                out.flush()
            }
            is Scripted.Sse -> {
                streamingCalls.incrementAndGet()
                writeHead(out, 200, "text/event-stream", contentLength = null)
                for (chunk in next.chunks) {
                    out.write(chunk.toByteArray(Charsets.UTF_8))
                    out.flush()
                    Thread.sleep(next.delayMillis)
                }
                out.flush()
            }
        }
    }

    private fun writeHead(out: BufferedOutputStream, status: Int, contentType: String, contentLength: Int?) {
        val reason = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            429 -> "Too Many Requests"
            500 -> "Internal Server Error"
            503 -> "Service Unavailable"
            else -> "Status"
        }
        val sb = StringBuilder()
        sb.append("HTTP/1.1 $status $reason\r\n")
        sb.append("Content-Type: $contentType\r\n")
        if (contentLength != null) sb.append("Content-Length: $contentLength\r\n")
        sb.append("Connection: close\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        out.flush()
    }

    override fun close() {
        running = false
        runCatching { socket.close() }
    }

    companion object {
        const val DEFAULT_BODY: String =
            """{"id":"chatcmpl-1","object":"chat.completion","choices":[{"index":0,"message":{"role":"assistant","content":"hi"}}]}"""
    }
}
