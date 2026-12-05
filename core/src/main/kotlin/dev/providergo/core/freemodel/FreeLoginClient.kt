package dev.providergo.core.freemodel

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Parameters
import io.ktor.http.contentType
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * A login flow that has been started and is waiting for the user.
 *
 * @param verificationUri where the user must go.
 * @param userCode the code to type there, or `null` when the check happens
 *   server-side.
 * @param expiresAtMillis when the flow gives up, for display.
 * @param poll suspends until the user finishes; returns the credential or
 *   throws a [FreeLoginException].
 */
public class PendingLogin internal constructor(
    public val channel: FreeChannel,
    public val verificationUri: String,
    public val userCode: String?,
    public val expiresAtMillis: Long,
    public val poll: suspend () -> FreeCredential,
    public val cancel: () -> Unit,
)

/** A login (or credential-refresh) failure with a user-presentable message. */
public class FreeLoginException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * The device-code logins provider-go supports.
 *
 * Each flow was checked against the live endpoint before it was written; the
 * KDoc on each records what that check returned. Nothing here reads another
 * application's credential files.
 */
public class FreeLoginClient(
    private val client: HttpClient = defaultClient(),
    /** Overrides the WorkOS host; tests point it at a local fake. */
    private val workOsBase: String = DEFAULT_WORKOS_BASE,
    /** Overrides the Cline API base; tests point it at a local fake. */
    private val clineBase: String = FreeChannels.CLINE.baseUrl,
) {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Starts the login flow for [channel].
     *
     * @throws FreeLoginException when the channel has no login flow, or the
     *   upstream refused to start one.
     */
    public suspend fun start(channel: FreeChannel): PendingLogin = when (channel.id) {
        FreeChannels.CLINE.id -> startClineLogin(channel)
        else -> throw FreeLoginException("${channel.name} has no supported login flow")
    }

    /**
     * Cline: WorkOS device-code authorization.
     *
     * Verified 2026-12-05: `POST {workOs}/user_management/authorize/device` with
     * only `client_id` answered 200 with a real `device_code`, `user_code` and
     * `verification_uri_complete`.
     *
     * After WorkOS issues its own token it has to be registered with Cline
     * (`POST /api/v1/auth/register`), which returns the token the inference
     * endpoint accepts.
     */
    private suspend fun startClineLogin(channel: FreeChannel): PendingLogin {
        val device = postForm(
            "$workOsBase/user_management/authorize/device",
            mapOf("client_id" to WORKOS_CLIENT_ID),
        )
        val deviceCode = device.string("device_code")
            ?: throw FreeLoginException("Cline 登录响应缺少 device_code")
        val userCode = device.string("user_code")
        val verification = device.string("verification_uri_complete")
            ?: device.string("verification_uri")
            ?: throw FreeLoginException("Cline 登录响应缺少验证地址")
        val expiresInSec = device.long("expires_in") ?: 300L
        var intervalMs = (device.long("interval") ?: 5L).coerceAtLeast(1L) * 1000L
        val deadline = System.currentTimeMillis() + expiresInSec * 1000L

        var cancelled = false
        return PendingLogin(
            channel = channel,
            verificationUri = verification,
            userCode = userCode,
            expiresAtMillis = deadline,
            poll = {
                var failures = 0
                while (System.currentTimeMillis() < deadline) {
                    if (cancelled) throw FreeLoginException("登录已取消")
                    val (status, body) = try {
                        postFormForStatus(
                            "$workOsBase/user_management/authenticate",
                            mapOf(
                                "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                                "device_code" to deviceCode,
                                "client_id" to WORKOS_CLIENT_ID,
                            ),
                        )
                    } catch (error: FreeLoginException) {
                        failures++
                        if (failures >= MAX_POLL_FAILURES) {
                            throw FreeLoginException("无法连接 Cline 登录服务：${error.message}", error)
                        }
                        delay(intervalMs)
                        continue
                    }
                    failures = 0
                    if (status in 200..299) {
                        val workOsAccess = body.string("access_token")
                            ?: throw FreeLoginException("Cline 登录响应缺少 access_token")
                        val workOsRefresh = body.string("refresh_token").orEmpty()
                        return@PendingLogin finishClineLogin(workOsAccess, workOsRefresh, userCode)
                    }
                    when (body.string("error")) {
                        // Not an error: the user has not finished in the browser.
                        "authorization_pending" -> delay(intervalMs)
                        // The server asked for a slower cadence; the interval has
                        // to grow cumulatively or it keeps being throttled.
                        "slow_down" -> {
                            intervalMs += 1000L
                            delay(intervalMs)
                        }
                        "access_denied", "expired_token", "invalid_grant" ->
                            throw FreeLoginException(
                                body.string("error_description") ?: "Cline 授权失败（${body.string("error")}）",
                            )
                        else -> throw FreeLoginException(
                            "Cline 轮询失败（HTTP $status）" +
                                (body.string("error_description")?.let { "：$it" } ?: ""),
                        )
                    }
                }
                throw FreeLoginException("登录等待已超时，请重新发起登录")
            },
            cancel = { cancelled = true },
        )
    }

    /** Exchanges the WorkOS token for Cline's own inference token. */
    private suspend fun finishClineLogin(
        workOsAccess: String,
        workOsRefresh: String,
        userCode: String?,
    ): FreeCredential {
        val payload = buildJsonObject {
            put("accessToken", JsonPrimitive(workOsAccess))
            put("refreshToken", JsonPrimitive(workOsRefresh))
        }
        val (status, body) = postJsonForStatus(
            "$clineBase/auth/register",
            payload,
            headers = FreeChannels.CLINE.headers,
        )
        if (status !in 200..299) {
            throw FreeLoginException("Cline token 注册失败（HTTP $status）")
        }
        // The response is enveloped as {success, data}, and its fields are
        // camelCase; both spellings are accepted so an upstream rename does not
        // silently produce an empty token.
        val inner = body.objectOrNull("data") ?: body
        val access = inner.string("accessToken") ?: inner.string("access_token")
            ?: throw FreeLoginException("Cline 注册响应缺少访问令牌")
        val refresh = inner.string("refreshToken") ?: inner.string("refresh_token")
        val expiresAt = inner.long("expiresAt") ?: inner.long("expires_at") ?: 0L
        val userInfo = inner.objectOrNull("userInfo")
        val email = userInfo?.string("email") ?: inner.string("email")
        // The `workos:` prefix is part of the token: without it the API answers
        // 401 with a message that blames the client version. Adding it is
        // idempotent rather than assumed.
        val token = if (access.startsWith("workos:")) access else "workos:$access"
        return FreeCredential(
            accessToken = token,
            refreshToken = refresh,
            expiresAtMillis = normalizeEpochMillis(expiresAt),
            accountLabel = email ?: userCode,
        )
    }

    // ---- HTTP helpers ----

    private suspend fun postForm(url: String, form: Map<String, String>): JsonObject =
        postFormForStatus(url, form).second

    private suspend fun postFormForStatus(url: String, form: Map<String, String>): Pair<Int, JsonObject> {
        val (status, text) = try {
            val response = client.post(url) {
                contentType(ContentType.Application.FormUrlEncoded)
                header("accept", "application/json")
                setBody(FormDataContent(Parameters.build { form.forEach { (k, v) -> append(k, v) } }))
            }
            response.status.value to response.bodyAsText()
        } catch (error: Exception) {
            throw FreeLoginException("无法连接登录端点：${error.message}", error)
        }
        return status to parseObject(text)
    }

    private suspend fun postJsonForStatus(
        url: String,
        payload: JsonObject,
        headers: Map<String, String>,
    ): Pair<Int, JsonObject> {
        val (status, text) = try {
            val response = client.post(url) {
                contentType(ContentType.Application.Json)
                header("accept", "application/json")
                headers.forEach { (name, value) -> header(name, value) }
                setBody(json.encodeToString(JsonObject.serializer(), payload))
            }
            response.status.value to response.bodyAsText()
        } catch (error: Exception) {
            throw FreeLoginException("无法连接登录端点：${error.message}", error)
        }
        return status to parseObject(text)
    }

    /** Parses an object body; a non-object answer becomes an empty object. */
    private fun parseObject(text: String): JsonObject =
        runCatching { json.parseToJsonElement(text).jsonObject }.getOrElse { JsonObject(emptyMap()) }

    /**
     * Polls [block] until it returns non-null, giving up at [timeoutMillis].
     *
     * Exposed for tests that want to drive a flow without a real browser.
     */
    internal suspend fun <T> pollUntil(
        timeoutMillis: Long,
        intervalMillis: Long = 500,
        block: suspend () -> T?,
    ): T? = withTimeoutOrNull(timeoutMillis) {
        while (true) {
            block()?.let { return@withTimeoutOrNull it }
            delay(intervalMillis)
        }
        @Suppress("UNREACHABLE_CODE")
        null
    }

    private companion object {
        /** WorkOS API base; the device-code endpoints live here, not on the API host. */
        const val DEFAULT_WORKOS_BASE = "https://api.workos.com"

        /** Cline's public client id, present in its own desktop build. */
        const val WORKOS_CLIENT_ID = "client_01K3A541FN8TA3EPPHTD2325AR"

        /** Consecutive transport failures tolerated before a poll gives up. */
        const val MAX_POLL_FAILURES = 5

        fun defaultClient() = HttpClient(CIO) {
            expectSuccess = false
            followRedirects = true
            install(HttpTimeout) {
                connectTimeoutMillis = 20_000
                requestTimeoutMillis = 30_000
            }
        }
    }
}

// ---- JSON accessors ----

/** Returns the string value of [key], or `null` when absent or not a primitive. */
internal fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString || it.contentOrNull != null }?.contentOrNull

/** Returns the integer value of [key], or `null` when absent or unparseable. */
internal fun JsonObject.long(key: String): Long? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.let { raw ->
        raw.toLongOrNull() ?: raw.toDoubleOrNull()?.toLong()
    }

/** Returns the nested object at [key], or `null`. */
internal fun JsonObject.objectOrNull(key: String): JsonObject? =
    runCatching { this[key]?.jsonObject }.getOrNull()

/** Upstream timestamps appear as seconds or milliseconds; normalise to millis. */
internal fun normalizeEpochMillis(value: Long): Long = when {
    value <= 0L -> 0L
    // Anything below this is a seconds timestamp (year 2286 in millis).
    value < 10_000_000_000L -> value * 1000L
    else -> value
}
