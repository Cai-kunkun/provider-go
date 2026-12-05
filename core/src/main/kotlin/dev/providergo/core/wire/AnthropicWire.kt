package dev.providergo.core.wire

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Translates between the Anthropic Messages wire format and OpenAI Chat
 * Completions.
 *
 * Two adapters exist because the two directions are not symmetric in practice:
 *
 * - [AnthropicClientAdapter] serves `POST /anthropic/v1/messages`: an Anthropic
 *   SDK client sends Messages JSON, the gateway forwards OpenAI JSON upstream,
 *   and the answer is translated back to Messages shape (including SSE).
 * - [AnthropicUpstreamAdapter] serves channels whose upstream speaks Messages
 *   (ZCode, MiniMax Code): an OpenAI JSON request is rewritten into Messages
 *   JSON, and the Messages answer is translated back into OpenAI shape.
 *
 * Both keep the translation pure: no I/O, no coroutines, so the shape rules can
 * be unit tested directly.
 *
 * The mapping follows the documented protocol, with the rules that matter in
 * practice called out at each site:
 *
 * | dimension | OpenAI | Anthropic |
 * |---|---|---|
 * | system | `messages[0].role == "system"` | top-level `system` |
 * | tools | `tools[].function.{name,description,parameters}` | `tools[].{name,description,input_schema}` |
 * | tool call | `tool_calls[].function.arguments` (JSON **string**) | `content[].{type:tool_use,input}` (an **object**) |
 * | tool result | `{role:"tool",tool_call_id,content}` | `{role:"user",content:[{type:tool_result,...}]}` |
 * | stream end | `data: [DONE]` | `message_stop` (no `[DONE]`) |
 * | thinking | `delta.reasoning_content` | `content_block_delta` `thinking_delta` |
 */
public object AnthropicClientAdapter {

    /**
     * Rewrites an Anthropic Messages request body into an OpenAI chat body.
     *
     * `max_tokens` is carried through unchanged when present; the OpenAI side
     * treats it as an upper bound on the completion.
     */
    public fun requestToOpenAi(body: JsonObject): JsonObject {
        val messages = mutableListOf<JsonElement>()
        systemText(body["system"])?.let { text ->
            if (text.isNotEmpty()) {
                messages += obj {
                    put("role", "system")
                    put("content", text)
                }
            }
        }

        (body["messages"] as? JsonArray)?.forEach { element ->
            val message = element.jsonObject
            when (message.str("role")) {
                "assistant" -> appendAssistant(messages, message)
                else -> appendUser(messages, message)
            }
        }

        return buildJsonObject {
            put("messages", JsonArray(messages))
            body.str("model")?.let { put("model", it) }
            body.int("max_tokens")?.let { put("max_tokens", it) }
            body.number("temperature")?.let { put("temperature", it) }
            body.number("top_p")?.let { put("top_p", it) }
            (body["stop_sequences"] as? JsonArray)?.let { put("stop", it) }
            body.bool("stream")?.let { put("stream", it) }
            toolsToOpenAi(body["tools"])?.let { put("tools", it) }
            toolChoiceToOpenAi(body["tool_choice"])?.let { put("tool_choice", it) }
        }
    }

    /** Rewrites an OpenAI chat response into an Anthropic Messages response. */
    public fun responseToAnthropic(body: JsonObject, model: String): JsonObject {
        val choice = (body["choices"] as? JsonArray)?.firstOrNull()?.let {
            runCatching { it.jsonObject }.getOrNull()
        }
        val message = choice?.let { runCatching { it["message"]?.jsonObject }.getOrNull() }

        val blocks = mutableListOf<JsonElement>()
        message?.reasoningText()?.let { thinking ->
            blocks += obj {
                put("type", "thinking")
                put("thinking", thinking)
            }
        }
        message?.str("content")?.takeIf { it.isNotEmpty() }?.let { text ->
            blocks += obj {
                put("type", "text")
                put("text", text)
            }
        }
        (message?.get("tool_calls") as? JsonArray)?.forEach { element ->
            val call = element.jsonObject
            val function = call.obj("function") ?: JsonObject(emptyMap())
            blocks += obj {
                put("type", "tool_use")
                put("id", call.str("id") ?: "toolu_${call.str("function").hashCode()}")
                put("name", function.str("name").orEmpty())
                put("input", parseArguments(function.str("arguments")))
            }
        }
        if (blocks.isEmpty()) {
            blocks += obj {
                put("type", "text")
                put("text", "")
            }
        }

        val usage = body.obj("usage")
        return buildJsonObject {
            put("id", body.str("id") ?: "msg_${System.nanoTime()}")
            put("type", "message")
            put("role", "assistant")
            put("model", model)
            put("content", JsonArray(blocks))
            put("stop_reason", stopReason(choice?.str("finish_reason")))
            put("stop_sequence", JsonNull)
            put(
                "usage",
                obj {
                    put("input_tokens", usage?.int("prompt_tokens") ?: 0)
                    put("output_tokens", usage?.int("completion_tokens") ?: 0)
                },
            )
        }
    }

