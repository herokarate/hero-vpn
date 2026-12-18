package com.auravpn.app.vpn

import com.auravpn.app.ui.L10n

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * قياس سرعة الاتصال الحالي (بينج + تنزيل + رفع) عبر HTTPS.
 *
 * نقطة القياس المختارة: خدمة Cloudflare العامة لقياس السرعة
 * (speed.cloudflare.com) — نقاط __down و__up نفسها التي يستخدمها
 * موقعهم الرسمي. لماذا هي:
 * - عامة وبلا مفتاح ولا حساب ولا بيانات اعتماد، فلا شيء يُسرَّب.
 * - شبكة anycast عالمية، فالقياس يذهب لأقرب حافة Cloudflare
 *   من مخرج النفق، وهو ما يهم المستخدم فعلياً (سرعته للإنترنت
 *   عبر النفق) لا سرعته لخادم VPN وحده.
 * - __down?bytes=N يولّد N بايت عند الطلب و__up يستقبل جسماً
 *   بأي حجم، فيمكن ضبط حجم القياس بدقة دون ملفات ثابتة.
 *
 * حدود صريحة (يجب أن تظهر للمستخدم باختصار):
 * - القياس لاتصال واحد (stream واحد)؛ على وصلات سريعة جداً أو
 *   زمن استجابة عالٍ قد يقلّ الرقم عن سعة الخط الحقيقية التي
 *   تحتاج اتصالات متوازية لتشبيعها. هو «سرعة اتصال واحد نموذجية».
 * - النتيجة لأقرب حافة Cloudflare من مخرج النفق، لا لخادم
 *   البروفايل نفسه، وتتأثر بازدحام الحافة والمسار إليها.
 * - يستهلك بيانات فعلية بحجم القياس (افتراضياً ~15MB مجموعاً)؛
 *   على بيانات خلوية محدودة يجب تنبيه المستخدم قبل البدء.
 * - بعض الشبكات/المزودين قد يحجبون أو يبطئون هذه النقاط؛
 *   الفشل هنا لا يعني أن النفق ميت (فحص IP/Ping في Diagnostics
 *   هو الحكم على حياة النفق).
 * - البينج هنا زمن طلب HTTPS صغير كامل (TCP+TLS بعد إحماء)،
 *   لا ICMP ping؛ أعلى عادة من بينج الشبكة الخام.
 * - الخدمة ترى IP مخرج النفق ووقت القياس وحجمه فقط، كأي طلب
 *   HTTPS؛ لا تُرسَل أي بيانات اعتماد ولا أي جزء من بروفايل.
 *
 * البنية: حسابات نقية في [SpeedTestMath] قابلة للاختبار، وتنفيذ
 * شبكي في [SpeedTester] على خيوط خلفية مخصصة، قابل للإلغاء
 * بإلغاء الـ coroutine فوراً من جهة المستدعي، ويبلّغ
 * التقدم عبر callback. لا يعتمد على أي حالة نفق داخلية: يقيس
 * مسار التطبيق الحالي، فإن كان النفق قائماً قاس عبره (ما لم
 * يُستثنَ التطبيق بـ Split Tunneling، وعندها يقيس خارج النفق).
 */

/** مرحلة القياس الحالية كما تظهر في الواجهة. */
enum class SpeedPhase(val label: String) {
    PING(L10n.t("قياس البينج")),
    DOWNLOAD(L10n.t("قياس التنزيل")),
    UPLOAD(L10n.t("قياس الرفع")),
    DONE(L10n.t("اكتمل القياس"))
}

/**
 * ضبط القياس. الأحجام الافتراضية توازن الدقة واستهلاك البيانات:
 * تنزيل 10MB ورفع 5MB يكفيان لاستقرار الرقم على وصلات متوسطة
 * دون حرق باقة المستخدم. [baseUrl] قابل للحقن للاختبار على
 * loopback فقط؛ الإنتاج يستخدم Cloudflare دائماً.
 */
