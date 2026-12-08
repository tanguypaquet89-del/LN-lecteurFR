package com.nahrahviing.lecteurnovel

import com.nahrahviing.lecteurnovel.data.network.parsers.dynamic.DynamicParserManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DynamicParserSecurityTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun sanitizeParserId_removesDangerousCharactersAndCapsLength() {
        assertEquals("evil_path", DynamicParserManager.sanitizeParserId("../evil/path"))
        assertEquals("novel_france-1", DynamicParserManager.sanitizeParserId("novel_france-1"))

        val fallback = DynamicParserManager.sanitizeParserId("///...")
        assertTrue(fallback.startsWith("parser_"))

        val truncated = DynamicParserManager.sanitizeParserId("a".repeat(120))
        assertEquals(64, truncated.length)
    }

    @Test
    fun resolveSafeParserFile_rejectsPathTraversalAndInvalidIds() {
        val customDir = tempFolder.newFolder("custom_parsers")

        assertNull(DynamicParserManager.resolveSafeParserFile(customDir, ""))
        assertNull(DynamicParserManager.resolveSafeParserFile(customDir, "   "))
        assertNull(DynamicParserManager.resolveSafeParserFile(customDir, "../secret"))
        assertNull(DynamicParserManager.resolveSafeParserFile(customDir, "../../etc/passwd"))
        assertNull(DynamicParserManager.resolveSafeParserFile(customDir, "sub/parser"))
        assertNull(DynamicParserManager.resolveSafeParserFile(customDir, "sub\\parser"))
        assertNull(DynamicParserManager.resolveSafeParserFile(customDir, "bad id with spaces"))
    }

    @Test
    fun resolveSafeParserFile_acceptsValidIdentifierInsideDirectory() {
        val customDir = tempFolder.newFolder("custom_parsers")

        val resolved = DynamicParserManager.resolveSafeParserFile(customDir, "chireads_custom-2")
        assertNotNull(resolved)
        assertEquals(customDir.canonicalFile, resolved!!.parentFile)
        assertEquals("chireads_custom-2.json", resolved.name)
    }
}
