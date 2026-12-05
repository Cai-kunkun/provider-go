package dev.providergo.gateway.proxy

import dev.providergo.core.wire.SseLineTransform
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondOutputStream
import io.ktor.server.response.respondText
import io.ktor.server.response.respondTextWriter
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import org.slf4j.LoggerFactory

/**
 * Bridges [ProxyEngine] output to a Ktor [ApplicationCall].
 *
 * Streaming bodies are written chunk-by-chunk inside the upstream response
 * scope, so the full body is never buffered. A client disconnect cancels the
 * coroutine, which cancels the upstream read through structured concurrency.
 */
public class ProxyResponder(
    private val engine: ProxyEngine,
) {
    private val log = LoggerFactory.getLogger(ProxyResponder::class.java)

    /**
     * Executes [attempts] and writes the result.
     *
     * @return `true` when a response was written to the client.
     */
    public suspend fun respond(
        call: ApplicationCall,
        body: JsonObject,
        attempts: List<Attempt>,
        isStream: Boolean,
    ): Boolean {
        var wrote = false
        val result = try {
            engine.execute(body, attempts, isStream) { response ->
                when (response) {
                    is UpstreamResponse.Buffered -> {
                        val status = HttpStatusCode.fromValue(response.status)
                        val type = response.contentType
                            ?.let { runCatching { ContentType.parse(it) }.getOrNull() }
                            ?: ContentType.Application.Json
                        call.respondText(response.body, type, status)
                    }
                    is UpstreamResponse.Streaming -> {
                        // respondOutputStream exposes the real OutputStream, so each SSE
                        // chunk can be flushed immediately and reaches the client
                        // progressively instead of at the end of the response.
                        call.respondOutputStream(
                            contentType = ContentType.Text.EventStream,
                            status = HttpStatusCode.fromValue(response.status),
                        ) {
                            val transform = response.transform
                            if (transform != null) {
                                copyTransformed(response.channel, transform, this)
                            } else {
                                copyProgressive(response.channel, this)
                            }
                        }
                    }
                }
                wrote = true
            }
        } catch (cancelled: CancellationException) {
            log.debug("Proxy cancelled: client disconnected")
            throw cancelled
        } catch (error: Exception) {
            if (wrote) {
                // Response already partially sent: nothing safe to do but log and end.
                log.warn("Proxy stream terminated after response started", error)
            } else {
                log.error("Proxy failed before writing a response", error)
                writeError(call, 502, "Gateway failed to relay the upstream response")
                wrote = true
            }
            return wrote
        }

        if (!wrote && result is ExecuteResult.Exhausted) {
            // Prefer the upstream's own error body so a client sees the vendor's
            // message (quota, model id, auth) rather than a gateway wrapper.
            if (result.rawBody != null) {
                writeRaw(call, result.status, result.rawBody)
            } else {
                writeError(call, result.status, result.message)
            }
            wrote = true
        }
        return wrote
    }

    /** Writes an upstream body unchanged. */
    private suspend fun writeRaw(call: ApplicationCall, status: Int, body: String) {
        if (call.response.isCommitted) return
        call.respondText(body, ContentType.Application.Json, HttpStatusCode.fromValue(status))
    }

    /** Copies [source] to [sink] chunk by chunk, flushing after every write. */
    private suspend fun copyProgressive(source: ByteReadChannel, sink: java.io.OutputStream) {
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            val read = source.readAvailable(buffer, 0, buffer.size)
            if (read == -1) break
            if (read > 0) {
                sink.write(buffer, 0, read)
                sink.flush()
            }
        }
    }

    /**
     * Copies [source] to [sink], re-framing it line by line through [transform].
     *
     * A `data:` payload can straddle two reads, so lines are assembled in a
     * pending buffer and only complete lines are handed to the transform —
     * parsing a partial payload would silently drop an event. Output is
     * flushed whenever the transform produced text, so a translated stream
     * still arrives progressively.
     */
    private suspend fun copyTransformed(
        source: ByteReadChannel,
        transform: SseLineTransform,
        sink: java.io.OutputStream,
    ) {
        val buffer = ByteArray(BUFFER_SIZE)
        // Lines are split on raw bytes: decoding each read independently would
        // corrupt a multi-byte character straddling a read boundary, and the
        // mangled payload would silently drop the event.
        val splitter = dev.providergo.gateway.ByteLineSplitter()
        while (true) {
            val read = source.readAvailable(buffer, 0, buffer.size)
            if (read == -1) break
            if (read <= 0) continue
            for (line in splitter.feed(buffer, 0, read)) {
                val out = transform.onLine(line)
                if (out.isNotEmpty()) {
                    sink.write(out.toByteArray(Charsets.UTF_8))
                    sink.flush()
                }
            }
        }
        splitter.remainder()?.let { tail ->
            val out = transform.onLine(tail)
            if (out.isNotEmpty()) {
                sink.write(out.toByteArray(Charsets.UTF_8))
                sink.flush()
            }
        }
        val tail = transform.finish()
        if (tail.isNotEmpty()) {
            sink.write(tail.toByteArray(Charsets.UTF_8))
            sink.flush()
        }
    }

    private suspend fun writeError(call: ApplicationCall, status: Int, message: String) {
        if (call.response.isCommitted) return
        call.respondText(
            """{"error":{"type":"gateway_error","message":${escape(message)}}}""",
            ContentType.Application.Json,
            HttpStatusCode.fromValue(status),
        )
    }

    private fun escape(value: String): String = "\"" + value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n") + "\""

    private companion object {
        const val BUFFER_SIZE = 8 * 1024
    }
}