data class SpeedTestConfig(
    val downloadBytes: Long = 10_000_000L,
    val uploadBytes: Long = 5_000_000L,
    val pingAttempts: Int = 5,
    val connectTimeoutMs: Int = 10_000,
    val readTimeoutMs: Int = 15_000,
    val baseUrl: String = DEFAULT_BASE_URL
) {
    init {
        require(downloadBytes > 0L) { L10n.t("حجم التنزيل يجب أن يكون موجباً") }
        require(uploadBytes > 0L) { L10n.t("حجم الرفع يجب أن يكون موجباً") }
        require(pingAttempts in 1..20) { L10n.t("محاولات البينج بين 1 و20") }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://speed.cloudflare.com"
    }
}

/** بلاغ تقدم لحظي أثناء القياس (يصل من خيط خلفي؛ الواجهة تنقله لحالتها). */
data class SpeedTestProgress(
    val phase: SpeedPhase,
    val bytesDone: Long,
    val bytesTotal: Long,
    /** السرعة اللحظية حتى الآن بالميجابت/ثانية، أو null في مرحلة البينج. */
    val currentMbps: Double?
) {
    /** نسبة اكتمال المرحلة 0..1، أو null إن لم يكن لها حجم معروف. */
    val fraction: Double?
        get() = SpeedTestMath.progressFraction(bytesDone, bytesTotal)
}

/** إحصائيات بينج من عينات ناجحة وفاشلة. */
data class PingStats(
    val attempts: Int,
    val successes: Int,
    val minMs: Long?,
    val medianMs: Long?,
    val averageMs: Double?,
    /** متوسط الفرق المطلق بين عينات متتالية (استقرار الزمن). */
    val jitterMs: Double?
) {
    val lossPercent: Double
        get() = if (attempts == 0) 0.0
        else (attempts - successes) * 100.0 / attempts
}

/** نتيجة قياس كاملة. الحقول null تعني أن مرحلتها فشلت/لم تُطلب. */
data class SpeedTestResult(
    val ping: PingStats?,
    val downloadMbps: Double?,
    val uploadMbps: Double?,
    val downloadedBytes: Long,
    val uploadedBytes: Long,
    val durationMs: Long
)

/** فشل قياس برسالة عربية آمنة للعرض (بلا عناوين ولا تفاصيل داخلية). */
class SpeedTestException(message: String, cause: Throwable? = null) :
    Exception(message, cause)

/** حسابات القياس النقية: تحويلات وإحصائيات وتنسيق، بلا أي شبكة. */
object SpeedTestMath {

    /** سرعة بالميجابت/ثانية من بايتات وزمن. زمن صفر/سالب = 0. */
    fun mbps(bytes: Long, elapsedMs: Long): Double {
        if (bytes <= 0L || elapsedMs <= 0L) return 0.0
        return bytes * 8.0 / (elapsedMs / 1000.0) / 1_000_000.0
    }

