package com.auravpn.app.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import kotlin.coroutines.resume

/** حالة دعم Shizuku كما تُعرض في الإعدادات. */
enum class ShizukuState {
    /** تطبيق Shizuku غير مثبّت. */
    NOT_INSTALLED,

    /** مثبّت لكن خدمته غير مشغّلة (لم يُفعَّل بعد الإقلاع مثلاً). */
    NOT_RUNNING,

    /** الخدمة تعمل لكن Hero VPN لم يحصل على الصلاحية بعد. */
    NO_PERMISSION,

    /** جاهز: الخدمة تعمل والصلاحية ممنوحة. */
    READY
}

/**
 * بوابة Shizuku الاختيارية (1.11.0).
 *
 * كل عملية تتحقق من الحالة أولاً وتعيد null/false عند غياب الخدمة أو
 * الصلاحية، فلا يتأثر أي وضع قائم. التنفيذ عبر UserService رسمي
 * ([HeroShellService]) يعمل بصلاحية shell، والأوامر من [ShizukuLogic]
 * فقط (قيم ثابتة أو hostname متحقق منه).
 *
 * لا تُسجَّل أسماء شبكات ولا hostnames مخصصة في أي سجل.
 */
object ShizukuManager {

    private const val PERMISSION_REQUEST_CODE = 0x5A17
    private const val BIND_TIMEOUT_MS = 8_000L
    private const val SSID_REFRESH_MIN_MS = 10_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var service: IHeroShellService? = null

    @Volatile
    private var binding = false

    /** آخر SSID قُرئ عبر Shizuku (لقواعد الشبكة دون إذن موقع). */
    @Volatile
    private var cachedSsidValue: String? = null

    @Volatile
    private var cachedSsidAtMs = 0L

    /** SSID مخزّن صالح 60 ثانية فقط؛ القديم لا يفعّل قاعدة موثوقة. */
    val cachedSsid: String?
        get() = cachedSsidValue?.takeIf {
            System.currentTimeMillis() - cachedSsidAtMs <= 60_000L
        }

    @Volatile
    private var lastSsidRefreshMs = 0L

