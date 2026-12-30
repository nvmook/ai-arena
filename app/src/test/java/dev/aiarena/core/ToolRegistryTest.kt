package dev.aiarena.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class ToolRegistryTest {
    @Test
    fun calculatorHonorsOperatorPrecedenceAndParentheses() {
        val manifest = ToolManifest(setOf("calculator.evaluate"))
        val result = ToolRegistry.execute(
            "calculator.evaluate",
            JSONObject().put("expression", "(12 + 8) * 3 - 10 / 2"),
            manifest
        )
        assertEquals(55.0, result.toDouble(), 0.000001)
    }

    @Test
    fun calculatorRejectsDivisionByZero() {
        val manifest = ToolManifest(setOf("calculator.evaluate"))
        try {
            ToolRegistry.execute("calculator.evaluate", JSONObject().put("expression", "5 / 0"), manifest)
            fail("Expected division by zero to be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected: unsafe/invalid arithmetic is rejected rather than evaluated.
        }
    }

    @Test
    fun calculatorDoesNotAcceptCodeOrUnknownOperators() {
        val manifest = ToolManifest(setOf("calculator.evaluate"))
        try {
            ToolRegistry.execute("calculator.evaluate", JSONObject().put("expression", "__import__('os')"), manifest)
            fail("Expected non-arithmetic input to be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }

    @Test
    fun dictionaryUsesImportedManifestEntries() {
        val manifest = ToolManifest(setOf("dictionary.lookup"), mapOf("hello" to "привет"))
        assertEquals("привет", ToolRegistry.execute(
            "dictionary.lookup", JSONObject().put("word", "HELLO"), manifest
        ))
    }

    @Test
    fun routerOnlyAcceptsAllowlistedToolIds() {
        val manifest = ToolManifest(setOf("calculator.evaluate"))
        val valid = ToolCallRouter.route(
            "{\"tool\":\"calculator.evaluate\",\"arguments\":{\"expression\":\"19 * 23\"}}",
            manifest
        )
        assertNotNull(valid)
        assertEquals("437.0", valid?.result)
        assertNull(ToolCallRouter.route(
            "{\"tool\":\"system.shell\",\"arguments\":{}}", manifest
        ))
    }
}
