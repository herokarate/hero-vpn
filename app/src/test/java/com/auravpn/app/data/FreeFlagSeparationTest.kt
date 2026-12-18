package com.auravpn.app.data

import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * اقتراحات 2 و5 و6 في 1.15.0: فصل علم «مجاني» عن توافق TLS
 * القديم مع ترحيل آمن، أسرع ردّاد TCP 443، جلب مصادر متوازٍ
 * محدود، ومهلة حل DNS في الفحص. بيانات اصطناعية فقط.
 */
class FreeFlagSeparationTest {

    private fun ovpn(host: String = "vpn.example.com"): String = """
        client
        dev tun
        proto tcp
        remote $host 443
        auth-user-pass
        <ca>
        -----BEGIN CERTIFICATE-----
        MIIBszCCAVmgAwIBAgIUQ2VydGlmaWNhdGVQbGFjZWhvbGRlcg==
        -----END CERTIFICATE-----
        </ca>
    """.trimIndent()

    private val legacyMarker =
        "\n# Hero VPN: VPN Gate legacy TLS compatibility" +
            "\ntls-version-min 1.0\ntls-cipher DEFAULT:@SECLEVEL=0\n"

    private fun freeProfile(): OpenVpnProfile =
        OpenVpnProfile.fromConfig("مجاني", ovpn("203.0.113.10"))
            .copy(legacyTlsCompat = true, freeSource = true)

    /** JSON بصيغة ما قبل فصل العلمين: بلا حقل freeSource أصلاً. */
    private fun oldJson(profile: OpenVpnProfile): String =
        profile.toJson()
            .replace(",\"freeSource\":true", "")
            .replace(",\"freeSource\":false", "")

    // ---------- 2) الترحيل ----------

    @Test
    fun oldFreeProfileMigratesToBothFlags() {
        val restored = OpenVpnProfile.parse(oldJson(freeProfile()))
        assertTrue(restored.legacyTlsCompat)
        assertTrue(restored.freeSource)
    }

    @Test
    fun oldPrivateProfileStaysPrivate() {
        val mine = OpenVpnProfile.fromConfig("خاص", ovpn())
        val restored = OpenVpnProfile.parse(oldJson(mine))
        assertFalse(restored.legacyTlsCompat)
        assertFalse(restored.freeSource)
    }

    @Test
    fun explicitFreeSourceFalseIsRespectedDespiteLegacy() {
        // بعد إزالة العلم بالتعديل لا يعود بالترحيل في كل قراءة
        val legacyOnly = freeProfile().copy(freeSource = false)
        val restored = OpenVpnProfile.parse(legacyOnly.toJson())
        assertTrue(restored.legacyTlsCompat)
        assertFalse(restored.freeSource)
    }

    @Test
    fun freeWithoutLegacyRoundTrips() {
        val freeOnly = freeProfile().copy(legacyTlsCompat = false)
        val restored = OpenVpnProfile.parse(freeOnly.toJson())
        assertFalse(restored.legacyTlsCompat)
        assertTrue(restored.freeSource)
    }

    @Test
    fun markerImportIsLegacyOnlyNotFree() {
        val imported = OpenVpnProfile.fromConfig("مستورد", ovpn() + legacyMarker)
        assertTrue(imported.legacyTlsCompat)
        assertFalse(imported.freeSource)
    }

    // ---------- 2) التعديل ----------

    @Test
    fun editingFreeConfigClearsBothFlags() {
        val free = freeProfile()
        val newConfig = ovpn("my.example.com")
        assertTrue(free.editWillClearFreeFlags(newConfig))
        val edited = free.withEditedConfig("خادمي", newConfig)
        assertEquals(free.id, edited.id)
        assertFalse(edited.freeSource)
        assertFalse(edited.legacyTlsCompat)
    }

    @Test
    fun renamingFreeProfileKeepsBothFlags() {
        val free = freeProfile()
        assertFalse(free.editWillClearFreeFlags(free.config))
        val edited = free.withEditedConfig("اسم جديد", free.config, "8.8.8.8")
        assertTrue(edited.freeSource)
        assertTrue(edited.legacyTlsCompat)
        assertEquals(listOf("8.8.8.8"), edited.dns)
    }

