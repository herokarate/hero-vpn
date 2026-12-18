package com.auravpn.app.openvpn

import com.auravpn.app.ui.L10n

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import com.auravpn.app.data.FreeServersCache
import com.auravpn.app.data.OpenVpnProfile
import com.auravpn.app.data.SplitMode
import com.auravpn.app.data.SplitTunnelConfig
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * محرك OpenVPN لـ Hero VPN (GPL-3.0).
 *
 * التصميم: عملية OpenVPN 2.x أصلية (libheroopenvpn.so في jniLibs، ثنائي
 * PIE بربط static كامل: OpenVPN + OpenSSL + LZO + LZ4) تُشغَّل كعملية
 * منفصلة من nativeLibraryDir، ويتحكم بها هذا المحرك عبر management
 * interface على Unix socket في cacheDir — نفس معمارية ics-openvpn
 * المجرّبة، لكن بغراء Kotlin مكتوب هنا من الصفر:
 *
 * - config يُمرَّر عبر stdin (لا ملف config على القرص، لا أسرار في argv).
 * - اسم المستخدم/كلمة المرور عبر management-query-passwords فقط.
 * - سوكيتات OpenVPN الخارجية تُحمى بـ VpnService.protect() عند طلب
 *   PROTECTFD (يصل الـ fd عبر SCM_RIGHTS على سوكيت الإدارة).
 * - عناوين/DNS/مسارات مدفوعة من السيرفر تصل كطلبات NEED-OK
 *   ‏(IFCONFIG/ROUTE/DNSSERVER/...) وتُبنى بها واجهة TUN عبر
 *   VpnService.Builder هنا، ثم يُرسَل TUN fd للعملية عند OPENTUN.
 * - مراحل من STATE، عدادات من BYTECOUNT كل ثانيتين، سجل من LOG
 *   بعد تنقيته من أي بيانات اعتماد.
 *
 * [connect] حاجبة حتى قيام النفق فعلياً (STATE CONNECTED) أو ترمي
 * IllegalStateException برسالة عربية آمنة. [disconnect] غير حاجبة
 * عملياً وآمنة للاستدعاء المتكرر ومن أي خيط، ولا تستدعي onPhase
 * (الخدمة تدير حالة الواجهة عند الفصل).
 *
 * شرط نشر: يجب استخراج jniLibs فعلياً على الجهاز
 * ‏(packaging.jniLibs.useLegacyPackaging=true أو extractNativeLibs)
 * وإلا لن يوجد ملف قابل للتنفيذ في nativeLibraryDir.
 */
