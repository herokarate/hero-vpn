package com.auravpn.app.widget

import com.auravpn.app.ui.L10n

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.auravpn.app.R
import com.auravpn.app.vpn.NetworkRulesMonitor
import com.auravpn.app.vpn.TunnelControl
import com.auravpn.app.vpn.TunnelUiState

/**
 * Widget الشاشة الرئيسية: حالة النفق وتشغيل/فصل بلمسة على كامل البطاقة.
 *
 * نفس آلية البلاطة (TunnelControl وآخر بروفايل)؛ عند حاجة إذن VPN أو
 * غياب بروفايل يُفتح التطبيق بإجراء toggle موثق. الحالة تُحدَّث عند
 * اللمسة، وبطلب TunnelControl.refreshSurfaces أثناء حياة العملية،
 * ودورياً كل 30 دقيقة كحد أدنى يسمح به النظام (updatePeriodMillis) —
 * فقد تعرض حالة قديمة إن قُتلت العملية ولم يلمسها المستخدم.
 */
class HeroWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        // إيقاظ مراقب قواعد الشبكة إن قتل النظام العملية
        NetworkRulesMonitor.start(context)
        appWidgetIds.forEach { id ->
            appWidgetManager.updateAppWidget(id, buildViews(context))
        }
    }

    override fun onReceive(context: Context, intent: Intent?) {
        super.onReceive(context, intent)
        if (intent?.action == ACTION_TOGGLE &&
            TunnelControl.isValidToken(
                context, intent.getStringExtra(TunnelControl.EXTRA_TOKEN)
            )
        ) {
            TunnelControl.toggle(context, source = "widget") {
                val open = TunnelControl.openAppIntent(
                    context, TunnelControl.ACTION_TOGGLE, source = "widget"
                )
                runCatching { context.startActivity(open) }
            }
            refreshAll(context)
        }
    }

    companion object {
        const val ACTION_TOGGLE = "com.auravpn.app.widget.TOGGLE"

        /** تحديث كل نسخ الـ Widget بالحالة الحالية. */
        fun refreshAll(context: Context) {
            val appContext = context.applicationContext
            val manager = AppWidgetManager.getInstance(appContext)
            val ids = manager.getAppWidgetIds(
                ComponentName(appContext, HeroWidgetProvider::class.java)
            )
            ids.forEach { id ->
                manager.updateAppWidget(id, buildViews(appContext))
            }
        }

        private fun buildViews(context: Context): RemoteViews {
            val state = TunnelControl.state(context)
            val views = RemoteViews(context.packageName, R.layout.widget_hero)
            views.setTextViewText(
                R.id.widget_status, when (state) {
                    TunnelUiState.CONNECTED -> L10n.t("متصل")
                    TunnelUiState.CONNECTING -> L10n.t("جاري الاتصال…")
                    TunnelUiState.OFF -> L10n.t("غير متصل")
                    TunnelUiState.UNKNOWN_VPN -> L10n.t("VPN آخر نشط")
                }
            )
            views.setTextViewText(
                R.id.widget_hint, when (state) {
                    TunnelUiState.CONNECTED -> L10n.t("اضغط للفصل")
                    TunnelUiState.CONNECTING -> L10n.t("اضغط للإلغاء")
                    TunnelUiState.OFF ->
                        if (TunnelControl.hasLastProfile(context)) {
                            L10n.t("اضغط للاتصال بآخر بروفايل")
                        } else {
                            L10n.t("اضغط لفتح التطبيق واختيار بروفايل")
                        }
                    TunnelUiState.UNKNOWN_VPN -> L10n.t("اضغط لفتح التطبيق")
                }
            )
            views.setInt(
                R.id.widget_status, "setTextColor", when (state) {
                    TunnelUiState.CONNECTED -> COLOR_CONNECTED
                    TunnelUiState.CONNECTING -> COLOR_CONNECTING
                    else -> COLOR_OFF
                }
            )
            val toggleIntent = Intent(context, HeroWidgetProvider::class.java)
                .setAction(ACTION_TOGGLE)
                .putExtra(
                    TunnelControl.EXTRA_TOKEN,
                    TunnelControl.internalToken(context)
                )
            val pending = PendingIntent.getBroadcast(
                context, 73, toggleIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root, pending)
            return views
        }

        // ألوان هوية Hero (AMOLED أسود وسماوي وذهبي ونعناعي)
        private const val COLOR_CONNECTED = 0xFF2EE6A8.toInt()
        private const val COLOR_CONNECTING = 0xFFF5C451.toInt()
        private const val COLOR_OFF = 0xFFEDF4FF.toInt()
    }
}
