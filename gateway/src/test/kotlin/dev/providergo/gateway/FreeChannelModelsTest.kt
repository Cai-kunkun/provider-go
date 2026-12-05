package dev.providergo.gateway

import dev.providergo.core.credentials.InMemoryCredentialStore
import dev.providergo.core.freemodel.FreeAuth
import dev.providergo.core.freemodel.FreeChannel
import dev.providergo.core.freemodel.FreeCredential
import dev.providergo.core.freemodel.FreeModelsStyle
import dev.providergo.core.freemodel.encodeFreeCredential
import dev.providergo.core.settings.AppSettings
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import kotlinx.coroutines.runBlocking
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

/**
 * The per-channel model catalog parsers.
 *
 * Every upstream invents its own listing shape, and a misread catalogue is
 * indistinguishable from a dead channel in the UI. These tests pin each shape
 * against a body copied from the upstream's documented response.
 */
class FreeChannelModelsTest {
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

    private fun withClient(block: suspend (HttpClient) -> Unit) = runBlocking {
        val client = HttpClient(CIO) { expectSuccess = false }
        try {
            block(client)
        } finally {
            client.close()
        }
    }

    private suspend fun startGateway(
        upstream: MockUpstream,
        channel: FreeChannel,
        stored: String? = null,
        listing: String,
    ): String {
        mocks += upstream
        upstream.modelsBody = listing
        val store = InMemoryCredentialStore()
        if (stored != null) {
            store.put(CREDENTIAL_SERVICE, FreeChannel.credentialAccount(channel.id), stored)
        }
        val settings = AppSettings()
        val snapshot = dev.providergo.gateway.proxy.RoutingSnapshot(
            providers = emptyList(),
            keysByProvider = emptyMap(),
            mappings = emptyList(),
            orderedProviderIds = emptyList(),
            settings = settings,
            freeChannels = listOf(channel),
        )
        val deps = GatewayDependencies(
            snapshotProvider = dev.providergo.gateway.proxy.StaticSnapshotProvider(snapshot),
            credentials = store,
            credentialService = CREDENTIAL_SERVICE,
            instance = InstanceInfo("127.0.0.1", 0, "t", 1, "test"),
            settings = { settings },
            startedAtMillis = startedAt,
        )
        val server = embeddedServer(Netty, port = 0, host = "127.0.0.1") { installGateway(deps) }
        server.start(wait = false)
        gateways += server
        return "http://127.0.0.1:${server.engine.resolvedConnectors().first().port}"
    }

    private fun channel(
        upstream: MockUpstream,
        id: String,
        name: String,
        style: FreeModelsStyle,
        auth: FreeAuth = FreeAuth.DEVICE_CODE,
    ) = FreeChannel(
        id = id,
        name = name,
        baseUrl = "http://127.0.0.1:${upstream.port}",
        auth = auth,
        modelsPath = "/models",
        modelsStyle = style,
    )

    @Test
    fun `zcode reads its builtinModels object`() = withClient { client ->
        val upstream = MockUpstream()
        // `builtinModels` is an object keyed by index, not an array; treating it
        // as an array yields a false "zero models".
        val listing = """
            {"code":0,"data":{"builtinModels":{
              "0":{"modelId":"GLM-5.3","contextWindow":1000000},
              "1":{"modelId":"GLM-5.3-Flash","contextWindow":1000000}}}}
        """.trimIndent()
        val channel = channel(upstream, "zcode", "ZCode", FreeModelsStyle.ZCODE_CONFIGS)
        val base = startGateway(
            upstream,
            channel,
            encodeFreeCredential(FreeCredential(accessToken = "jwt", deviceId = "dev-1")),
            listing,
        )
        val body = client.get("$base/v1/models").bodyAsText()
        assertTrue(body.contains("\"ZCode/GLM-5.3\""), body)
        assertTrue(body.contains("\"ZCode/GLM-5.3-Flash\""), body)
        // The listing call must carry the token, not the credential JSON blob.
        assertEquals("Bearer jwt", upstream.requests.single().authorization)
    }

    @Test
    fun `zcode listing also accepts an array-shaped builtinModels`() = withClient { client ->
        val upstream = MockUpstream()
        val listing = """{"data":{"builtinModels":[{"modelId":"GLM-5.3"}]}}"""
        val channel = channel(upstream, "zcode", "ZCode", FreeModelsStyle.ZCODE_CONFIGS)
        val base = startGateway(
            upstream,
            channel,
            encodeFreeCredential(FreeCredential(accessToken = "jwt", deviceId = "dev-1")),
            listing,
        )
        val body = client.get("$base/v1/models").bodyAsText()
        assertTrue(body.contains("\"ZCode/GLM-5.3\""), body)
    }

