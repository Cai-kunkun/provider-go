package dev.providergo.gateway

import dev.providergo.core.credentials.InMemoryCredentialStore
import dev.providergo.core.domain.Provider
import dev.providergo.core.domain.ProviderKey
import dev.providergo.core.freemodel.FreeAuth
import dev.providergo.core.settings.AppSettings
import dev.providergo.gateway.proxy.StaticSnapshotProvider
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.runBlocking
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

/**
 * End-to-end tests that run the gateway on a real loopback socket and talk to it
 * with a real HTTP client, against a raw-socket mock upstream.
 */
class GatewayProxyTest {
    private val startedAt = System.currentTimeMillis()
    private val mocks = java.util.Collections.synchronizedList(mutableListOf<MockUpstream>())
    private val gateways = java.util.Collections.synchronizedList(mutableListOf<EmbeddedServer<*, *>>())

    @AfterEach
    fun tearDown() {
        synchronized(gateways) {
            gateways.forEach { runCatching { it.stop(0, 300) } }
            gateways.clear()
        }
        synchronized(mocks) {
            mocks.forEach { runCatching { it.close() } }
            mocks.clear()
        }
    }

    private fun provider(id: String, baseUrl: String, defaultModel: String? = null, enabled: Boolean = true) =
        Provider(id = id, name = id, baseUrl = baseUrl, defaultModel = defaultModel, enabled = enabled)

    private fun key(id: String, providerId: String, preferred: Boolean = false) =
        ProviderKey(id = id, providerId = providerId, label = id, hint = "hint", preferred = preferred)

    private fun secretKey(providerId: String, keyId: String) = credentialAccount(providerId, keyId)

    /** Starts the gateway on a free port; returns its base URL. */
    private suspend fun startGateway(
        upstream: MockUpstream,
        providers: List<Provider>,
        keys: Map<String, List<ProviderKey>>,
        order: List<String> = providers.map { it.id },
        mappings: List<dev.providergo.core.domain.ModelMapping> = emptyList(),
        settings: AppSettings = AppSettings(),
        secrets: Map<String, String>,
        token: String = "test-token",
        freeChannels: List<dev.providergo.core.freemodel.FreeChannel> = emptyList(),
    ): String {
        mocks += upstream
        val store = InMemoryCredentialStore()
        secrets.forEach { (account, value) -> store.put(CREDENTIAL_SERVICE, account, value) }

        val snapshot = dev.providergo.gateway.proxy.RoutingSnapshot(
            providers = providers,
            keysByProvider = keys,
            mappings = mappings,
            orderedProviderIds = order,
            settings = settings,
            freeChannels = freeChannels,
        )
        val deps = GatewayDependencies(
            snapshotProvider = dev.providergo.gateway.proxy.StaticSnapshotProvider(snapshot),
            credentials = store,
            credentialService = CREDENTIAL_SERVICE,
            instance = InstanceInfo("127.0.0.1", 0, token, 1, "test"),
            settings = { settings },
            startedAtMillis = startedAt,
        )
        val server = embeddedServer(Netty, port = 0, host = "127.0.0.1") { installGateway(deps) }
        server.start(wait = false)
        gateways += server
        return "http://127.0.0.1:${server.engine.resolvedConnectors().first().port}"
    }

    private fun withClient(block: suspend (HttpClient) -> Unit) = runBlocking {
        val client = HttpClient(CIO) { expectSuccess = false }
        try {
            block(client)
        } finally {
            client.close()
        }
    }

    private suspend fun HttpClient.chat(base: String, body: String) = post("$base/v1/chat/completions") {
        contentType(ContentType.Application.Json)
        setBody(body)
    }

    @Test
    fun `forwards non-streaming requests and injects auth`() = withClient { client ->
        val upstream = MockUpstream()
        val base = startGateway(
            upstream = upstream,
            providers = listOf(provider("p1", "http://127.0.0.1:${upstream.port}/v1")),
            keys = mapOf("p1" to listOf(key("k1", "p1"))),
            secrets = mapOf(secretKey("p1", "k1") to "sk-test-123"),
        )
        val response = client.chat(base, """{"model":"gpt-4o","messages":[{"role":"user","content":"hello"}]}""")
        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(response.bodyAsText().contains("chat.completion"))

        val recorded = upstream.requests.single()
        assertEquals("Bearer sk-test-123", recorded.authorization)
        assertEquals("/v1/chat/completions", recorded.path)
        assertTrue(recorded.body.contains("\"hello\""))
    }

