package dev.providergo.core.freemodel

/**
 * The free channels compiled into provider-go.
 *
 * Each entry was verified against the live upstream before being added; the
 * `beyond` notes record what the check actually returned so a later reader can
 * tell a verified channel from a guessed one.
 *
 * Sources for the endpoints and client identity:
 * - Kilo.ai and OpenCode are public, documented gateways; the request shape was
 *   confirmed with a real `POST /chat/completions`.
 * - Cline and ZCode use device-code style logins. Their client ids and endpoint
 *   paths come from the `dsh-our-free-model` project (MIT, © Ebony-Vinyl), whose
 *   channel definitions were themselves reconstructed by probing the official
 *   clients. Only the endpoint/constant facts are reused here; none of its code.
 */
public object FreeChannels {
    /**
     * Kilo.ai's public gateway.
     *
     * Verified 2026-12-05: `GET /models` and `POST /chat/completions` both answer
     * 200 with no credential. Sending any `Authorization` header at all makes it
     * answer 401 (`INVALID_TOKEN`), so this channel must be sent with **no** auth
     * header.
     *
     * The upstream states on its model cards that free-pool prompts may be
     * logged and used to improve its service, hence [quotaNote].
     */
    public val KILO: FreeChannel = FreeChannel(
        id = "kilo",
        name = "Kilo",
        baseUrl = "https://ai-gateway.kilo.ai/api/v1",
        auth = FreeAuth.NONE,
        headers = mapOf(
            "http-referer" to "https://kilo.ai/",
            "x-title" to "provider-go",
        ),
        website = "https://kilo.ai/",
        quotaNote = "Public free pool. Prompts may be logged upstream; do not send secrets.",
    )

    /**
     * OpenCode's free lane.
     *
     * Verified 2026-12-05: `GET /models` answers 200 without a credential, and
     * `POST /chat/completions` accepts the pooled `Bearer public` credential.
     * The free models are rate-limited per egress IP; this machine's first
     * request already answered 429 `FreeUsageLimitError`, which is a quota
     * signal, not a routing failure — the gateway surfaces it verbatim.
     *
     * Models served by this lane carry a `-free` suffix.
     */
    public val OPENCODE: FreeChannel = FreeChannel(
        id = "opencode",
        name = "OpenCode",
        baseUrl = "https://opencode.ai/inference/openai/v1",
        auth = FreeAuth.STATIC_TOKEN,
        staticToken = "public",
        headers = mapOf("user-agent" to "provider-go"),
        website = "https://opencode.ai/",
        quotaNote = "Free usage is limited per IP each day; 429 means the daily quota is spent.",
    )

    /**
     * Cline's account channel.
     *
     * Login: WorkOS device-code flow (verified 2026-12-05 — the device
     * authorization endpoint answers a real `device_code`/`user_code` pair).
     * Inference is OpenAI Chat Completions at `{api}/api/v1/chat/completions`,
     * so the transparent proxy can carry it.
     *
     * The free models live only in the `free` array of
     * `GET /api/v1/ai/cline/recommended-models`; they are absent from the full
     * `/api/v1/models` list, so that listing is not used for discovery here.
     */
    public val CLINE: FreeChannel = FreeChannel(
        id = "cline",
        name = "Cline",
        baseUrl = "https://api.cline.bot/api/v1",
        auth = FreeAuth.DEVICE_CODE,
        loginStyle = LoginStyle.DEVICE_CODE,
        headers = mapOf(
            "HTTP-Referer" to "https://cline.bot",
            "X-Title" to "Cline",
            "X-IS-MULTIROOT" to "false",
            "X-CLIENT-TYPE" to "cline-sdk",
        ),
        // The free models are only in the `free` array of this listing; the full
        // `/models` list does not contain any `cline-free/*` id.
        modelsPath = "https://api.cline.bot/api/v1/ai/cline/recommended-models",
        website = "https://cline.bot",
        quotaNote = "Uses your Cline account's free allowance.",
    )