    fun isManagerInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo(ShizukuLogic.MANAGER_PACKAGE, 0)
        true
    }.getOrDefault(false)

    fun state(context: Context): ShizukuState {
        if (!isManagerInstalled(context)) return ShizukuState.NOT_INSTALLED
        val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!alive) return ShizukuState.NOT_RUNNING
        val granted = runCatching {
            !Shizuku.isPreV11() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        return if (granted) ShizukuState.READY else ShizukuState.NO_PERMISSION
    }

    fun isReady(context: Context): Boolean = state(context) == ShizukuState.READY

    /**
     * طلب الصلاحية؛ [onResult] تُستدعى على خيط Shizuku الرئيسي عادة.
     * تعيد false فوراً إن تعذّر الطلب (خدمة غائبة/إصدار قديم).
     */
    fun requestPermission(onResult: (Boolean) -> Unit): Boolean {
        val alive = runCatching { Shizuku.pingBinder() && !Shizuku.isPreV11() }
            .getOrDefault(false)
        if (!alive) return false
        val listener = object : Shizuku.OnRequestPermissionResultListener {
            override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                if (requestCode != PERMISSION_REQUEST_CODE) return
                Shizuku.removeRequestPermissionResultListener(this)
                onResult(grantResult == PackageManager.PERMISSION_GRANTED)
            }
        }
        Shizuku.addRequestPermissionResultListener(listener)
        return runCatching {
            Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
            true
        }.getOrElse {
            Shizuku.removeRequestPermissionResultListener(listener)
            false
        }
    }

    // ------------------------------------------------------------ تنفيذ

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = IHeroShellService.Stub.asInterface(binder)
            binding = false
            synchronized(waiters) {
                waiters.forEach { it(service) }
                waiters.clear()
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            binding = false
        }
    }

    private val waiters = mutableListOf<(IHeroShellService?) -> Unit>()

    private suspend fun awaitService(context: Context): IHeroShellService? {
        service?.let { return it }
        if (!isReady(context)) return null
        val bound = withTimeoutOrNull(BIND_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                synchronized(waiters) {
                    service?.let {
                        cont.resume(it)
                        return@suspendCancellableCoroutine
                    }
                    val waiter: (IHeroShellService?) -> Unit =
                        { svc -> if (cont.isActive) cont.resume(svc) }
                    waiters += waiter
                    cont.invokeOnCancellation {
                        synchronized(waiters) { waiters.remove(waiter) }
                    }
                }
                if (!binding) {
                    binding = true
                    val args = Shizuku.UserServiceArgs(
                        ComponentName(context.packageName, HeroShellService::class.java.name)
                    )
                        .daemon(false)
                        .processNameSuffix("shell")
                        .debuggable(false)
                        .version(1)
                    val ok = runCatching {
                        Shizuku.bindUserService(args, connection)
                        true
                    }.getOrDefault(false)
                    if (!ok) {
                        binding = false
                        synchronized(waiters) {
                            waiters.forEach { it(null) }
                            waiters.clear()
                        }
                    }
                }
            }
        }
        return bound ?: service
    }

    /** تنفيذ أمر؛ null عند غياب الخدمة/الصلاحية أو فشل الربط. */
    suspend fun exec(context: Context, command: String): String? {
        val svc = awaitService(context) ?: return null
        // binder call حاجب: مهلة حتى لا يعلق مستدعي إلى الأبد
        return withTimeoutOrNull(10_000L) {
            runCatching { svc.exec(command) }.getOrElse {
                service = null
                null
            }
        }
    }

    private suspend fun execOk(context: Context, command: String): Boolean {
        val out = exec(context, command) ?: return false
        return ShizukuLogic.splitExit(out).second == 0
    }

    // ------------------------------------------------------------ مزايا

    suspend fun privateDnsState(context: Context): ShizukuLogic.PrivateDnsState? {
        val out = exec(context, ShizukuLogic.privateDnsGetCommand()) ?: return null
        return ShizukuLogic.parsePrivateDns(out)
    }

    /** hostname=null: رجوع للتلقائي. إعداد نظام يبقى بعد إغلاق التطبيق. */
    suspend fun setPrivateDns(context: Context, hostname: String?): Boolean =
        execOk(context, ShizukuLogic.privateDnsSetCommand(hostname))

    suspend fun alwaysOnState(context: Context): ShizukuLogic.AlwaysOnState? {
        val out = exec(context, ShizukuLogic.alwaysOnGetCommand()) ?: return null
        return ShizukuLogic.parseAlwaysOn(out)
    }

    suspend fun setAlwaysOn(context: Context, enabled: Boolean): Boolean =
        execOk(context, ShizukuLogic.alwaysOnSetCommand(context.packageName, enabled))

    suspend fun setLockdown(context: Context, enabled: Boolean): Boolean =
        execOk(context, ShizukuLogic.lockdownSetCommand(context.packageName, enabled))

    suspend fun requestBatteryWhitelist(context: Context): Boolean =
        execOk(context, ShizukuLogic.batteryWhitelistCommand(context.packageName))

    // ------------------------------------------------------------ حزمة Shizuku

    private fun ownUid(context: Context): Int =
        runCatching {
            context.packageManager.getApplicationInfo(context.packageName, 0).uid
        }.getOrDefault(-1)

    /** هل Hero VPN معفى من Data Saver؟ null عند تعذر القراءة. */
    suspend fun dataSaverExempt(context: Context): Boolean? {
        val uid = ownUid(context)
        if (uid < 0) return null
        val out = exec(context, ShizukuLogic.dataSaverWhitelistListCommand())
            ?: return null
        if (ShizukuLogic.splitExit(out).second != 0) return null
        return uid in ShizukuLogic.parseUidList(out)
    }

    suspend fun setDataSaverExempt(context: Context, exempt: Boolean): Boolean {
        val uid = ownUid(context)
        if (uid < 0) return false
        return execOk(context, ShizukuLogic.dataSaverWhitelistCommand(uid, exempt))
    }

    /** هل Data Saver نفسه مشغّل على الجهاز؟ */
    suspend fun dataSaverOn(context: Context): Boolean? {
        val out = exec(context, ShizukuLogic.dataSaverStateCommand()) ?: return null
        if (ShizukuLogic.splitExit(out).second != 0) return null
        return ShizukuLogic.parseDataSaverOn(out)
    }

    /** استهلاك آخر 30 يوماً لكل UID من إحصاءات النظام؛ محلي فقط. */
    suspend fun uidUsage(context: Context): List<ShizukuLogic.UidUsage>? {
        val out = exec(context, ShizukuLogic.netstatsCommand()) ?: return null
        if (ShizukuLogic.splitExit(out).second != 0) return null
        val since = System.currentTimeMillis() / 1000 - 30L * 24 * 3600
        return ShizukuLogic.parseNetstats(out, since)
    }

    /** تقييد/إلغاء تقييد بيانات خلفية تطبيق مختار. */
    suspend fun setBackgroundRestricted(
        context: Context,
        packageName: String,
        restrict: Boolean
    ): Boolean {
        val uid = runCatching {
            context.packageManager.getApplicationInfo(packageName, 0).uid
        }.getOrDefault(-1)
        if (uid < 0) return false
        return execOk(
            context,
            ShizukuLogic.restrictBackgroundCommand(packageName, uid, restrict)
        )
    }

    /** منح إذن إشعارات Hero VPN نفسه عبر shell. */
    suspend fun grantOwnNotifications(context: Context): Boolean =
        execOk(context, ShizukuLogic.grantNotificationsCommand(context.packageName))

    /** SoftAP عارٍ؛ لا مشاركة إنترنت نظام ولا تمرير في النفق. */
    suspend fun startSoftAp(
        context: Context,
        ssid: String,
        passphrase: String
    ): Boolean = execOk(
        context, ShizukuLogic.startSoftApCommand(ssid, passphrase)
    )

    suspend fun stopSoftAp(context: Context): Boolean =
        execOk(context, ShizukuLogic.stopSoftApCommand())

    /** SSID الحالي عبر Shizuku دون إذن موقع؛ null عند التعذر. */
    suspend fun wifiSsid(context: Context): String? {
        val primary = exec(context, ShizukuLogic.wifiSsidCommand())
        val ssid = primary?.let { ShizukuLogic.parseCmdWifiSsid(it) }
            ?: exec(context, ShizukuLogic.wifiSsidFallbackCommand())
                ?.let { ShizukuLogic.parseDumpsysWifiSsid(it) }
        if (ssid != null) {
            cachedSsidValue = ssid
            cachedSsidAtMs = System.currentTimeMillis()
        } else {
            cachedSsidValue = null
            cachedSsidAtMs = 0L
        }
        return ssid
    }

    /**
     * تحديث SSID المخزّن في الخلفية (مخنوق زمنياً) لقواعد الشبكة.
     * [onUpdated] تُستدعى إن تغيّر الاسم حتى يعيد المراقب التقييم.
     */
    fun refreshSsidAsync(context: Context, onUpdated: (() -> Unit)? = null) {
        val now = System.currentTimeMillis()
        if (now - lastSsidRefreshMs < SSID_REFRESH_MIN_MS) return
        if (!isReady(context)) return
        lastSsidRefreshMs = now
        val app = context.applicationContext
        scope.launch {
            val before = cachedSsid
            val ssid = wifiSsid(app)
            if (ssid != before) onUpdated?.invoke()
        }
    }
}