    @Test
    fun `streams SSE progressively without buffering`() = withClient { client ->
        val upstream = MockUpstream()
        upstream.script(
            MockUpstream.Scripted.Sse(
                listOf(
                    "data: {\"choices\":[{\"delta\":{\"content\":\"a\"}}]}\n\n",
                    "data: {\"choices\":[{\"delta\":{\"content\":\"b\"}}]}\n\n",
                    "data: [DONE]\n\n",
                ),
                delayMillis = 150,
            ),
        )
        val base = startGateway(
            upstream = upstream,
            providers = listOf(provider("p1", "http://127.0.0.1:${upstream.port}/v1")),
            keys = mapOf("p1" to listOf(key("k1", "p1"))),
            secrets = mapOf(secretKey("p1", "k1") to "sk"),
        )

        // Read the body incrementally and record arrival times. If the gateway
        // buffered the whole stream, all chunks would arrive together.
        val arrivals = mutableListOf<Long>()
        val start = System.nanoTime()
        client.preparePost("$base/v1/chat/completions") {
            contentType(ContentType.Application.Json)
            setBody("""{"model":"gpt-4o","stream":true,"messages":[]}""")
        }.execute { response ->
            assertEquals(HttpStatusCode.OK, response.status)
            val channel = response.bodyAsChannel()
            val buffer = ByteArray(256)
            val text = StringBuilder()
            while (true) {
                val read = channel.readAvailable(buffer, 0, buffer.size)
                if (read == -1) break
                if (read > 0) {
                    text.append(String(buffer, 0, read))
                    arrivals += (System.nanoTime() - start) / 1_000_000
                }
            }
            assertTrue(text.contains("data: [DONE]"), "body=[$text]")
        }

        assertEquals(1, upstream.streamingCalls.get())
        // The upstream spaces chunks by 150ms, so three chunks span ~300ms. A
        // buffering proxy would deliver them at the same instant (<50ms spread).
        // The threshold sits at 100ms rather than 150ms so a busy machine that
        // coalesces one read still distinguishes the two behaviours.
        val spread = arrivals.last() - arrivals.first()
        assertTrue(spread >= 100, "SSE was buffered: chunk arrival spread was ${spread}ms")
    }

    @Test
    fun `applies model mapping and keeps passthrough for unmapped`() = withClient { client ->
        val upstream = MockUpstream()
        val base = startGateway(
            upstream = upstream,
            providers = listOf(provider("p1", "http://127.0.0.1:${upstream.port}/v1")),
            keys = mapOf("p1" to listOf(key("k1", "p1"))),
            mappings = listOf(dev.providergo.core.domain.ModelMapping("fast", "gpt-4o-mini")),
            secrets = mapOf(secretKey("p1", "k1") to "sk"),
        )
        client.chat(base, """{"model":"fast","messages":[]}""")
        assertTrue(upstream.requests.last().body.contains("\"model\":\"gpt-4o-mini\""))
        client.chat(base, """{"model":"unmapped-model","messages":[]}""")
        assertTrue(upstream.requests.last().body.contains("\"model\":\"unmapped-model\""))
    }

    @Test
    fun `uses provider default model when request omits model`() = withClient { client ->
        val upstream = MockUpstream()
        val base = startGateway(
            upstream = upstream,
            providers = listOf(provider("p1", "http://127.0.0.1:${upstream.port}/v1", defaultModel = "provider-default")),
            keys = mapOf("p1" to listOf(key("k1", "p1"))),
            secrets = mapOf(secretKey("p1", "k1") to "sk"),
        )
        client.chat(base, """{"messages":[]}""")
        assertTrue(upstream.requests.last().body.contains("\"model\":\"provider-default\""))
    }

    @Test
    fun `fails over to the next key on 401`() = withClient { client ->
        val upstream = MockUpstream()
        upstream.script(
            MockUpstream.Scripted.Json(401, """{"error":{"message":"bad key"}}"""),
            MockUpstream.Scripted.Json(200, MockUpstream.DEFAULT_BODY),
        )
        val base = startGateway(
            upstream = upstream,
            providers = listOf(provider("p1", "http://127.0.0.1:${upstream.port}/v1")),
            keys = mapOf("p1" to listOf(key("k1", "p1"), key("k2", "p1"))),
            secrets = mapOf(secretKey("p1", "k1") to "sk-bad", secretKey("p1", "k2") to "sk-good"),
        )
        val response = client.chat(base, """{"model":"m","messages":[]}""")
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(listOf("Bearer sk-bad", "Bearer sk-good"), upstream.requests.map { it.authorization })
    }

