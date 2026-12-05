package dev.providergo.gateway

import dev.providergo.core.credentials.InMemoryCredentialStore
import dev.providergo.core.freemodel.FreeAuth
import dev.providergo.core.freemodel.FreeChannel
import dev.providergo.core.freemodel.FreeWireProtocol
import dev.providergo.core.freemodel.encodeFreeCredential
import dev.providergo.core.freemodel.FreeCredential
import dev.providergo.core.settings.AppSettings
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

/**
 * End-to-end tests for the Anthropic Messages front door and for channels whose
 * upstream speaks Messages rather than OpenAI.
 *
 * Both drive the real gateway over a loopback socket against the raw-socket mock
 * upstream, so the assertions cover the actual HTTP framing rather than a
 * hand-built request object.
 */
class AnthropicRouteTest {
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

    private val json = Json { ignoreUnknownKeys = true }

    private fun parse(text: String) = json.parseToJsonElement(text).jsonObject

    /** Starts the gateway with no configured providers, only free channels. */
    private suspend fun startGateway(
        upstream: MockUpstream,
        freeChannels: List<FreeChannel>,
        secrets: Map<String, String> = emptyMap(),
        settings: AppSettings = AppSettings(),
    ): String {
        mocks += upstream
        val store = InMemoryCredentialStore()
        secrets.forEach { (account, value) -> store.put(CREDENTIAL_SERVICE, account, value) }
        val snapshot = dev.providergo.gateway.proxy.RoutingSnapshot(
            providers = emptyList(),
            keysByProvider = emptyMap(),
            mappings = emptyList(),
            orderedProviderIds = emptyList(),
            settings = settings,
            freeChannels = freeChannels,
        )
        val deps = GatewayDependencies(
            snapshotProvider = dev.providergo.gateway.proxy.StaticSnapshotProvider(snapshot),
            credentials = store,
            credentialService = CREDENTIAL_SERVICE,
            instance = InstanceInfo("127.0.0.1", 0, "test-token", 1, "test"),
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

    /** A free channel pointing at the mock, with a stored login credential. */
    private fun messagesChannel(upstream: MockUpstream) = FreeChannel(
        id = "zcode",
        name = "ZCode",
        baseUrl = "http://127.0.0.1:${upstream.port}",
        auth = FreeAuth.DEVICE_CODE,
        protocol = FreeWireProtocol.ANTHROPIC_MESSAGES,
        chatPath = "/anthropic/v1/messages",
    )

    private fun credentialAccount(channel: FreeChannel) = FreeChannel.credentialAccount(channel.id)

    // ---- the /anthropic front door ----

    @Test
    fun `an anthropic request is translated to openai upstream and back`() = withClient { client ->
        val upstream = MockUpstream()
        upstream.script(
            MockUpstream.Scripted.Json(
                200,
                """{"id":"c1","choices":[{"index":0,
                    "message":{"role":"assistant","content":"hello"},
                    "finish_reason":"stop"}],
                    "usage":{"prompt_tokens":3,"completion_tokens":2}}""",
            ),
        )
        // An ordinary OpenAI provider: the Anthropic front door must reach it.
        val base = startGatewayWithProvider(upstream)

        val response = client.post("$base/anthropic/v1/messages") {
            contentType(ContentType.Application.Json)
            setBody(
                """{"model":"p1/gpt-4o","max_tokens":32,
                    "system":"be terse",
                    "messages":[{"role":"user","content":"hi"}]}""",
            )
        }
        assertEquals(HttpStatusCode.OK, response.status)
        val body = parse(response.bodyAsText())
        assertEquals("message", body["type"]!!.jsonPrimitive.content)
        assertEquals("assistant", body["role"]!!.jsonPrimitive.content)
        val block = body["content"]!!.jsonArray[0].jsonObject
        assertEquals("text", block["type"]!!.jsonPrimitive.content)
        assertEquals("hello", block["text"]!!.jsonPrimitive.content)

        // The upstream must have received OpenAI shape, not Anthropic shape.
        val recorded = upstream.requests.single()
        assertTrue(recorded.body.contains("\"role\":\"system\""), "body=${recorded.body}")
    }

    @Test
    fun `the anthropic alias without v1 is accepted`() = withClient { client ->
        val upstream = MockUpstream()
        val base = startGatewayWithProvider(upstream)
        val response = client.post("$base/anthropic/messages") {
            contentType(ContentType.Application.Json)
            setBody("""{"model":"p1/gpt-4o","max_tokens":8,"messages":[{"role":"user","content":"x"}]}""")
        }
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(1, upstream.count())
    }

    @Test
    fun `an anthropic stream is translated into message events`() = withClient { client ->
        val upstream = MockUpstream()
        upstream.script(
            MockUpstream.Scripted.Sse(
                listOf(
                    "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"He\"},\"finish_reason\":null}]}\n\n",
                    "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"llo\"},\"finish_reason\":null}]}\n\n",
                    "data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n",
                    "data: [DONE]\n\n",
                ),
            ),
        )
        val base = startGatewayWithProvider(upstream)

        val text = StringBuilder()
        client.preparePost("$base/anthropic/v1/messages") {
            contentType(ContentType.Application.Json)
            setBody(
                """{"model":"p1/gpt-4o","max_tokens":32,"stream":true,
                    "messages":[{"role":"user","content":"hi"}]}""",
            )
        }.execute { response ->
            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals(
                ContentType.Text.EventStream.contentType,
                response.contentType()?.contentType,
                "the client asked for SSE and must receive it",
            )
            val channel = response.bodyAsChannel()
            val buffer = ByteArray(256)
            while (true) {
                val read = channel.readAvailable(buffer, 0, buffer.size)
                if (read == -1) break
                if (read > 0) text.append(String(buffer, 0, read))
            }
        }

        val out = text.toString()
        assertTrue(out.contains("event: message_start"), out)
        assertTrue(out.contains("event: content_block_delta"), out)
        assertTrue(out.contains("\"text\":\"He\""), out)
        assertTrue(out.contains("\"text\":\"llo\""), out)
        assertTrue(out.contains("event: message_stop"), out)
        assertTrue(!out.contains("data: [DONE]"), "Anthropic has no [DONE]: $out")
    }

    @Test
    fun `an anthropic error is relayed in the anthropic envelope`() = withClient { client ->
        val upstream = MockUpstream()
        upstream.script(
            MockUpstream.Scripted.Json(
                429,
                """{"error":{"type":"rate_limit","message":"spent today"}}""",
            ),
        )
        val base = startGatewayWithProvider(upstream)
        val response = client.post("$base/anthropic/v1/messages") {
            contentType(ContentType.Application.Json)
            setBody("""{"model":"p1/gpt-4o","max_tokens":8,"messages":[{"role":"user","content":"x"}]}""")
        }
        assertEquals(HttpStatusCode.TooManyRequests, response.status)
        val body = parse(response.bodyAsText())
        assertEquals("error", body["type"]!!.jsonPrimitive.content)
        val error = body["error"]!!.jsonObject
        assertEquals("rate_limit_error", error["type"]!!.jsonPrimitive.content)
        assertEquals("spent today", error["message"]!!.jsonPrimitive.content)
    }

    @Test
    fun `an unroutable anthropic request answers a typed error`() = withClient { client ->
        val upstream = MockUpstream()
        val base = startGateway(upstream, freeChannels = emptyList())
        val response = client.post("$base/anthropic/v1/messages") {
            contentType(ContentType.Application.Json)
            setBody("""{"model":"nobody/m","max_tokens":8,"messages":[{"role":"user","content":"x"}]}""")
        }
        assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
        assertEquals("error", parse(response.bodyAsText())["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a non-json body is rejected with a typed error`() = withClient { client ->
        val upstream = MockUpstream()
        val base = startGateway(upstream, freeChannels = emptyList())
        val response = client.post("$base/anthropic/v1/messages") {
            contentType(ContentType.Application.Json)
            setBody("not json")
        }
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals("error", parse(response.bodyAsText())["type"]!!.jsonPrimitive.content)
    }

    // ---- a Messages-native free channel ----

    @Test
    fun `a messages-native channel receives a translated body`() = withClient { client ->
        val upstream = MockUpstream()
        upstream.script(
            MockUpstream.Scripted.Json(
                200,
                """{"id":"msg_1","type":"message","role":"assistant",
                    "content":[{"type":"text","text":"from zcode"}],
                    "stop_reason":"end_turn",
                    "usage":{"input_tokens":5,"output_tokens":3}}""",
            ),
        )
        val channel = messagesChannel(upstream)
        val base = startGateway(
            upstream = upstream,
            freeChannels = listOf(channel),
            secrets = mapOf(credentialAccount(channel) to encodeFreeCredential(FreeCredential(accessToken = "jwt-abc"))),
        )

        val response = client.post("$base/v1/chat/completions") {
            contentType(ContentType.Application.Json)
            setBody(
                """{"model":"${channel.name}/glm-5.3","messages":[
                    {"role":"system","content":"be brief"},
                    {"role":"user","content":"hi"}]}""",
            )
        }
        assertEquals(HttpStatusCode.OK, response.status)

        // The upstream must have received Anthropic shape.
        val recorded = upstream.requests.single()
        assertEquals("Bearer jwt-abc", recorded.authorization)
        val sent = parse(recorded.body)
        assertEquals("be brief", sent["system"]?.jsonPrimitive?.content)
        assertNotNull(sent["max_tokens"], "Anthropic requires max_tokens")
        // Anthropic has no `system` role inside `messages`.
        val messages = sent["messages"]!!.jsonArray
        assertEquals("user", messages[0].jsonObject["role"]!!.jsonPrimitive.content)

        // The client must have received OpenAI shape back.
        val body = parse(response.bodyAsText())
        assertEquals("chat.completion", body["object"]!!.jsonPrimitive.content)
        val choice = body["choices"]!!.jsonArray[0].jsonObject
        assertEquals(
            "from zcode",
            choice["message"]!!.jsonObject["content"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun `a messages-native channel's stream becomes openai chunks`() = withClient { client ->
        val upstream = MockUpstream()
        upstream.script(
            MockUpstream.Scripted.Sse(
                listOf(
                    "data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":4}}}\n\n",
                    "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"Hel\"}}\n\n",
                    "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"lo\"}}\n\n",
                    "data: {\"type\":\"message_stop\"}\n\n",
                ),
            ),
        )
        val channel = messagesChannel(upstream)
        val base = startGateway(
            upstream = upstream,
            freeChannels = listOf(channel),
            secrets = mapOf(credentialAccount(channel) to encodeFreeCredential(FreeCredential(accessToken = "jwt"))),
        )

        val text = StringBuilder()
        client.preparePost("$base/v1/chat/completions") {
            contentType(ContentType.Application.Json)
            setBody("""{"model":"${channel.name}/glm-5.3","stream":true,"messages":[{"role":"user","content":"hi"}]}""")
        }.execute { response ->
            assertEquals(HttpStatusCode.OK, response.status)
            val channel0 = response.bodyAsChannel()
            val buffer = ByteArray(256)
            while (true) {
                val read = channel0.readAvailable(buffer, 0, buffer.size)
                if (read == -1) break
                if (read > 0) text.append(String(buffer, 0, read))
            }
        }
        val out = text.toString()
        assertTrue(out.contains("\"content\":\"Hel\""), out)
        assertTrue(out.contains("\"content\":\"lo\""), out)
        assertTrue(out.contains("data: [DONE]"), out)
    }

    @Test
    fun `a messages-native channel round-trips through the anthropic door`() = withClient { client ->
        val upstream = MockUpstream()
        upstream.script(
            MockUpstream.Scripted.Json(
                200,
                """{"type":"message","role":"assistant",
                    "content":[{"type":"text","text":"echo"}],
                    "stop_reason":"end_turn",
                    "usage":{"input_tokens":1,"output_tokens":1}}""",
            ),
        )
        val channel = messagesChannel(upstream)
        val base = startGateway(
            upstream = upstream,
            freeChannels = listOf(channel),
            secrets = mapOf(credentialAccount(channel) to encodeFreeCredential(FreeCredential(accessToken = "jwt"))),
        )
        val response = client.post("$base/anthropic/v1/messages") {
            contentType(ContentType.Application.Json)
            setBody("""{"model":"${channel.name}/glm-5.3","max_tokens":8,"messages":[{"role":"user","content":"x"}]}""")
        }
        assertEquals(HttpStatusCode.OK, response.status)
        val body = parse(response.bodyAsText())
        // A Messages answer from a Messages upstream is passed through, not
        // double-translated into OpenAI and back.
        assertEquals("message", body["type"]!!.jsonPrimitive.content)
        assertEquals("echo", body["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a zcode channel sends the official identity block`() = withClient { client ->
        val upstream = MockUpstream()
        upstream.script(
            MockUpstream.Scripted.Json(
                200,
                """{"type":"message","role":"assistant",
                    "content":[{"type":"text","text":"ok"}],
                    "stop_reason":"end_turn","usage":{"input_tokens":1,"output_tokens":1}}""",
            ),
        )
        // ZCode's inference lane answers 405 `code 3012` unless the body carries
        // the vendor identity block, so the wiring from the channel definition
        // through the planner to the translator is what makes it reachable.
        val channel = FreeChannel(
            id = "zcode",
            name = "ZCode",
            baseUrl = "http://127.0.0.1:${upstream.port}",
            auth = FreeAuth.DEVICE_CODE,
            protocol = FreeWireProtocol.ANTHROPIC_MESSAGES,
            chatPath = "/anthropic/v1/messages",
            identity = dev.providergo.core.freemodel.FreeIdentity.ZCODE,
        )
        val base = startGateway(
            upstream = upstream,
            freeChannels = listOf(channel),
            secrets = mapOf(
                credentialAccount(channel) to encodeFreeCredential(
                    FreeCredential(accessToken = "jwt", deviceId = "dev-1"),
                ),
            ),
        )
        client.post("$base/v1/chat/completions") {
            contentType(ContentType.Application.Json)
            setBody(
                """{"model":"ZCode/GLM-5.3","messages":[
                    {"role":"system","content":"caller rules"},
                    {"role":"user","content":"hi"}]}""",
            )
        }

        val sent = parse(upstream.requests.single().body)
        val system = sent["system"]!!.jsonArray
        assertEquals(
            dev.providergo.core.freemodel.ZcodeIdentity.CLI_PREFIX,
            system[0].jsonObject["text"]!!.jsonPrimitive.content,
        )
        // The caller's own prompt is appended last, after the identity and env.
        assertEquals(
            "caller rules",
            system.last().jsonObject["text"]!!.jsonPrimitive.content,
        )
        // The device id is mandatory on this lane.
        assertEquals("dev-1", upstream.requests.single().headers["x-device-mid"])
    }

    @Test
    fun `a trae channel speaks solo and answers openai chunks`() = withClient { client ->
        val upstream = MockUpstream()
        upstream.script(
            MockUpstream.Scripted.Sse(
                listOf(
                    "event: output\ndata: {\"response\":\"He\"}\n\n",
                    "event: output\ndata: {\"response\":\"llo\"}\n\n",
                    "event: token_usage\ndata: {\"prompt_tokens\":4,\"completion_tokens\":2}\n\n",
                    "event: done\ndata: {\"finish_reason\":\"stop\"}\n\n",
                ),
            ),
        )
        val channel = dev.providergo.core.freemodel.FreeChannels.TRAE.copy(
            baseUrl = "http://127.0.0.1:${upstream.port}",
        )
        val base = startGateway(
            upstream = upstream,
            freeChannels = listOf(channel),
            secrets = mapOf(
                credentialAccount(channel) to encodeFreeCredential(
                    FreeCredential(
                        accessToken = "trae-token",
                        extra = mapOf("uid" to "u-1", "machineId" to "m-1", "deviceId" to "d-1"),
                    ),
                ),
            ),
        )

        val text = StringBuilder()
        client.preparePost("$base/v1/chat/completions") {
            contentType(ContentType.Application.Json)
            setBody("""{"model":"TRAE/glm-5.2","stream":true,"messages":[{"role":"user","content":"hi"}]}""")
        }.execute { response ->
            assertEquals(HttpStatusCode.OK, response.status)
            val body = response.bodyAsChannel()
            val buffer = ByteArray(256)
            while (true) {
                val read = body.readAvailable(buffer, 0, buffer.size)
                if (read == -1) break
                if (read > 0) text.append(String(buffer, 0, read))
            }
        }

        val out = text.toString()
        assertTrue(out.contains("\"content\":\"He\""), out)
        assertTrue(out.contains("\"content\":\"llo\""), out)
        assertTrue(out.contains("data: [DONE]"), out)

        // The upstream must have received a SOLO body, not an OpenAI one.
        val recorded = upstream.requests.single()
        val sent = parse(recorded.body)
        assertEquals("solo_agent", sent["function"]!!.jsonPrimitive.content)
        assertEquals("glm-5.2", sent["config_name"]!!.jsonPrimitive.content)
        assertTrue(sent["messages"]!!.jsonArray[0].jsonObject["content"] is JsonArray)
        // TRAE identifies the client and the machine; without these the request
        // is rejected.
        assertEquals("Cloud-IDE-JWT trae-token", recorded.headers["authorization"])
        assertEquals("trae-token", recorded.headers["x-cloudide-token"])
        assertEquals("u-1", recorded.headers["x-uid"])
        assertEquals("m-1", recorded.headers["x-machine-id"])
        assertEquals("d-1", recorded.headers["x-device-id"])
        assertEquals(
            "6eefa01c-1036-4c7e-9ca5-d891f63bfcd8",
            recorded.headers["x-app-id"],
        )
    }

    @Test
    fun `a trae non-streaming client gets one completion rather than sse`() = withClient { client ->
        val upstream = MockUpstream()
        upstream.script(
            MockUpstream.Scripted.Sse(
                listOf(
                    "event: output\ndata: {\"response\":\"folded\"}\n\n",
                    "event: done\ndata: {\"finish_reason\":\"stop\"}\n\n",
                ),
            ),
        )
        val channel = dev.providergo.core.freemodel.FreeChannels.TRAE.copy(
            baseUrl = "http://127.0.0.1:${upstream.port}",
        )
        val base = startGateway(
            upstream = upstream,
            freeChannels = listOf(channel),
            secrets = mapOf(
                credentialAccount(channel) to encodeFreeCredential(
                    FreeCredential(accessToken = "t", extra = mapOf("uid" to "u")),
                ),
            ),
        )
        val response = client.post("$base/v1/chat/completions") {
            contentType(ContentType.Application.Json)
            setBody("""{"model":"TRAE/glm-5.2","messages":[{"role":"user","content":"hi"}]}""")
        }
        assertEquals(HttpStatusCode.OK, response.status)
        val body = parse(response.bodyAsText())
        // SOLO only streams, so the gateway folds it for a non-streaming client.
        assertEquals("chat.completion", body["object"]!!.jsonPrimitive.content)
        assertEquals(
            "folded",
            body["choices"]!!.jsonArray[0].jsonObject["message"]!!.jsonObject["content"]!!
                .jsonPrimitive.content,
        )
    }

    @Test
    fun `a trae channel streams through the anthropic door too`() = withClient { client ->
        // Two translations compose here: SOLO -> OpenAI (the engine's vendor
        // transform) and OpenAI -> Anthropic (this route). The route must apply
        // the engine's transform first, or the raw SOLO events are read as
        // chunks and the client gets an empty answer.
        val upstream = MockUpstream()
        upstream.script(
            MockUpstream.Scripted.Sse(
                listOf(
                    "event: output\ndata: {\"response\":\"Hi\"}\n\n",
                    "event: done\ndata: {\"finish_reason\":\"stop\"}\n\n",
                ),
            ),
        )
        val channel = dev.providergo.core.freemodel.FreeChannels.TRAE.copy(
            baseUrl = "http://127.0.0.1:${upstream.port}",
        )
        val base = startGateway(
            upstream = upstream,
            freeChannels = listOf(channel),
            secrets = mapOf(
                credentialAccount(channel) to encodeFreeCredential(
                    FreeCredential(accessToken = "t", extra = mapOf("uid" to "u")),
                ),
            ),
        )

        val text = StringBuilder()
        client.preparePost("$base/anthropic/v1/messages") {
            contentType(ContentType.Application.Json)
            setBody(
                """{"model":"TRAE/glm-5.2","max_tokens":16,"stream":true,
                    "messages":[{"role":"user","content":"hi"}]}""",
            )
        }.execute { response ->
            assertEquals(HttpStatusCode.OK, response.status)
            val body = response.bodyAsChannel()
            val buffer = ByteArray(256)
            while (true) {
                val read = body.readAvailable(buffer, 0, buffer.size)
                if (read == -1) break
                if (read > 0) text.append(String(buffer, 0, read))
            }
        }

        val out = text.toString()
        assertTrue(out.contains("event: message_start"), out)
        assertTrue(out.contains("\"text\":\"Hi\""), out)
        assertTrue(out.contains("event: message_stop"), out)
    }

    @Test
    fun `a non-retryable upstream error keeps its status`() = withClient { client ->
        // A 400 is not retried, so it reaches the route as a buffered response.
        // Flattening it to 200 would look like a successful empty answer.
        val upstream = MockUpstream()
        upstream.script(
            MockUpstream.Scripted.Json(
                400,
                """{"error":{"type":"invalid_request","message":"context length exceeded"}}""",
            ),
        )
        val base = startGatewayWithProvider(upstream)
        val response = client.post("$base/anthropic/v1/messages") {
            contentType(ContentType.Application.Json)
            setBody("""{"model":"p1/gpt-4o","max_tokens":8,"messages":[{"role":"user","content":"x"}]}""")
        }
        assertEquals(HttpStatusCode.BadRequest, response.status)
        val body = parse(response.bodyAsText())
        assertEquals("error", body["type"]!!.jsonPrimitive.content)
        assertEquals(
            "context length exceeded",
            body["error"]!!.jsonObject["message"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun `a trae in-band error reaches the anthropic client as an error event`() = withClient { client ->
        // SOLO reports failure inside an HTTP 200 stream. Relaying it as a clean
        // finish would show an empty answer with no explanation.
        val upstream = MockUpstream()
        upstream.script(
            MockUpstream.Scripted.Sse(
                listOf(
                    "event: output\ndata: {\"response\":\"partial\"}\n\n",
                    "event: error\ndata: {\"code\":4008,\"message\":\"quota exceeded\"}\n\n",
                ),
            ),
        )
        val channel = dev.providergo.core.freemodel.FreeChannels.TRAE.copy(
            baseUrl = "http://127.0.0.1:${upstream.port}",
        )
        val base = startGateway(
            upstream = upstream,
            freeChannels = listOf(channel),
            secrets = mapOf(
                credentialAccount(channel) to encodeFreeCredential(
                    FreeCredential(accessToken = "t", extra = mapOf("uid" to "u")),
                ),
            ),
        )
        val text = StringBuilder()
        client.preparePost("$base/anthropic/v1/messages") {
            contentType(ContentType.Application.Json)
            setBody(
                """{"model":"TRAE/glm-5.2","max_tokens":16,"stream":true,
                    "messages":[{"role":"user","content":"hi"}]}""",
            )
        }.execute { response ->
            val body = response.bodyAsChannel()
            val buffer = ByteArray(256)
            while (true) {
                val read = body.readAvailable(buffer, 0, buffer.size)
                if (read == -1) break
                if (read > 0) text.append(String(buffer, 0, read))
            }
        }
        val out = text.toString()
        assertTrue(out.contains("event: error"), out)
        assertTrue(out.contains("quota exceeded"), out)
        // A failed stream must not also claim a clean stop.
        assertTrue(!out.contains("event: message_stop"), out)
    }

    @Test
    fun `a gateway bound beyond loopback requires the token on proxy routes`() = withClient { client ->
        // The bind host is what decides this: an open 0.0.0.0 gateway would
        // otherwise let anyone on the network spend the user's keys.
        val upstream = MockUpstream()
        val base = startGatewayWithProvider(upstream, host = "0.0.0.0")

        val denied = client.post("$base/v1/chat/completions") {
            contentType(ContentType.Application.Json)
            setBody("""{"model":"p1/gpt-4o","messages":[{"role":"user","content":"x"}]}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, denied.status)
        assertEquals(0, upstream.count())

        val allowed = client.post("$base/v1/chat/completions") {
            header("Authorization", "Bearer test-token")
            contentType(ContentType.Application.Json)
            setBody("""{"model":"p1/gpt-4o","messages":[{"role":"user","content":"x"}]}""")
        }
        assertEquals(HttpStatusCode.OK, allowed.status)
        assertEquals(1, upstream.count())
    }

    // ---- helpers ----

    /** Starts the gateway with one ordinary OpenAI provider at the mock. */
    private suspend fun startGatewayWithProvider(
        upstream: MockUpstream,
        host: String = "127.0.0.1",
    ): String {
        mocks += upstream
        val store = InMemoryCredentialStore()
        val providerId = "p1"
        store.put(CREDENTIAL_SERVICE, credentialAccount(providerId, "k1"), "sk")
        val settings = AppSettings()
        val snapshot = dev.providergo.gateway.proxy.RoutingSnapshot(
            providers = listOf(
                dev.providergo.core.domain.Provider(
                    id = providerId,
                    name = providerId,
                    baseUrl = "http://127.0.0.1:${upstream.port}/v1",
                    defaultModel = "gpt-4o",
                ),
            ),
            keysByProvider = mapOf(
                providerId to listOf(
                    dev.providergo.core.domain.ProviderKey(id = "k1", providerId = providerId, label = "k1", hint = "h"),
                ),
            ),
            mappings = emptyList(),
            orderedProviderIds = listOf(providerId),
            settings = settings,
        )
        val deps = GatewayDependencies(
            snapshotProvider = dev.providergo.gateway.proxy.StaticSnapshotProvider(snapshot),
            credentials = store,
            credentialService = CREDENTIAL_SERVICE,
            instance = InstanceInfo(host, 0, "test-token", 1, "test"),
            settings = { settings },
            startedAtMillis = startedAt,
        )
        val server = embeddedServer(Netty, port = 0, host = "127.0.0.1") { installGateway(deps) }
        server.start(wait = false)
        gateways += server
        return "http://127.0.0.1:${server.engine.resolvedConnectors().first().port}"
    }

    private fun credentialAccount(providerId: String, keyId: String) =
        dev.providergo.gateway.credentialAccount(providerId, keyId)
}
