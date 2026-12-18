package com.auravpn.app.vpn

import com.auravpn.app.data.DesiredMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * استعادة الوضع/البروفايل (إشعار VPN كان يعرض وضعاً خاطئاً رغم نفق
 * آخر قائم) وحالة زر بروفايل بعينه وحماية الاتصال من Throwable
 * (الانهيار عند الاتصال من أول خانة/بروفايل).
 */
class RestoredConnectionTest {

    // ---- اختيار الوضع المستعاد: نشط > مرغوب > آخر > TLS/SSH ----

    @Test
    fun activeTunnelWinsOverDesiredAndLast() {
        assertEquals(
            VpnMode.XRAY,
            RestoredModeLogic.chooseMode(
                activeMode = VpnMode.XRAY,
                desiredMode = DesiredMode.SSH,
                lastMode = VpnMode.OPENVPN
            )
        )
    }

    @Test
    fun desiredWinsOverLastWhenNoActiveTunnel() {
        assertEquals(
            VpnMode.SSH_TLS,
            RestoredModeLogic.chooseMode(
                activeMode = null,
                desiredMode = DesiredMode.SSH,
                lastMode = VpnMode.OPENVPN
            )
        )
        // وضع مرغوب مُزال (amneziawg قديم) لا يحجب آخر اختيار
        assertEquals(
            VpnMode.XRAY,
            RestoredModeLogic.chooseMode(null, "amneziawg", VpnMode.XRAY)
        )
        assertEquals(
            VpnMode.DNS_ONLY,
            RestoredModeLogic.chooseMode(null, DesiredMode.DNS, VpnMode.XRAY)
        )
        assertEquals(
            VpnMode.OPENVPN,
            RestoredModeLogic.chooseMode(null, DesiredMode.OPENVPN, null)
        )
    }

    @Test
    fun lastWinsWhenNoActiveOrDesired() {
        assertEquals(
            VpnMode.XRAY,
            RestoredModeLogic.chooseMode(null, null, VpnMode.XRAY)
        )
        // وضع مرغوب غير معروف لا يحجب آخر اختيار
        assertEquals(
            VpnMode.SSH_TLS,
            RestoredModeLogic.chooseMode(null, "unknown-mode", VpnMode.SSH_TLS)
        )
    }

    @Test
    fun sshIsFinalFallback() {
        assertEquals(
            VpnMode.SSH_TLS,
            RestoredModeLogic.chooseMode(null, null, null)
        )
    }

    // ---- معرّف البروفايل المستعاد لكل وضع ----

    @Test
    fun profileIdPrefersActiveThenDesiredThenLastForSameModeOnly() {
        val active = ActiveTunnel(VpnMode.XRAY, "active-id")
        val last = LastConnection(VpnMode.XRAY, "last-id")
        assertEquals(
            "active-id",
            RestoredModeLogic.profileIdFor(
                VpnMode.XRAY, active, DesiredMode.XRAY, "desired-id", last
            )
        )
        assertEquals(
            "desired-id",
            RestoredModeLogic.profileIdFor(
                VpnMode.XRAY, null, DesiredMode.XRAY, "desired-id", last
            )
        )
        assertEquals(
            "last-id",
            RestoredModeLogic.profileIdFor(VpnMode.XRAY, null, null, null, last)
        )
        // وضع آخر: لا يتسرب معرّف وضع مختلف لقائمة هذا الوضع
        assertNull(
            RestoredModeLogic.profileIdFor(
                VpnMode.SSH_TLS, active, DesiredMode.XRAY, "desired-id", last
            )
        )
        // معرّفات فارغة تُتجاهل لصالح المصدر التالي
        assertEquals(
            "last-id",
            RestoredModeLogic.profileIdFor(
                VpnMode.XRAY,
                ActiveTunnel(VpnMode.XRAY, "  "),
                DesiredMode.XRAY, "",
                last
            )
        )
    }

    @Test
    fun pickInitialChoosesRestoredOrFirst() {
        val items = listOf("a", "b", "c")
        assertEquals("c", RestoredModeLogic.pickInitial(items, "c") { it })
        assertEquals("a", RestoredModeLogic.pickInitial(items, "missing") { it })
        assertEquals("a", RestoredModeLogic.pickInitial(items, null) { it })
        assertNull(RestoredModeLogic.pickInitial(emptyList<String>(), "a") { it })
    }

    // ---- حالة زر الاتصال لبروفايل بعينه ----

    @Test
    fun profileButtonStateFollowsActiveProfileNotSelection() {
        // نفس البروفايل متصل/يتصل
        assertEquals(
            ProfileConnectState.CONNECTED,
            ProfileConnectLogic.state("p1", "p1", connected = true, connecting = false)
        )
        assertEquals(
            ProfileConnectState.CONNECTING,
            ProfileConnectLogic.state("p1", "p1", connected = false, connecting = true)
        )
        // بروفايل آخر هو النشط: هذا يظهر «اتصال» رغم قيام نفق
        assertEquals(
            ProfileConnectState.DISCONNECTED,
            ProfileConnectLogic.state("p2", "p1", connected = true, connecting = false)
        )
        // نفس البروفايل لكن مرحلته خطأ/خمول: إعادة محاولة بـ«اتصال»
        assertEquals(
            ProfileConnectState.DISCONNECTED,
            ProfileConnectLogic.state("p1", "p1", connected = false, connecting = false)
        )
        // لا نفق نشط أصلاً
        assertEquals(
            ProfileConnectState.DISCONNECTED,
            ProfileConnectLogic.state(null, "p1", connected = false, connecting = false)
        )
    }

    // ---- حماية الاتصال من Throwable ----

    @Test
    fun guardCatchesExceptionAndError() {
        var caught: Throwable? = null
        val fromException = ConnectGuard.guard({ caught = it }) {
            throw IllegalStateException("foreground service not allowed")
        }
        assertNull(fromException)
        assertTrue(caught is IllegalStateException)

        caught = null
        val fromError = ConnectGuard.guard({ caught = it }) {
            throw UnsatisfiedLinkError("native library missing")
        }
        assertNull(fromError)
        assertTrue(caught is UnsatisfiedLinkError)

        // النجاح يمر كما هو دون استدعاء معالج الخطأ
        caught = null
        assertEquals(42, ConnectGuard.guard({ caught = it }) { 42 })
        assertNull(caught)
    }

    @Test
    fun guardRethrowsCancellation() {
        try {
            ConnectGuard.guard({ fail("لا يجب ابتلاع الإلغاء") }) {
                throw CancellationException("cancelled")
            }
            fail("كان يجب إعادة رمي CancellationException")
        } catch (e: CancellationException) {
            // متوقع
        }
    }

    @Test
    fun guardSuspendCatchesErrorAndRethrowsCancellation() = runBlocking {
        var caught: Throwable? = null
        val result = ConnectGuard.guardSuspend({ caught = it }) {
            throw UnsatisfiedLinkError("native")
        }
        assertNull(result)
        assertTrue(caught is UnsatisfiedLinkError)
        try {
            ConnectGuard.guardSuspend({ fail("لا يجب ابتلاع الإلغاء") }) {
                throw CancellationException("cancelled")
            }
            fail("كان يجب إعادة رمي CancellationException")
        } catch (e: CancellationException) {
            // متوقع
        }
    }
}
