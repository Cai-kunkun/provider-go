package dev.providergo.core.freemodel

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.get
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
 * @param verificationUri where the user must go, or the QR page for a scan
 *   flow.
 * @param userCode the code to type there, or `null` when the check happens
 *   server-side.
 * @param isQrCode `true` when [verificationUri] is a page to render as a QR
 *   code the user scans with their phone.
 * @param expiresAtMillis when the flow gives up, for display.
 * @param poll suspends until the user finishes; returns the credential or
 *   throws a [FreeLoginException].
 * @param cancel releases resources (a loopback server, an in-flight request).
 */
public class PendingLogin internal constructor(
    public val channel: FreeChannel,
    public val verificationUri: String,
    public val userCode: String?,
    public val expiresAtMillis: Long,
    public val poll: suspend () -> FreeCredential,
    public val cancel: () -> Unit,
    public val isQrCode: Boolean = false,
)

/**
 * Why a sign-in failed, in terms the UI can localise.
 *
 * The message carries vendor-specific detail and may be in the vendor's own
 * language; [kind] is the part every locale can render.
 */
public enum class LoginFailure {
    /** The flow expired before the user finished. */
    TIMEOUT,

    /** The user cancelled. */
    CANCELLED,

    /** The login service could not be reached. */
    CONNECT,

    /** The service answered with an error status. */
    HTTP,

    /** The channel has no login flow this build implements. */
    UNSUPPORTED,

    /** The flow ran but the vendor's answer was unusable. */
    UPSTREAM,
}

