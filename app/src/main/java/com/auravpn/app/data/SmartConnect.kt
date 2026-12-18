package com.auravpn.app.data

import com.auravpn.app.ui.L10n

import android.content.Context
import java.net.InetSocketAddress
import java.net.Socket

/**
 * الاتصال الذكي: اختبار بروفايلات المستخدم عبر الأوضاع الثلاثة بقياس
 * زمن اتصال TCP خفيف، ثم الاتصال بالأفضل والتبديل التلقائي للتالي
 * عند الفشل أو سقوط النفق، بحد محاولات.
 *
 * هذا الملف منطق نقي قابل للاختبار (الترتيب وخطة الـ failover) زائد
 * قياس TCP حاجب وحفظ إعداد التشغيل/الإيقاف في SharedPreferences خاصة
 * (لا يلمس AppSettings). لا يحتوي أي سر: المرشح يحمل الاسم والعنوان
 * والمنفذ فقط لغرض القياس، ولا يُسجَّل العنوان في أي سجل أو واجهة —
 * الظاهر للمستخدم هو اسم البروفايل ونوعه وزمنه فقط.
 */

/** وضع المرشح في الاتصال الذكي (يقابل أوضاع التطبيق الثلاثة). */
enum class SmartKind(val label: String) {
    SSH_TLS("TLS/SSH"),
    XRAY("Xray"),
    OPENVPN("OpenVPN")
}

/**
 * مرشح اتصال ذكي: بروفايل واحد من بروفايلات المستخدم.
 * [host]/[port] لغرض قياس TCP فقط ولا يظهران في الواجهة أو السجل.
 * [probeable] false لمرشح UDP (OpenVPN UDP مثلاً): لا يُقاس بصدق
 * باتصال TCP (كما في Diagnostics)، فيدخل الترتيب في
 * طبقة وسطى: بعد القابلين للوصول وقبل المتعذر الوصول إليهم.
 */
data class SmartCandidate(
    val id: String,
    val name: String,
    val kind: SmartKind,
    val host: String,
    val port: Int,
    val probeable: Boolean = true
) {
    /** مفتاح فريد عبر الأوضاع (المعرّفات قد تتكرر بين المخازن). */
    val key: String get() = "${kind.name}:$id"
}

/** نتيجة اختبار مرشح واحد: زمن TCP بالمللي ثانية، أو null عند التعذر/عدم القياس. */
data class SmartProbeResult(
    val candidate: SmartCandidate,
    val latencyMs: Long?
) {
    /** وصل القياس فعلاً إلى السيرفر. */
    val reachable: Boolean get() = latencyMs != null

    /**
     * طبقة الترتيب: 0 قابل للوصول (يُرتَّب بالزمن)،
     * 1 غير قابل للقياس بـ TCP ‏(UDP)،
     * 2 تعذر الوصول إليه في القياس.
     */
    val tier: Int
        get() = when {
            latencyMs != null -> 0
            !candidate.probeable -> 1
            else -> 2
        }
}

object SmartConnect {

    /** أقصى عدد محاولات اتصال في جلسة اتصال ذكي واحدة (failover شاملاً). */
    const val MAX_ATTEMPTS = 4

    /** مهلة قياس TCP الواحد: قصيرة حتى لا يطول الاختبار. */
    const val PROBE_TIMEOUT_MS = 2_500

    /** توازي القياس المحدود. */
    const val MAX_PARALLEL_PROBES = 4

    /** أقصى مرشحين يُختبرون في الجلسة الواحدة (حماية من قوائم ضخمة). */
    const val MAX_CANDIDATES = 20

    /** مهلة انتظار تأكيد اتصال مرشح قبل اعتباره فاشلاً والتبديل للتالي. */
    const val CONNECT_TIMEOUT_MS = 45_000L

    /**
     * فترة سماح بعد بدء محاولة مرشح قبل اعتماد حالة ERROR:
     * حالة الخطأ قد تكون بقايا المحاولة السابقة لم تُصفَّر بعد
     * لأن بدء الخدمة غير متزامن.
     */
    const val ERROR_GRACE_MS = 4_000L

    /**
     * تجهيز قائمة المرشحين: إزالة التكرار (نفس الوضع والمعرّف)
     * وتجاهل المعرّفات الفارغة، مع حد أقصى للعدد.
     */
    fun prepareCandidates(candidates: List<SmartCandidate>): List<SmartCandidate> =
        candidates
            .filter { it.id.isNotBlank() }
            .distinctBy { it.key }
            .take(MAX_CANDIDATES)

