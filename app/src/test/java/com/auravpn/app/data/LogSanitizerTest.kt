package com.auravpn.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogSanitizerTest {

    private fun clean(line: String): String = sanitizeLog(listOf(line)).single()

    @Test
    fun masksXrayLinks() {
        val out = clean(
            "connecting vless://123e4567-e89b-12d3-a456-426614174000@example.com:443?security=tls#srv"
        )
        assertEquals("connecting vless://***", out)

        assertEquals("vmess://***", clean("vmess://eyJ2IjoiMiIsInBzIjoieCJ9"))
        assertEquals("trojan://***", clean("trojan://p@ssw0rd@example.com:443"))
        assertEquals("ss://***", clean("ss://YWVzLTI1Ni1nY206cGFzcw@example.com:8388"))
        assertEquals("hysteria2://***", clean("hysteria2://synthetic-pass@example.com:443?obfs-password=x"))
        assertEquals("hy2://***", clean("hy2://synthetic-pass@example.com:443"))
    }

    @Test
    fun masksUuid() {
        val out = clean("uuid=123e4567-e89b-12d3-a456-426614174000 ok")
        assertFalse(out.contains("123e4567"))
        assertTrue(out.contains("***"))
        assertTrue(out.endsWith("ok"))
        // UUID وحده بلا مفتاح
        assertEquals(
            "id *** done",
            clean("id 123E4567-E89B-12D3-A456-426614174000 done")
        )
    }

    @Test
    fun masksPasswordTokenSecretKeyValues() {
        assertEquals("password=***", clean("password=hunter2"))
        assertEquals("password: ***", clean("password: hunter2"))
        assertEquals("token=*** next", clean("token=abc123 next"))
        assertEquals("secret = ***", clean("secret = shhh"))
        assertEquals("api_key=***", clean("api_key=AKIA123456"))
        assertEquals("access_token=***", clean("access_token=xyz"))
        assertEquals(
            """"password": ***""",
            clean(""""password": "hunter2"""")
        )
        assertEquals("username=*** host=example.com", clean("username=ahmed host=example.com"))
    }

    @Test
    fun masksWireGuardKeys() {
        val key = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        assertEquals("PrivateKey = ***", clean("PrivateKey = $key"))
        assertEquals("key *** seen", clean("key $key seen"))
        assertEquals(
            "PresharedKey = ***",
            clean("PresharedKey = BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=")
        )
    }

    @Test
    fun masksBearerAndUrlCredentialsAndJwt() {
        assertEquals("Authorization: Bearer ***", clean("Authorization: Bearer abc.def-123"))
        assertEquals(
            "GET https://***@example.com/path",
            clean("GET https://user:p4ss@example.com/path")
        )
        val jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.signaturepart"
        assertEquals("jwt *** end", clean("jwt $jwt end"))
    }

    @Test
    fun masksPemPrivateKeyBlock() {
        val lines = listOf(
            "loading key",
            "-----BEGIN PRIVATE KEY-----",
            "MIIEvQIBADANBgkqhkiG9w0BAQEFAASC",
            "-----END PRIVATE KEY-----",
            "done"
        )
        val out = sanitizeLog(lines)
        assertEquals(lines.size, out.size)
        assertEquals("loading key", out[0])
        assertFalse(out[2].contains("MIIEvQ"))
        assertEquals("***", out[2])
        assertEquals("done", out[4])
    }

    @Test
    fun keepsDiagnosticContext() {
        val line = "stage=tls handshake ok host=example.com port=443 sni=cdn.example.com mtu=1280"
        assertEquals(line, clean(line))
        assertEquals("auth failed, retrying", clean("auth failed, retrying"))
        assertEquals("token expired", clean("token expired"))
        assertEquals("", clean(""))
        assertEquals(emptyList<String>(), sanitizeLog(emptyList()))
    }

    @Test
    fun preservesLineCountAndOrder() {
        val lines = listOf("a password=x", "b", "c token=y")
        val out = sanitizeLog(lines)
        assertEquals(3, out.size)
        assertEquals("a password=***", out[0])
        assertEquals("b", out[1])
        assertEquals("c token=***", out[2])
    }
    @Test
    fun masksTuicLinks() {
        val out = LogSanitizer.sanitizeLine("tuic://uuid:pass@example.com:443?x=1 end")
        assertEquals("tuic://*** end", out)
    }
}