    @Test
    fun `fails over to the next provider`() = withClient { client ->
        val upstream = MockUpstream()
        upstream.script(
            MockUpstream.Scripted.Json(500, """{"error":{"message":"boom"}}"""),
            MockUpstream.Scripted.Json(200, MockUpstream.DEFAULT_BODY),
        )
        val base = startGateway(
            upstream = upstream,
            providers = listOf(
                provider("p1", "http://127.0.0.1:${upstream.port}/v1"),
                provider("p2", "http://127.0.0.1:${upstream.port}/v1"),
            ),
            keys = mapOf("p1" to listOf(key("k1", "p1")), "p2" to listOf(key("k2", "p2"))),
            order = listOf("p1", "p2"),
            secrets = mapOf(secretKey("p1", "k1") to "sk-1", secretKey("p2", "k2") to "sk-2"),
        )
        val response = client.chat(base, """{"model":"m","messages":[]}""")
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(listOf("Bearer sk-1", "Bearer sk-2"), upstream.requests.map { it.authorization })
    }

    @Test
    fun `does not retry a 400 client error`() = withClient { client ->
        val upstream = MockUpstream()
        upstream.script(
            MockUpstream.Scripted.Json(400, """{"error":{"message":"bad request"}}"""),
            MockUpstream.Scripted.Json(200, MockUpstream.DEFAULT_BODY),
        )
        val base = startGateway(
            upstream = upstream,
            providers = listOf(provider("p1", "http://127.0.0.1:${upstream.port}/v1")),
            keys = mapOf("p1" to listOf(key("k1", "p1"), key("k2", "p1"))),
            secrets = mapOf(secretKey("p1", "k1") to "sk-1", secretKey("p1", "k2") to "sk-2"),
        )
        val response = client.chat(base, """{"model":"m","messages":[]}""")
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals(1, upstream.count())
    }

    @Test
    fun `never leaks the api key in an upstream error body`() = withClient { client ->
        val upstream = MockUpstream()
        upstream.script(
            MockUpstream.Scripted.Json(401, """{"error":{"message":"invalid key sk-secret-value"}}"""),
        )
        val base = startGateway(
            upstream = upstream,
            providers = listOf(provider("p1", "http://127.0.0.1:${upstream.port}/v1")),
            keys = mapOf("p1" to listOf(key("k1", "p1"))),
            secrets = mapOf(secretKey("p1", "k1") to "sk-secret-value"),
        )
        val body = client.chat(base, """{"model":"m","messages":[]}""").bodyAsText()
        assertTrue(!body.contains("sk-secret-value"), "secret leaked: $body")
        assertTrue(body.contains("[redacted]"), body)
    }

    @Test
    fun `returns 503 when no provider is configured`() = withClient { client ->
        val base = startGateway(
            upstream = MockUpstream(),
            providers = emptyList(),
            keys = emptyMap(),
            secrets = emptyMap(),
        )
        assertEquals(HttpStatusCode.ServiceUnavailable, client.chat(base, """{"model":"m","messages":[]}""").status)
    }

    @Test
    fun `aggregates models from every provider with a provider prefix`() = withClient { client ->
        val upstreamA = MockUpstream().apply { modelIds = listOf("model-a1", "model-a2") }
        val upstreamB = MockUpstream().apply { modelIds = listOf("model-b1") }
        val base = startGateway(
            upstream = upstreamA,
            providers = listOf(
                provider("p1", "http://127.0.0.1:${upstreamA.port}/v1").copy(name = "alpha"),
                provider("p2", "http://127.0.0.1:${upstreamB.port}/v1").copy(name = "beta"),
            ),
            keys = mapOf("p1" to listOf(key("k1", "p1")), "p2" to listOf(key("k2", "p2"))),
            order = listOf("p1", "p2"),
            secrets = mapOf(secretKey("p1", "k1") to "sk-a", secretKey("p2", "k2") to "sk-b"),
        )
        mocks += upstreamB

        val body = client.get("$base/v1/models").bodyAsText()
        assertTrue(body.contains("\"alpha/model-a1\""), body)
        assertTrue(body.contains("\"alpha/model-a2\""), body)
        assertTrue(body.contains("\"beta/model-b1\""), body)
        // Upstream extras are preserved.
        assertTrue(body.contains("context_window"), body)
    }

