package com.auravpn.app.data

import com.auravpn.app.openvpn.OpenVpnDiagnostics
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.ServerSocket
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ضمانات عدم تكرار مشكلة أحمد (2026-12-17): خوادم OpenVPN
 * مجانية فتحت TCP وعلّقت في WAIT بلا رد فألغاها يدوياً كل
 * مرة. هذه الاختبارات تحاكي الخادم الصامت والردّاد فعلياً
 * على loopback، وتثبت: الفحص يستبعد/يعلّم الصامت، والمهلة
 * تنهي التعليق، والسلسلة تنتقل للتالي بحد محاولات.
 */
class FreeOpenVpnChainTest {

    private fun server(
        ip: String,
        port: Int = 443,
        proto: String = "tcp",
        country: String = "Japan",
        sessions: Int = 1,
        score: Long = 1000
    ): FreeOpenVpnServer {
        val config = """
            client
            dev tun
            proto $proto
            remote $ip $port
            auth-user-pass
            <ca>
            -----BEGIN CERTIFICATE-----
            MIIBszCCAVmgAwIBAgIUQ2VydGlmaWNhdGVQbGFjZWhvbGRlcg==
            -----END CERTIFICATE-----
            </ca>
        """.trimIndent()
        return FreeOpenVpnServer(
            hostName = "public-vpn-$ip",
            ip = ip,
            score = score,
            pingMs = 50,
            speedBps = 100_000_000,
            country = country,
            countryCode = "JP",
            sessions = sessions,
            protocol = proto,
            port = port,
            needsUsernamePassword = true,
            configBase64 = Base64.getEncoder()
                .encodeToString(config.toByteArray(Charsets.UTF_8))
        )
    }

    // ---------- فحص OpenVPN الفعلي ----------

    @Test
    fun hardResetPacketAndReplyValidation() {
        val packet = FreeServerProbe.hardResetPacket(ByteArray(8) { it.toByte() })
        assertEquals(14, packet.size)
        assertEquals(7, (packet[0].toInt() and 0xFF) ushr 3)
        // رد خادم hard-reset v2 (opcode 8) صالح
        val reply = ByteArray(14)
        reply[0] = (8 shl 3).toByte()
        assertTrue(FreeServerProbe.isServerReply(reply, reply.size))
        // حزمة عميل أو قصيرة ليست رد خادم
        assertTrue(!FreeServerProbe.isServerReply(packet, packet.size))
        assertTrue(!FreeServerProbe.isServerReply(reply, 5))
        assertTrue(!FreeServerProbe.isServerReply(ByteArray(14), 14))
    }

    @Test
    fun tcpServerThatAcceptsButStaysSilentIsMarkedUnresponsive() {
        // محاكاة سيناريو أحمد بالضبط: TCP يفتح ولا يرد أبداً
        ServerSocket(0).use { listener ->
            val thread = Thread {
                runCatching {
                    listener.accept().use { socket ->
                        Thread.sleep(2_000)
                    }
                }
            }.apply { isDaemon = true; start() }
            val started = System.currentTimeMillis()
            val result = FreeServerProbe.openVpnPingMs(
                "127.0.0.1", listener.localPort, "tcp", timeoutMs = 700
            )
            val elapsed = System.currentTimeMillis() - started
            assertNull("الصامت يجب أن يُعلَّم لا يرد", result)
            assertTrue("الفحص لا يعلّق: $elapsed", elapsed < 1_800)
            thread.interrupt()
        }
    }

    @Test
    fun tcpServerThatRepliesOpenVpnIsResponsive() {
        ServerSocket(0).use { listener ->
            val thread = Thread {
                runCatching {
                    listener.accept().use { socket ->
                        val input = socket.getInputStream()
                        val header = ByteArray(2)
                        var read = 0
                        while (read < 2) {
                            val n = input.read(header, read, 2 - read)
                            if (n < 0) return@use
                            read += n
                        }
                        val length = ((header[0].toInt() and 0xFF) shl 8) or
                            (header[1].toInt() and 0xFF)
                        val packet = ByteArray(length)
                        read = 0
                        while (read < length) {
                            val n = input.read(packet, read, length - read)
                            if (n < 0) return@use
                            read += n
                        }
                        val reply = ByteArray(14)
                        reply[0] = (8 shl 3).toByte()
                        val out = socket.getOutputStream()
                        out.write(byteArrayOf(0, reply.size.toByte()))
                        out.write(reply)
                        out.flush()
                    }
                }
            }.apply { isDaemon = true; start() }
            val result = FreeServerProbe.openVpnPingMs(
                "127.0.0.1", listener.localPort, "tcp", timeoutMs = 2_000
            )
            assertNotNull("الردّاد يجب أن يُقاس", result)
            thread.join(2_000)
        }
    }