    /**
     * LobsterAI (有道).
     *
     * Login: the portal page redirects to a loopback server provider-go runs,
     * and the authorization code is exchanged for a token. Verified 2026-12-05:
     * the portal answers 200 and the version endpoint returns a real
     * date-stamped build, which the exchange requires.
     *
     * Inference is OpenAI Chat Completions at
     * `{api}/api/proxy/v1/chat/completions`, so the proxy can carry it. The
     * client-capability header is mandatory: without it the upstream answers an
     * opaque rejection.
     */
    public val LOBSTERAI: FreeChannel = FreeChannel(
        id = "lobsterai",
        name = "LobsterAI",
        baseUrl = "https://lobsterai-server.youdao.com/api/proxy/v1",
        auth = FreeAuth.DEVICE_CODE,
        loginStyle = LoginStyle.LOOPBACK_REDIRECT,
        headers = mapOf(
            "X-LobsterAI-Client-Capabilities" to "kimi-k3-agentic-v1,thinking-level-control-v1",
            "User-Agent" to "LobsterAI/0.1.0",
        ),
        // The listing lives at the API root, not under the proxy prefix.
        modelsPath = "https://lobsterai-server.youdao.com/api/models/available",
        website = "https://lobsterai.youdao.com",
        quotaNote = "Uses your LobsterAI account's allowance.",
    )

    /**
     * Loomy (讯飞).
     *
     * Login: phone number + SMS code. Verified 2026-12-05: the chat endpoint
     * answers `100002 缺少 token` without a credential, so the channel is live.
     *
     * The account requests are HMAC-SHA1 signed with the client's published
     * key, which is why [LoomyLoginClient] carries its own signing code.
     */
    public val LOOMY: FreeChannel = FreeChannel(
        id = "loomy",
        name = "Loomy",
        baseUrl = "https://loomyad.xunfei.cn/api/v1",
        auth = FreeAuth.DEVICE_CODE,
        loginStyle = LoginStyle.SMS_CODE,
        headers = mapOf("User-Agent" to "Loomy/1.0"),
        website = "https://loomy.xunfei.cn",
        quotaNote = "Uses your Loomy account's allowance.",
    )

    /**
     * Raccoon (商汤).
     *
     * Login: scan a QR code rendered from a WeChat login page; provider-go
     * polls until the scan completes. Verified 2026-12-05: the chat endpoint
     * answers 401 `authorization_empty_error` without a token, so it is live.
     */
    public val RACCOON: FreeChannel = FreeChannel(
        id = "raccoon",
        name = "Raccoon",
        baseUrl = "https://xiaohuanxiong.com/api/web/llm/v2",
        auth = FreeAuth.DEVICE_CODE,
        loginStyle = LoginStyle.QR_CODE,
        headers = mapOf(
            "User-Agent" to "Raccoon Work/1.0.35 (Windows)",
            "X-Client-Platform" to "desktop-windows",
            "X-Client-Version" to "v1.0.35",
        ),
        modelsPath = "/model_catalog",
        website = "https://xiaohuanxiong.com",
        quotaNote = "Uses your Raccoon account's allowance.",
    )

    /**
     * ZCode (智谱 z.ai free quota).
     *
     * Login: server-mediated device authorization (`POST /api/v1/oauth/cli/init`
     * then `GET /api/v1/oauth/cli/poll/{flow_id}`). The flow deliberately
     * bypasses `POST /api/v1/oauth/token`, which has been answering 500 since
     * 2026-09-28 — the poll response carries the token directly.
     *
     * Inference is **Anthropic Messages** at
     * `{origin}/api/v1/zcode-plan/anthropic/v1/messages`; the free lane answers
     * `404 page not found` on any OpenAI path, so the OpenAI shape is not an
     * option here. The engine translates.
     *
     * `X-Device-Mid` is mandatory on inference (`400 code 3001` without it) but
     * its value is not bound to a real device, so provider-go generates and
     * persists one per install.
     */
    public val ZCODE: FreeChannel = FreeChannel(
        id = "zcode",
        name = "ZCode",
        baseUrl = "https://zcode.z.ai",
        auth = FreeAuth.DEVICE_CODE,
        protocol = FreeWireProtocol.ANTHROPIC_MESSAGES,
        loginStyle = LoginStyle.DEVICE_CODE,
        headers = mapOf(
            "User-Agent" to "ZCode/3.14.3",
            "HTTP-Referer" to "https://zcode.z.ai",
            "X-ZCode-App-Version" to "3.14.3",
            "X-Release-Channel" to "stable",
            "X-Client-Language" to "zh-CN",
            "X-Client-Timezone" to "Asia/Shanghai",
            "X-Platform" to "win32",
            "X-Os-Category" to "windows",
            "anthropic-version" to "2023-06-01",
        ),
        modelsPath = "/api/v1/client/configs?app_version=3.14.3&platform=unknown",
        chatPath = "/api/v1/zcode-plan/anthropic/v1/messages",
        modelsStyle = FreeModelsStyle.ZCODE_CONFIGS,
        publicModels = true,
        identity = FreeIdentity.ZCODE,
        website = "https://zcode.z.ai",
        quotaNote = "Uses your ZCode account's free token allowance. Device id is generated locally.",
    )

