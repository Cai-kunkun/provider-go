package dev.providergo.gateway

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Byte-level SSE line splitting.
 *
 * The gateway used to decode each read independently, so a multi-byte character
 * split across a read boundary became two replacement characters and its event
 * was dropped. These tests feed the splitter exactly the boundary that used to
 * break it.
 */
class ByteLineSplitterTest {
    @Test
    fun `a multi-byte character split across reads survives`() {
        val text = "data: 你好\n\n"
        val bytes = text.toByteArray(Charsets.UTF_8)
        // 你 is 3 bytes; split after its first byte.
        val split = "data: ".toByteArray(Charsets.UTF_8).size + 1
        val splitter = ByteLineSplitter()
        val first = splitter.feed(bytes, 0, split)
        val second = splitter.feed(bytes, split, bytes.size - split)
        val lines = first + second
        assertEquals(listOf("data: 你好", ""), lines)
    }

    @Test
    fun `a character split across three reads survives`() {
        val text = "data: 謝謝你\n\n"
        val bytes = text.toByteArray(Charsets.UTF_8)
        val splitter = ByteLineSplitter()
        val out = mutableListOf<String>()
        // One byte at a time is the worst case for naive decoding.
        for (index in bytes.indices) {
            out += splitter.feed(bytes, index, 1)
        }
        assertEquals(listOf("data: 謝謝你", ""), out)
    }

    @Test
    fun `a trailing line without a newline is returned as the remainder`() {
        val bytes = "data: tail".toByteArray(Charsets.UTF_8)
        val splitter = ByteLineSplitter()
        assertTrue(splitter.feed(bytes, 0, bytes.size).isEmpty())
        assertEquals("data: tail", splitter.remainder())
        assertNull(splitter.remainder())
    }

    @Test
    fun `crlf lines keep the carriage return attached for trim to handle`() {
        val bytes = "event: output\r\ndata: 值\r\n\r\n".toByteArray(Charsets.UTF_8)
        val splitter = ByteLineSplitter()
        val lines = splitter.feed(bytes, 0, bytes.size)
        // The splitter does not interpret carriage returns; consumers trim.
        assertEquals(listOf("event: output\r", "data: 值\r", "\r"), lines)
    }
}
