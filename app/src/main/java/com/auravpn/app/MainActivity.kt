package com.auravpn.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.auravpn.app.data.AppLockLogic
import com.auravpn.app.data.AppLockStore
import com.auravpn.app.data.AppSettings
import com.auravpn.app.data.ConnectionLog
import com.auravpn.app.data.CrashRecordStore
import com.auravpn.app.data.SelfCheckRunner
import com.auravpn.app.ui.AppLockScreen
import com.auravpn.app.ui.AuraVpnTheme
import com.auravpn.app.ui.ConnectScreen
import com.auravpn.app.ui.L10n
import com.auravpn.app.vpn.ConnectionSchedule
import com.auravpn.app.vpn.ExperienceAlerts
import com.auravpn.app.vpn.TunnelControl
import com.auravpn.app.vpn.VpnMode
import com.auravpn.app.vpn.VpnViewModel

class MainActivity : ComponentActivity() {

    private val vm: VpnViewModel by viewModels()

    private var locked by mutableStateOf(false)

    /** تنبيه استقرار (انهيار سابق/فحص ذاتي) يظهر مرة واحدة عند الفتح. */
    private var stabilityNotice by mutableStateOf<String?>(null)
    private var backgroundedAtMs = 0L

    /** إجراء اتصال خارجي مؤجل حتى فتح قفل التطبيق. */
    private var pendingTunnelAction: Triple<String, VpnMode?, String?>? = null

    /** بروفايل محدد بانتظار إذن VPN. */
    private var pendingProfile: Pair<VpnMode, String>? = null

    override fun attachBaseContext(newBase: android.content.Context) {
        val language = AppSettings(newBase).language
        super.attachBaseContext(L10n.wrapContext(newBase, language))
    }

