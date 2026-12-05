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
 * TRAE's SOLO wire format.
 *
 * TRAE does not speak OpenAI Chat Completions. It takes a SOLO body (`function`
 * channel, `config_name`, message content as block arrays) and answers a
 * **custom SSE** whose events are `output` / `token_usage` / `done` / `error`.
 * Neither direction can be relayed; both are translated here.
 *
 * The translation is deliberately conservative: it reproduces what the vendor's
 * own client sends rather than "improving" the payload, because the upstream
 * validates field shapes (`parameters` must be a JSON **string**, tool calls use
 * `function_call` rather than `function`) and answers in-band errors otherwise.
 */
public object TraeWire {

    /** Default SOLO channel when the account's catalog gives no better answer. */
    public const val DEFAULT_FUNCTION: String = "solo_work_lite"

    /**
     * Rewrites an OpenAI chat body into a SOLO body.
     *
     * @param function the SOLO channel to route on. A model is only callable in
     *   a channel that lists it, so this must come from the catalog rather than
     *   being fixed for every model.
     */
    public fun requestToSolo(body: JsonObject, function: String): JsonObject {
        val out = LinkedHashMap<String, JsonElement>(body)
        // SOLO always streams; a non-stream client is served by accumulating.
        out["stream"] = JsonPrimitive(true)
        out["function"] = JsonPrimitive(function.ifBlank { DEFAULT_FUNCTION })

        (body["messages"] as? JsonArray)?.let { messages ->
            out["messages"] = JsonArray(messages.map { element ->
                runCatching { transformMessage(element.jsonObject) }.getOrElse { element }
            })
        }

        // `config_name` and `model` both carry the base model id; a `__dev`
        // suffix marks a variant and is not part of the callable name.
        val model = body.str("model").orEmpty()
        val base = model.substringBefore("__").ifBlank { model }
        out["config_name"] = JsonPrimitive(base)
        out["model"] = JsonPrimitive(base)

        normalizeToolChoice(out)
        normalizeTools(out)
        return JsonObject(out)
    }

    private fun transformMessage(message: JsonObject): JsonObject {
        val out = LinkedHashMap<String, JsonElement>(message)
        if (message.str("role") == "assistant") {
            (message["tool_calls"] as? JsonArray)?.let { calls ->
                val kept = calls.mapNotNull { element ->
                    val call = LinkedHashMap<String, JsonElement>(element.jsonObject)
                    // SOLO names the nested object `function_call`.
                    (call["function"] as? JsonObject)?.let { function ->
                        call["function_call"] = function
                        call.remove("function")
                    }
                    val name = (call["function_call"] as? JsonObject)?.str("name").orEmpty()
                    // A tool call without a name is unusable downstream, and the
                    // upstream rejects the whole request for it.
                    if (name.isBlank()) null else JsonObject(call)
                }
                if (kept.isNotEmpty()) out["tool_calls"] = JsonArray(kept) else out.remove("tool_calls")
            }
        }
        // SOLO message content is a block array, never a bare string.
        (out["content"] as? JsonPrimitive)?.contentOrNull?.let { text ->
            out["content"] = buildJsonArray {
                add(
                    buildJsonObject {
                        put("type", JsonPrimitive("text"))
                        put("text", JsonPrimitive(text))
                    },
                )
            }
        }
        return JsonObject(out)
    }

    /**
     * A named tool choice becomes the bare function name, which is what SOLO
     * expects; `none` also drops the tool table entirely.
     */
    private fun normalizeToolChoice(body: MutableMap<String, JsonElement>) {
        when (val choice = body["tool_choice"]) {
            null -> return
            is JsonPrimitive -> {
                if (choice.contentOrNull?.trim()?.lowercase() == "none") {
                    body.remove("tool_choice")
                    body.remove("tools")
                    body.remove("functions")
                }
            }
            is JsonObject -> when (choice.str("type")?.trim()?.lowercase()) {
                "none" -> {
                    body.remove("tool_choice")
                    body.remove("tools")
                    body.remove("functions")
                }
                "auto", "required" -> body["tool_choice"] = JsonPrimitive(choice.str("type")!!.lowercase())
                "function" -> {
                    val name = (choice["function"] as? JsonObject)?.str("name")
                        ?: choice.str("name")
                    body["tool_choice"] = JsonPrimitive(name?.trim()?.takeIf { it.isNotEmpty() } ?: "auto")
                }
                else -> body.remove("tool_choice")
            }
            else -> body.remove("tool_choice")
        }
    }

