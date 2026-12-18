package com.auravpn.app.data

import com.auravpn.app.ui.L10n

import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** فشل فك النسخة الاحتياطية: كلمة مرور خاطئة أو ملف تالف/معدَّل. */
class BackupDecryptionException(message: String, cause: Throwable? = null) :
    Exception(message, cause)

/**
 * تشفير النسخة الاحتياطية بكلمة مرور المستخدم (تصدير/استيراد البروفايلات).
 *
 * الصيغة (كلها بايتات خام، الأعداد big-endian):
 * ```
 * magic      4B   "HVPK"  (Hero VPN PacKage)
 * version    1B   = 1
 * iterations 4B   عدد تكرارات PBKDF2 المستخدمة فعلياً
 * salt       16B  عشوائي لكل نسخة
 * iv         12B  عشوائي لكل نسخة (GCM nonce)
 * ciphertext ..   AES-256-GCM(plaintext) + وسم مصادقة 128-bit في النهاية
 * ```
 * الترويسة كاملة (magic..iv) تُمرَّر كـ AAD، فأي عبث بها يفشل الفك.
 *
 * اشتقاق المفتاح: PBKDF2-HMAC-SHA256 (RFC 8018) بـ [ITERATIONS] تكراراً،
 * وكلمة المرور تُرمَّز UTF-8. التنفيذ يدوي عبر HmacSHA256 بدل
 * SecretKeyFactory("PBKDF2WithHmacSHA256") لأن الأخيرة غير متاحة قبل
 * Android API 26 (minSdk هنا 24) ولأن ترميز كلمة المرور فيها يختلف بين
 * المنصات؛ النتيجة مطابقة للخوارزمية القياسية (مثبتة بمتجه اختبار RFC).
 *
 * لا تُطبع كلمة المرور ولا النص الأصلي في أي log، ولا تُعدَّل مصفوفة
 * كلمة المرور الممرَّرة (المسؤولية على المستدعي لمسحها بعد الاستخدام).
 */
object BackupCrypto {

    const val FORMAT_VERSION = 1
    const val ITERATIONS = 600_000
    const val SALT_BYTES = 16
    const val IV_BYTES = 12

    private val MAGIC = byteArrayOf(0x48, 0x56, 0x50, 0x4B) // "HVPK"
    private const val HEADER_BYTES = 4 + 1 + 4 + SALT_BYTES + IV_BYTES
    private const val KEY_BYTES = 32 // AES-256
    private const val GCM_TAG_BITS = 128
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    // حدود قبول عند الفك: ترفض ملفاً مُصطنعاً يطلب تكرارات عبثية (DoS)
    // أو ضعيفة، دون كسر نسخ مستقبلية رفعت العدد ضمن حد معقول.
    private const val MIN_ACCEPTED_ITERATIONS = 100_000
    private const val MAX_ACCEPTED_ITERATIONS = 5_000_000

    private val secureRandom = SecureRandom()

    /** هل تبدو البيانات نسخة احتياطية بصيغتنا (magic + version معروف)؟ */
    fun looksLikeBackup(data: ByteArray): Boolean =
        data.size > HEADER_BYTES &&
            MAGIC.indices.all { data[it] == MAGIC[it] } &&
            data[4].toInt() == FORMAT_VERSION

