package com.auravpn.app

import android.app.Application
import android.content.Intent
import android.os.Process
import com.auravpn.app.data.AppSettings
import com.auravpn.app.data.ConnectionLog
import com.auravpn.app.data.CrashGuardCore
import com.auravpn.app.data.CrashRecordStore
import com.auravpn.app.ui.L10n
import kotlin.system.exitProcess

/**
 * نقطة بدء العملية كلها (واجهة وخدمة VPN معاً):
 * - تهيئة اللغة والسجل الموحد حتى تعمل رسائل الخدمة بلغة المستخدم
 *   حتى لو أعاد النظام تشغيل العملية للخدمة وحدها.
 * - حماية من الانهيار: أي استثناء غير ملتقط يُسجَّل منقّى في سجل
 *   الاتصال، ثم تُعاد إعادة تشغيل الواجهة لشاشة آمنة مع تنبيه
 *   واضح، بدل قفل صامت. إن تكررت الانهيارات بسرعة (حلقة) لا
 *   نعيد التشغيل ونترك معالج النظام، ويظهر التنبيه عند الفتح التالي.
 *   لا يُبتلع أي خطأ بصمت: السجل والتنبيه دائماً.
 */
class HeroApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        runCatching { L10n.init(this, AppSettings(this).language) }
        runCatching { migrateRemovedWireGuard() }
        ConnectionLog.init(this)
        installCrashGuard()
        // حزمة Shizuku الاختيارية تحتاج مراقب شبكة حياً إن فُعّلت
        runCatching {
            if (AppSettings(this).shizukuPack.needsMonitor) {
                com.auravpn.app.vpn.NetworkRulesMonitor.start(this)
            }
        }
    }

    /**
     * ترحيل 1.15.0: أُزيل WireGuard وAmneziaWG نهائياً. عند أول تشغيل
     * بعد الترقية نمسح خانة الـ config المستورد المشفرة ومفتاحها من
     * Keystore (لا نترك سراً يتيماً بلا واجهة)، ونصفّر أي اتصال
     * مطلوب/أخير كان بأحد الوضعين حتى لا تُستعاد محاولة ميتة.
     * باقي البروفايلات والإعدادات لا تُمسّ.
     */
    private fun migrateRemovedWireGuard() {
        val prefs = getSharedPreferences("hero_migration", MODE_PRIVATE)
        if (prefs.getBoolean("wg_removed_1150", false)) return
        check(
            getSharedPreferences("imported_config", MODE_PRIVATE)
                .edit().clear().commit()
        ) { "imported config clear failed" }
        val keyStore = java.security.KeyStore.getInstance("AndroidKeyStore")
            .apply { load(null) }
        if (keyStore.containsAlias("aura_imported_config_key")) {
            keyStore.deleteEntry("aura_imported_config_key")
        }
        check(!keyStore.containsAlias("aura_imported_config_key")) {
            "imported config key delete failed"
        }
        val desired = com.auravpn.app.data.DesiredConnectionStore(this)
        val desiredMode = desired.load()?.mode
        if (desiredMode == "wireguard" || desiredMode == "amneziawg") {
            desired.clear()
        }
        val lastPrefs = getSharedPreferences("last_connection", MODE_PRIVATE)
        if (lastPrefs.getString("mode", null) == "WIREGUARD") {
            check(lastPrefs.edit().clear().commit()) {
                "last connection clear failed"
            }
        }
        // لا جدولة ولا بيانات وصفية ولا اختصار مثبت لوضع لم يعد موجوداً
        com.auravpn.app.data.ScheduleStore(this).deleteForMode("WIREGUARD")
        com.auravpn.app.data.ProfileMetaStore(this).clearMode("WIREGUARD")
        com.auravpn.app.vpn.ProfileShortcuts
            .disablePinnedForMode(this, "WIREGUARD")
        // علم الإتمام أخيراً وبـ commit: أي فشل قبله يعيد الترحيل
        // عند الفتح التالي بدل ترك سر يتيم مع علم «تم»
        check(
            prefs.edit().putBoolean("wg_removed_1150", true).commit()
        ) { "migration flag commit failed" }
    }

    private fun installCrashGuard() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            val shouldRestart = runCatching {
                ConnectionLog.init(this)
                ConnectionLog.add(
                    "استقرار",
                    CrashGuardCore.formatCrash(thread.name, error)
                )
                CrashRecordStore(this).recordAndShouldRestart()
            }.getOrDefault(false)
            if (shouldRestart) {
                runCatching {
                    val intent = Intent(this, MainActivity::class.java)
                        .addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_CLEAR_TASK
                        )
                        .putExtra(EXTRA_CRASH_RECOVERED, true)
                    startActivity(intent)
                }
                Process.killProcess(Process.myPid())
                exitProcess(0)
            } else {
                // حلقة انهيارات أو فشل التسجيل نفسه: معالج النظام
                // كما هو، والتنبيه المعلّق يظهر عند الفتح التالي
                previous?.uncaughtException(thread, error)
                    ?: run {
                        Process.killProcess(Process.myPid())
                        exitProcess(1)
                    }
            }
        }
    }

    companion object {
        const val EXTRA_CRASH_RECOVERED = "com.auravpn.app.extra.CRASH_RECOVERED"
    }
}
