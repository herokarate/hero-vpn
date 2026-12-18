package com.auravpn.app.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** سطر واحد في سجل الاتصال الموحد. الرسالة منقّاة قبل الحفظ دائماً. */
data class ConnectionLogEntry(
    val timeMs: Long,
    val mode: String,
    val message: String
)

/** منطق نقي للسجل الموحد: تجميع وحد أقصى وتنسيق وتصدير منقّى. */
object ConnectionLogCore {
    const val MAX_LINES = 300

    fun append(
        current: List<ConnectionLogEntry>,
        entry: ConnectionLogEntry,
        max: Int = MAX_LINES
    ): List<ConnectionLogEntry> {
        val clean = entry.copy(message = LogSanitizer.sanitizeLine(entry.message).trim())
        if (clean.message.isEmpty()) return current
        // لا نكرر نفس السطر حرفياً في نفس الثانية (إعادة محاولات المحركات)
        val last = current.lastOrNull()
        if (last != null && last.mode == clean.mode &&
            last.message == clean.message && clean.timeMs - last.timeMs < 1_000L
        ) return current
        return (current + clean).takeLast(max)
    }

    fun format(entry: ConnectionLogEntry): String {
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(entry.timeMs))
        return "$stamp [${entry.mode}] ${entry.message}"
    }

    private val IPV4 = Regex("""\b(?:\d{1,3}\.){3}\d{1,3}\b""")

    // IPv6 (ومعه MAC) مع استثناء وقت السجل HH:mm:ss صراحة حتى لا
    // يضيع توقيت المراحل؛ بديل :: يلتقط ::1 بلا حد كلمة قبله.
    private val IPV6 = Regex(
        """(?<![0-9A-Fa-f:])(?!\d{1,2}:\d{2}:\d{2}(?![\d:]))""" +
            """\b(?:[0-9a-fA-F]{0,4}:){2,7}[0-9a-fA-F]{0,4}(?:%[a-zA-Z0-9]+)?\b""" +
            """|(?<![0-9A-Fa-f:])::[0-9a-fA-F]{1,4}(?:%[a-zA-Z0-9]+)?\b"""
    )

    // أي اسم مضيف منقط بأي TLD (SNI قد يكون .eg/.de/... لا قائمة ثابتة)
    private val HOSTNAME = Regex(
        """\b(?:[a-zA-Z0-9](?:[a-zA-Z0-9-]*[a-zA-Z0-9])?\.)+[a-zA-Z]{2,}\b"""
    )

    // بريد إلكتروني كامل قبل تقنيع المضيف وحده (يبقى الجزء المحلي)
    private val EMAIL = Regex("""\b[^\s@/:]+@[^\s@/:]+\b""")

    // مستخدم@عنوان بعد تقنيع العنوان: user@*** أو user@***.***.***.***
    private val USER_AT_MASKED = Regex("""\b[^\s@/:]+@(?=\*\*\*)""")

    // مضيف أحادي الاسم قبل بورت: myserver:443 (يبقى البورت للتشخيص).
    // نشترط حرفاً في الاسم حتى لا نمس الوقت أو أرقاماً مثل 12:00.
    private val SINGLE_LABEL_HOST_PORT = Regex(
        """\b(?=[a-zA-Z0-9-]*[a-zA-Z])[a-zA-Z0-9][a-zA-Z0-9-]*(?=:\d{1,5}\b)"""
    )

    /**
     * نص النسخ/المشاركة: تنقية الأسرار + تقنيع عناوين IP وأسماء
     * المضيفين (بأي TLD، ومنها SNI) والبريد والمستخدم@عنوان
     * والمضيف الأحادي قبل بورت، مع إبقاء البروتوكول والبورت
     * والمرحلة والخطأ والوقت مفيدة للتشخيص.
     */
    fun exportText(lines: List<String>): String =
        LogSanitizer.sanitizeLog(lines).joinToString("\n") { line ->
            var out = EMAIL.replace(line, "***")
            out = IPV4.replace(out, "***.***.***.***")
            out = IPV6.replace(out, "***")
            out = HOSTNAME.replace(out, "***")
            out = USER_AT_MASKED.replace(out, "***@")
            out = SINGLE_LABEL_HOST_PORT.replace(out, "***")
            out
        }
}

/**
 * سجل اتصال موحد لكل الأوضاع (TLS-SSH/Xray/OpenVPN/DNS).
 * كل حالات الأنفاق تكتب هنا بجانب سجلها الخاص، فيظهر في مكان واحد
 * بالإعدادات ← التشخيص. آخر [ConnectionLogCore.MAX_LINES] سطر منقّى
 * يُحفظ في SharedPreferences فيبقى بعد إغلاق التطبيق، بلا أي أسرار.
 */
object ConnectionLog {
    var entries by mutableStateOf<List<ConnectionLogEntry>>(emptyList())
        private set

    @Volatile private var prefs: android.content.SharedPreferences? = null
    @Volatile private var loaded = false

    fun init(context: Context) {
        if (loaded) return
        val p = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        val saved = p.getString(KEY_LINES, null)
        if (!saved.isNullOrEmpty() && entries.isEmpty()) {
            entries = saved.lineSequence()
                .filter { it.isNotBlank() }
                .map { ConnectionLogEntry(0L, "", it) }
                .toList()
                .takeLast(ConnectionLogCore.MAX_LINES)
        }
        loaded = true
    }

    fun add(mode: String, message: String) {
        entries = ConnectionLogCore.append(
            entries,
            ConnectionLogEntry(System.currentTimeMillis(), mode, message)
        )
        persist()
    }

    fun clear() {
        entries = emptyList()
        prefs?.edit()?.remove(KEY_LINES)?.apply()
    }

    /** سطور منسقة بترتيب زمني: الوقت ثم الوضع ثم المرحلة/الرسالة. */
    val lines: List<String>
        get() = entries.map { entry ->
            if (entry.mode.isEmpty()) entry.message
            else ConnectionLogCore.format(entry)
        }

    private fun persist() {
        val p = prefs ?: return
        p.edit().putString(KEY_LINES, lines.joinToString("\n")).apply()
    }

    private const val PREFS = "hero_connection_log"
    private const val KEY_LINES = "lines"
}
