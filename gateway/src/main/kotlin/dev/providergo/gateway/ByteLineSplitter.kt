package dev.providergo.gateway

/**
 * Splits a byte stream into UTF-8 lines without corrupting multi-byte
 * characters at read boundaries.
 *
 * Decoding each read independently is wrong: a 3-byte character split across two
 * reads becomes two replacement characters, and the data payload then fails to
 * parse, so the event is silently dropped. A line boundary is always a byte
 * boundary (UTF-8 never encodes a newline inside a multi-byte sequence), so the
 * split happens on raw bytes and only complete lines are decoded.
 */
public class ByteLineSplitter {
    private val pending = java.io.ByteArrayOutputStream()

    /** Adds [length] bytes from [buffer] and returns every completed line. */
    public fun feed(buffer: ByteArray, offset: Int, length: Int): List<String> {
        if (length <= 0) return emptyList()
        pending.write(buffer, offset, length)
        val bytes = pending.toByteArray()
        val lines = mutableListOf<String>()
        var start = 0
        for (index in bytes.indices) {
            if (bytes[index] == NEWLINE) {
                lines += String(bytes, start, index - start, Charsets.UTF_8)
                start = index + 1
            }
        }
        pending.reset()
        if (start < bytes.size) pending.write(bytes, start, bytes.size - start)
        return lines
    }

    /** Returns whatever is left when the stream ended without a newline. */
    public fun remainder(): String? {
        if (pending.size() == 0) return null
        val bytes = pending.toByteArray()
        pending.reset()
        return String(bytes, Charsets.UTF_8)
    }

    private companion object {
        const val NEWLINE = 0x0A.toByte()
    }
}
