package com.auravpn.app.ssh

import com.auravpn.app.ui.L10n

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.auravpn.app.MainActivity
import com.auravpn.app.R
import com.auravpn.app.data.AppSettings
import com.auravpn.app.data.ConnectionLog
import com.auravpn.app.data.DesiredConnectionStore
import com.auravpn.app.data.DesiredMode
import com.auravpn.app.data.EphemeralProfiles
import com.auravpn.app.data.ReconnectPolicy
import com.auravpn.app.data.ServiceReconnectCore
import com.auravpn.app.data.SshProfileStore
import com.auravpn.app.data.UsageMode
import com.auravpn.app.data.UsageStatsStore
import com.auravpn.app.vpn.ExperienceAlerts
import com.auravpn.app.data.effectiveDnsServers
import com.auravpn.app.data.effectiveMtu
import com.auravpn.app.data.XrayConfigBuilder
import com.auravpn.app.data.OpenVpnProfileStore
import com.auravpn.app.data.XrayProtocol
import com.auravpn.app.data.XrayProfileStore
import com.auravpn.app.openvpn.OpenVpnEngine
import com.auravpn.app.openvpn.OpenVpnPhase
import com.auravpn.app.openvpn.OpenVpnChallengeState
import com.auravpn.app.openvpn.OpenVpnTunnelState
import com.auravpn.app.dns.DnsOnlyPhase
import com.auravpn.app.dns.DnsOnlyServers
import com.auravpn.app.dns.DnsOnlyState
import com.auravpn.app.dns.DnsPacket
import com.auravpn.app.dns.DnsQueryPacket
import com.auravpn.app.tuic.TuicCore
import com.auravpn.app.xray.SocksProbe
import com.auravpn.app.xray.XrayCore
import com.auravpn.app.xray.XrayPhase
import com.auravpn.app.xray.XrayTunnelState
import com.auravpn.app.proxy.ShareProxyState
import com.auravpn.app.vpn.ConnectGuard
import hev.htproxy.TProxyService
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * خدمة Hero VPN الموحدة لوضعي TLS/SSH وVMess/VLESS (Xray): نفس الخدمة
 * والـ executor وhev tun2socks، والمحرك يختلف (جسر SSH أو نواة Xray)،
 * وكلاهما يقدّم SOCKS5 محلياً على 127.0.0.1. لا «متصل» إلا بعد نجاح
 * المحرك فعلياً (SSH auth، أو بدء النواة + فحص SOCKS5 CONNECT) وقيام TUN/hev.
 */
class HeroVpnService : VpnService() {

    override fun onCreate() {
        super.onCreate()
        ConnectionLog.init(this)
        startWatchdog()
        registerNetworkWatcher()
    }

