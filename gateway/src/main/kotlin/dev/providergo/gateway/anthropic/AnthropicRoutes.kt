package dev.providergo.gateway.anthropic

import dev.providergo.core.wire.AnthropicClientAdapter
import dev.providergo.gateway.proxy.Attempt
import dev.providergo.gateway.proxy.ExecuteResult
import dev.providergo.gateway.proxy.PlanResult
import dev.providergo.gateway.proxy.ProxyEngine
import dev.providergo.gateway.proxy.RoutePlanner
import dev.providergo.gateway.proxy.RoutingSnapshot
import dev.providergo.gateway.proxy.UpstreamResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondOutputStream
import io.ktor.server.response.respondText
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory

/**
 * `POST /anthropic/v1/messages` — the Anthropic Messages front door.
 *
 * An Anthropic SDK client is pointed here instead of at `api.anthropic.com`:
 *
 * ```python
 * client = Anthropic(base_url="http://127.0.0.1:8787/anthropic", api_key="unused")
 * ```
 *
 * The gateway translates the Messages request into OpenAI Chat Completions,
 * routes it through the same provider/free-channel planner as `/v1`, and
 * translates the answer back — including a live SSE translation, so streaming
 * keeps its progressive delivery.
 *
 * Two route shapes are accepted because SDKs differ in how they join a base URL
 * with `/v1/messages`: `POST /anthropic/v1/messages` and `POST /anthropic/messages`.
 */
public class AnthropicRoutes(
    private val engine: ProxyEngine,
    private val json: Json,
) {
    private val log = LoggerFactory.getLogger(AnthropicRoutes::class.java)

    /** Handles one Messages request. */
    public suspend fun handle(call: ApplicationCall, snapshot: RoutingSnapshot) {
        val rawBody = call.receiveText()
        val body = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
        if (body == null) {
            writeAnthropicError(call, 400, "invalid_request_error", "Request body must be a JSON object")
            return
        }

        val model = (body["model"] as? JsonPrimitive)?.contentOrNull
        val isStream = (body["stream"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: false

        when (val plan = RoutePlanner.plan(snapshot, model)) {
            is PlanResult.Unroutable -> {
                writeAnthropicError(call, 503, "overloaded_error", plan.reason)
                return
            }
            is PlanResult.Ok -> execute(call, body, plan.attempts, isStream, model)
        }
    }

    private suspend fun execute(
        call: ApplicationCall,
        anthropicBody: JsonObject,
        attempts: List<Attempt>,
        isStream: Boolean,
        model: String?,
    ) {
        val openAiBody = AnthropicClientAdapter.requestToOpenAi(anthropicBody)
        val displayModel = model ?: "provider-go"
        var wrote = false

        val result = try {
            engine.execute(openAiBody, attempts, isStream) { response ->
                when (response) {
                    is UpstreamResponse.Buffered -> {
                        val translated = translateBuffered(response.body, displayModel)
                        call.respondText(
                            translated,
                            ContentType.Application.Json,
                            HttpStatusCode.OK,
                        )
                    }
                    is UpstreamResponse.Streaming -> {
                        // The upstream answered SSE. Stream the translation so the
                        // Anthropic client sees events as they arrive.
                        call.respondOutputStream(
                            contentType = ContentType.Text.EventStream,
                            status = HttpStatusCode.OK,
                        ) {
                            val translator = AnthropicClientAdapter.StreamTranslator(displayModel)
                            // A vendor-format upstream (TRAE) attaches its own
                            // line transform: its raw stream is SOLO events, not
                            // OpenAI chunks, so feeding it straight to the
                            // Anthropic translator would yield no content.
                            val vendor = response.transform
                            forEachSseLine(response.channel) { line ->
                                val chunks = vendor?.onLine(line) ?: line
                                if (chunks.isEmpty()) return@forEachSseLine
                                chunks.lineSequence().forEach { chunkLine ->
                                    val events = translator.onLine(chunkLine)
                                    if (events.isNotEmpty()) {
                                        write(events.toByteArray(Charsets.UTF_8))
                                        flush()
                                    }
                                }
                            }
                            vendor?.finish()?.takeIf { it.isNotEmpty() }?.let { tail ->
                                tail.lineSequence().forEach { chunkLine ->
                                    val events = translator.onLine(chunkLine)
                                    if (events.isNotEmpty()) {
                                        write(events.toByteArray(Charsets.UTF_8))
                                        flush()
                                    }
                                }
                            }
                            val tail = translator.finish()
                            if (tail.isNotEmpty()) {
                                write(tail.toByteArray(Charsets.UTF_8))
                                flush()
                            }
                        }
                    }
                }
                wrote = true
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (!wrote) {
                log.error("Anthropic route failed before writing a response", error)
                writeAnthropicError(call, 502, "api_error", "Gateway failed to relay the upstream response")
                wrote = true
            } else {
                log.warn("Anthropic stream ended after the response started", error)
            }
            return
        }

        if (!wrote && result is ExecuteResult.Exhausted) {
            writeTranslatedFailure(call, result)
        }
    }

    /**
     * Translates a buffered upstream body.
     *
     * When the upstream already spoke Messages (a Messages-native channel) the
     * body is passed through untouched — re-encoding it through the OpenAI shape
     * would lose fields this gateway does not model.
     */
    private fun translateBuffered(body: String, model: String): String {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return body
        if (root["type"]?.jsonPrimitive?.contentOrNull == "message") return body
        return AnthropicClientAdapter.responseToAnthropic(root, model).toString()
    }

    private suspend fun writeTranslatedFailure(call: ApplicationCall, result: ExecuteResult.Exhausted) {
        if (call.response.isCommitted) return
        val body = AnthropicClientAdapter.errorToAnthropic(result.status, result.rawBody)
        call.respondText(body, ContentType.Application.Json, HttpStatusCode.fromValue(result.status))
    }

    private suspend fun writeAnthropicError(
        call: ApplicationCall,
        status: Int,
        type: String,
        message: String,
    ) {
        if (call.response.isCommitted) return
        val body = AnthropicClientAdapter.errorToAnthropic(
            status,
            """{"error":{"type":"$type","message":${quote(message)}}}""",
        )
        call.respondText(body, ContentType.Application.Json, HttpStatusCode.fromValue(status))
    }

    private fun quote(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

    /**
     * Reads [channel] and invokes [onLine] once per complete SSE line.
     *
     * Lines are assembled across reads: a chunk boundary can fall mid-line, and
     * parsing a partial `data:` payload would silently drop the event.
     */
    private suspend fun forEachSseLine(channel: ByteReadChannel, onLine: suspend (String) -> Unit) {
        val buffer = ByteArray(BUFFER_SIZE)
        val pending = StringBuilder()
        while (true) {
            val read = channel.readAvailable(buffer, 0, buffer.size)
            if (read == -1) break
            if (read == 0) continue
            pending.append(String(buffer, 0, read, Charsets.UTF_8))
            while (true) {
                val newline = pending.indexOf('\n')
                if (newline < 0) break
                val line = pending.substring(0, newline)
                pending.delete(0, newline + 1)
                onLine(line)
            }
        }
        if (pending.isNotEmpty()) onLine(pending.toString())
    }

    private companion object {
        const val BUFFER_SIZE = 8 * 1024
    }
}
