package dev.providergo.core.wire

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Translation between the Anthropic Messages and OpenAI Chat wire shapes. */
class AnthropicWireTest {
    private fun parse(text: String): JsonObject =
        Json.parseToJsonElement(text).jsonObject

    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.content

    // ---- Anthropic client -> OpenAI upstream ----

    @Test
    fun `system text becomes a leading system message`() {
        val body = parse(
            """
            {"model":"claude","max_tokens":64,
             "system":"Be terse.",
             "messages":[{"role":"user","content":"hi"}]}
            """.trimIndent(),
        )
        val openAi = AnthropicClientAdapter.requestToOpenAi(body)
        val messages = openAi["messages"]!!.jsonArray
        assertEquals("system", messages[0].jsonObject.text("role"))
        assertEquals("Be terse.", messages[0].jsonObject.text("content"))
        assertEquals("user", messages[1].jsonObject.text("role"))
        assertEquals(64, (openAi["max_tokens"] as JsonPrimitive).content.toInt())
    }

    @Test
    fun `a block array system joins its text blocks`() {
        val body = parse(
            """
            {"system":[{"type":"text","text":"one"},{"type":"text","text":"two"}],
             "messages":[{"role":"user","content":"hi"}]}
            """.trimIndent(),
        )
        val openAi = AnthropicClientAdapter.requestToOpenAi(body)
        assertEquals("one\n\ntwo", openAi["messages"]!!.jsonArray[0].jsonObject.text("content"))
    }

    @Test
    fun `top-level tools become nested function declarations`() {
        val body = parse(
            """
            {"messages":[{"role":"user","content":"hi"}],
             "tools":[{"name":"read","description":"Read a file",
                       "input_schema":{"type":"object","properties":{"path":{"type":"string"}}}}]}
            """.trimIndent(),
        )
        val openAi = AnthropicClientAdapter.requestToOpenAi(body)
        val tool = openAi["tools"]!!.jsonArray[0].jsonObject
        assertEquals("function", tool.text("type"))
        val function = tool["function"]!!.jsonObject
        assertEquals("read", function.text("name"))
        assertEquals("object", function["parameters"]!!.jsonObject.text("type"))
    }

