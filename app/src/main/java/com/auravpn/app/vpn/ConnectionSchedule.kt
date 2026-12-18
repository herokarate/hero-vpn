package com.auravpn.app.vpn

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.auravpn.app.data.ExperienceSettingsStore
import com.auravpn.app.data.ScheduleAction
import com.auravpn.app.data.ScheduleLogic
import com.auravpn.app.data.ScheduleStore
import java.util.Calendar

/**
 * تنفيذ جدولة الاتصال بمنبهات غير دقيقة (setAndAllowWhileIdle):
 * لا نطلب إذن منبهات دقيقة، فقد يتأخر التنفيذ دقائق بسبب توفير
 * البطارية — مصرّح به في الواجهة. منبه واحد لأقرب قاعدة، ومنبه
 * يومي لفحص تنبيهات الانتهاء وحد الاستهلاك.
 */
object ConnectionSchedule {

    const val ACTION_RULE = "com.auravpn.app.schedule.RULE"
    const val ACTION_ALERTS = "com.auravpn.app.schedule.ALERTS"
    private const val EXTRA_RULE_ID = "rule_id"
    private const val EXTRA_TRIGGER_AT = "trigger_at"
    private const val REQUEST_RULE = 7301
    private const val REQUEST_ALERTS = 7302

    /** إعادة جدولة أقرب قاعدة وفحص التنبيهات اليومي. آمنة للتكرار. */
    fun reschedule(context: Context) {
        val app = context.applicationContext
        val alarm = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            ?: return
        val now = System.currentTimeMillis()
        val next = ScheduleLogic.nextRule(ScheduleStore(app).loadAll(), now)
        val rulePending = rulePendingIntent(app, next?.first?.id ?: "", next?.second ?: 0L)
        if (next == null) {
            runCatching { alarm.cancel(rulePending) }
        } else {
            setInexact(alarm, next.second, rulePending)
        }
        setInexact(alarm, nextAlertsCheckMs(now), alertsPendingIntent(app))
    }

    /** فحص التنبيهات القادم: اليوم 9 صباحاً إن لم يفت، وإلا غداً. */
    fun nextAlertsCheckMs(nowMs: Long): Long {
        val calendar = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 9)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (calendar.timeInMillis <= nowMs) {
            calendar.add(Calendar.DAY_OF_YEAR, 1)
        }
        return calendar.timeInMillis
    }

    private fun setInexact(alarm: AlarmManager, atMs: Long, pending: PendingIntent) {
        runCatching {
            if (Build.VERSION.SDK_INT >= 23) {
                alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pending)
            } else {
                alarm.set(AlarmManager.RTC_WAKEUP, atMs, pending)
            }
        }
    }

    private fun rulePendingIntent(
        context: Context,
        ruleId: String,
        triggerAtMs: Long
    ): PendingIntent {
        val intent = Intent(context, ScheduleReceiver::class.java).apply {
            action = ACTION_RULE
            putExtra(EXTRA_RULE_ID, ruleId)
            putExtra(EXTRA_TRIGGER_AT, triggerAtMs)
        }
        return PendingIntent.getBroadcast(
            context, REQUEST_RULE, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun alertsPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, ScheduleReceiver::class.java).apply {
            action = ACTION_ALERTS
        }
        return PendingIntent.getBroadcast(
            context, REQUEST_ALERTS, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    internal fun ruleIdFrom(intent: Intent?): String? =
        intent?.getStringExtra(EXTRA_RULE_ID)

    internal fun triggerAtFrom(intent: Intent?): Long =
        intent?.getLongExtra(EXTRA_TRIGGER_AT, 0L) ?: 0L
}

/** مستقبِل منبهات الجدولة والتنبيهات؛ غير مُصدَّر ولا يقبل إلا منبهاتنا. */
class ScheduleReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val app = context.applicationContext
        when (intent?.action) {
            ConnectionSchedule.ACTION_ALERTS -> {
                val status = ExperienceAlerts.checkAndNotify(app)
                if (status.reached100 && status.config.disconnectAtLimit &&
                    TunnelControl.isActive(app)
                ) {
                    TunnelControl.disconnect(app)
                }
            }
            ConnectionSchedule.ACTION_RULE -> executeRule(app, intent)
            else -> return
        }
        ConnectionSchedule.reschedule(app)
    }

    private fun executeRule(context: Context, intent: Intent) {
        val ruleId = ConnectionSchedule.ruleIdFrom(intent) ?: return
        val triggerAt = ConnectionSchedule.triggerAtFrom(intent)
        val rule = ScheduleStore(context).loadAll()
            .firstOrNull { it.id == ruleId && it.enabled } ?: return
        val settings = ExperienceSettingsStore(context)
        when (rule.action) {
            ScheduleAction.CONNECT -> {
                // فصل يدوي بعد موعد القاعدة يلغي تنفيذها المتأخر؛
                // القواعد المستقبلية تبقى كما هي
                if (triggerAt > 0L &&
                    settings.lastManualDisconnectAtMs >= triggerAt
                ) {
                    return
                }
                val mode = runCatching { VpnMode.valueOf(rule.modeName) }
                    .getOrNull() ?: return
                when (TunnelControl.connectProfile(context, mode, rule.profileId)) {
                    ConnectResult.STARTED -> Unit
                    ConnectResult.NO_PROFILE -> Unit
                    else -> TunnelControl.notifyTapToConnectProfile(
                        context, mode, rule.profileId,
                        rule.profileName.ifBlank { rule.profileId }
                    )
                }
            }
            ScheduleAction.DISCONNECT -> {
                // اتصال يدوي بعد موعد الفصل يلغي تنفيذه المتأخر
                if (triggerAt > 0L &&
                    settings.lastManualConnectAtMs >= triggerAt
                ) {
                    return
                }
                TunnelControl.disconnect(context)
            }
        }
        ExperienceAlerts.checkAndNotify(context)
    }
}
