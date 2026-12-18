package com.auravpn.app.ssh

import com.auravpn.app.ui.L10n

import com.auravpn.app.data.Hostname
import com.auravpn.app.data.SshConnectionMethod
import com.auravpn.app.data.SshProfile
import com.jcraft.jsch.ChannelDirectTCPIP
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.SocketFactory
import com.jcraft.jsch.UserInfo
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/** فتح قنوات TCP عبر SSH — يتيح اختبار الجسر محلياً دون سيرفر حقيقي */
fun interface SshTcpOpener {
    fun openTcp(host: String, port: Int): TcpChannel
}

/** قناة TCP مفتوحة عبر SSH (direct-tcpip) */
class TcpChannel(
    val input: InputStream,
    val output: OutputStream,
    private val closeAction: () -> Unit
) {
    fun close() = runCatching { closeAction() }
}

/**
 * طبقة نقل SSH من كتابتنا:
 * TCP محمي بـ VpnService.protect() ← payload اختياري ← TLS اختياري
 * بـ SNI وتثبيت بصمة الشهادة ← SSH (JSch) فوق نفس السوكيت.
 * لا تُسجَّل أي أسرار هنا؛ رسائل المراحل عامة فقط.
 */
class SshConnection(
    private val profile: SshProfile,
    private val protectSocket: (Socket) -> Boolean,
    private val onPhase: (SshPhase) -> Unit,
    private val log: (String) -> Unit,
    private val onLearnedHostKey: (String) -> Unit,
    private val onLearnedTlsCert: (String) -> Unit = {}
) : SshTcpOpener {
    @Volatile private var session: Session? = null
    @Volatile private var rawSocket: Socket? = null

    val isConnected: Boolean get() = session?.isConnected == true

    fun connect() {
        try {
            connectInternal()
        } catch (e: Exception) {
            // فشل بعد فتح TCP (payload/TLS/auth) لا يترك سوكيتاً
            // مفتوحاً يعتمد على teardown المستدعي أو GC
            runCatching { rawSocket?.close() }
            rawSocket = null
            throw e
        }
    }

    private fun connectInternal() {
        val targetPort = if (profile.tlsEnabled) profile.tlsPort else profile.sshPort
        onPhase(SshPhase.CONNECTING_TCP)
        log(L10n.t("اتصال TCP بـ ${profile.host}:$targetPort …"))

        val socket = Socket()
        rawSocket = socket
        // حماية السوكيت من الدخول في النفق نفسه قبل الاتصال؛
        // فشل الحماية = فشل اتصال، لا ترافيك يدور أو يتسرب صامتاً
        if (!protectSocket(socket)) {
            runCatching { socket.close() }
            throw IllegalStateException(
                L10n.t("تعذر حماية سوكيت الاتصال من النفق — أوقفنا الاتصال.")
            )
        }
        socket.tcpNoDelay = true
        socket.connect(InetSocketAddress(profile.host, targetPort), CONNECT_TIMEOUT_MS)
        log(L10n.t("تم اتصال TCP"))

        var stream: Socket = socket

        log(L10n.t("طريقة الاتصال: ${profile.effectiveMethod().label}"))
        val payload = PayloadExpander.expand(
            profile.effectivePayload(), profile.host, targetPort, profile.effectiveSni()
        )
        if (payload.isNotEmpty()) {
            stream.getOutputStream().write(payload.toByteArray(Charsets.UTF_8))
            stream.getOutputStream().flush()
            log(L10n.t("أُرسل payload مخصص (${payload.length} حرفاً)"))
        }

        if (profile.tlsEnabled) {
            onPhase(SshPhase.TLS_HANDSHAKE)
            stream = wrapTls(stream)
            log(L10n.t("اكتمل TLS handshake"))
        }

        onPhase(SshPhase.SSH_AUTH)
        val jsch = JSch()
        if (profile.privateKey.isNotBlank()) {
            jsch.addIdentity(
                "hero-profile",
                profile.privateKey.toByteArray(Charsets.UTF_8),
                null,
                profile.keyPassphrase.takeIf { it.isNotEmpty() }
                    ?.toByteArray(Charsets.UTF_8)
            )
        }
        jsch.hostKeyRepository = FingerprintHostKeyRepository(
            expected = profile.hostKeyFingerprint,
            onLearned = { fp ->
                log(L10n.t("تحذير: لم تكن بصمة host key محفوظة؛ اعتمدنا بصمة السيرفر الحالية (TOFU) وحفظناها للتحقق لاحقاً"))
                onLearnedHostKey(fp)
            }
        )

        val prepared = stream
        val sess = jsch.getSession(profile.username, profile.host, profile.sshPort)
        sess.setSocketFactory(object : SocketFactory {
            override fun createSocket(host: String?, port: Int): Socket = prepared
            override fun getInputStream(socket: Socket?): InputStream =
                prepared.getInputStream()
            override fun getOutputStream(socket: Socket?): OutputStream =
                prepared.getOutputStream()
        })
        if (profile.password.isNotEmpty()) {
            sess.setPassword(profile.password)
        }
        sess.userInfo = object : UserInfo {
            override fun getPassphrase(): String? =
                profile.keyPassphrase.takeIf { it.isNotEmpty() }
            override fun getPassword(): String? =
                profile.password.takeIf { it.isNotEmpty() }
            override fun promptPassword(message: String?): Boolean =
                profile.password.isNotEmpty()
            override fun promptPassphrase(message: String?): Boolean =
                profile.keyPassphrase.isNotEmpty()
            override fun promptYesNo(message: String?): Boolean = false
            override fun showMessage(message: String?) {}
        }
        sess.setConfig("StrictHostKeyChecking", "yes")
        sess.setConfig("PreferredAuthentications", "publickey,password,keyboard-interactive")
        sess.serverAliveInterval = 15_000
        sess.serverAliveCountMax = 4
        sess.timeout = CONNECT_TIMEOUT_MS
        sess.connect(CONNECT_TIMEOUT_MS)
        session = sess
        log(L10n.t("نجح SSH auth — النفق جاهز"))
    }

    /** فتح قناة direct-tcpip إلى host:port عبر السيرفر */
    override fun openTcp(host: String, port: Int): TcpChannel {
        val sess = session ?: throw IllegalStateException(L10n.t("SSH غير متصل"))
        val channel = sess.openChannel("direct-tcpip") as ChannelDirectTCPIP
        channel.setHost(host)
        channel.setPort(port)
        channel.setOrgIPAddress("127.0.0.1")
        channel.setOrgPort(0)
        val input = channel.inputStream
        val output = channel.outputStream
        channel.connect(CHANNEL_TIMEOUT_MS)
        return TcpChannel(input, output) { runCatching { channel.disconnect() } }
    }

    fun disconnect() {
        // إغلاق السوكيت الخام أولاً: ينهار أي connect/handshake/auth
        // حاجب فوراً حتى قبل إسناد session، فلا ينتظر الفصل المهلة
        val socket = rawSocket
        rawSocket = null
        runCatching { socket?.close() }
        val current = session
        session = null
        runCatching { current?.disconnect() }
    }

    private fun wrapTls(socket: Socket): Socket {
        val pin = normalizeFingerprint(profile.tlsCertFingerprintSha256)
        val trustManager: X509TrustManager = if (pin.isNotEmpty()) {
            // شهادة ذاتية التوقيع متوقعة: التحقق يكون بتثبيت بصمتها فقط
            object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    val cert = chain?.firstOrNull()
                        ?: throw java.security.cert.CertificateException(L10n.t("لا شهادة من السيرفر"))
                    val actual = sha256Hex(cert.encoded)
                    if (!actual.equals(pin, ignoreCase = true)) {
                        throw java.security.cert.CertificateException(
                            L10n.t("بصمة شهادة TLS لا تطابق البروفايل")
                        )
                    }
                }
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
        } else {
            // بدون بصمة (حسابات SSH/TLS جاهزة مثلاً): TOFU — قبول أول شهادة
            // مع التقاط بصمتها لحفظها في البروفايل والتحقق الصارم بعد ذلك.
            object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    val cert = chain?.firstOrNull()
                        ?: throw java.security.cert.CertificateException(L10n.t("لا شهادة من السيرفر"))
                    log(L10n.t("تحذير: لم تكن بصمة شهادة TLS محفوظة؛ اعتمدنا شهادة السيرفر الحالية (TOFU) وحفظنا بصمتها للتحقق لاحقاً"))
                    onLearnedTlsCert(sha256Hex(cert.encoded))
                }
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
        }
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf<TrustManager>(trustManager), null)
        val ssl = context.socketFactory.createSocket(
            socket, profile.host, profile.tlsPort, true
        ) as SSLSocket
        val params = ssl.sslParameters
        val sni = profile.effectiveSni()
        // SNI صريح في ClientHello (server_name) — لا نعتمد على اسم
        // الـ peer الذي مررناه لإنشاء السوكيت (profile.host)، فالمضيف
        // SNI قد يختلف عنه عمداً. لا نثق بـ SNIHostName وحده: بعض
        // التنفيذات تقبل عنوان IP حرفياً وترسله كـ server_name، وهو
        // غير صالح في TLS وقد ترفضه السيرفرات؛ لذا نتحقق بأن القيمة
        // اسم نطاق صالح قبل إرسالها، وإلا لا يُرسل SNI أصلاً ويقول
        // السجل ذلك صراحة بدل ادعاء إرساله. وفي طريقة المضيف SNI
        // (اختيار صريح من المستخدم، ومتحقق منه عند الحفظ) الفشل خطأ
        // قاطع، لا اتصال صامت من غير SNI.
        // التحقق من الشهادة هنا بالبصمة/TOFU أعلاه فقط، لا باسم
        // المضيف (endpointIdentificationAlgorithm غير مضبوط عمداً)،
        // فاختلاف SNI عن host لا يُفشل المصافحة بذاته.
        val sniApplied = Hostname.isValid(sni) &&
            runCatching {
                params.serverNames = listOf(SNIHostName(sni))
                params.serverNames?.any {
                    it is SNIHostName && it.asciiName == sni
                } == true
            }.getOrDefault(false)
        if (!sniApplied) {
            params.serverNames = emptyList()
            if (profile.effectiveMethod() ==
                SshConnectionMethod.SNI
            ) {
                runCatching { ssl.close() }
                throw IllegalStateException(
                    L10n.t("تعذر إرسال المضيف SNI ($sni) في TLS handshake — راجع اسم المضيف SNI في البروفايل.")
                )
            }
        }
        // فقط البروتوكولات التي يدعمها الجهاز فعلاً (TLSv1.3 من Android 10)
        val supported = ssl.enabledProtocols.toSet()
        params.protocols = arrayOf("TLSv1.3", "TLSv1.2")
            .filter { it in supported }.toTypedArray()
        ssl.sslParameters = params
        ssl.soTimeout = CONNECT_TIMEOUT_MS
        if (sniApplied) {
            log(L10n.t("TLS handshake باسم المضيف SNI: $sni"))
        } else {
            log(
                L10n.t("مش هيتبعت مضيف SNI في TLS handshake: «$sni» عنوان IP أو اسم غير صالح كـ SNI. لو السيرفر محتاج SNI اختر طريقة «المضيف SNI» واكتب اسم نطاق.")
            )
        }
        ssl.startHandshake()
        ssl.soTimeout = 0
        return ssl
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 20_000
        private const val CHANNEL_TIMEOUT_MS = 15_000

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) }

        /** توحيد صيغة البصمة: إزالة SHA256: والفواصل والمسافات */
        fun normalizeFingerprint(raw: String): String =
            raw.trim()
                .removePrefix("SHA256:")
                .removePrefix("sha256:")
                .replace(":", "")
                .replace(" ", "")
                .trimEnd('=')
    }
}