    /**
     * Turns an upstream error body into the Anthropic error envelope.
     *
     * Anthropic clients expect `{"type":"error","error":{"type":...,"message":...}}`;
     * relaying an OpenAI `{"error":{...}}` body would be rejected by the SDK's
     * decoder before the message is ever shown to the user.
     */
    public fun errorToAnthropic(status: Int, body: String?): String {
        val detail = body?.let { raw ->
            runCatching {
                val root = Json.parseToJsonElement(raw).jsonObject
                root["error"]?.let { error ->
                    runCatching { error.jsonObject.str("message") }.getOrNull()
                }
            }.getOrNull()
        }
        val message = detail ?: "Upstream request failed (HTTP $status)"
        val type = when (status) {
            400 -> "invalid_request_error"
            401, 403 -> "authentication_error"
            404 -> "not_found_error"
            429 -> "rate_limit_error"
            in 500..599 -> "api_error"
            else -> "api_error"
        }
        return buildJsonObject {
            put("type", "error")
            put(
                "error",
                obj {
                    put("type", type)
                    put("message", message)
                },
            )
        }.toString()
    }

    /**
     * Translates the OpenAI SSE stream into Anthropic SSE events.
     *
     * Feed it one line at a time via [onLine]; it returns the events that line
     * completed (`""` when the line produced nothing). Call [finish] at end of
     * stream to close any open content block and emit `message_stop`.
     */
    public class StreamTranslator(private val model: String) {
        private var started = false
        private var nextIndex = 0
        private var textIndex: Int? = null
        private var thinkingIndex: Int? = null
        private val toolBlocks = LinkedHashMap<Int, Int>()
        private var inputTokens = 0
        private var outputTokens = 0
        private var stopped = false

        /** Handles one raw SSE line and returns the events to write. */
        public fun onLine(line: String): String {
            if (stopped) return ""
            val trimmed = line.trim()
            if (!trimmed.startsWith("data:")) return ""
            val payload = trimmed.removePrefix("data:").trim()
            if (payload.isEmpty()) return ""
            if (payload == "[DONE]") return finish()

            val chunk = runCatching { Json.parseToJsonElement(payload).jsonObject }.getOrNull() ?: return ""

            chunk.obj("usage")?.let { usage ->
                usage.int("prompt_tokens")?.let { inputTokens = it }
                usage.int("completion_tokens")?.let { outputTokens = it }
            }

            val out = StringBuilder()
            if (!started) {
                started = true
                out.append(messageStart())
            }

            val choice = (chunk["choices"] as? JsonArray)?.firstOrNull()?.let {
                runCatching { it.jsonObject }.getOrNull()
            }
            val delta = choice?.let { runCatching { it["delta"]?.jsonObject }.getOrNull() }

            delta?.reasoningText()?.let { thinking ->
                if (thinkingIndex == null) {
                    textIndex?.let { out.append(blockStop(it)); textIndex = null }
                    val index = nextIndex++
                    thinkingIndex = index
                    out.append(
                        event(
                            "content_block_start",
                            obj {
                                put("type", "content_block_start")
                                put("index", index)
                                put(
                                    "content_block",
                                    obj {
                                        put("type", "thinking")
                                        put("thinking", "")
                                    },
                                )
                            },
                        ),
                    )
                }
                out.append(
                    event(
                        "content_block_delta",
                        obj {
                            put("type", "content_block_delta")
                            put("index", thinkingIndex!!)
                            put(
                                "delta",
                                obj {
                                    put("type", "thinking_delta")
                                    put("thinking", thinking)
                                },
                            )
                        },
                    ),
                )
            }

            delta?.str("content")?.takeIf { it.isNotEmpty() }?.let { text ->
                thinkingIndex?.let { out.append(blockStop(it)); thinkingIndex = null }
                if (textIndex == null) {
                    val index = nextIndex++
                    textIndex = index
                    out.append(
                        event(
                            "content_block_start",
                            obj {
                                put("type", "content_block_start")
                                put("index", index)
                                put(
                                    "content_block",
                                    obj {
                                        put("type", "text")
                                        put("text", "")
                                    },
                                )
                            },
                        ),
                    )
                }
                out.append(
                    event(
                        "content_block_delta",
                        obj {
                            put("type", "content_block_delta")
                            put("index", textIndex!!)
                            put(
                                "delta",
                                obj {
                                    put("type", "text_delta")
                                    put("text", text)
                                },
                            )
                        },
                    ),
                )
            }

            (delta?.get("tool_calls") as? JsonArray)?.forEach { element ->
                val call = element.jsonObject
                val openAiIndex = call.int("index") ?: 0
                val function = call.obj("function")
                var blockIndex = toolBlocks[openAiIndex]
                if (blockIndex == null) {
                    textIndex?.let { out.append(blockStop(it)); textIndex = null }
                    thinkingIndex?.let { out.append(blockStop(it)); thinkingIndex = null }
                    val index = nextIndex++
                    blockIndex = index
                    toolBlocks[openAiIndex] = index
                    out.append(
                        event(
                            "content_block_start",
                            obj {
                                put("type", "content_block_start")
                                put("index", index)
                                put(
                                    "content_block",
                                    obj {
                                        put("type", "tool_use")
                                        put("id", call.str("id") ?: "toolu_$index")
                                        put("name", function?.str("name").orEmpty())
                                        put("input", JsonObject(emptyMap()))
                                    },
                                )
                            },
                        ),
                    )
                }
                function?.str("arguments")?.takeIf { it.isNotEmpty() }?.let { partial ->
                    out.append(
                        event(
                            "content_block_delta",
                            obj {
                                put("type", "content_block_delta")
                                put("index", blockIndex)
                                put(
                                    "delta",
                                    obj {
                                        put("type", "input_json_delta")
                                        put("partial_json", partial)
                                    },
                                )
                            },
                        ),
                    )
                }
            }

            choice?.str("finish_reason")?.let { reason ->
                out.append(finishWith(stopReason(reason)))
                stopped = true
            }
            return out.toString()
        }

