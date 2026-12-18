package com.auravpn.app.data

import com.auravpn.app.ui.L10n

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * تخزين اشتراكات Xray محلياً فقط، مشفّرة بـ AES-GCM بمفتاح داخل
 * Android Keystore — نفس أسلوب XrayProfileStore. رابط الاشتراك سرّ:
 * لا يُطبع في أي log ولا يظهر في الواجهة بعد الحفظ.
 */
class SubscriptionStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadAll(): List<Subscription> = synchronized(LOCK) { loadAllLocked() }

    private fun loadAllLocked(): List<Subscription> {
        val ivB64 = prefs.getString(KEY_IV, null)
        val dataB64 = prefs.getString(KEY_DATA, null)
        if (ivB64 == null && dataB64 == null) return emptyList()
        if (ivB64 == null || dataB64 == null) {
            throw IllegalStateException(L10n.t("بيانات البروفايلات المحفوظة تالفة؛ لم تُحذف ولم تُستبدل."))
        }
        return try {
            val key = loadKey() ?: throw IllegalStateException(L10n.t("مفتاح فك تشفير البروفايلات غير موجود؛ البيانات لم تُحذف."))
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                key,
                GCMParameterSpec(GCM_TAG_BITS, Base64.decode(ivB64, Base64.NO_WRAP))
            )
            val text = String(
                cipher.doFinal(Base64.decode(dataB64, Base64.NO_WRAP)),
                Charsets.UTF_8
            )
            // كل اشتراك JSON في سطر مستقل (toJson لا يحتوي أسطراً خاماً)
            text.lineSequence()
                .filter { it.isNotBlank() }
                .mapNotNull { line ->
                    runCatching { Subscription.parse(line) }.getOrNull()
                }
                .toList()
        } catch (e: IllegalStateException) {
            throw e
        } catch (e: Exception) {
            throw IllegalStateException(
                L10n.t("بيانات البروفايلات المحفوظة تالفة؛ لم تُحذف ولم تُستبدل."), e
            )
        }
    }

    fun saveAll(subscriptions: List<Subscription>) = synchronized(LOCK) { saveAllLocked(subscriptions) }

    private fun saveAllLocked(subscriptions: List<Subscription>) {
        if (subscriptions.isEmpty()) {
            check(prefs.edit().clear().commit()) { L10n.t("تعذر حفظ البروفايلات.") }
            return
        }
        val text = subscriptions.joinToString("\n") { it.toJson() }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        prefs.edit()
            .putString(KEY_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString(
                KEY_DATA,
                Base64.encodeToString(
                    cipher.doFinal(text.toByteArray(Charsets.UTF_8)),
                    Base64.NO_WRAP
                )
            )
            .commit().also { ok -> check(ok) { L10n.t("تعذر حفظ البروفايلات.") } }
    }

    /** إضافة أو استبدال اشتراك بنفس المعرّف، وإرجاع القائمة الجديدة. */
    fun upsert(subscription: Subscription): List<Subscription> = synchronized(LOCK) { upsertLocked(subscription) }

    private fun upsertLocked(subscription: Subscription): List<Subscription> {
        subscription.validate()
        val list = loadAll().toMutableList()
        val idx = list.indexOfFirst { it.id == subscription.id }
        if (idx >= 0) list[idx] = subscription else list.add(subscription)
        saveAll(list)
        return list
    }

    fun delete(id: String): List<Subscription> = synchronized(LOCK) { deleteLocked(id) }

    private fun deleteLocked(id: String): List<Subscription> {
        val list = loadAll().filterNot { it.id == id }
        saveAll(list)
        return list
    }

    fun byId(id: String): Subscription? = loadAll().firstOrNull { it.id == id }

    private fun loadKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
    }

    private fun getOrCreateKey(): SecretKey {
        loadKey()?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    companion object {
        private val LOCK = Any()
        private const val PREFS_NAME = "xray_subscriptions"
        private const val KEY_IV = "iv"
        private const val KEY_DATA = "data"
        private const val KEY_ALIAS = "hero_xray_subscriptions_key"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}
