package com.auravpn.app.proxy

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.auravpn.app.ui.L10n
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.Collections

/**
 * مشاركة الاتصال مع كمبيوتر عبر بروكسي محلي (1.13.1).
 *
 * خادم SOCKS5 + HTTP proxy على عنوان التليفون في الشبكة المحلية،
 * بمصادقة اسم مستخدم/كلمة مرور مولّدة لكل تشغيل. الاتصالات الصادرة
 * تُفتح بسوكيتات عادية من عملية التطبيق دون protect()، فتمر عبر
 * نفق VPN القائم ما دام Split Tunneling مطفأً (عند تفعيله يُستثنى
 * التطبيق نفسه من النفق، لذا ترفض الواجهة التشغيل عندها). نقطة
 * اتصال الواي فاي نفسها يتحكم فيها نظام أندرويد وغالباً لا تمر عبر
 * VPN التطبيق؛ البروكسي هو الطريق العملي.
 *
 * لا يعمل إلا بتشغيل صريح؛ عند سقوط النفق يقف الخادم فوراً
 * ويُعلَّق (اختيارياً) ليعود بنفس بيانات الجلسة عند رجوع نفق
 * مؤهل، ويقف نهائياً مع مسح البيانات عند الفصل اليدوي/النهائي.
 * بيانات الدخول لا تُسجَّل في أي سجل.
 */
/**
 * منطق بقاء المشاركة بعد إعادة الاتصال (اقتراح 3) — نقي وقابل
 * للاختبار. القواعد الأمنية حرفياً: لا تشغيل أبداً دون نفق مؤهل،
 * إيقاف نهائي (ومسح بيانات الدخول) عند الفصل اليدوي/النهائي،
 * وبيانات دخول الجلسة نفسها عند العودة بعد سقوط مؤقت فقط.
 */
object ShareRestartLogic {

    /** أقصى انتظار لرجوع النفق قبل الإيقاف النهائي ومسح البيانات. */
    const val SUSPEND_MAX_MS = 10 * 60_000L

    enum class TunnelLostAction { SUSPEND, STOP_FINAL, NONE }
    enum class TunnelBackAction { RESTART_SAME_CREDENTIALS, STAY_SUSPENDED, NONE }
    enum class LanAction { REBIND, SUSPEND_NO_LAN, NONE }

    /**
     * سقوط النفق: تعليق (إيقاف الخادم فوراً مع حفظ بيانات الجلسة)
     * فقط إن كانت المشاركة تعمل وإعادة التشغيل مفعّلة والفصل ليس
     * يدوياً/نهائياً ([finalDisconnect] = المستخدم فصل بنفسه أو
     * انتهت محاولات إعادة الاتصال أو فصل خارجي).
     */
    fun onTunnelLost(
        running: Boolean,
        suspended: Boolean,
        autoRestart: Boolean,
        finalDisconnect: Boolean
    ): TunnelLostAction = when {
        finalDisconnect || !autoRestart ->
            if (running || suspended) TunnelLostAction.STOP_FINAL
            else TunnelLostAction.NONE
        running -> TunnelLostAction.SUSPEND
        else -> TunnelLostAction.NONE
    }

    /**
     * رجوع النفق: إعادة تشغيل بنفس بيانات الجلسة فقط إن كانت
     * معلّقة والنفق مؤهل فعلاً (VPN حقيقي لا DNS فقط وبلا Split).
     * غير المؤهل يبقيها معلّقة (خادم متوقف) حتى يصبح مؤهلاً أو
     * تنتهي مهلة التعليق.
     */
    fun onTunnelBack(
        suspended: Boolean,
        autoRestart: Boolean,
        tunnelEligible: Boolean
    ): TunnelBackAction = when {
        !suspended -> TunnelBackAction.NONE
        !autoRestart -> TunnelBackAction.STAY_SUSPENDED
        tunnelEligible -> TunnelBackAction.RESTART_SAME_CREDENTIALS
        else -> TunnelBackAction.STAY_SUSPENDED
    }