    /** SOLO wants `tools[].function.parameters` as a JSON **string**. */
    private fun normalizeTools(body: MutableMap<String, JsonElement>) {
        val tools = body["tools"] as? JsonArray ?: return
        val normalized = tools.mapNotNull { element ->
            val tool = LinkedHashMap<String, JsonElement>(element.jsonObject)
            val function = (tool["function"] as? JsonObject)?.let {
                LinkedHashMap<String, JsonElement>(it)
            } ?: return@mapNotNull null
            (function["parameters"] as? JsonObject)?.let { parameters ->
                function["parameters"] = JsonPrimitive(parameters.toString())
            }
            tool["function"] = JsonObject(function)
            JsonObject(tool)
        }
        if (normalized.isEmpty()) body.remove("tools") else body["tools"] = JsonArray(normalized)
    }

    /**
     * Translates the SOLO SSE stream into OpenAI chat chunks.
     *
     * `event:` and `data:` lines accumulate until a blank line, because SOLO's
     * `data:` payload can span several lines.
     */
    public class StreamTranslator(private val model: String) : SseLineTransform {
        private var event: String? = null
        private val data = StringBuilder()
        private var started = false
        private var stopped = false
        private var finishReason: String = "stop"
        private var outputTokens = 0

        override fun onLine(line: String): String {
            if (stopped) return ""
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return flushFrame()
            when {
                trimmed.startsWith("event:") -> event = trimmed.removePrefix("event:").trim()
                trimmed.startsWith("data:") -> data.append(trimmed.removePrefix("data:"))
            }
            return ""
        }

        override fun finish(): String {
            if (stopped) return ""
            val out = StringBuilder(flushFrame())
            out.append(finishChunk(finishReason))
            out.append("data: [DONE]\n\n")
            stopped = true
            return out.toString()
        }