/**
 * تحقق host key ببصمة SHA256 (صيغة OpenSSH: base64 لملخص مفتاح المضيف).
 * إن وُجدت بصمة في البروفايل فالمطابقة إلزامية؛ وإن غابت فـ TOFU:
 * قبول أول مرة مع إبلاغ الواجهة لحفظ البصمة والتحذير.
 */
private class FingerprintHostKeyRepository(
    private val expected: String,
    private val onLearned: (String) -> Unit
) : HostKeyRepository {

    override fun check(host: String?, key: ByteArray?): Int {
        if (key == null) return HostKeyRepository.NOT_INCLUDED
        val digest = MessageDigest.getInstance("SHA-256").digest(key)
        val fingerprint = "SHA256:" + android.util.Base64.encodeToString(
            digest, android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
        )
        val expectedNorm = SshConnection.normalizeFingerprint(expected)
        if (expectedNorm.isEmpty()) {
            onLearned(fingerprint)
            return HostKeyRepository.OK
        }
        val actualNorm = SshConnection.normalizeFingerprint(fingerprint)
        // البروفايل قد يحمل البصمة بصيغة hex أيضاً
        val actualHex = digest.joinToString("") { "%02x".format(it) }
        return if (actualNorm == expectedNorm || actualHex.equals(expectedNorm, true)) {
            HostKeyRepository.OK
        } else {
            HostKeyRepository.CHANGED
        }
    }

    override fun add(hostkey: HostKey?, ui: UserInfo?) {}
    override fun remove(host: String?, type: String?) {}
    override fun remove(host: String?, type: String?, key: ByteArray?) {}
    override fun getKnownHostsRepositoryID(): String = "hero-profile"
    override fun getHostKey(): Array<HostKey> = emptyArray()
    override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
}