    /**
     * تشفير [plaintext] بكلمة [password]. يرمي IllegalArgumentException
     * إن كانت كلمة المرور فارغة.
     */
    fun encrypt(plaintext: ByteArray, password: CharArray): ByteArray {
        require(password.isNotEmpty()) { L10n.t("كلمة مرور النسخة الاحتياطية فارغة") }
        val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { secureRandom.nextBytes(it) }
        val header = ByteArray(HEADER_BYTES)
        MAGIC.copyInto(header, 0)
        header[4] = FORMAT_VERSION.toByte()
        writeIntBE(header, 5, ITERATIONS)
        salt.copyInto(header, 9)
        iv.copyInto(header, 9 + SALT_BYTES)

        val key = deriveKey(password, salt, ITERATIONS)
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(key, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, iv)
            )
            cipher.updateAAD(header)
            return header + cipher.doFinal(plaintext)
        } finally {
            key.fill(0)
        }
    }

    /**
     * فك نسخة أنتجها [encrypt].
     *
     * @throws IllegalArgumentException إن لم تكن البيانات بصيغة النسخة
     *   الاحتياطية (magic/version/طول/تكرارات غير صالحة) أو كلمة المرور فارغة.
     * @throws BackupDecryptionException إن كانت كلمة المرور خاطئة أو
     *   الملف تالفاً/معدَّلاً (فشل وسم GCM).
     */
    fun decrypt(data: ByteArray, password: CharArray): ByteArray {
        require(password.isNotEmpty()) { L10n.t("كلمة مرور النسخة الاحتياطية فارغة") }
        require(data.size > HEADER_BYTES) { L10n.t("ملف النسخة الاحتياطية قصير أو تالف") }
        require(MAGIC.indices.all { data[it] == MAGIC[it] }) {
            L10n.t("الملف ده مش نسخة احتياطية من Hero VPN")
        }
        val version = data[4].toInt()
        require(version == FORMAT_VERSION) {
            L10n.t("إصدار النسخة الاحتياطية غير مدعوم: $version")
        }
        val iterations = readIntBE(data, 5)
        require(iterations in MIN_ACCEPTED_ITERATIONS..MAX_ACCEPTED_ITERATIONS) {
            L10n.t("ملف النسخة الاحتياطية تالف (عدد تكرارات غير صالح)")
        }
        val salt = data.copyOfRange(9, 9 + SALT_BYTES)
        val iv = data.copyOfRange(9 + SALT_BYTES, HEADER_BYTES)
        val header = data.copyOfRange(0, HEADER_BYTES)
        val ciphertext = data.copyOfRange(HEADER_BYTES, data.size)

        val key = deriveKey(password, salt, iterations)
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, iv)
            )
            cipher.updateAAD(header)
            return cipher.doFinal(ciphertext)
        } catch (e: AEADBadTagException) {
            throw BackupDecryptionException(
                L10n.t("كلمة المرور غلط أو ملف النسخة الاحتياطية تالف"), e
            )
        } finally {
            key.fill(0)
        }
    }

    /**
     * PBKDF2-HMAC-SHA256 (RFC 8018 §5.2)، كلمة المرور UTF-8،
     * ناتج [KEY_BYTES] بايت (كتلة واحدة تكفي لأن طول الناتج = طول الهاش).
     */
    internal fun deriveKey(
        password: CharArray,
        salt: ByteArray,
        iterations: Int,
        keyBytes: Int = KEY_BYTES
    ): ByteArray {
        require(iterations >= 1) { "iterations must be >= 1" }
        val passwordBytes = String(password).toByteArray(Charsets.UTF_8)
        try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(passwordBytes, "HmacSHA256"))
            val hashLen = mac.macLength
            val blocks = (keyBytes + hashLen - 1) / hashLen
            val derived = ByteArray(blocks * hashLen)
            val blockIndex = ByteArray(4)
            for (block in 1..blocks) {
                writeIntBE(blockIndex, 0, block)
                mac.update(salt)
                var u = mac.doFinal(blockIndex)
                val t = u.copyOf()
                repeat(iterations - 1) {
                    u = mac.doFinal(u)
                    for (i in t.indices) t[i] = (t[i].toInt() xor u[i].toInt()).toByte()
                }
                t.copyInto(derived, (block - 1) * hashLen)
                t.fill(0)
                u.fill(0)
            }
            return derived.copyOf(keyBytes)
        } finally {
            passwordBytes.fill(0)
        }
    }

    private fun writeIntBE(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value ushr 24).toByte()
        target[offset + 1] = (value ushr 16).toByte()
        target[offset + 2] = (value ushr 8).toByte()
        target[offset + 3] = value.toByte()
    }

    private fun readIntBE(source: ByteArray, offset: Int): Int =
        ((source[offset].toInt() and 0xFF) shl 24) or
            ((source[offset + 1].toInt() and 0xFF) shl 16) or
            ((source[offset + 2].toInt() and 0xFF) shl 8) or
            (source[offset + 3].toInt() and 0xFF)
}
