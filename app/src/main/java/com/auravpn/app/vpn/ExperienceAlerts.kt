package com.auravpn.app.vpn

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.auravpn.app.MainActivity
import com.auravpn.app.R
import com.auravpn.app.data.DataCapLogic
import com.auravpn.app.data.DataCapStatus
import com.auravpn.app.data.ExperienceSettingsStore
import com.auravpn.app.data.ExpiryLogic
import com.auravpn.app.data.ProfileMetaStore
import com.auravpn.app.data.SubscriptionStore
import com.auravpn.app.data.UsageStatsStore
import com.auravpn.app.ui.L10n
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** تنبيه انتهاء واحد جاهز للعرض داخل التطبيق أو كإشعار. */
data class ExpiryAlert(
    val key: String,
    val name: String,
    val expiresAtMs: Long,
    val expired: Boolean,
    val daysRemaining: Long
)

/**
 * تنبيهات الانتهاء وحد الاستهلاك: فحص محلي بالكامل عند فتح
 * التطبيق والإقلاع ويومياً بالمنبه، وإشعارات لا تتكرر لنفس
 * الحدث. لا تخرج أي بيانات من الجهاز.
 */
object ExperienceAlerts {

    private const val CHANNEL_ID = "hero_experience_alerts"
    private const val NOTIFICATION_BASE = 7200

    /** كل تنبيهات الانتهاء الحالية (بروفايلات + اشتراكات). */
    fun expiryAlerts(context: Context, nowMs: Long = System.currentTimeMillis()):
        List<ExpiryAlert> {
        val app = context.applicationContext
        val settings = ExperienceSettingsStore(app)
        val alertDays = settings.expiryAlertDays
        val meta = ProfileMetaStore(app)
        val alerts = mutableListOf<ExpiryAlert>()
        for (ref in ProfileCatalog.load(app)) {
            val expiresAt = meta.expiryAtMs(ref.key)
            if (!ExpiryLogic.shouldAlert(expiresAt, nowMs, alertDays)) continue
            alerts += ExpiryAlert(
                key = "profile:${ref.key}:$expiresAt:$alertDays",
                name = ref.name,
                expiresAtMs = expiresAt,
                expired = ExpiryLogic.isExpired(expiresAt, nowMs),
                daysRemaining = ExpiryLogic.daysRemaining(expiresAt, nowMs)
            )
        }
        for (subscription in runCatching {
            SubscriptionStore(app).loadAll()
        }.getOrDefault(emptyList())) {
            val expiresAt = subscription.expiresAtMillis
            if (!ExpiryLogic.shouldAlert(expiresAt, nowMs, alertDays)) continue
            alerts += ExpiryAlert(
                key = "subscription:${subscription.id}:$expiresAt:$alertDays",
                name = subscription.name,
                expiresAtMs = expiresAt,
                expired = ExpiryLogic.isExpired(expiresAt, nowMs),
                daysRemaining = ExpiryLogic.daysRemaining(expiresAt, nowMs)
            )
        }
        return alerts.sortedBy { it.expiresAtMs }
    }

    /** حالة حد الاستهلاك الحالية من إحصاءات التطبيق المحلية. */
    fun dataCapStatus(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): DataCapStatus {
        val app = context.applicationContext
        return DataCapLogic.status(
            config = ExperienceSettingsStore(app).dataCap,
            entries = UsageStatsStore(app).entries(),
            nowMs = nowMs
        )
    }

    /**
     * فحص وإرسال الإشعارات المستحقة (انتهاء + عتبتا 80%/100%).
     * يُرجع حالة الحد ليتخذ المستدعي قرار القطع عند الحاجة.
     */
    fun checkAndNotify(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        includeExpiry: Boolean = true
    ): DataCapStatus {
        val app = context.applicationContext
        val settings = ExperienceSettingsStore(app)
        for (alert in if (includeExpiry) expiryAlerts(app, nowMs) else emptyList()) {
            if (settings.wasNotified(alert.key)) continue
            val date = SimpleDateFormat("dd/MM/yyyy", Locale("ar", "EG"))
                .format(Date(alert.expiresAtMs))
            val text = if (alert.expired) {
                L10n.t("انتهى «${alert.name}» في $date")
            } else {
                L10n.t("«${alert.name}» ينتهي في $date — فاضل ${alert.daysRemaining} يوم")
            }
            if (notify(app, alert.key, text)) settings.markNotified(alert.key)
        }
        val status = dataCapStatus(app, nowMs)
        if (status.reached80) {
            val key80 = status.notificationKey(80)
            if (!settings.wasNotified(key80)) {
                val text = L10n.t(
                    "وصل استهلاكك داخل Hero VPN إلى ${status.percent}% من حدك الشهري"
                )
                if (notify(app, key80, text)) settings.markNotified(key80)
            }
        }
        if (status.reached100) {
            val key100 = status.notificationKey(100)
            if (!settings.wasNotified(key100)) {
                val text = if (status.config.disconnectAtLimit) {
                    L10n.t("بلغت حدك الشهري داخل Hero VPN — سيُقطع الاتصال")
                } else {
                    L10n.t("بلغت حدك الشهري داخل Hero VPN")
                }
                if (notify(app, key100, text)) settings.markNotified(key100)
            }
        }
        return status
    }

    private fun notify(context: Context, key: String, text: String): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE)
            as? NotificationManager ?: return false
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    L10n.t("تنبيهات Hero VPN"),
                    NotificationManager.IMPORTANCE_DEFAULT
                )
            )
        }
        val pending = PendingIntent.getActivity(
            context,
            NOTIFICATION_BASE + (key.hashCode() and 0x3FF),
            android.content.Intent(context, MainActivity::class.java).apply {
                flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                    android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_hero)
            .setContentTitle("Hero VPN")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        return runCatching {
            manager.notify(
                NOTIFICATION_BASE + (key.hashCode() and 0x3FF), notification
            )
            true
        }.getOrDefault(false)
    }
}
