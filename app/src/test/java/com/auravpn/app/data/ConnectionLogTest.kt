package com.auravpn.app.data

import com.auravpn.app.openvpn.OpenVpnDiagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionLogTest {

    @Test
    fun appendKeepsChronologicalOrderAcrossModesAndCaps() {
        var log = emptyList<ConnectionLogEntry>()
        log = ConnectionLogCore.append(log, ConnectionLogEntry(1_000, "WireGuard", "start"), max = 3)
        log = ConnectionLogCore.append(log, ConnectionLogEntry(2_000, "OpenVPN", "STATE: UDP_CONNECT"), max = 3)
        log = ConnectionLogCore.append(log, ConnectionLogEntry(3_000, "Xray", "connected"), max = 3)
        log = ConnectionLogCore.append(log, ConnectionLogEntry(4_000, "TLS/SSH", "connected"), max = 3)
        assertEquals(listOf("OpenVPN", "Xray", "TLS/SSH"), log.map { it.mode })
    }

    @Test
    fun appendSanitizesSecretsAndDedupesSameSecond() {
        var log = emptyList<ConnectionLogEntry>()
        log = ConnectionLogCore.append(
            log,
            ConnectionLogEntry(1_000, "OpenVPN", "auth password=hunter2 user=ahmed")
        )
        assertFalse(log.single().message.contains("hunter2"))
        val again = ConnectionLogCore.append(
            log,
            ConnectionLogEntry(1_500, "OpenVPN", log.single().message)
        )
        assertEquals(1, again.size)
    }

    @Test
    fun exportMasksAddressesButKeepsDiagnosis() {
        val text = ConnectionLogCore.exportText(
            listOf(
                "12:00:01 [OpenVPN] UDP link remote: [AF_INET]203.0.113.7:1194",
                "12:00:02 [OpenVPN] RESOLVE: Cannot resolve host vpn.example-server.com",
                "12:00:03 [OpenVPN] STATE: UDP_CONNECT password=secret123"
            )
        )
        assertFalse(text.contains("203.0.113.7"))
        assertFalse(text.contains("example-server"))
        assertFalse(text.contains("secret123"))
        assertTrue(text.contains("1194"))
        assertTrue(text.contains("UDP_CONNECT"))
    }

    @Test
    fun udpNoReplyDiagnosisOnlyWhenUdpAndNoReply() {
        assertTrue(OpenVpnDiagnostics.isUdpNoReply("udp", "UDP_CONNECT", false))
        assertTrue(OpenVpnDiagnostics.isUdpNoReply("udp", null, false))
        assertFalse(OpenVpnDiagnostics.isUdpNoReply("tcp", "TCP_CONNECT", false))
        assertFalse(OpenVpnDiagnostics.isUdpNoReply("udp", "AUTH", true))
        assertFalse(OpenVpnDiagnostics.isUdpNoReply("udp", "CONNECTED", true))
    }
}