    /** تغيّر عنوان LAN أثناء التشغيل: إعادة ربط بنفس البيانات/المنفذ. */
    fun onLanCheck(
        running: Boolean,
        boundAddress: String,
        currentAddress: String?
    ): LanAction = when {
        !running -> LanAction.NONE
        currentAddress == null -> LanAction.SUSPEND_NO_LAN
        currentAddress != boundAddress -> LanAction.REBIND
        else -> LanAction.NONE
    }

    /** هل انتهت مهلة التعليق بانتظار النفق؟ */
    fun suspendExpired(suspendedSinceMs: Long, nowMs: Long): Boolean =
        suspendedSinceMs > 0L && nowMs - suspendedSinceMs >= SUSPEND_MAX_MS

    /** هل حان الإيقاف التلقائي؟ [autoStopMinutes] صفر = معطّل. */
    fun autoStopDue(
        sessionStartedAtMs: Long,
        autoStopMinutes: Int,
        nowMs: Long
    ): Boolean = autoStopMinutes > 0 && sessionStartedAtMs > 0L &&
        nowMs - sessionStartedAtMs >= autoStopMinutes * 60_000L
}

object ShareProxyState {
    var running by mutableStateOf(false)
        private set
    /** معلّقة: الخادم متوقف فوراً بانتظار رجوع النفق، بيانات الجلسة محفوظة بالذاكرة فقط. */
    var suspended by mutableStateOf(false)
        private set
    var address by mutableStateOf("")
        private set
    var port by mutableIntStateOf(0)
        private set
    var username by mutableStateOf("")
        private set
    var password by mutableStateOf("")
        private set
    var connections by mutableIntStateOf(0)
        private set
    var bytesUp by mutableLongStateOf(0L)
        private set
    var bytesDown by mutableLongStateOf(0L)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    /** تنبيه آخر حدث (تعليق/عودة/تغيّر عنوان/إيقاف تلقائي) لعرضه في قسم المشاركة. */
    var notice by mutableStateOf<String?>(null)
        private set

    private var server: ProxyServer? = null
    // إعدادات تُضبط من الواجهة (AppSettings)؛ الافتراضي إعادة تشغيل مفعّلة
    @Volatile private var autoRestart = true
    @Volatile private var autoStopMinutes = 0
    private var sessionStartedAtMs = 0L
    private var suspendedSinceMs = 0L

    /** ضبط خيارات البقاء بعد إعادة الاتصال من الإعدادات المحفوظة. */
    @Synchronized
    fun configure(autoRestart: Boolean, autoStopMinutes: Int) {
        this.autoRestart = autoRestart
        this.autoStopMinutes = autoStopMinutes.coerceIn(0, 24 * 60)
        if (!autoRestart && suspended) stopFinal()
    }

    /**
     * تشغيل صريح من المستخدم. الواجهة لا تستدعيه إلا والنفق مؤهل؛
     * وهنا أيضاً لا يُبدأ دون عنوان LAN. بيانات دخول جديدة لكل جلسة.
     */
    @Synchronized
    fun start() {
        if (running) return
        error = null
        notice = null
        val user = "hero" + (1000 + SecureRandom().nextInt(9000))
        val pass = randomPassword()
        if (launch(user, pass, preferredPort = DEFAULT_PORT)) {
            bytesUp = 0L
            bytesDown = 0L
            sessionStartedAtMs = System.currentTimeMillis()
            suspended = false
            suspendedSinceMs = 0L
        }
    }

    /** إيقاف يدوي نهائي: مسح بيانات الجلسة وإلغاء أي تعليق. */
    @Synchronized
    fun stop() = stopFinal()

    private fun stopFinal() {
        server?.stop()
        server = null
        running = false
        suspended = false
        suspendedSinceMs = 0L
        sessionStartedAtMs = 0L
        username = ""
        password = ""
        connections = 0
    }

    /** تجديد بيانات الدخول بإعادة التشغيل بكلمة مرور جديدة. */
    @Synchronized
    fun renewCredentials() {
        if (!running) return
        val keepAddress = address
        stopFinal()
        start()
        if (running && address != keepAddress) {
            notice = L10n.t(
                "تغيّر عنوان الشبكة المحلية — العنوان الجديد $address:$port بنفس بيانات الدخول."
            )
        }
    }