    @Test
    fun udpSilentAndResponsiveServers() {
        // صامت: يستقبل ولا يرد
        DatagramSocket(0).use { socket ->
            val result = FreeServerProbe.openVpnPingMs(
                "127.0.0.1", socket.localPort, "udp", timeoutMs = 600
            )
            assertNull(result)
        }
        // بيئة البناء قد ترفض UDP loopback أصلاً (موثق سابقاً):
        // إن لم يعمل صدى UDP الخام فلا معنى لاختبار الردّاد هنا،
        // ومنطق الحزمة/التحقق مغطى باختبارات نقية وTCP loopback
        val udpLoopbackWorks = runCatching {
            DatagramSocket(0).use { echo ->
                val t = Thread {
                    runCatching {
                        val buf = ByteArray(64)
                        val req = DatagramPacket(buf, buf.size)
                        echo.receive(req)
                        echo.send(
                            DatagramPacket(buf, req.length, req.address, req.port)
                        )
                    }
                }.apply { isDaemon = true; start() }
                DatagramSocket().use { client ->
                    client.soTimeout = 800
                    val data = byteArrayOf(1, 2, 3)
                    client.send(
                        DatagramPacket(
                            data, data.size,
                            java.net.InetAddress.getByName("127.0.0.1"),
                            echo.localPort
                        )
                    )
                    val buf = ByteArray(64)
                    client.receive(DatagramPacket(buf, buf.size))
                }
                t.join(1_000)
                true
            }
        }.getOrDefault(false)
        org.junit.Assume.assumeTrue(
            "UDP loopback غير متاح في بيئة البناء", udpLoopbackWorks
        )
        // ردّاد: يرد بحزمة تحكم خادم
        DatagramSocket(0).use { socket ->
            val thread = Thread {
                runCatching {
                    val buffer = ByteArray(2048)
                    val request = DatagramPacket(buffer, buffer.size)
                    socket.receive(request)
                    val reply = ByteArray(14)
                    reply[0] = (8 shl 3).toByte()
                    socket.send(
                        DatagramPacket(
                            reply, reply.size, request.address, request.port
                        )
                    )
                }
            }.apply { isDaemon = true; start() }
            val result = FreeServerProbe.openVpnPingMs(
                "127.0.0.1", socket.localPort, "udp", timeoutMs = 2_000
            )
            assertNotNull(result)
            thread.join(2_000)
        }
    }

    // ---------- الترتيب والسلسلة ----------

    @Test
    fun sortPutsFastestResponsiveFirstAndSilentLast() {
        val silent443 = server("203.0.113.1")
        val slowResponsive = server("203.0.113.2", port = 992)
        val fastResponsive = server("203.0.113.3", port = 1194)
        val untested = server("203.0.113.4")
        val measured = mapOf(
            silent443.id to null,
            slowResponsive.id to 600,
            fastResponsive.id to 90
        )
        val sorted = VpnGateParser.sort(
            listOf(silent443, slowResponsive, fastResponsive, untested),
            FreeSort.PING, measured
        )
        assertEquals(fastResponsive.id, sorted[0].id)
        assertEquals(slowResponsive.id, sorted[1].id)
        assertEquals(untested.id, sorted[2].id)
        assertEquals(silent443.id, sorted[3].id)
    }

    @Test
    fun chainStartsWithChosenThenResponsiveSilentLast() {
        val chosen = server("203.0.113.1")
        val silent = server("203.0.113.2")
        val fast = server("203.0.113.3")
        val slower = server("203.0.113.4")
        val untested = server("203.0.113.5")
        val measured = mapOf(
            chosen.id to null, // اختاره المستخدم رغم صمته: يبقى أولاً
            silent.id to null,
            fast.id to 80,
            slower.id to 300
        )
        val chain = VpnGateParser.chainCandidates(
            listOf(chosen, silent, slower, fast, untested),
            chosen, measured
        )
        // الأفضل أولاً، والصامت حشو أخير فقط لأن السلسلة لم
        // تمتلئ ببدائل أفضل (صمت الفحص قد يكون كاذباً)
        assertEquals(
            listOf(chosen.id, fast.id, slower.id, untested.id, silent.id),
            chain.map { it.id }
        )
    }