    @Test
    fun `a provider-prefixed model is routed to that provider`() = withClient { client ->
        val upstreamA = MockUpstream()
        val upstreamB = MockUpstream()
        val base = startGateway(
            upstream = upstreamA,
            providers = listOf(
                provider("p1", "http://127.0.0.1:${upstreamA.port}/v1").copy(name = "alpha"),
                provider("p2", "http://127.0.0.1:${upstreamB.port}/v1").copy(name = "beta"),
            ),
            keys = mapOf("p1" to listOf(key("k1", "p1")), "p2" to listOf(key("k2", "p2"))),
            order = listOf("p1", "p2"),
            secrets = mapOf(secretKey("p1", "k1") to "sk-a", secretKey("p2", "k2") to "sk-b"),
        )
        mocks += upstreamB

        val response = client.chat(base, """{"model":"beta/model-b1","messages":[]}""")
        assertEquals(HttpStatusCode.OK, response.status)

        // Only the pinned provider was contacted, and the prefix was stripped.
        assertEquals(0, upstreamA.count())
        val recorded = upstreamB.requests.single()
        assertEquals("Bearer sk-b", recorded.authorization)
        assertTrue(recorded.body.contains("\"model\":\"model-b1\""), recorded.body)
    }

    @Test
    fun `a model with a slash but unknown prefix passes through unchanged`() = withClient { client ->
        val upstream = MockUpstream()
        val base = startGateway(
            upstream = upstream,
            providers = listOf(provider("p1", "http://127.0.0.1:${upstream.port}/v1").copy(name = "alpha")),
            keys = mapOf("p1" to listOf(key("k1", "p1"))),
            secrets = mapOf(secretKey("p1", "k1") to "sk"),
        )
        client.chat(base, """{"model":"meta-llama/Llama-3","messages":[]}""")
        assertTrue(upstream.requests.last().body.contains("meta-llama/Llama-3"))
    }

    @Test
    fun `falls back to configured models when upstream listing fails`() = withClient { client ->
        val upstream = MockUpstream()
        upstream.modelsStatus = 500
        val base = startGateway(
            upstream = upstream,
            providers = listOf(
                provider("p1", "http://127.0.0.1:${upstream.port}/v1", defaultModel = "provider-default-model"),
            ),
            keys = mapOf("p1" to listOf(key("k1", "p1"))),
            mappings = listOf(dev.providergo.core.domain.ModelMapping("fast", "gpt-4o-mini")),
            secrets = mapOf(secretKey("p1", "k1") to "sk"),
        )
        val body = client.get("$base/v1/models").bodyAsText()
        // The configured default is still listed, prefixed with its provider.
        assertTrue(body.contains("/provider-default-model"), body)
        // Mappings stay unprefixed: they are gateway-level aliases.
        assertTrue(body.contains("\"fast\""), body)
    }

    @Test
    fun `management endpoint requires a bearer token`() = withClient { client ->
        val base = startGateway(
            upstream = MockUpstream(),
            providers = emptyList(),
            keys = emptyMap(),
            secrets = emptyMap(),
            token = "secret-token",
        )
        assertEquals(HttpStatusCode.Unauthorized, client.get("$base/_admin/health").status)
        val ok = client.get("$base/_admin/health") { header("Authorization", "Bearer secret-token") }
        assertEquals(HttpStatusCode.OK, ok.status)
        val info = ok.bodyAsText()
        assertTrue(info.contains("settings"), info)
    }

    // ---- Free channels ----

    private fun freeChannel(
        id: String,
        name: String,
        baseUrl: String,
        auth: dev.providergo.core.freemodel.FreeAuth,
        staticToken: String? = null,
    ) = dev.providergo.core.freemodel.FreeChannel(
        id = id,
        name = name,
        baseUrl = baseUrl,
        auth = auth,
        staticToken = staticToken,
        headers = mapOf("x-title" to "provider-go"),
    )

