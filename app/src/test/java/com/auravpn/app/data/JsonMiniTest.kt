package com.auravpn.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class JsonMiniTest {

    @Test
    fun parsesAllValueKinds() {
        val value = JsonMini.parse(
            """{"s":"نص","n":42,"neg":-7,"d":1.5e2,"t":true,"f":false,"z":null,"a":[1,"x"]}"""
        ) as Map<*, *>
        assertEquals("نص", value["s"])
        assertEquals(42L, value["n"])
        assertEquals(-7L, value["neg"])
        assertEquals(150.0, value["d"])
        assertEquals(true, value["t"])
        assertEquals(false, value["f"])
        assertNull(value["z"])
        assertEquals(listOf(1L, "x"), value["a"])
    }

    @Test
    fun parsesEscapesAndUnicode() {
        assertEquals("a\nb\t\"c\\d/e", JsonMini.parse("\"a\\nb\\t\\\"c\\\\d\\/e\""))
        assertEquals("Aé", JsonMini.parse("\"\\u0041\\u00e9\""))
        // زوج بديل: 😀 U+1F600
        assertEquals("\uD83D\uDE00", JsonMini.parse("\"\\ud83d\\ude00\""))
    }

    @Test
    fun stringifyRoundTrip() {
        val original = linkedMapOf<String, Any?>(
            "name" to "سيرفر \"أ\"",
            "port" to 443,
            "enabled" to true,
            "dns" to listOf("1.1.1.1", "9.9.9.9"),
            "nested" to linkedMapOf("host" to "127.0.0.1", "port" to 7300),
            "nothing" to null,
        )
        val parsed = JsonMini.parse(JsonMini.stringify(original)) as Map<*, *>
        assertEquals("سيرفر \"أ\"", parsed["name"])
        assertEquals(443L, parsed["port"])
        assertEquals(true, parsed["enabled"])
        assertEquals(listOf("1.1.1.1", "9.9.9.9"), parsed["dns"])
        assertEquals(7300L, (parsed["nested"] as Map<*, *>)["port"])
        assertNull(parsed["nothing"])
    }

    @Test
    fun rejectsMalformed() {
        val bad = listOf(
            "",
            "{",
            """{"a":1} trailing""",
            """{"a":1,"a":2}""", // مفتاح مكرر
            """{"a":01}""",
            "[1,]",
            "\"unterminated",
            "\"bad\\xescape\"",
            "\"\\ud83d lone surrogate\"",
            "tru",
            "{'a':1}",
        )
        for (input in bad) {
            try {
                JsonMini.parse(input)
                fail("كان متوقعاً رفض: $input")
            } catch (expected: IllegalArgumentException) {
                // متوقع
            }
        }
    }
}