    /** وسيط قيم، أو null لقائمة فارغة. */
    fun median(values: List<Long>): Long? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[middle]
        } else {
            (sorted[middle - 1] + sorted[middle]) / 2
        }
    }

    /** متوسط حسابي، أو null لقائمة فارغة. */
    fun average(values: List<Long>): Double? =
        if (values.isEmpty()) null else values.average()

    /**
     * اهتزاز الزمن (jitter): متوسط الفرق المطلق بين كل عينتين
     * متتاليتين بترتيب وصولهما، أو null إن قلّت العينات عن اثنتين.
     */
    fun jitterMs(samplesInOrder: List<Long>): Double? {
        if (samplesInOrder.size < 2) return null
        val diffs = samplesInOrder.zipWithNext { a, b -> kotlin.math.abs(b - a) }
        return diffs.average()
    }

    /**
     * تلخيص عينات بينج: null في القائمة = محاولة فاشلة.
     * الإحصائيات من الناجحة فقط، والفقد من العدد الكلي.
     */
    fun summarizePing(samples: List<Long?>): PingStats {
        val successes = samples.filterNotNull()
        return PingStats(
            attempts = samples.size,
            successes = successes.size,
            minMs = successes.minOrNull(),
            medianMs = median(successes),
            averageMs = average(successes),
            jitterMs = jitterMs(successes)
        )
    }

    /** نسبة تقدم 0..1، أو null إن كان الإجمالي غير معروف/صفراً. */
    fun progressFraction(bytesDone: Long, bytesTotal: Long): Double? {
        if (bytesTotal <= 0L) return null
        return (bytesDone.toDouble() / bytesTotal).coerceIn(0.0, 1.0)
    }

    /**
     * حجم قياس مقترح لمرحلة تالية بناءً على سرعة مقاسة، حتى
     * يدوم القياس نحو [targetDurationSec] ثوانٍ دون إفراط:
     * مقيد بين 1MB و100MB. مفيد لو أرادت الواجهة قياساً تكيفياً.
     */
    fun suggestedBytesFor(
        measuredMbps: Double,
        targetDurationSec: Double = 5.0
    ): Long {
        if (measuredMbps <= 0.0 || targetDurationSec <= 0.0) return 1_000_000L
        val bytes = (measuredMbps * 1_000_000.0 / 8.0 * targetDurationSec).toLong()
        return bytes.coerceIn(1_000_000L, 100_000_000L)
    }

    /** تنسيق سرعة للعرض: «12.4 Mbps» أو «850 Kbps» للبطيئة. */
    fun formatMbps(mbps: Double?): String = when {
        mbps == null -> "—"
        mbps >= 1.0 -> "%.1f Mbps".format(mbps)
        mbps > 0.0 -> "%.0f Kbps".format(mbps * 1000.0)
        else -> "0 Mbps"
    }

    /** تنسيق حجم بيانات للعرض بالعربية (بايت/KB/MB/GB). */
    fun formatBytes(bytes: Long): String = when {
        bytes < 1_000L -> L10n.t("$bytes بايت")
        bytes < 1_000_000L -> "%.1f KB".format(bytes / 1_000.0)
        bytes < 1_000_000_000L -> "%.1f MB".format(bytes / 1_000_000.0)
        else -> "%.2f GB".format(bytes / 1_000_000_000.0)
    }
}

/**
 * منفّذ قياس السرعة. كل دالة suspend تعمل على خيط خلفي مخصص
 * وتحترم إلغاء الـ coroutine فوراً من جهة المستدعي مع فصل
 * الاتصال الجاري كأفضل جهد، فلا يبقى قياس «شبح» يستهلك
 * بيانات بعد أن ألغاه المستخدم (انظر runCancellableIo).
 */