        /** Emits the closing events. Safe to call more than once. */
        public fun finish(): String {
            if (stopped) return ""
            stopped = true
            return finishWith("end_turn")
        }

        private fun finishWith(stopReason: String): String {
            val out = StringBuilder()
            if (!started) {
                started = true
                out.append(messageStart())
            }
            textIndex?.let { out.append(blockStop(it)); textIndex = null }
            thinkingIndex?.let { out.append(blockStop(it)); thinkingIndex = null }
            toolBlocks.values.forEach { out.append(blockStop(it)) }
            toolBlocks.clear()
            out.append(
                event(
                    "message_delta",
                    obj {
                        put("type", "message_delta")
                        put(
                            "delta",
                            obj {
                                put("stop_reason", stopReason)
                                put("stop_sequence", JsonNull)
                            },
                        )
                        put("usage", obj { put("output_tokens", outputTokens) })
                    },
                ),
            )
            out.append(
                event(
                    "message_stop",
                    obj { put("type", "message_stop") },
                ),
            )
            return out.toString()
        }

        private fun messageStart(): String = event(
            "message_start",
            obj {
                put("type", "message_start")
                put(
                    "message",
                    obj {
                        put("id", "msg_${System.nanoTime()}")
                        put("type", "message")
                        put("role", "assistant")
                        put("model", model)
                        put("content", JsonArray(emptyList()))
                        put("stop_reason", JsonNull)
                        put("stop_sequence", JsonNull)
                        put(
                            "usage",
                            obj {
                                put("input_tokens", inputTokens)
                                put("output_tokens", 0)
                            },
                        )
                    },
                )
            },
        )

        private fun blockStop(index: Int): String = event(
            "content_block_stop",
            obj {
                put("type", "content_block_stop")
                put("index", index)
            },
        )

        private fun event(name: String, payload: JsonObject): String =
            "event: $name\ndata: $payload\n\n"
    }

    // ---- helpers ----

    private fun appendUser(out: MutableList<JsonElement>, message: JsonObject) {
        val content = message["content"]
        if (content is JsonPrimitive) {
            val text = content.contentOrNull.orEmpty()
            if (text.isNotEmpty()) {
                out += obj {
                    put("role", "user")
                    put("content", text)
                }
            }
            return
        }
        val blocks = content as? JsonArray ?: return
        val parts = mutableListOf<JsonElement>()
        for (element in blocks) {
            val block = runCatching { element.jsonObject }.getOrNull() ?: continue
            when (block.str("type")) {
                "text" -> {
                    val text = block.str("text").orEmpty()
                    if (text.isNotEmpty()) {
                        parts += obj {
                            put("type", "text")
                            put("text", text)
                        }
                    }
                }
                "image" -> imageUrl(block)?.let { url ->
                    parts += obj {
                        put("type", "image_url")
                        put("image_url", obj { put("url", url) })
                    }
                }
                "tool_result" -> {
                    // OpenAI wants tool results as their own `tool` messages,
                    // which must precede any user content in this turn.
                    out += obj {
                        put("role", "tool")
                        put("tool_call_id", block.str("tool_use_id").orEmpty())
                        put("content", toolResultText(block["content"]))
                    }
                }
                else -> Unit
            }
        }
        if (parts.isNotEmpty()) {
            out += obj {
                put("role", "user")
                put("content", JsonArray(parts))
            }
        }
    }