    /**
     * إذن VPN لاتصال خارجي (بلاطة/Widget/تنبيه قواعد): بعد الموافقة
     * نتصل بآخر بروفايل عبر الـ ViewModel نفسه الذي تعرضه الواجهة.
     */
    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val profile = pendingProfile
            pendingProfile = null
            if (profile != null) {
                vm.connectProfile(profile.first, profile.second)
            } else {
                vm.connectLastProfile()
            }
        } else {
            pendingProfile = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        L10n.init(this, AppSettings(this).language)
        ConnectionLog.init(this)
        ConnectionSchedule.reschedule(this)
        Thread {
            runCatching { ExperienceAlerts.checkAndNotify(this) }
        }.apply { isDaemon = true; name = "hero-experience-alerts"; start() }
        val lockStore = AppLockStore(this)
        locked = AppLockLogic.shouldLockOnLaunch(lockStore.enabled, lockStore.hasPin)
        // تنبيه انهيار سابق: إعادة تشغيل آمنة حدثت أو تنبيه معلّق
        val crashRecovered =
            intent?.getBooleanExtra(HeroApplication.EXTRA_CRASH_RECOVERED, false) == true
        intent?.removeExtra(HeroApplication.EXTRA_CRASH_RECOVERED)
        if (crashRecovered || CrashRecordStore(this).consumeNotice()) {
            stabilityNotice = L10n.t(
                "حصل خطأ غير متوقع وتمت إعادة تشغيل التطبيق بأمان. " +
                    "التفاصيل محفوظة منقّاة في سجل الاتصال (الإعدادات ← التشخيص)."
            )
        }
        // فحص ذاتي سريع في الخلفية: بروفايلات قابلة للفك ومكتبات سليمة،
        // دون إبطاء الفتح أو طلب صلاحيات؛ المشكلة فقط هي ما يظهر
        Thread {
            val issues = runCatching { SelfCheckRunner.run(this) }
                .getOrDefault(emptyList())
            if (issues.isNotEmpty()) {
                issues.forEach { ConnectionLog.add("فحص ذاتي", it) }
                runOnUiThread {
                    val text = L10n.t("فحص ذاتي عند الفتح وجد مشكلة:") +
                        "\n" + issues.joinToString("\n") { "• $it" }
                    stabilityNotice = stabilityNotice?.let { "$it\n\n$text" } ?: text
                }
            }
        }.apply { isDaemon = true; name = "hero-self-check"; start() }
        enableEdgeToEdge()
        setContent {
            // المظهر من حالة VpnViewModel (محفوظ في AppSettings): زر التبديل
            // السريع واختيار الإعدادات يغيّرانه فيُطبق فوراً دون إعادة تشغيل.
            AuraVpnTheme(themeMode = vm.themeMode) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    if (locked) {
                        AppLockScreen(onUnlocked = {
                            locked = false
                            pendingTunnelAction?.let { (action, mode, profileId) ->
                                pendingTunnelAction = null
                                executeTunnelAction(action, mode, profileId)
                            }
                        })
                    } else {
                        ConnectScreen(vm)
                    }
                    stabilityNotice?.let { notice ->
                        AlertDialog(
                            onDismissRequest = { stabilityNotice = null },
                            title = { Text(L10n.t("تنبيه استقرار")) },
                            text = { Text(notice) },
                            confirmButton = {
                                TextButton(onClick = { stabilityNotice = null }) {
                                    Text(L10n.t("تمام"))
                                }
                            }
                        )
                    }
                }
            }
        }
        // إجراء خارجي عند أول إنشاء فقط حتى لا يتكرر التبديل عند
        // إعادة الإنشاء (تدوير/استعادة عملية) بنفس الـ Intent
        if (savedInstanceState == null) handleTunnelIntent(intent)
    }

    override fun onStop() {
        super.onStop()
        backgroundedAtMs = System.currentTimeMillis()
    }

    override fun onStart() {
        super.onStart()
        // نفق قائم في وضع آخر (مثلاً بعد الضغط على إشعار VPN):
        // صحّح الوضع/البروفايل المعروضين دون قطع أو تغيير اختيار
        // عند عدم وجود نفق نشط
        vm.syncWithActiveTunnel()
        val lockStore = AppLockStore(this)
        if (!locked && backgroundedAtMs > 0L &&
            AppLockLogic.shouldLockOnReturn(
                enabled = lockStore.enabled,
                hasPin = lockStore.hasPin,
                timeout = lockStore.lockTimeout,
                backgroundedAtMs = backgroundedAtMs,
                nowMs = System.currentTimeMillis()
            )
        ) {
            locked = true
        }
        backgroundedAtMs = 0L
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // singleTop: إشعار VPN والبلاطة والاختصارات تعيد استخدام
        // نفس النشاط والـ ViewModel؛ زامن مع النفق النشط أولاً
        // (force: نية خارجية تعيد العرض لوضع النفق ولو كان
        // المستخدم يتصفح وضعاً آخر)
        vm.syncWithActiveTunnel(force = true)
        handleTunnelIntent(intent)
    }

    /**
     * ربط عقد [TunnelControl.EXTRA_ACTION] القادم من بلاطة QS أو
     * الـ Widget أو تنبيه قواعد الشبكة بتشغيل/فصل فعلي عبر
     * الـ ViewModel: toggle يبدّل، connect يتصل بآخر بروفايل
     * (مع طلب إذن VPN إن غاب)، disconnect يفصل فوراً ويلغي أي
     * إعادة اتصال تلقائية أو جلسة اتصال ذكي.
     */
    private fun handleTunnelIntent(intent: Intent?) {
        val action = intent?.getStringExtra(TunnelControl.EXTRA_ACTION) ?: return
        // إجراء بلا توكن داخلي = تطبيق آخر يخمن أسماء الـ extras:
        // تجاهل كامل، لا فصل ولا اتصال ولا تجاوز لقفل التطبيق
        if (!TunnelControl.isValidToken(
                this, intent.getStringExtra(TunnelControl.EXTRA_TOKEN)
            )
        ) {
            intent.removeExtra(TunnelControl.EXTRA_ACTION)
            return
        }
        val mode = intent.getStringExtra(TunnelControl.EXTRA_MODE)
            ?.let { runCatching { VpnMode.valueOf(it) }.getOrNull() }
        val profileId = intent.getStringExtra(TunnelControl.EXTRA_PROFILE_ID)
        // استهلاك الإجراء حتى لا يُعاد تنفيذه من نفس الـ Intent
        intent.removeExtra(TunnelControl.EXTRA_ACTION)
        intent.removeExtra(TunnelControl.EXTRA_MODE)
        intent.removeExtra(TunnelControl.EXTRA_PROFILE_ID)
        intent.removeExtra(TunnelControl.EXTRA_TOKEN)
        // الاتصال الخارجي (اختصار/بلاطة) ينتظر فتح قفل التطبيق؛
        // الفصل وحده آمن فوراً
        if (locked && action != TunnelControl.ACTION_DISCONNECT) {
            pendingTunnelAction = Triple(action, mode, profileId)
            return
        }
        executeTunnelAction(action, mode, profileId)
    }

    private fun executeTunnelAction(
        action: String,
        mode: VpnMode?,
        profileId: String?
    ) {
        when (action) {
            TunnelControl.ACTION_DISCONNECT -> vm.disconnect()
            TunnelControl.ACTION_CONNECT -> connectLastWithPermission()
            TunnelControl.ACTION_CONNECT_PROFILE -> {
                if (mode != null && !profileId.isNullOrBlank()) {
                    connectProfileWithPermission(mode, profileId)
                }
            }
            TunnelControl.ACTION_TOGGLE -> {
                if (!vm.toggleExternalConnection()) connectLastWithPermission()
            }
        }
    }

    private fun connectProfileWithPermission(mode: VpnMode, profileId: String) {
        val prepare = vm.permissionIntent()
        if (prepare != null) {
            pendingProfile = mode to profileId
            vpnPermissionLauncher.launch(prepare)
        } else {
            vm.connectProfile(mode, profileId)
        }
    }

    private fun connectLastWithPermission() {
        val prepare = vm.permissionIntent()
        if (prepare != null) {
            // لا نطلب إذن VPN إن لم يوجد بروفايل أصلاً؛ فتح التطبيق
            // وحده يكفي ليرى المستخدم أنه يحتاج استيراد بروفايل
            if (vm.lastConnection != null) vpnPermissionLauncher.launch(prepare)
        } else {
            vm.connectLastProfile()
        }
    }
}
