package dev.providergo.core.freemodel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The ZCode identity block.
 *
 * The upstream check is content-based, so the text and its structure are the
 * contract. The recorded expectation is the official `cliPrefix + stable` size
 * of 2900 characters (measured from the 3.x bundle); a drifting size means the
 * extracted text was altered, which would silently reintroduce `code 3012`.
 */
class ZcodeIdentityTest {
    @Test
    fun `the cli prefix is the 42-character official opener`() {
        assertEquals("You are ZCode, an interactive coding agent", ZcodeIdentity.CLI_PREFIX)
        assertEquals(42, ZcodeIdentity.CLI_PREFIX.length)
    }

    @Test
    fun `the stable sections keep the official size`() {
        val stable = ZcodeIdentity.STABLE
        // Three sections, joined by a blank line: the official stable block.
        assertEquals(3, ZcodeIdentity.STABLE_SECTIONS.size)
        assertTrue(
            stable.length in 2850..2870,
            "stable block drifted: ${stable.length} chars",
        )
    }

    @Test
    fun `the identity block is the documented size`() {
        val total = ZcodeIdentity.CLI_PREFIX.length + 2 + ZcodeIdentity.STABLE.length
        assertTrue(total in 2890..2910, "official identity is ~2900 chars, was $total")
    }

    @Test
    fun `blocks put identity first and the caller prompt last`() {
        val blocks = ZcodeIdentity.systemBlocks("caller prompt", "GLM-5.3")
        assertEquals(4, blocks.size)
        assertEquals(ZcodeIdentity.CLI_PREFIX, blocks[0])
        assertEquals(ZcodeIdentity.STABLE, blocks[1])
        assertTrue(blocks[2].startsWith("# Environment"))
        assertTrue(blocks[2].contains("zcode/GLM-5.3"))
        assertEquals("caller prompt", blocks[3])
    }

    @Test
    fun `a blank caller prompt adds no trailing block`() {
        assertEquals(3, ZcodeIdentity.systemBlocks(null, "GLM-5.3").size)
        assertEquals(3, ZcodeIdentity.systemBlocks("   ", "GLM-5.3").size)
    }

    @Test
    fun `the environment section names the real platform and shell`() {
        val section = ZcodeIdentity.environmentSection("GLM-5.3")
        assertTrue(section.contains(" - Platform: "))
        assertTrue(section.contains(" - Shell: "))
        assertTrue(section.contains(" - Primary working directory: "))
    }
}