    private fun appendAssistant(out: MutableList<JsonElement>, message: JsonObject) {
        val content = message["content"]
        val text = StringBuilder()
        val toolCalls = mutableListOf<JsonElement>()
        if (content is JsonPrimitive) {
            text.append(content.contentOrNull.orEmpty())
        } else {
            (content as? JsonArray)?.forEach { element ->
                val block = runCatching { element.jsonObject }.getOrNull() ?: return@forEach
                when (block.str("type")) {
                    "text" -> text.append(block.str("text").orEmpty())
                    "tool_use" -> toolCalls += obj {
                        put("id", block.str("id").orEmpty())
                        put("type", "function")
                        put(
                            "function",
                            obj {
                                put("name", block.str("name").orEmpty())
                                put("arguments", (block["input"] ?: JsonObject(emptyMap())).toString())
                            },
                        )
                    }
                    else -> Unit
                }
            }
        }
        if (text.isEmpty() && toolCalls.isEmpty()) return
        out += obj {
            put("role", "assistant")
            if (text.isEmpty()) put("content", JsonNull) else put("content", text.toString())
            if (toolCalls.isNotEmpty()) put("tool_calls", JsonArray(toolCalls))
        }
    }

    private fun imageUrl(block: JsonObject): String? {
        val source = block.obj("source") ?: return null
        return when (source.str("type")) {
            "base64" -> {
                val mediaType = source.str("media_type") ?: "image/png"
                val data = source.str("data") ?: return null
                "data:$mediaType;base64,$data"
            }
            "url" -> source.str("url")
            else -> null
        }
    }

    private fun toolResultText(content: JsonElement?): String {
        if (content is JsonPrimitive) return content.contentOrNull.orEmpty()
        val blocks = content as? JsonArray ?: return ""
        return blocks.mapNotNull { element ->
            val block = runCatching { element.jsonObject }.getOrNull() ?: return@mapNotNull null
            block.str("text")
        }.joinToString("")
    }

    private fun systemText(system: JsonElement?): String? {
        if (system is JsonPrimitive) return system.contentOrNull
        val blocks = system as? JsonArray ?: return null
        return blocks.mapNotNull { element ->
            runCatching { element.jsonObject.str("text") }.getOrNull()
        }.joinToString("\n\n")
    }

    private fun toolsToOpenAi(tools: JsonElement?): JsonArray? {
        val array = tools as? JsonArray ?: return null
        if (array.isEmpty()) return null
        return buildJsonArray {
            array.forEach { element ->
                val tool = runCatching { element.jsonObject }.getOrNull() ?: return@forEach
                add(
                    obj {
                        put("type", "function")
                        put(
                            "function",
                            obj {
                                put("name", tool.str("name").orEmpty())
                                tool.str("description")?.let { put("description", it) }
                                put(
                                    "parameters",
                                    tool["input_schema"] ?: obj {
                                        put("type", "object")
                                        put("properties", JsonObject(emptyMap()))
                                    },
                                )
                            },
                        )
                    },
                )
            }
        }
    }

    private fun toolChoiceToOpenAi(choice: JsonElement?): JsonElement? {
        val record = choice as? JsonObject ?: return null
        return when (record.str("type")) {
            "auto" -> JsonPrimitive("auto")
            "any" -> JsonPrimitive("required")
            "none" -> JsonPrimitive("none")
            "tool" -> record.str("name")?.let { name ->
                obj {
                    put("type", "function")
                    put("function", obj { put("name", name) })
                }
            }
            else -> null
        }
    }

    private fun parseArguments(raw: String?): JsonElement {
        if (raw.isNullOrBlank()) return JsonObject(emptyMap())
        return runCatching {
            Json.parseToJsonElement(raw)
        }.getOrElse { JsonObject(emptyMap()) }
    }

    private fun stopReason(finishReason: String?): String = when (finishReason) {
        "length" -> "max_tokens"
        "tool_calls", "function_call" -> "tool_use"
        else -> "end_turn"
    }
}

/**
 * The inverse adapter: an OpenAI-shaped request is sent to an Anthropic Messages
 * upstream, and the Messages answer is translated back into OpenAI shape.
 */
public object AnthropicUpstreamAdapter {

