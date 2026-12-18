package com.auravpn.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * محاولات الخوادم الحرة مؤقتة: سلسلة فاشلة لا تترك بروفايلات،
 * والناجح وحده يُحفظ مرة واحدة بلا تكرار.
 */
class EphemeralProfilesTest {

    @Before
    fun setUp() = EphemeralProfiles.clearForTest()

    private fun ovpn(id: String) = OpenVpnProfile(
        id = id,
        name = "مجاني $id",
        config = "client\nremote 203.0.113.1 443\n",
        freeSource = true
    )

    @Test
    fun fiveFailedAttemptsSaveNothing() {
        val chain = (1..5).map { ovpn("free$it") }
        chain.forEach { EphemeralProfiles.registerOpenVpn(it) }
        // محاكاة فشل الكل: لا أخذ للحفظ، ثم نسيان السلسلة
        EphemeralProfiles.forgetOpenVpn(chain.map { it.id })
        val saved = mutableListOf<OpenVpnProfile>()
        chain.forEach { profile ->
            EphemeralProfiles.takeOpenVpnForPersist(profile.id)
                ?.let { saved += it }
        }
        assertTrue(saved.isEmpty())
    }

    @Test
    fun thirdAttemptSuccessSavesExactlyOneOnce() {
        val chain = (1..5).map { ovpn("free$it") }
        chain.forEach { EphemeralProfiles.registerOpenVpn(it) }
        val saved = mutableListOf<OpenVpnProfile>()
        // نجاح المحاولة الثالثة وحده يأخذ للحفظ
        EphemeralProfiles.takeOpenVpnForPersist(chain[2].id)
            ?.let { saved += it }
        // تكرار إشارة النجاح نفسها لا يكرر
        EphemeralProfiles.takeOpenVpnForPersist(chain[2].id)
            ?.let { saved += it }
        assertEquals(listOf("free3"), saved.map { it.id })
        // بقية المرشحين مؤقتون يُنسون بلا حفظ
        EphemeralProfiles.forgetOpenVpn(chain.map { it.id })
        chain.forEach {
            assertNull(EphemeralProfiles.openVpnById(it.id))
        }
    }

    @Test
    fun xrayEphemeralSameRule() {
        val profile = XrayProfile(
            id = "x1",
            name = "مجاني",
            link = "ss://example",
            freeSource = true
        )
        EphemeralProfiles.registerXray(profile)
        assertEquals(profile, EphemeralProfiles.xrayById("x1"))
        assertEquals(profile, EphemeralProfiles.takeXrayForPersist("x1"))
        assertNull(EphemeralProfiles.takeXrayForPersist("x1"))
    }

    @Test
    fun cleanupOnlyNeverSucceededUnprotectedFree() {
        val deleted = FreeProfileCleanup.neverSucceededIds(
            freeProfileIds = listOf("a", "b", "c", "d"),
            usedProfileIds = setOf("b"),
            protectedIds = setOf("c")
        )
        assertEquals(listOf("a", "d"), deleted)
    }
}
