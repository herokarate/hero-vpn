package com.auravpn.app.ssh

import androidx.compose.runtime.getValue
import com.auravpn.app.data.ConnectionLog
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

enum class SshPhase {
    IDLE, CONNECTING_TCP, TLS_HANDSHAKE, SSH_AUTH, STARTING_TUNNEL, CONNECTED, ERROR
}

/**
 * حالة وضع TLS/SSH المشتركة بين HeroVpnService والواجهة.
 * السجل مختصر ولا يحتوي أي أسرار (لا كلمات مرور ولا مفاتيح ولا payload).
 */
object SshTunnelState {
    var phase by mutableStateOf(SshPhase.IDLE)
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
    /** بصمة host key تعلّمها TOFU في هذا الاتصال، ليحفظها التطبيق في البروفايل */
    var learnedHostKeyFingerprint by mutableStateOf<String?>(null)
        private set
    /** بصمة شهادة TLS تعلّمها TOFU في هذا الاتصال، ليحفظها التطبيق في البروفايل */
    var learnedTlsCertFingerprint by mutableStateOf<String?>(null)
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
        learnedHostKeyFingerprint = null
        learnedTlsCertFingerprint = null
        logLines = emptyList()
        phase = SshPhase.CONNECTING_TCP
    }

    fun updatePhase(newPhase: SshPhase) {
        phase = newPhase
        if (newPhase == SshPhase.CONNECTED && connectedSince == 0L) {
            connectedSince = System.currentTimeMillis()
        }
    }

    fun log(message: String) {
        val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
            .format(java.util.Date())
        logLines = (logLines + "$stamp  $message").takeLast(MAX_LOG_LINES)
        ConnectionLog.add("TLS/SSH", message)
    }

    fun fail(message: String) {
        error = message
        phase = SshPhase.ERROR
        log(message)
    }

    fun learnedHostKey(fingerprint: String) {
        learnedHostKeyFingerprint = fingerprint
    }

    fun learnedTlsCert(fingerprint: String) {
        learnedTlsCertFingerprint = fingerprint
    }

    fun addTraffic(rxDelta: Long, txDelta: Long) {
        totalRx += rxDelta
        totalTx += txDelta
    }

    /** إجماليات مطلقة من إحصائيات hev (rx = وارد للهاتف، tx = صادر منه) */
    fun setTotals(rx: Long, tx: Long) {
        totalRx = rx
        totalTx = tx
    }

    /** يُستدعى دورياً لحساب السرعة من الإجماليات */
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
        phase = SshPhase.IDLE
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
