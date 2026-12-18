package com.auravpn.app.shizuku

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.auravpn.app.MainActivity
import com.auravpn.app.R
import com.auravpn.app.data.AppSettings
import com.auravpn.app.data.ConnectionLog
import com.auravpn.app.data.KillSwitchGuard
import com.auravpn.app.data.PrivateDnsRule
import com.auravpn.app.ui.L10n
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * تطبيق حزمة Shizuku عند تغيّر الشبكة: Private DNS حسب النوع وحارس
 * Kill Switch. يُستدعى من مراقب الشبكة القائم؛ كل شيء اختياري ومشروط
 * بصلاحية Shizuku، ولا يُسجَّل SSID ولا hostname مخصص.
 */
object ShizukuPackMonitor {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var lastAppliedHost: String? = null
    @Volatile private var lastGuardCheckMs = 0L
    @Volatile private var guardAlerted = false

    private const val GUARD_MIN_INTERVAL_MS = 60_000L
    private const val CHANNEL = "hero_shizuku_guard"
    private const val NOTIFICATION_ID = 7201

    fun onNetworkEvaluated(
        context: Context,
        kind: PrivateDnsRule.Kind,
        tunnelActive: Boolean
    ) {
        val app = context.applicationContext
        val settings = AppSettings(app).shizukuPack
        if (!settings.needsMonitor) return
        if (!ShizukuManager.isReady(app)) return
        scope.launch {
            applyDnsRule(app, kind, tunnelActive)
            checkGuard(app)
        }
    }

    /** إعادة تفعيل المتوقع بضغطة من قسم Shizuku؛ true عند النجاح. */
    suspend fun reapplyExpected(context: Context): Boolean {
        val app = context.applicationContext
        val settings = AppSettings(app).shizukuPack
        val ok = when {
            settings.expectedLockdown ->
                ShizukuManager.setLockdown(app, true)
            settings.expectedAlwaysOn ->
                ShizukuManager.setAlwaysOn(app, true)
            else -> false
        }
        if (ok) guardAlerted = false
        return ok
    }

    private suspend fun applyDnsRule(
        context: Context,
        kind: PrivateDnsRule.Kind,
        tunnelActive: Boolean
    ) {
        val settings = AppSettings(context).shizukuPack
        val desired = PrivateDnsRule.desiredHost(settings, kind, tunnelActive)
            ?: return
        if (desired == lastAppliedHost) return
        val current = ShizukuManager.privateDnsState(context) ?: return
        val already = if (desired.isEmpty()) {
            current.isAutomatic
        } else {
            current.isHostnameMode && current.hostname == desired
        }
        if (already) {
            lastAppliedHost = desired
            return
        }
        val ok = ShizukuManager.setPrivateDns(
            context, desired.ifEmpty { null }
        )
        if (ok) {
            lastAppliedHost = desired
            ConnectionLog.add(
                "Shizuku",
                L10n.t("طُبّق Private DNS حسب قاعدة الشبكة.")
            )
        }
    }

    private suspend fun checkGuard(context: Context) {
        val settings = AppSettings(context).shizukuPack
        if (!settings.killSwitchGuard) return
        val now = System.currentTimeMillis()
        if (now - lastGuardCheckMs < GUARD_MIN_INTERVAL_MS) return
        lastGuardCheckMs = now
        val actual = ShizukuManager.alwaysOnState(context)
        val verdict = KillSwitchGuard.verdict(
            settings,
            actualAppIsHero = actual?.app?.let { it == context.packageName },
            actualLockdown = actual?.lockdown
        )
        when (verdict) {
            KillSwitchGuard.Verdict.OK -> guardAlerted = false
            KillSwitchGuard.Verdict.UNKNOWN -> Unit
            KillSwitchGuard.Verdict.TAMPERED -> {
                if (guardAlerted) return
                guardAlerted = true
                ConnectionLog.add(
                    "Shizuku",
                    L10n.t("حارس Kill Switch: تغيّر إعداد VPN الدائم خارج التطبيق.")
                )
                notifyTampered(context)
            }
        }
    }

    private fun notifyTampered(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
            ?: return
        runCatching {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL,
                    L10n.t("حارس Kill Switch"),
                    NotificationManager.IMPORTANCE_HIGH
                )
            )
        }
        val pending = PendingIntent.getActivity(
            context, 72,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_hero)
            .setContentTitle("Hero VPN")
            .setContentText(
                L10n.t("تغيّر إعداد VPN الدائم/Kill Switch خارج التطبيق — افتح Hero VPN لإعادة تفعيله")
            )
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
    }
}
