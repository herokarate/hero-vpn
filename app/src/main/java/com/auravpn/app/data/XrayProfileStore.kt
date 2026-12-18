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
 * تخزين بروفايلات VMess/VLESS (Xray) محلياً فقط، مشفّرة بـ AES-GCM
 * بمفتاح داخل Android Keystore. البروفايلات تحتوي أسراراً،
 * فلا تُطبع في أي log أبداً.
 */
class XrayProfileStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadAll(): List<XrayProfile> = synchronized(LOCK) { loadAllLocked() }

    private fun loadAllLocked(): List<XrayProfile> {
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
            // كل بروفايل JSON في سطر مستقل (toJson لا يحتوي أسطراً خاماً)
            text.lineSequence()
                .filter { it.isNotBlank() }
                .map { line -> XrayProfile.parse(line) }
                .toList()
        } catch (e: IllegalStateException) {
            throw e
        } catch (e: Exception) {
            throw IllegalStateException(
                L10n.t("بيانات البروفايلات المحفوظة تالفة؛ لم تُحذف ولم تُستبدل."), e
            )
        }
    }

    fun saveAll(profiles: List<XrayProfile>) = synchronized(LOCK) { saveAllLocked(profiles) }

    private fun saveAllLocked(profiles: List<XrayProfile>) {
        if (profiles.isEmpty()) {
            check(prefs.edit().clear().commit()) { L10n.t("تعذر حفظ البروفايلات.") }
            return
        }
        val text = profiles.joinToString("\n") { it.toJson() }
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

    /** إضافة أو استبدال بروفايل بنفس المعرّف، وإرجاع القائمة الجديدة. */
    fun upsert(profile: XrayProfile): List<XrayProfile> = synchronized(LOCK) { upsertLocked(profile) }

    private fun upsertLocked(profile: XrayProfile): List<XrayProfile> {
        profile.validate()
        val list = loadAll().toMutableList()
        val idx = list.indexOfFirst { it.id == profile.id }
        if (idx >= 0) list[idx] = profile else list.add(profile)
        saveAll(list)
        return list
    }

    fun delete(id: String): List<XrayProfile> = synchronized(LOCK) { deleteLocked(id) }

    private fun deleteLocked(id: String): List<XrayProfile> {
        val list = loadAll().filterNot { it.id == id }
        saveAll(list)
        return list
    }

    fun deleteByIds(ids: Set<String>): List<XrayProfile> = synchronized(LOCK) { deleteByIdsLocked(ids) }

    private fun deleteByIdsLocked(ids: Set<String>): List<XrayProfile> {
        if (ids.isEmpty()) return loadAll()
        val list = loadAll().filterNot { it.id in ids }
        saveAll(list)
        return list
    }

    /**
     * استبدال مجموعة بروفايلات (تحديث اشتراك) بحفظ واحد: تُحذف
     * البروفايلات ذات المعرّفات القديمة فقط — بروفايلات المستخدم
     * اليدوية لا تُمس — وتُدرج الجديدة مكان أول محذوف حتى يثبت
     * ترتيب القائمة. المعرّفات الجديدة قد تعيد استخدام قديمة
     * (نفس الرابط) للحفاظ على الاختيار الحالي.
     */
    fun replaceByIds(oldIds: Set<String>, newProfiles: List<XrayProfile>): List<XrayProfile> =
        synchronized(LOCK) { replaceByIdsLocked(oldIds, newProfiles) }

    private fun replaceByIdsLocked(oldIds: Set<String>, newProfiles: List<XrayProfile>): List<XrayProfile> {
        newProfiles.forEach { it.validate() }
        require(newProfiles.map { it.id }.distinct().size == newProfiles.size) {
            L10n.t("معرّفات البروفايلات الجديدة مكررة")
        }
        val current = loadAll()
        val insertAt = current.indexOfFirst { it.id in oldIds }
            .let { if (it < 0) current.count { p -> p.id !in oldIds } else it }
        val kept = current.filterNot { it.id in oldIds }
        // أي معرّف جديد يصادف بروفايلاً باقياً (خارج المجموعة) يُستبدل لا يُكرَّر
        val newIds = newProfiles.map { it.id }.toSet()
        val base = kept.filterNot { it.id in newIds }
        val position = insertAt.coerceIn(0, base.size)
        val list = base.toMutableList().apply { addAll(position, newProfiles) }
        saveAll(list)
        return list
    }

    fun byId(id: String): XrayProfile? = loadAll().firstOrNull { it.id == id }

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
        private const val PREFS_NAME = "xray_profiles"
        private const val KEY_IV = "iv"
        private const val KEY_DATA = "data"
        private const val KEY_ALIAS = "hero_xray_profiles_key"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}
