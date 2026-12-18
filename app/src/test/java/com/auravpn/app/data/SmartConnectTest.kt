package com.auravpn.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket

/** اختبار منطق الاتصال الذكي النقي وقياس TCP على loopback، دون شبكة خارجية. */
class SmartConnectTest {

    private fun candidate(
        id: String,
        name: String = id,
        kind: SmartKind = SmartKind.XRAY,
        probeable: Boolean = true
    ) = SmartCandidate(
        id = id,
        name = name,
        kind = kind,
        host = "192.0.2.1",
        port = 443,
        probeable = probeable
    )

    private fun result(
        id: String,
        latencyMs: Long?,
        kind: SmartKind = SmartKind.XRAY,
        probeable: Boolean = true
    ) = SmartProbeResult(candidate(id, kind = kind, probeable = probeable), latencyMs)

    @Test
    fun `rank orders reachable by latency then wireguard then unreachable`() {
        val ranked = SmartConnect.rank(
            listOf(
                result("slow", 300),
                result("dead", null),
                result("wg", null, kind = SmartKind.OPENVPN, probeable = false),
                result("fast", 40),
                result("mid", 120, kind = SmartKind.SSH_TLS)
            )
        )
        assertEquals(
            listOf("fast", "mid", "slow", "wg", "dead"),
            ranked.map { it.candidate.id }
        )
        assertEquals("fast", SmartConnect.best(ranked)?.candidate?.id)
    }

    @Test
    fun `rank is deterministic on ties and empty input`() {
        val ranked = SmartConnect.rank(
            listOf(result("b", 50), result("a", 50), result("c", null))
        )
        assertEquals(listOf("a", "b", "c"), ranked.map { it.candidate.id })
        assertEquals(emptyList<SmartProbeResult>(), SmartConnect.rank(emptyList()))
        assertNull(SmartConnect.best(emptyList()))
    }

    @Test
    fun `prepare candidates dedupes by kind and id and caps count`() {
        val prepared = SmartConnect.prepareCandidates(
            listOf(
                candidate("x1"),
                candidate("x1"), // تكرار كامل
                candidate("x1", kind = SmartKind.SSH_TLS), // نفس المعرّف، وضع آخر: يبقى
                candidate(""),
                candidate("  ")
            )
        )
        assertEquals(2, prepared.size)

        val many = (1..50).map { candidate("p$it") }
        assertEquals(SmartConnect.MAX_CANDIDATES, SmartConnect.prepareCandidates(many).size)
    }

    @Test
    fun `failover plan prefers viable candidates and respects attempt limit`() {
        val ranked = SmartConnect.rank(
            listOf(
                result("a", 10),
                result("b", 20),
                result("c", 30),
                result("d", 40),
                result("e", 50),
                result("wg", null, kind = SmartKind.OPENVPN, probeable = false),
                result("dead", null)
            )
        )
        val plan = SmartConnect.failoverPlan(ranked)
        assertEquals(SmartConnect.MAX_ATTEMPTS, plan.size)
        assertEquals(listOf("a", "b", "c", "d"), plan.map { it.id })

        // حد أصغر يُحترم، والمتعذر الوصول إليه لا يدخل ما دام يوجد بديل
        assertEquals(
            listOf("a", "b"),
            SmartConnect.failoverPlan(ranked, maxAttempts = 2).map { it.id }
        )
        assertEquals(emptyList<SmartCandidate>(), SmartConnect.failoverPlan(ranked, 0))
    }

    @Test
    fun `failover plan includes wireguard before unreachable and tries anyway if all dead`() {
        val mixed = SmartConnect.rank(
            listOf(
                result("dead", null),
                result("wg", null, kind = SmartKind.OPENVPN, probeable = false)
            )
        )
        assertEquals(listOf("wg"), SmartConnect.failoverPlan(mixed).map { it.id })

        val allDead = SmartConnect.rank(listOf(result("d1", null), result("d2", null)))
        assertEquals(
            listOf("d1", "d2"),
            SmartConnect.failoverPlan(allDead).map { it.id }
        )
        assertEquals(
            emptyList<SmartCandidate>(),
            SmartConnect.failoverPlan(emptyList())
        )
    }

    @Test
    fun `failover session walks plan and stops at limit`() {
        val session = SmartFailoverSession(
            listOf(candidate("a"), candidate("b"), candidate("c"))
        )
        assertEquals(0, session.attemptsUsed)
        assertNull(session.current)
        assertEquals("a", session.start()?.id)
        assertEquals(1, session.attemptsUsed)
        assertTrue(session.hasNext)
        assertFalse(session.exhausted)
        assertEquals("b", session.advance()?.id)
        assertEquals("c", session.advance()?.id)
        assertEquals(3, session.attemptsUsed)
        assertFalse(session.hasNext)
        assertTrue(session.exhausted)
        assertNull(session.advance())
        // لا يتجاوز الحد مهما تكرر الطلب
        assertNull(session.advance())
        assertEquals("c", session.current?.id)
    }

    @Test
    fun `failover session with empty plan`() {
        val session = SmartFailoverSession(emptyList())
        assertNull(session.start())
        assertNull(session.advance())
        assertTrue(session.exhausted)
        assertEquals(0, session.attemptsUsed)
    }

    @Test
    fun `latency labels show time or reason without address`() {
        assertEquals("42 مللي ثانية", SmartConnect.latencyLabel(result("a", 42)))
        assertEquals(
            "UDP — بدون قياس TCP",
            SmartConnect.latencyLabel(
                result("wg", null, kind = SmartKind.OPENVPN, probeable = false)
            )
        )
        assertEquals("تعذر الوصول", SmartConnect.latencyLabel(result("d", null)))
    }

    @Test
    fun `tcp probe measures loopback and fails on closed or invalid endpoint`() {
        ServerSocket(0).use { server ->
            val latency = SmartProbe.tcpLatencyBlocking(
                "127.0.0.1", server.localPort, timeoutMs = 2_000
            )
            assertNotNull(latency)
            assertTrue(latency!! >= 0L)
        }
        // منفذ مغلق على loopback: رفض فوري
        val closedPort = ServerSocket(0).use { it.localPort }
        assertNull(SmartProbe.tcpLatencyBlocking("127.0.0.1", closedPort, 1_000))
        // مدخلات غير صالحة لا تفتح أي اتصال
        assertNull(SmartProbe.tcpLatencyBlocking("", 443, 100))
        assertNull(SmartProbe.tcpLatencyBlocking("bad host", 443, 100))
        assertNull(SmartProbe.tcpLatencyBlocking("127.0.0.1", 0, 100))
        assertNull(SmartProbe.tcpLatencyBlocking("127.0.0.1", 70_000, 100))
    }
}