    @Test
    fun chainIsCappedAtMaxAttempts() {
        val servers = (1..12).map { server("203.0.113.$it") }
        val measured = servers.associate { it.id to (it.ip.hashCode() and 0xFF) }
        val chain = VpnGateParser.chainCandidates(
            servers, servers[0], measured
        )
        assertEquals(VpnGateParser.MAX_CHAIN_ATTEMPTS, chain.size)
        assertEquals(servers[0].id, chain[0].id)
    }

    @Test
    fun chainWhenAllSilentStillTriesAlternatives() {
        // فحص كاذب جماعي (فلترة شبكة) لا يجب أن يحوّل السلسلة
        // لمحاولة واحدة: الصامتون يُجرَّبون بترتيب طبقة الاتصال
        val chosen = server("203.0.113.1", port = 1194, proto = "udp")
        val silent443 = server("203.0.113.2")
        val silentTcp = server("203.0.113.3", port = 995)
        val measured = mapOf<String, Int?>(
            chosen.id to null, silent443.id to null, silentTcp.id to null
        )
        val chain = VpnGateParser.chainCandidates(
            listOf(chosen, silentTcp, silent443), chosen, measured
        )
        assertEquals(
            listOf(chosen.id, silent443.id, silentTcp.id),
            chain.map { it.id }
        )
    }

    @Test
    fun probeResultsRoundTripWithPerEntryTime() {
        val entries = mapOf<String, Pair<Int?, Long>>(
            "ovpn:203.0.113.1:443:tcp" to (120 to 1_000L),
            "ovpn:203.0.113.2:443:tcp" to (null to 2_000L)
        )
        assertEquals(
            entries,
            FreeProbeResults.decodeEntries(FreeProbeResults.encode(entries))
        )
        assertEquals(
            emptyMap<String, Pair<Int?, Long>>(),
            FreeProbeResults.decodeEntries(null)
        )
        assertEquals(
            emptyMap<String, Pair<Int?, Long>>(),
            FreeProbeResults.decodeEntries("garbage")
        )
        // الصيغة القديمة بلا وقت تُرفض: كاش ما قبل الإصلاح
        // قد يحمل ردّادين ميتين بلا انتهاء، فيُمسح عند الترقية
        assertEquals(
            emptyMap<String, Pair<Int?, Long>>(),
            FreeProbeResults.decodeEntries("ovpn:203.0.113.1:443:tcp=120")
        )
    }

    /**
     * محاكاة «عملت أولاً ثم توقفت»: ردّاد سُجّل يوماً ثم مات،
     * وحفظ نتائج أخرى لاحقاً لا يجدّد عمره، فينتهي وحده ويعود
     * غير مختبر قابلاً لإعادة الفحص بدل تصدّر القائمة للأبد.
     */
    @Test
    fun staleResponderExpiresAloneDespiteLaterSaves() {
        val ttl = FreeServersCache.PROBE_TTL_MS
        val day0 = 1_000_000L
        var entries = FreeProbeResults.merge(
            old = emptyMap(),
            newResults = mapOf("ovpn:203.0.113.1:443:tcp" to 90),
            nowMs = day0,
            ttlMs = ttl
        )
        // حفظ لاحق داخل المهلة لخادم آخر لا يمدّ عمر الأول
        entries = FreeProbeResults.merge(
            old = entries,
            newResults = mapOf("ovpn:203.0.113.2:443:tcp" to 110),
            nowMs = day0 + ttl - 1_000,
            ttlMs = ttl
        )
        assertEquals(day0, entries["ovpn:203.0.113.1:443:tcp"]!!.second)
        // بعد مهلة الأول بقليل: انتهى وحده وبقي الثاني
        val fresh = FreeProbeResults.fresh(
            entries, nowMs = day0 + ttl + 1, ttlMs = ttl
        )
        assertEquals(setOf("ovpn:203.0.113.2:443:tcp"), fresh.keys)
        // وترتيبه يعود «غير مختبر» لا ردّاداً كاذباً في المقدمة
        val dead = server("203.0.113.1")
        val measured = fresh.mapValues { it.value.first }
        assertEquals(1, VpnGateParser.probeTier(dead, measured))
    }

