package dev.providergo.gateway.proxy

import dev.providergo.core.routing.FailureKind
import dev.providergo.core.routing.RetryDecision
import dev.providergo.core.routing.RetryPolicy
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
     */
    public class Streaming(
        public val status: Int,
        public val contentType: String?,
        public val channel: ByteReadChannel,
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
                is AttemptAuth.Stored -> credentials(auth.account)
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
        val bodyText = json.encodeToString(JsonObject.serializer(), bodyWithModel)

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

                if (isStream && contentType?.match(ContentType.Text.EventStream) == true) {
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
}

/** Wraps a client-side write failure so it is not mistaken for an upstream error. */
public class RelayAbortedException(cause: Throwable?) : RuntimeException("Response relay aborted", cause)