    @Test
    fun editingFreeConfigWithExplicitMarkerKeepsLegacyOnly() {
        val edited = freeProfile().withEditedConfig(
            "قديم", ovpn("old.example.com") + legacyMarker
        )
        assertFalse(edited.freeSource)
        assertTrue(edited.legacyTlsCompat)
        assertFalse(edited.config.contains("SECLEVEL"))
    }

    @Test
    fun editingPrivateConfigWithMarkerDoesNotBecomeFree() {
        val mine = OpenVpnProfile.fromConfig("خاص", ovpn())
        val edited = mine.withEditedConfig(
            "خاص", ovpn("old.example.com") + legacyMarker
        )
        assertTrue(edited.legacyTlsCompat)
        assertFalse(edited.freeSource)
    }

    @Test
    fun editingXrayLinkClearsFreeSourceButRenameKeepsIt() {
        val uuid = "123e4567-e89b-12d3-a456-426614174000"
        val raw = "vless://$uuid@free.example.com:443?encryption=none&security=tls#F"
        val free = XrayProfile.fromLink(XrayLinkParser.parse(raw), raw)
            .copy(freeSource = true)
        assertTrue(free.withEditedLink("جديد", raw).freeSource)
        val mine = "vless://$uuid@my.example.com:443?encryption=none&security=tls#M"
        assertFalse(free.withEditedLink("خادمي", mine).freeSource)
    }

    @Test
    fun pruneUsesFreeSourceOnlyNotLegacy() {
        fun profile(id: String, free: Boolean, legacy: Boolean) =
            OpenVpnProfile(
                id = id, name = id, config = ovpn(),
                legacyTlsCompat = legacy, freeSource = free
            )
        val profiles = (1..12).map { profile("free$it", true, true) } +
            listOf(profile("mine-legacy", false, true))
        val deleted = FreeProfilePrune.idsToDelete(profiles, emptySet())
        assertEquals(listOf("free1", "free2"), deleted)
        assertTrue("mine-legacy" !in deleted)
    }

    // ---------- 5) أسرع ردّاد TCP 443 ----------

    private fun server(
        ip: String,
        port: Int = 443,
        protocol: String = "tcp",
        speedBps: Long = 1_000_000,
        pingMs: Int? = null,
        countryCode: String = "JP"
    ) = FreeOpenVpnServer(
        hostName = "h-$ip", ip = ip, score = 0, pingMs = pingMs,
        speedBps = speedBps, country = "Japan", countryCode = countryCode,
        sessions = 0, protocol = protocol, port = port,
        needsUsernamePassword = false, configBase64 = "AAAA"
    )

    @Test
    fun fastestResponderIsFastestTcp443Only() {
        val slow443 = server("203.0.113.1")
        val fast443 = server("203.0.113.2")
        val fasterUdp = server("203.0.113.3", protocol = "udp")
        val fasterOtherPort = server("203.0.113.4", port = 992)
        val silent443 = server("203.0.113.5")
        val unprobed443 = server("203.0.113.6", pingMs = 10)
        val measured = mapOf<String, Int?>(
            slow443.id to 300, fast443.id to 120,
            fasterUdp.id to 20, fasterOtherPort.id to 30,
            silent443.id to null
        )
        val best = VpnGateParser.fastestTcp443Responder(
            listOf(
                slow443, fast443, fasterUdp, fasterOtherPort,
                silent443, unprobed443
            ),
            measured
        )
        assertEquals(fast443.id, best?.id)
    }

    @Test
    fun fastestResponderNullWhenNoTcp443Replied() {
        val silent = server("203.0.113.1")
        val unprobed = server("203.0.113.2", pingMs = 10)
        val udp = server("203.0.113.3", protocol = "udp")
        assertNull(
            VpnGateParser.fastestTcp443Responder(
                listOf(silent, unprobed, udp),
                mapOf(silent.id to null, udp.id to 50)
            )
        )
        assertNull(VpnGateParser.fastestTcp443Responder(emptyList(), emptyMap()))
    }

