package dev.providergo.core.wire

/**
 * A stateful translator applied to one SSE stream, line by line.
 *
 * Declared as an interface rather than a lambda pair so the writer can hold
 * exactly one instance per response and call it in order; the translator's
 * state (which content blocks are open, what the stop reason was) is what makes
 * the translation correct.
 *
 * It lives in `core` so a wire adapter (TRAE, Anthropic) can implement it
 * without the gateway having to know each vendor's SSE grammar.
 */
public interface SseLineTransform {
    /** Consumes one raw SSE line and returns the text to write (may be empty). */
    public fun onLine(line: String): String

    /** Emits the closing events after the last line. */
    public fun finish(): String
}