    /**
     * ترتيب نتائج الاختبار من الأفضل: القابل للوصول أولاً بزمن
     * تصاعدي، ثم غير القابل للقياس ‏(UDP)، ثم المتعذر الوصول
     * إليه. عند تساوي الطبقة والزمن يُحسم بالاسم ثم المفتاح حتى
     * يكون الترتيب ثابتاً وقابلاً للاختبار.
     */
    fun rank(results: List<SmartProbeResult>): List<SmartProbeResult> =
        results.sortedWith(
            compareBy<SmartProbeResult> { it.tier }
                .thenBy { it.latencyMs ?: Long.MAX_VALUE }
                .thenBy { it.candidate.name.lowercase() }
                .thenBy { it.candidate.key }
        )

    /** أفضل نتيجة بعد الترتيب، أو null إن لم توجد نتائج. */
    fun best(results: List<SmartProbeResult>): SmartProbeResult? =
        rank(results).firstOrNull()

    /**
     * خطة الـ failover من نتائج مرتبة: المرشحون القابلون للوصول
     * وغير القابلين للقياس أولاً، بحد [maxAttempts]. إن تعذر الوصول
     * إلى الجميع في القياس تُجرَّب أفضلهم ترتيباً على أي حال (قد
     * يكون القياس فشل لسبب عابر)، بنفس الحد.
     */
    fun failoverPlan(
        ranked: List<SmartProbeResult>,
        maxAttempts: Int = MAX_ATTEMPTS
    ): List<SmartCandidate> {
        if (maxAttempts <= 0) return emptyList()
        val viable = ranked.filter { it.tier < 2 }
        val source = if (viable.isNotEmpty()) viable else ranked
        return source.take(maxAttempts).map { it.candidate }
    }

    /** نص زمن النتيجة كما يظهر في الواجهة (اسم/زمن فقط، دون عنوان). */
    fun latencyLabel(result: SmartProbeResult): String = when {
        result.latencyMs != null -> L10n.t("${result.latencyMs} مللي ثانية")
        !result.candidate.probeable -> L10n.t("UDP — بدون قياس TCP")
        else -> L10n.t("تعذر الوصول")
    }
}

/**
 * جلسة failover نقية: تتتبع المرشح الحالي وعدد المحاولات المستهلكة
 * من الخطة. الـ ViewModel يملك التنفيذ الفعلي (الاتصال والمراقبة)،
 * وهذه الفئة تقرر فقط من التالي ومتى تنتهي المحاولات.
 */
class SmartFailoverSession(plan: List<SmartCandidate>) {

    private val candidates: List<SmartCandidate> = plan.toList()

    /** فهرس المرشح الحالي في الخطة، أو -1 قبل البدء/بعد الانتهاء. */
    var index: Int = -1
        private set

    val size: Int get() = candidates.size

    /** معرّفات كل المرشحين (لنسيان المؤقتات عند انتهاء السلسلة). */
    fun candidateIds(): List<String> = candidates.map { it.id }

    /** عدد المحاولات المستهلكة حتى الآن (شاملاً الحالية). */
    val attemptsUsed: Int get() = if (index < 0) 0 else index + 1

    val current: SmartCandidate? get() = candidates.getOrNull(index)

    /** هل تبقّى مرشح تالٍ في الخطة؟ */
    val hasNext: Boolean get() = index + 1 < candidates.size

    /** هل استُهلكت كل المحاولات؟ */
    val exhausted: Boolean get() = candidates.isEmpty() || !hasNext && index >= 0

    /** بدء الجلسة: يُرجع أول مرشح أو null إن كانت الخطة فارغة. */
    fun start(): SmartCandidate? {
        index = if (candidates.isEmpty()) -1 else 0
        return current
    }

    /** التبديل للمرشح التالي، أو null عند انتهاء المحاولات. */
    fun advance(): SmartCandidate? {
        if (!hasNext) return null
        index += 1
        return current
    }
}

/**
 * قياس زمن اتصال TCP واحد خفيف: فتح اتصال فارغ وإغلاقه فوراً،
 * دون إرسال أي بيانات أو بيانات اعتماد. حاجب — يُستدعى من خيط خلفي.
 * يُرجع الزمن بالمللي ثانية أو null عند الفشل/المهلة/عنوان غير صالح.
 */
object SmartProbe {

    fun tcpLatencyBlocking(
        host: String,
        port: Int,
        timeoutMs: Int = SmartConnect.PROBE_TIMEOUT_MS
    ): Long? {
        if (host.isBlank() || host.any { it.isWhitespace() } || port !in 1..65535) {
            return null
        }
        val startedAt = System.nanoTime()
        val ok = runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
            }
        }.isSuccess
        if (!ok) return null
        return ((System.nanoTime() - startedAt) / 1_000_000L).coerceAtLeast(0L)
    }
}

/**
 * إعداد تشغيل/إيقاف الاتصال الذكي في SharedPreferences خاصة به،
 * مستقلاً عن AppSettings. لا أسرار هنا (قيمة منطقية واحدة).
 */
class SmartConnectPrefs(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_ENABLED, value).apply()
        }

    companion object {
        private const val PREFS_NAME = "smart_connect"
        private const val KEY_ENABLED = "enabled"
    }
}