    /**
     * Rewrites an OpenAI chat request body into an Anthropic Messages body.
     *
     * Anthropic requires `max_tokens`, so [defaultMaxTokens] is used when the
     * client did not set one. A missing value would be rejected with 400 before
     * the model is ever reached.
     *
     * @param identity a builder for vendor-required identity blocks. It receives
     *   the caller's own system prompt and the upstream model id, and returns
     *   the blocks that must prefix `system`. `null` keeps the plain string form
     *   that a standard Messages upstream expects.
     */
    public fun requestToAnthropic(
        body: JsonObject,
        defaultMaxTokens: Int = 8192,
        identity: ((callerSystem: String, model: String) -> List<String>)? = null,
    ): JsonObject {
        val system = StringBuilder()
        val messages = mutableListOf<JsonElement>()

        (body["messages"] as? JsonArray)?.forEach { element ->
            val message = runCatching { element.jsonObject }.getOrNull() ?: return@forEach
            when (message.str("role")) {
                "system", "developer" -> {
                    val text = contentText(message["content"])
                    if (text.isNotEmpty()) {
                        if (system.isNotEmpty()) system.append("\n\n")
                        system.append(text)
                    }
                }
                "assistant" -> appendAssistant(messages, message)
                "tool" -> appendToolResult(messages, message)
                else -> appendUser(messages, message)
            }
        }

        return buildJsonObject {
            if (identity != null) {
                // Vendor-checked upstreams look at the structure of `system` as a
                // block array, so a plain string would be rejected regardless of
                // its text. The caller prompt goes last.
                val model = body.str("model").orEmpty()
                put(
                    "system",
                    buildJsonArray {
                        identity(system.toString(), model).forEach { text ->
                            add(
                                obj {
                                    put("type", "text")
                                    put("text", text)
                                },
                            )
                        }
                    },
                )
            } else if (system.isNotEmpty()) {
                put("system", system.toString())
            }
            put("messages", JsonArray(messages))
            body.str("model")?.let { put("model", it) }
            put("max_tokens", body.int("max_tokens") ?: defaultMaxTokens)
            body.number("temperature")?.let { put("temperature", it) }
            body.number("top_p")?.let { put("top_p", it) }
            stopSequences(body["stop"])?.let { put("stop_sequences", it) }
            body.bool("stream")?.let { put("stream", it) }
            toolsToAnthropic(body["tools"])?.let { put("tools", it) }
            toolChoiceToAnthropic(body["tool_choice"])?.let { put("tool_choice", it) }
        }
    }

    /** Rewrites an Anthropic Messages response into an OpenAI chat response. */
    public fun responseToOpenAi(body: JsonObject, model: String): JsonObject {
        val blocks = body["content"] as? JsonArray ?: JsonArray(emptyList())
        val text = StringBuilder()
        val reasoning = StringBuilder()
        val toolCalls = mutableListOf<JsonElement>()
        var toolIndex = 0

        blocks.forEach { element ->
            val block = runCatching { element.jsonObject }.getOrNull() ?: return@forEach
            when (block.str("type")) {
                "text" -> text.append(block.str("text").orEmpty())
                "thinking" -> reasoning.append(block.str("thinking").orEmpty())
                "tool_use" -> toolCalls += obj {
                    put("index", toolIndex++)
                    put("id", block.str("id").orEmpty())
                    put("type", "function")
                    put(
                        "function",
                        obj {
                            put("name", block.str("name").orEmpty())
                            put("arguments", (block["input"] ?: JsonObject(emptyMap())).toString())
                        },
                    )
                }
            }
        }

        val usage = body.obj("usage")
        val message = buildJsonObject {
            put("role", "assistant")
            put("content", if (text.isEmpty()) JsonNull else JsonPrimitive(text.toString()))
            if (reasoning.isNotEmpty()) put("reasoning_content", reasoning.toString())
            if (toolCalls.isNotEmpty()) put("tool_calls", JsonArray(toolCalls))
        }

        return buildJsonObject {
            put("id", body.str("id") ?: "chatcmpl_${System.nanoTime()}")
            put("object", "chat.completion")
            put("created", System.currentTimeMillis() / 1000)
            put("model", model)
            put(
                "choices",
                buildJsonArray {
                    add(
                        obj {
                            put("index", 0)
                            put("message", message)
                            put("finish_reason", finishReason(body.str("stop_reason")))
                        },
                    )
                },
            )
            put(
                "usage",
                obj {
                    put("prompt_tokens", usage?.int("input_tokens") ?: 0)
                    put("completion_tokens", usage?.int("output_tokens") ?: 0)
                    put("total_tokens", (usage?.int("input_tokens") ?: 0) + (usage?.int("output_tokens") ?: 0))
                },
            )
        }
    }

