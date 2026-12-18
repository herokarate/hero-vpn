package com.auravpn.app.data

import com.auravpn.app.openvpn.OpenVpnChallenge
import com.auravpn.app.openvpn.OpenVpnConfigSanitizer
import com.auravpn.app.openvpn.OpenVpnDiagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * اقتراحات 1.15.0 المنفذة بعد «نفّذ»: تحدي OpenVPN ‏2FA،
 * فشل UDP الصامت السريع، وإزالة تكرار روابط الاشتراك دلالياً.
 * بيانات اصطناعية فقط.
 */
class Suggestions1150Test {

    private val uuid = "11111111-2222-3333-4444-555555555555"

    private fun vless(name: String, extraOrder: Boolean = false): String =
        if (extraOrder) {
            "vless://$uuid@a.example.com:443?type=tcp&sni=a.example.com" +
                "&security=tls&encryption=none#$name"
        } else {
            "vless://$uuid@a.example.com:443?encryption=none&security=tls" +
                "&sni=a.example.com&type=tcp#$name"
        }

    // ---------- OpenVPN 2FA ----------

    @Test
    fun `static challenge parses and builds SCRV1 response`() {
        val parsed = OpenVpnChallenge.parse(
            "Need 'Auth' username/password SC:1,Enter Authenticator Code"
        )
        assertNotNull(parsed)
        assertFalse(parsed!!.dynamic)
        assertTrue(parsed.echo)
        assertEquals("Enter Authenticator Code", parsed.prompt)
        // base64("pass") = cGFzcw== ، base64("123456") = MTIzNDU2
        assertEquals(
            "SCRV1:cGFzcw==:MTIzNDU2",
            OpenVpnChallenge.responsePassword(parsed, "pass", "123456")
        )
    }

    @Test
    fun `static challenge echo off`() {
        val parsed = OpenVpnChallenge.parse(
            "Need 'Auth' username/password SC:0,Token"
        )
        assertNotNull(parsed)
        assertFalse(parsed!!.echo)
    }

    @Test
    fun `dynamic challenge parses and builds CRV1 response`() {
        val parsed = OpenVpnChallenge.parse(
            "Need 'Auth' username/password CRV1:R,E:state42:alice:Enter code: now"
        )
        assertNotNull(parsed)
        assertTrue(parsed!!.dynamic)
        assertTrue(parsed.echo)
        assertEquals("state42", parsed.stateId)
        assertEquals("alice", parsed.username)
        assertEquals("Enter code: now", parsed.prompt)
        assertEquals(
            "CRV1::state42::654321",
            OpenVpnChallenge.responsePassword(parsed, "pass", "654321")
        )
    }

    @Test
    fun `plain auth request is not a challenge`() {
        assertNull(
            OpenVpnChallenge.parse("Need 'Auth' username/password")
        )
    }

    @Test
    fun `base64 encoder matches standard vectors`() {
        assertEquals("", OpenVpnChallenge.base64(""))
        assertEquals("Zg==", OpenVpnChallenge.base64("f"))
        assertEquals("Zm8=", OpenVpnChallenge.base64("fo"))
        assertEquals("Zm9v", OpenVpnChallenge.base64("foo"))
        assertEquals("Zm9vYg==", OpenVpnChallenge.base64("foob"))
    }

    @Test
    fun `static-challenge config needs auth and passes sanitizer`() {
        val config = """
            client
            dev tun
            proto udp
            remote vpn.example.com 1194
            auth-user-pass
            static-challenge "Enter Authenticator Code" 1
            <ca>
            -----BEGIN CERTIFICATE-----
            MIIBszCCAVmgAwIBAgIUQ2VydA==
            -----END CERTIFICATE-----
            </ca>
        """.trimIndent()
        val info = OpenVpnConfigParser.parse(config)
        assertTrue(info.needsUsernamePassword)
        val sanitized = OpenVpnConfigSanitizer.sanitize(config)
        assertTrue(sanitized.needsUsernamePassword)
        assertTrue(sanitized.hasStaticChallenge)
        assertTrue(sanitized.config.contains("static-challenge"))
    }

    // ---------- فشل UDP السريع ----------