/** A login (or credential-refresh) failure with a user-presentable message. */
public class FreeLoginException(
    message: String,
    cause: Throwable? = null,
    public val kind: LoginFailure = LoginFailure.UPSTREAM,
) : Exception(message, cause)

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
        FreeChannels.LOBSTERAI.id -> startLobsteraiLogin(channel)
        FreeChannels.RACCOON.id -> startRaccoonLogin(channel)
        FreeChannels.ZCODE.id -> startZcodeLogin(channel)
        FreeChannels.MINIMAX.id -> startMinimaxLogin(channel)
        FreeChannels.TRAE.id -> startTraeLogin(channel)
        FreeChannels.LOOMY.id -> throw FreeLoginException(
            "Loomy 的登录需要在界面上填写手机号与短信验证码",
        )
        else -> throw FreeLoginException("${channel.name} has no supported login flow", kind = LoginFailure.UNSUPPORTED)
    }

    /**
     * Loomy: SMS code login.
     *
     * Split from [start] because it needs the phone number up front. Returns the
     * `msgid` the code must be submitted with.
     */
    public suspend fun startLoomySms(phone: String): String {
        val body = jsonBody(
            "base" to loomyBase(),
            "param" to buildJsonObject {
                put("ccode", JsonPrimitive("86"))
                put("phone", JsonPrimitive(phone))
                put("expire", JsonPrimitive(LOOMY_SMS_TTL_SECONDS))
            },
        )
        val bodyText = json.encodeToString(JsonObject.serializer(), body)
        val (status, response) = postJsonSignedForStatus(
            "$LOOMY_ACCOUNT_BASE/login/phone/sendMsgCode",
            bodyText,
            loomyHeaders("POST", "/login/phone/sendMsgCode", bodyText),
        )
        if (status !in 200..299) throw FreeLoginException("Loomy 发送验证码失败（HTTP $status）", kind = LoginFailure.HTTP)
        requireLoomyOk(response)
        val data = response.objectOrNull("data")
        return data?.string("msgid")?.takeIf { it.isNotBlank() }
            ?: throw FreeLoginException("Loomy 响应缺少 msgid")
    }

    /** Completes a Loomy login with the SMS code. */
    public suspend fun finishLoomySms(phone: String, code: String, msgid: String): FreeCredential {
        val body = jsonBody(
            "base" to loomyBase(),
            "param" to buildJsonObject {
                put("ccode", JsonPrimitive("86"))
                put("phone", JsonPrimitive(phone))
                put("mcode", JsonPrimitive(code))
                put("msgid", JsonPrimitive(msgid))
                put("expire", JsonPrimitive(LOOMY_SESSION_TTL_SECONDS))
            },
        )
        val bodyText = json.encodeToString(JsonObject.serializer(), body)
        val (status, response) = postJsonSignedForStatus(
            "$LOOMY_ACCOUNT_BASE/login/phone/checkCode",
            bodyText,
            loomyHeaders("POST", "/login/phone/checkCode", bodyText),
        )
        if (status !in 200..299) throw FreeLoginException("Loomy 登录失败（HTTP $status）", kind = LoginFailure.HTTP)
        requireLoomyOk(response)
        val data = response.objectOrNull("data")
        val session = data?.string("session")?.takeIf { it.isNotBlank() }
            ?: throw FreeLoginException("Loomy 登录响应缺少 session")
        return FreeCredential(accessToken = session, accountLabel = phone)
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
                    if (cancelled) throw FreeLoginException("登录已取消", kind = LoginFailure.CANCELLED)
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
                            throw FreeLoginException("无法连接 Cline 登录服务：${error.message}", error, LoginFailure.CONNECT)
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
                throw FreeLoginException("登录等待已超时，请重新发起登录", kind = LoginFailure.TIMEOUT)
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
            throw FreeLoginException("Cline token 注册失败（HTTP $status）", kind = LoginFailure.HTTP)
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

    /**
     * LobsterAI: loopback-redirect login.
     *
     * The portal page sends the browser to `http://127.0.0.1:{port}/auth/callback`
     * with an authorization code and the `state` we sent. That server runs for
     * the life of the login, exchanges the code, and answers the browser with a
     * small "done" page so the user is not left on a spinner.
     */
    private suspend fun startLobsteraiLogin(channel: FreeChannel): PendingLogin {
        val server = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val state = java.util.UUID.randomUUID().toString()
        val sessionUuid = java.util.UUID.randomUUID().toString()
        val firstKeyfrom = System.currentTimeMillis().toString()
        val clientVersion = fetchLobsteraiVersion() ?: LOBSTERAI_FALLBACK_VERSION
        val redirect = "http://127.0.0.1:$port/auth/callback"
        val loginUrl = "$LOBSTERAI_PORTAL/portal#/login?" +
            "source=electron&redirect_uri=" + urlEncode(redirect) + "&state=" + urlEncode(state)

        var closed = false
        return PendingLogin(
            channel = channel,
            verificationUri = loginUrl,
            userCode = null,
            expiresAtMillis = System.currentTimeMillis() + LOBSTERAI_LOGIN_TIMEOUT_MS,
            poll = {
                try {
                    // Only one request is expected; the browser sends it.
                    server.soTimeout = LOBSTERAI_LOGIN_TIMEOUT_MS.toInt()
                    val connection = server.accept()
                    connection.use { socket ->
                        val requestLine = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1).readLine().orEmpty()
                        val target = requestLine.split(' ').getOrNull(1).orEmpty()
                        val params = parseQuery(target.substringAfter('?', ""))
                        val out = socket.getOutputStream()
                        val code = params["code"]
                        if (code.isNullOrBlank() || params["state"] != state) {
                            // A callback for another flow, or a forged one.
                            out.write("HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\n\r\n".toByteArray())
                            throw FreeLoginException("LobsterAI 回调参数无效")
                        }
                        val credential = exchangeLobsteraiCode(code, sessionUuid, firstKeyfrom, clientVersion)
                        val page = "<html><body><h2>登录成功，可以关闭此窗口了</h2></body></html>"
                        val bytes = page.toByteArray(Charsets.UTF_8)
                        out.write(
                            (
                                "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                                    "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                                ).toByteArray(Charsets.ISO_8859_1),
                        )
                        out.write(bytes)
                        out.flush()
                        credential
                    }
                } catch (error: FreeLoginException) {
                    throw error
                } catch (error: Exception) {
                    throw FreeLoginException("LobsterAI 登录失败：${error.message}", error, LoginFailure.CONNECT)
                }
            },
            cancel = {
                if (!closed) {
                    closed = true
                    runCatching { server.close() }
                }
            },
        )
    }

    /** Exchanges a LobsterAI authorization code for a token. */
    private suspend fun exchangeLobsteraiCode(
        code: String,
        uuid: String,
        firstKeyfrom: String,
        version: String,
    ): FreeCredential {
        val body = buildJsonObject {
            put("authCode", JsonPrimitive(code))
            put("firstKeyfrom", JsonPrimitive(firstKeyfrom))
            put("latestKeyfrom", JsonPrimitive(System.currentTimeMillis().toString()))
            put("uuid", JsonPrimitive(uuid))
            put("version", JsonPrimitive(version))
        }
        val (status, response) = postJsonForStatus(
            "$LOBSTERAI_API/api/auth/exchange",
            body,
            mapOf("User-Agent" to "LobsterAI/0.1.0", "Content-Type" to "application/json"),
        )
        if (status !in 200..299) throw FreeLoginException("LobsterAI 换取凭据失败（HTTP $status）", kind = LoginFailure.HTTP)
        // The token payload is `data`, with the display name under `data.user`.
        val data = response.objectOrNull("data") ?: response
        val access = data.string("accessToken") ?: data.string("access_token")
            ?: throw FreeLoginException("LobsterAI 响应缺少 accessToken")
        val user = data.objectOrNull("user")
        val expiresIn = data.long("expiresIn")
        return FreeCredential(
            accessToken = access,
            refreshToken = data.string("refreshToken") ?: data.string("refresh_token"),
            expiresAtMillis = if (expiresIn != null) System.currentTimeMillis() + expiresIn * 1000L else 0L,
            accountLabel = user?.string("nickname") ?: user?.string("id"),
        )
    }


    /**
     * Reads the current LobsterAI client version, which the exchange requires.
     *
     * The response nests it as `data.value.version`; a fallback is used when the
     * endpoint is unreachable. The value is validated against the client's own
     * format before use, because a malformed version fails the exchange in a way
     * that does not name the cause.
     */
    private suspend fun fetchLobsteraiVersion(): String? {
        val text = try {
            val response = client.get("$LOBSTERAI_VERSION_API") {
                header("accept", "application/json")
                header("User-Agent", "LobsterAI/0.1.0")
            }
            if (response.status.value !in 200..299) return null
            response.bodyAsText()
        } catch (error: Exception) {
            return null
        }
        return runCatching {
            json.parseToJsonElement(text).jsonObject
                .objectOrNull("data")
                ?.objectOrNull("value")
                ?.string("version")
                ?.trim()
                ?.takeIf { LOBBY_VERSION_RE.matches(it) }
        }.getOrNull()
    }


    /**
     * Raccoon: QR-code login.
     *
     * A random code names the login; the QR page carries it, the user scans it
     * in WeChat, and the server flips the code to `success` with a token. Any
     * transport hiccup is treated as `pending` so a flaky round does not abort
     * a scan the user is mid-way through.
     */
    private fun startRaccoonLogin(channel: FreeChannel): PendingLogin {
        val code = java.security.SecureRandom().let { random ->
            ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        }
        // The upstream moved the scan page from `/login/mp` to `/login`; the
        // code is passed the same way.
        val qrUrl = "$RACCOON_API/login?code=$code&appname=" + urlEncode("商汤小浣熊官网")
        val deadline = System.currentTimeMillis() + RACCOON_LOGIN_TIMEOUT_MS
        return PendingLogin(
            channel = channel,
            verificationUri = qrUrl,
            userCode = null,
            expiresAtMillis = deadline,
            isQrCode = true,
            poll = {
                while (System.currentTimeMillis() < deadline) {
                    delay(RACCOON_POLL_INTERVAL_MS)
                    // Any transport hiccup counts as "not yet": a flaky round must
                    // not abort a scan the user is part-way through.
                    val root = runCatching {
                        postJsonForStatus(
                            "$RACCOON_API/api/web/auth/v1/login_with_qrcode_code",
                            buildJsonObject { put("qrcode_code", JsonPrimitive(code)) },
                            mapOf("User-Agent" to "Raccoon Work/1.0.35 (Windows)"),
                        ).second
                    }.getOrNull() ?: continue

                    // A non-zero envelope code means the round did not count, not
                    // that the login failed; the client treats it the same way.
                    if (root.long("code") != 0L) continue
                    val data = root.objectOrNull("data") ?: continue
                    when (data.string("status")) {
                        "success" -> {
                            // A `success` without a token is not a completion; keep
                            // polling rather than storing an empty credential.
                            val token = data.string("access_token")?.takeIf { it.isNotBlank() } ?: continue
                            return@PendingLogin FreeCredential(
                                accessToken = token,
                                refreshToken = data.string("refresh_token"),
                                expiresAtMillis = jwtExpiryMillis(token),
                            )
                        }
                        "canceled" -> throw FreeLoginException("扫码登录已取消", kind = LoginFailure.CANCELLED)
                        else -> continue
                    }
                }
                throw FreeLoginException("扫码登录超时，请重新发起", kind = LoginFailure.TIMEOUT)
            },
            cancel = { },
        )
    }

    // ---- HTTP helpers ----

    /**
     * ZCode: server-mediated device authorization.
     *
     * `POST /api/v1/oauth/cli/init` returns `flow_id`, `authorize_url` and a
     * suggested poll interval; the user authorizes in the browser and
     * `GET /api/v1/oauth/cli/poll/{flow_id}` flips to `status: "ready"` with the
     * JWT and the vendor access token.
     *
     * The `Authorization` on both calls is a **locally generated 32-byte hex
     * session secret**, not a user credential — that is what the official CLI
     * does. This path deliberately avoids `POST /api/v1/oauth/token`, which has
     * been answering 500 since 2026-09-28.
     *
     * A network hiccup counts as "not yet": only a 4xx other than 408/429 is a
     * terminal failure, matching the vendor client's own rule.
     */
    private suspend fun startZcodeLogin(channel: FreeChannel): PendingLogin {
        val flowSecret = java.security.SecureRandom()
            .let { random -> ByteArray(32).also(random::nextBytes) }
            .joinToString("") { "%02x".format(it) }

        val (status, init) = postJsonForStatus(
            "$ZCODE_ORIGIN/api/v1/oauth/cli/init",
            buildJsonObject { put("provider", JsonPrimitive("bigmodel")) },
            zcodeHeaders(flowSecret),
        )
        if (status !in 200..299) throw FreeLoginException("ZCode 授权初始化失败（HTTP $status）", kind = LoginFailure.HTTP)

        val data = init.objectOrNull("data")
            ?: throw FreeLoginException("ZCode 授权初始化响应缺少 data")
        val flowId = data.string("flow_id")?.takeIf { it.isNotBlank() }
            ?: throw FreeLoginException("ZCode 授权初始化响应缺少 flow_id")
        val authorizeUrl = data.string("authorize_url")?.takeIf { it.startsWith("https://") }
            ?: throw FreeLoginException("ZCode 授权初始化响应缺少合法的 authorize_url")
        // The vendor validates that the interval is at least 1 second.
        val intervalMillis = ((data.long("poll_interval_sec") ?: 2L).takeIf { it >= 1L } ?: 2L) * 1000
        // Prefer the server's own deadline: it is what the callback enforces, so
        // polling past it only produces an opaque failure. `expires_at` is Unix
        // seconds; fall back to the local budget when it is absent or absurd.
        val serverDeadline = data.long("expires_at")
            ?.takeIf { it > 0L }
            ?.times(1000)
            ?.takeIf { it > System.currentTimeMillis() }
        val deadline = serverDeadline ?: (System.currentTimeMillis() + ZCODE_LOGIN_TIMEOUT_MS)

        return PendingLogin(
            channel = channel,
            verificationUri = authorizeUrl,
            userCode = null,
            expiresAtMillis = deadline,
            poll = {
                var failures = 0
                while (System.currentTimeMillis() < deadline) {
                    delay(intervalMillis)
                    val (pollStatus, poll) = runCatching {
                        getJsonForStatus(
                            "$ZCODE_ORIGIN/api/v1/oauth/cli/poll/" + urlEncode(flowId),
                            zcodeHeaders(flowSecret),
                        )
                    }.getOrElse {
                        if (++failures >= MAX_POLL_FAILURES) {
                            throw FreeLoginException("ZCode 轮询连续失败，请重新发起登录", it)
                        }
                        continue
                    }
                    // 5xx and 408/429 are transient; any other 4xx is terminal.
                    // The body carries a business code (`3004 invalid_flow` means
                    // the flow died or the secret does not match it), so it is
                    // surfaced rather than reduced to the bare status.
                    if (pollStatus >= 400 && pollStatus < 500 &&
                        pollStatus != 408 && pollStatus != 429
                    ) {
                        val code = poll.long("code")
                        val message = poll.string("msg")?.takeIf { it.isNotBlank() }
                        val detail = listOfNotNull(
                            code?.let { "code $it" },
                            message,
                        ).joinToString(": ")
                        throw FreeLoginException(
                            if (detail.isEmpty()) {
                                "ZCode 轮询被拒（HTTP $pollStatus）"
                            } else {
                                "ZCode 轮询被拒（HTTP $pollStatus，$detail）"
                            },
                        )
                    }
                    if (pollStatus !in 200..299) {
                        if (++failures >= MAX_POLL_FAILURES) {
                            throw FreeLoginException("ZCode 轮询连续失败，请重新发起登录")
                        }
                        continue
                    }
                    failures = 0
                    val pollData = poll.objectOrNull("data") ?: continue
                    when (pollData.string("status")) {
                        "pending" -> continue
                        "failed" -> throw FreeLoginException("ZCode 授权被拒绝或失败")
                        "ready" -> {
                            val jwt = pollData.string("token")?.takeIf { it.isNotBlank() }
                                ?: throw FreeLoginException("ZCode 授权响应缺少 token")
                            val user = pollData.objectOrNull("user")
                            val label = user?.string("name")?.takeIf { it.isNotBlank() }
                                ?: user?.string("email")?.takeIf { it.isNotBlank() }
                                ?: user?.string("user_id")
                            return@PendingLogin FreeCredential(
                                accessToken = jwt,
                                // The device id is mandatory on inference and is
                                // not bound to a real machine, so one is minted
                                // here and then reused for every later request.
                                deviceId = java.util.UUID.randomUUID().toString(),
                                accountLabel = label,
                            )
                        }
                        else -> continue
                    }
                }
                throw FreeLoginException("ZCode 授权超时，请重新发起", kind = LoginFailure.TIMEOUT)
            },
            cancel = { },
        )
    }

    /**
     * MiniMax Code: OAuth 2.0 device-code grant with PKCE.
     *
     * `POST {account}/oauth2/device/code` is a form post carrying `client_id`,
     * `scope`, `audience` and the PKCE challenge; polling the token endpoint
     * with `grant_type=urn:ietf:params:oauth:grant-type:device_code` either
     * answers `authorization_pending` or the grant. The token response must
     * carry `scope: agent.default` — without it the vendor's own client rejects
     * the credential, so the same rule is applied here.
     */
    private suspend fun startMinimaxLogin(channel: FreeChannel): PendingLogin {
        val verifier = java.security.SecureRandom()
            .let { random -> ByteArray(32).also(random::nextBytes) }
            .let { bytes -> java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) }
        val challenge = java.security.MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(Charsets.US_ASCII))
            .let { java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

        val (status, device) = postFormForStatus(
            "$MINIMAX_ACCOUNT/oauth2/device/code",
            mapOf(
                "client_id" to MINIMAX_CLIENT_ID,
                "scope" to MINIMAX_SCOPE,
                "audience" to MINIMAX_AUDIENCE,
                "code_challenge" to challenge,
                "code_challenge_method" to "S256",
            ),
        )
        if (status !in 200..299) throw FreeLoginException("MiniMax 设备授权失败（HTTP $status）", kind = LoginFailure.HTTP)

        val deviceCode = device.string("device_code")?.takeIf { it.isNotBlank() }
            ?: throw FreeLoginException("MiniMax 设备授权响应缺少 device_code")
        val userCode = device.string("user_code")
        val verificationUri = device.string("verification_uri")
            ?: device.string("verification_url")
            ?: throw FreeLoginException("MiniMax 设备授权响应缺少 verification_uri")
        val completeUri = device.string("verification_uri_complete") ?: verificationUri
        // `interval` is in seconds; the vendor client defaults to 5.
        val intervalMillis = ((device.long("interval") ?: 5L).takeIf { it > 0 } ?: 5L) * 1000
        val expiresIn = device.long("expires_in") ?: 600L
        val deadline = System.currentTimeMillis() + expiresIn * 1000

        return PendingLogin(
            channel = channel,
            verificationUri = completeUri,
            userCode = userCode,
            expiresAtMillis = deadline,
            poll = {
                while (System.currentTimeMillis() < deadline) {
                    delay(intervalMillis)
                    val (tokenStatus, token) = runCatching {
                        postFormForStatus(
                            "$MINIMAX_ACCOUNT/oauth2/token",
                            mapOf(
                                "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                                "device_code" to deviceCode,
                                "client_id" to MINIMAX_CLIENT_ID,
                                "code_verifier" to verifier,
                            ),
                        )
                    }.getOrElse { continue }

                    val error = token.string("error")
                    if (error != null) {
                        // Only these two mean "keep waiting"; anything else is final.
                        if (error == "authorization_pending" || error == "slow_down") continue
                        val description = token.string("error_description") ?: error
                        throw FreeLoginException("MiniMax 授权失败：$description")
                    }
                    if (tokenStatus !in 200..299) continue

                    val accessToken = token.string("access_token")?.takeIf { it.isNotBlank() }
                        ?: throw FreeLoginException("MiniMax 令牌响应缺少 access_token")
                    val tokenType = token.string("token_type")
                    if (tokenType == null || !tokenType.equals("bearer", ignoreCase = true)) {
                        throw FreeLoginException("MiniMax 令牌响应的 token_type 不是 Bearer")
                    }
                    val scope = token.string("scope").orEmpty()
                    if (scope.split(Regex("\\s+")).filter { it.isNotEmpty() }.none { it == MINIMAX_SCOPE }) {
                        throw FreeLoginException("MiniMax 令牌响应的 scope 不含 $MINIMAX_SCOPE")
                    }
                    val expiresAt = token.long("expires_in")
                        ?.let { System.currentTimeMillis() + it * 1000 } ?: 0L
                    return@PendingLogin FreeCredential(
                        accessToken = accessToken,
                        refreshToken = token.string("refresh_token"),
                        expiresAtMillis = expiresAt,
                        accountLabel = null,
                    )
                }
                throw FreeLoginException("MiniMax 授权超时，请重新发起", kind = LoginFailure.TIMEOUT)
            },
            cancel = { },
        )
    }

    /**
     * TRAE: loopback redirect.
     *
     * The console's `/authorization` page calls back to a local server with
     * `refreshToken`, `userJwt` and `userInfo`. Those are exchanged for an
     * access token on the OAuth host; the machine and device ids minted here
     * are reused by every later request, because a changing machine identity is
     * what the endpoint's risk control reacts to.
     *
     * The callback parameter is `auth_callback_url`. Sending `callback_url` (the
     * obvious guess) leaves the page stuck on "authorizing" forever, because the
     * vendor never learns where to call back.
     */
    private fun startTraeLogin(channel: FreeChannel): PendingLogin {
        val machineId = java.util.UUID.randomUUID().toString().replace("-", "")
        val deviceId = java.util.UUID.randomUUID().toString().replace("-", "")
        val joined = machineId + deviceId
        val traceId = if (joined.length >= 16) joined.takeLast(16) else joined.padStart(16, '0')

        val server = runCatching {
            java.net.ServerSocket(18080, 1, java.net.InetAddress.getByName("127.0.0.1"))
        }.getOrElse {
            java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        }
        // A per-flow nonce in the callback path is what makes the callback
        // trustworthy: without it any local process (or a page the user visits
        // while the dialog is open) could post its own token to the loopback
        // port and have it stored as the user's credential.
        val nonce = java.security.SecureRandom()
            .let { random -> ByteArray(16).also(random::nextBytes) }
            .joinToString("") { "%02x".format(it) }
        val callbackPath = "/authorize/$nonce"
        val callbackUrl = "http://127.0.0.1:${server.localPort}$callbackPath"

        val loginUrl = "$TRAE_CONSOLE/authorization?" + listOf(
            "login_version" to "1",
            "auth_from" to "solo",
            "login_channel" to "native_ide",
            "plugin_version" to TRAE_PLUGIN_VERSION,
            "auth_type" to "local",
            "client_id" to TRAE_CLIENT_ID,
            "redirect" to "0",
            "login_trace_id" to traceId,
            "auth_callback_url" to callbackUrl,
            "machine_id" to machineId,
            "device_id" to deviceId,
            "x_device_id" to deviceId,
            "x_machine_id" to machineId,
            "x_device_brand" to "PC",
            "x_device_type" to "PC",
            "x_os_version" to "1.0",
            "x_app_version" to TRAE_IDE_VERSION,
            "x_app_type" to "stable",
        ).joinToString("&") { (key, value) -> "$key=${urlEncode(value)}" }

        val deadline = System.currentTimeMillis() + TRAE_LOGIN_TIMEOUT_MS
        return PendingLogin(
            channel = channel,
            verificationUri = loginUrl,
            userCode = null,
            expiresAtMillis = deadline,
            poll = {
                try {
                    val query = awaitTraeCallback(server, deadline, callbackPath)
                    val refreshToken = query["refreshToken"].orEmpty()
                    val userJwt = query["userJwt"]?.let { decodeJsonParam(it) }
                    val jwtToken = userJwt?.string("Token").orEmpty()
                    val userInfo = query["userInfo"]?.let { decodeJsonParam(it) }
                    val uid = userInfo?.string("UserID") ?: userInfo?.string("userId").orEmpty()
                    val nickname = userInfo?.string("ScreenName") ?: userInfo?.string("screenName")

                    val accessToken: String
                    var newRefresh: String? = null
                    if (refreshToken.isNotEmpty()) {
                        val (status, exchange) = postJsonForStatus(
                            "$TRAE_OAUTH/cloudide/api/v3/trae/oauth/ExchangeToken",
                            buildJsonObject {
                                put("ClientID", JsonPrimitive(TRAE_CLIENT_ID))
                                put("RefreshToken", JsonPrimitive(refreshToken))
                                put("ClientSecret", JsonPrimitive("-"))
                                put("UserID", JsonPrimitive(""))
                            },
                            mapOf("User-Agent" to "Trae/0.1.52"),
                        )
                        if (status !in 200..299) {
                            throw FreeLoginException("TRAE 换取凭据失败（HTTP $status）", kind = LoginFailure.HTTP)
                        }
                        val result = exchange.objectOrNull("Result") ?: exchange.objectOrNull("result")
                            ?: throw FreeLoginException("TRAE 换取凭据响应缺少 Result")
                        accessToken = result.string("Token") ?: result.string("token")
                            ?: throw FreeLoginException("TRAE 换取凭据响应缺少 Token")
                        newRefresh = result.string("RefreshToken") ?: result.string("refreshToken")
                    } else if (jwtToken.isNotEmpty()) {
                        // No refresh token means the callback used the local
                        // token branch; the JWT is the credential as-is.
                        accessToken = jwtToken
                    } else {
                        throw FreeLoginException("TRAE 回调未携带 refreshToken 或 userJwt.Token")
                    }

                    FreeCredential(
                        accessToken = accessToken,
                        refreshToken = newRefresh ?: refreshToken.takeIf { it.isNotEmpty() },
                        accountLabel = nickname ?: uid.takeIf { it.isNotEmpty() },
                        extra = mapOf(
                            "uid" to uid,
                            "machineId" to machineId,
                            "deviceId" to deviceId,
                        ),
                    )
                } finally {
                    runCatching { server.close() }
                }
            },
            cancel = { runCatching { server.close() } },
        )
    }

    /**
     * Waits for the TRAE callback at [expectedPath] and returns its query
     * parameters.
     *
     * Only a request to the exact nonce-bearing path, carrying a token, is
     * accepted. Anything else is answered with an error and ignored, so a stray
     * request (a favicon probe, a port scan, another page posting a token) can
     * neither consume the single callback nor inject a credential.
     *
     * Every accepted socket also gets a read timeout and a header-line cap: a
     * client that connects and never finishes its headers would otherwise block
     * this coroutine until the process exits.
     */
    private suspend fun awaitTraeCallback(
        server: java.net.ServerSocket,
        deadline: Long,
        expectedPath: String,
    ): Map<String, String> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        while (System.currentTimeMillis() < deadline) {
            server.soTimeout = 1_000
            val socket = runCatching { server.accept() }.getOrNull() ?: continue
            socket.use { client ->
                // `accept()` inherits no timeout; without this a stalled client
                // holds the loop forever.
                client.soTimeout = 3_000
                val reader = runCatching {
                    java.io.BufferedReader(
                        java.io.InputStreamReader(client.getInputStream(), Charsets.ISO_8859_1),
                    )
                }.getOrNull() ?: return@use
                val requestLine = runCatching { reader.readLine() }.getOrNull().orEmpty()
                // Drain the headers so the browser's request is complete, with a
                // cap so a header flood cannot spin here.
                var headerLines = 0
                while (headerLines < MAX_CALLBACK_HEADER_LINES) {
                    val line = runCatching { reader.readLine() }.getOrNull() ?: break
                    if (line.isEmpty()) break
                    headerLines++
                }
                if (headerLines >= MAX_CALLBACK_HEADER_LINES) {
                    respond(client, 400, "Bad Request", "Too many headers.")
                    return@use
                }

                val target = requestLine.split(' ').getOrNull(1).orEmpty()
                val path = target.substringBefore('?')
                val query = if ('?' in target) target.substringAfter('?') else ""
                val params = parseQuery(query)

                // The nonce is the whole point: a request without it did not
                // come from the flow this app started.
                if (path != expectedPath) {
                    respond(client, 404, "Not Found", "Unknown callback.")
                    return@use
                }
                // A callback with no token is not a completion (the vendor page
                // may probe or redirect without parameters); keep waiting.
                val hasToken = params["refreshToken"].orEmpty().isNotEmpty() ||
                    params["userJwt"].orEmpty().isNotEmpty()
                if (!hasToken) {
                    respond(client, 400, "Bad Request", "Missing token in callback.")
                    return@use
                }
                respond(
                    client,
                    200,
                    "OK",
                    "<h2>TRAE 登录完成</h2><p>可以关闭此页面，回到 provider-go。</p>",
                )
                return@withContext params
            }
        }
        throw FreeLoginException("TRAE 登录超时，请重新发起", kind = LoginFailure.TIMEOUT)
    }

    /** Writes a minimal HTTP response so the browser tab can settle. */
    private fun respond(client: java.net.Socket, status: Int, reason: String, message: String) {
        val body = "<html><body style=\"font-family:sans-serif;padding:40px\">$message</body></html>"
        val bytes = body.toByteArray(Charsets.UTF_8)
        runCatching {
            client.getOutputStream().write(
                ("HTTP/1.1 $status $reason\r\nContent-Type: text/html; charset=utf-8\r\n" +
                    "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray(),
            )
            client.getOutputStream().write(bytes)
            client.getOutputStream().flush()
        }
    }

    /** Decodes a double-encoded JSON query parameter (TRAE sends non-ASCII twice). */
    private fun decodeJsonParam(raw: String): JsonObject? {
        runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()?.let { return it }
        val decoded = runCatching { java.net.URLDecoder.decode(raw, Charsets.UTF_8) }.getOrNull()
            ?: return null
        return runCatching { json.parseToJsonElement(decoded).jsonObject }.getOrNull()
    }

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
            throw FreeLoginException("无法连接登录端点：${error.message}", error, LoginFailure.CONNECT)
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
            throw FreeLoginException("无法连接登录端点：${error.message}", error, LoginFailure.CONNECT)
        }
        return status to parseObject(text)
    }

    private suspend fun getJsonForStatus(
        url: String,
        headers: Map<String, String>,
    ): Pair<Int, JsonObject> {
        val (status, text) = try {
            val response = client.get(url) {
                header("accept", "application/json")
                headers.forEach { (name, value) -> header(name, value) }
            }
            response.status.value to response.bodyAsText()
        } catch (error: Exception) {
            throw FreeLoginException("无法连接登录端点：${error.message}", error, LoginFailure.CONNECT)
        }
        return status to parseObject(text)
    }

    /**
     * Posts a pre-serialised body with explicit headers.
     *
     * Takes the body as a string rather than an object because the signature
     * covers those exact bytes; re-serialising an object could change them.
     */
    private suspend fun postJsonSignedForStatus(
        url: String,
        bodyText: String,
        headers: Map<String, String>,
    ): Pair<Int, JsonObject> {
        val (status, text) = try {
            val response = client.post(url) {
                headers.forEach { (name, value) -> header(name, value) }
                header("accept", "application/json")
                setBody(bodyText)
            }
            response.status.value to response.bodyAsText()
        } catch (error: Exception) {
            throw FreeLoginException("无法连接登录端点：${error.message}", error, LoginFailure.CONNECT)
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

        // ---- LobsterAI ----
        const val LOBSTERAI_API = "https://lobsterai-server.youdao.com"
        const val LOBSTERAI_PORTAL = "https://lobsterai.youdao.com"
        const val LOBSTERAI_VERSION_API =
            "https://api-overmind.youdao.com/openapi/get/luna/hardware/lobsterai/prod/update"

        /** Used only when the version endpoint is unreachable. */
        const val LOBSTERAI_FALLBACK_VERSION = "2026.9.4"

        /** The client's own version format; a mismatch fails the exchange. */
        val LOBBY_VERSION_RE = Regex("""^(\d+(?:\.\d+)*)(?:-[0-9A-Za-z.-]+)?$""")
        const val LOBSTERAI_LOGIN_TIMEOUT_MS = 600_000L

        // ---- Loomy (讯飞) ----
        const val LOOMY_ACCOUNT_BASE = "https://account.xfinfr.com"
        const val LOOMY_ACCESS_KEY_ID = "2thryby66wxi53sk"
        const val LOOMY_ACCESS_KEY_SECRET = "zsak6eadrbawz683wf5r3m2snrwj868r"
        const val LOOMY_APP_ID = "GM3LOOMY"
        const val LOOMY_OK_CODE = "000000"
        const val LOOMY_SMS_TTL_SECONDS = 300
        const val LOOMY_SESSION_TTL_SECONDS = 1_209_600

        // ---- Raccoon (商汤) ----
        const val RACCOON_API = "https://xiaohuanxiong.com"
        const val RACCOON_POLL_INTERVAL_MS = 2_000L
        const val RACCOON_LOGIN_TIMEOUT_MS = 300_000L

        // ---- ZCode (智谱) ----
        const val ZCODE_ORIGIN = "https://zcode.z.ai"

        /** The official CLI's overall budget for the authorize-then-poll flow. */
        const val ZCODE_LOGIN_TIMEOUT_MS = 300_000L

        // ---- MiniMax Code ----
        const val MINIMAX_ACCOUNT = "https://account.minimax.cn"

        /** Public client id from the vendor's own `auth.json` / asar contracts. */
        const val MINIMAX_CLIENT_ID = "mcode-public"
        const val MINIMAX_SCOPE = "agent.default"
        const val MINIMAX_AUDIENCE = "agent-backend"

        // ---- TRAE (字节) ----
        const val TRAE_CONSOLE = "https://www.trae.cn"
        const val TRAE_OAUTH = "https://api.trae.com.cn"

        /** Public client id from the vendor's own login page. */
        const val TRAE_CLIENT_ID = "en1oxy7wnw8j9n"

        /** Lowest IDE version that can reach the newer models. */
        const val TRAE_IDE_VERSION = "0.1.52"
        const val TRAE_PLUGIN_VERSION = "2.3.62834"

        /** The console flow's own budget, matching the vendor client. */
        const val TRAE_LOGIN_TIMEOUT_MS = 600_000L

        /** Cap on request headers a callback connection may send. */
        const val MAX_CALLBACK_HEADER_LINES = 100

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

/** Percent-encodes a query value. */
internal fun urlEncode(value: String): String =
    java.net.URLEncoder.encode(value, Charsets.UTF_8)

/**
 * Headers for the ZCode login calls.
 *
 * The `Authorization` is a locally generated session secret — the official CLI
 * sends its own secret the same way, and the poll endpoint authenticates the
 * flow by it rather than by a user credential.
 */
private fun zcodeHeaders(flowSecret: String): Map<String, String> = mapOf(
    "Authorization" to "Bearer $flowSecret",
    "User-Agent" to "ZCode/3.14.3",
    "HTTP-Referer" to "https://zcode.z.ai",
    "X-ZCode-App-Version" to "3.14.3",
    "X-Platform" to "win32",
)

/** Splits a query string into a map, ignoring malformed segments. */
internal fun parseQuery(query: String): Map<String, String> =
    query.split('&')
        .filter { it.isNotBlank() }
        .mapNotNull { part ->
            val index = part.indexOf('=')
            if (index <= 0) null
            else java.net.URLDecoder.decode(part.substring(0, index), Charsets.UTF_8) to
                java.net.URLDecoder.decode(part.substring(index + 1), Charsets.UTF_8)
        }
        .toMap()

/** Reads the `exp` claim of a JWT, in millis; `0` when absent or opaque. */
internal fun jwtExpiryMillis(token: String): Long {
    val payload = token.split('.').getOrNull(1) ?: return 0L
    val decoded = runCatching {
        java.util.Base64.getUrlDecoder().decode(payload.padEnd((payload.length + 3) / 4 * 4, '='))
    }.getOrNull() ?: return 0L
    val exp = runCatching {
        Json.parseToJsonElement(String(decoded, Charsets.UTF_8)).jsonObject.long("exp")
    }.getOrNull() ?: return 0L
    return exp * 1000L
}

/** Builds a JSON object from alternating key/value pairs. */
internal fun jsonBody(vararg fields: Pair<String, kotlinx.serialization.json.JsonElement>): JsonObject =
    JsonObject(fields.toMap())

/**
 * Throws unless the envelope reports success.
 *
 * The account service uses string codes and carries the human-readable reason in
 * `desc`, so that text is surfaced unchanged; the caller cannot tell a wrong
 * code from a bad phone number otherwise.
 */
private fun requireLoomyOk(response: JsonObject) {
    val code = response.string("code")
    // The account service reports success with the string "000000".
    if (code == "000000") return
    val message = response.string("desc")?.takeIf { it.isNotBlank() }
        ?: response.string("message")?.takeIf { it.isNotBlank() }
        ?: "业务错误 ${code ?: "(缺少 code)"}"
    throw FreeLoginException("Loomy 登录失败：$message")
}

/**
 * The `base` envelope every iFlytek account request carries.
 *
 * All five fields are part of the client fingerprint the account service
 * checks; the client sends `ua` naming macOS even on Windows, which is copied
 * verbatim rather than corrected.
 */
internal fun loomyBase(): JsonObject = buildJsonObject {
    put("appid", JsonPrimitive("GM3LOOMY"))
    put("modelid", JsonPrimitive("Web"))
    put("version", JsonPrimitive("1.0.0"))
    put("devid", JsonPrimitive("web"))
    put("ua", JsonPrimitive("Loomy|Desktop|Electron|macOS"))
    put("traceid", JsonPrimitive(java.util.UUID.randomUUID().toString().replace("-", "")))
}

/**
 * Builds the signed headers the iFlytek account service expects.
 *
 * The signature covers a nine-line string (method, path, query, body MD5,
 * content type, date, nonce, and two always-empty header sections), signed with
 * HMAC-SHA1. Signing only a timestamp returns 401, so the whole canonical string
 * is required. The body passed here must be byte-identical to the body sent,
 * because a second serialisation with different key order or spacing invalidates
 * the signature.
 */
internal fun loomyHeaders(method: String, path: String, body: String): Map<String, String> {
    val date = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME
        .format(java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC))
    val nonce = java.util.UUID.randomUUID().toString()
    val contentType = "application/json"
    val md5 = if (body.isEmpty()) "" else java.util.Base64.getEncoder().encodeToString(
        java.security.MessageDigest.getInstance("MD5").digest(body.toByteArray(Charsets.UTF_8)),
    )
    val stringToSign = listOf(
        method.uppercase(),
        buildEscapedPath(path),
        "",
        md5,
        contentType,
        date,
        nonce,
        "",
        "",
    ).joinToString("\n")
    val mac = javax.crypto.Mac.getInstance("HmacSHA1")
    mac.init(javax.crypto.spec.SecretKeySpec("zsak6eadrbawz683wf5r3m2snrwj868r".toByteArray(), "HmacSHA1"))
    val signature = java.util.Base64.getEncoder().encodeToString(mac.doFinal(stringToSign.toByteArray(Charsets.UTF_8)))
    return buildMap {
        put("Authorization", "account 2thryby66wxi53sk:$signature")
        put("Date", date)
        put("Nonce", nonce)
        put("Content-Type", contentType)
        if (md5.isNotEmpty()) put("Content-MD5", md5)
    }
}

/** Percent-encodes a path segment the way the iFlytek client does. */
internal fun buildEscapedPath(rawPath: String): String {
    var clean = if (rawPath.startsWith("/")) rawPath else "/$rawPath"
    if (clean.length > 1 && clean.endsWith("/")) clean = clean.dropLast(1)
    return clean.split('/').joinToString("/") { segment ->
        if (segment.isEmpty()) "" else escapeRfc3986(segment)
    }
}

/** RFC 3986 escaping: `encodeURIComponent` plus the characters it leaves alone. */
private fun escapeRfc3986(value: String): String =
    java.net.URLEncoder.encode(value, Charsets.UTF_8)
        .replace("+", "%20")
        .replace("!", "%21")
        .replace("'", "%27")
        .replace("(", "%28")
        .replace(")", "%29")
        .replace("*", "%2A")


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