    @Test
    fun `minimax reads its nested providers catalog`() = withClient { client ->
        val upstream = MockUpstream()
        // The catalog is nested under providers[providerId=minimax].config; the
        // obvious `root.models` guess yields an empty catalog.
        val listing = """
            {"providers":[{"providerId":"minimax","config":{
              "models":{
                "MiniMax-M3.1-Flash-Preview":{"name":"M3.1-Flash-Preview","limit":{"context":512000}},
                "MiniMax-M3":{"name":"M3","limit":{"context":1000000}}},
              "model_order":["MiniMax-M3","MiniMax-M3.1-Flash-Preview"]}}]}
        """.trimIndent()
        val channel = channel(upstream, "minimax", "MiniMax", FreeModelsStyle.MINIMAX_MODELS)
        val base = startGateway(
            upstream,
            channel,
            encodeFreeCredential(FreeCredential(accessToken = "mmoat_x")),
            listing,
        )
        val body = client.get("$base/v1/models").bodyAsText()
        assertTrue(body.contains("\"MiniMax/MiniMax-M3.1-Flash-Preview\""), body)
        assertTrue(body.contains("\"MiniMax/MiniMax-M3\""), body)
        // The short display name is preserved rather than replacing the id.
        assertTrue(body.contains("M3.1-Flash-Preview"), body)
        // `model_order` puts MiniMax-M3 first.
        assertTrue(
            body.indexOf("MiniMax/MiniMax-M3\"") < body.indexOf("MiniMax/MiniMax-M3.1-Flash-Preview\""),
            "model_order must be honoured: $body",
        )
    }

    @Test
    fun `minimax ignores a providers entry for another product`() = withClient { client ->
        val upstream = MockUpstream()
        val listing = """
            {"providers":[
              {"providerId":"other","config":{"models":{"Other-Model":{}}}},
              {"providerId":"minimax","config":{"models":{"MiniMax-M3":{}}}}]}
        """.trimIndent()
        val channel = channel(upstream, "minimax", "MiniMax", FreeModelsStyle.MINIMAX_MODELS)
        val base = startGateway(
            upstream,
            channel,
            encodeFreeCredential(FreeCredential(accessToken = "mmoat_x")),
            listing,
        )
        val body = client.get("$base/v1/models").bodyAsText()
        assertTrue(body.contains("\"MiniMax/MiniMax-M3\""), body)
        assertTrue(!body.contains("Other-Model"), body)
    }

    @Test
    fun `cline reads only its free array`() = withClient { client ->
        val upstream = MockUpstream()
        val listing = """{"free":[{"id":"cline-free/x"}],"paid":[{"id":"paid/y"}]}"""
        val channel = channel(upstream, "cline", "Cline", FreeModelsStyle.CLINE_FREE)
        val base = startGateway(
            upstream,
            channel,
            encodeFreeCredential(FreeCredential(accessToken = "t")),
            listing,
        )
        val body = client.get("$base/v1/models").bodyAsText()
        assertTrue(body.contains("\"Cline/cline-free/x\""), body)
        assertTrue(!body.contains("paid/y"), body)
    }

    @Test
    fun `raccoon filters to the chat category and drops hidden models`() = withClient { client ->
        val upstream = MockUpstream()
        val listing = """
            {"data":{"categories":[
              {"type":"chat","models":[
                 {"id":"shown"},{"id":"hidden","visible":"false"}]},
              {"type":"image","models":[{"id":"img"}]}]}}
        """.trimIndent()
        val channel = channel(upstream, "raccoon", "Raccoon", FreeModelsStyle.RACCOON_CATEGORIES)
        val base = startGateway(
            upstream,
            channel,
            encodeFreeCredential(FreeCredential(accessToken = "t")),
            listing,
        )
        val body = client.get("$base/v1/models").bodyAsText()
        assertTrue(body.contains("\"Raccoon/shown\""), body)
        assertTrue(!body.contains("hidden"), body)
        assertTrue(!body.contains("\"Raccoon/img\""), body)
    }

    @Test
    fun `a signed-out messages channel lists nothing and sends no request`() = withClient { client ->
        val upstream = MockUpstream()
        val channel = channel(upstream, "zcode", "ZCode", FreeModelsStyle.ZCODE_CONFIGS)
        // No stored credential: the channel must be skipped entirely rather
        // than listed with an empty catalogue.
        val base = startGateway(upstream, channel, stored = null, listing = """{"data":{}}""")
        val body = client.get("$base/v1/models").bodyAsText()
        assertTrue(!body.contains("ZCode/"), body)
        assertEquals(0, upstream.count())
    }
}