    @Test
    fun `udp silent fast-fails at 25s only without server reply`() {
        assertFalse(
            OpenVpnDiagnostics.shouldFastFailUdp(24_999, "udp", "WAIT", false)
        )
        assertTrue(
            OpenVpnDiagnostics.shouldFastFailUdp(25_000, "udp", "WAIT", false)
        )
        assertTrue(
            OpenVpnDiagnostics.shouldFastFailUdp(
                60_000, "udp", "RECONNECTING", false
            )
        )
        // ردّ السيرفر (بطيء شرعي) لا يُقتل
        assertFalse(
            OpenVpnDiagnostics.shouldFastFailUdp(60_000, "udp", "AUTH", true)
        )
        assertFalse(
            OpenVpnDiagnostics.shouldFastFailUdp(
                60_000, "udp", "AUTH_PENDING", true
            )
        )
        // TCP لا يتأثر
        assertFalse(
            OpenVpnDiagnostics.shouldFastFailUdp(60_000, "tcp", "WAIT", false)
        )
    }

    // ---------- إزالة تكرار الاشتراك ----------

    @Test
    fun `subscription parser removes semantic duplicates`() {
        val content = listOf(
            vless("First"),
            vless("Renamed"),
            vless("Reordered", extraOrder = true),
            "vless://$uuid@b.example.com:443?encryption=none&security=tls" +
                "&sni=b.example.com&type=tcp#Other"
        ).joinToString("\n")
        val result = SubscriptionParser.parse(content)
        assertEquals(2, result.links.size)
        assertEquals(2, result.duplicateCount)
        assertEquals("First", result.links[0].link.name)
    }

    @Test
    fun `canonical key ignores name but not credential or host`() {
        val a = XrayLinkParser.parse(vless("A"))
        val b = XrayLinkParser.parse(vless("B", extraOrder = true))
        assertEquals(a.canonicalKey(), b.canonicalKey())
        val otherHost = XrayLinkParser.parse(
            "vless://$uuid@b.example.com:443?encryption=none&security=tls" +
                "&sni=a.example.com&type=tcp#A"
        )
        assertFalse(a.canonicalKey() == otherHost.canonicalKey())
    }

    @Test
    fun `merge keeps id favorite target and sni dns on renamed link`() {
        val old = XrayProfile.fromLink(
            XrayLinkParser.parse(vless("OldName")), vless("OldName")
        ).copy(sniOverride = "keep.example.com", dns = listOf("8.8.8.8"))
        val links = SubscriptionParser.parse(vless("NewName")).links
        val plan = SubscriptionMerge.plan(
            oldSubscriptionProfiles = listOf(old),
            otherProfiles = emptyList(),
            links = links,
            favoriteIds = setOf(old.id)
        )
        assertEquals(1, plan.profiles.size)
        assertEquals(old.id, plan.profiles[0].id)
        assertEquals("keep.example.com", plan.profiles[0].sniOverride)
        assertEquals(listOf("8.8.8.8"), plan.profiles[0].dns)
        assertEquals(0, plan.skippedExistingDuplicates)
    }

    @Test
    fun `merge skips link already existing outside subscription`() {
        val manual = XrayProfile.fromLink(
            XrayLinkParser.parse(vless("Manual")), vless("Manual")
        )
        val links = SubscriptionParser.parse(vless("FromSub")).links
        val plan = SubscriptionMerge.plan(
            oldSubscriptionProfiles = emptyList(),
            otherProfiles = listOf(manual),
            links = links
        )
        assertEquals(0, plan.profiles.size)
        assertEquals(1, plan.skippedExistingDuplicates)
    }

    @Test
    fun `merge prefers favorite among old duplicates`() {
        val first = XrayProfile.fromLink(
            XrayLinkParser.parse(vless("First")), vless("First")
        )
        val favorite = XrayProfile.fromLink(
            XrayLinkParser.parse(vless("Fav")), vless("Fav")
        )
        val links = SubscriptionParser.parse(vless("New")).links
        val plan = SubscriptionMerge.plan(
            oldSubscriptionProfiles = listOf(first, favorite),
            otherProfiles = emptyList(),
            links = links,
            favoriteIds = setOf(favorite.id)
        )
        assertEquals(1, plan.profiles.size)
        assertEquals(favorite.id, plan.profiles[0].id)
    }
}