    /**
     * MiniMax Code (中国版).
     *
     * Login: OAuth 2.0 device-code grant with PKCE S256 against
     * `https://account.minimax.cn/oauth2/device/code`. The token response's
     * `scope` must contain `agent.default` or the credential is invalid — that
     * check is enforced by the vendor's own client and repeated here.
     *
     * Inference is **Anthropic Messages** at
     * `https://agent.minimax.cn/mavis/api/v1/llm/v1/messages`. The tokens are
     * not JWTs (`mmoat_` prefix, 60 chars, no dots), so expiry can only come
     * from the response's `expires_in`.
     */
    public val MINIMAX: FreeChannel = FreeChannel(
        id = "minimax",
        name = "MiniMax",
        baseUrl = "https://agent.minimax.cn",
        auth = FreeAuth.DEVICE_CODE,
        protocol = FreeWireProtocol.ANTHROPIC_MESSAGES,
        loginStyle = LoginStyle.DEVICE_CODE,
        headers = mapOf(
            "User-Agent" to "MiniMax-Code/1.0",
            "Accept-Language" to "zh-CN",
        ),
        modelsPath = "/mavis/api/v1/models?region=cn&buildEnv=prod",
        chatPath = "/mavis/api/v1/llm/v1/messages",
        modelsStyle = FreeModelsStyle.MINIMAX_MODELS,
        website = "https://agent.minimax.cn",
        quotaNote = "Uses your MiniMax Code account's allowance.",
    )

    /**
     * TRAE (字节跳动 TRAE IDE).
     *
     * Login: loopback redirect. The console page calls back to a local server
     * carrying `refreshToken` / `userInfo` / `userJwt`; the token is then
     * exchanged for an access token on the OAuth host.
     *
     * Inference is **not** OpenAI and not Messages: it is SOLO
     * (`POST /api/agent/v3/llm_utils_chat`) with a custom SSE event grammar
     * (`output` / `token_usage` / `done` / `error`). Both directions are
     * translated by [TraeWire].
     *
     * Identity headers (`X-App-Id`, `X-Ide-Version`, `X-Machine-Id`,
     * `X-Device-Id`) are admission requirements, not decoration: the upstream
     * decides model availability from the IDE version and rejects a request
     * without the machine identity.
     */
    public val TRAE: FreeChannel = FreeChannel(
        id = "trae",
        name = "TRAE",
        baseUrl = "https://trae-api-cn.mchost.guru",
        auth = FreeAuth.DEVICE_CODE,
        protocol = FreeWireProtocol.VENDOR_SPECIFIC,
        loginStyle = LoginStyle.LOOPBACK_REDIRECT,
        authPrefix = "Cloud-IDE-JWT",
        headerStyle = FreeHeaderStyle.TRAE,
        headers = mapOf(
            "User-Agent" to "Trae/0.1.52",
            "X-App-Id" to "6eefa01c-1036-4c7e-9ca5-d891f63bfcd8",
            "X-App-Version" to "default",
            "X-Ide-Version" to "0.1.52",
            "X-Ide-Version-Code" to "20260811",
            "X-App-Version-Code" to "20260811",
            "X-Ide-Version-Type" to "stable",
            "X-Device-Type" to "macos",
            "X-Device-Brand" to "Apple",
            "X-OS-Version" to "macOS 15.7.4",
            "Request-Traffic-Type" to "prod",
        ),
        modelsPath = "",
        chatPath = "/api/agent/v3/llm_utils_chat",
        modelsStyle = FreeModelsStyle.OPENAI_DATA,
        vendorFunction = "solo_agent",
        fixedModels = listOf(
            "DeepSeek-V4-Flash-Official",
            "Doubao-Seed-2.1-Pro",
            "seed-code-pro-0430",
            "Doubao-Seed-2.1-Turbo",
            "Doubao-Seed-2.0-Code",
            "glm-5.2",
            "glm-5-turbo",
            "glm-5",
            "DeepSeek-V4-Pro",
            "DeepSeek-V4-Flash",
            "kimi-k3",
            "kimi-k2.7-code",
            "kimi-k2.6",
            "minimax-m3",
            "qwen-3.7-plus",
        ),
        website = "https://www.trae.cn",
        quotaNote = "Uses your TRAE account's free allowance.",
    )

    /** Every channel, in display order. */
    public val ALL: List<FreeChannel> =
        listOf(KILO, OPENCODE, CLINE, LOBSTERAI, LOOMY, RACCOON, ZCODE, MINIMAX, TRAE)

    /** Looks up a channel by its [FreeChannel.id]. */
    public fun byId(id: String): FreeChannel? = ALL.firstOrNull { it.id == id }
}