    @Test
    fun `a pin to a free channel routes to it and strips the prefix`() = withClient { client ->
        val upstream = MockUpstream()
        val base = startGateway(
            upstream = upstream,
            providers = emptyList(),
            keys = emptyMap(),
            secrets = emptyMap(),
            freeChannels = listOf(
                freeChannel("kilo", "Kilo", "http://127.0.0.1:${upstream.port}/v1", FreeAuth.NONE),
            ),
        )

        val response = client.chat(base, """{"model":"Kilo/some-model","messages":[]}""")
        assertEquals(HttpStatusCode.OK, response.status)

        val recorded = upstream.requests.single()
        assertEquals("/v1/chat/completions", recorded.path)
        assertTrue(recorded.body.contains("\"model\":\"some-model\""), recorded.body)
        // The defining property of a keyless channel: no auth header at all.
        assertEquals(null, recorded.authorization)
        assertEquals("provider-go", recorded.headers["x-title"])
    }

    @Test
    fun `a static-token free channel sends its public bearer`() = withClient { client ->
        val upstream = MockUpstream()
        val base = startGateway(
            upstream = upstream,
            providers = emptyList(),
            keys = emptyMap(),
            secrets = emptyMap(),
            freeChannels = listOf(
                freeChannel("opencode", "OpenCode", "http://127.0.0.1:${upstream.port}/v1", FreeAuth.STATIC_TOKEN, "public"),
            ),
        )
        client.chat(base, """{"model":"OpenCode/deepseek-v4-free","messages":[]}""")
        assertEquals("Bearer public", upstream.requests.single().authorization)
    }

    @Test
    fun `an unpinned model never falls through to a free channel`() = withClient { client ->
        val upstream = MockUpstream()
        val base = startGateway(
            upstream = upstream,
            providers = emptyList(),
            keys = emptyMap(),
            secrets = emptyMap(),
            freeChannels = listOf(
                freeChannel("kilo", "Kilo", "http://127.0.0.1:${upstream.port}/v1", FreeAuth.NONE),
            ),
        )
        // A free channel is only reachable by an explicit pin, so an ordinary
        // model id must not silently route a user's prompt into a public pool.
        val status = client.chat(base, """{"model":"gpt-4o","messages":[]}""").status
        assertEquals(HttpStatusCode.ServiceUnavailable, status)
        assertEquals(0, upstream.count())
    }

    @Test
    fun `a device-code channel without a credential is not routable`() = withClient { client ->
        val upstream = MockUpstream()
        val base = startGateway(
            upstream = upstream,
            providers = emptyList(),
            keys = emptyMap(),
            secrets = emptyMap(),
            freeChannels = listOf(
                freeChannel("cline", "Cline", "http://127.0.0.1:${upstream.port}/api/v1", FreeAuth.DEVICE_CODE),
            ),
        )
        val status = client.chat(base, """{"model":"Cline/cline-free/x","messages":[]}""").status
        // The planner still produces an attempt; the engine reports the missing
        // credential rather than sending an unauthenticated request.
        assertEquals(HttpStatusCode.BadGateway, status)
        assertEquals(0, upstream.count())
    }

    @Test
    fun `free channel models are listed under their channel prefix`() = withClient { client ->
        val upstream = MockUpstream().apply { modelIds = listOf("free-a", "free-b") }
        val base = startGateway(
            upstream = upstream,
            providers = emptyList(),
            keys = emptyMap(),
            secrets = emptyMap(),
            freeChannels = listOf(
                freeChannel("kilo", "Kilo", "http://127.0.0.1:${upstream.port}/v1", FreeAuth.NONE),
            ),
        )
        val body = client.get("$base/v1/models").bodyAsText()
        assertTrue(body.contains("\"Kilo/free-a\""), body)
        assertTrue(body.contains("\"Kilo/free-b\""), body)
        assertTrue(body.contains("\"provider_go_free\":true"), body)
        // The listing request itself must be keyless too.
        assertEquals(null, upstream.requests.single().authorization)
    }

    @Test
    fun `a provider name wins a collision with a free channel name`() = withClient { client ->
        val upstream = MockUpstream()
        val base = startGateway(
            upstream = upstream,
            providers = listOf(provider("p1", "http://127.0.0.1:${upstream.port}/v1").copy(name = "Shared")),
            keys = mapOf("p1" to listOf(key("k1", "p1"))),
            secrets = mapOf(secretKey("p1", "k1") to "sk-real"),
            freeChannels = listOf(
                freeChannel("shared", "Shared", "http://127.0.0.1:${upstream.port}/v1", FreeAuth.NONE),
            ),
        )
        // The pinned name is routed to the configured provider, not the channel,
        // so a user's own credential is used.
        client.chat(base, """{"model":"Shared/m","messages":[]}""")
        assertEquals("Bearer sk-real", upstream.requests.single().authorization)
    }
}
