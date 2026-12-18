package com.auravpn.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SshProfileTest {

    /** بروفايل كما يولّده سكربت السيرفر (قيم وهمية للاختبار فقط). */
    private fun serverProfileJson(type: String): String = """
        {
          "type": "$type",
          "version": 1,
          "name": "سيرفري",
          "host": "203.0.113.5",
          "sshPort": 22,
          "tlsPort": 443,
          "sni": "example.com",
          "payload": "",
          "username": "hero",
          "password": "test-password",
          "privateKey": "-----BEGIN OPENSSH PRIVATE KEY-----\nZmFrZQ==\n-----END OPENSSH PRIVATE KEY-----\n",
          "hostKeyFingerprint": "SHA256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
          "tlsCertFingerprintSha256": "AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99",
          "udpgw": { "host": "127.0.0.1", "port": 7300 },
          "dns": ["1.1.1.1", "9.9.9.9"]
        }
    """.trimIndent()

    @Test
    fun parseServerProfileHeroType() {
        val profile = SshProfile.parse(serverProfileJson("hero-ssh-tls"))
        assertEquals("203.0.113.5", profile.host)
        assertEquals(22, profile.sshPort)
        assertTrue(profile.tlsEnabled) // لا حقل tlsEnabled لكن tlsPort موجود
        assertEquals(443, profile.tlsPort)
        assertEquals("example.com", profile.sni)
        assertEquals("hero", profile.username)
        assertEquals("127.0.0.1", profile.udpgwHost)
        assertEquals(7300, profile.udpgwPort)
        assertEquals(listOf("1.1.1.1", "9.9.9.9"), profile.dns)
        assertTrue(profile.id.isNotBlank())
    }

    @Test
    fun parseServerProfileAuraType() {
        val profile = SshProfile.parse(serverProfileJson("aura-ssh-tls"))
        assertEquals("203.0.113.5", profile.host)
        assertTrue(profile.tlsEnabled)
    }

    @Test
    fun parseWithoutTypeAndWithoutTlsFieldsDisablesTls() {
        val json = """{"host":"198.51.100.7","username":"u","password":"p"}"""
        val profile = SshProfile.parse(json)
        assertFalse(profile.tlsEnabled)
        assertEquals(22, profile.sshPort)
        assertEquals("198.51.100.7", profile.name) // الاسم الافتراضي هو المضيف
    }

    @Test
    fun tlsEnabledInferenceFromFingerprintOnly() {
        val json = """{"host":"h","username":"u","password":"p",
            "tlsCertFingerprintSha256":"${"ab".repeat(32)}"}"""
        assertTrue(SshProfile.parse(json).tlsEnabled)
    }

    @Test
    fun explicitTlsEnabledWinsOverInference() {
        val json = """{"host":"h","username":"u","password":"p",
            "tlsEnabled":false,"tlsPort":443}"""
        assertFalse(SshProfile.parse(json).tlsEnabled)
    }

    @Test
    fun flatUdpgwFields() {
        val json = """{"host":"h","username":"u","password":"p",
            "udpgwHost":"127.0.0.2","udpgwPort":7301}"""
        val profile = SshProfile.parse(json)
        assertEquals("127.0.0.2", profile.udpgwHost)
        assertEquals(7301, profile.udpgwPort)
    }

    @Test
    fun rejectsWrongType() {
        val json = """{"type":"aura-wireguard","host":"h","username":"u","password":"p"}"""
        expectIllegalArgument { SshProfile.parse(json) }
    }

    @Test
    fun rejectsMissingSecret() {
        val json = """{"host":"h","username":"u"}"""
        val e = expectIllegalArgument { SshProfile.parse(json) }
        assertTrue(e.message!!.contains("password"))
    }

    @Test
    fun rejectsBadPortAndBadFingerprintWithoutEchoingInput() {
        val secret = "do-not-echo-me"
        val badPort = """{"host":"h","username":"u","password":"$secret","sshPort":70000}"""
        val e1 = expectIllegalArgument { SshProfile.parse(badPort) }
        assertFalse(e1.message!!.contains(secret))

        val badFp = """{"host":"h","username":"u","password":"$secret",
            "hostKeyFingerprint":"not-a-fingerprint"}"""
        val e2 = expectIllegalArgument { SshProfile.parse(badFp) }
        assertFalse(e2.message!!.contains(secret))
        assertFalse(e2.message!!.contains("not-a-fingerprint"))
    }

    @Test
    fun roundTripPreservesIdAndAllFields() {
        val original = SshProfile(
            id = "fixed-test-id",
            name = "اختبار",
            host = "203.0.113.9",
            sshPort = 2222,
            tlsEnabled = true,
            tlsPort = 8443,
            sni = "example.org",
            payload = "GET / HTTP/1.1\r\nHost: [sni]\r\n\r\n",
            username = "hero",
            password = "test-password",
            privateKey = "-----BEGIN OPENSSH PRIVATE KEY-----\nZmFrZQ==\n-----END OPENSSH PRIVATE KEY-----\n",
            keyPassphrase = "test-passphrase",
            hostKeyFingerprint = "SHA256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
            tlsCertFingerprintSha256 = "ab".repeat(32),
            udpgwHost = "127.0.0.1",
            udpgwPort = 7300,
            dns = listOf("1.1.1.1"),
        )
        val json = original.toJson()
        assertTrue(json.contains("\"type\":\"hero-ssh-tls\""))
        assertTrue(json.contains("\"id\":\"fixed-test-id\""))
        val restored = SshProfile.parse(json)
        assertEquals(original, restored)
    }

    @Test
    fun parseUsesIdFromJsonOverPassedId() {
        val json = """{"id":"json-id","host":"h","username":"u","password":"p"}"""
        assertEquals("json-id", SshProfile.parse(json, id = "passed-id").id)
    }

    @Test
    fun parseGeneratesIdWhenAbsent() {
        val json = """{"host":"h","username":"u","password":"p"}"""
        val a = SshProfile.parse(json)
        val b = SshProfile.parse(json)
        assertTrue(a.id.isNotBlank())
        assertTrue(a.id != b.id)
        assertEquals("passed", SshProfile.parse(json, id = "passed").id)
    }

    private fun expectIllegalArgument(block: () -> Unit): IllegalArgumentException {
        try {
            block()
        } catch (e: IllegalArgumentException) {
            return e
        }
        fail("كان متوقعاً IllegalArgumentException")
        throw AssertionError("unreachable")
    }
}
