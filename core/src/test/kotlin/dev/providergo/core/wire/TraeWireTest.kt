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
import kotlin.test.assertTrue

/**
 * TRAE's SOLO wire format.
 *
 * The upstream validates field shapes, so these tests pin the shapes that were
 * verified against the vendor client rather than the ones that merely look
 * reasonable: message content is a block array, tool calls use
 * `function_call`, and tool `parameters` is a JSON **string**.
 */
class TraeWireTest {
    private fun parse(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.content

    @Test
    fun `a request is rewritten into the solo shape`() {
        val body = parse(
            """
            {"model":"glm-5.2","messages":[{"role":"user","content":"hi"}],
             "max_tokens":64}
            """.trimIndent(),
        )
        val solo = TraeWire.requestToSolo(body, "solo_agent")
        assertEquals("solo_agent", solo.text("function"))
        assertEquals("glm-5.2", solo.text("config_name"))
        assertEquals("glm-5.2", solo.text("model"))
        // SOLO always streams.
        assertEquals("true", solo.text("stream"))
        val content = solo["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonArray
        assertEquals("text", content[0].jsonObject.text("type"))
        assertEquals("hi", content[0].jsonObject.text("text"))
    }

    @Test
    fun `a dev-suffixed model is called by its base name`() {
        val body = parse("""{"model":"glm-5.2__dev","messages":[{"role":"user","content":"x"}]}""")
        val solo = TraeWire.requestToSolo(body, "solo_agent")
        assertEquals("glm-5.2", solo.text("config_name"))
    }

    @Test
    fun `assistant tool calls become function_call`() {
        val body = parse(
            """
            {"model":"m","messages":[
              {"role":"assistant","content":null,"tool_calls":[
                 {"id":"c1","type":"function","function":{"name":"read","arguments":"{}"}}]}]}
            """.trimIndent(),
        )
        val solo = TraeWire.requestToSolo(body, "solo_agent")
        val call = solo["messages"]!!.jsonArray[0].jsonObject["tool_calls"]!!.jsonArray[0].jsonObject
        assertEquals("read", call["function_call"]!!.jsonObject.text("name"))
        // SOLO does not understand the OpenAI `function` key here.
        assertEquals(null, call["function"])
    }

    @Test
    fun `a nameless tool call is dropped`() {
        val body = parse(
            """
            {"model":"m","messages":[
              {"role":"assistant","content":null,"tool_calls":[
                 {"id":"c1","type":"function","function":{"name":"","arguments":"{}"}}]}]}
            """.trimIndent(),
        )
        val solo = TraeWire.requestToSolo(body, "solo_agent")
        // The upstream rejects the whole request over an unusable tool call.
        assertEquals(null, solo["messages"]!!.jsonArray[0].jsonObject["tool_calls"])
    }

    @Test
    fun `tool parameters are serialised to a string`() {
        val body = parse(
            """
            {"model":"m","messages":[{"role":"user","content":"x"}],
             "tools":[{"type":"function","function":{"name":"read",
                       "parameters":{"type":"object","properties":{}}}}]}
            """.trimIndent(),
        )
        val solo = TraeWire.requestToSolo(body, "solo_agent")
        val parameters = solo["tools"]!!.jsonArray[0].jsonObject["function"]!!.jsonObject["parameters"]
        // A JSON string, not an object.
        assertTrue(parameters is JsonPrimitive)
        assertTrue((parameters as JsonPrimitive).content.contains("\"type\":\"object\""))
    }

    @Test
    fun `a named tool choice becomes the bare function name`() {
        val body = parse(
            """
            {"model":"m","messages":[{"role":"user","content":"x"}],
             "tool_choice":{"type":"function","function":{"name":"read"}}}
            """.trimIndent(),
        )
        val solo = TraeWire.requestToSolo(body, "solo_agent")
        assertEquals("read", solo.text("tool_choice"))
    }

    @Test
    fun `tool_choice none drops the tool table`() {
        val body = parse(
            """
            {"model":"m","messages":[{"role":"user","content":"x"}],
             "tool_choice":"none",
             "tools":[{"type":"function","function":{"name":"read","parameters":{}}}]}
            """.trimIndent(),
        )
        val solo = TraeWire.requestToSolo(body, "solo_agent")
        assertEquals(null, solo["tool_choice"])
        assertEquals(null, solo["tools"])
    }

    @Test
    fun `a solo output event becomes openai chunks`() {
        val translator = TraeWire.StreamTranslator("glm-5.2")
        val out = StringBuilder()
        out.append(translator.onLine("event: output"))
        out.append(translator.onLine("""data: {"response":"He"}"""))
        out.append(translator.onLine(""))
        out.append(translator.onLine("event: output"))
        out.append(translator.onLine("""data: {"response":"llo","reasoning_content":"hmm"}"""))
        out.append(translator.onLine(""))
        out.append(translator.onLine("event: done"))
        out.append(translator.onLine("""data: {"finish_reason":"stop"}"""))
        out.append(translator.onLine(""))
        out.append(translator.finish())

        val text = out.toString()
        assertTrue(text.contains("\"role\":\"assistant\""), text)
        assertTrue(text.contains("\"content\":\"He\""), text)
        assertTrue(text.contains("\"content\":\"llo\""), text)
        assertTrue(text.contains("\"reasoning_content\":\"hmm\""), text)
        assertTrue(text.contains("\"finish_reason\":\"stop\""), text)
        assertTrue(text.contains("data: [DONE]"), text)
    }

    @Test
    fun `a solo error event is surfaced rather than treated as a clean stop`() {
        val translator = TraeWire.StreamTranslator("m")
        val out = StringBuilder()
        out.append(translator.onLine("event: error"))
        out.append(translator.onLine("""data: {"code":4008,"message":"quota exceeded"}"""))
        out.append(translator.onLine(""))
        val text = out.toString()
        assertTrue(text.contains("\"error\""), text)
        assertTrue(text.contains("quota exceeded"), text)
        assertTrue(text.contains("\"code\":4008"), text)
    }

    @Test
    fun `an in-band error is reported by firstError`() {
        val sse = buildString {
            append("event: output\n")
            append("""data: {"response":"partial"}""").append("\n\n")
            append("event: error\n")
            append("""data: {"code":4008,"message":"quota exceeded"}""").append("\n\n")
        }
        val error = TraeWire.firstError(sse)
        assertEquals(4008, error?.first)
        assertEquals("quota exceeded", error?.second)
    }

    @Test
    fun `a clean stream has no in-band error`() {
        val sse = "event: output\ndata: {\"response\":\"ok\"}\n\nevent: done\ndata: {\"finish_reason\":\"stop\"}\n\n"
        assertEquals(null, TraeWire.firstError(sse))
    }

    @Test
    fun `a whole solo stream folds into one completion`() {
        val sse = buildString {
            append("event: output\n")
            append("""data: {"response":"Hello "}""").append("\n\n")
            append("event: output\n")
            append("""data: {"response":"world"}""").append("\n\n")
            append("event: token_usage\n")
            append("""data: {"prompt_tokens":7,"completion_tokens":2}""").append("\n\n")
            append("event: done\n")
            append("""data: {"finish_reason":"stop"}""").append("\n\n")
        }
        val completion = TraeWire.accumulate(sse, "glm-5.2")
        assertEquals("chat.completion", completion.text("object"))
        val choice = completion["choices"]!!.jsonArray[0].jsonObject
        assertEquals("Hello world", choice["message"]!!.jsonObject.text("content"))
        assertEquals("stop", choice.text("finish_reason"))
        val usage = completion["usage"]!!.jsonObject
        assertEquals("7", usage.text("prompt_tokens"))
        assertEquals("2", usage.text("completion_tokens"))
    }

    @Test
    fun `a tool call survives the fold into a completion`() {
        val sse = buildString {
            append("event: output\n")
            append("""data: {"tool_calls":[{"index":0,"id":"c1","function":{"name":"read","arguments":"{\"path\":"}}]}""")
            append("\n\n")
            append("event: output\n")
            append("""data: {"tool_calls":[{"index":0,"function":{"arguments":"\"a\"}"}}]}""").append("\n\n")
            append("event: done\n")
            append("""data: {"finish_reason":"tool_calls"}""").append("\n\n")
        }
        val completion = TraeWire.accumulate(sse, "m")
        val choice = completion["choices"]!!.jsonArray[0].jsonObject
        assertEquals("tool_calls", choice.text("finish_reason"))
        val call = choice["message"]!!.jsonObject["tool_calls"]!!.jsonArray[0].jsonObject
        assertEquals("read", call["function"]!!.jsonObject.text("name"))
        assertEquals("""{"path":"a"}""", call["function"]!!.jsonObject.text("arguments"))
    }
}
