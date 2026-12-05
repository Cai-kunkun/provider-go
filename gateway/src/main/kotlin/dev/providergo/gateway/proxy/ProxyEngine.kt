package dev.providergo.gateway.proxy

import dev.providergo.core.freemodel.FreeWireProtocol
import dev.providergo.core.routing.FailureKind
import dev.providergo.core.routing.RetryDecision
import dev.providergo.core.routing.RetryPolicy
import dev.providergo.core.wire.AnthropicUpstreamAdapter
import dev.providergo.core.wire.SseLineTransform
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.slf4j.LoggerFactory

/** An upstream response ready to be relayed to the client. */
public sealed interface UpstreamResponse {
    /** A fully buffered body (non-streaming). */
    public data class Buffered(
        public val status: Int,
        public val contentType: String?,
        public val body: String,
    ) : UpstreamResponse

    /**
     * A live SSE stream. [channel] is only valid for the duration of the relay
     * callback that receives it.
     *
     * @param transform when non-null, the stream is re-framed: [transform] sees
     *   each upstream line and its output is what reaches the client. The
     *   translation therefore runs inside the existing relay coroutine, keeping
     *   back-pressure and client-disconnect cancellation intact — a separate
     *   writer coroutine would survive a disconnect and leak the upstream read.
     */
    public class Streaming(
        public val status: Int,
        public val contentType: String?,
        public val channel: ByteReadChannel,
        public val transform: SseLineTransform? = null,
    ) : UpstreamResponse
}

/** Result of an execution pass. */
public sealed interface ExecuteResult {
    /** A response was relayed to the client. */
    public data object Delivered : ExecuteResult

    /**
     * Every attempt failed before any response was relayed.
     *
     * @param rawBody the last upstream error body, verbatim, when the failure
     *   came from an upstream HTTP error. Forwarding it unchanged keeps the
     *   upstream's own error shape (e.g. OpenAI-style `{"error":{...}}`) intact
     *   for the client instead of wrapping it in a gateway envelope.
     */
    public data class Exhausted(
        val status: Int,
        val message: String,
        val rawBody: String? = null,
    ) : ExecuteResult
}

/**
 * Executes provider/key attempts with failover.
 *
 * Invariants enforced here:
 * - [relay] is invoked at most once per [execute] call.
 * - Once [relay] has started, no further upstream attempt is made — a failure
 *   while writing to the client propagates instead of triggering a retry.
 * - Only failures classified as retryable move to the next attempt.
 */