    /** كل الردّادين صامتين: السلسلة لا تنهار لمحاولة واحدة. */
    @Test
    fun chainSurvivesAllSilent() {
        val servers = (1..8).map {
            server("203.0.113.$it", country = "Country$it")
        }
        val measured = servers.associate { it.id to null }
        val chain = VpnGateParser.chainCandidates(
            servers, servers.first(), measured
        )
        assertEquals(VpnGateParser.MAX_CHAIN_ATTEMPTS, chain.size)
        assertEquals(servers.first().id, chain.first().id)
    }

    @Test
    fun pruneKeepsProtectedAndPrivateProfiles() {
        fun profile(id: String, free: Boolean) = OpenVpnProfile(
            id = id,
            name = id,
            config = "client\nremote 203.0.113.1 443\n",
            freeSource = free
        )
        val profiles = (1..14).map { profile("free$it", true) } +
            listOf(profile("mine", false))
        val deleted = FreeProfilePrune.idsToDelete(
            profiles, protectedIds = setOf("free1", "free14")
        )
        // 14 مجانياً والحد 10: حذف 4 أقدم غير محمية
        assertEquals(listOf("free2", "free3", "free4", "free5"), deleted)
        assertTrue("mine" !in deleted)
        assertTrue("free1" !in deleted)
    }

    // ---------- مهلة التعليق والانتقال ----------

    @Test
    fun freeWaitStallFailsAt15SecondsNot75() {
        // سيناريو أحمد: WAIT بلا أي رد من الخادم
        assertNull(
            OpenVpnDiagnostics.stallFailure(
                elapsedMs = 14_900, freeProfile = true, protocol = "tcp",
                lastState = "WAIT", sawServerReply = false,
                waitingChallenge = false
            )
        )
        assertNotNull(
            OpenVpnDiagnostics.stallFailure(
                elapsedMs = 15_000, freeProfile = true, protocol = "tcp",
                lastState = "WAIT", sawServerReply = false,
                waitingChallenge = false
            )
        )
        // UDP المجاني الصامت نفس المهلة القصيرة
        assertNotNull(
            OpenVpnDiagnostics.stallFailure(
                elapsedMs = 15_000, freeProfile = true, protocol = "udp",
                lastState = "WAIT", sawServerReply = false,
                waitingChallenge = false
            )
        )
    }

    @Test
    fun freeAuthHangFailsAt45SecondsButChallengeWaits() {
        // ردّ ثم علّق في AUTH (حدث مع UDP عند أحمد)
        assertNull(
            OpenVpnDiagnostics.stallFailure(
                elapsedMs = 44_900, freeProfile = true, protocol = "udp",
                lastState = "AUTH", sawServerReply = true,
                waitingChallenge = false
            )
        )
        assertNotNull(
            OpenVpnDiagnostics.stallFailure(
                elapsedMs = 45_000, freeProfile = true, protocol = "udp",
                lastState = "AUTH", sawServerReply = true,
                waitingChallenge = false
            )
        )
        // انتظار رمز 2FA من المستخدم لا يُقتل أبداً بالمهلة
        assertNull(
            OpenVpnDiagnostics.stallFailure(
                elapsedMs = 90_000, freeProfile = true, protocol = "tcp",
                lastState = "AUTH", sawServerReply = true,
                waitingChallenge = true
            )
        )
    }

    @Test
    fun privateProfilesKeepTheirTimeouts() {
        // خاص TCP بطيء: لا فشل مبكر
        assertNull(
            OpenVpnDiagnostics.stallFailure(
                elapsedMs = 60_000, freeProfile = false, protocol = "tcp",
                lastState = "WAIT", sawServerReply = false,
                waitingChallenge = false
            )
        )
        // خاص UDP صامت: الفشل السريع القائم عند 25 ثانية
        assertNull(
            OpenVpnDiagnostics.stallFailure(
                elapsedMs = 24_900, freeProfile = false, protocol = "udp",
                lastState = "WAIT", sawServerReply = false,
                waitingChallenge = false
            )
        )
        assertNotNull(
            OpenVpnDiagnostics.stallFailure(
                elapsedMs = 25_000, freeProfile = false, protocol = "udp",
                lastState = "WAIT", sawServerReply = false,
                waitingChallenge = false
            )
        )
    }

