package com.auravpn.app.ssh

import org.junit.Assert.assertEquals
import org.junit.Test

class PayloadTest {

    @Test
    fun emptyTemplateStaysEmpty() {
        assertEquals("", PayloadExpander.expand("", "203.0.113.5", 443, "example.com"))
    }

    @Test
    fun expandsPlaceholdersAndEscapes() {
        val template = "GET / HTTP/1.1\\r\\nHost: [sni]\\r\\nX-Target: [host]:[port]\\r\\n\\r\\n"
        assertEquals(
            "GET / HTTP/1.1\r\nHost: example.com\r\nX-Target: 203.0.113.5:443\r\n\r\n",
            PayloadExpander.expand(template, "203.0.113.5", 443, "example.com"),
        )
    }

    @Test
    fun tabAndBackslashEscapes() {
        assertEquals("a\tb\\c", PayloadExpander.expand("a\\tb\\\\c", "h", 22, ""))
    }

    @Test
    fun unknownEscapeAndPlaceholderStayLiteral() {
        assertEquals("a\\xb [unknown]", PayloadExpander.expand("a\\xb [unknown]", "h", 22, "s"))
    }

    @Test
    fun substitutedValuesAreNotReExpanded() {
        // قيمة sni تحتوي placeholder وهروباً: يجب أن تمر حرفياً
        assertEquals(
            "Host: [host]\\r\\n",
            PayloadExpander.expand("Host: [sni]", "real-host", 443, "[host]\\r\\n"),
        )
    }

    @Test
    fun crlfPlaceholdersFromUiHintExpand() {
        // نفس الصيغة التي تقترحها الواجهة في مثال الـ payload
        assertEquals(
            "GET / HTTP/1.1\r\nHost: example.com\r\n\r\n",
            PayloadExpander.expand(
                "GET / HTTP/1.1[crlf]Host: [sni][crlf][crlf]",
                "203.0.113.5", 443, "example.com"
            ),
        )
        assertEquals("a\rb\nc", PayloadExpander.expand("a[cr]b[lf]c", "h", 22, ""))
    }

    @Test
    fun emptySniExpandsToNothing() {
        assertEquals("Host: ", PayloadExpander.expand("Host: [sni]", "h", 443, ""))
    }
}