class OpenVpnEngine(
    private val service: VpnService,
    private val profile: OpenVpnProfile,
    private val dnsOverride: List<String>,
    private val mtuOverride: Int?,
    private val splitTunnel: SplitTunnelConfig,
    private val onPhase: (OpenVpnPhase) -> Unit,
    private val log: (String) -> Unit,
    private val onStats: (rx: Long, tx: Long) -> Unit,
    /**
     * طلب رمز تحقق 2FA من المستخدم وقت الاتصال (static/dynamic
     * challenge). حاجبة حتى الإدخال/الإلغاء؛ null = إلغاء.
     * الرمز لا يُحفظ ولا يُسجَّل أبداً.
     */
    private val onChallenge: (prompt: String, echo: Boolean) -> String? =
        { _, _ -> null }
) {
    // ---- حالة الاتصال ----
    private val stopped = AtomicBoolean(false)
    private val connectLatch = CountDownLatch(1)
    @Volatile private var connectError: String? = null
    @Volatile private var connectedOnce = false
    @Volatile private var authFailed = false
    @Volatile private var lastState: String? = null
    @Volatile private var sawServerReply = false
    @Volatile private var udpHintLogged = false
    @Volatile private var tlsErrorReconnects = 0
    /** بداية انتظار رمز تحقق، لتمديد مهلة الاتصال أثناء كتابته. */
    @Volatile private var challengeStartedAtMs = 0L
    /** مجموع مدد انتظار رمز التحقق، يُطرح من ساعة مراقب التعليق. */
    @Volatile private var challengeTotalMs = 0L
    /** معرّف خادم VPN Gate الحر لتغذية ذاكرة الفحص بالنتيجة الحقيقية. */
    @Volatile private var freeServerId: String? = null
    @Volatile private var connectStartedAtMs = 0L
    /** آخر رمز مُدخل، لتنقيته من أي سطر سجل إن ظهر فيه. */
    @Volatile private var lastChallengeCode: String? = null

    @Volatile private var process: Process? = null
    @Volatile private var mgmtSocket: LocalSocket? = null
    @Volatile private var serverSocket: LocalServerSocket? = null
    @Volatile private var socketFile: File? = null
    private val fdQueue = ArrayDeque<FileDescriptor>()
    private val writeLock = Any()

    // ---- إعداد TUN المتراكم من طلبات NEED-OK ----
    private class TunConfig {
        var localIp4: String? = null
        var localPrefix4: Int = 32
        var remoteGw4: String? = null
        var localIp6: String? = null
        var localPrefix6: Int = 128
        var mtu: Int = 1500
        val dnsServers = mutableListOf<String>()
        val searchDomains = mutableListOf<String>()
        val routesIncluded = mutableListOf<CidrRoutes.Cidr>()
        val routesExcluded = mutableListOf<CidrRoutes.Cidr>()
        var httpProxyHost: String? = null
        var httpProxyPort: Int = 0

        fun snapshot(): String = listOf(
            localIp4, localPrefix4, localIp6, localPrefix6, mtu,
            dnsServers.joinToString(","), searchDomains.joinToString(","),
            routesIncluded.joinToString(","), routesExcluded.joinToString(","),
            httpProxyHost, httpProxyPort
        ).joinToString("|")
    }

    private var tunConfig = TunConfig()
    private var lastTunSnapshot: String? = null

    private val secrets: List<String> = buildList {
        if (profile.password.isNotEmpty()) add(profile.password)
        if (profile.username.length >= 2) add(profile.username)
    }

    /** آخر BYTECOUNT من قناة الإدارة؛ كشف محرك معلّق بعد الاتصال. */
    @Volatile var lastByteCountAtMs: Long = 0L
        private set

    /** العملية حية وقناة الإدارة ترد بعدّادات حديثة؟ */
    fun isAlive(): Boolean {
        val proc = process ?: return false
        if (!proc.isAlive || stopped.get()) return false
        if (!connectedOnce) return true
        val last = lastByteCountAtMs
        return last == 0L ||
            System.currentTimeMillis() - last < BYTECOUNT_STALE_MS
    }

    // ================================================================
    // واجهة عامة
    // ================================================================

    fun connect() {
        val sanitized = try {
            OpenVpnConfigSanitizer.sanitize(profile.config)
        } catch (e: IllegalArgumentException) {
            throw IllegalStateException(e.message ?: L10n.t("ملف OpenVPN غير صالح"))
        }
        if (sanitized.needsUsernamePassword && profile.username.isEmpty()) {
            throw IllegalStateException(
                L10n.t("السيرفر يطلب اسم مستخدم وكلمة مرور. افتح «بيانات الدخول» ") +
                    L10n.t("في بروفايل OpenVPN وأدخلهما ثم اتصل.")
            )
        }
        val exe = File(service.applicationInfo.nativeLibraryDir, EXECUTABLE_NAME)
        if (!exe.exists() || !exe.canExecute()) {
            log(L10n.t("مكوّن OpenVPN الأصلي غير مستخرج على الجهاز (nativeLibraryDir)"))
            throw IllegalStateException(
                L10n.t("مكوّن OpenVPN غير متاح في هذا البناء على جهازك. حدّث التطبيق أو أعد تثبيته.")
            )
        }

        // تسجيل نتيجة الفحص للمجاني وحده؛ خفض TLS لا علاقة له
        if (profile.freeSource) {
            freeServerId =
                "ovpn:${sanitized.remoteHost}:${sanitized.remotePort}:${sanitized.protocol}"
        }
        connectStartedAtMs = System.currentTimeMillis()
        onPhase(OpenVpnPhase.CONNECTING)
        try {
            startManagementServer()
            startProcess(exe, sanitized)
        } catch (e: IllegalStateException) {
            cleanupAfterFailure()
            throw e
        } catch (e: Exception) {
            cleanupAfterFailure()
            throw IllegalStateException(L10n.t("تعذر بدء محرك OpenVPN على الجهاز. أعد المحاولة."))
        }

        startStallWatchdog(sanitized)
        // مهلة الاتصال تتمدد أثناء انتظار رمز تحقق من المستخدم
        // حتى لا يموت اتصال 2FA سليم وهو يكتب الرمز
        var deadlineMs = System.currentTimeMillis() + CONNECT_TIMEOUT_MS
        var finished = false
        while (!finished) {
            val waitMs = deadlineMs - System.currentTimeMillis()
            if (waitMs <= 0L) break
            finished = connectLatch.await(
                minOf(waitMs, 1_000L), TimeUnit.MILLISECONDS
            )
            val challengeAt = challengeStartedAtMs
            if (!finished && challengeAt > 0L) {
                deadlineMs = maxOf(
                    deadlineMs,
                    challengeAt + OpenVpnChallengeState.REQUEST_TIMEOUT_MS +
                        CHALLENGE_GRACE_MS
                )
            }
        }
        if (!finished) {
            val udpNoReply = OpenVpnDiagnostics.isUdpNoReply(
                protocol = protocolOf(sanitized),
                lastState = lastState,
                sawServerReply = sawServerReply
            )
            if (udpNoReply) log(OpenVpnDiagnostics.udpNoReplyMessage())
            disconnect()
            throw IllegalStateException(
                if (udpNoReply) OpenVpnDiagnostics.udpNoReplyMessage()
                else L10n.t("انتهت مهلة الاتصال بسيرفر OpenVPN ولم تكتمل المصافحة. جرّب خادم TCP 443 آخر من القائمة، أو شبكة أخرى، أو تحقق من الملف.")
            )
        }
        connectError?.let { message ->
            cleanupAfterFailure()
            throw IllegalStateException(message)
        }
        if (stopped.get()) {
            throw IllegalStateException(L10n.t("تم إلغاء الاتصال"))
        }
        // متصل: خيط الإدارة يستمر في الخلفية (عدادات/مراحل/إعادة اتصال داخلية)
    }


    private fun protocolOf(sanitized: OpenVpnConfigSanitizer.Result): String =
        sanitized.protocol

    /**
     * مراقب تعليق الاتصال — ضمان عدم تكرار مشكلة أحمد
     * (2026-12-17): خوادم مجانية علّقت في WAIT فألغاها يدوياً
     * كل مرة. القواعد:
     * - بروفايل مجاني (freeSource) صامت تماماً بلا أي رد:
     *   فشل واضح خلال 15 ثانية، TCP أو UDP.
     * - بروفايل مجاني ردّ ثم علّق (AUTH بلا اكتمال مثلاً):
     *   فشل خلال 45 ثانية إن لم يقم النفق (كانت 30 وقتلت
     *   مصافحات SoftEther بطيئة شرعية على شبكة موبايل).
     * - بروفايل خاص UDP صامت: الفشل السريع القائم عند 25 ثانية.
     * - بروفايلات خاصة أخرى: مهلة الاتصال الكاملة كما كانت.
     * أي رد من السيرفر يلغي قاعدة الصمت، وانتظار رمز تحقق
     * 2FA من المستخدم يعلّق المراقب حتى لا يموت اتصال سليم.
     * الفشل هنا يصل للواجهة ERROR فتنتقل سلسلة الخوادم
     * المجانية تلقائياً للتالي بدل انتظار إلغاء يدوي.
     */
    private fun startStallWatchdog(sanitized: OpenVpnConfigSanitizer.Result) {
        val protocol = protocolOf(sanitized)
        val free = profile.freeSource
        if (!free && protocol != "udp") return
        val startedAt = System.currentTimeMillis()
        Thread({
            try {
                while (!stopped.get() && !connectedOnce) {
                    Thread.sleep(500L)
                    if (stopped.get() || connectedOnce) break
                    // أثناء كتابة رمز تحقق لا نحسب تعليقاً
                    if (challengeStartedAtMs > 0L) continue
                    val elapsed = System.currentTimeMillis() - startedAt -
                        challengeTotalMs
                    if (free && elapsed >= FREE_HINT_MS && !udpHintLogged &&
                        !sawServerReply
                    ) {
                        udpHintLogged = true
                        log(OpenVpnDiagnostics.freeStallHintMessage())
                    }
                    val failure = OpenVpnDiagnostics.stallFailure(
                        elapsedMs = elapsed,
                        freeProfile = free,
                        protocol = protocol,
                        lastState = lastState,
                        sawServerReply = sawServerReply,
                        waitingChallenge = challengeStartedAtMs > 0L
                    )
                    if (failure != null) {
                        if (!sawServerReply) recordFreeProbeResult(null)
                        log(failure)
                        failConnect(failure)
                        sendManagement("signal SIGINT\n")
                        break
                    }
                }
            } catch (e: InterruptedException) {
                // انتهى الاتصال قبل المهلة
            }
        }, "hero-openvpn-stall-watchdog").apply { isDaemon = true }.start()
    }

    fun disconnect() {
        OpenVpnChallengeState.cancel()
        if (!stopped.compareAndSet(false, true)) return
        // إن كنا ما زلنا داخل connect() فحرّره برسالة إلغاء
        if (!connectedOnce && connectError == null) {
            connectError = L10n.t("تم إلغاء الاتصال")
        }
        connectLatch.countDown()
        sendManagement("signal SIGINT\n")
        val proc = process
        Thread({
            try {
                if (proc != null && !proc.waitFor(2, TimeUnit.SECONDS)) {
                    proc.destroy()
                    if (!proc.waitFor(1, TimeUnit.SECONDS)) proc.destroyForcibly()
                }
            } catch (e: Exception) {
                runCatching { proc?.destroyForcibly() }
            } finally {
                closeSockets()
            }
        }, "hero-openvpn-reaper").apply { isDaemon = true }.start()
    }

    // ================================================================
    // بدء العملية وسوكيت الإدارة
    // ================================================================

    private fun startManagementServer() {
        // اسم فريد لكل محرك: reaper محرك قديم لا يحذف سوكيت الجديد
        // عند إعادة الاتصال/التبديل السريع (سباق كان يفشل المحاولة)
        val unique = java.util.UUID.randomUUID().toString().take(8)
        val file = File(service.cacheDir, "hero-ovpn-mgmt-$unique.sock")
        socketFile = file
        val local = LocalSocket()
        var bound = false
        var lastError: Exception? = null
        repeat(8) {
            if (!bound) {
                try {
                    local.bind(
                        LocalSocketAddress(
                            file.absolutePath,
                            LocalSocketAddress.Namespace.FILESYSTEM
                        )
                    )
                    bound = true
                } catch (e: IOException) {
                    lastError = e
                    Thread.sleep(200)
                }
            }
        }
        if (!bound) throw IllegalStateException(L10n.t("تعذر فتح قناة التحكم بمحرك OpenVPN"))
        serverSocket = LocalServerSocket(local.fileDescriptor)
        Thread({ managementLoop() }, "hero-openvpn-mgmt").apply { isDaemon = true }.start()
    }

    private fun startProcess(exe: File, sanitized: OpenVpnConfigSanitizer.Result) {
        val config = buildConfig(sanitized)
        val builder = ProcessBuilder(exe.absolutePath, "--config", "stdin")
            .directory(service.cacheDir)
            .redirectErrorStream(true)
        builder.environment()["TMPDIR"] = service.cacheDir.absolutePath
        val proc = builder.start()
        process = proc
        Thread({ drainProcessOutput(proc) }, "hero-openvpn-stdout")
            .apply { isDaemon = true }.start()
        Thread({ watchProcess(proc) }, "hero-openvpn-watch")
            .apply { isDaemon = true }.start()
        // config عبر stdin ثم إغلاقه؛ لا أسرار في argv ولا على القرص
        proc.outputStream.use { it.write(config.toByteArray(Charsets.UTF_8)) }
    }

    private fun buildConfig(sanitized: OpenVpnConfigSanitizer.Result): String {
        val sockPath = socketFile!!.absolutePath
        val sb = StringBuilder()
        sb.append("# Hero VPN OpenVPN engine\n")
        sb.append("management ").append(sockPath).append(" unix\n")
        sb.append("management-client\n")
        sb.append("management-query-passwords\n")
        sb.append("management-hold\n")
        sb.append("machine-readable-output\n")
        sb.append("allow-recursive-routing\n")
        sb.append("ifconfig-nowarn\n")
        sb.append("setenv IV_GUI_VER HeroVPN\n")
        sb.append("verb 3\n")
        sb.append(sanitized.config).append('\n')
        if (profile.legacyTlsCompat) {
            // توافق TLS القديم وقت الاتصال فقط لبروفايل معلّم
            // بـ legacyTlsCompat؛ لا يعيش في config المحفوظ ولا المصدَّر
            sb.append("tls-version-min 1.0\n")
            sb.append("tls-cipher DEFAULT:@SECLEVEL=0\n")
            log(
                L10n.t("تنبيه: توافق TLS قديم مفعّل لهذا البروفايل فقط (TLS 1.0/شهادة قديمة) — التشفير والتحقق من CA قائمان.")
            )
        }
        if (!sanitized.hasPingConfig) {
            // كشف نفق ميت صامتاً (NAT/تبديل شبكة) بدل «متصل» للأبد
            sb.append("ping 10\n")
            sb.append("ping-restart 60\n")
        }
        // ذيل المحرك: يفرض سلوك أندرويد مهما كان في الملف
        sb.append("dev tun\n")
        sb.append("persist-key\n")
        sb.append("persist-tun\n")
        sb.append("auth-nocache\n")
        sb.append("auth-retry none\n")
        sb.append("resolv-retry 15\n")
        sb.append("connect-retry 2 20\n")
        if (profile.freeSource) {
            // خادم مجاني: لا تعليق طويل في فتح الاتصال نفسه؛
            // مراقب التعليق يكمل الضمان على مستوى المحاولة
            sb.append("connect-timeout 6\n")
            // محاولة داخلية واحدة فقط: إعادة المحاولة الداخلية
            // (server_poll ثم TCP_CONNECT/WAIT من جديد) كانت
            // تستهلك مهلة المراقب على نفس الخادم الصامت، بينما
            // سلسلة الانتقال عندنا أذكى: تنقل لخادم آخر منوَّع.
            // نجاح الاتصال يصفّر العدّاد فلا يمس إعادة اتصال لاحقة
            // إلا بمحاولة واحدة قبل خروج المحرك ليتولى المشرف.
            sb.append("connect-retry 1 1\n")
            sb.append("connect-retry-max 1\n")
        }
        sb.append("mute 20\n")
        if (!sanitized.hasClientDirective && !sanitized.isStaticKey) {
            sb.append("client\n")
        }
        if (!sanitized.needsUsernamePassword && profile.username.isNotEmpty()) {
            sb.append("auth-user-pass\n")
        }
        mtuOverride?.let { sb.append("tun-mtu ").append(it.coerceIn(576, 1500)).append('\n') }
        return sb.toString()
    }

    private fun drainProcessOutput(proc: Process) {
        try {
            proc.inputStream.bufferedReader().forEachLine { line ->
                val clean = sanitizeLogLine(line) ?: return@forEachLine
                // stdout احتياطي فقط؛ السجل الأساسي يأتي من management LOG
                if (clean.contains("error", ignoreCase = true) ||
                    clean.contains("fatal", ignoreCase = true) ||
                    clean.contains("Options error", ignoreCase = true)
                ) {
                    log("OpenVPN: ${clean.take(200)}")
                    noteFatalLine(clean)
                }
            }
        } catch (e: Exception) {
            // أُغلق المجرى عند انتهاء العملية
        }
    }

    private fun watchProcess(proc: Process) {
        val exitCode = try {
            proc.waitFor()
        } catch (e: InterruptedException) {
            -1
        }
        if (stopped.get()) return
        if (!connectedOnce) {
            if (!sawServerReply) recordFreeProbeResult(null)
            failConnect(
                connectError ?: mapFailureMessage(exitCode)
            )
        } else {
            log(L10n.t("توقفت عملية OpenVPN بشكل غير متوقع"))
            onPhase(OpenVpnPhase.ERROR)
        }
    }

    // ================================================================
    // حلقة management
    // ================================================================

    private fun managementLoop() {
        try {
            val socket = serverSocket?.accept() ?: return
            mgmtSocket = socket
            runCatching { serverSocket?.close() }
            sendManagement("version 3\n")
            sendManagement("state on\n")
            sendManagement("log on\n")
            sendManagement("bytecount 2\n")

            val buffer = ByteArray(4096)
            var pending = ""
            val input = socket.inputStream
            while (!stopped.get()) {
                val read = input.read(buffer)
                if (read < 0) break
                runCatching {
                    socket.ancillaryFileDescriptors?.let { fds ->
                        synchronized(fdQueue) { fdQueue.addAll(fds) }
                    }
                }
                pending += String(buffer, 0, read, Charsets.UTF_8)
                if (pending.length > MAX_MGMT_PENDING && '\n' !in pending) {
                    // سطر بلا نهاية من عملية معطوبة لا يبتلع الذاكرة
                    pending = ""
                }
                while (true) {
                    val nl = pending.indexOf('\n')
                    if (nl < 0) break
                    val line = pending.substring(0, nl).trimEnd('\r')
                    pending = pending.substring(nl + 1)
                    if (line.isNotEmpty()) processManagementLine(line)
                }
            }
        } catch (e: Exception) {
            if (!stopped.get() && !connectedOnce) {
                failConnect(connectError ?: L10n.t("انقطعت قناة التحكم بمحرك OpenVPN أثناء الاتصال"))
            } else if (!stopped.get() && connectedOnce) {
                // قناة إدارة ماتت بعد الاتصال = محرك معلّق؛ أعلن
                // السقوط ليلتقطه watchdog الخدمة ويعيد الاتصال
                log(L10n.t("انقطعت قناة التحكم بمحرك OpenVPN بعد الاتصال"))
                onPhase(OpenVpnPhase.ERROR)
            }
        }
        if (!stopped.get() && connectedOnce) {
            log(L10n.t("أُغلقت قناة التحكم بمحرك OpenVPN بعد الاتصال"))
            onPhase(OpenVpnPhase.ERROR)
        }
    }

    private fun processManagementLine(line: String) {
        when {
            line.startsWith(">") && line.contains(':') -> {
                val cmd = line.substring(1, line.indexOf(':'))
                val argument = line.substring(line.indexOf(':') + 1)
                when (cmd) {
                    "INFO" -> Unit
                    "HOLD" -> handleHold(argument)
                    "PASSWORD" -> handlePassword(argument)
                    "NEED-OK" -> handleNeedOk(argument)
                    "BYTECOUNT" -> handleByteCount(argument)
                    "STATE" -> handleState(argument)
                    "LOG" -> handleLog(argument)
                    "PROXY" -> sendManagement("proxy NONE\n")
                    "INFOMSG" -> sanitizeLogLine(argument)?.let { clean ->
                        log(L10n.t("رسالة من السيرفر: ${clean.take(160)}"))
                    }
                    "FATAL" -> {
                        sanitizeLogLine(argument)?.let { clean ->
                            log("OpenVPN: ${clean.take(220)}")
                            noteFatalLine(clean)
                        }
                        if (!connectedOnce && !stopped.get()) {
                            if (!sawServerReply) recordFreeProbeResult(null)
                            failConnect(mapFailureMessage(-1))
                            sendManagement("signal SIGINT\n")
                        }
                    }
                    else -> sanitizeLogLine(cmd)?.let { clean ->
                        log(L10n.t("إشعار OpenVPN غير معروف: ${clean.take(40)}"))
                    }
                }
            }
            line.startsWith("PROTECTFD:") -> {
                // صيغة قديمة: fd مرفق ثم سطر PROTECTFD
                pollFd()?.let { protectFd(it) }
            }
            line.startsWith("SUCCESS:") || line.startsWith("ERROR:") -> {
                if (line.startsWith("ERROR:") && !connectedOnce) {
                    sanitizeLogLine(line)?.let {
                        log("OpenVPN: ${it.take(200)}")
                    }
                }
            }
            else -> Unit // ردود version وغيرها
        }
    }

    private fun handleHold(argument: String) {
        // >HOLD:Waiting for hold release:5
        // محاولة حرة فاشلة لا تُبعث داخلياً: السلسلة تنتقل لخادم
        // آخر منوَّع بدل إعادة نفس الميت بعد ثانيتين
        if (profile.freeSource && !connectedOnce &&
            (connectError != null || lastState == "RECONNECTING")
        ) return
        val waitSeconds = argument.substringAfterLast(':').trim().toIntOrNull() ?: 0
        Thread({
            if (waitSeconds > 1) {
                log(L10n.t("إعادة محاولة الاتصال بعد $waitSeconds ثانية"))
                onPhase(OpenVpnPhase.CONNECTING)
            }
            var remaining = waitSeconds.coerceIn(0, 60) * 1000L
            while (remaining > 0 && !stopped.get()) {
                val step = minOf(remaining, 250L)
                Thread.sleep(step)
                remaining -= step
            }
            if (!stopped.get()) {
                sendManagement("hold release\n")
                sendManagement("state on\n")
                sendManagement("log on\n")
                sendManagement("bytecount 2\n")
            }
        }, "hero-openvpn-hold").apply { isDaemon = true }.start()
    }

    private fun handlePassword(argument: String) {
        if (argument.startsWith("Auth-Token:")) return
        val needed = extractQuoted(argument) ?: return
        // تحدي ديناميكي قد يصل ملفوفاً في Verification Failed:
        // ليس فشلاً نهائياً، السيرفر يطلب رمزاً الآن
        val dynamicChallenge = if (
            argument.startsWith("Verification Failed") &&
            argument.contains("CRV1:")
        ) {
            OpenVpnChallenge.parse(
                "Need 'Auth' username/password " +
                    argument.substring(argument.indexOf("CRV1:"))
                        .trim().trimEnd(']', '\'')
            )
        } else {
            null
        }
        if (argument.startsWith("Verification Failed") &&
            dynamicChallenge == null
        ) {
            authFailed = true
            log(L10n.t("فشلت مصادقة OpenVPN"))
            failConnect(
                L10n.t("فشلت مصادقة OpenVPN: تأكد من اسم المستخدم وكلمة المرور في البروفايل، ") +
                    L10n.t("ومن أن الحساب لم ينتهِ.")
            )
            sendManagement("signal SIGINT\n")
            return
        }
        onPhase(OpenVpnPhase.AUTHENTICATING)
        when (needed) {
            "Auth" -> {
                if (profile.username.isEmpty() &&
                    dynamicChallenge?.username.isNullOrEmpty()
                ) {
                    failConnect(
                        L10n.t("السيرفر يطلب اسم مستخدم وكلمة مرور. افتح «بيانات الدخول» ") +
                            L10n.t("في بروفايل OpenVPN وأدخلهما ثم اتصل.")
                    )
                    sendManagement("signal SIGINT\n")
                    return
                }
                val challenge = dynamicChallenge
                    ?: OpenVpnChallenge.parse(argument)
                if (challenge == null) {
                    sendManagement(
                        "username 'Auth' " +
                            OpenVpnConfigSanitizer.escapeManagementValue(profile.username) + "\n"
                    )
                    sendManagement(
                        "password 'Auth' " +
                            OpenVpnConfigSanitizer.escapeManagementValue(profile.password) + "\n"
                    )
                    return
                }
                // 2FA: اطلب الرمز من المستخدم الآن؛ لا حفظ ولا سجل
                log(
                    L10n.t("السيرفر يطلب رمز تحقق (2FA) — أدخله في الحوار لإكمال الاتصال.")
                )
                challengeStartedAtMs = System.currentTimeMillis()
                val code = try {
                    onChallenge(challenge.prompt, challenge.echo)
                } catch (e: Exception) {
                    null
                } finally {
                    if (challengeStartedAtMs > 0L) {
                        challengeTotalMs +=
                            System.currentTimeMillis() - challengeStartedAtMs
                    }
                    challengeStartedAtMs = 0L
                }
                if (code.isNullOrBlank() || stopped.get()) {
                    if (!stopped.get()) {
                        failConnect(
                            L10n.t("لم يُدخَل رمز التحقق (2FA)، فأُلغي الاتصال. اتصل تاني وأدخل الرمز عند طلبه.")
                        )
                        sendManagement("signal SIGINT\n")
                    }
                    return
                }
                lastChallengeCode = code
                val username = challenge.username?.takeIf { it.isNotEmpty() }
                    ?: profile.username
                sendManagement(
                    "username 'Auth' " +
                        OpenVpnConfigSanitizer.escapeManagementValue(username) + "\n"
                )
                sendManagement(
                    "password 'Auth' " +
                        OpenVpnConfigSanitizer.escapeManagementValue(
                            OpenVpnChallenge.responsePassword(
                                challenge, profile.password, code
                            )
                        ) + "\n"
                )
            }
            "Private Key" -> {
                if (profile.password.isEmpty()) {
                    failConnect(
                        L10n.t("المفتاح الخاص في ملف OpenVPN محمي بكلمة مرور. ") +
                            L10n.t("استخدم ملفاً بمفتاح غير محمي أو أدخل كلمة المرور في «بيانات الدخول».")
                    )
                    sendManagement("signal SIGINT\n")
                    return
                }
                sendManagement(
                    "password 'Private Key' " +
                        OpenVpnConfigSanitizer.escapeManagementValue(profile.password) + "\n"
                )
            }
            else -> {
                sanitizeLogLine(needed)?.let {
                    log(L10n.t("OpenVPN يطلب اعتماداً غير مدعوم: ${it.take(40)}"))
                }
                failConnect(L10n.t("ملف OpenVPN يطلب نوع اعتماد غير مدعوم في Hero VPN"))
                sendManagement("signal SIGINT\n")
            }
        }
    }

    private fun handleNeedOk(argument: String) {
        // Need 'IFCONFIG' confirmation MSG:10.8.0.2 255.255.255.0 1500 subnet
        val needed = extractQuoted(argument) ?: return
        val extra = argument.substringAfter("MSG:", "").trim()
        var status = "ok"
        when (needed) {
            "PROTECTFD" -> {
                val fd = pollFd()
                if (fd == null || !protectFd(fd)) status = "cancel"
            }
            "DNSSERVER", "DNS6SERVER" -> {
                if (extra.isNotEmpty()) tunConfig.dnsServers += extra
            }
            "DNSDOMAIN" -> {
                if (extra.isNotEmpty()) tunConfig.searchDomains += extra
            }
            "ROUTE" -> handleRoute(extra)
            "ROUTE6" -> handleRoute6(extra)
            "IFCONFIG" -> handleIfConfig(extra)
            "IFCONFIG6" -> handleIfConfig6(extra)
            "PERSIST_TUN_ACTION" -> {
                status = if (tunConfig.snapshot() == lastTunSnapshot) {
                    // صفّر المتراكم وإلا تراكمت المسارات/DNS فوق
                    // القديمة في إعادة الاتصال التالية وتذبذبت البصمة
                    tunConfig = TunConfig()
                    "NOACTION"
                } else {
                    "OPEN_BEFORE_CLOSE"
                }
            }
            "OPENTUN" -> {
                if (extra != "tun") {
                    log(L10n.t("OpenVPN طلب جهازاً غير tun وهو غير مدعوم على أندرويد"))
                    status = "cancel"
                } else if (sendTunFd()) {
                    return // أُرسل needok مع الـ fd
                } else {
                    status = "cancel"
                }
            }
            "HTTPPROXY" -> {
                val parts = extra.split(' ')
                if (parts.size == 2) {
                    tunConfig.httpProxyHost = parts[0]
                    tunConfig.httpProxyPort = parts[1].toIntOrNull() ?: 0
                }
            }
            else -> {
                sanitizeLogLine(needed)?.let {
                    log(L10n.t("طلب OpenVPN غير مدعوم: ${it.take(40)}"))
                }
                status = "cancel"
            }
        }
        sendManagement("needok '$needed' $status\n")
    }

    private fun handleRoute(extra: String) {
        // "network netmask gateway [dev iface]"
        val parts = extra.split(' ').filter { it.isNotEmpty() }
        if (parts.size < 3) return
        val route = CidrRoutes.fromIpAndNetmask(parts[0], parts[1]) ?: return
        val gateway = parts[2]
        val device = if (parts.size >= 5 && parts[3] == "dev") parts[4] else null
        // أجهزة النفق: tun*/vpnservice-tun؛ أما android-gw فهي واجهة
        // البوابة الأصلية الوهمية (127.100.103.119) للمسارات المستثناة،
        // وقد تظهر أيضاً مع مسار افتراضي عبر بوابة النفق فيُحسم بالبوابة.
        val viaTun = device != null &&
            (device.startsWith("tun") || device == "vpnservice-tun" || device == "(null)")
        val viaAndroidGateway = gateway == ANDROID_PSEUDO_GATEWAY
        val gatewayInTunnel = tunConfig.remoteGw4 != null &&
            (gateway == tunConfig.remoteGw4 || gateway == "255.255.255.255")
        val localNetContainsGateway = tunConfig.localIp4?.let { local ->
            CidrRoutes.containsAny(
                listOf(CidrRoutes.Cidr(local, tunConfig.localPrefix4, false)),
                gateway
            )
        } ?: false
        if (!viaAndroidGateway && (viaTun || gatewayInTunnel || localNetContainsGateway)) {
            tunConfig.routesIncluded += route
        } else {
            tunConfig.routesExcluded += route
        }
    }

    private fun handleRoute6(extra: String) {
        // "network/prefix [device]"
        val parts = extra.split(' ').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return
        val route = CidrRoutes.parse(parts[0]) ?: return
        val device = parts.getOrNull(1)
        val viaTun = device == null || device.startsWith("tun") ||
            device == "vpnservice-tun" || device == "(null)"
        if (viaTun) tunConfig.routesIncluded += route
        else tunConfig.routesExcluded += route
    }

    private fun handleIfConfig(extra: String) {
        // "local netmask-or-remote mtu mode"  mode: subnet|net30|p2p
        val parts = extra.split(' ').filter { it.isNotEmpty() }
        if (parts.size < 4) return
        val local = parts[0]
        val netmask = parts[1]
        val mtu = parts[2].toIntOrNull() ?: 1500
        val mode = parts[3]
        tunConfig.localIp4 = local
        tunConfig.mtu = mtu
        tunConfig.remoteGw4 = netmask
        val prefix = CidrRoutes.netmaskPrefix(netmask)
        tunConfig.localPrefix4 = when {
            prefix != null && prefix < 32 -> prefix
            mode == "net30" -> 30
            mode == "p2p" -> 32
            prefix != null -> prefix
            else -> 32
        }
        // مسار شبكة الواجهة نفسها (بعض إصدارات أندرويد لا توجّهها تلقائياً)
        if (tunConfig.localPrefix4 < 32) {
            CidrRoutes.parse("$local/${tunConfig.localPrefix4}")?.let {
                tunConfig.routesIncluded += it
            }
        }
        onPhase(OpenVpnPhase.STARTING_TUNNEL)
    }

    private fun handleIfConfig6(extra: String) {
        // "local/prefix mtu"
        val parts = extra.split(' ').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return
        val cidr = CidrRoutes.parse(parts[0]) ?: return
        tunConfig.localIp6 = cidr.address
        tunConfig.localPrefix6 = cidr.prefix
        parts.getOrNull(1)?.toIntOrNull()?.let { tunConfig.mtu = it }
        onPhase(OpenVpnPhase.STARTING_TUNNEL)
    }

    private fun handleByteCount(argument: String) {
        val parts = argument.split(',')
        if (parts.size != 2) return
        val bytesIn = parts[0].trim().toLongOrNull() ?: return
        val bytesOut = parts[1].trim().toLongOrNull() ?: return
        lastByteCountAtMs = System.currentTimeMillis()
        onStats(bytesIn, bytesOut)
    }

    private fun handleState(argument: String) {
        // >STATE:timestamp,STATE,description,localIp,remoteIp,...
        val parts = argument.split(',')
        if (parts.size < 2) return
        lastState = parts[1]
        if (parts[1] in REPLY_STATES) sawServerReply = true
        log("OpenVPN STATE: ${parts[1]}")
        when (parts[1]) {
            "WAIT", "RESOLVE", "TCP_CONNECT", "UDP_CONNECT", "CONNECTING" ->
                if (!connectedOnce) onPhase(OpenVpnPhase.CONNECTING)
            "AUTH", "AUTH_PENDING", "GET_CONFIG" ->
                onPhase(OpenVpnPhase.AUTHENTICATING)
            "ASSIGN_IP", "ADD_ROUTES" ->
                onPhase(OpenVpnPhase.STARTING_TUNNEL)
            "CONNECTED" -> {
                val first = !connectedOnce
                connectedOnce = true
                onPhase(OpenVpnPhase.CONNECTED)
                if (first) {
                    val elapsed = (System.currentTimeMillis() -
                        connectStartedAtMs).toInt().coerceIn(1, 60_000)
                    recordFreeProbeResult(elapsed)
                    log(L10n.t("اتصل OpenVPN وقام النفق"))
                    connectLatch.countDown()
                } else {
                    log(L10n.t("عاد اتصال OpenVPN"))
                }
            }
            "RECONNECTING" -> {
                val reason = parts.getOrNull(2).orEmpty()
                if (OpenVpnDiagnostics.shouldFailFreeAttempt(
                        freeProfile = profile.freeSource,
                        connectedOnce = connectedOnce,
                        state = "RECONNECTING"
                    )) {
                    // سجل أحمد 2026-12-18: connection-failed في
                    // TCP_CONNECT وserver_poll في WAIT كانا يعاملان
                    // «انقطاعاً مؤقتاً» ثم fatal، والسلسلة لا تتقدم
                    // إلا بمهلة 55 ثانية. أي إعادة بدء قبل أول
                    // اتصال لخادم حر = فشل هذه المحاولة فوراً.
                    if (!sawServerReply) recordFreeProbeResult(null)
                    val message = OpenVpnDiagnostics.freeAttemptFailureMessage(
                        reason = reason,
                        sawServerReply = sawServerReply,
                        authFailed = authFailed,
                        fatalHint = lastFatalHint
                    )
                    log(message)
                    failConnect(message)
                    sendManagement("signal SIGINT\n")
                    return
                }
                log(L10n.t("انقطع اتصال OpenVPN مؤقتاً — إعادة محاولة"))
                onPhase(OpenVpnPhase.CONNECTING)
                // مصافحة TLS تموت مراراً قبل أي اتصال: لا نترك
                // المستخدم ينتظر مهلة 75 ثانية في حلقة إعادة محاولة
                if (!connectedOnce && reason.contains("tls-error", ignoreCase = true)) {
                    tlsErrorReconnects++
                    if (tlsErrorReconnects >= MAX_TLS_ERROR_RECONNECTS) {
                        failConnect(
                            L10n.t("فتح الاتصال لكن مصافحة OpenVPN لم تكتمل (tls-error). قد يحجب مزوّد الشبكة هذا المنفذ أو الخادم قديم/متوقف؛ جرّب خادم TCP 443 آخر من القائمة أو شبكة أخرى.")
                        )
                        sendManagement("signal SIGINT\n")
                    }
                }
            }
            "EXITING", "DISCONNECTED" -> {
                if (!connectedOnce && !stopped.get()) {
                    failConnect(connectError ?: mapFailureMessage(-1))
                }
            }
        }
    }

    private fun handleLog(argument: String) {
        // >LOG:timestamp,flags,level,message
        val parts = argument.split(',', limit = 4)
        if (parts.size < 4) return
        val flags = parts[1]
        val message = parts[3]
        val clean = sanitizeLogLine(message) ?: return
        if (clean.contains("TLS: Initial packet") ||
            clean.contains("VERIFY OK") || clean.contains("AUTH_FAILED")
        ) sawServerReply = true
        if (!flags.contains('D')) {
            log("OpenVPN: ${clean.take(220)}")
        }
        noteFatalLine(clean)
    }

    // ================================================================
    // TUN و protect
    // ================================================================

    private fun sendTunFd(): Boolean {
        onPhase(OpenVpnPhase.STARTING_TUNNEL)
        val pfd = establishTun() ?: return false
        val socket = mgmtSocket ?: run {
            runCatching { pfd.close() }
            return false
        }
        return try {
            synchronized(writeLock) {
                socket.setFileDescriptorsForSend(arrayOf(pfd.fileDescriptor))
                socket.outputStream.write("needok 'OPENTUN' ok\n".toByteArray(Charsets.UTF_8))
                socket.outputStream.flush()
                socket.setFileDescriptorsForSend(null)
            }
            lastTunSnapshot = tunConfig.snapshot()
            tunConfig = TunConfig()
            true
        } catch (e: Exception) {
            log(L10n.t("تعذر تسليم واجهة TUN لمحرك OpenVPN"))
            false
        } finally {
            // العملية استلمت نسختها؛ إغلاق نسختنا يجعل موت العملية يزيل النفق
            runCatching { pfd.close() }
        }
    }

    private fun establishTun(): ParcelFileDescriptor? {
        val tc = tunConfig
        if (tc.localIp4 == null && tc.localIp6 == null) {
            log(L10n.t("السيرفر لم يدفع عنوان IP للنفق"))
            failConnect(L10n.t("سيرفر OpenVPN لم يدفع عنوان IP للنفق. تحقق من إعداد السيرفر والملف."))
            return null
        }
        val builder = service.Builder()
            .setSession("Hero VPN — ${profile.name}")
            .setMtu((mtuOverride ?: tc.mtu).coerceIn(576, 9000))
        try {
            tc.localIp4?.let { builder.addAddress(it, tc.localPrefix4) }
            tc.localIp6?.let { builder.addAddress(it, tc.localPrefix6) }
        } catch (e: IllegalArgumentException) {
            log(L10n.t("عنوان النفق المدفوع من السيرفر غير صالح"))
            failConnect(L10n.t("سيرفر OpenVPN دفع عنوان IP غير صالح للنفق"))
            return null
        }

        // DNS: إعداد التطبيق أولاً، ثم المدفوع من السيرفر، ثم بروفايل المستخدم
        val dnsServers = when {
            dnsOverride.isNotEmpty() -> dnsOverride
            tc.dnsServers.isNotEmpty() -> tc.dnsServers
            else -> profile.dns
        }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            .ifEmpty { listOf("1.1.1.1", "9.9.9.9") }
        dnsServers.forEach { server ->
            runCatching { builder.addDnsServer(server) }
                .onFailure {
                    log(L10n.t("تجاهلنا خادم DNS غير صالح دفعته الشبكة"))
                }
        }
        tc.searchDomains.forEach { domain ->
            runCatching { builder.addSearchDomain(domain) }
        }
        if (dnsServers.isNotEmpty()) log("DNS: ${dnsServers.joinToString(", ")}")

        try {
            installRoutes(builder, tc)
            applySplitTunnel(builder)
        } catch (e: IllegalStateException) {
            return null
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
            val host = tc.httpProxyHost
            if (host != null && tc.httpProxyPort in 1..65535) {
                runCatching {
                    builder.setHttpProxy(ProxyInfo.buildDirectProxy(host, tc.httpProxyPort))
                }
            }
        }
        builder.setUnderlyingNetworks(null)

        val pfd = try {
            builder.establish()
        } catch (e: Exception) {
            null
        }
        if (pfd == null) {
            log(L10n.t("رفض النظام إنشاء واجهة VPN"))
            failConnect(L10n.t("رفض النظام إنشاء واجهة VPN. تأكد من منح إذن VPN للتطبيق."))
        }
        return pfd
    }

    private fun installRoutes(builder: VpnService.Builder, tc: TunConfig) {
        val included = tc.routesIncluded.distinct()
        val excluded = tc.routesExcluded.distinct()
        if (included.isEmpty()) {
            // «متصل» بلا أي مسار كذب على المستخدم: الترافيك لن يمر
            log(L10n.t("السيرفر لم يدفع أي مسارات — لن يمر الترافيك عبر النفق"))
            failConnect(
                L10n.t("سيرفر OpenVPN لم يدفع مسارات للنفق، فالاتصال لن يمرّر الترافيك. جرّب خادماً آخر أو تحقق من الملف.")
            )
            throw IllegalStateException("no routes pushed")
        }
        // عائلة غائبة تُحجب صراحة حتى لا تتسرب خارج النفق
        val hasV4Default = included.any { !it.isV6 && it.prefix == 0 }
        val hasV6Default = included.any { it.isV6 && it.prefix == 0 }
        if (hasV4Default && tc.localIp6 == null && !hasV6Default) {
            // عنوان ULA وهمي مع المسار: مسار عائلة بلا عنوان على
            // TUN قد يتجاهله النظام فيتسرب IPv6 خارج النفق
            runCatching { builder.addAddress("fd00::2", 126) }
            runCatching { builder.addRoute("::", 0) }
        }
        if (hasV6Default && tc.localIp4 == null && !hasV4Default) {
            runCatching { builder.addAddress("10.255.255.2", 30) }
            runCatching { builder.addRoute("0.0.0.0", 0) }
        }
        if (!hasV4Default && !hasV6Default) {
            log(
                L10n.t("تنبيه: السيرفر دفع مسارات جزئية فقط — باقي الترافيك يمر خارج النفق")
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            included.forEach { route ->
                runCatching { builder.addRoute(route.address, route.prefix) }
                    .onFailure { log(L10n.t("رفض النظام مساراً مدفوعاً: $route")) }
            }
            excluded.forEach { route ->
                runCatching {
                    builder.excludeRoute(
                        android.net.IpPrefix(
                            java.net.InetAddress.getByName(route.address),
                            route.prefix
                        )
                    )
                }
            }
        } else {
            // أندرويد أقدم من 13: (مشمول − مستثنى) كمسارات موجبة فقط
            CidrRoutes.subtract(included, excluded).forEach { route ->
                runCatching { builder.addRoute(route.address, route.prefix) }
                    .onFailure { log(L10n.t("رفض النظام مساراً مدفوعاً: $route")) }
            }
        }
        val defaultRoute = included.any { it.prefix == 0 }
        log(
            if (defaultRoute) L10n.t("مسارات: كل الترافيك عبر النفق")
            else L10n.t("مسارات مدفوعة: ${included.size}")
        )
    }

    private fun applySplitTunnel(builder: VpnService.Builder) {
        val own = service.packageName
        val allowed = splitTunnel.allowed(own)
        val disallowed = splitTunnel.disallowed(own)
        var allowedApplied = 0
        allowed.forEach { pkg ->
            runCatching { builder.addAllowedApplication(pkg) }
                .onSuccess { allowedApplied++ }
        }
        disallowed.forEach { pkg ->
            runCatching { builder.addDisallowedApplication(pkg) }
        }
        if (splitTunnel.mode == SplitMode.ONLY && allowed.isNotEmpty() && allowedApplied == 0) {
            // كل التطبيقات المختارة غير موجودة: قائمة فارغة عند
            // أندرويد تعني الكل — افشل بوضوح بدل عكس قصد المستخدم
            log(L10n.t("تطبيقات Split Tunneling المختارة غير موجودة على الجهاز"))
            failConnect(
                L10n.t("تطبيقات Split Tunneling المختارة غير موجودة على الجهاز. راجع القائمة في الإعدادات.")
            )
            throw IllegalStateException("split only apps missing")
        }
    }

    private fun protectFd(fd: FileDescriptor): Boolean {
        return try {
            // dup يعطينا رقم fd عاماً لنفس السوكيت دون reflection على
            // FileDescriptor.getInt$ المخفية؛ protect على النسخة يحمي السوكيت نفسه
            val dup = ParcelFileDescriptor.dup(fd)
            val result = service.protect(dup.fd)
            dup.close()
            if (!result) log(L10n.t("تعذر حماية سوكيت OpenVPN من النفق"))
            result
        } catch (e: Exception) {
            log(L10n.t("تعذر حماية سوكيت OpenVPN من النفق"))
            false
        } finally {
            runCatching { Os.close(fd) }
        }
    }

    // ================================================================
    // مساعدات
    // ================================================================

    private fun pollFd(): FileDescriptor? =
        synchronized(fdQueue) { if (fdQueue.isEmpty()) null else fdQueue.removeFirst() }

    private fun sendManagement(command: String): Boolean {
        val socket = mgmtSocket ?: return false
        return try {
            synchronized(writeLock) {
                socket.outputStream.write(command.toByteArray(Charsets.UTF_8))
                socket.outputStream.flush()
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun extractQuoted(argument: String): String? {
        val first = argument.indexOf('\'')
        val second = if (first >= 0) argument.indexOf('\'', first + 1) else -1
        if (first < 0 || second < 0) return null
        return argument.substring(first + 1, second)
    }

    /** إزالة أي بيانات اعتماد من سطر سجل قبل عرضه؛ null = احذف السطر كله. */
    private fun sanitizeLogLine(line: String): String? {
        if (line.contains("MANAGEMENT: CMD")) return null
        var clean = line.trim()
        for (secret in secrets) {
            if (clean.contains(secret)) clean = clean.replace(secret, "***")
        }
        lastChallengeCode?.takeIf { it.length >= 4 }?.let { code ->
            if (clean.contains(code)) clean = clean.replace(code, "***")
        }
        return clean.ifEmpty { null }
    }

    @Volatile private var lastFatalHint: String? = null

    private fun noteFatalLine(line: String) {
        val hint = when {
            line.contains("AUTH_FAILED", ignoreCase = true) ->
                L10n.t("فشلت مصادقة OpenVPN: تأكد من اسم المستخدم وكلمة المرور في البروفايل.")
            line.contains("VERIFY ERROR", ignoreCase = true) ||
                line.contains("certificate verify failed", ignoreCase = true) ->
                L10n.t("فشل التحقق من شهادة سيرفر OpenVPN. الملف أو شهادة CA غير مطابقة للسيرفر.")
            line.contains("TLS Error", ignoreCase = true) ->
                L10n.t("فشل تفاوض TLS مع سيرفر OpenVPN ولم تكتمل المصافحة. جرّب خادم TCP 443 آخر من القائمة أو شبكة أخرى.")
            line.contains("Cannot resolve host", ignoreCase = true) ||
                line.contains("RESOLVE:", ignoreCase = true) ->
                L10n.t("تعذر الوصول لاسم سيرفر OpenVPN. تأكد من اتصالك بالإنترنت ومن الملف.")
            line.contains("Options error", ignoreCase = true) ->
                L10n.t("ملف OpenVPN يحتوي خياراً غير مدعوم أو غير صالح لهذا المحرك.")
            line.contains("Connection refused", ignoreCase = true) ->
                L10n.t("رفض سيرفر OpenVPN الاتصال. قد يكون البورت محجوباً أو السيرفر متوقفاً.")
            else -> null
        }
        if (hint != null) lastFatalHint = hint
    }

    private fun mapFailureMessage(exitCode: Int): String {
        if (authFailed) {
            return L10n.t("فشلت مصادقة OpenVPN: تأكد من اسم المستخدم وكلمة المرور في البروفايل، ") +
                L10n.t("ومن أن الحساب لم ينتهِ.")
        }
        if (profile.freeSource) {
            return OpenVpnDiagnostics.freeAttemptFailureMessage(
                reason = lastState.orEmpty(),
                sawServerReply = sawServerReply,
                authFailed = authFailed,
                fatalHint = lastFatalHint
            )
        }
        return lastFatalHint
            ?: L10n.t("تعذر إنشاء نفق OpenVPN. راجع السجل، وتأكد من الملف وبيانات الدخول واتصالك بالإنترنت.")
    }

    /**
     * تغذية راجعة لذاكرة فحص الخوادم المجانية من محاولة حقيقية:
     * خادم علّق في WAIT بلا رد يُعلَّم صامتاً فلا تعيد السلسلة
     * اختياره كأنه ردّاد، وخادم اتصل يُعلَّم ردّاداً بزمنه.
     * الفحص وحده (hard-reset) قد يرد ثم تصمت المصافحة الكاملة
     * أو تتغير الشبكة؛ النتيجة الحقيقية أصدق.
     */
    private fun recordFreeProbeResult(ms: Int?) {
        val id = freeServerId ?: return
        runCatching {
            val cache = FreeServersCache(service)
            cache.mergeProbeResults(mapOf(id to ms))
        }
    }

    private fun failConnect(message: String) {
        if (connectedOnce || stopped.get()) return
        if (connectError == null) connectError = message
        connectLatch.countDown()
    }

    private fun cleanupAfterFailure() {
        stopped.set(true)
        sendManagement("signal SIGINT\n")
        runCatching { process?.destroy() }
        closeSockets()
    }

    private fun closeSockets() {
        runCatching { mgmtSocket?.close() }
        runCatching { serverSocket?.close() }
        mgmtSocket = null
        serverSocket = null
        socketFile?.let { runCatching { it.delete() } }
        synchronized(fdQueue) {
            fdQueue.forEach { fd -> runCatching { Os.close(fd) } }
            fdQueue.clear()
        }
    }

    companion object {
        const val EXECUTABLE_NAME = "libheroopenvpn.so"
        private const val BYTECOUNT_STALE_MS = 45_000L
        private const val MAX_MGMT_PENDING = 64 * 1024
        private const val CONNECT_TIMEOUT_MS = 75_000L
        private const val MAX_TLS_ERROR_RECONNECTS = 3
        private const val FREE_HINT_MS = 8_000L
        private const val CHALLENGE_GRACE_MS = 30_000L
        private val REPLY_STATES = setOf(
            "AUTH", "AUTH_PENDING", "GET_CONFIG", "ASSIGN_IP", "ADD_ROUTES", "CONNECTED"
        )
        /** بوابة أندرويد الوهمية في OpenVPN (127.'d'.'g'.'w') للمسارات المستثناة. */
        private const val ANDROID_PSEUDO_GATEWAY = "127.100.103.119"
    }
}

/** تشخيص نقي لمهلة OpenVPN UDP بلا رد (قابل لاختبار الوحدة). */
object OpenVpnDiagnostics {
    private val NO_REPLY_STATES = setOf(
        null, "WAIT", "RESOLVE", "UDP_CONNECT", "CONNECTING", "RECONNECTING"
    )

    fun isUdpNoReply(
        protocol: String,
        lastState: String?,
        sawServerReply: Boolean
    ): Boolean =
        protocol.equals("udp", ignoreCase = true) &&
            !sawServerReply && lastState in NO_REPLY_STATES

    fun udpNoReplyMessage(): String = L10n.t(
        "لا رد من سيرفر OpenVPN عبر UDP حتى الآن. قد تحجب الشبكة UDP أو " +
            "السيرفر لا يستمع على هذا البورت؛ جرّب شبكة أخرى أو بروفايل TCP إن توفر."
    )

    /** مهلة الفشل السريع لـ UDP الصامت تماماً (بلا أي رد). */
    const val UDP_FAST_FAIL_MS = 25_000L

    fun shouldFastFailUdp(
        elapsedMs: Long,
        protocol: String,
        lastState: String?,
        sawServerReply: Boolean
    ): Boolean =
        elapsedMs >= UDP_FAST_FAIL_MS &&
            isUdpNoReply(protocol, lastState, sawServerReply)

    fun udpFastFailMessage(): String = L10n.t(
        "لا رد من سيرفر OpenVPN عبر UDP خلال 25 ثانية، فأوقفنا المحاولة " +
            "بدل الانتظار الطويل. قد تحجب الشبكة UDP أو السيرفر لا يستمع " +
            "على هذا البورت؛ جرّب شبكة أخرى أو بروفايل TCP إن توفر."
    )

    /** مهلة صمت خادم مجاني بلا أي رد قبل الفشل والانتقال للتالي. */
    const val FREE_NO_REPLY_MS = 15_000L

    /**
     * TCP_CONNECT بلا WAIT لخادم حر: فتح TCP نفسه لم يكتمل،
     * فلا معنى لانتظار 15 ثانية؛ connect-timeout في config
     * ‏6 ثوانٍ وهذا المراقب شبكة أمان عند 7.
     */
    const val FREE_TCP_CONNECT_MS = 7_000L

    /** مهلة اكتمال اتصال خادم مجاني حتى لو ردّ ثم علّق. */
    const val FREE_CONNECT_CAP_MS = 45_000L

    /**
     * قرار مراقب التعليق النقي: رسالة فشل إن وجب إنهاء
     * المحاولة الآن، أو null للاستمرار. محاكاة سيناريو أحمد
     * (WAIT صامت) مغطاة باختبارات وحدة على هذه الدالة.
     */
    fun stallFailure(
        elapsedMs: Long,
        freeProfile: Boolean,
        protocol: String,
        lastState: String?,
        sawServerReply: Boolean,
        waitingChallenge: Boolean
    ): String? {
        if (waitingChallenge) return null
        if (freeProfile) {
            if (!sawServerReply && lastState == "TCP_CONNECT" &&
                elapsedMs >= FREE_TCP_CONNECT_MS
            ) {
                return freeNoReplyMessage()
            }
            if (!sawServerReply && elapsedMs >= FREE_NO_REPLY_MS) {
                return freeNoReplyMessage()
            }
            if (elapsedMs >= FREE_CONNECT_CAP_MS) {
                return freeStallMessage()
            }
            return null
        }
        if (shouldFastFailUdp(elapsedMs, protocol, lastState, sawServerReply)) {
            return udpFastFailMessage()
        }
        return null
    }

    fun freeStallHintMessage(): String = L10n.t(
        "الخادم المجاني لم يرد بعد — إن استمر الصمت سننتقل تلقائياً لخادم مجاني آخر بدل الانتظار."
    )

    fun freeNoReplyMessage(): String = L10n.t(
        "الخادم المجاني لم يرد (علّق في الانتظار)، فأوقفنا المحاولة للانتقال لغيره. قد يكون متوقفاً أو مفلتراً على شبكتك."
    )

    /**
     * قرار نقي: إعادة بدء OpenVPN قبل أول اتصال لخادم حر فشل
     * محاولة فوراً، لا «انقطاع مؤقت» يعيد نفس الخادم. الخاص
     * يحتفظ بسلوكه، وبعد اتصال ناجح إعادة البدء مشروعة.
     */
    fun shouldFailFreeAttempt(
        freeProfile: Boolean,
        connectedOnce: Boolean,
        state: String
    ): Boolean = freeProfile && !connectedOnce &&
        state in setOf("RECONNECTING", "EXITING", "DISCONNECTED", "FATAL")

    /**
     * رسالة فشل محاولة حرة من حدث management فعلي. الصامت لا
     * يُلام على بيانات دخول لم تُرسل أصلاً؛ تلميح fatal حقيقي
     * ‏(شهادة/TLS) يبقى، وفشل مصادقة مثبت يبقى مصادقة.
     */
    fun freeAttemptFailureMessage(
        reason: String,
        sawServerReply: Boolean,
        authFailed: Boolean,
        fatalHint: String?
    ): String {
        if (authFailed) {
            return L10n.t("فشلت مصادقة OpenVPN: تأكد من اسم المستخدم وكلمة المرور في البروفايل، ") +
                L10n.t("ومن أن الحساب لم ينتهِ.")
        }
        if (!sawServerReply) return freeNoReplyMessage()
        return fatalHint ?: freeStallMessage()
    }

    fun freeStallMessage(): String = L10n.t(
        "اتصال الخادم المجاني لم يكتمل خلال 45 ثانية، فأوقفنا المحاولة للانتقال لغيره."
    )
}

/**
 * تحليل تحدي تحقق OpenVPN من سطر management ‏(>PASSWORD:)، منطق
 * نقي قابل للاختبار:
 * - ثابت: `Need 'Auth' username/password SC:1,Enter code`
 *   (الرقم = echo) والرد `SCRV1:base64(password):base64(code)`.
 * - ديناميكي: `Need 'Auth' username/password CRV1:R,E:state:user:prompt`
 *   والرد `CRV1::state::code`.
 * نص الطلب يُعرض للمستخدم فقط ولا يُسجَّل.
 */
object OpenVpnChallenge {

    data class Parsed(
        val dynamic: Boolean,
        val echo: Boolean,
        val stateId: String = "",
        val username: String? = null,
        val prompt: String
    )

    fun parse(argument: String): Parsed? {
        val scIndex = argument.indexOf(" SC:")
        val crvIndex = argument.indexOf(" CRV1:")
        return when {
            scIndex >= 0 && (crvIndex < 0 || scIndex < crvIndex) -> {
                val rest = argument.substring(scIndex + 4)
                val comma = rest.indexOf(',')
                if (comma < 0) return null
                val echoFlag = rest.substring(0, comma).trim()
                val prompt = rest.substring(comma + 1).trim()
                Parsed(
                    dynamic = false,
                    echo = echoFlag != "0",
                    prompt = prompt.ifEmpty { defaultPrompt() }
                )
            }
            crvIndex >= 0 -> {
                // CRV1:flags:state_id:username:challenge text
                val rest = argument.substring(crvIndex + 6)
                val parts = rest.split(':', limit = 4)
                if (parts.size < 4) return null
                val flags = parts[0]
                Parsed(
                    dynamic = true,
                    echo = 'E' in flags,
                    stateId = parts[1].trim(),
                    username = parts[2].trim().ifEmpty { null },
                    prompt = parts[3].trim().ifEmpty { defaultPrompt() }
                )
            }
            else -> null
        }
    }

    fun responsePassword(parsed: Parsed, password: String, code: String): String =
        if (parsed.dynamic) {
            "CRV1::${parsed.stateId}::$code"
        } else {
            "SCRV1:${base64(password)}:${base64(code)}"
        }

    private fun defaultPrompt(): String =
        L10n.t("أدخل رمز التحقق (2FA)")

    /** base64 قياسي بلا اعتماد على API 26+ (minSdk 24). */
    internal fun base64(text: String): String {
        val alphabet =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val bytes = text.toByteArray(Charsets.UTF_8)
        val out = StringBuilder()
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else 0
            out.append(alphabet[b0 shr 2])
            out.append(alphabet[((b0 and 0x03) shl 4) or (b1 shr 4)])
            out.append(
                if (i + 1 < bytes.size) {
                    alphabet[((b1 and 0x0F) shl 2) or (b2 shr 6)]
                } else {
                    '='
                }
            )
            out.append(
                if (i + 2 < bytes.size) alphabet[b2 and 0x3F] else '='
            )
            i += 3
        }
        return out.toString()
    }
}
