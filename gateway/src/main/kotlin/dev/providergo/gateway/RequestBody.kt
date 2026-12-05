package dev.providergo.gateway

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respondText
import io.ktor.utils.io.readAvailable

/**
 * Upper bound on a proxied request body.
 *
 * A chat request is bounded by its model's context; even a base64 image payload
 * stays well under this. Without a cap, `receiveText()` buffers an unbounded
 * body into the heap and a single large POST can take the gateway down.
 */
public const val MAX_REQUEST_BODY_BYTES: Long = 64L * 1024 * 1024

/**
 * Reads the request body, refusing anything over [maxBytes].
 *
 * Content-Length is checked first (cheap, and rejects the common case before any
 * bytes move), then the stream is counted as it is read, which also covers
 * chunked bodies that declare no length.
 *
 * @return the body text, or `null` when it was too large and a 413 was sent.
 */
public suspend fun ApplicationCall.receiveBodyText(
    maxBytes: Long = MAX_REQUEST_BODY_BYTES,
): String? {
    val declared = request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
    if (declared != null && declared > maxBytes) {
        respondText(
            """{"error":{"type":"request_too_large","message":"Request body exceeds the limit"}}""",
            io.ktor.http.ContentType.Application.Json,
            HttpStatusCode.PayloadTooLarge,
        )
        return null
    }
    val channel = receiveChannel()
    val buffer = ByteArray(8 * 1024)
    val out = java.io.ByteArrayOutputStream()
    var total = 0L
    while (true) {
        val read = channel.readAvailable(buffer, 0, buffer.size)
        if (read == -1) break
        if (read == 0) continue
        total += read
        if (total > maxBytes) {
            respondText(
                """{"error":{"type":"request_too_large","message":"Request body exceeds the limit"}}""",
                io.ktor.http.ContentType.Application.Json,
                HttpStatusCode.PayloadTooLarge,
            )
            return null
        }
        out.write(buffer, 0, read)
    }
    return out.toString(Charsets.UTF_8.name())
}