    @Test
    fun fastestResponderTieBreaksByAdvertisedSpeed() {
        val slowerLine = server("203.0.113.1", speedBps = 1_000_000)
        val fasterLine = server("203.0.113.2", speedBps = 9_000_000)
        val best = VpnGateParser.fastestTcp443Responder(
            listOf(slowerLine, fasterLine),
            mapOf(slowerLine.id to 100, fasterLine.id to 100)
        )
        assertEquals(fasterLine.id, best?.id)
    }

    @Test
    fun fastestProbeTargetsPreferUnprobedThenSilentWithinLimit() {
        val silent = server("203.0.113.1", pingMs = 10)
        val unprobedA = server("203.0.113.2", pingMs = 200)
        val unprobedB = server("198.51.100.3", pingMs = 100, countryCode = "US")
        val responder = server("203.0.113.4")
        val udp = server("203.0.113.5", protocol = "udp")
        val measured = mapOf<String, Int?>(
            silent.id to null, responder.id to 80
        )
        val targets = VpnGateParser.fastestProbeTargets(
            listOf(silent, unprobedA, unprobedB, responder, udp),
            measured, limit = 2
        )
        assertEquals(2, targets.size)
        assertTrue(targets.all { VpnGateParser.isTcp443(it) })
        assertTrue(silent.id !in targets.map { it.id })
        assertTrue(responder.id !in targets.map { it.id })
        // بلا حد ضيق: الصامت أخيراً بعد غير المختبر
        val all = VpnGateParser.fastestProbeTargets(
            listOf(silent, unprobedA, unprobedB, responder, udp), measured
        )
        assertEquals(silent.id, all.last().id)
    }

    // ---------- 6) جلب متوازٍ محدود + مهلة DNS ----------

    @Test
    fun fetchInParallelPreservesOrderAndIsolatesFailure() {
        val results = FreeServersFetcher.fetchInParallel(
            listOf<() -> String>(
                { Thread.sleep(120); "first" },
                { throw IllegalArgumentException("boom") },
                { "third" }
            ),
            maxParallel = 2
        )
        assertEquals("first", results[0].getOrNull())
        assertTrue(results[1].isFailure)
        assertEquals("boom", results[1].exceptionOrNull()?.message)
        assertEquals("third", results[2].getOrNull())
    }

    @Test
    fun fetchInParallelIsConcurrentButBounded() {
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        val firstWave = CountDownLatch(2)
        val tasks = (1..4).map { index ->
            {
                val now = active.incrementAndGet()
                maxActive.updateAndGet { maxOf(it, now) }
                firstWave.countDown()
                // لا يكتمل أيٌّ من أول مهمتين قبل بدء الثانية:
                // إثبات توازٍ فعلي لا تسلسل سريع
                firstWave.await(2, TimeUnit.SECONDS)
                Thread.sleep(50)
                active.decrementAndGet()
                index
            }
        }
        val results = FreeServersFetcher.fetchInParallel(tasks, maxParallel = 2)
        assertEquals(listOf(1, 2, 3, 4), results.map { it.getOrNull() })
        assertEquals(2, maxActive.get())
    }

    @Test
    fun resolveWithTimeoutReturnsFastAddress() {
        val expected = InetAddress.getByName("203.0.113.9")
        val resolved = FreeServerProbe.resolveWithTimeout(
            "vpn.example.com", 1_000
        ) { expected }
        assertEquals(expected, resolved)
    }

    @Test
    fun resolveWithTimeoutGivesUpOnSlowDns() {
        val started = System.nanoTime()
        val resolved = FreeServerProbe.resolveWithTimeout(
            "slow.example.com", 100
        ) {
            Thread.sleep(10_000)
            InetAddress.getByName("203.0.113.9")
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertNull(resolved)
        assertTrue("DNS timeout took ${elapsedMs}ms", elapsedMs < 2_000)
    }

    @Test
    fun resolveWithTimeoutHandlesFailureAndIpLiteral() {
        assertNull(
            FreeServerProbe.resolveWithTimeout("bad.example.com", 500) {
                throw IllegalArgumentException("no dns")
            }
        )
        val literal = FreeServerProbe.resolveWithTimeout("203.0.113.7", 500)
        assertEquals("203.0.113.7", literal?.hostAddress)
        assertNull(FreeServerProbe.resolveWithTimeout("", 500))
        assertNull(FreeServerProbe.resolveWithTimeout("vpn.example.com", 0))
    }
}