    /**
     * سقوط/فصل النفق (من ConnectScreen عند تغيّر حالة الاتصال).
     * الخادم يقف فوراً في كل الحالات؛ التعليق يحفظ بيانات الجلسة
     * بالذاكرة فقط لعودة محتملة، والفصل اليدوي/النهائي يمسحها.
     */
    @Synchronized
    fun onTunnelLost(finalDisconnect: Boolean) {
        when (ShareRestartLogic.onTunnelLost(
            running, suspended, autoRestart, finalDisconnect
        )) {
            ShareRestartLogic.TunnelLostAction.SUSPEND -> {
                server?.stop()
                server = null
                running = false
                connections = 0
                suspended = true
                if (suspendedSinceMs == 0L) {
                    suspendedSinceMs = System.currentTimeMillis()
                }
                notice = L10n.t(
                    "سقط النفق — المشاركة متوقفة مؤقتاً وستعود بنفس بيانات الدخول عند رجوع الاتصال."
                )
            }
            ShareRestartLogic.TunnelLostAction.STOP_FINAL -> stopFinal()
            ShareRestartLogic.TunnelLostAction.NONE -> Unit
        }
    }

    /**
     * رجوع نفق مؤكد. لا إعادة تشغيل إلا بنفق مؤهل فعلاً
     * ([tunnelEligible]: VPN حقيقي لا DNS فقط وبلا Split Tunneling)،
     * وبنفس بيانات دخول الجلسة والمنفذ، مع إعادة ربط عنوان LAN
     * الحالي وإشعار إن تغيّر.
     */
    @Synchronized
    fun onTunnelRestored(tunnelEligible: Boolean) {
        when (ShareRestartLogic.onTunnelBack(
            suspended, autoRestart, tunnelEligible
        )) {
            ShareRestartLogic.TunnelBackAction.RESTART_SAME_CREDENTIALS -> {
                val oldAddress = address
                if (launch(username, password, preferredPort = port)) {
                    suspended = false
                    suspendedSinceMs = 0L
                    notice = if (address != oldAddress) {
                        L10n.t(
                            "تغيّر عنوان الشبكة المحلية — العنوان الجديد $address:$port بنفس بيانات الدخول."
                        )
                    } else {
                        L10n.t(
                            "عادت المشاركة للعمل بنفس بيانات الدخول بعد رجوع النفق."
                        )
                    }
                }
                // فشل الإطلاق (لا LAN مثلاً): تبقى معلّقة وتُعاد
                // المحاولة من الفحص الدوري ما دام النفق قائماً
            }
            ShareRestartLogic.TunnelBackAction.STAY_SUSPENDED -> {
                if (!tunnelEligible) {
                    notice = L10n.t(
                        "المشاركة متوقفة مؤقتاً: أوقف Split Tunneling أو اتصل بوضع VPN لتعود."
                    )
                }
            }
            ShareRestartLogic.TunnelBackAction.NONE -> Unit
        }
    }