    /** Translates the Anthropic SSE stream into OpenAI chat chunks. */
    public class StreamTranslator(private val model: String) {
        private var started = false
        private var emittedRole = false
        private var openToolIndex: Int? = null
        private var stopReasonSeen = "end_turn"
        private var inputTokens = 0
        private var outputTokens = 0
        private var stopped = false

        /** Handles one raw SSE line and returns the chunks to write. */
        public fun onLine(line: String): String {
            if (stopped) return ""
            val trimmed = line.trim()
            val payload = when {
                trimmed.startsWith("data:") -> trimmed.removePrefix("data:").trim()
                trimmed.startsWith("event:") -> return ""
                else -> return ""
            }
            if (payload.isEmpty()) return ""
            val frame = runCatching { Json.parseToJsonElement(payload).jsonObject }.getOrNull()
                ?: return ""
            val type = frame.str("type") ?: return ""

            val out = StringBuilder()
            when (type) {
                "message_start" -> {
                    val message = frame.obj("message")
                    message?.obj("usage")?.int("input_tokens")?.let {
                        inputTokens = it
                        out.append(usageChunk(it, 0))
                    }
                    out.append(roleChunk())
                    started = true
                    emittedRole = true
                }
                "content_block_start" -> {
                    val block = frame.obj("content_block")
                    if (block?.str("type") == "tool_use") {
                        val index = frame.int("index") ?: 0
                        openToolIndex = index
                        out.append(
                            deltaChunk(
                                delta = obj {
                                    put(
                                        "tool_calls",
                                        buildJsonArray {
                                            add(
                                                obj {
                                                    put("index", index)
                                                    put("id", block.str("id").orEmpty())
                                                    put("type", "function")
                                                    put(
                                                        "function",
                                                        obj {
                                                            put("name", block.str("name").orEmpty())
                                                            put("arguments", "")
                                                        },
                                                    )
                                                },
                                            )
                                        },
                                    )
                                },
                            ),
                        )
                    }
                }
                "content_block_delta" -> {
                    val delta = frame.obj("delta") ?: return out.toString()
                    when (delta.str("type")) {
                        "text_delta" -> {
                            val text = delta.str("text").orEmpty()
                            if (text.isNotEmpty()) {
                                out.append(
                                    deltaChunk(
                                        delta = obj { put("content", text) },
                                    ),
                                )
                            }
                        }
                        "thinking_delta" -> {
                            val thinking = delta.str("thinking").orEmpty()
                            if (thinking.isNotEmpty()) {
                                out.append(
                                    deltaChunk(
                                        delta = obj { put("reasoning_content", thinking) },
                                    ),
                                )
                            }
                        }
                        "input_json_delta" -> {
                            val partial = delta.str("partial_json").orEmpty()
                            if (partial.isNotEmpty() && openToolIndex != null) {
                                out.append(
                                    deltaChunk(
                                        delta = obj {
                                            put(
                                                "tool_calls",
                                                buildJsonArray {
                                                    add(
                                                        obj {
                                                            put("index", openToolIndex)
                                                            put(
                                                                "function",
                                                                obj { put("arguments", partial) },
                                                            )
                                                        },
                                                    )
                                                },
                                            )
                                        },
                                    ),
                                )
                            }
                        }
                    }
                }
                "message_delta" -> {
                    frame.obj("delta")?.str("stop_reason")?.let { stopReasonSeen = it }
                    frame.obj("usage")?.int("output_tokens")?.let {
                        outputTokens = it
                        // The output count is only known at the end of the
                        // stream. Emitting it here is what makes the client's
                        // final usage chunk carry a real completion count
                        // instead of zero.
                        out.append(usageChunk(inputTokens, it))
                    }
                }
                "message_stop" -> {
                    out.append(finishChunk(stopReasonSeen))
                    stuckAppendDone { out.append(it) }
                    stopped = true
                }
            }
            return out.toString()
        }

        /** Emits the terminating chunk and `[DONE]`. */
        public fun finish(): String {
            if (stopped) return ""
            stopped = true
            val out = StringBuilder()
            if (!started) out.append(roleChunk())
            out.append(finishChunk(stopReasonSeen))
            out.append("[DONE]")
            return out.toString()
        }

        private inline fun stuckAppendDone(block: (String) -> Unit) {
            block("data: [DONE]\n\n")
        }

        private fun roleChunk(): String = chunk(
            obj {
                put(
                    "choices",
                    buildJsonArray {
                        add(obj { put("index", 0); put("delta", obj { put("role", "assistant") }); put("finish_reason", JsonNull) })
                    },
                )
            },
        )