    @Test
    fun silentAttemptsAdvanceChainUntilSuccessOrExhaustion() {
        // محاكاة سلسلة كاملة: صامت، صامت، ثم ردّاد يتصل
        val candidates = listOf("a", "b", "c").map { id ->
            SmartCandidate(
                id = id, name = "free-$id", kind = SmartKind.OPENVPN,
                host = "203.0.113.1", port = 443
            )
        }
        val session = SmartFailoverSession(candidates)
        var current = session.start()
        val tried = mutableListOf<String>()
        while (current != null) {
            tried += current.id
            val silent = current.id != "c"
            val failure = OpenVpnDiagnostics.stallFailure(
                elapsedMs = if (silent) 15_000 else 3_000,
                freeProfile = true, protocol = "tcp",
                lastState = if (silent) "WAIT" else "CONNECTED",
                sawServerReply = !silent,
                waitingChallenge = false
            )
            if (failure == null) break // اتصل: لا انتقال
            current = session.advance()
        }
        assertEquals(listOf("a", "b", "c"), tried)
        assertEquals("c", session.current?.id)
        assertEquals(3, session.attemptsUsed)

        // كلها صامتة: تنتهي عند حد المحاولات ولا تدور للأبد
        val dead = SmartFailoverSession(candidates)
        var attempt = dead.start()
        var count = 0
        while (attempt != null) {
            count++
            assertNotNull(
                OpenVpnDiagnostics.stallFailure(
                    elapsedMs = 15_000, freeProfile = true,
                    protocol = "tcp", lastState = "WAIT",
                    sawServerReply = false, waitingChallenge = false
                )
            )
            attempt = dead.advance()
        }
        assertEquals(candidates.size, count)
        assertTrue(dead.exhausted)
    }

    @Test
    fun chainDiversifiesAwayFromSingleCluster() {
        // عنقود يابان 443 من نفس /24 يتصدر القائمة، وخادم
        // بدولة/منفذ آخر في الذيل: السلسلة لا تحرق محاولاتها
        // على العنقود وحده (سيناريو أحمد: نجاح منفذ 1820 أخيراً)
        val cluster = (1..6).map { server("219.100.37.$it", 443) }
        val other = server("203.0.113.9", 1820, country = "Korea")
            .copy(countryCode = "KR")
        val ordered = cluster + other
        val measured = ordered.associate { it.id to null as Int? }
        val chain = VpnGateParser.chainCandidates(
            ordered, cluster.first(), measured
        )
        assertEquals(cluster.first().id, chain.first().id)
        assertTrue(
            "diverse server must appear within first 3 attempts: $chain",
            chain.take(3).any { it.id == other.id }
        )
    }

    /** سجل 2026-12-18: الردّادون كلهم Japan ودول أخرى غير مختبرة. */
    @Test
    fun chainForcesCountryDiversityOverJapanResponders() {
        val chosen = server("219.100.37.1", country = "Japan")
        val japanResponders = (2..8).map {
            server("219.100.37.$it", country = "Japan")
        }
        val korea = server("203.0.113.10", country = "Korea")
            .copy(countryCode = "KR")
        val germany = server("198.51.100.10", port = 1194, country = "Germany")
            .copy(countryCode = "DE")
        val france = server("192.0.2.10", port = 992, country = "France")
            .copy(countryCode = "FR")
        val all = listOf(chosen) + japanResponders + listOf(korea, germany, france)
        val measured = japanResponders.associate { it.id to 80 }
        val chain = VpnGateParser.chainCandidates(all, chosen, measured)
        assertEquals(chosen.id, chain.first().id)
        assertEquals(
            setOf("JP", "KR", "DE", "FR"),
            chain.take(4).map { it.countryCode }.toSet()
        )
        assertTrue(chain.count { it.countryCode == "JP" } <= 2)
        // الاسم يميز الدولة والمنفذ دون عنوان
        assertTrue(korea.toProfile().name.contains("Korea"))
        assertTrue(korea.toProfile().name.contains("443"))
    }