    /**
     * فحص دوري (كل بضع ثوانٍ من الواجهة ما دامت جلسة قائمة):
     * إيقاف تلقائي عند انتهاء المدة، انتهاء مهلة التعليق، إعادة
     * ربط عند تغيّر عنوان LAN، وتعليق عند اختفائه. [tunnelEligible]
     * يحرس أي إعادة تشغيل/ربط: دون نفق مؤهل لا يعمل الخادم أبداً.
     */
    @Synchronized
    fun periodicCheck(tunnelEligible: Boolean, nowMs: Long = System.currentTimeMillis()) {
        if (!running && !suspended) return
        if (ShareRestartLogic.autoStopDue(sessionStartedAtMs, autoStopMinutes, nowMs)) {
            stopFinal()
            notice = L10n.t("توقفت المشاركة تلقائياً بعد انتهاء المدة المحددة.")
            return
        }
        if (suspended) {
            if (ShareRestartLogic.suspendExpired(suspendedSinceMs, nowMs)) {
                stopFinal()
                notice = L10n.t(
                    "انتهت مهلة انتظار رجوع النفق — توقفت المشاركة نهائياً."
                )
                return
            }
            if (tunnelEligible) onTunnelRestored(tunnelEligible = true)
            return
        }
        if (!tunnelEligible) {
            // نفق سقط/أصبح غير مؤهل دون أن يصلنا حدث الفصل بعد
            onTunnelLost(finalDisconnect = false)
            return
        }
        val lan = lanAddress()
        when (ShareRestartLogic.onLanCheck(running, address, lan?.hostAddress)) {
            ShareRestartLogic.LanAction.REBIND -> {
                val user = username
                val pass = password
                val keepPort = port
                server?.stop()
                server = null
                running = false
                connections = 0
                if (launch(user, pass, preferredPort = keepPort)) {
                    notice = L10n.t(
                        "تغيّر عنوان الشبكة المحلية — العنوان الجديد $address:$port بنفس بيانات الدخول."
                    )
                } else {
                    // تعذّر الربط على العنوان الجديد: علّق بدل ترك
                    // خادم ميت ببيانات حية؛ الفحص الدوري يعيد المحاولة
                    suspended = true
                    suspendedSinceMs = nowMs
                }
            }
            ShareRestartLogic.LanAction.SUSPEND_NO_LAN -> {
                server?.stop()
                server = null
                running = false
                connections = 0
                suspended = true
                suspendedSinceMs = nowMs
                notice = L10n.t(
                    "انقطعت الشبكة المحلية — المشاركة متوقفة مؤقتاً وستعود عند رجوعها."
                )
            }
            ShareRestartLogic.LanAction.NONE -> Unit
        }
    }

    /** إطلاق الخادم ببيانات معطاة على عنوان LAN الحالي. */
    private fun launch(user: String, pass: String, preferredPort: Int): Boolean {
        val lan = lanAddress()
        if (lan == null) {
            error = L10n.t("لا يوجد عنوان شبكة محلية. وصّل التليفون والكمبيوتر بنفس الواي فاي أو فعّل نقطة الاتصال ثم حاول تاني.")
            return false
        }
        val created = ProxyServer(
            bindAddress = lan,
            preferredPort = if (preferredPort > 0) preferredPort else DEFAULT_PORT,
            username = user,
            password = pass,
            onStats = { conns, up, down ->
                connections = conns
                bytesUp = up
                bytesDown = down
            }
        )
        try {
            created.start()
        } catch (e: Exception) {
            error = L10n.t("تعذر تشغيل البروكسي على الشبكة المحلية. حاول تاني.")
            return false
        }
        server = created
        address = lan.hostAddress ?: ""
        port = created.port
        username = user
        password = pass
        connections = 0
        error = null
        running = true
        return true
    }

    /** عنوان IPv4 محلي (واي فاي/نقطة اتصال) أو null. */
    fun lanAddress(): InetAddress? {
        val candidates = mutableListOf<InetAddress>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addresses = iface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val address = addresses.nextElement()
                    if (address.isSiteLocalAddress &&
                        address.hostAddress?.contains(':') == false
                    ) {
                        candidates += address
                    }
                }
            }
        }
        // فضّل عناوين الواي فاي المنزلية المعتادة
        return candidates.firstOrNull {
            it.hostAddress?.startsWith("192.168.") == true
        } ?: candidates.firstOrNull()
    }

    private fun randomPassword(): String {
        val alphabet = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKMNPQRSTUVWXYZ23456789"
        val random = SecureRandom()
        return buildString {
            repeat(12) { append(alphabet[random.nextInt(alphabet.length)]) }
        }
    }

    const val DEFAULT_PORT = 1080
}

/**
 * نواة البروكسي القابلة لاختبار الوحدة على loopback: SOCKS5 بمصادقة
 * وHTTP proxy ‏(CONNECT وطلبات مطلقة) بمصادقة Basic.
 */