        private fun deltaChunk(delta: JsonObject): String = chunk(
            obj {
                put(
                    "choices",
                    buildJsonArray {
                        add(obj { put("index", 0); put("delta", delta); put("finish_reason", JsonNull) })
                    },
                )
            },
        )

        private fun finishChunk(reason: String): String = chunk(
            obj {
                put(
                    "choices",
                    buildJsonArray {
                        add(obj { put("index", 0); put("delta", JsonObject(emptyMap())); put("finish_reason", finishReason(reason)) })
                    },
                )
            },
        )

        private fun usageChunk(input: Int, output: Int): String = chunk(
            obj {
                put("choices", JsonArray(emptyList()))
                put(
                    "usage",
                    obj {
                        put("prompt_tokens", input)
                        put("completion_tokens", output)
                        put("total_tokens", input + output)
                    },
                )
            },
        )

        private fun chunk(fields: JsonObject): String {
            val body = buildJsonObject {
                put("id", "chatcmpl_${System.nanoTime()}")
                put("object", "chat.completion.chunk")
                put("created", System.currentTimeMillis() / 1000)
                put("model", model)
                fields.forEach { (key, value) -> put(key, value) }
            }
            return "data: $body\n\n"
        }
    }

    // ---- helpers ----

    private fun appendUser(out: MutableList<JsonElement>, message: JsonObject) {
        val content = message["content"]
        if (content is JsonPrimitive) {
            val text = content.contentOrNull.orEmpty()
            if (text.isNotEmpty()) {
                out += obj {
                    put("role", "user")
                    put("content", text)
                }
            }
            return
        }
        val blocks = content as? JsonArray ?: return
        val parts = mutableListOf<JsonElement>()
        for (element in blocks) {
            val block = runCatching { element.jsonObject }.getOrNull() ?: continue
            when (block.str("type")) {
                "text" -> {
                    val text = block.str("text").orEmpty()
                    if (text.isNotEmpty()) {
                        parts += obj {
                            put("type", "text")
                            put("text", text)
                        }
                    }
                }
                "image_url" -> imageBlock(block)?.let { parts += it }
                else -> Unit
            }
        }
        if (parts.isNotEmpty()) {
            out += obj {
                put("role", "user")
                put("content", JsonArray(parts))
            }
        }
    }

    private fun appendAssistant(out: MutableList<JsonElement>, message: JsonObject) {
        val blocks = mutableListOf<JsonElement>()
        val text = contentText(message["content"])
        if (text.isNotEmpty()) {
            blocks += obj {
                put("type", "text")
                put("text", text)
            }
        }
        (message["tool_calls"] as? JsonArray)?.forEach { element ->
            val call = runCatching { element.jsonObject }.getOrNull() ?: return@forEach
            val function = call.obj("function") ?: JsonObject(emptyMap())
            blocks += obj {
                put("type", "tool_use")
                put("id", call.str("id").orEmpty())
                put("name", function.str("name").orEmpty())
                put("input", parseArguments(function.str("arguments")))
            }
        }
        if (blocks.isEmpty()) return
        out += obj {
            put("role", "assistant")
            put("content", JsonArray(blocks))
        }
    }

    private fun appendToolResult(out: MutableList<JsonElement>, message: JsonObject) {
        val text = contentText(message["content"])
        val id = message.str("tool_call_id").orEmpty()
        val block = obj {
            put("type", "tool_result")
            put("tool_use_id", id)
            put("content", text)
        }
        // Anthropic carries tool results as a user turn. Merge into the last
        // user turn when it is already a tool_result holder, so a batch of
        // parallel tool results becomes one turn as Anthropic expects.
        val last = out.lastOrNull()?.let { runCatching { it.jsonObject }.getOrNull() }
        val lastBlocks = last?.get("content") as? JsonArray
        val isToolResultTurn = last?.str("role") == "user" &&
            lastBlocks != null &&
            lastBlocks.isNotEmpty() &&
            lastBlocks.all { runCatching { it.jsonObject.str("type") }.getOrNull() == "tool_result" }
        if (isToolResultTurn && last != null) {
            out[out.lastIndex] = obj {
                put("role", "user")
                put("content", JsonArray(lastBlocks!! + block))
            }
        } else {
            out += obj {
                put("role", "user")
                put("content", buildJsonArray { add(block) })
            }
        }
    }

