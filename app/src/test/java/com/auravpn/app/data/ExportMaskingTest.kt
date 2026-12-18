package com.auravpn.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** تقنيع التصدير: مضيفون بأي TLD وبريد وIPv6، مع بقاء الوقت والبورت. */
class ExportMaskingTest {

    private fun export(line: String): String =
        ConnectionLogCore.exportText(listOf(line))

    @Test
    fun masksHostnameWithAnyTldIncludingSni() {
        val out = export("SNI used: cdn.hidden-name.eg and node.example.de:443")
        assertFalse(out.contains("hidden-name"))
        assertFalse(out.contains("example.de"))
        assertTrue(out.contains("443"))
    }

    @Test
    fun masksEmailAndUserAtAddress() {
        val out = export("login ahmed@mail.example.org via sshuser@203.0.113.7")
        assertFalse(out.contains("ahmed@"))
        assertFalse(out.contains("mail.example"))
        assertFalse(out.contains("sshuser"))
        assertFalse(out.contains("203.0.113.7"))
    }

    @Test
    fun masksIpv6ButKeepsLogTime() {
        val out = export("12:34:56 [Xray] dial [2001:db8:85a3::8a2e:370:7334]:8443 failed")
        assertFalse(out.contains("2001"))
        assertFalse(out.contains("7334"))
        assertTrue(out.contains("12:34:56"))
        assertTrue(out.contains("8443"))
    }

    @Test
    fun masksSingleLabelHostBeforePort() {
        val out = export("connecting to myserver:1194 stage WAIT")
        assertFalse(out.contains("myserver"))
        assertTrue(out.contains("1194"))
        assertTrue(out.contains("WAIT"))
    }

    @Test
    fun keepsVersionAndStages() {
        val out = export("Hero VPN 1.15.0 STATE: CONNECTED")
        assertTrue(out.contains("1.15.0"))
        assertTrue(out.contains("CONNECTED"))
    }
}
