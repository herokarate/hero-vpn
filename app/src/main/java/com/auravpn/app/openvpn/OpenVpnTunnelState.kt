package com.auravpn.app.openvpn

import androidx.compose.runtime.getValue
import com.auravpn.app.data.ConnectionLog
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

enum class OpenVpnPhase {
    IDLE, CONNECTING, AUTHENTICATING, STARTING_TUNNEL, CONNECTED, ERROR
}

/**
 * حالة وضع OpenVPN المشتركة بين الخدمة والواجهة.
 * السجل مختصر ولا يحتوي أي أسرار (لا نص config ولا كلمات مرور).
 */
object OpenVpnTunnelState {
    var phase by mutableStateOf(OpenVpnPhase.IDLE)
        private set
    var profileId by mutableStateOf<String?>(null)
        private set
    var profileName by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var connectedSince by mutableLongStateOf(0L)
        private set
    var totalRx by mutableLongStateOf(0L)
        private set
    var totalTx by mutableLongStateOf(0L)
        private set
    var downBps by mutableLongStateOf(0L)
        private set
    var upBps by mutableLongStateOf(0L)
        private set
    var logLines by mutableStateOf<List<String>>(emptyList())
        private set

    private var lastRx = 0L
    private var lastTx = 0L
    private var lastSampleMs = 0L

    fun begin(profileId: String, profileName: String) {
        this.profileId = profileId
        this.profileName = profileName
        error = null
        connectedSince = 0L
        totalRx = 0L
        totalTx = 0L
        downBps = 0L
        upBps = 0L
        lastRx = 0L
        lastTx = 0L
        lastSampleMs = 0L
        logLines = emptyList()
        phase = OpenVpnPhase.CONNECTING
    }

    fun updatePhase(newPhase: OpenVpnPhase) {
        phase = newPhase
        if (newPhase == OpenVpnPhase.CONNECTED && connectedSince == 0L) {
            connectedSince = System.currentTimeMillis()
        }
    }

    fun log(message: String) {
        val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
            .format(java.util.Date())
        logLines = (logLines + "$stamp  $message").takeLast(MAX_LOG_LINES)
        ConnectionLog.add("OpenVPN", message)
    }

    fun fail(message: String) {
        error = message
        phase = OpenVpnPhase.ERROR
        log(message)
    }

    /** إجماليات مطلقة (rx = وارد للهاتف، tx = صادر منه) */
    fun setTotals(rx: Long, tx: Long) {
        totalRx = rx
        totalTx = tx
    }

    fun sampleSpeed() {
        val now = System.currentTimeMillis()
        if (lastSampleMs > 0L && now > lastSampleMs) {
            val seconds = (now - lastSampleMs) / 1000.0
            downBps = ((totalRx - lastRx) / seconds).toLong().coerceAtLeast(0L)
            upBps = ((totalTx - lastTx) / seconds).toLong().coerceAtLeast(0L)
        }
        lastRx = totalRx
        lastTx = totalTx
        lastSampleMs = now
    }

    fun reset() {
        phase = OpenVpnPhase.IDLE
        profileId = null
        profileName = null
        error = null
        connectedSince = 0L
        downBps = 0L
        upBps = 0L
        // نبقي السجل ظاهراً بعد الفصل لتشخيص ما حدث
    }

    private const val MAX_LOG_LINES = 60
}

/**
 * جسر رمز التحقق (2FA/static-challenge) بين محرك OpenVPN في
 * الخدمة وحوار الواجهة: المحرك يطلب، والمستخدم يكتب الرمز في
 * الحوار، فيصل للمحرك مرة واحدة. الرمز لا يُحفظ ولا يُسجَّل
 * في أي سجل ولا يبقى في الذاكرة بعد تسليمه. إن لم تكن الواجهة
 * مفتوحة (اتصال مجدول/عند الإقلاع) ينتهي الطلب بمهلة ويفشل
 * الاتصال برسالة واضحة بدل التعليق.
 */
object OpenVpnChallengeState {
    /** نص طلب الرمز من السيرفر كما هو (منقّى الطول/الأحرف)، أو null. */
    var prompt by mutableStateOf<String?>(null)
        private set
    /** إظهار الرمز أثناء الكتابة كما طلب السيرفر (echo). */
    var echo by mutableStateOf(true)
        private set

    private val lock = Any()
    private var latch: java.util.concurrent.CountDownLatch? = null
    private var result: String? = null

    /** حاجبة من خيط المحرك حتى يكتب المستخدم أو تنتهي المهلة. */
    fun request(rawPrompt: String, echoInput: Boolean): String? {
        val clean = rawPrompt
            .filter { !it.isISOControl() }
            .trim()
            .take(200)
        val myLatch = java.util.concurrent.CountDownLatch(1)
        synchronized(lock) {
            // طلب واحد في كل مرة؛ طلب متزامن ثانٍ يُرفض فوراً
            if (latch != null) return null
            result = null
            latch = myLatch
            prompt = clean
            echo = echoInput
        }
        val answered = try {
            myLatch.await(REQUEST_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            false
        }
        synchronized(lock) {
            val code = if (answered) result else null
            result = null
            latch = null
            prompt = null
            return code?.takeIf { it.isNotBlank() }
        }
    }

    /** تسليم الرمز من الحوار؛ يُمسح من الحالة فوراً. */
    fun submit(code: String) {
        synchronized(lock) {
            result = code.trim()
            prompt = null
            latch?.countDown()
        }
    }

    /** إلغاء من الحوار أو عند فصل/إيقاف المحرك. */
    fun cancel() {
        synchronized(lock) {
            result = null
            prompt = null
            latch?.countDown()
        }
    }

    const val REQUEST_TIMEOUT_MS = 120_000L
}