        private fun flushFrame(): String {
            val name = event ?: return ""
            val payload = data.toString()
            event = null
            data.setLength(0)
            if (payload.isEmpty()) return ""
            val root = runCatching { Json.parseToJsonElement(payload).jsonObject }.getOrNull() ?: return ""
            val out = StringBuilder()
            if (!started) {
                out.append(roleChunk())
                started = true
            }
            when (name) {
                "output" -> {
                    root.str("response")?.takeIf { it.isNotEmpty() }?.let { text ->
                        out.append(deltaChunk(obj { put("content", text) }))
                    }
                    root.str("reasoning_content")?.takeIf { it.isNotEmpty() }?.let { thinking ->
                        out.append(deltaChunk(obj { put("reasoning_content", thinking) }))
                    }
                    (root["tool_calls"] as? JsonArray)?.forEach { element ->
                        val call = runCatching { element.jsonObject }.getOrNull() ?: return@forEach
                        val index = call.int("index") ?: 0
                        val function = (call["function"] as? JsonObject) ?: (call["function_call"] as? JsonObject)
                        val fragment = function?.str("arguments").orEmpty()
                        out.append(
                            deltaChunk(
                                obj {
                                    put(
                                        "tool_calls",
                                        buildJsonArray {
                                            add(
                                                obj {
                                                    put("index", index)
                                                    call.str("id")?.let { put("id", it) }
                                                    put("type", "function")
                                                    put(
                                                        "function",
                                                        obj {
                                                            function?.str("name")?.let { put("name", it) }
                                                            put("arguments", fragment)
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
                "token_usage" -> {
                    root.int("completion_tokens")?.let { outputTokens = it }
                    root.int("prompt_tokens")?.let { prompt ->
                        out.append(
                            chunk(
                                obj {
                                    put("choices", JsonArray(emptyList()))
                                    put(
                                        "usage",
                                        obj {
                                            put("prompt_tokens", prompt)
                                            put("completion_tokens", outputTokens)
                                            put("total_tokens", prompt + outputTokens)
                                        },
                                    )
                                },
                            ),
                        )
                    }
                }
                "done" -> {
                    root.str("finish_reason")?.let { reason ->
                        finishReason = when (reason) {
                            "tool_calls", "length" -> reason
                            else -> "stop"
                        }
                    }
                }
                "error" -> {
                    // An in-band error must not look like a clean stop; the
                    // client would show an empty answer with no explanation.
                    val code = root.int("code")
                    val message = root.str("message") ?: "TRAE stream error"
                    out.append(errorChunk(code, message))
                    stopped = true
                }
            }
            return out.toString()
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
                        add(obj { put("index", 0); put("delta", JsonObject(emptyMap())); put("finish_reason", reason) })
                    },
                )
            },
        )

        private fun errorChunk(code: Int?, message: String): String = chunk(
            obj {
                put(
                    "error",
                    obj {
                        put("message", message)
                        code?.let { put("code", it) }
                    },
                )
            },
        )

        private fun chunk(fields: JsonObject): String = "data: ${chunkOf(fields)}\n\n"

        private fun chunkOf(fields: JsonObject): JsonObject = buildJsonObject {
            put("id", "chatcmpl_${System.nanoTime()}")
            put("object", "chat.completion.chunk")
            put("created", System.currentTimeMillis() / 1000)
            put("model", model)
            fields.forEach { (key, value) -> put(key, value) }
        }
    }

    /**
     * Returns the first in-band error in a SOLO stream, if any.
     *
     * SOLO reports quota and model errors as `event: error` inside an otherwise
     * successful HTTP 200, so a caller that only checks the status would report
     * an empty answer instead of the failure.
     *
     * @return the vendor code (when present) and message, or `null`.
     */
    public fun firstError(sseBody: String): Pair<Int?, String>? {
        var event: String? = null
        sseBody.lineSequence().forEach { line ->
            val trimmed = line.trim()
            when {
                trimmed.startsWith("event:") -> event = trimmed.removePrefix("event:").trim()
                trimmed.startsWith("data:") && event == "error" -> {
                    val root = runCatching {
                        Json.parseToJsonElement(trimmed.removePrefix("data:").trim()).jsonObject
                    }.getOrNull() ?: return@forEach
                    return root.int("code") to (root.str("message") ?: "TRAE stream error")
                }
            }
        }
        return null
    }

    /**
     * Folds a whole SOLO SSE body into one OpenAI chat completion.
     *
     * Used when the client asked for a non-streaming answer: SOLO has no
     * non-streaming mode, so the stream is consumed and reassembled rather than
     * returning SSE to a client that did not ask for it.
     */
    public fun accumulate(sseBody: String, model: String): JsonObject {
        val text = StringBuilder()
        val reasoning = StringBuilder()
        val toolCalls = LinkedHashMap<Int, JsonObject>()
        var promptTokens = 0
        var outputTokens = 0
        var finishReason = "stop"

        val translator = StreamTranslator(model)
        val emitted = StringBuilder()
        sseBody.lineSequence().forEach { emitted.append(translator.onLine(it)) }
        emitted.append(translator.finish())

        emitted.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (!trimmed.startsWith("data:")) return@forEach
            val payload = trimmed.removePrefix("data:").trim()
            if (payload.isEmpty() || payload == "[DONE]") return@forEach
            val chunk = runCatching { Json.parseToJsonElement(payload).jsonObject }.getOrNull()
                ?: return@forEach
            (chunk["choices"] as? JsonArray)?.firstOrNull()?.let { element ->
                val choice = runCatching { element.jsonObject }.getOrNull() ?: return@let
                val delta = choice["delta"] as? JsonObject
                delta?.str("content")?.let { text.append(it) }
                delta?.str("reasoning_content")?.let { reasoning.append(it) }
                (delta?.get("tool_calls") as? JsonArray)?.forEach { callElement ->
                    val call = runCatching { callElement.jsonObject }.getOrNull() ?: return@forEach
                    val index = call.int("index") ?: 0
                    val previous = toolCalls[index]
                    val function = call["function"] as? JsonObject
                    val name = function?.str("name") ?: previous?.get("function")?.let { (it as? JsonObject)?.str("name") }
                    val arguments = buildString {
                        previous?.get("function")?.let { (it as? JsonObject)?.str("arguments")?.let(::append) }
                        append(function?.str("arguments").orEmpty())
                    }
                    toolCalls[index] = buildJsonObject {
                        put("id", call.str("id") ?: previous?.str("id") ?: "call_$index")
                        put("type", "function")
                        put(
                            "function",
                            obj {
                                name?.let { put("name", it) }
                                put("arguments", arguments)
                            },
                        )
                    }
                }
                choice.str("finish_reason")?.let { finishReason = it }
            }
            chunk.obj("usage")?.let { usage ->
                usage.int("prompt_tokens")?.let { promptTokens = it }
                usage.int("completion_tokens")?.let { outputTokens = it }
            }
        }

        val message = buildJsonObject {
            put("role", "assistant")
            put("content", if (text.isEmpty()) JsonNull else JsonPrimitive(text.toString()))
            if (reasoning.isNotEmpty()) put("reasoning_content", reasoning.toString())
            if (toolCalls.isNotEmpty()) put("tool_calls", JsonArray(toolCalls.values.toList()))
        }
        return buildJsonObject {
            put("id", "chatcmpl_${System.nanoTime()}")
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
                            put("finish_reason", finishReason)
                        },
                    )
                },
            )
            put(
                "usage",
                obj {
                    put("prompt_tokens", promptTokens)
                    put("completion_tokens", outputTokens)
                    put("total_tokens", promptTokens + outputTokens)
                },
            )
        }
    }
}

// ---- JSON helpers ----

private inline fun obj(block: JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject(block)

private fun JsonObjectBuilder.put(key: String, value: String?) {
    put(key, value?.let(::JsonPrimitive) ?: JsonNull)
}

private fun JsonObjectBuilder.put(key: String, value: Number?) {
    put(key, value?.let(::JsonPrimitive) ?: JsonNull)
}

private fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
