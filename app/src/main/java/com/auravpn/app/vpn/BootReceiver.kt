package com.auravpn.app.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import com.auravpn.app.data.AppSettings
import com.auravpn.app.ssh.HeroVpnService

/**
 * اتصال تلقائي عند إقلاع الجهاز إن فعّله المستخدم وكان إذن VPN قائماً.
 *
 * قيود Android الفعلية:
 * - لا يمكن طلب إذن VPN من الخلفية؛ إن لم يكن ممنوحاً مسبقاً
 *   (VpnService.prepare != null) لا نفعل شيئاً بصمت، وعلى المستخدم
 *   فتح التطبيق والاتصال مرة يدوياً لمنح الإذن.
 * - بدء خدمة أمامية من مستقبِل BOOT_COMPLETED مستثنى صراحة من حظر
 *   بدء الخدمات الأمامية من الخلفية (Android 12+)، لذا يعمل وضعا
 *   TLS/SSH وVMess/VLESS عبر HeroVpnService مباشرة.
 * - BOOT_COMPLETED يصل بعد أول فتح لقفل الجهاز، فلا اتصال قبل ذلك
 *   (البروفايلات المشفرة غير متاحة قبله أصلاً).
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val appContext = context.applicationContext
        // الجدولة والتنبيهات تُعاد ضبطها عند الإقلاع وتغيّر الوقت/المنطقة
        // وتحديث التطبيق، بغض النظر عن الاتصال التلقائي عند الإقلاع
        ConnectionSchedule.reschedule(appContext)
        runCatching { ExperienceAlerts.checkAndNotify(appContext) }
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!AppSettings(appContext).autoConnectOnBoot) return
        // إذن VPN غير قائم: لا يمكن طلبه من الخلفية، فلا نفعل شيئاً
        if (VpnService.prepare(appContext) != null) return
        val last = LastConnectionStore(appContext).load() ?: return
        when (last.mode) {
            VpnMode.SSH_TLS -> {
                if (LastConnectionResolver.sshProfile(appContext, last.profileId) != null) {
                    runCatching { HeroVpnService.startSsh(appContext, last.profileId) }
                }
            }
            VpnMode.XRAY -> {
                if (LastConnectionResolver.xrayProfile(appContext, last.profileId) != null) {
                    runCatching { HeroVpnService.startXray(appContext, last.profileId) }
                }
            }
            VpnMode.OPENVPN -> {
                if (LastConnectionResolver.openVpnProfile(appContext, last.profileId) != null) {
                    runCatching { HeroVpnService.startOpenVpn(appContext, last.profileId) }
                }
            }
            VpnMode.DNS_ONLY -> {
                runCatching { HeroVpnService.startDnsOnly(appContext) }
            }
        }
    }
}
