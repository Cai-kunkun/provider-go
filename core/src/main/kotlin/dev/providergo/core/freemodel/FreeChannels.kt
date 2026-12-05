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
        headers = mapOf(
            "HTTP-Referer" to "https://cline.bot",
            "X-Title" to "Cline",
            "X-IS-MULTIROOT" to "false",
            "X-CLIENT-TYPE" to "cline-sdk",
        ),
        website = "https://cline.bot",
        quotaNote = "Uses your Cline account's free allowance.",
    )

    /** Every channel, in display order. */
    public val ALL: List<FreeChannel> = listOf(KILO, OPENCODE, CLINE)

    /** Looks up a channel by its [FreeChannel.id]. */
    public fun byId(id: String): FreeChannel? = ALL.firstOrNull { it.id == id }
}