public class ProxyEngine(
    private val client: HttpClient,
    private val credentials: (String) -> String?,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    private val log = LoggerFactory.getLogger(ProxyEngine::class.java)

    /**
     * Resolves the secret for [account], unwrapping a free-channel credential.
     *
     * A free channel stores one opaque JSON blob (access token, refresh token,
     * device id). Sending that blob verbatim as the bearer token is what the
     * engine used to do, and every account channel answered 401 because of it.
     * A plain provider key is not JSON, so it passes through unchanged.
     */
    private fun resolveStoredSecret(account: String): String? {
        val stored = credentials(account) ?: return null
        if (!account.startsWith("free:")) return stored
        return dev.providergo.core.freemodel.parseFreeCredential(stored)?.accessToken ?: stored
    }

    /**
     * Runs [attempts] in order and relays the first usable response.
     *
     * @param isStream whether the client asked for SSE (`stream: true`).
     * @param relay invoked at most once, with the response to send downstream.
     */
    public suspend fun execute(
        body: JsonObject,
        attempts: List<Attempt>,
        isStream: Boolean,
        relay: suspend (UpstreamResponse) -> Unit,
    ): ExecuteResult {
        var lastFailure: ExecuteResult.Exhausted? = null

        for ((index, attempt) in attempts.withIndex()) {
            val secret = when (val auth = attempt.auth) {
                is AttemptAuth.None -> ""
                is AttemptAuth.Static -> auth.token
                is AttemptAuth.Stored -> resolveStoredSecret(auth.account)
            }
            // Only a stored credential can be absent; a keyless or public-token
            // channel is valid with an empty secret and must still be attempted.
            if (attempt.auth is AttemptAuth.Stored && secret.isNullOrEmpty()) {
                lastFailure = ExecuteResult.Exhausted(
                    502,
                    "No stored credential for ${attempt.credentialLabel}",
                )
                continue
            }
            val authSecret = secret.orEmpty()

            var relayStarted = false
            val outcome = try {
                runAttempt(body, attempt, authSecret, isStream) { response ->
                    relayStarted = true
                    relay(response)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (relayStarted) {
                    // The client write failed or the upstream broke mid-stream after the
                    // response started; retrying would duplicate a request.
                    throw error
                }
                null
            }

            when (outcome) {
                is AttemptOutcome.Delivered -> return ExecuteResult.Delivered
                is AttemptOutcome.Fatal -> {
                    if (!relayStarted) {
                        relay(
                            UpstreamResponse.Buffered(
                                status = outcome.status,
                                contentType = ContentType.Application.Json.toString(),
                                body = outcome.body,
                            ),
                        )
                    }
                    return ExecuteResult.Delivered
                }
                is AttemptOutcome.Retryable -> {
                    lastFailure = outcome.result
                    log.info(
                        "attempt={} failed ({}); attempt {}/{}",
                        attempt.credentialLabel,
                        outcome.result.message,
                        index + 1,
                        attempts.size,
                    )
                }
                null -> lastFailure = ExecuteResult.Exhausted(502, "Upstream attempt failed")
            }
        }

        return lastFailure ?: ExecuteResult.Exhausted(502, "No upstream attempt was possible")
    }

    private sealed interface AttemptOutcome {
        data object Delivered : AttemptOutcome
        data class Retryable(val result: ExecuteResult.Exhausted) : AttemptOutcome
        data class Fatal(val status: Int, val body: String) : AttemptOutcome
    }

    private suspend fun runAttempt(
        originalBody: JsonObject,
        attempt: Attempt,
        secret: String,
        isStream: Boolean,
        relay: suspend (UpstreamResponse) -> Unit,
    ): AttemptOutcome {
        val bodyWithModel = JsonObject(
            originalBody.toMutableMap().apply { put("model", JsonPrimitive(attempt.upstreamModel)) },
        )
        // A Messages-native upstream needs the body in its own shape. The
        // conversion happens here rather than in the planner so every route
        // (chat completions and the Anthropic front door) gets it for free.
        val outbound = when (attempt.endpoint.protocol) {
            FreeWireProtocol.ANTHROPIC_MESSAGES -> AnthropicUpstreamAdapter.requestToAnthropic(
                bodyWithModel,
                identity = identityBuilder(attempt.endpoint.identity),
            )
            FreeWireProtocol.VENDOR_SPECIFIC -> dev.providergo.core.wire.TraeWire
                .requestToSolo(bodyWithModel, attempt.endpoint.vendorFunction)
            else -> bodyWithModel
        }
        val bodyText = json.encodeToString(JsonObject.serializer(), outbound)

        val statement = client.preparePost(attempt.endpoint.chatCompletionsUrl) {
            applyUpstreamHeaders(attempt, secret)
            contentType(ContentType.Application.Json)
            setBody(bodyText)
            timeout { requestTimeoutMillis = null }
        }

        var outcome: AttemptOutcome = AttemptOutcome.Retryable(
            ExecuteResult.Exhausted(502, "Upstream attempt did not complete"),
        )

        try {
            statement.execute { response ->
                val status = response.status
                val contentType = response.contentType()

                if (!status.isSuccess()) {
                    val text = sanitize(response.bodyAsText(), secret)
                    val decision = RetryPolicy.decide(
                        RetryPolicy.classify(status.value),
                        responseStarted = false,
                    )
                    outcome = when (decision) {
                        RetryDecision.RETRY -> AttemptOutcome.Retryable(
                            ExecuteResult.Exhausted(status.value, summarize(text), rawBody = text),
                        )
                        RetryDecision.STOP, RetryDecision.ABORT -> AttemptOutcome.Fatal(status.value, text)
                    }
                    return@execute
                }

                if (attempt.endpoint.protocol == FreeWireProtocol.ANTHROPIC_MESSAGES) {
                    relayAnthropic(response, attempt, isStream, secret, relay)
                } else if (attempt.endpoint.protocol == FreeWireProtocol.VENDOR_SPECIFIC) {
                    relayVendor(response, attempt, isStream, relay)
                } else if (isStream && contentType?.match(ContentType.Text.EventStream) == true) {
                    // Stream inside the response scope so chunks are forwarded progressively
                    // and the connection is released once relaying finishes.
                    relay(
                        UpstreamResponse.Streaming(
                            status = status.value,
                            contentType = ContentType.Text.EventStream.toString(),
                            channel = response.bodyAsChannel(),
                        ),
                    )
                } else {
                    relay(
                        UpstreamResponse.Buffered(
                            status = status.value,
                            contentType = contentType?.toString(),
                            body = sanitize(response.bodyAsText(), secret),
                        ),
                    )
                }
                outcome = AttemptOutcome.Delivered
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (error is RelayAbortedException) {
                // Client write failures are not upstream failures; propagate unchanged.
                throw error.cause ?: error
            }
            val kind = classifyException(error)
            log.warn("Upstream attempt errored: attempt={} kind={}", attempt.credentialLabel, kind, error)
            outcome = when (RetryPolicy.decide(kind, responseStarted = false)) {
                RetryDecision.RETRY -> AttemptOutcome.Retryable(
                    ExecuteResult.Exhausted(502, "Upstream ${kind.name.lowercase()}"),
                )
                else -> AttemptOutcome.Fatal(502, upstreamErrorBody(kind))
            }
        }
        return outcome
    }

    /**
     * Relays a Messages-native upstream answer as OpenAI shape.
     *
     * Both branches produce a body the client already understands, so the
     * responder stays unaware that this attempt spoke a different protocol.
     * Streaming is re-framed by attaching a [SseLineTransform] to the response:
     * the responder drives it inside its own relay coroutine, so client
     * disconnects still cancel the upstream read.
     */
    private suspend fun relayAnthropic(
        response: io.ktor.client.statement.HttpResponse,
        attempt: Attempt,
        isStream: Boolean,
        secret: String,
        relay: suspend (UpstreamResponse) -> Unit,
    ) {
        val contentType = response.contentType()
        val model = attempt.upstreamModel
        if (isStream && contentType?.match(ContentType.Text.EventStream) == true) {
            val translator = AnthropicUpstreamAdapter.StreamTranslator(model)
            relay(
                UpstreamResponse.Streaming(
                    status = response.status.value,
                    contentType = ContentType.Text.EventStream.toString(),
                    channel = response.bodyAsChannel(),
                    transform = object : SseLineTransform {
                        override fun onLine(line: String): String = translator.onLine(line)
                        override fun finish(): String = translator.finish()
                    },
                ),
            )
        } else {
            val text = sanitize(response.bodyAsText(), secret)
            val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
            val translated = if (root == null) {
                upstreamErrorBody(FailureKind.CONNECT)
            } else {
                AnthropicUpstreamAdapter.responseToOpenAi(root, model).toString()
            }
            relay(
                UpstreamResponse.Buffered(
                    status = response.status.value,
                    contentType = ContentType.Application.Json.toString(),
                    body = translated,
                ),
            )
        }
    }

    /**
     * Relays a vendor-format upstream answer as OpenAI shape.
     *
     * TRAE's SOLO endpoint only streams, so a non-streaming client is served by
     * accumulating the whole stream into one completion rather than handing SSE
     * to a client that did not ask for it.
     */
    private suspend fun relayVendor(
        response: io.ktor.client.statement.HttpResponse,
        attempt: Attempt,
        isStream: Boolean,
        relay: suspend (UpstreamResponse) -> Unit,
    ) {
        val model = attempt.upstreamModel
        val contentType = response.contentType()
        if (contentType?.match(ContentType.Text.EventStream) == true) {
            if (isStream) {
                val translator = dev.providergo.core.wire.TraeWire.StreamTranslator(model)
                relay(
                    UpstreamResponse.Streaming(
                        status = response.status.value,
                        contentType = ContentType.Text.EventStream.toString(),
                        channel = response.bodyAsChannel(),
                        transform = translator,
                    ),
                )
            } else {
                val raw = response.bodyAsText()
                // A vendor can report failure in-band on an HTTP 200 stream;
                // folding that into a completion would hand the client an empty
                // successful answer.
                val error = dev.providergo.core.wire.TraeWire.firstError(raw)
                if (error != null) {
                    val (code, message) = error
                    relay(
                        UpstreamResponse.Buffered(
                            status = 502,
                            contentType = ContentType.Application.Json.toString(),
                            body = """{"error":{"type":"upstream_error","message":${quoteJson(message)}""" +
                                (code?.let { ""","code":$it""" } ?: "") + "}}",
                        ),
                    )
                    return
                }
                val body = dev.providergo.core.wire.TraeWire.accumulate(raw, model)
                relay(
                    UpstreamResponse.Buffered(
                        status = response.status.value,
                        contentType = ContentType.Application.Json.toString(),
                        body = body.toString(),
                    ),
                )
            }
        } else {
            // An unexpected non-SSE answer: relay it untouched so the vendor's
            // own error text reaches the client.
            relay(
                UpstreamResponse.Buffered(
                    status = response.status.value,
                    contentType = contentType?.toString(),
                    body = response.bodyAsText(),
                ),
            )
        }
    }

    /**
     * Maps a channel's declared identity to the block builder the translator
     * expects.
     *
     * Returning `null` for [FreeIdentity.NONE] keeps the plain `system` string;
     * a vendor-checked channel gets the block array its admission check reads.
     */
    private fun identityBuilder(
        identity: dev.providergo.core.freemodel.FreeIdentity,
    ): ((String, String) -> List<String>)? = when (identity) {
        dev.providergo.core.freemodel.FreeIdentity.NONE -> null
        dev.providergo.core.freemodel.FreeIdentity.ZCODE ->
            { callerSystem, model ->
                dev.providergo.core.freemodel.ZcodeIdentity.systemBlocks(
                    callerSystem.takeIf { it.isNotBlank() },
                    model,
                )
            }
    }

    private fun HttpRequestBuilder.applyUpstreamHeaders(attempt: Attempt, secret: String) {
        val endpoint = attempt.endpoint
        endpoint.headers.forEach { (name, value) ->
            if (!name.equals(HttpHeaders.ContentLength, ignoreCase = true) &&
                !name.equals(HttpHeaders.Host, ignoreCase = true)
            ) {
                header(name, value)
            }
        }
        // A keyless attempt sends no auth header at all: Kilo's gateway rejects
        // any Authorization header, including an empty one.
        if (attempt.auth is AttemptAuth.None) return
        // ZCode rejects inference with `400 code 3001` unless a stable device id
        // is present. The value is not bound to a real machine, so the one minted
        // at login is reused rather than regenerated per request. It lives in the
        // stored credential blob, which is read again here (the resolved secret
        // above is only the token).
        val account = (attempt.auth as? AttemptAuth.Stored)?.account
        if (account != null && account.startsWith("free:")) {
            val stored = credentials(account)
            dev.providergo.core.freemodel.parseFreeCredential(stored.orEmpty())
                ?.deviceId
                ?.takeIf { it.isNotBlank() }
                ?.let { header("X-Device-Mid", it) }
        }
        // TRAE carries the same token under three names and identifies the
        // device; the upstream rejects a request without them, and the
        // identifiers are minted once at login so the account does not look like
        // a new machine on every request.
        if (attempt.endpoint.headerStyle == dev.providergo.core.freemodel.FreeHeaderStyle.TRAE &&
            attempt.auth is AttemptAuth.Stored
        ) {
            val credential = dev.providergo.core.freemodel.parseFreeCredential(
                credentials(attempt.auth.account).orEmpty(),
            )
            header("X-Cloudide-Token", secret)
            header("X-Ide-Token", secret)
            credential?.extra?.get("uid")?.takeIf { it.isNotBlank() }?.let { header("X-Uid", it) }
            credential?.extra?.get("machineId")?.takeIf { it.isNotBlank() }
                ?.let { header("X-Machine-Id", it) }
            credential?.extra?.get("deviceId")?.takeIf { it.isNotBlank() }
                ?.let { header("X-Device-Id", it) }
        }
        val authValue = if (endpoint.authPrefix.isBlank()) secret else "${endpoint.authPrefix} $secret"
        header(endpoint.authHeader, authValue)
    }

    private fun classifyException(error: Exception): FailureKind = when (error) {
        is io.ktor.client.plugins.HttpRequestTimeoutException,
        is java.net.SocketTimeoutException,
        -> FailureKind.TIMEOUT
        else -> FailureKind.CONNECT
    }

    private fun sanitize(text: String, secret: String): String =
        if (secret.isEmpty()) text else text.replace(secret, "[redacted]")

    private fun summarize(text: String): String =
        text.replace(Regex("(?i)(bearer\\s+)[A-Za-z0-9._\\-]+"), "$1[redacted]").take(300)

    private fun upstreamErrorBody(kind: FailureKind): String =
        """{"error":{"type":"upstream_error","code":"${kind.name.lowercase()}","message":"Could not reach the upstream provider"}}"""

    /** Escapes a string for embedding in a JSON body. */
    private fun quoteJson(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
}

/** Wraps a client-side write failure so it is not mistaken for an upstream error. */
public class RelayAbortedException(cause: Throwable?) : RuntimeException("Response relay aborted", cause)