    /** الاتصال المطلوب محفوظ على القرص: أساس الاستعادة وإعادة المحاولة. */
    private val desiredStore by lazy { DesiredConnectionStore(this) }
    private val retryPending = AtomicBoolean(false)
    @Volatile private var retryToken = 0
    @Volatile private var watchdogThread: Thread? = null
    @Volatile private var networkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var lastNetwork: Network? = null

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "hero-vpn").apply { isDaemon = true }
    }
    private val running = AtomicBoolean(false)
    @Volatile private var connection: SshConnection? = null
    @Volatile private var bridge: SocksBridge? = null
    @Volatile private var tun: ParcelFileDescriptor? = null
    @Volatile private var statsThread: Thread? = null
    @Volatile private var xrayRunning = false
    @Volatile private var tuicRunning = false
    @Volatile private var openVpnEngine: OpenVpnEngine? = null
    @Volatile private var dnsRunning = false
    @Volatile private var dnsGeneration = 0
    // حد أعلى لخيوط DNS فقط: عند الامتلاء يُسقَط الاستعلام بدل
    // خيوط/سوكيتات غير محدودة تحت فيضان طلبات
    private val dnsExecutor = java.util.concurrent.ThreadPoolExecutor(
        4, 32, 30L, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.ArrayBlockingQueue(128),
        { r -> Thread(r, "hero-dns").apply { isDaemon = true } },
        java.util.concurrent.ThreadPoolExecutor.AbortPolicy()
    )
    @Volatile private var dnsInput: java.io.FileInputStream? = null
    @Volatile private var dnsOutput: java.io.FileOutputStream? = null
    /**
     * جيل الأوامر: كل STOP/CONNECT جديد يرفعه، فيُبطل أي dispatch
     * مُدرج قديم في الـ executor قبل أن يبدأ، ويعرف الاتصال الجاري
     * أن أمراً أحدث ألغاه فلا يُعلن «متصلاً» بعد طلب الفصل.
     */
    private val commandGeneration = AtomicInteger(0)
    // تسجيل استهلاك/حد بيانات داخل الخدمة (يعمل بلا واجهة)
    private var usageKey: String? = null
    private var usageLastRx = 0L
    private var usageLastTx = 0L
    private var lastCapCheckMs = 0L
    @Volatile private var activeMode: String? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                // فصل يدوي/خارجي: مسح الاتصال المطلوب أولاً حتى لا
                // تُبعث إعادة محاولة أو استعادة ضد قرار المستخدم،
                // وإلغاء فوري للمحاولة الجارية من هذا الخيط نفسه —
                // لا انتظار خلف اتصال حاجب على الـ executor الأحادي
                // (OpenVPN حتى 75 ثانية، SSH حتى 60) فيقوم النفق
                // بعد أن طلب المستخدم فصله
                commandGeneration.incrementAndGet()
                // إن بدأت الخدمة كـ FGS من الخلفية لهذا الفصل فقط،
                // يجب إعلان المقدمة قبل teardown وإلا عقوبة النظام
                startForegroundCompat(L10n.t("جاري الفصل…"))
                ConnectGuard.guard({ e -> logServiceFailure(e) }) {
                    cancelRetry()
                    desiredStore.clear()
                    cancelInFlightEngines()
                    runCatching { ShareProxyState.stop() }
                    executor.execute {
                        ConnectGuard.guard({ e -> logServiceFailure(e) }) {
                            teardown(userInitiated = true)
                        }
                    }
                }
                return START_NOT_STICKY
            }
            ACTION_CONNECT -> {
                val mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_SSH
                val profileId = intent.getStringExtra(EXTRA_PROFILE_ID) ?: ""
                if (mode !in DesiredMode.SERVICE_MODES) {
                    // وضع غير معروف/محذوف من نسخة أقدم: لا نعامله كـ SSH
                    desiredStore.clear()
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (mode != MODE_DNS && profileId.isBlank()) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                cancelRetry()
                val generation = commandGeneration.incrementAndGet()
                // تبديل بروفايل/وضع أثناء محاولة جارية: ألغِ الجارية
                // فوراً بدل إدراج الجديدة خلفها في الطابور
                cancelInFlightEngines()
                desiredStore.save(mode, profileId)
                val foreground = startForegroundCompat(
                    if (mode == MODE_DNS) L10n.t("جاري تشغيل DNS فقط…")
                    else L10n.t("جاري الاتصال…")
                )
                if (!foreground) {
                    // بدء المقدمة فشل: رسالة واضحة وإنهاء نظيف بدل
                    // خدمة معلّقة يقتلها النظام أو انهيار صامت
                    failModeState(mode, profileId)
                    desiredStore.clear()
                    stopSelf()
                    return START_NOT_STICKY
                }
                val dispatched = ConnectGuard.guard({ e ->
                    logServiceFailure(e)
                    failModeState(mode, profileId)
                }) {
                    executor.execute {
                        dispatchConnect(mode, profileId, generation)
                    }
                }
                if (dispatched == null) {
                    desiredStore.clear()
                    stopSelf()
                    return START_NOT_STICKY
                }
                return START_STICKY
            }
            else -> {
                // إعادة تشغيل لاصقة بعد قتل العملية (intent فارغ):
                // استعادة الاتصال المطلوب إن كان ناجحاً قبل القتل
                // ولم يفصله المستخدم ولم يُعطَّل إعادة الاتصال
                val desired = desiredStore.load()
                val restore = desired != null &&
                    desired.mode in DesiredMode.SERVICE_MODES &&
                    ServiceReconnectCore.shouldRestore(
                        desired = desired,
                        autoReconnect = AppSettings(this).autoReconnect,
                        externalStopAtMs = AppSettings(this).externalStopAtMs
                    )
                if (!restore) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                ConnectionLog.add(
                    "استقرار",
                    L10n.t("أعاد النظام تشغيل خدمة VPN — استعادة الاتصال المطلوب…")
                )
                if (!startForegroundCompat(L10n.t("جاري استعادة الاتصال…"))) {
                    failModeState(desired!!.mode, desired.profileId)
                    desiredStore.clear()
                    stopSelf()
                    return START_NOT_STICKY
                }
                val dispatched = ConnectGuard.guard({ e ->
                    logServiceFailure(e)
                    failModeState(desired!!.mode, desired.profileId)
                }) {
                    val generation = commandGeneration.incrementAndGet()
                    executor.execute {
                        dispatchConnect(desired!!.mode, desired.profileId, generation)
                    }
                }
                if (dispatched == null) {
                    desiredStore.clear()
                    stopSelf()
                    return START_NOT_STICKY
                }
                return START_STICKY
            }
        }
    }

    /**
     * إلغاء فوري غير حاجب لأي محرك جارٍ من خيط onStartCommand:
     * disconnect في OpenVPN/SSH مصممة آمنة من أي خيط وتغلق
     * السوكيت/العملية فتنهار المحاولة الحاجبة على الـ executor.
     */
    private fun cancelInFlightEngines() {
        runCatching { openVpnEngine?.disconnect() }
        runCatching { connection?.disconnect() }
        runCatching { bridge?.stop() }
        dnsRunning = false
        dnsGeneration++
        runCatching { dnsInput?.close() }
        runCatching { dnsOutput?.close() }
    }

    /**
     * تنفيذ اتصال وضع واحد ثم تقييم النتيجة مركزياً: نجاح يصفّر
     * المحاولات، وفشل اتصال كان ناجحاً من قبل يجدول إعادة محاولة
     * بفواصل متزايدة داخل الخدمة نفسها (لا تعتمد على الواجهة).
     */
    private fun dispatchConnect(
        mode: String,
        profileId: String,
        generation: Int = commandGeneration.get()
    ) {
        // أمر أحدث (فصل/تبديل) وصل بعد إدراج هذا في الطابور: لا تبدأ
        if (generation != commandGeneration.get()) return
        // حماية من أي Throwable (Error من مكتبة أصلية مثلاً في وضعي
        // SSH/DNS اللذين يلتقطان Exception فقط): حالة خطأ عربية
        // وسجل منقّى بدل قتل العملية، ثم قرار إعادة المحاولة كالمعتاد
        ConnectGuard.guard({ e ->
            logServiceFailure(e)
            ConnectGuard.guard({ }) {
                teardown(userInitiated = false, keepState = true)
            }
            failModeState(mode, profileId)
        }) {
            when (mode) {
                MODE_DNS -> connectDnsOnly()
                MODE_XRAY -> connectXray(profileId)
                MODE_OPENVPN -> connectOpenVpn(profileId)
                else -> connect(profileId)
            }
        }
        if (generation != commandGeneration.get()) {
            // أُلغي أثناء الاتصال: لا إعلان نجاح ولا إعادة محاولة؛
            // teardown الأمر الأحدث مسؤول عن التنظيف والإنهاء
            return
        }
        ConnectGuard.guard({ e -> logServiceFailure(e) }) {
            if (phaseConnected(mode)) {
                desiredStore.markConnected()
            } else if (phaseFailed(mode)) {
                maybeRetryAfterFailure(L10n.t("فشلت محاولة إعادة الاتصال"))
            }
        }
    }

    /** رسالة خطأ عربية عامة موجودة أصلاً لكل وضع (مترجمة للغات الثماني). */
    private fun genericModeError(mode: String): String = when (mode) {
        MODE_XRAY -> L10n.t("تعذر إنشاء نفق VMess/VLESS. راجع السجل، وتأكد من الرابط واتصالك بالإنترنت.")
        MODE_OPENVPN -> L10n.t("تعذر إنشاء نفق OpenVPN. راجع السجل، وتأكد من الملف وبيانات الدخول واتصالك بالإنترنت.")
        MODE_DNS -> L10n.t("تعذر تشغيل وضع DNS فقط. راجع السجل وحاول تاني.")
        else -> L10n.t("تعذر إنشاء نفق TLS/SSH. راجع السجل أسفل، وتأكد من بيانات البروفايل واتصالك بالإنترنت.")
    }

    /**
     * وضع حالة الوضع على خطأ واضح حتى تراه الواجهة وزر البروفايل،
     * مع الحفاظ على معرّف البروفايل النشط إن كان مسجلاً أصلاً.
     */
    private fun failModeState(mode: String, profileId: String) {
        val message = genericModeError(mode)
        ConnectGuard.guard({ }) {
            when (mode) {
                MODE_XRAY -> {
                    if (XrayTunnelState.profileId == null && profileId.isNotBlank()) {
                        XrayTunnelState.begin(profileId, L10n.t("بروفايل"))
                    }
                    XrayTunnelState.fail(message)
                }
                MODE_OPENVPN -> {
                    if (OpenVpnTunnelState.profileId == null && profileId.isNotBlank()) {
                        OpenVpnTunnelState.begin(profileId, L10n.t("بروفايل"))
                    }
                    OpenVpnTunnelState.fail(message)
                }
                MODE_DNS -> DnsOnlyState.fail(message)
                else -> {
                    if (SshTunnelState.profileId == null && profileId.isNotBlank()) {
                        SshTunnelState.begin(profileId, L10n.t("بروفايل"))
                    }
                    SshTunnelState.fail(message)
                }
            }
        }
    }

    /** سجل منقّى لفشل خدمة: نوع الخطأ فقط، دون رسالته أو أي أسرار. */
    private fun logServiceFailure(e: Throwable) {
        ConnectGuard.guard({ }) {
            ConnectionLog.add(
                "Hero VPN",
                genericModeError(activeMode ?: MODE_SSH) +
                    " (" + e.javaClass.simpleName + ")"
            )
        }
    }

    private fun phaseConnected(mode: String): Boolean = when (mode) {
        MODE_XRAY -> XrayTunnelState.phase == XrayPhase.CONNECTED
        MODE_OPENVPN -> OpenVpnTunnelState.phase == OpenVpnPhase.CONNECTED
        MODE_DNS -> DnsOnlyState.phase == DnsOnlyPhase.CONNECTED
        else -> SshTunnelState.phase == SshPhase.CONNECTED
    }

    private fun phaseFailed(mode: String): Boolean = when (mode) {
        MODE_XRAY -> XrayTunnelState.phase == XrayPhase.ERROR
        MODE_OPENVPN -> OpenVpnTunnelState.phase == OpenVpnPhase.ERROR
        MODE_DNS -> DnsOnlyState.phase == DnsOnlyPhase.ERROR
        else -> SshTunnelState.phase == SshPhase.ERROR
    }

    private fun phaseDropped(mode: String): Boolean = when (mode) {
        MODE_XRAY -> XrayTunnelState.phase == XrayPhase.ERROR ||
            XrayTunnelState.phase == XrayPhase.IDLE
        MODE_OPENVPN -> OpenVpnTunnelState.phase == OpenVpnPhase.ERROR ||
            OpenVpnTunnelState.phase == OpenVpnPhase.IDLE
        MODE_DNS -> DnsOnlyState.phase == DnsOnlyPhase.ERROR ||
            DnsOnlyState.phase == DnsOnlyPhase.IDLE
        else -> SshTunnelState.phase == SshPhase.ERROR ||
            SshTunnelState.phase == SshPhase.IDLE
    }

    /**
     * بعد فشل/سقوط: إعادة محاولة داخل الخدمة إن سمح القرار النقي،
     * وإلا إنهاء نظيف مع رسالة واضحة ومسح الاتصال المطلوب حتى لا
     * يُستعاد اتصال ميت عند كل فتح. فشل أول مرة لا يُعاد (رسالة فقط).
     */
    private fun maybeRetryAfterFailure(reason: String) {
        // جلسة سلسلة/ذكية تملك الانتقال للتالي من الواجهة. إيقاف
        // الخدمة هنا كان يمسح ERROR إلى IDLE في onDestroy قبل
        // نبضة المراقب، فلا تتقدم السلسلة إلا بمهلة 55 ثانية
        // (فجوات سجل أحمد 2026-12-18). اترك الحالة والخدمة
        // حتى يبدأ المرشح التالي أو تنهي الواجهة الجلسة.
        if (desiredStore.smartSessionActive) return
        val desired = desiredStore.load()
        val settings = AppSettings(this)
        val delayMs = ServiceReconnectCore.retryDelayMs(
            desired = desired,
            autoReconnect = settings.autoReconnect,
            smartSessionActive = desiredStore.smartSessionActive,
            externalStopAtMs = settings.externalStopAtMs
        )
        if (desired == null || delayMs == null) {
            if (desired != null && desired.everConnected &&
                desired.attempts >= ReconnectPolicy.MAX_ATTEMPTS
            ) {
                val message = L10n.t(
                    "تعذّرت إعادة الاتصال بعد ${ReconnectPolicy.MAX_ATTEMPTS} محاولات. تحقق من الشبكة والسيرفر ثم اتصل يدوياً."
                )
                desiredStore.status = message
                ConnectionLog.add("استقرار", message)
            }
            desiredStore.clear()
            stopSelf()
            return
        }
        scheduleRetry(desired.mode, desired.profileId, delayMs, reason)
    }

    private fun scheduleRetry(
        mode: String,
        profileId: String,
        delayMs: Long,
        reason: String
    ) {
        if (!retryPending.compareAndSet(false, true)) return
        val attempt = desiredStore.nextAttempt()
        val status = L10n.t(
            "$reason — إعادة اتصال تلقائية بعد ${delayMs / 1000} ثوانٍ (محاولة $attempt من ${ReconnectPolicy.MAX_ATTEMPTS})…"
        )
        desiredStore.status = status
        ConnectionLog.add("استقرار", status)
        startForegroundCompat(L10n.t("انقطع الاتصال — إعادة محاولة قريبة…"))
        val token = ++retryToken
        Thread {
            try {
                Thread.sleep(delayMs)
            } catch (e: InterruptedException) {
                return@Thread
            }
            if (token != retryToken) return@Thread
            retryPending.set(false)
            val desired = desiredStore.load() ?: return@Thread
            if (desired.mode != mode || desired.profileId != profileId) {
                return@Thread
            }
            if (!AppSettings(this).autoReconnect ||
                AppSettings(this).externalStopAtMs > desired.updatedAtMs
            ) {
                desiredStore.clear()
                stopSelf()
                return@Thread
            }
            desiredStore.status = L10n.t("جاري إعادة الاتصال (محاولة $attempt)…")
            executor.execute { dispatchConnect(mode, profileId) }
        }.apply { isDaemon = true; name = "hero-reconnect"; start() }
    }

    private fun cancelRetry() {
        retryToken++
        retryPending.set(false)
    }

    /**
     * مراقب سقوط داخل الخدمة: نفق كان متصلاً ثم سقطت مرحلته، أو
     * مات محرك hev/Xray/TUIC رغم بقاء المرحلة «متصلاً». يعمل ولو
     * قُتلت الواجهة، ويتنحى لجلسة الاتصال الذكي والفصل اليدوي.
     * فحص كل 4 ثوانٍ، و12 مع توفير البطارية.
     */
    private fun startWatchdog() {
        watchdogThread = Thread {
            while (!Thread.currentThread().isInterrupted) {
                try {
                    Thread.sleep(
                        if (AppSettings(this).batterySaver) 12_000L else 4_000L
                    )
                } catch (e: InterruptedException) {
                    break
                }
                runCatching { watchdogTick() }
            }
        }.apply { isDaemon = true; name = "hero-watchdog"; start() }
    }

    private fun watchdogTick() {
        recordUsageAndCap()
        val desired = desiredStore.load() ?: return
        if (!desired.everConnected || retryPending.get()) return
        if (desired.mode !in DesiredMode.SERVICE_MODES) return
        if (activeMode != desired.mode) return
        if (desiredStore.smartSessionActive) return
        if (!AppSettings(this).autoReconnect) return
        val engineDead = phaseConnected(desired.mode) && when (desired.mode) {
            MODE_SSH -> !runCatching { TProxyService.TProxyIsRunning() }
                .getOrDefault(true)
            MODE_XRAY -> (xrayRunning &&
                !runCatching { XrayCore.isRunning() }.getOrDefault(true)) ||
                (tuicRunning && !TuicCore.isRunning()) ||
                !runCatching { TProxyService.TProxyIsRunning() }
                    .getOrDefault(true)
            MODE_OPENVPN -> openVpnEngine?.isAlive() == false
            else -> false
        }
        if (engineDead) {
            ConnectionLog.add(
                "استقرار",
                L10n.t("توقف محرك النفق فجأة — إعادة تشغيل الاتصال…")
            )
            executor.execute {
                teardown(userInitiated = false, keepState = true)
                maybeRetryAfterFailure(L10n.t("سقط النفق"))
            }
        } else if (phaseDropped(desired.mode)) {
            executor.execute {
                maybeRetryAfterFailure(L10n.t("سقط النفق"))
            }
        }
    }

    /**
     * دلتا عدادات النفق النشط فعلياً تُنسب لبروفايله وتُحفظ، وحد
     * البيانات الشهري يُقيَّم هنا كل دقيقة فيُقطع عند بلوغه إن
     * فعّل المستخدم القطع — ولو قُتلت الواجهة والنفق قائم.
     */
    private fun recordUsageAndCap() {
        val desired = desiredStore.load() ?: return
        val mode = activeMode ?: return
        if (!phaseConnected(mode)) {
            usageKey = null
            return
        }
        val (usageMode, rx, tx) = when (mode) {
            MODE_SSH -> Triple(
                UsageMode.SSH_TLS, SshTunnelState.totalRx, SshTunnelState.totalTx
            )
            MODE_XRAY -> Triple(
                UsageMode.XRAY, XrayTunnelState.totalRx, XrayTunnelState.totalTx
            )
            MODE_OPENVPN -> Triple(
                UsageMode.OPENVPN,
                OpenVpnTunnelState.totalRx, OpenVpnTunnelState.totalTx
            )
            else -> return
        }
        val key = "$mode:${desired.profileId}"
        if (key != usageKey || rx < usageLastRx || tx < usageLastTx) {
            usageKey = key
            usageLastRx = rx
            usageLastTx = tx
            return
        }
        val down = rx - usageLastRx
        val up = tx - usageLastTx
        usageLastRx = rx
        usageLastTx = tx
        if (down > 0L || up > 0L) {
            runCatching {
                UsageStatsStore(this).record(desired.profileId, usageMode, down, up)
            }
        }
        val now = System.currentTimeMillis()
        if (now - lastCapCheckMs < 60_000L) return
        lastCapCheckMs = now
        val status = runCatching {
            ExperienceAlerts.checkAndNotify(this, includeExpiry = false)
        }.getOrNull() ?: return
        if (status.reached100 && status.config.disconnectAtLimit) {
            ConnectionLog.add(
                "استقرار",
                L10n.t("بلغت حدك الشهري داخل Hero VPN — تم قطع الاتصال")
            )
            commandGeneration.incrementAndGet()
            cancelRetry()
            desiredStore.clear()
            cancelInFlightEngines()
            executor.execute { teardown(userInitiated = true) }
        }
    }

    /**
     * تبديل شبكة حقيقي أثناء اتصال ناجح: إعادة تشغيل فورية من
     * الخدمة نفسها (الواجهة لم تعد مسؤولة عن أوضاع الخدمة).
     */
    private fun registerNetworkWatcher() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val caps = getSystemService(ConnectivityManager::class.java)
                    ?.getNetworkCapabilities(network)
                if (caps?.hasTransport(
                        android.net.NetworkCapabilities.TRANSPORT_VPN
                    ) == true
                ) {
                    return
                }
                val previous = lastNetwork
                lastNetwork = network
                if (previous == null || previous == network) return
                val desired = desiredStore.load() ?: return
                if (!desired.everConnected || retryPending.get()) return
                if (desired.mode !in DesiredMode.SERVICE_MODES) return
                if (desiredStore.smartSessionActive) return
                if (!AppSettings(this@HeroVpnService).autoReconnect) return
                if (!phaseConnected(desired.mode)) return
                ConnectionLog.add(
                    "استقرار",
                    L10n.t("تغيّرت الشبكة — إعادة الاتصال من الخدمة…")
                )
                executor.execute {
                    teardown(userInitiated = false, keepState = true)
                    dispatchConnect(desired.mode, desired.profileId)
                }
            }

            override fun onLost(network: Network) {
                if (network == lastNetwork) lastNetwork = null
            }
        }
        networkCallback = callback
        // الشبكة الافتراضية فقط: ظهور شبكة ثانية لا تصبح افتراضية
        // (Wi-Fi+خلوي معاً) لا يستحق teardown/reconnect
        runCatching { cm.registerDefaultNetworkCallback(callback) }
    }

    private fun connect(profileId: String) {
        teardown(userInitiated = false, keepState = true)
        activeMode = MODE_SSH
        val profile = SshProfileStore(this).byId(profileId)
        if (profile == null) {
            SshTunnelState.begin(profileId, L10n.t("بروفايل"))
            SshTunnelState.fail(L10n.t("البروفايل غير موجود على الجهاز. أعد استيراده."))
            desiredStore.clear()
            stopSelf()
            return
        }
        SshTunnelState.begin(profile.id, profile.name)
        if (Build.VERSION.SDK_INT < 29) {
            SshTunnelState.fail(L10n.t("وضع TLS/SSH يحتاج Android 10 أو أحدث على هذا الجهاز."))
            desiredStore.clear()
            stopSelf()
            return
        }
        SshTunnelState.log(L10n.t("بدء الاتصال بـ ${profile.name}"))
        if (profile.hostKeyFingerprint.isBlank() ||
            (profile.tlsEnabled && profile.tlsCertFingerprintSha256.isBlank())
        ) {
            // تحذير قبل إرسال أي بيانات دخول، لا أثناءه فقط
            SshTunnelState.log(
                L10n.t("تحذير: لا بصمة محفوظة لهذا السيرفر بعد — أول اتصال يعتمد بصمته الحالية (TOFU) ويحفظها للتحقق الصارم لاحقاً. اتصل أول مرة من شبكة تثق بها.")
            )
        }
        try {
            val conn = SshConnection(
                profile = profile,
                protectSocket = { socket -> protect(socket) },
                onPhase = { SshTunnelState.updatePhase(it) },
                log = { SshTunnelState.log(it) },
                // الحفظ هنا في الخدمة على بروفايل الاتصال نفسه فور
                // التعلم — لا في الواجهة على البروفايل المختار، فقد
                // يختلفا أو لا تكون الواجهة حية أصلاً (بلاطة/إقلاع)
                onLearnedHostKey = { fingerprint ->
                    SshTunnelState.learnedHostKey(fingerprint)
                    persistLearnedFingerprint(profile.id, hostKey = fingerprint)
                },
                onLearnedTlsCert = { fingerprint ->
                    SshTunnelState.learnedTlsCert(fingerprint)
                    persistLearnedFingerprint(profile.id, tlsCert = fingerprint)
                }
            )
            connection = conn
            conn.connect()

            // DNS/MTU من إعدادات التطبيق؛ «حسب البروفايل»/AUTO يبقيان سلوك البروفايل
            val settings = AppSettings(this)
            val dnsServers = effectiveDnsServers(
                settings.dnsProvider, settings.customDnsPrimary, settings.customDnsSecondary
            ).ifEmpty { profile.dns }
            val mtu = effectiveMtu(settings.mtuMode, settings.customMtu)
            SshTunnelState.log("DNS: ${dnsServers.joinToString(", ")}")
            if (mtu != null) SshTunnelState.log("MTU: $mtu")

            val (socksUser, socksPass) = newSocksCredentials()
            val socksBridge = SocksBridge(
                connection = conn,
                // نسخة البروفايل بـ DNS الفعّال حتى يستخدمه مسار DNS
                // الاحتياطي عبر TCP عند غياب udpgw على السيرفر
                profile = profile.copy(dns = dnsServers),
                log = { SshTunnelState.log(it) },
                traffic = { _, _ -> /* العدادات من إحصائيات hev */ },
                socksUsername = socksUser,
                socksPassword = socksPass
            )
            bridge = socksBridge
            val socksPort = socksBridge.start()

            SshTunnelState.updatePhase(SshPhase.STARTING_TUNNEL)
            establishTun(profile.name, dnsServers, mtu)
            startHev(socksPort, mtu, socksUser, socksPass)
            running.set(true)
            SshTunnelState.updatePhase(SshPhase.CONNECTED)
            SshTunnelState.log(L10n.t("النفق قائم — الترافيك يمر عبر TLS/SSH"))
            startForegroundCompat(L10n.t("متصل — ${profile.name}"))
            startStatsPolling { rx, tx ->
                SshTunnelState.setTotals(rx, tx)
                SshTunnelState.sampleSpeed()
            }
        } catch (e: Exception) {
            SshTunnelState.fail(friendlyError(e))
            teardown(userInitiated = false, keepState = true)
            // لا stopSelf هنا: dispatchConnect يقرر إعادة المحاولة أو الإنهاء
        }
    }


    /** حفظ بصمة TOFU في بروفايلها الصحيح فور تعلمها. */
    private fun persistLearnedFingerprint(
        profileId: String,
        hostKey: String? = null,
        tlsCert: String? = null
    ) {
        ConnectGuard.guard({ e -> logServiceFailure(e) }) {
            val store = SshProfileStore(this)
            val current = store.byId(profileId) ?: return@guard
            val updated = current.copy(
                hostKeyFingerprint = hostKey ?: current.hostKeyFingerprint,
                tlsCertFingerprintSha256 =
                    tlsCert ?: current.tlsCertFingerprintSha256
            )
            if (updated != current) store.upsert(updated)
        }
    }

    /**
     * بناء TUN مشترك للوضعين. [dns] هي الخوادم الفعّالة بعد دمج
     * إعدادات التطبيق مع البروفايل، و[mtu] null يعني الافتراضي الحالي.
     */
    private fun establishTun(profileName: String, dns: List<String>, mtu: Int?) {
        val builder = Builder()
            .setSession("Hero VPN — $profileName")
            .setMtu(mtu ?: TUN_MTU)
            .addAddress(TUN_IPV4, 30)
            .addAddress(TUN_IPV6, 126)
            .addRoute("0.0.0.0", 0)
            .addRoute("::", 0)
            .setBlocking(false)
        dns.filter { it.isNotBlank() }.forEach { server ->
            runCatching { builder.addDnsServer(server) }
        }
        // Split Tunneling: نفس الإعداد لكل الأوضاع. حزم حُذفت من الجهاز تُتجاهل.
        val split = AppSettings(this).splitTunnel
        val allowedApps = split.allowed(packageName)
        var allowedAdded = 0
        allowedApps.forEach { pkg ->
            if (runCatching { builder.addAllowedApplication(pkg) }.isSuccess) {
                allowedAdded++
            }
        }
        if (allowedApps.isNotEmpty() && allowedAdded == 0) {
            // قائمة فارغة عند أندرويد تعني «كل التطبيقات» — عكس قصد
            // وضع ONLY تماماً؛ افشل بوضوح بدل تمرير الكل عبر النفق
            throw IllegalStateException(
                L10n.t("تطبيقات Split Tunneling المختارة غير موجودة على الجهاز. راجع القائمة في الإعدادات.")
            )
        }
        split.disallowed(packageName).forEach { pkg ->
            runCatching { builder.addDisallowedApplication(pkg) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }
        tun = builder.establish()
            ?: throw IllegalStateException(L10n.t("رفض النظام إنشاء واجهة VPN"))
    }

    private fun newSocksCredentials(): Pair<String, String> {
        val random = java.security.SecureRandom()
        fun token(): String {
            val bytes = ByteArray(18)
            random.nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }
        return "hero" to token()
    }

    /** تشغيل hev فوق SOCKS المحلي والتحقق أنه بقي يعمل بعد قراءة الإعداد. */
    private fun startHev(socksPort: Int, mtu: Int?, socksUser: String = "", socksPass: String = "") {
        val descriptor = tun ?: throw IllegalStateException(L10n.t("واجهة VPN غير قائمة"))
        val configFile = File(filesDir, "hev-config.yml")
        configFile.writeText(hevConfig(socksPort, mtu, socksUser, socksPass))
        val started = TProxyService.TProxyStartService(
            configFile.absolutePath, descriptor.fd
        )
        if (!started) {
            throw IllegalStateException(L10n.t("فشل تشغيل محرك النفق (hev)"))
        }
        // بدء hev غير حاجب؛ تحقق أنه ما زال يعمل بعد قراءة الإعداد
        Thread.sleep(700)
        if (!TProxyService.TProxyIsRunning()) {
            runCatching { configFile.delete() }
            throw IllegalStateException(L10n.t("توقف محرك النفق (hev) فور بدئه — إعداد النفق مرفوض"))
        }
        // ملف الإعداد يحمل كلمة مرور SOCKS للجلسة؛ hev قرأه فلا يبقى على القرص
        runCatching { configFile.delete() }
    }

    /**
     * وضع VMess/VLESS: بدء نواة Xray (SOCKS محلي بمنفذ محجوز مسبقاً، UDP مفعّل)
     * ← فحص SOCKS5 CONNECT فعلي ← TUN/hev ← «متصل». أي فشل = خطأ مرحلي وفصل نظيف.
     * اتصالات النواة محمية بـ VpnService.protect عبر DialerController.
     */
    private fun connectXray(profileId: String) {
        teardown(userInitiated = false, keepState = true)
        activeMode = MODE_XRAY
        val profile = EphemeralProfiles.xrayById(profileId)
            ?: XrayProfileStore(this).byId(profileId)
        if (profile == null) {
            XrayTunnelState.begin(profileId, L10n.t("بروفايل"))
            XrayTunnelState.fail(L10n.t("البروفايل غير موجود على الجهاز. أعد استيراده."))
            desiredStore.clear()
            stopSelf()
            return
        }
        XrayTunnelState.begin(profile.id, profile.name)
        if (Build.VERSION.SDK_INT < 29) {
            XrayTunnelState.fail(
                L10n.t("وضع VMess/VLESS يحتاج Android 10 أو أحدث على هذا الجهاز ") +
                    L10n.t("(محرك النفق hev).")
            )
            desiredStore.clear()
            stopSelf()
            return
        }
        try {
            val link = try {
                profile.parsed()
            } catch (e: IllegalArgumentException) {
                throw IllegalStateException(e.message ?: L10n.t("رابط البروفايل غير صالح"))
            }
            if (link.protocol == XrayProtocol.TUIC) {
                connectTuic(profile, link)
                return
            }
            XrayTunnelState.log(L10n.t("بدء نواة Xray — ${link.protocol.label}"))
            XrayCore.version()?.let { XrayTunnelState.log(L10n.t("إصدار النواة: $it")) }
            // سطر SNI صريح من نفس مصدر إعداد النواة: القيمة ومصدرها،
            // أو سبب عدم إرساله — حتى يرى المستخدم ما يحدث فعلاً
            when (val sni = XrayConfigBuilder.effectiveServerName(link, profile.sniOverride)) {
                null -> XrayTunnelState.log(
                    L10n.t("الاتصال ده من غير TLS/REALITY، فمش هيتبعت مضيف SNI.")
                )
                "" -> XrayTunnelState.log(
                    L10n.t("مش هيتبعت مضيف SNI: عنوان السيرفر IP والرابط من غير SNI. اكتب تجاوز SNI في البروفايل لو السيرفر محتاجه.")
                )
                else -> XrayTunnelState.log(
                    if (profile.sniOverride.isNotBlank())
                        L10n.t("المضيف SNI المستخدم: $sni (تجاوز يدوي منك، بدل قيمة الرابط)")
                    else
                        L10n.t("المضيف SNI المستخدم: $sni (من الرابط/عنوان السيرفر)")
                )
            }

            // حجز منفذ SOCKS حر قبل توليد الإعداد (يُغلق ثم تلتقطه النواة فوراً)
            val socksPort = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
                .use { it.localPort }
            // DNS/MTU من إعدادات التطبيق؛ «حسب البروفايل»/AUTO يبقيان سلوك البروفايل
            val settings = AppSettings(this)
            val dnsServers = XrayCore.resolveDnsServers(
                effectiveDnsServers(
                    settings.dnsProvider,
                    settings.customDnsPrimary,
                    settings.customDnsSecondary
                ),
                profile.dns
            )
            val mtu = effectiveMtu(settings.mtuMode, settings.customMtu)
            XrayTunnelState.log("DNS: ${dnsServers.joinToString(", ")}")
            if (mtu != null) XrayTunnelState.log("MTU: $mtu")
            // من هنا أي فشل يجب أن يمر بـ teardown ليوقف النواة ويعيد DNS
            val (socksUser, socksPass) = newSocksCredentials()
            xrayRunning = true
            XrayCore.prepare(
                protectFd = { fd -> protect(fd) },
                dnsServer = XrayCore.dnsServerEndpoint(dnsServers.first())
            )
            XrayCore.run(
                XrayCore.applyDnsServersToConfig(
                    XrayConfigBuilder.build(link, socksPort, dnsServers, profile.sniOverride, socksUser, socksPass),
                    dnsServers
                )
            )
            if (!XrayCore.isRunning()) {
                throw IllegalStateException(L10n.t("توقفت نواة Xray فور بدئها"))
            }
            XrayTunnelState.log(L10n.t("النواة تعمل — فحص الاتصال عبر السيرفر…"))
            XrayTunnelState.updatePhase(XrayPhase.CHECKING)
            if (!SocksProbe.probe(socksPort, username = socksUser, password = socksPass)) {
                throw IllegalStateException(
                    L10n.t("فشل فحص الاتصال عبر سيرفر ${link.protocol.label}: لم يرد السيرفر ") +
                        L10n.t("خلال المهلة. قد يكون الرابط منتهياً أو السيرفر متوقفاً أو الشبكة ") +
                        L10n.t("تحجب هذا الاتصال — جرّب رابطاً آخر أو شبكة أخرى.")
                )
            }
            XrayTunnelState.log(L10n.t("نجح فحص الاتصال — تشغيل النفق…"))
            XrayTunnelState.updatePhase(XrayPhase.STARTING_TUNNEL)
            establishTun(profile.name, dnsServers, mtu)
            startHev(socksPort, mtu, socksUser, socksPass)
            running.set(true)
            XrayTunnelState.updatePhase(XrayPhase.CONNECTED)
            XrayTunnelState.log(L10n.t("النفق قائم — الترافيك يمر عبر ${link.protocol.label}"))
            startForegroundCompat(L10n.t("متصل — ${profile.name}"))
            startStatsPolling { rx, tx ->
                XrayTunnelState.setTotals(rx, tx)
                XrayTunnelState.sampleSpeed()
            }
        } catch (e: Throwable) {
            // يشمل فشل تحميل المكتبة native (LinkageError) برسالة عربية بدل انهيار
            XrayTunnelState.fail(
                e.message?.takeIf { it.any { c -> c in '\u0600'..'\u06FF' } }
                    ?: L10n.t("تعذر إنشاء نفق VMess/VLESS. راجع السجل، وتأكد من الرابط واتصالك بالإنترنت.")
            )
            teardown(userInitiated = false, keepState = true)
            // لا stopSelf هنا: dispatchConnect يقرر إعادة المحاولة أو الإنهاء
        }
    }

    /**
     * وضع TUIC: بدء نواة TUIC (SOCKS محلي، فحص QUIC عند البدء)
     * ← فحص SOCKS5 CONNECT فعلي ← TUN/hev ← «متصل».
     * سوكيت UDP الخارجي محمي بـ VpnService.protect عبر callback النواة.
     * يُستدعى داخل try في connectXray فيرث معالجة الخطأ والتنظيف.
     */
    private fun connectTuic(
        profile: com.auravpn.app.data.XrayProfile,
        link: com.auravpn.app.data.XrayLink
    ) {
        XrayTunnelState.log(L10n.t("بدء نواة TUIC — QUIC"))
        val (tuicSni, tuicSniDisabled) = TuicCore.effectiveSni(link, profile.sniOverride)
        when {
            tuicSniDisabled -> XrayTunnelState.log(
                L10n.t("المضيف SNI معطّل في الرابط (disable_sni)، فمش هيتبعت SNI.")
            )
            tuicSni.isEmpty() -> XrayTunnelState.log(
                L10n.t("مش هيتبعت مضيف SNI: عنوان السيرفر IP والرابط من غير SNI. اكتب تجاوز SNI في البروفايل لو السيرفر محتاجه.")
            )
            profile.sniOverride.isNotBlank() -> XrayTunnelState.log(
                L10n.t("المضيف SNI المستخدم: $tuicSni (تجاوز يدوي منك، بدل قيمة الرابط)")
            )
            else -> XrayTunnelState.log(
                L10n.t("المضيف SNI المستخدم: $tuicSni (من الرابط/عنوان السيرفر)")
            )
        }
        if (link.allowInsecure) {
            XrayTunnelState.log(
                L10n.t("تحذير: هذا البروفايل يتجاوز التحقق من شهادة TLS (allowInsecure) — ") +
                    L10n.t("اطلب من مزوّدك رابطاً بشهادة صالحة إن أمكن.")
            )
        }
        val socksPort = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
            .use { it.localPort }
        val settings = AppSettings(this)
        val dnsServers = XrayCore.resolveDnsServers(
            effectiveDnsServers(
                settings.dnsProvider,
                settings.customDnsPrimary,
                settings.customDnsSecondary
            ),
            profile.dns
        )
        val mtu = effectiveMtu(settings.mtuMode, settings.customMtu)
        XrayTunnelState.log("DNS: ${dnsServers.joinToString(", ")}")
        if (mtu != null) XrayTunnelState.log("MTU: $mtu")
        val (socksUser, socksPass) = newSocksCredentials()
        tuicRunning = true
        TuicCore.start(link, socksPort, profile.sniOverride, socksUser, socksPass) { fd -> protect(fd) }
        XrayTunnelState.log(L10n.t("النواة تعمل — فحص الاتصال عبر السيرفر…"))
        XrayTunnelState.updatePhase(XrayPhase.CHECKING)
        if (!SocksProbe.probe(socksPort, username = socksUser, password = socksPass)) {
            throw IllegalStateException(
                L10n.t("فشل فحص الاتصال عبر سيرفر TUIC: لم يرد السيرفر خلال المهلة. ") +
                    L10n.t("قد يكون الرابط منتهياً أو بيانات الاعتماد خاطئة أو الشبكة ") +
                    L10n.t("تحجب UDP — جرّب رابطاً آخر أو شبكة أخرى.")
            )
        }
        XrayTunnelState.log(L10n.t("نجح فحص الاتصال — تشغيل النفق…"))
        XrayTunnelState.updatePhase(XrayPhase.STARTING_TUNNEL)
        establishTun(profile.name, dnsServers, mtu)
        startHev(socksPort, mtu, socksUser, socksPass)
        running.set(true)
        XrayTunnelState.updatePhase(XrayPhase.CONNECTED)
        XrayTunnelState.log(L10n.t("النفق قائم — الترافيك يمر عبر TUIC"))
        startForegroundCompat(L10n.t("متصل — ${profile.name}"))
        startStatsPolling { rx, tx ->
            XrayTunnelState.setTotals(rx, tx)
            XrayTunnelState.sampleSpeed()
        }
    }

    /**
     * وضع OpenVPN: المحرك يدير بروتوكول OpenVPN ويبني TUN عبر
     * VpnService.Builder عندنا (عناوين/DNS/مسارات من السيرفر،
     * مع Split Tunneling وإعدادات DNS/MTU من التطبيق).
     * لا «متصل» إلا بعد مصادقة ناجحة وقيام TUN فعلياً.
     */
    private fun connectOpenVpn(profileId: String) {
        teardown(userInitiated = false, keepState = true)
        activeMode = MODE_OPENVPN
        val profile = EphemeralProfiles.openVpnById(profileId)
            ?: OpenVpnProfileStore(this).byId(profileId)
        if (profile == null) {
            OpenVpnTunnelState.begin(profileId, L10n.t("بروفايل"))
            OpenVpnTunnelState.fail(L10n.t("البروفايل غير موجود على الجهاز. أعد استيراده."))
            desiredStore.clear()
            stopSelf()
            return
        }
        OpenVpnTunnelState.begin(profile.id, profile.name)
        try {
            val info = profile.parsed()
            if (info.needsUsernamePassword && profile.username.isEmpty()) {
                throw IllegalStateException(
                    L10n.t("السيرفر يطلب اسم مستخدم وكلمة مرور. افتح «بيانات الدخول» ") +
                        L10n.t("في بروفايل OpenVPN وأدخلهما ثم اتصل.")
                )
            }
            OpenVpnTunnelState.log(
                L10n.t("بدء OpenVPN — ${info.protocol.uppercase()}")
            )
            val settings = AppSettings(this)
            val dnsOverride = effectiveDnsServers(
                settings.dnsProvider,
                settings.customDnsPrimary,
                settings.customDnsSecondary
            )
            val mtu = effectiveMtu(settings.mtuMode, settings.customMtu)
            val engine = OpenVpnEngine(
                service = this,
                profile = profile,
                dnsOverride = dnsOverride,
                mtuOverride = mtu,
                splitTunnel = settings.splitTunnel,
                onPhase = { OpenVpnTunnelState.updatePhase(it) },
                log = { OpenVpnTunnelState.log(it) },
                onStats = { rx, tx ->
                    OpenVpnTunnelState.setTotals(rx, tx)
                    OpenVpnTunnelState.sampleSpeed()
                },
                // رمز 2FA يُطلب من حوار الواجهة وقت الاتصال؛
                // لا يُحفظ ولا يُسجَّل، ومهلته داخل حالة التحدي
                onChallenge = { prompt, echo ->
                    OpenVpnChallengeState.request(prompt, echo)
                }
            )
            openVpnEngine = engine
            engine.connect()
            running.set(true)
            OpenVpnTunnelState.updatePhase(OpenVpnPhase.CONNECTED)
            OpenVpnTunnelState.log(L10n.t("النفق قائم — الترافيك يمر عبر OpenVPN"))
            startForegroundCompat(L10n.t("متصل — ${profile.name}"))
        } catch (e: Throwable) {
            OpenVpnTunnelState.fail(
                e.message?.takeIf { it.any { c -> c in '\u0600'..'\u06FF' } }
                    ?: L10n.t("تعذر إنشاء نفق OpenVPN. راجع السجل، وتأكد من الملف وبيانات الدخول واتصالك بالإنترنت.")
            )
            teardown(userInitiated = false, keepState = true)
            // لا stopSelf هنا: dispatchConnect يقرر إعادة المحاولة أو الإنهاء
        }
    }


    /** فترة عدادات: أطول عند إطفاء الشاشة إن فعّل المستخدم توفير البطارية. */
    private fun statsIntervalMs(): Long {
        val settings = AppSettings(this)
        if (!settings.batterySaver) return 1000L
        val power = getSystemService(android.os.PowerManager::class.java)
        return if (power?.isInteractive == false) 10_000L else 1000L
    }

    private fun friendlyError(e: Exception): String {
        val message = e.message ?: ""
        return when {
            message.contains(L10n.t("بصمة شهادة")) ->
                L10n.t("بصمة شهادة TLS تغيّرت عن المحفوظة في البروفايل — أوقفنا الاتصال حمايةً لك. إن كنت غيّرت السيرفر، احذف البروفايل وأعد إضافته.")
            message.contains("Auth fail", true) ||
                message.contains("authentication", true) ->
                L10n.t("فشلت مصادقة SSH: تأكد من اسم المستخدم وكلمة المرور أو المفتاح، ومن أن الحساب لم ينتهِ.")
            message.contains("UnknownHost", true) ||
                e is java.net.UnknownHostException ->
                L10n.t("تعذر الوصول لاسم الـ host. تأكد من كتابته ومن اتصالك بالإنترنت.")
            e is java.net.SocketTimeoutException ||
                message.contains("timeout", true) ->
                L10n.t("انتهت مهلة الاتصال بالسيرفر. قد تكون الشبكة تحجب هذا البورت أو السيرفر متوقفاً؛ جرّب شبكة أخرى.")
            message.contains("hostkey", true) || message.contains("HostKey", true) ->
                L10n.t("بصمة مفتاح مضيف SSH لا تطابق البروفايل — أوقفنا الاتصال حمايةً لك.")
            else ->
                L10n.t("تعذر إنشاء نفق TLS/SSH. راجع السجل أسفل، وتأكد من بيانات البروفايل واتصالك بالإنترنت.")
        }
    }

    private fun hevConfig(socksPort: Int, mtu: Int?, socksUser: String = "", socksPass: String = ""): String = """
        tunnel:
          name: tun0
          mtu: ${mtu ?: TUN_MTU}
          ipv4: $TUN_IPV4
          ipv6: '$TUN_IPV6'
          icmp: 'reply'
        socks5:
          port: $socksPort
          address: 127.0.0.1
          udp: 'udp'
          username: '$socksUser'
          password: '$socksPass'
        misc:
          connect-timeout: 10000
          tcp-read-write-timeout: 300000
          udp-read-write-timeout: 60000
          log-level: warn
    """.trimIndent()

    private fun startStatsPolling(onStats: (rx: Long, tx: Long) -> Unit) {
        statsThread?.interrupt()
        statsThread = Thread {
            while (running.get()) {
                try {
                    val stats = TProxyService.TProxyGetStats()
                    if (stats != null && stats.size >= 4) {
                        // [txPackets, txBytes, rxPackets, rxBytes]
                        onStats(stats[3], stats[1])
                    }
                    Thread.sleep(statsIntervalMs())
                } catch (e: InterruptedException) {
                    break
                } catch (e: Exception) {
                    break
                }
            }
        }.apply {
            isDaemon = true
            name = "hero-stats"
            start()
        }
    }


    /**
     * وضع «DNS فقط»: نفق محلي بمسارات /32 لخوادم DNS المختارة فقط،
     * فلا يدخله إلا طلبات DNS، ونعيد إرسالها بسوكيت محمي إلى الخادم
     * المختار. باقي الترافيك يمر على الشبكة مباشرة: لا يتغير IP ولا
     * الدولة، ولا يوجد خادم VPN. لا «يعمل» إلا بعد رد DNS فعلي من
     * الخادم المختار على استعلام اختبار.
     */
    private fun connectDnsOnly() {
        teardown(userInitiated = false, keepState = true)
        activeMode = MODE_DNS
        val settings = AppSettings(this)
        val provider = settings.dnsOnlyProvider
        val servers = DnsOnlyServers.resolve(
            provider, settings.dnsOnlyCustomPrimary, settings.dnsOnlyCustomSecondary
        )
        DnsOnlyState.begin(provider, servers)
        if (servers.isEmpty()) {
            DnsOnlyState.fail(
                L10n.t("أدخل عنوان DNS مخصصاً صالحاً أولاً (IPv4 مثل 8.8.8.8).")
            )
            desiredStore.clear()
            stopSelf()
            return
        }
        DnsOnlyState.log(
            L10n.t("بدء وضع DNS فقط — الخوادم: ") + servers.joinToString(", ")
        )
        try {
            // تحقق فعلي قبل إعلان العمل: استعلام حقيقي لخادم مختار
            val probeServer = servers.firstOrNull { probeDnsServer(it) }
                ?: throw IllegalStateException("dns probe failed")
            DnsOnlyState.log(
                L10n.t("ردّ خادم DNS ") + probeServer +
                    L10n.t(" على استعلام الاختبار")
            )

            val builder = Builder()
                .setSession("Hero VPN — DNS")
                .setMtu(1500)
                .addAddress("198.18.0.1", 30)
                .setBlocking(true)
            servers.forEach { server ->
                builder.addDnsServer(server)
                // المسار الوحيد داخل النفق: خادم DNS نفسه
                builder.addRoute(server, 32)
            }
            // Split Tunneling إن فعّله المستخدم؛ وتطبيقنا نفسه خارج النفق
            // دائماً حتى لا تدور استعلاماته (سوكيتاتنا محمية أصلاً)
            val split = settings.splitTunnel
            val allowed = split.allowed(packageName)
            if (allowed.isNotEmpty()) {
                var added = 0
                allowed.forEach { pkg ->
                    if (runCatching {
                            builder.addAllowedApplication(pkg)
                        }.isSuccess
                    ) {
                        added++
                    }
                }
                if (added == 0) {
                    throw IllegalStateException(
                        L10n.t("تطبيقات Split Tunneling المختارة غير موجودة على الجهاز. راجع القائمة في الإعدادات.")
                    )
                }
            } else {
                (split.disallowed(packageName) + packageName).forEach { pkg ->
                    runCatching { builder.addDisallowedApplication(pkg) }
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                builder.setMetered(false)
            }
            tun = builder.establish()
                ?: throw IllegalStateException(L10n.t("رفض النظام إنشاء واجهة VPN"))
            running.set(true)
            dnsRunning = true
            val generation = ++dnsGeneration
            DnsOnlyState.connected()
            DnsOnlyState.log(
                L10n.t("DNS فقط يعمل — طلبات DNS تذهب للخادم المختار، وباقي الترافيك مباشر دون تغيير IP")
            )
            startForegroundCompat(L10n.t("DNS فقط يعمل — IP لم يتغير"))
            startDnsReader(generation, servers)
        } catch (e: Exception) {
            DnsOnlyState.fail(
                if (e.message == "dns probe failed") {
                    L10n.t("لم يرد خادم DNS المختار. قد تحجب الشبكة DNS الخارجي أو الخادم متوقف؛ جرّب خادماً آخر أو شبكة أخرى.")
                } else {
                    L10n.t("تعذر تشغيل وضع DNS فقط. راجع السجل وحاول تاني.")
                }
            )
            teardown(userInitiated = false, keepState = true)
            // لا stopSelf هنا: dispatchConnect يقرر إعادة المحاولة أو الإنهاء
        }
    }

    /** استعلام DNS اختباري (example.com A) بسوكيت محمي؛ true عند أي رد صالح. */
    private fun probeDnsServer(server: String): Boolean {
        val query = byteArrayOf(
            0x12, 0x34, // ID
            0x01, 0x00, // RD
            0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            7, 'e'.code.toByte(), 'x'.code.toByte(), 'a'.code.toByte(),
            'm'.code.toByte(), 'p'.code.toByte(), 'l'.code.toByte(),
            'e'.code.toByte(),
            3, 'c'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
            0x00, 0x00, 0x01, 0x00, 0x01
        )
        return runCatching {
            java.net.DatagramSocket().use { socket ->
                if (!protect(socket)) return@use false
                socket.soTimeout = 4_000
                val address = java.net.InetAddress.getByName(server)
                socket.send(
                    java.net.DatagramPacket(query, query.size, address, DnsPacket.DNS_PORT)
                )
                val buffer = ByteArray(2048)
                val response = java.net.DatagramPacket(buffer, buffer.size)
                socket.receive(response)
                response.length >= 12 &&
                    response.address == address &&
                    buffer[0] == query[0] && buffer[1] == query[1] &&
                    (buffer[2].toInt() and 0x80) != 0
            }
        }.getOrDefault(false)
    }

    /** قارئ حزم النفق المحلي: DNS فقط، وكل طلب يُمرَّر في خيط مستقل. */
    private fun startDnsReader(generation: Int, servers: List<String>) {
        val descriptor = tun ?: return
        Thread {
            val input = java.io.FileInputStream(descriptor.fileDescriptor)
            val output = java.io.FileOutputStream(descriptor.fileDescriptor)
            dnsInput = input
            dnsOutput = output
            val writeLock = Any()
            val buffer = ByteArray(4096)
            while (dnsRunning && generation == dnsGeneration) {
                val length = try {
                    input.read(buffer)
                } catch (e: Exception) {
                    break
                }
                if (length <= 0) break
                val query = DnsPacket.parseQuery(buffer, length)
                if (query == null) {
                    // TCP/53: RST فوري بدل إسقاط صامت حتى timeout
                    DnsPacket.buildTcpReset(buffer, length)?.let { reset ->
                        runCatching {
                            synchronized(writeLock) { output.write(reset) }
                        }
                    }
                    continue
                }
                DnsOnlyState.onQuery(length)
                try {
                    dnsExecutor.execute {
                        forwardDnsQuery(query, servers, output, writeLock, generation)
                    }
                } catch (e: java.util.concurrent.RejectedExecutionException) {
                    DnsOnlyState.onFailure()
                }
            }
        }.apply {
            isDaemon = true
            name = "hero-dns-reader"
            start()
        }
    }

    /**
     * تمرير طلب واحد: إلى الخادم الموجَّه إليه أصلاً، وعند غياب الرد
     * إلى الخادم الآخر المختار. الرد يُكتب في النفق بحزمة مبنية
     * بعناوين معكوسة. لا يُسجَّل اسم النطاق أبداً.
     */
    private fun forwardDnsQuery(
        query: DnsQueryPacket,
        servers: List<String>,
        output: java.io.FileOutputStream,
        writeLock: Any,
        generation: Int
    ) {
        val targets = (listOf(query.destinationIpText) + servers).distinct()
        for (target in targets) {
            val responsePayload = runCatching {
                java.net.DatagramSocket().use { socket ->
                    if (!protect(socket)) {
                        throw IllegalStateException("protect failed")
                    }
                    socket.soTimeout = 4_000
                    val address = java.net.InetAddress.getByName(target)
                    socket.send(
                        java.net.DatagramPacket(
                            query.payload, query.payload.size,
                            address, DnsPacket.DNS_PORT
                        )
                    )
                    val buffer = ByteArray(4096)
                    val response = java.net.DatagramPacket(buffer, buffer.size)
                    socket.receive(response)
                    // رد موثوق فقط: من الخادم المقصود نفسه، بنفس ID
                    // السؤال وعلم «رد» — لا حقن ردود من أي مصدر
                    val valid = response.length >= 12 &&
                        response.address == address &&
                        query.payload.size >= 2 &&
                        buffer[0] == query.payload[0] &&
                        buffer[1] == query.payload[1] &&
                        (buffer[2].toInt() and 0x80) != 0
                    if (!valid) throw IllegalStateException("bad dns reply")
                    buffer.copyOf(response.length)
                }
            }.getOrNull()
            if (responsePayload != null && responsePayload.size >= 12) {
                if (!dnsRunning || generation != dnsGeneration) return
                val packet = DnsPacket.buildResponse(query, responsePayload)
                val written = runCatching {
                    synchronized(writeLock) { output.write(packet) }
                    true
                }.getOrDefault(false)
                if (written) {
                    DnsOnlyState.onAnswer(
                        packet.size, DnsPacket.isBlockedResponse(responsePayload)
                    )
                } else {
                    DnsOnlyState.onFailure()
                }
                return
            }
        }
        DnsOnlyState.onFailure()
    }

    private fun teardown(userInitiated: Boolean, keepState: Boolean = false) {
        // حوار رمز تحقق معلّق يُلغى مع أي فصل/تبديل
        runCatching { OpenVpnChallengeState.cancel() }
        // بروكسي المشاركة لا يعيش بلا نفق أبداً، أياً كان طريق الفصل
        // (بلاطة/Widget/جدولة/قتل واجهة) — لا من الواجهة فقط
        runCatching { ShareProxyState.stop() }
        dnsRunning = false
        dnsGeneration++
        runCatching { dnsInput?.close() }
        runCatching { dnsOutput?.close() }
        dnsInput = null
        dnsOutput = null
        val wasRunning = running.getAndSet(false)
        statsThread?.interrupt()
        statsThread = null
        if (wasRunning || tun != null) {
            runCatching { TProxyService.TProxyStopService() }
        }
        runCatching { bridge?.stop() }
        bridge = null
        if (xrayRunning) {
            xrayRunning = false
            runCatching { XrayCore.stop() }
        }
        if (tuicRunning) {
            tuicRunning = false
            runCatching { TuicCore.stop() }
        }
        runCatching { openVpnEngine?.disconnect() }
        openVpnEngine = null
        runCatching { connection?.disconnect() }
        connection = null
        runCatching { tun?.close() }
        tun = null
        if (!keepState) {
            if (userInitiated) {
                when (activeMode) {
                    MODE_XRAY -> XrayTunnelState.log(L10n.t("تم الفصل"))
                    MODE_OPENVPN -> OpenVpnTunnelState.log(L10n.t("تم الفصل"))
                    MODE_DNS -> DnsOnlyState.log(L10n.t("تم إيقاف وضع DNS فقط"))
                    else -> SshTunnelState.log(L10n.t("تم الفصل"))
                }
            }
            SshTunnelState.reset()
            XrayTunnelState.reset()
            OpenVpnTunnelState.reset()
            DnsOnlyState.reset()
            activeMode = null
        }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        if (userInitiated) stopSelf()
    }

    override fun onRevoke() {
        commandGeneration.incrementAndGet()
        cancelRetry()
        desiredStore.clear()
        cancelInFlightEngines()
        executor.execute {
            when (activeMode) {
                MODE_XRAY -> XrayTunnelState.log(L10n.t("سحب النظام إذن VPN"))
                MODE_OPENVPN -> OpenVpnTunnelState.log(L10n.t("سحب النظام إذن VPN"))
                MODE_DNS -> DnsOnlyState.log(L10n.t("سحب النظام إذن VPN"))
                else -> SshTunnelState.log(L10n.t("سحب النظام إذن VPN"))
            }
            teardown(userInitiated = true)
        }
        super.onRevoke()
    }

    override fun onDestroy() {
        watchdogThread?.interrupt()
        watchdogThread = null
        networkCallback?.let { callback ->
            runCatching {
                getSystemService(ConnectivityManager::class.java)
                    ?.unregisterNetworkCallback(callback)
            }
        }
        networkCallback = null
        teardown(userInitiated = false)
        executor.shutdownNow()
        super.onDestroy()
    }

    /**
     * بدء/تحديث المقدمة وإشعارها. الضغط على الإشعار يفتح نفس النشاط
     * القائم (CLEAR_TOP|SINGLE_TOP مع launchMode singleTop) بدل
     * واجهة جديدة. أي فشل يُسجَّل منقّى ويُرجع false دون انهيار.
     */
    private fun startForegroundCompat(text: String): Boolean {
        val result = ConnectGuard.guard({ e -> logServiceFailure(e) }) {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    L10n.t("حالة اتصال Hero VPN"),
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            ),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, HeroVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Hero VPN")
            .setContentText(text)
            // اسم البروفايل الطويل يظهر كاملاً عند توسيع الإشعار
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSmallIcon(R.drawable.ic_stat_hero)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(0, L10n.t("فصل"), stopIntent)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        }
        return result != null
    }

    companion object {
        private const val ACTION_CONNECT = "com.auravpn.app.ssh.CONNECT"
        private const val ACTION_STOP = "com.auravpn.app.ssh.STOP"
        private const val EXTRA_PROFILE_ID = "profile_id"
        private const val EXTRA_MODE = "mode"
        private const val MODE_SSH = "ssh"
        private const val MODE_XRAY = "xray"
        private const val MODE_OPENVPN = "openvpn"
        private const val MODE_DNS = "dns_only"
        private const val CHANNEL_ID = "hero_vpn_status"
        private const val NOTIFICATION_ID = 41
        private const val TUN_MTU = 8500
        private const val TUN_IPV4 = "198.18.0.1"
        private const val TUN_IPV6 = "fc00::1"

        fun start(context: Context, profileId: String): Boolean =
            startSsh(context, profileId)

        fun startSsh(context: Context, profileId: String): Boolean =
            startMode(context, profileId, MODE_SSH)

        fun startXray(context: Context, profileId: String): Boolean =
            startMode(context, profileId, MODE_XRAY)

        fun startOpenVpn(context: Context, profileId: String): Boolean =
            startMode(context, profileId, MODE_OPENVPN)

        /**
         * تشغيل وضع DNS فقط (بلا بروفايل) أو إعادة تطبيقه بخوادم جديدة.
         * يُرجع false عند أي فشل بدء (منع خدمة مقدمة من الخلفية
         * مثلاً) بدل رميه على المستدعي وقتل العملية؛ المستدعي
         * يعرض رسالة الخطأ، وهنا يُسجَّل نوع الفشل منقّى.
         */
        fun startDnsOnly(context: Context): Boolean =
            ConnectGuard.guard({ e -> logStartFailure(e) }) {
                val intent = Intent(context, HeroVpnService::class.java)
                    .setAction(ACTION_CONNECT)
                    .putExtra(EXTRA_MODE, MODE_DNS)
                ContextCompat.startForegroundService(context, intent)
            } != null

        private fun startMode(
            context: Context,
            profileId: String,
            mode: String
        ): Boolean =
            ConnectGuard.guard({ e -> logStartFailure(e) }) {
                val intent = Intent(context, HeroVpnService::class.java)
                    .setAction(ACTION_CONNECT)
                    .putExtra(EXTRA_PROFILE_ID, profileId)
                    .putExtra(EXTRA_MODE, mode)
                ContextCompat.startForegroundService(context, intent)
            } != null

        fun stop(context: Context): Boolean =
            ConnectGuard.guard({ e -> logStartFailure(e) }) {
                val intent = Intent(context, HeroVpnService::class.java)
                    .setAction(ACTION_STOP)
                // startService من الخلفية محظور منذ Android 8 وكان
                // فصل الـ Widget يفشل بصمت؛ المقدمة مسموحة دائماً
                // والخدمة تستدعي startForeground في مسار STOP
                ContextCompat.startForegroundService(context, intent)
            } != null

        /** سجل منقّى لفشل بدء/إيقاف الخدمة: نوع الخطأ فقط. */
        private fun logStartFailure(e: Throwable) {
            ConnectGuard.guard({ }) {
                ConnectionLog.add(
                    "Hero VPN",
                    L10n.t("تعذر إنشاء النفق. تأكد من صحة الـ config ومن اتصالك بالإنترنت، وحاول تاني.") +
                        " (" + e.javaClass.simpleName + ")"
                )
            }
        }
    }
}