class SpeedTester(
    private val config: SpeedTestConfig = SpeedTestConfig()
) {

    /**
     * قياس كامل: بينج ثم تنزيل ثم رفع، مع بلاغات تقدم.
     * فشل مرحلة واحدة لا يلغي الباقي: حقلها في النتيجة null.
     * إن فشلت المراحل كلها يُرمى [SpeedTestException].
     */
    suspend fun run(
        onProgress: (SpeedTestProgress) -> Unit = {}
    ): SpeedTestResult {
        val startedAt = System.nanoTime()
        // بينج بلا أي عينة ناجحة = مرحلة فاشلة، لا نتيجة صفرية
        val ping = runCatchingStage { ping(onProgress) }
            ?.takeIf { it.successes > 0 }
        currentCoroutineContext().ensureActive()
        val download = runCatchingStage { download(onProgress) }
        currentCoroutineContext().ensureActive()
        val upload = runCatchingStage { upload(onProgress) }
        onProgress(
            SpeedTestProgress(
                phase = SpeedPhase.DONE,
                bytesDone = 0L,
                bytesTotal = 0L,
                currentMbps = null
            )
        )
        if (ping == null && download == null && upload == null) {
            throw SpeedTestException(
                L10n.t("تعذر قياس السرعة — تأكد من اتصالك وحاول تاني. ") +
                    L10n.t("قد تكون نقطة القياس محجوبة على هذه الشبكة.")
            )
        }
        return SpeedTestResult(
            ping = ping,
            downloadMbps = download?.let {
                SpeedTestMath.mbps(it.first, it.second)
            },
            uploadMbps = upload?.let {
                SpeedTestMath.mbps(it.first, it.second)
            },
            downloadedBytes = download?.first ?: 0L,
            uploadedBytes = upload?.first ?: 0L,
            durationMs = (System.nanoTime() - startedAt) / 1_000_000L
        )
    }

    /**
     * قياس بينج: طلبات GET صغيرة جداً (bytes=0) متتالية.
     * أول طلب إحماء (DNS+TCP+TLS) ويُستبعد من العينات حتى
     * يعكس الرقم زمن الطلب على اتصال قائم، لا كلفة الإنشاء.
     */
    suspend fun ping(
        onProgress: (SpeedTestProgress) -> Unit = {}
    ): PingStats {
        val samples = mutableListOf<Long?>()
        val totalRequests = config.pingAttempts + 1 // +1 إحماء
        for (index in 0 until totalRequests) {
            currentCoroutineContext().ensureActive()
            val sample = runCatchingStage { pingOnceBlocking() }
            if (index > 0) samples += sample
            onProgress(
                SpeedTestProgress(
                    phase = SpeedPhase.PING,
                    bytesDone = index.toLong(),
                    bytesTotal = totalRequests.toLong(),
                    currentMbps = null
                )
            )
        }
        return SpeedTestMath.summarizePing(samples)
    }

    /** قياس تنزيل وحده: يُرجع (بايتات فعلية، زمن بالمللي ثانية). */
    suspend fun download(
        onProgress: (SpeedTestProgress) -> Unit = {}
    ): Pair<Long, Long> = runCancellableIo { connectionRef, isCancelled ->
        downloadBlocking(connectionRef, isCancelled, onProgress)
    }

    private fun downloadBlocking(
        connectionRef: AtomicReference<HttpURLConnection?>,
        isCancelled: () -> Boolean,
        onProgress: (SpeedTestProgress) -> Unit
    ): Pair<Long, Long> {
        val connection = openConnection(
            "${config.baseUrl}/__down?bytes=${config.downloadBytes}"
        )
        connectionRef.set(connection)
        return try {
            connection.requestMethod = "GET"
            val startedAt = System.nanoTime()
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                throw SpeedTestException(L10n.t("رفضت نقطة القياس طلب التنزيل"))
            }
            var received = 0L
            var lastReportAt = 0L
            val buffer = ByteArray(BUFFER_BYTES)
            connection.inputStream.use { input ->
                while (true) {
                    checkNotCancelled(isCancelled)
                    val read = input.read(buffer)
                    if (read < 0) break
                    received += read
                    val now = System.nanoTime()
                    if (now - lastReportAt >= PROGRESS_INTERVAL_NS) {
                        lastReportAt = now
                        val elapsedMs = (now - startedAt) / 1_000_000L
                        onProgress(
                            SpeedTestProgress(
                                phase = SpeedPhase.DOWNLOAD,
                                bytesDone = received,
                                bytesTotal = config.downloadBytes,
                                currentMbps = SpeedTestMath.mbps(received, elapsedMs)
                            )
                        )
                    }
                }
            }
            val elapsedMs = ((System.nanoTime() - startedAt) / 1_000_000L)
                .coerceAtLeast(1L)
            onProgress(
                SpeedTestProgress(
                    phase = SpeedPhase.DOWNLOAD,
                    bytesDone = received,
                    bytesTotal = config.downloadBytes,
                    currentMbps = SpeedTestMath.mbps(received, elapsedMs)
                )
            )
            if (received == 0L) {
                throw SpeedTestException(L10n.t("لم تصل أي بيانات في قياس التنزيل"))
            }
            received to elapsedMs
        } catch (e: IOException) {
            throw asSpeedTestException(e, L10n.t("التنزيل"), isCancelled())
        } finally {
            connection.disconnect()
        }
    }

    /** قياس رفع وحده: يُرجع (بايتات مرسلة، زمن بالمللي ثانية). */
    suspend fun upload(
        onProgress: (SpeedTestProgress) -> Unit = {}
    ): Pair<Long, Long> = runCancellableIo { connectionRef, isCancelled ->
        uploadBlocking(connectionRef, isCancelled, onProgress)
    }

    private fun uploadBlocking(
        connectionRef: AtomicReference<HttpURLConnection?>,
        isCancelled: () -> Boolean,
        onProgress: (SpeedTestProgress) -> Unit
    ): Pair<Long, Long> {
        val connection = openConnection("${config.baseUrl}/__up")
        connectionRef.set(connection)
        return try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/octet-stream")
            connection.setFixedLengthStreamingMode(config.uploadBytes)
            val startedAt = System.nanoTime()
            var sent = 0L
            var lastReportAt = 0L
            val chunk = ByteArray(BUFFER_BYTES) // أصفار: لا بيانات حقيقية تُرسل
            connection.outputStream.use { output ->
                while (sent < config.uploadBytes) {
                    checkNotCancelled(isCancelled)
                    val toWrite = minOf(
                        chunk.size.toLong(),
                        config.uploadBytes - sent
                    ).toInt()
                    output.write(chunk, 0, toWrite)
                    sent += toWrite
                    val now = System.nanoTime()
                    if (now - lastReportAt >= PROGRESS_INTERVAL_NS) {
                        lastReportAt = now
                        val elapsedMs = (now - startedAt) / 1_000_000L
                        onProgress(
                            SpeedTestProgress(
                                phase = SpeedPhase.UPLOAD,
                                bytesDone = sent,
                                bytesTotal = config.uploadBytes,
                                currentMbps = SpeedTestMath.mbps(sent, elapsedMs)
                            )
                        )
                    }
                }
                output.flush()
            }
            // قراءة الرد تؤكد وصول الجسم كاملاً للخادم قبل إيقاف الساعة
            val responseCode = connection.responseCode
            val elapsedMs = ((System.nanoTime() - startedAt) / 1_000_000L)
                .coerceAtLeast(1L)
            if (responseCode !in 200..299) {
                throw SpeedTestException(L10n.t("رفضت نقطة القياس طلب الرفع"))
            }
            onProgress(
                SpeedTestProgress(
                    phase = SpeedPhase.UPLOAD,
                    bytesDone = sent,
                    bytesTotal = config.uploadBytes,
                    currentMbps = SpeedTestMath.mbps(sent, elapsedMs)
                )
            )
            sent to elapsedMs
        } catch (e: IOException) {
            throw asSpeedTestException(e, L10n.t("الرفع"), isCancelled())
        } finally {
            connection.disconnect()
        }
    }

    /** طلب بينج واحد: زمنه بالمللي ثانية، يرمي عند الفشل. */
    private suspend fun pingOnceBlocking(): Long =
        runCancellableIo { connectionRef, isCancelled ->
            pingOnceIo(connectionRef, isCancelled)
        }

    private fun pingOnceIo(
        connectionRef: AtomicReference<HttpURLConnection?>,
        isCancelled: () -> Boolean
    ): Long {
        val connection = openConnection("${config.baseUrl}/__down?bytes=0")
        connectionRef.set(connection)
        return try {
            connection.requestMethod = "GET"
            val startedAt = System.nanoTime()
            val code = connection.responseCode
            // استهلاك الجسم الصغير حتى يكتمل الطلب فعلاً
            runCatching {
                connection.inputStream.use { it.readBytes() }
            }
            if (code != HttpURLConnection.HTTP_OK) {
                throw SpeedTestException(L10n.t("رفضت نقطة القياس طلب البينج"))
            }
            return ((System.nanoTime() - startedAt) / 1_000_000L)
                .coerceAtLeast(0L)
        } catch (e: IOException) {
            throw asSpeedTestException(e, L10n.t("البينج"), isCancelled())
        } finally {
            connection.disconnect()
        }
    }

    private fun openConnection(url: String): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = config.connectTimeoutMs
        connection.readTimeout = config.readTimeoutMs
        connection.useCaches = false
        connection.setRequestProperty("User-Agent", "HeroVPN")
        // لا إعادة توجيه صامتة لنقطة أخرى: القياس يجب أن يبقى
        // على النقطة المعلنة للمستخدم أو يفشل بوضوح
        if (connection is HttpsURLConnection) {
            connection.instanceFollowRedirects = false
        }
        return connection
    }

    /**
     * تنفيذ عملية شبكية حاجبة على خيط خلفي مخصص مع إلغاء فوري
     * من جهة المستدعي.
     *
     * لماذا لا يكفي withContext(IO) مع disconnect عند الإلغاء؟
     * لأن قراءة HttpURLConnection الحاجبة (انتظار الترويسات
     * مثلاً) لا تستيقظ بالضرورة عند disconnect من خيط آخر —
     * تحققنا من ذلك تجريبياً على JVM — فيبقى المستدعي معلّقاً
     * حتى مهلة القراءة رغم إلغائه القياس. هنا الإلغاء يحرر
     * المستدعي فوراً ويفصل الاتصال كأفضل جهد؛ الخيط الخلفي
     * (daemon) إن بقي عالقاً يموت عند مهلة القراءة كحد أقصى
     * ولا يمنع إغلاق التطبيق ولا يستهلك بيانات بعد الفصل.
     * [isCancelled] يتيح لحلقات القراءة/الكتابة التوقف مبكراً
     * بين القطع بدل إكمال قياس أُلغي.
     */
    private suspend fun <T> runCancellableIo(
        block: (
            connectionRef: AtomicReference<HttpURLConnection?>,
            isCancelled: () -> Boolean
        ) -> T
    ): T {
        val job = currentCoroutineContext()[Job]
        val connectionRef = AtomicReference<HttpURLConnection?>(null)
        return suspendCancellableCoroutine { continuation ->
            val thread = Thread {
                try {
                    val result = block(connectionRef) { job?.isActive == false }
                    if (continuation.isActive) continuation.resume(result)
                } catch (e: Throwable) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }
            }
            thread.isDaemon = true
            thread.name = "hero-speedtest"
            continuation.invokeOnCancellation {
                runCatching { connectionRef.get()?.disconnect() }
            }
            thread.start()
        }
    }

    /** رمي CancellationException إن أُلغي القياس (داخل حلقات IO الحاجبة). */
    private fun checkNotCancelled(isCancelled: () -> Boolean) {
        if (isCancelled()) throw CancellationException(L10n.t("أُلغي القياس"))
    }

    /**
     * تنفيذ مرحلة مع تحويل فشلها إلى null، لكن الإلغاء يمر
     * كما هو دائماً ولا يُبتلع كأنه فشل مرحلة.
     */
    private suspend fun <T> runCatchingStage(block: suspend () -> T): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!currentCoroutineContext().isActive) {
                throw CancellationException(L10n.t("أُلغي القياس"))
            }
            null
        }

    /** تحويل IOException لرسالة آمنة، أو إلغاء إن كان سببه الإلغاء. */
    private fun asSpeedTestException(
        error: IOException,
        stageLabel: String,
        cancelled: Boolean
    ): Exception =
        if (cancelled) {
            CancellationException(L10n.t("أُلغي قياس $stageLabel"))
        } else {
            SpeedTestException(L10n.t("فشل قياس $stageLabel — تأكد من اتصالك وحاول تاني"), error)
        }

    private companion object {
        const val BUFFER_BYTES = 64 * 1024
        const val PROGRESS_INTERVAL_NS = 100_000_000L // بلاغ كل 100ms كحد أقصى
    }
}