    @Test
    fun `an assistant tool_use becomes a tool_calls entry with string arguments`() {
        val body = parse(
            """
            {"messages":[
              {"role":"user","content":"read it"},
              {"role":"assistant","content":[
                 {"type":"text","text":"sure"},
                 {"type":"tool_use","id":"toolu_1","name":"read","input":{"path":"a.txt"}}]}
            ]}
            """.trimIndent(),
        )
        val openAi = AnthropicClientAdapter.requestToOpenAi(body)
        val assistant = openAi["messages"]!!.jsonArray[1].jsonObject
        assertEquals("sure", assistant.text("content"))
        val call = assistant["tool_calls"]!!.jsonArray[0].jsonObject
        assertEquals("toolu_1", call.text("id"))
        val function = call["function"]!!.jsonObject
        assertEquals("read", function.text("name"))
        // OpenAI carries arguments as a JSON *string*, not an object.
        val arguments = assertNotNull(function.text("arguments"))
        assertEquals("a.txt", parse(arguments)["path"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a tool_result becomes a tool message before any user text`() {
        val body = parse(
            """
            {"messages":[
              {"role":"assistant","content":[{"type":"tool_use","id":"toolu_1","name":"read","input":{}}]},
              {"role":"user","content":[
                 {"type":"tool_result","tool_use_id":"toolu_1","content":"file body"},
                 {"type":"text","text":"thanks"}]}
            ]}
            """.trimIndent(),
        )
        val messages = AnthropicClientAdapter.requestToOpenAi(body)["messages"]!!.jsonArray
        // assistant, then tool, then user (tool results must precede user text).
        assertEquals("assistant", messages[0].jsonObject.text("role"))
        assertEquals("tool", messages[1].jsonObject.text("role"))
        assertEquals("toolu_1", messages[1].jsonObject.text("tool_call_id"))
        assertEquals("file body", messages[1].jsonObject.text("content"))
        assertEquals("user", messages[2].jsonObject.text("role"))
    }

    @Test
    fun `a base64 image source becomes an image_url data uri`() {
        val body = parse(
            """
            {"messages":[{"role":"user","content":[
              {"type":"image","source":{"type":"base64","media_type":"image/png","data":"AAA"}},
              {"type":"text","text":"what is it"}]}]}
            """.trimIndent(),
        )
        val openAi = AnthropicClientAdapter.requestToOpenAi(body)
        val user = openAi["messages"]!!.jsonArray[0].jsonObject
        val image = user["content"]!!.jsonArray[0].jsonObject
        assertEquals("image_url", image.text("type"))
        assertEquals(
            "data:image/png;base64,AAA",
            image["image_url"]!!.jsonObject.text("url"),
        )
    }

    @Test
    fun `tool_choice any becomes required`() {
        val body = parse(
            """
            {"messages":[{"role":"user","content":"hi"}],"tool_choice":{"type":"any"}}
            """.trimIndent(),
        )
        val openAi = AnthropicClientAdapter.requestToOpenAi(body)
        assertEquals("required", openAi.text("tool_choice"))
    }

    @Test
    fun `a named tool_choice becomes a function pin`() {
        val body = parse(
            """
            {"messages":[{"role":"user","content":"hi"}],"tool_choice":{"type":"tool","name":"read"}}
            """.trimIndent(),
        )
        val openAi = AnthropicClientAdapter.requestToOpenAi(body)
        val choice = openAi["tool_choice"]!!.jsonObject
        assertEquals("function", choice.text("type"))
        assertEquals("read", choice["function"]!!.jsonObject.text("name"))
    }

    // ---- OpenAI upstream -> Anthropic client ----

    @Test
    fun `an openai answer becomes a messages answer`() {
        val upstream = parse(
            """
            {"id":"chatcmpl-1","choices":[{"index":0,
              "message":{"role":"assistant","content":"hello"},
              "finish_reason":"stop"}],
             "usage":{"prompt_tokens":7,"completion_tokens":3}}
            """.trimIndent(),
        )
        val anthropic = AnthropicClientAdapter.responseToAnthropic(upstream, "claude")
        assertEquals("message", anthropic.text("type"))
        assertEquals("assistant", anthropic.text("role"))
        assertEquals("end_turn", anthropic.text("stop_reason"))
        val block = anthropic["content"]!!.jsonArray[0].jsonObject
        assertEquals("text", block.text("type"))
        assertEquals("hello", block.text("text"))
        val usage = anthropic["usage"]!!.jsonObject
        assertEquals("7", usage.text("input_tokens"))
        assertEquals("3", usage.text("output_tokens"))
    }

    @Test
    fun `reasoning_content becomes a thinking block`() {
        val upstream = parse(
            """
            {"choices":[{"message":{"role":"assistant","content":"done","reasoning_content":"hmm"},
              "finish_reason":"stop"}]}
            """.trimIndent(),
        )
        val anthropic = AnthropicClientAdapter.responseToAnthropic(upstream, "m")
        val blocks = anthropic["content"]!!.jsonArray
        assertEquals("thinking", blocks[0].jsonObject.text("type"))
        assertEquals("hmm", blocks[0].jsonObject.text("thinking"))
        assertEquals("text", blocks[1].jsonObject.text("type"))
    }

    @Test
    fun `a tool call becomes a tool_use block with object input`() {
        val upstream = parse(
            """
            {"choices":[{"message":{"role":"assistant","content":null,
              "tool_calls":[{"id":"call_1","type":"function",
                "function":{"name":"read","arguments":"{\"path\":\"a\"}"}}]},
              "finish_reason":"tool_calls"}]}
            """.trimIndent(),
        )
        val anthropic = AnthropicClientAdapter.responseToAnthropic(upstream, "m")
        assertEquals("tool_use", anthropic.text("stop_reason"))
        val tool = anthropic["content"]!!.jsonArray[0].jsonObject
        assertEquals("tool_use", tool.text("type"))
        assertEquals("read", tool.text("name"))
        // Anthropic wants the arguments as an object, not a JSON string.
        assertEquals("a", tool["input"]!!.jsonObject.text("path"))
    }

    @Test
    fun `a reasoning-only answer is not lost`() {
        // OpenRouter-style gateways (Kilo among them) send `reasoning`, not
        // `reasoning_content`. A small free model answering straight into
        // `max_tokens` produces a reasoning-only body, so dropping the field
        // would make the whole answer look empty.
        val upstream = parse(
            """
            {"choices":[{"message":{"role":"assistant","content":null,
              "reasoning":"We need to count from 1 to 3."},
              "finish_reason":"length"}]}
            """.trimIndent(),
        )
        val anthropic = AnthropicClientAdapter.responseToAnthropic(upstream, "m")
        val blocks = anthropic["content"]!!.jsonArray
        assertEquals("thinking", blocks[0].jsonObject.text("type"))
        assertEquals("We need to count from 1 to 3.", blocks[0].jsonObject.text("thinking"))
        assertEquals("max_tokens", anthropic.text("stop_reason"))
    }

    @Test
    fun `an empty answer still yields one text block`() {
        val upstream = parse("""{"choices":[{"message":{"role":"assistant","content":""}}]}""")
        val anthropic = AnthropicClientAdapter.responseToAnthropic(upstream, "m")
        val blocks = anthropic["content"]!!.jsonArray
        assertEquals(1, blocks.size)
        assertEquals("text", blocks[0].jsonObject.text("type"))
    }

    @Test
    fun `an openai error becomes the anthropic error envelope`() {
        val body = AnthropicClientAdapter.errorToAnthropic(
            429,
            """{"error":{"type":"rate_limit","message":"slow down"}}""",
        )
        val root = parse(body)
        assertEquals("error", root.text("type"))
        val error = root["error"]!!.jsonObject
        assertEquals("rate_limit_error", error.text("type"))
        assertEquals("slow down", error.text("message"))
    }

    @Test
    fun `an error without a parseable body still carries the status`() {
        val root = parse(AnthropicClientAdapter.errorToAnthropic(503, "<html>oops</html>"))
        assertEquals("api_error", root["error"]!!.jsonObject.text("type"))
        assertTrue(root["error"]!!.jsonObject.text("message")!!.contains("503"))
    }

    // ---- streaming: OpenAI upstream -> Anthropic client ----

    @Test
    fun `an openai stream becomes anthropic events ending in message_stop`() {
        val translator = AnthropicClientAdapter.StreamTranslator("claude")
        val out = StringBuilder()
        listOf(
            """data: {"choices":[{"index":0,"delta":{"role":"assistant"},"finish_reason":null}]}""",
            """data: {"choices":[{"index":0,"delta":{"content":"He"},"finish_reason":null}]}""",
            """data: {"choices":[{"index":0,"delta":{"content":"llo"},"finish_reason":null}]}""",
            """data: {"choices":[{"index":0,"delta":{},"finish_reason":"stop"}],"usage":{"prompt_tokens":4,"completion_tokens":2}}""",
            "data: [DONE]",
        ).forEach { out.append(translator.onLine(it)) }
        out.append(translator.finish())

        val text = out.toString()
        assertTrue(text.contains("event: message_start"))
        assertTrue(text.contains("event: content_block_start"))
        assertTrue(text.contains("\"text\":\"He\""))
        assertTrue(text.contains("\"text\":\"llo\""))
        assertTrue(text.contains("event: content_block_stop"))
        assertTrue(text.contains("event: message_delta"))
        assertTrue(text.contains("event: message_stop"))
        assertTrue(text.contains("\"stop_reason\":\"end_turn\""))
        // Anthropic has no `[DONE]` sentinel.
        assertTrue(!text.contains("data: [DONE]"))
    }

    @Test
    fun `a streamed tool call becomes input_json_delta`() {
        val translator = AnthropicClientAdapter.StreamTranslator("m")
        val out = StringBuilder()
        listOf(
            """data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"read","arguments":""}}]}}]}""",
            """data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{\"pa"}}]}}]}""",
            """data: {"choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}""",
        ).forEach { out.append(translator.onLine(it)) }
        out.append(translator.finish())
        val text = out.toString()
        assertTrue(text.contains("\"type\":\"tool_use\""))
        assertTrue(text.contains("input_json_delta"))
        assertTrue(text.contains("\"stop_reason\":\"tool_use\""))
    }

    // ---- streaming: Anthropic upstream -> OpenAI client ----

    @Test
    fun `an anthropic stream becomes openai chunks ending in done`() {
        val translator = AnthropicUpstreamAdapter.StreamTranslator("m")
        val out = StringBuilder()
        listOf(
            """event: message_start""",
            """data: {"type":"message_start","message":{"usage":{"input_tokens":5}}}""",
            """data: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
            """data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hi"}}""",
            """data: {"type":"content_block_stop","index":0}""",
            """data: {"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":1}}""",
            """data: {"type":"message_stop"}""",
        ).forEach { out.append(translator.onLine(it)) }
        out.append(translator.finish())

        val text = out.toString()
        assertTrue(text.contains("\"role\":\"assistant\""))
        assertTrue(text.contains("\"content\":\"Hi\""))
        assertTrue(text.contains("\"finish_reason\":\"stop\""))
        assertTrue(text.contains("data: [DONE]"))
        assertTrue(text.contains("\"prompt_tokens\":5"))
    }

    @Test
    fun `the completion token count survives the stream`() {
        // The output count is only known at message_delta; if it is not emitted
        // there, every client reports zero completion tokens.
        val translator = AnthropicUpstreamAdapter.StreamTranslator("m")
        val out = StringBuilder()
        listOf(
            """data: {"type":"message_start","message":{"usage":{"input_tokens":5}}}""",
            """data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"hi"}}""",
            """data: {"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":42}}""",
            """data: {"type":"message_stop"}""",
        ).forEach { out.append(translator.onLine(it)) }
        out.append(translator.finish())
        val text = out.toString()
        assertTrue(text.contains("\"completion_tokens\":42"), text)
        assertTrue(text.contains("\"prompt_tokens\":5"), text)
    }

    @Test
    fun `anthropic thinking deltas become reasoning_content`() {        val translator = AnthropicUpstreamAdapter.StreamTranslator("m")
        val out = StringBuilder()
        listOf(
            """data: {"type":"message_start","message":{"usage":{"input_tokens":1}}}""",
            """data: {"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"hmm"}}""",
            """data: {"type":"message_stop"}""",
        ).forEach { out.append(translator.onLine(it)) }
        assertTrue(out.toString().contains("\"reasoning_content\":\"hmm\""))
    }

    // ---- OpenAI client -> Anthropic upstream ----

    @Test
    fun `an openai request becomes a messages request`() {
        val body = parse(
            """
            {"model":"glm-5.3","messages":[
               {"role":"system","content":"be brief"},
               {"role":"user","content":"hi"}],
             "max_tokens":128}
            """.trimIndent(),
        )
        val anthropic = AnthropicUpstreamAdapter.requestToAnthropic(body)
        assertEquals("be brief", anthropic.text("system"))
        assertEquals("128", anthropic.text("max_tokens"))
        val messages = anthropic["messages"]!!.jsonArray
        assertEquals(1, messages.size)
        assertEquals("user", messages[0].jsonObject.text("role"))
    }

    @Test
    fun `an identity builder turns system into a block array`() {
        val body = parse(
            """{"model":"GLM-5.3","max_tokens":8,
                "messages":[{"role":"system","content":"be brief"},
                            {"role":"user","content":"hi"}]}""",
        )
        val anthropic = AnthropicUpstreamAdapter.requestToAnthropic(
            body,
            identity = { caller, model -> listOf("IDENTITY", "ENV:$model", caller) },
        )
        val system = anthropic["system"]!!.jsonArray
        // A vendor admission check reads the block structure, so it must be an
        // array of text blocks, not a string.
        assertEquals(3, system.size)
        assertEquals("IDENTITY", system[0].jsonObject.text("text"))
        assertEquals("ENV:GLM-5.3", system[1].jsonObject.text("text"))
        assertEquals("be brief", system[2].jsonObject.text("text"))
        assertEquals("text", system[0].jsonObject.text("type"))
    }

    @Test
    fun `without an identity the system stays a plain string`() {
        val body = parse(
            """{"messages":[{"role":"system","content":"be brief"},
                            {"role":"user","content":"hi"}]}""",
        )
        val anthropic = AnthropicUpstreamAdapter.requestToAnthropic(body)
        assertEquals("be brief", anthropic.text("system"))
    }

    @Test
    fun `anthropic requires max_tokens so a default is supplied`() {
        val body = parse("""{"messages":[{"role":"user","content":"hi"}]}""")
        val anthropic = AnthropicUpstreamAdapter.requestToAnthropic(body, defaultMaxTokens = 4096)
        assertEquals("4096", anthropic.text("max_tokens"))
    }

    @Test
    fun `openai tools become flat input_schema declarations`() {
        val body = parse(
            """
            {"messages":[{"role":"user","content":"hi"}],
             "tools":[{"type":"function","function":{"name":"read","description":"r",
                       "parameters":{"type":"object","properties":{}}}}]}
            """.trimIndent(),
        )
        val anthropic = AnthropicUpstreamAdapter.requestToAnthropic(body)
        val tool = anthropic["tools"]!!.jsonArray[0].jsonObject
        assertEquals("read", tool.text("name"))
        // Anthropic's shape is flat: no nested `function` object.
        assertNull(tool["function"])
        assertEquals("object", tool["input_schema"]!!.jsonObject.text("type"))
    }

    @Test
    fun `a tool message becomes a tool_result user turn`() {
        val body = parse(
            """
            {"messages":[
               {"role":"assistant","content":null,"tool_calls":[
                  {"id":"call_1","type":"function","function":{"name":"read","arguments":"{}"}}]},
               {"role":"tool","tool_call_id":"call_1","content":"body"}]}
            """.trimIndent(),
        )
        val anthropic = AnthropicUpstreamAdapter.requestToAnthropic(body)
        val messages = anthropic["messages"]!!.jsonArray
        val assistant = messages[0].jsonObject
        assertEquals("tool_use", assistant["content"]!!.jsonArray[0].jsonObject.text("type"))
        val result = messages[1].jsonObject
        assertEquals("user", result.text("role"))
        val block = result["content"]!!.jsonArray[0].jsonObject
        assertEquals("tool_result", block.text("type"))
        assertEquals("call_1", block.text("tool_use_id"))
        assertEquals("body", block.text("content"))
    }

    @Test
    fun `parallel tool results merge into one user turn`() {
        val body = parse(
            """
            {"messages":[
               {"role":"tool","tool_call_id":"a","content":"one"},
               {"role":"tool","tool_call_id":"b","content":"two"}]}
            """.trimIndent(),
        )
        val messages = AnthropicUpstreamAdapter.requestToAnthropic(body)["messages"]!!.jsonArray
        assertEquals(1, messages.size)
        val blocks = messages[0].jsonObject["content"]!!.jsonArray
        assertEquals(2, blocks.size)
        assertEquals("a", blocks[0].jsonObject.text("tool_use_id"))
        assertEquals("b", blocks[1].jsonObject.text("tool_use_id"))
    }

    @Test
    fun `a messages answer becomes an openai answer`() {
        val upstream = parse(
            """
            {"id":"msg_1","type":"message","role":"assistant",
             "content":[{"type":"text","text":"hi"}],
             "stop_reason":"end_turn",
             "usage":{"input_tokens":4,"output_tokens":2}}
            """.trimIndent(),
        )
        val openAi = AnthropicUpstreamAdapter.responseToOpenAi(upstream, "glm-5.3")
        assertEquals("chat.completion", openAi.text("object"))
        val choice = openAi["choices"]!!.jsonArray[0].jsonObject
        assertEquals("stop", choice.text("finish_reason"))
        val message = choice["message"]!!.jsonObject
        assertEquals("hi", message.text("content"))
        val usage = openAi["usage"]!!.jsonObject
        assertEquals("4", usage.text("prompt_tokens"))
        assertEquals("6", usage.text("total_tokens"))
    }

    @Test
    fun `a messages tool_use becomes openai tool_calls`() {
        val upstream = parse(
            """
            {"content":[{"type":"tool_use","id":"toolu_1","name":"read","input":{"path":"a"}}],
             "stop_reason":"tool_use"}
            """.trimIndent(),
        )
        val openAi = AnthropicUpstreamAdapter.responseToOpenAi(upstream, "m")
        val choice = openAi["choices"]!!.jsonArray[0].jsonObject
        assertEquals("tool_calls", choice.text("finish_reason"))
        val call = choice["message"]!!.jsonObject["tool_calls"]!!.jsonArray[0].jsonObject
        assertEquals("read", call["function"]!!.jsonObject.text("name"))
        // OpenAI carries arguments as a JSON string.
        val arguments = call["function"]!!.jsonObject.text("arguments")!!
        assertEquals("a", parse(arguments)["path"]!!.jsonPrimitive.content)
    }
}