class ProxyServer(
    private val bindAddress: InetAddress,
    private val preferredPort: Int,
    private val username: String,
    private val password: String,
    private val onStats: (connections: Int, up: Long, down: Long) -> Unit = { _, _, _ -> },
    /** للاختبارات المحلية فقط؛ الإنتاج يمنع العناوين الخاصة. */
    private val allowPrivateTargets: Boolean = false
) {
    @Volatile var port: Int = 0
        private set

    private val stopped = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "hero-share-proxy").apply { isDaemon = true }
    }
    private val permits = Semaphore(MAX_CONNECTIONS)
    private val active = AtomicInteger(0)
    private val bytesUp = AtomicLong(0)
    private val bytesDown = AtomicLong(0)
    /** كل سوكيتات العملاء/الأهداف الحية حتى يقطعها stop() فوراً. */
    private val liveSockets: MutableSet<Socket> =
        Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())

    fun start() {
        val socket = try {
            ServerSocket(preferredPort, BACKLOG, bindAddress)
        } catch (e: Exception) {
            ServerSocket(0, BACKLOG, bindAddress)
        }
        serverSocket = socket
        port = socket.localPort
        pool.execute {
            while (!stopped.get()) {
                val client = try {
                    socket.accept()
                } catch (e: Exception) {
                    break
                }
                if (!permits.tryAcquire()) {
                    runCatching { client.close() }
                    continue
                }
                liveSockets += client
                pool.execute {
                    active.incrementAndGet()
                    publishStats(force = true)
                    try {
                        handle(client)
                    } catch (e: Exception) {
                        // اتصال عميل فاشل لا يوقف الخادم
                    } finally {
                        liveSockets -= client
                        runCatching { client.close() }
                        active.decrementAndGet()
                        permits.release()
                        publishStats(force = true)
                    }
                }
            }
        }
    }

    fun stop() {
        stopped.set(true)
        runCatching { serverSocket?.close() }
        // إغلاق الجلسات القائمة نفسها: shutdownNow لا يوقظ قراءة
        // سوكيت محجوبة، وبدون هذا تبقى جلسات بكلمة المرور القديمة
        // تمرّر ترافيكاً حتى بعد إيقاف البروكسي أو فصل الـ VPN
        liveSockets.toList().forEach { runCatching { it.close() } }
        liveSockets.clear()
        pool.shutdownNow()
    }

    @Volatile private var lastStatsAtMs = 0L

    private fun publishStats(force: Boolean = false) {
        // نشر بمعدل الترافيك (كل 32KB) كان يعيد تركيب الواجهة
        // باستمرار أثناء نقل ملفات؛ مرة كل ثانية تكفي للعرض
        val now = System.currentTimeMillis()
        if (!force && now - lastStatsAtMs < 1_000L) return
        lastStatsAtMs = now
        onStats(active.get(), bytesUp.get(), bytesDown.get())
    }

    private fun handle(client: Socket) {
        client.soTimeout = HANDSHAKE_TIMEOUT_MS
        val input = BufferedInputStream(client.getInputStream())
        val output = client.getOutputStream()
        input.mark(1)
        val first = input.read()
        if (first < 0) return
        input.reset()
        if (first == SOCKS_VERSION) {
            handleSocks5(client, input, output)
        } else {
            handleHttp(client, input, output)
        }
    }

    // ---------------- SOCKS5 ----------------

    private fun handleSocks5(client: Socket, input: InputStream, output: OutputStream) {
        val header = readExactly(input, 2) ?: return
        if (header[0].toInt() != SOCKS_VERSION) return
        val methods = readExactly(input, header[1].toInt() and 0xFF) ?: return
        if (methods.none { it.toInt() == AUTH_USER_PASS }) {
            output.write(byteArrayOf(5, 0xFF.toByte()))
            output.flush()
            return
        }
        output.write(byteArrayOf(5, AUTH_USER_PASS.toByte()))
        output.flush()
        // RFC 1929: VER ULEN UNAME PLEN PASSWD
        val authHeader = readExactly(input, 2) ?: return
        if (authHeader[0].toInt() != 1) return
        val user = readExactly(input, authHeader[1].toInt() and 0xFF) ?: return
        val passLen = input.read()
        if (passLen < 0) return
        val pass = readExactly(input, passLen) ?: return
        val ok = constantTimeEquals(String(user, Charsets.UTF_8), username) &&
            constantTimeEquals(String(pass, Charsets.UTF_8), password)
        output.write(byteArrayOf(1, if (ok) 0 else 1))
        output.flush()
        if (!ok) return

        val request = readExactly(input, 4) ?: return
        if (request[0].toInt() != SOCKS_VERSION || request[1].toInt() != CMD_CONNECT) {
            socksReply(output, REP_COMMAND_NOT_SUPPORTED)
            return
        }
        val host = when (request[3].toInt()) {
            ATYP_IPV4 -> readExactly(input, 4)
                ?.joinToString(".") { (it.toInt() and 0xFF).toString() }
            ATYP_DOMAIN -> {
                val len = input.read()
                if (len <= 0) null
                else readExactly(input, len)?.let { String(it, Charsets.UTF_8) }
            }
            ATYP_IPV6 -> readExactly(input, 16)
                ?.let { InetAddress.getByAddress(it).hostAddress }
            else -> null
        } ?: run {
            socksReply(output, REP_ADDRESS_NOT_SUPPORTED)
            return
        }
        val portBytes = readExactly(input, 2) ?: return
        val targetPort = ((portBytes[0].toInt() and 0xFF) shl 8) or
            (portBytes[1].toInt() and 0xFF)
        if (!isValidTarget(host, targetPort)) {
            socksReply(output, REP_NOT_ALLOWED)
            return
        }
        val remote = dial(host, targetPort) ?: run {
            socksReply(output, REP_HOST_UNREACHABLE)
            return
        }
        socksReply(output, REP_SUCCESS)
        relay(client, input, remote)
    }

    private fun socksReply(output: OutputStream, reply: Int) {
        output.write(
            byteArrayOf(5, reply.toByte(), 0, ATYP_IPV4.toByte(), 0, 0, 0, 0, 0, 0)
        )
        output.flush()
    }

    // ---------------- HTTP proxy ----------------

    private fun handleHttp(client: Socket, input: InputStream, output: OutputStream) {
        val requestLine = readLine(input) ?: return
        val parts = requestLine.split(' ')
        if (parts.size < 3) {
            httpError(output, 400, "Bad Request")
            return
        }
        val method = parts[0].uppercase()
        val target = parts[1]
        val headers = mutableListOf<String>()
        var authorized = false
        while (true) {
            val line = readLine(input) ?: return
            if (line.isEmpty()) break
            if (headers.size > MAX_HEADERS) {
                httpError(output, 431, "Headers Too Large")
                return
            }
            val lower = line.lowercase()
            if (lower.startsWith("proxy-authorization:")) {
                authorized = checkBasicAuth(line.substringAfter(':').trim())
            } else if (!lower.startsWith("proxy-connection:")) {
                headers += line
            }
        }
        if (!authorized) {
            output.write(
                ("HTTP/1.1 407 Proxy Authentication Required\r\n" +
                    "Proxy-Authenticate: Basic realm=\"Hero VPN\"\r\n" +
                    "Content-Length: 0\r\nConnection: close\r\n\r\n")
                    .toByteArray(Charsets.US_ASCII)
            )
            output.flush()
            return
        }
        if (method == "CONNECT") {
            val endpoint = parseHostPort(target, 443) ?: run {
                httpError(output, 400, "Bad Request")
                return
            }
            if (!isValidTarget(endpoint.first, endpoint.second)) {
                httpError(output, 403, "Forbidden")
                return
            }
            val remote = dial(endpoint.first, endpoint.second) ?: run {
                httpError(output, 502, "Bad Gateway")
                return
            }
            output.write(
                "HTTP/1.1 200 Connection Established\r\n\r\n"
                    .toByteArray(Charsets.US_ASCII)
            )
            output.flush()
            relay(client, input, remote)
            return
        }
        // طلب HTTP مطلق: http://host[:port]/path
        val parsed = parseAbsoluteHttp(target) ?: run {
            httpError(output, 400, "Bad Request")
            return
        }
        val (host, targetPort, path) = parsed
        if (!isValidTarget(host, targetPort)) {
            httpError(output, 403, "Forbidden")
            return
        }
        val remote = dial(host, targetPort) ?: run {
            httpError(output, 502, "Bad Gateway")
            return
        }
        val head = buildString {
            append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
            var hasHost = false
            for (header in headers) {
                if (header.lowercase().startsWith("host:")) hasHost = true
                append(header).append("\r\n")
            }
            if (!hasHost) append("Host: ").append(host).append("\r\n")
            append("\r\n")
        }
        remote.getOutputStream().write(head.toByteArray(Charsets.US_ASCII))
        remote.getOutputStream().flush()
        relay(client, input, remote)
    }

    private fun checkBasicAuth(value: String): Boolean {
        if (!value.startsWith("Basic ", ignoreCase = true)) return false
        val decoded = runCatching {
            String(
                Base64.getDecoder().decode(value.substring(6).trim()),
                Charsets.UTF_8
            )
        }.getOrNull() ?: return false
        val colon = decoded.indexOf(':')
        if (colon < 0) return false
        return constantTimeEquals(decoded.substring(0, colon), username) &&
            constantTimeEquals(decoded.substring(colon + 1), password)
    }

    private fun httpError(output: OutputStream, code: Int, text: String) {
        runCatching {
            output.write(
                "HTTP/1.1 $code $text\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    .toByteArray(Charsets.US_ASCII)
            )
            output.flush()
        }
    }

    // ---------------- مشترك ----------------

    /**
     * فتح اتصال صادر عادي: يمر عبر نفق VPN ما دام Split مطفأً.
     * يُحلّ الاسم مرة واحدة، تُفحص كل نتائجه، ويُتصل بالعنوان
     * المفحوص نفسه حتى لا يصل عميل LAN لخدمة محلية عبر اسم نطاق
     * يحلّ لعنوان خاص (ولا سباق DNS بين الفحص والاتصال).
     */
    private fun dial(host: String, port: Int): Socket? {
        if (stopped.get()) return null
        val addresses = runCatching { InetAddress.getAllByName(host) }
            .getOrNull() ?: return null
        if (addresses.isEmpty()) return null
        if (!allowPrivateTargets && addresses.any { isPrivate(it) }) {
            return null
        }
        for (address in addresses) {
            val socket = Socket()
            liveSockets += socket
            try {
                socket.connect(InetSocketAddress(address, port), DIAL_TIMEOUT_MS)
                socket.tcpNoDelay = true
                if (stopped.get()) {
                    liveSockets -= socket
                    runCatching { socket.close() }
                    return null
                }
                return socket
            } catch (e: Exception) {
                liveSockets -= socket
                runCatching { socket.close() }
            }
        }
        return null
    }

    private fun isPrivate(address: InetAddress): Boolean =
        address.isLoopbackAddress || address.isSiteLocalAddress ||
            address.isLinkLocalAddress || address.isAnyLocalAddress ||
            address.isMulticastAddress

    /** فحص شكلي سريع؛ فحص العناوين الخاصة الفعلي في dial. */
    private fun isValidTarget(host: String, port: Int): Boolean {
        if (port !in 1..65535 || host.isBlank() || host.length > 253) return false
        if (host.any { it.isWhitespace() || it.isISOControl() }) return false
        return true
    }

    private fun relay(client: Socket, clientIn: InputStream, remote: Socket) {
        // مهلة خمول: جلسة صامتة بعد المصادقة لا تحجز تصريحاً للأبد
        client.soTimeout = RELAY_IDLE_TIMEOUT_MS
        remote.soTimeout = RELAY_IDLE_TIMEOUT_MS
        val up = Thread {
            pump(clientIn, remote.getOutputStream(), bytesUp)
            runCatching { remote.shutdownOutput() }
        }
        up.isDaemon = true
        up.start()
        pump(remote.getInputStream(), client.getOutputStream(), bytesDown)
        runCatching { client.shutdownOutput() }
        liveSockets -= remote
        runCatching { remote.close() }
        up.join(RELAY_JOIN_MS)
    }

    private fun pump(input: InputStream, output: OutputStream, counter: AtomicLong) {
        val buffer = ByteArray(32 * 1024)
        try {
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                output.write(buffer, 0, read)
                output.flush()
                counter.addAndGet(read.toLong())
                publishStats()
            }
        } catch (e: Exception) {
            // أُغلق أحد الطرفين
        }
    }

    private fun readExactly(input: InputStream, count: Int): ByteArray? {
        if (count < 0 || count > MAX_HANDSHAKE_BYTES) return null
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buffer, offset, count - offset)
            if (read < 0) return null
            offset += read
        }
        return buffer
    }

    private fun readLine(input: InputStream): String? {
        val builder = StringBuilder()
        while (builder.length <= MAX_LINE_BYTES) {
            val byte = input.read()
            if (byte < 0) return if (builder.isEmpty()) null else builder.toString()
            if (byte == '\n'.code) {
                return builder.toString().trimEnd('\r')
            }
            builder.append(byte.toChar())
        }
        return null
    }

    private fun parseHostPort(value: String, defaultPort: Int): Pair<String, Int>? {
        val trimmed = value.trim()
        if (trimmed.startsWith("[")) {
            val close = trimmed.indexOf(']')
            if (close < 0) return null
            val host = trimmed.substring(1, close)
            val rest = trimmed.substring(close + 1)
            val port = if (rest.isEmpty()) {
                defaultPort
            } else {
                rest.removePrefix(":").toIntOrNull() ?: return null
            }
            return host to port
        }
        val colon = trimmed.lastIndexOf(':')
        if (colon < 0) return trimmed to defaultPort
        val port = trimmed.substring(colon + 1).toIntOrNull() ?: return null
        return trimmed.substring(0, colon) to port
    }

    private fun parseAbsoluteHttp(url: String): Triple<String, Int, String>? {
        if (!url.startsWith("http://", ignoreCase = true)) return null
        val rest = url.substring(7)
        val slash = rest.indexOf('/')
        val authority = if (slash < 0) rest else rest.substring(0, slash)
        val path = if (slash < 0) "/" else rest.substring(slash)
        val endpoint = parseHostPort(authority, 80) ?: return null
        return Triple(endpoint.first, endpoint.second, path)
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        val left = a.toByteArray(Charsets.UTF_8)
        val right = b.toByteArray(Charsets.UTF_8)
        var diff = left.size xor right.size
        val max = maxOf(left.size, right.size)
        for (i in 0 until max) {
            val l = if (i < left.size) left[i].toInt() else 0
            val r = if (i < right.size) right[i].toInt() else 0
            diff = diff or (l xor r)
        }
        return diff == 0
    }

    companion object {
        private const val BACKLOG = 64
        private const val MAX_CONNECTIONS = 64
        private const val HANDSHAKE_TIMEOUT_MS = 15_000
        private const val DIAL_TIMEOUT_MS = 15_000
        private const val RELAY_JOIN_MS = 2_000L
        private const val RELAY_IDLE_TIMEOUT_MS = 600_000
        private const val MAX_HANDSHAKE_BYTES = 4096
        private const val MAX_LINE_BYTES = 8192
        private const val MAX_HEADERS = 100
        private const val SOCKS_VERSION = 5
        private const val AUTH_USER_PASS = 2
        private const val CMD_CONNECT = 1
        private const val ATYP_IPV4 = 1
        private const val ATYP_DOMAIN = 3
        private const val ATYP_IPV6 = 4
        private const val REP_SUCCESS = 0
        private const val REP_NOT_ALLOWED = 2
        private const val REP_HOST_UNREACHABLE = 4
        private const val REP_COMMAND_NOT_SUPPORTED = 7
        private const val REP_ADDRESS_NOT_SUPPORTED = 8
    }
}