    /** أحداث سجل أحمد حرفياً تتقدم فوراً، بلا إعادة داخلية. */
    @Test
    fun ahmedLogEventsFailFreeAttemptImmediately() {
        for (state in listOf("RECONNECTING", "FATAL", "EXITING")) {
            assertTrue(
                OpenVpnDiagnostics.shouldFailFreeAttempt(
                    freeProfile = true, connectedOnce = false, state = state
                )
            )
        }
        // خاص قبل الاتصال وبعد نجاح حر: لا تغيير سلوك
        assertTrue(!OpenVpnDiagnostics.shouldFailFreeAttempt(true, true, "RECONNECTING"))
        assertTrue(!OpenVpnDiagnostics.shouldFailFreeAttempt(false, false, "RECONNECTING"))
        for (reason in listOf("connection-failed", "server_poll")) {
            val message = OpenVpnDiagnostics.freeAttemptFailureMessage(
                reason = reason, sawServerReply = false,
                authFailed = false, fatalHint = null
            )
            assertTrue(message.contains("لم يرد"))
            assertTrue(!message.contains("بيانات الدخول"))
        }
        // TCP_CONNECT المعلّق يفشل عند 7 ثوانٍ لا 15/55
        assertNull(OpenVpnDiagnostics.stallFailure(
            elapsedMs = 6_900, freeProfile = true, protocol = "tcp",
            lastState = "TCP_CONNECT", sawServerReply = false,
            waitingChallenge = false
        ))
        assertNotNull(OpenVpnDiagnostics.stallFailure(
            elapsedMs = 7_000, freeProfile = true, protocol = "tcp",
            lastState = "TCP_CONNECT", sawServerReply = false,
            waitingChallenge = false
        ))
    }

    /** محاكاة تقدم فوري: فشل، فشل، نجاح يوقف السلسلة. */
    @Test
    fun fatalEventsAdvanceChainWithoutGapUntilSuccess() {
        val candidates = listOf("jp", "kr", "de").map { id ->
            SmartCandidate(id, id, SmartKind.OPENVPN, "203.0.113.1", 443)
        }
        val session = SmartFailoverSession(candidates)
        val tried = mutableListOf<String>()
        var current = session.start()
        while (current != null) {
            tried += current.id
            val event = if (current.id == "de") "CONNECTED" else "RECONNECTING"
            if (!OpenVpnDiagnostics.shouldFailFreeAttempt(true, false, event)) break
            current = session.advance()
        }
        assertEquals(listOf("jp", "kr", "de"), tried)
        assertEquals("de", session.current?.id)
    }

    @Test
    fun xrayPruneKeepsProtectedAndPrivateProfiles() {
        fun profile(id: String, free: Boolean) = XrayProfile(
            id = id, name = id,
            link = "ss://YWVzLTI1Ni1nY206cGFzcw@example.com:8388#x",
            freeSource = free
        )
        val profiles = (1..13).map { profile("free$it", true) } +
            listOf(profile("mine", false))
        val deleted = FreeProfilePrune.xrayIdsToDelete(
            profiles, protectedIds = setOf("free1")
        )
        assertEquals(listOf("free2", "free3", "free4"), deleted)
    }

    /** دمج الرسمي والمرآة: اتحاد بلا تكرار، والرسمي يكسب التعارض. */
    @Test
    fun mergeServersUnionsRotatingLists() {
        val official = listOf(
            server("203.0.113.1"), server("203.0.113.2")
        )
        val mirror = listOf(
            server("203.0.113.2", sessions = 99),
            server("203.0.113.3"), server("203.0.113.4")
        )
        val merged = VpnGateParser.mergeServers(listOf(official, mirror))
        assertEquals(4, merged.size)
        assertEquals(
            1, merged.first { it.ip == "203.0.113.2" }.sessions
        )
    }

    /** خادم مشبع بمئات الجلسات يتأخر خلف الأهدأ رغم بينج أسرع. */
    @Test
    fun busyServerDelayedInSortAndChain() {
        val busy = server("203.0.113.1", sessions = 214)
        val calm = server("203.0.113.2", sessions = 3)
        val measured = mapOf<String, Int?>(busy.id to 80, calm.id to 160)
        val sorted = VpnGateParser.sort(
            listOf(busy, calm), FreeSort.PING, measured
        )
        assertEquals(calm.id, sorted.first().id)
        val chosen = server("203.0.113.9")
        val chain = VpnGateParser.chainCandidates(
            listOf(chosen, busy, calm), chosen, measured
        )
        assertEquals(
            listOf(chosen.id, calm.id, busy.id), chain.map { it.id }
        )
    }
}
