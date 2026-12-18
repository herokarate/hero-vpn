package com.auravpn.app.data

import android.content.Context
import java.io.File
import java.security.KeyStore

/**
 * تنفيذ الفحص الذاتي السريع عند فتح التطبيق (في خيط خلفي):
 * فكّ كل مخازن البروفايلات المشفرة، وجود المكتبات الأصلية وسلامة
 * توقيعها، وتوفر Android Keystore. لا صلاحيات جديدة ولا شبكة،
 * والنتيجة رسائل عربية جاهزة من [SelfCheckCore] أو قائمة فارغة.
 */
object SelfCheckRunner {

    // أسماء SharedPreferences للمخازن المشفرة (نفس قيم كل Store)؛
    // وجود بيانات خام مع صفر بروفايلات مفكوكة يعني تلفاً يستحق تنبيهاً
    private val STORES = listOf(
        Triple("TLS/SSH", "ssh_profiles") { c: Context ->
            SshProfileStore(c).loadAll().size
        },
        Triple("Xray", "xray_profiles") { c: Context ->
            XrayProfileStore(c).loadAll().size
        },
        Triple("OpenVPN", "openvpn_profiles") { c: Context ->
            OpenVpnProfileStore(c).loadAll().size
        },
        Triple("الاشتراكات", "xray_subscriptions") { c: Context ->
            SubscriptionStore(c).loadAll().size
        }
    )

    fun run(context: Context): List<String> {
        val appContext = context.applicationContext
        val checks = STORES.map { (label, prefsName, load) ->
            val hasData = runCatching {
                appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
                    .getString("data", null)?.isNotBlank() == true
            }.getOrDefault(false)
            StoreCheck(
                label = label,
                hasStoredData = hasData,
                loadedCount = runCatching { load(appContext) }.getOrNull()
            )
        }
        return SelfCheckCore.issues(
            stores = checks,
            nativeLibsPresent = nativeLibsPresent(appContext),
            keyStoreAvailable = keyStoreAvailable()
        )
    }

    /**
     * أسماء المكتبات الأصلية الموجودة بتوقيع ELF سليم في مجلد
     * مكتبات التطبيق، أو null إن تعذّر قراءة المجلد أصلاً
     * (بعض طرق التثبيت لا تستخرجها) فلا ننبّه زوراً.
     */
    private fun nativeLibsPresent(context: Context): Set<String>? {
        val dir = context.applicationInfo.nativeLibraryDir ?: return null
        val files = runCatching { File(dir).listFiles() }.getOrNull() ?: return null
        if (files.isEmpty()) return null
        return files.filter { file ->
            file.isFile && file.length() > 0 && runCatching {
                file.inputStream().use { input ->
                    val head = ByteArray(4)
                    input.read(head) == 4 && SelfCheckCore.isElfHeader(head)
                }
            }.getOrDefault(false)
        }.map { it.name }.toSet()
    }

    private fun keyStoreAvailable(): Boolean = runCatching {
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        true
    }.getOrDefault(false)
}
