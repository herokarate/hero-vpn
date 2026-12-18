package com.auravpn.app.dns

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.auravpn.app.data.ConnectionLog
import com.auravpn.app.data.DnsProvider

enum class DnsOnlyPhase { IDLE, STARTING, CONNECTED, ERROR }

/**
 * حالة وضع «DNS فقط» المشتركة بين الخدمة والواجهة. الإحصائيات
 * أعداد فقط (طلبات/ردود/فشل/محجوب) — لا تُسجَّل أسماء النطاقات أبداً.
 */
object DnsOnlyState {
    var phase by mutableStateOf(DnsOnlyPhase.IDLE)
        private set
    var provider by mutableStateOf<DnsProvider?>(null)
        private set
    var servers by mutableStateOf<List<String>>(emptyList())
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var connectedSince by mutableLongStateOf(0L)
        private set
    var queries by mutableLongStateOf(0L)
        private set
    var answered by mutableLongStateOf(0L)
        private set
    var failed by mutableLongStateOf(0L)
        private set
    var blocked by mutableLongStateOf(0L)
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

    private var lastSampleMs = 0L
    private var lastRx = 0L
    private var lastTx = 0L

    val isActive: Boolean
        get() = phase == DnsOnlyPhase.STARTING || phase == DnsOnlyPhase.CONNECTED

    fun begin(provider: DnsProvider, servers: List<String>) {
        this.provider = provider
        this.servers = servers
        error = null
        connectedSince = 0L
        queries = 0L
        answered = 0L
        failed = 0L
        blocked = 0L
        totalRx = 0L
        totalTx = 0L
        downBps = 0L
        upBps = 0L
        lastSampleMs = 0L
        lastRx = 0L
        lastTx = 0L
        logLines = emptyList()
        phase = DnsOnlyPhase.STARTING
    }

    fun connected() {
        phase = DnsOnlyPhase.CONNECTED
        if (connectedSince == 0L) connectedSince = System.currentTimeMillis()
    }

    fun log(message: String) {
        val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
            .format(java.util.Date())
        logLines = (logLines + "$stamp  $message").takeLast(MAX_LOG_LINES)
        ConnectionLog.add("DNS", message)
    }

    fun fail(message: String) {
        error = message
        phase = DnsOnlyPhase.ERROR
        log(message)
    }

    fun onQuery(bytes: Int) {
        queries += 1
        totalTx += bytes
        sampleSpeed()
    }

    fun onAnswer(bytes: Int, wasBlocked: Boolean) {
        answered += 1
        if (wasBlocked) blocked += 1
        totalRx += bytes
        sampleSpeed()
    }

    fun onFailure() {
        failed += 1
    }

    private fun sampleSpeed() {
        val now = System.currentTimeMillis()
        if (lastSampleMs == 0L) {
            lastSampleMs = now
            lastRx = totalRx
            lastTx = totalTx
            return
        }
        val elapsedMs = now - lastSampleMs
        if (elapsedMs < 1_000L) return
        downBps = ((totalRx - lastRx) * 1_000L / elapsedMs).coerceAtLeast(0L)
        upBps = ((totalTx - lastTx) * 1_000L / elapsedMs).coerceAtLeast(0L)
        lastSampleMs = now
        lastRx = totalRx
        lastTx = totalTx
    }

    fun reset() {
        phase = DnsOnlyPhase.IDLE
        error = null
        connectedSince = 0L
        downBps = 0L
        upBps = 0L
        // نبقي السجل والإحصائيات ظاهرين بعد الإيقاف لتشخيص ما حدث
    }

    private const val MAX_LOG_LINES = 60
}
