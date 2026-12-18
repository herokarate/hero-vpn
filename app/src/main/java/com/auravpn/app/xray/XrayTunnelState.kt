package com.auravpn.app.xray

import androidx.compose.runtime.getValue
import com.auravpn.app.data.ConnectionLog
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

enum class XrayPhase {
    IDLE, STARTING_CORE, CHECKING, STARTING_TUNNEL, CONNECTED, ERROR
}

/**
 * حالة وضع VMess/VLESS (Xray) المشتركة بين HeroVpnService والواجهة.
 * السجل مختصر ولا يحتوي أي أسرار (لا روابط ولا UUID ولا كلمات مرور).
 */
object XrayTunnelState {
    var phase by mutableStateOf(XrayPhase.IDLE)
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
        phase = XrayPhase.STARTING_CORE
    }

    fun updatePhase(newPhase: XrayPhase) {
        phase = newPhase
        if (newPhase == XrayPhase.CONNECTED && connectedSince == 0L) {
            connectedSince = System.currentTimeMillis()
        }
    }

    fun log(message: String) {
        val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
            .format(java.util.Date())
        logLines = (logLines + "$stamp  $message").takeLast(MAX_LOG_LINES)
        ConnectionLog.add("Xray", message)
    }

    fun fail(message: String) {
        error = message
        phase = XrayPhase.ERROR
        log(message)
    }

    /** إجماليات مطلقة من إحصائيات hev (rx = وارد للهاتف، tx = صادر منه) */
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
        phase = XrayPhase.IDLE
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