    private fun imageBlock(block: JsonObject): JsonElement? {
        val image = block.obj("image_url") ?: return null
        val url = image.str("url") ?: return null
        val prefix = "data:"
        if (!url.startsWith(prefix)) {
            return obj {
                put("type", "image")
                put("source", obj { put("type", "url"); put("url", url) })
            }
        }
        val marker = ";base64,"
        val index = url.indexOf(marker)
        if (index < 0) return null
        val mediaType = url.substring(prefix.length, index)
        val data = url.substring(index + marker.length)
        return obj {
            put("type", "image")
            put(
                "source",
                obj {
                    put("type", "base64")
                    put("media_type", mediaType)
                    put("data", data)
                },
            )
        }
    }

    private fun contentText(content: JsonElement?): String {
        if (content is JsonPrimitive) return content.contentOrNull.orEmpty()
        val blocks = content as? JsonArray ?: return ""
        return blocks.mapNotNull { element ->
            val block = runCatching { element.jsonObject }.getOrNull() ?: return@mapNotNull null
            block.str("text")
        }.joinToString("")
    }

    private fun stopSequences(stop: JsonElement?): JsonArray? = when (stop) {
        is JsonArray -> stop
        is JsonPrimitive -> stop.contentOrNull?.takeIf { it.isNotEmpty() }?.let {
            buildJsonArray { add(JsonPrimitive(it)) }
        }
        else -> null
    }

    private fun toolsToAnthropic(tools: JsonElement?): JsonArray? {
        val array = tools as? JsonArray ?: return null
        if (array.isEmpty()) return null
        return buildJsonArray {
            array.forEach { element ->
                val tool = runCatching { element.jsonObject }.getOrNull() ?: return@forEach
                val function = tool.obj("function") ?: tool
                add(
                    obj {
                        put("name", function.str("name").orEmpty())
                        function.str("description")?.let { put("description", it) }
                        put(
                            "input_schema",
                            function["parameters"] ?: obj {
                                put("type", "object")
                                put("properties", JsonObject(emptyMap()))
                            },
                        )
                    },
                )
            }
        }
    }

    private fun toolChoiceToAnthropic(choice: JsonElement?): JsonElement? = when (choice) {
        is JsonPrimitive -> when (choice.contentOrNull) {
            "required" -> obj { put("type", "any") }
            "none" -> obj { put("type", "none") }
            "auto" -> obj { put("type", "auto") }
            else -> null
        }
        is JsonObject -> {
            val name = choice.obj("function")?.str("name") ?: choice.str("name")
            if (name != null) {
                obj {
                    put("type", "tool")
                    put("name", name)
                }
            } else {
                null
            }
        }
        else -> null
    }

    private fun parseArguments(raw: String?): JsonElement {
        if (raw.isNullOrBlank()) return JsonObject(emptyMap())
        return runCatching { Json.parseToJsonElement(raw) }.getOrElse { JsonObject(emptyMap()) }
    }

    private fun finishReason(stopReason: String?): String = when (stopReason) {
        "max_tokens" -> "length"
        "tool_use" -> "tool_calls"
        else -> "stop"
    }
}

// ---- shared JSON helpers ----

private inline fun obj(block: JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject(block)

/**
 * Convenience `put` overloads.
 *
 * kotlinx.serialization removed the `String`/`Number`/`Boolean` convenience
 * overloads of `JsonObjectBuilder.put`, leaving only `put(String, JsonElement)`.
 * Every call site in this file would otherwise have to spell out
 * `JsonPrimitive(...)`, which buries the protocol mapping in noise.
 */
private fun JsonObjectBuilder.put(key: String, value: String?) {
    put(key, value?.let(::JsonPrimitive) ?: JsonNull)
}

private fun JsonObjectBuilder.put(key: String, value: Number?) {
    put(key, value?.let(::JsonPrimitive) ?: JsonNull)
}

private fun JsonObjectBuilder.put(key: String, value: Boolean?) {
    put(key, value?.let(::JsonPrimitive) ?: JsonNull)
}

private fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

/**
 * Reads the reasoning text from an OpenAI-shaped message or delta.
 *
 * The field name is not standardised in practice: OpenRouter-style gateways
 * (including Kilo, which fronts several vendors) send `reasoning`, while
 * DeepSeek-style gateways send `reasoning_content`. A reasoning-only answer is
 * common on small free models — they hit `max_tokens` mid-thought — so missing
 * this field makes the whole answer look empty.
 */
private fun JsonObject.reasoningText(): String? =
    str("reasoning_content")?.takeIf { it.isNotEmpty() }
        ?: str("reasoning")?.takeIf { it.isNotEmpty() }

private fun JsonObject.int(key: String): Int? =
    (this[key] as? JsonPrimitive)?.intOrNull

private fun JsonObject.number(key: String): Double? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()

private fun JsonObject.bool(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()

private fun JsonObject.obj(key: String): JsonObject? =
    (this[key] as? JsonObject)

private fun JsonObject.str(key: String, default: String): String = str(key) ?: default
