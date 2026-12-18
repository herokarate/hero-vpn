package com.auravpn.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** اختبار قرارات توفير البطارية النقية لكل وضع وحالة. */
class BatterySaverTest {

    @Test
    fun `screen on and healthy battery means no reduction`() {
        val decisions = BatterySaverLogic.decide(
            mode = SmartKind.XRAY, screenOn = true, connected = true,
            batteryLevelPercent = 80
        )
        assertEquals(BatteryReductionLevel.NONE, decisions.level)
        assertFalse(decisions.isReduced)
        assertEquals(1_000L, decisions.speedCounterIntervalMs)
        assertEquals(30_000L, decisions.latencyProbeIntervalMs)
        assertEquals(60_000L, decisions.ipCheckIntervalMs)
        assertTrue(decisions.subscriptionAutoUpdateAllowed)
        assertEquals(1.0, decisions.reconnectBackoffMultiplier, 0.0)
    }

    @Test
    fun `screen off pauses periodic checks and defers subscriptions`() {
        val decisions = BatterySaverLogic.decide(
            mode = SmartKind.SSH_TLS, screenOn = false, connected = true,
            batteryLevelPercent = 80
        )
        assertEquals(BatteryReductionLevel.STRONG, decisions.level)
        assertNull(decisions.latencyProbeIntervalMs)
        assertNull(decisions.ipCheckIntervalMs)
        assertFalse(decisions.subscriptionAutoUpdateAllowed)
        assertEquals(10_000L, decisions.speedCounterIntervalMs)
        assertEquals(2.0, decisions.reconnectBackoffMultiplier, 0.0)
    }

    @Test
    fun `charging or disabled cancels all reduction`() {
        assertEquals(
            BatteryReductionLevel.NONE,
            BatterySaverLogic.decide(
                SmartKind.XRAY, screenOn = false, connected = true,
                batteryLevelPercent = 5, isCharging = true
            ).level
        )
        assertEquals(
            BatteryReductionLevel.NONE,
            BatterySaverLogic.decide(
                SmartKind.XRAY, screenOn = false, connected = true,
                batteryLevelPercent = 5,
                config = BatterySaverConfig(enabled = false)
            ).level
        )
    }

    @Test
    fun `low battery moderate and critical strong even with screen on`() {
        assertEquals(
            BatteryReductionLevel.MODERATE,
            BatterySaverLogic.reductionLevel(screenOn = true, batteryLevelPercent = 20)
        )
        assertEquals(
            BatteryReductionLevel.NONE,
            BatterySaverLogic.reductionLevel(screenOn = true, batteryLevelPercent = 21)
        )
        assertEquals(
            BatteryReductionLevel.STRONG,
            BatterySaverLogic.reductionLevel(screenOn = true, batteryLevelPercent = 10)
        )
        // نسبة غير معروفة تُعامل كمريحة، لكن إطفاء الشاشة وحده يكفي للقوي
        assertEquals(
            BatteryReductionLevel.NONE,
            BatterySaverLogic.reductionLevel(screenOn = true, batteryLevelPercent = null)
        )
        assertEquals(
            BatteryReductionLevel.STRONG,
            BatterySaverLogic.reductionLevel(screenOn = false, batteryLevelPercent = null)
        )
    }

    @Test
    fun `screen off reduction can be opted out but low battery still applies`() {
        val config = BatterySaverConfig(reduceWhenScreenOff = false)
        assertEquals(
            BatteryReductionLevel.NONE,
            BatterySaverLogic.reductionLevel(
                screenOn = false, batteryLevelPercent = 90, config = config
            )
        )
        assertEquals(
            BatteryReductionLevel.MODERATE,
            BatterySaverLogic.reductionLevel(
                screenOn = false, batteryLevelPercent = 15, config = config
            )
        )
    }

    @Test
    fun `keepalive per mode reduced cautiously`() {
        assertEquals(15, BatterySaverLogic.normalKeepAliveSec(SmartKind.SSH_TLS))
        assertEquals(30, BatterySaverLogic.reducedKeepAliveSec(SmartKind.SSH_TLS))
        assertEquals(30, BatterySaverLogic.normalKeepAliveSec(SmartKind.XRAY))
        assertEquals(45, BatterySaverLogic.reducedKeepAliveSec(SmartKind.XRAY))
        assertEquals(10, BatterySaverLogic.normalKeepAliveSec(SmartKind.OPENVPN))
        assertEquals(30, BatterySaverLogic.reducedKeepAliveSec(SmartKind.OPENVPN))
        // ping-restart يبقى أضعاف ping في الحالتين
        assertEquals(60, BatterySaverLogic.normalRestartSec(SmartKind.OPENVPN))
        assertEquals(120, BatterySaverLogic.reducedRestartSec(SmartKind.OPENVPN))
        assertNull(BatterySaverLogic.normalRestartSec(SmartKind.XRAY))
        assertNull(BatterySaverLogic.reducedRestartSec(SmartKind.SSH_TLS))
    }

    @Test
    fun `decisions carry mode keepalive only when connected`() {
        val connected = BatterySaverLogic.decide(
            SmartKind.OPENVPN, screenOn = false, connected = true
        )
        assertEquals(30, connected.keepAliveIntervalSec)
        assertEquals(120, connected.keepAliveRestartSec)

        val disconnected = BatterySaverLogic.decide(
            SmartKind.OPENVPN, screenOn = false, connected = false
        )
        assertNull(disconnected.keepAliveIntervalSec)
        assertNull(disconnected.keepAliveRestartSec)
        // تخفيض الفحوصات يبقى حتى بلا نفق
        assertNull(disconnected.latencyProbeIntervalMs)
    }

    @Test
    fun `periodic check scheduling respects pause force and clock`() {
        assertTrue(BatterySaverLogic.shouldRunPeriodicCheck(0L, 30_000L, 100_000L))
        assertFalse(BatterySaverLogic.shouldRunPeriodicCheck(90_000L, 30_000L, 100_000L))
        assertTrue(BatterySaverLogic.shouldRunPeriodicCheck(70_000L, 30_000L, 100_000L))
        // موقوف مؤقتاً: لا، إلا بطلب يدوي صريح
        assertFalse(BatterySaverLogic.shouldRunPeriodicCheck(0L, null, 100_000L))
        assertTrue(
            BatterySaverLogic.shouldRunPeriodicCheck(0L, null, 100_000L, force = true)
        )
        // ساعة رجعت للخلف: لا يتجمد الفحص
        assertTrue(BatterySaverLogic.shouldRunPeriodicCheck(200_000L, 30_000L, 100_000L))
    }

    @Test
    fun `reconnect delay scaled with cap`() {
        val strong = BatterySaverLogic.decide(
            SmartKind.XRAY, screenOn = false, connected = true
        )
        assertEquals(20_000L, BatterySaverLogic.adjustedReconnectDelayMs(10_000L, strong))
        assertEquals(120_000L, BatterySaverLogic.adjustedReconnectDelayMs(100_000L, strong))
        val none = BatterySaverLogic.decide(
            SmartKind.XRAY, screenOn = true, connected = true, batteryLevelPercent = 90
        )
        assertEquals(10_000L, BatterySaverLogic.adjustedReconnectDelayMs(10_000L, none))
        assertEquals(0L, BatterySaverLogic.adjustedReconnectDelayMs(0L, strong))
    }
}
