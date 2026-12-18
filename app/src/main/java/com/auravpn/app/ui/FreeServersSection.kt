package com.auravpn.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.auravpn.app.data.ConnectionLog
import com.auravpn.app.data.FreeOpenVpnServer
import com.auravpn.app.data.FreeServerProbe
import com.auravpn.app.data.FreeServersCache
import com.auravpn.app.data.FreeServersFetcher
import com.auravpn.app.data.FreeSort
import com.auravpn.app.data.FreeXrayParser
import com.auravpn.app.data.FreeXrayServer
import com.auravpn.app.data.OpenVpnProfile
import com.auravpn.app.data.VpnGateParser
import com.auravpn.app.data.XrayProfile
import com.auravpn.app.data.flagEmoji
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

private enum class FreeTab { OPENVPN, VPNBOOK, XRAY, SSH }

private const val PAGE_SIZE = 40
private const val PROBE_LIMIT = 60
/** فحص تلقائي محدود عند فتح القسم: أفضل المرشحين فقط، بلا إسراف بيانات. */
private const val AUTO_PROBE_LIMIT = 20
// توازٍ معتدل: 12 اتصالاً متزامناً لخوادم متطوعين عبر NAT
// الموبايل قد يثير تحديد معدل/حظراً مؤقتاً فيصمت الكل بعده
private const val PROBE_PARALLEL = 6
/** عمر نتيجة ردّاد يستوجب إعادة تحقق في الفحص التلقائي. */
private const val REVALIDATE_RESPONDER_MS = 3L * 60 * 1000

/**
 * قسم «خوادم مجانية»: OpenVPN من VPN Gate وV2Ray من قائمة عامة.
 * ضغطة على خادم تحفظه كبروفايل مشفّر وتتصل عبر الوضع القائم.
 */
@Composable
fun FreeServersSection(
    /** سلسلة مرشحين: المختار أولاً ثم بدائل للانتقال التلقائي عند التعليق. */
    onConnectOpenVpn: (List<OpenVpnProfile>) -> Unit,
    onConnectXray: (XrayProfile) -> Unit,
    onAddSshManual: () -> Unit = {},
    /** فحص تلقائي فقط بلا نفق قائم حتى لا تُقاس الخوادم داخل النفق. */
    autoProbeEnabled: Boolean = true,
    onMessage: (String, Boolean) -> Unit
) {
    val hero = LocalHeroColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cache = remember { FreeServersCache(context) }

    var tab by remember { mutableStateOf(FreeTab.OPENVPN) }
    var loadingTabs by remember { mutableStateOf<Set<FreeTab>>(emptySet()) }
    val loading = tab in loadingTabs
    var probing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var openVpnServers by remember { mutableStateOf<List<FreeOpenVpnServer>>(emptyList()) }
    var xrayServers by remember { mutableStateOf<List<FreeXrayServer>>(emptyList()) }
    var openVpnUpdatedAt by remember { mutableLongStateOf(0L) }
    var xrayUpdatedAt by remember { mutableLongStateOf(0L) }
    var search by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(FreeSort.PING) }
    var countryFilter by remember { mutableStateOf("") }
    var protocolFilter by remember { mutableStateOf("") }
    var measured by remember {
        mutableStateOf(cache.loadProbeResults())
    }
    var probeDone by remember { mutableIntStateOf(0) }
    var probeTotal by remember { mutableIntStateOf(0) }
    var autoProbedFor by remember { mutableLongStateOf(-1L) }
    var visibleCount by remember { mutableIntStateOf(PAGE_SIZE) }
    var pendingXray by remember { mutableStateOf<FreeXrayServer?>(null) }
    var lastTriedOpenVpnId by remember { mutableStateOf<String?>(null) }
    var openVpnViaMirror by remember { mutableStateOf(false) }
    var pendingUdp by remember { mutableStateOf<FreeOpenVpnServer?>(null) }
    var fastestBusy by remember { mutableStateOf(false) }

    fun loadFromCache(forTab: FreeTab): Boolean {
        return try {
            when (forTab) {
                FreeTab.OPENVPN -> cache.loadOpenVpnSources()
                    ?.let { (contents, time) ->
                        openVpnServers = VpnGateParser.mergeServers(
                            contents.map { VpnGateParser.parse(it) }
                        )
                        openVpnUpdatedAt = time
                        true
                    } ?: false
                FreeTab.XRAY -> cache.loadXraySources()?.let { (sources, time) ->
                    xrayServers = FreeXrayParser.merge(sources)
                    xrayUpdatedAt = time
                    true
                } ?: false
                FreeTab.VPNBOOK, FreeTab.SSH -> false
            }
        } catch (e: Exception) {
            false
        }
    }

    fun refresh(forTab: FreeTab) {
        if (forTab in loadingTabs) return
        loadingTabs = loadingTabs + forTab
        error = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    when (forTab) {
                        FreeTab.OPENVPN -> {
                            // الرسمي والمرآة معاً مدمجين: مجموعتان
                            // جزئيتان دوّارتان لنفس البيانات
                            val fetched =
                                FreeServersFetcher.fetchOpenVpn()
                            val parsed = VpnGateParser.mergeServers(
                                fetched.sources.map {
                                    VpnGateParser.parse(it)
                                }
                            )
                            cache.saveOpenVpnSources(fetched.sources)
                            // سطر تشخيص منقّى: مصدر وعدد فقط،
                            // بلا عناوين خوادم
                            ConnectionLog.add(
                                "OpenVPN",
                                L10n.t("خوادم مجانية: حُدّثت القائمة") +
                                    " (" + when {
                                        fetched.usedOfficial &&
                                            fetched.usedMirror ->
                                            L10n.t("رسمي+مرآة")
                                        fetched.usedOfficial ->
                                            L10n.t("رسمي")
                                        else -> L10n.t("مرآة")
                                    } + ") · " + parsed.size + " · TCP 443: " +
                                    parsed.count {
                                        VpnGateParser.isTcp443(it)
                                    }
                            )
                            withContext(Dispatchers.Main) {
                                openVpnServers = parsed
                                openVpnUpdatedAt = System.currentTimeMillis()
                                openVpnViaMirror =
                                    fetched.usedMirror &&
                                        !fetched.usedOfficial
                            }
                        }
                        FreeTab.VPNBOOK, FreeTab.SSH -> Unit
                        FreeTab.XRAY -> {
                            val fetched = FreeServersFetcher.fetchXraySources()
                            val parsed = FreeXrayParser.merge(fetched.sources)
                            cache.saveXraySources(fetched.sources)
                            withContext(Dispatchers.Main) {
                                xrayServers = parsed
                                xrayUpdatedAt = System.currentTimeMillis()
                                if (fetched.failedLabels.isNotEmpty()) {
                                    error = L10n.t(
                                        "تعذر جلب أحد مصدري V2Ray، وبنعرض المصدر التاني بس."
                                    )
                                }
                            }
                        }
                    }
                }
                visibleCount = PAGE_SIZE
            } catch (e: Exception) {
                val hasCache = when (forTab) {
                    FreeTab.OPENVPN -> openVpnServers.isNotEmpty()
                    FreeTab.XRAY -> xrayServers.isNotEmpty()
                    FreeTab.VPNBOOK, FreeTab.SSH -> false
                }
                if (tab == forTab) error =
                    (e.message ?: L10n.t("تعذر جلب قائمة الخوادم المجانية. جرّب لاحقاً.")) +
                    if (hasCache) {
                        " " + L10n.t("بنعرض آخر قائمة محفوظة على الجهاز.")
                    } else {
                        ""
                    }
            } finally {
                loadingTabs = loadingTabs - forTab
            }
        }
    }

    LaunchedEffect(tab) {
        search = ""
        countryFilter = ""
        // افتراضي OpenVPN: TCP فقط (443 في المقدمة بالترتيب)؛
        // UDP ومنافذ TCP الغريبة تُحجب كثيراً على شبكات الموبايل
        protocolFilter = if (tab == FreeTab.OPENVPN) "tcp" else ""
        visibleCount = PAGE_SIZE
        if (tab == FreeTab.SSH || tab == FreeTab.VPNBOOK) return@LaunchedEffect
        val hasCache = loadFromCache(tab)
        val updatedAt = if (tab == FreeTab.OPENVPN) openVpnUpdatedAt else xrayUpdatedAt
        val stale = System.currentTimeMillis() - updatedAt > FreeServersCache.STALE_MS
        if (!hasCache || stale) refresh(tab)
    }

    val filteredOpenVpn = remember(
        openVpnServers, search, sort, countryFilter, protocolFilter, measured
    ) {
        val q = search.trim().lowercase()
        val filtered = openVpnServers.filter { server ->
            (countryFilter.isEmpty() || server.countryCode == countryFilter) &&
                (protocolFilter.isEmpty() ||
                    (protocolFilter == "tcp443" &&
                        server.protocol.equals("tcp", ignoreCase = true) &&
                        server.port == 443) ||
                    server.protocol.equals(protocolFilter, ignoreCase = true)) &&
                (q.isEmpty() || server.country.lowercase().contains(q) ||
                    server.ip.contains(q) || server.hostName.lowercase().contains(q) ||
                    server.port.toString() == q)
        }
        VpnGateParser.sort(filtered, sort, measured)
    }

    val filteredXray = remember(
        xrayServers, search, sort, countryFilter, protocolFilter, measured
    ) {
        val q = search.trim().lowercase()
        val filtered = xrayServers.filter { server ->
            (countryFilter.isEmpty() || server.countryCode == countryFilter) &&
                (protocolFilter.isEmpty() ||
                    server.parsed.protocol.label.equals(protocolFilter, ignoreCase = true)) &&
                (q.isEmpty() || server.countryCode.lowercase().contains(q) ||
                    server.parsed.host.lowercase().contains(q) ||
                    server.parsed.port.toString() == q ||
                    server.parsed.protocol.label.lowercase().contains(q))
        }
        FreeXrayParser.sort(filtered, sort, measured)
    }

    /**
     * فحص استجابة فعلي: لخوادم OpenVPN حزمة hard-reset وانتظار
     * رد تحكم صالح (TCP وUDP)، لا مجرد فتح TCP الذي كان يكذب
     * مع خوادم تعلّق في WAIT. توازٍ ومهلة محدودان، وتقدم
     * ظاهر، والنتائج تُحفظ مؤقتاً وتعيد ترتيب القائمة:
     * الردّاد الأسرع أولاً والصامت أخيراً معلَّماً. يرجع النتائج
     * ويحدّث [measured] والكاش؛ منفصل عن الإعلان حتى يعيد زر
     * «الأسرع» استخدامه وينتظر نتيجته بدل فحص موازٍ ثانٍ.
     */
    suspend fun runProbe(
        openVpnTargets: List<FreeOpenVpnServer>,
        xrayTargets: List<FreeXrayServer>
    ): List<Pair<String, Int?>> {
        if (probing) return emptyList()
        val total = openVpnTargets.size + xrayTargets.size
        if (total == 0) return emptyList()
        probing = true
        probeDone = 0
        probeTotal = total
        return try {
            val results = withContext(Dispatchers.IO) {
                coroutineScope {
                    val semaphore = Semaphore(PROBE_PARALLEL)
                    val openVpnJobs = openVpnTargets.map { server ->
                        async {
                            val result = semaphore.withPermit {
                                server.id to FreeServerProbe.openVpnPingMs(
                                    server.ip, server.port, server.protocol
                                )
                            }
                            withContext(Dispatchers.Main) { probeDone++ }
                            result
                        }
                    }
                    val xrayJobs = xrayTargets.map { server ->
                        async {
                            val result = semaphore.withPermit {
                                server.id to FreeServerProbe.tcpPingMs(
                                    server.parsed.host, server.parsed.port
                                )
                            }
                            withContext(Dispatchers.Main) { probeDone++ }
                            result
                        }
                    }
                    (openVpnJobs + xrayJobs).awaitAll()
                }
            }
            // الدمج في الكاش يحفظ وقت كل نتيجة وينتهي كلٌّ وحده؛
            // لا ندمج فوق ذاكرة الجلسة حتى لا يعيش ردّاد مات
            measured = cache.mergeProbeResults(results.toMap())
            results
        } finally {
            probing = false
        }
    }

    fun probeServers(
        openVpnTargets: List<FreeOpenVpnServer>,
        xrayTargets: List<FreeXrayServer>,
        announce: Boolean
    ) {
        if (probing) return
        scope.launch {
            val results = runProbe(openVpnTargets, xrayTargets)
            if (announce && results.isNotEmpty()) {
                val reachable = results.count { it.second != null }
                onMessage(
                    L10n.t("فحص الاستجابة خلص: $reachable من ${results.size} خادم رد فعلياً. الصامت اتعلّم واتأخر في القائمة."),
                    false
                )
            }
        }
    }

    fun probeAll() {
        if (!autoProbeEnabled) {
            // قياس أثناء نفق قائم يقيس داخل النفق فيعلّم
            // الخوادم بقياس مضلل يُحفظ في الذاكرة
            onMessage(
                L10n.t("افصل النفق الأول قبل اختبار الخوادم، حتى لا يُقاس الرد داخل النفق نفسه."),
                true
            )
            return
        }
        when (tab) {
            FreeTab.OPENVPN -> probeServers(
                filteredOpenVpn.take(PROBE_LIMIT), emptyList(), announce = true
            )
            FreeTab.XRAY -> probeServers(
                emptyList(), filteredXray.take(PROBE_LIMIT), announce = true
            )
            FreeTab.VPNBOOK, FreeTab.SSH -> Unit
        }
    }

    // فحص تلقائي محدود مرة واحدة لكل قائمة محدثة عند فتح قسم
    // OpenVPN: أفضل 30 مرشحاً TCP بترتيب الاتصال، حتى تظهر
    // العلامات والترتيب الصحيح دون أن يضغط المستخدم شيئاً.
    // حزم صغيرة جداً فلا عبء يذكر على بيانات الموبايل.
    LaunchedEffect(tab, openVpnServers, openVpnUpdatedAt) {
        if (tab != FreeTab.OPENVPN || openVpnServers.isEmpty() ||
            !autoProbeEnabled
        ) {
            return@LaunchedEffect
        }
        if (autoProbedFor == openVpnUpdatedAt) return@LaunchedEffect
        autoProbedFor = openVpnUpdatedAt
        // نتائج منتهية/من شبكة أخرى لا تحكم الترتيب بعد الآن
        measured = cache.loadProbeResults()
        // تهدئة: دخول القسم المتكرر لا يعيد الفحص كل مرة ما
        // لم تتحدث القائمة بعد آخر فحص تلقائي
        val nowMs = System.currentTimeMillis()
        if (nowMs - cache.lastAutoProbeAtMs <
            FreeServersCache.AUTO_PROBE_COOLDOWN_MS &&
            openVpnUpdatedAt <= cache.lastAutoProbeAtMs
        ) {
            return@LaunchedEffect
        }
        val probeEntries = cache.loadProbeEntries()
        val targets = VpnGateParser.diversify(
            VpnGateParser.sort(
                openVpnServers.filter {
                    it.protocol.equals("tcp", ignoreCase = true)
                },
                FreeSort.PING,
                measured
            )
        )
            // الصامت وغير المختبر يُفحصان، والردّاد الأقدم من
            // 3 دقائق يُعاد التحقق منه. التصفية قبل الحد حتى
            // تُملأ العشرون ببدائل منوَّعة بدل فراغات ردّادين
            // طازجين في رأس القائمة
            .filter { server ->
                val entry = probeEntries[server.id]
                entry == null || entry.first == null ||
                    System.currentTimeMillis() - entry.second >
                    REVALIDATE_RESPONDER_MS
            }
            .take(AUTO_PROBE_LIMIT)
        if (targets.isNotEmpty()) {
            cache.lastAutoProbeAtMs = System.currentTimeMillis()
            probeServers(targets, emptyList(), announce = false)
        }
    }

    fun connectOpenVpn(server: FreeOpenVpnServer, confirmedUdp: Boolean = false) {
        // UDP يُحجب كثيراً على شبكات الموبايل فلا يرد الخادم أصلاً
        // — حذّر قبل المحاولة
        if (!confirmedUdp &&
            server.protocol.equals("udp", ignoreCase = true)
        ) {
            pendingUdp = server
            return
        }
        lastTriedOpenVpnId = server.id
        // نتيجة محاولة حقيقية أخيرة قد علّمت خادماً صامتاً في
        // الكاش بعد بناء measured في الذاكرة؛ لا نعيد اختياره
        // كأنه ردّاد في سلسلة جديدة
        measured = cache.loadProbeResults()
        // سلسلة انتقال تلقائي منوَّعة: المختار أولاً ثم أفضل
        // الردّادين، والصامت حشو أخير فقط إن لم تكفِ البدائل
        val chain = VpnGateParser.chainCandidates(
            filteredOpenVpn, server, measured
        )
        runCatching { chain.map { it.toProfile() } }
            .onSuccess(onConnectOpenVpn)
            .onFailure {
                onMessage(
                    L10n.t("الخادم المجاني ده غير صالح للاتصال. جرّب غيره."),
                    true
                )
            }
    }

    /** بدء سلسلة الانتقال القائمة من خادم «الأسرع» المختار. */
    fun connectFastestChain(server: FreeOpenVpnServer) {
        lastTriedOpenVpnId = server.id
        measured = cache.loadProbeResults()
        // السلسلة من القائمة الكاملة لا المرئية بالفلاتر:
        // «الأسرع» وعد بأفضل ردّاد TCP 443 في القائمة كلها،
        // والبدائل منوَّعة كما في أي اتصال مجاني
        val ordered = VpnGateParser.sort(
            openVpnServers, FreeSort.PING, measured
        )
        val chain = VpnGateParser.chainCandidates(ordered, server, measured)
        onMessage(
            L10n.t("أسرع خادم ردّاد: ${server.country} (${measured[server.id]} ms) — جارٍ الاتصال، ولو علّق هننتقل تلقائياً لغيره."),
            false
        )
        runCatching { chain.map { it.toProfile() } }
            .onSuccess(onConnectOpenVpn)
            .onFailure {
                onMessage(
                    L10n.t("الخادم المجاني ده غير صالح للاتصال. جرّب غيره."),
                    true
                )
            }
    }

    /**
     * زر «أسرع خادم مجاني» بضغطة واحدة: أسرع ردّاد TCP 443
     * معروف يتصل فوراً؛ بلا ردّاد معروف ننتظر فحصاً جارياً أو
     * نفحص أفضل مرشحي TCP 443 (حد محدود منوَّع) ثم نتصل
     * بالأسرع، وإن لم يرد أحد تظهر حالة واضحة بدل اتصال أعمى
     * بخادم غير مختبر قد يعلّق في WAIT.
     */
    fun connectFastest() {
        if (fastestBusy || loading || openVpnServers.isEmpty()) return
        measured = cache.loadProbeResults()
        VpnGateParser.fastestTcp443Responder(openVpnServers, measured)
            ?.let { known ->
                connectFastestChain(known)
                return
            }
        if (!autoProbeEnabled) {
            onMessage(
                L10n.t("افصل النفق الأول قبل اختبار الخوادم، حتى لا يُقاس الرد داخل النفق نفسه."),
                true
            )
            return
        }
        fastestBusy = true
        scope.launch {
            try {
                var waitedMs = 0
                while (probing && waitedMs < 15_000) {
                    delay(250)
                    waitedMs += 250
                }
                var best = VpnGateParser.fastestTcp443Responder(
                    openVpnServers, measured
                )
                if (best == null) {
                    val targets = VpnGateParser.fastestProbeTargets(
                        openVpnServers, measured
                    )
                    if (targets.isNotEmpty()) {
                        runProbe(targets, emptyList())
                        best = VpnGateParser.fastestTcp443Responder(
                            openVpnServers, measured
                        )
                    }
                }
                if (best == null) {
                    onMessage(
                        L10n.t("لا يوجد خادم TCP 443 ردّاد حالياً. حدّث القائمة أو اضغط «اختبار الكل» وجرّب تاني، أو اختر خادماً يدوياً من القائمة."),
                        true
                    )
                } else {
                    connectFastestChain(best)
                }
            } finally {
                fastestBusy = false
            }
        }
    }

    fun connectXray(server: FreeXrayServer) {
        if (!cache.xrayWarningAcknowledged) {
            pendingXray = server
            return
        }
        runCatching { server.toProfile() }
            .onSuccess(onConnectXray)
            .onFailure {
                onMessage(L10n.t("الخادم المجاني ده غير صالح للاتصال. جرّب غيره."), true)
            }
    }

    Column {
        // تبويبا المصدرين
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(hero.surface)
                .border(1.dp, hero.line, RoundedCornerShape(20.dp))
                .padding(5.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            FreeTabButton(
                label = "OpenVPN",
                active = tab == FreeTab.OPENVPN,
                modifier = Modifier.weight(1f)
            ) { tab = FreeTab.OPENVPN }
            FreeTabButton(
                label = "VPNBook",
                active = tab == FreeTab.VPNBOOK,
                modifier = Modifier.weight(1f)
            ) { tab = FreeTab.VPNBOOK }
            FreeTabButton(
                label = "V2Ray",
                active = tab == FreeTab.XRAY,
                modifier = Modifier.weight(1f)
            ) { tab = FreeTab.XRAY }
            FreeTabButton(
                label = "SSH",
                active = tab == FreeTab.SSH,
                modifier = Modifier.weight(1f)
            ) { tab = FreeTab.SSH }
        }

        Spacer(Modifier.height(12.dp))

        HeroBanner(
            text = when (tab) {
                FreeTab.OPENVPN ->
                    L10n.t("خوادم OpenVPN مجانية من شبكة VPN Gate التطوعية. المشغّلون متطوعون مجهولون ويرون وجهات اتصالك، فاستخدمها للتصفح والتجربة لا للحسابات الحساسة أو البنوك.")
                FreeTab.VPNBOOK ->
                    L10n.t("كل ما يخص VPNBook هنا: خدمة OpenVPN مجانية بلا حساب، لكن ملفاتها وكلمة سرها المشتركة على صفحتها الرسمية فقط وتتغير دورياً، فالتنزيل والاستيراد يدويان من جهازك. مشغّل الخدمة يرى وجهات اتصالك، فهي للتجربة والتصفح لا للحسابات الحساسة أو البنوك.")
                FreeTab.XRAY ->
                    L10n.t("تحذير أمان: خوادم V2Ray دي من قائمة عامة ومشغّلوها مجهولون ويرون وجهات اتصالك. للتجربة والتصفح فقط — لا حسابات حساسة ولا بنوك ولا كلمات مرور مهمة.")
                FreeTab.SSH ->
                    L10n.t("لا توجد حسابات SSH مجانية مشتركة آمنة يمكن تضمينها في التطبيق: الحساب يُنشأ لكل مستخدم وينتهي خلال أيام. أنشئ حسابك المجاني بنفسك وأدخل بياناته على جهازك فقط — لا تشاركها مع أحد.")
            },
            isError = tab == FreeTab.XRAY
        )

        Spacer(Modifier.height(12.dp))

        if (tab == FreeTab.VPNBOOK) {
            FreeGuideCard(
                title = L10n.t("مصدر OpenVPN تاني: VPNBook (يدوي)"),
                body = L10n.t("VPNBook خدمة مجانية بلا حساب وخوادمها OpenVPN حقيقية (أمريكا/كندا/بريطانيا/ألمانيا/فرنسا) ببورت TCP 443، لكن كلمة سرها المشتركة تتغير كل أسبوع أو أسبوعين وتُنشر على صفحتها الرسمية فقط، فلا يمكن جلبها تلقائياً بثبات. افتح الصفحة الرسمية، نزّل ملف .ovpn باختيار TCP 443، وانسخ اسم المستخدم وكلمة السر الحالية من نفس الصفحة، ثم استورد الملف من «بروفايلاتي». مشغّل الخدمة يرى وجهات اتصالك فهي للتجربة والتصفح لا للحسابات الحساسة."),
                primaryLabel = L10n.t("فتح صفحة VPNBook الرسمية"),
                onPrimary = {
                    openExternalUrl(context, "https://www.vpnbook.com/freevpn/openvpn")
                },
            )
        } else if (tab == FreeTab.SSH) {
            FreeGuideCard(
                title = L10n.t("حساب SSH/TLS مجاني (STunnel)"),
                body = L10n.t("١) افتح sshOcean واختر SSH STunnel وخادماً أوروبياً قريباً، وأنشئ حساباً مجانياً (٧ أيام عادة). ٢) احتفظ بالـ host واسم المستخدم وكلمة المرور لنفسك. ٣) اضغط زر الإضافة هنا: النموذج جاهز ببورت 443 وطريقة المضيف SNI، أدخل بياناتك واتصل. تنبيه: مشغّل الحساب المجاني يرى وجهات اتصالك، فهو للتجربة والتصفح لا للحسابات الحساسة، ولا تعيد استخدام كلمة مرور مهمة."),
                primaryLabel = L10n.t("إنشاء حساب مجاني في sshOcean"),
                onPrimary = { openExternalUrl(context, "https://sshocean.com/ssh-stunnel") },
                secondaryLabel = L10n.t("إضافة حسابي يدوياً (443 + SNI)"),
                onSecondary = onAddSshManual
            )
        } else {

        if (tab == FreeTab.OPENVPN) {
            Button(
                onClick = { connectFastest() },
                enabled = !loading && !fastestBusy &&
                    openVpnServers.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = hero.primary,
                    contentColor = hero.onPrimary
                ),
                shape = RoundedCornerShape(14.dp)
            ) {
                if (fastestBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = hero.onPrimary,
                        strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(L10n.t("جارٍ البحث عن أسرع خادم TCP 443 ردّاد…"))
                } else {
                    Text(L10n.t("اتصل بأسرع خادم مجاني (TCP 443)"))
                }
            }
            // حالة واضحة إن فُحصت خوادم TCP 443 ولم يرد أيٌّ منها
            val tcp443Probed = openVpnServers.any {
                VpnGateParser.isTcp443(it) && measured.containsKey(it.id)
            }
            val hasResponder = VpnGateParser.fastestTcp443Responder(
                openVpnServers, measured
            ) != null
            if (tcp443Probed && !hasResponder && !probing && !fastestBusy) {
                Spacer(Modifier.height(6.dp))
                Text(
                    L10n.t("لا يوجد خادم TCP 443 ردّاد حالياً. حدّث القائمة أو اضغط «اختبار الكل» وجرّب تاني، أو اختر خادماً يدوياً من القائمة."),
                    style = MaterialTheme.typography.bodySmall,
                    color = hero.danger
                )
            }
            Spacer(Modifier.height(10.dp))
        }

        OutlinedTextField(
            value = search,
            onValueChange = {
                search = it
                visibleCount = PAGE_SIZE
            },
            modifier = Modifier.fillMaxWidth(),
            placeholder = {
                Text(
                    L10n.t("ابحث بالدولة أو المضيف أو المنفذ…"),
                    color = hero.textLo
                )
            },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = hero.primary,
                unfocusedBorderColor = hero.line,
                focusedTextColor = hero.textHi,
                unfocusedTextColor = hero.textHi,
                cursorColor = hero.primary
            )
        )

        Spacer(Modifier.height(10.dp))

        // الترتيب
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(L10n.t("ترتيب: البينج"), sort == FreeSort.PING) {
                sort = FreeSort.PING
            }
            if (tab == FreeTab.OPENVPN) {
                FilterChip(L10n.t("ترتيب: السرعة"), sort == FreeSort.SPEED) {
                    sort = FreeSort.SPEED
                }
            }
            FilterChip(L10n.t("ترتيب: الدولة"), sort == FreeSort.COUNTRY) {
                sort = FreeSort.COUNTRY
            }
        }

        Spacer(Modifier.height(8.dp))

        // فلتر البروتوكول
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(L10n.t("البروتوكول: الكل"), protocolFilter.isEmpty()) {
                protocolFilter = ""
                visibleCount = PAGE_SIZE
            }
            val protocols = if (tab == FreeTab.OPENVPN) {
                listOf("tcp443", "tcp", "udp")
            } else {
                xrayServers.map { it.parsed.protocol.label }.distinct().sorted()
            }
            protocols.forEach { protocol ->
                FilterChip(
                    when {
                        protocol == "tcp443" -> L10n.t("TCP 443 · موصى به")
                        tab == FreeTab.OPENVPN -> protocol.uppercase()
                        else -> protocol
                    },
                    protocolFilter.equals(protocol, ignoreCase = true)
                ) {
                    protocolFilter = protocol
                    visibleCount = PAGE_SIZE
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        // فلتر الدولة (أكثر الدول تكراراً)
        val countries = remember(tab, openVpnServers, xrayServers) {
            val codes = if (tab == FreeTab.OPENVPN) {
                openVpnServers.map { it.countryCode }
            } else {
                xrayServers.map { it.countryCode }
            }
            codes.filter { it.isNotEmpty() }
                .groupingBy { it }.eachCount().entries
                .sortedByDescending { it.value }.take(14).map { it.key }
        }
        if (countries.isNotEmpty()) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(L10n.t("الدولة: الكل"), countryFilter.isEmpty()) {
                    countryFilter = ""
                    visibleCount = PAGE_SIZE
                }
                countries.forEach { code ->
                    FilterChip("${flagEmoji(code)} $code", countryFilter == code) {
                        countryFilter = code
                        visibleCount = PAGE_SIZE
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = { refresh(tab) },
                enabled = !loading,
                colors = ButtonDefaults.buttonColors(
                    containerColor = hero.primary,
                    contentColor = hero.onPrimary
                ),
                shape = RoundedCornerShape(14.dp)
            ) {
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = hero.onPrimary,
                        strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(L10n.t("تحديث القائمة"))
            }
            OutlinedButton(
                onClick = { probeAll() },
                enabled = !probing && !loading,
                shape = RoundedCornerShape(14.dp)
            ) {
                if (probing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = hero.primary,
                        strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(L10n.t("اختبار الكل"), color = hero.textHi)
            }
        }

        Spacer(Modifier.height(10.dp))

        val count = if (tab == FreeTab.OPENVPN) filteredOpenVpn.size else filteredXray.size
        val updatedAt = if (tab == FreeTab.OPENVPN) openVpnUpdatedAt else xrayUpdatedAt
        Text(
            text = L10n.t("الخوادم المتاحة: $count") +
                if (updatedAt > 0) {
                    " · " + L10n.t("آخر تحديث: ${formatUpdateTime(updatedAt)}")
                } else {
                    ""
                },
            style = MaterialTheme.typography.bodySmall,
            color = hero.textLo
        )

        if (probing && probeTotal > 0) {
            Spacer(Modifier.height(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    color = hero.primary,
                    strokeWidth = 2.dp
                )
                Text(
                    L10n.t("جارٍ فحص استجابة الخوادم فعلياً… $probeDone من $probeTotal"),
                    style = MaterialTheme.typography.bodySmall,
                    color = hero.textLo
                )
            }
        } else if (tab == FreeTab.OPENVPN && measured.isNotEmpty()) {
            val responsive = filteredOpenVpn.count { measured[it.id] != null }
            val silent = filteredOpenVpn.count {
                measured.containsKey(it.id) && measured[it.id] == null
            }
            if (responsive + silent > 0) {
                Spacer(Modifier.height(6.dp))
                Text(
                    L10n.t("فحص الاستجابة: $responsive ردّاد في المقدمة · $silent صامت معلَّم في الآخر. الضغط على خادم يتصل به وينتقل تلقائياً لغيره إن علّق."),
                    style = MaterialTheme.typography.bodySmall,
                    color = hero.textLo
                )
            }
        }

        if (updatedAt > 0 &&
            System.currentTimeMillis() - updatedAt > 24L * 60 * 60 * 1000
        ) {
            Spacer(Modifier.height(6.dp))
            Text(
                L10n.t("تنبيه: القائمة المحفوظة قديمة (أكتر من يوم) وأغلب خوادمها غالباً ماتت. اضغط «تحديث القائمة» وجرّب شبكة تانية إن فشل الجلب."),
                style = MaterialTheme.typography.bodySmall,
                color = hero.danger
            )
        }
        if (tab == FreeTab.OPENVPN && openVpnViaMirror) {
            Spacer(Modifier.height(6.dp))
            Text(
                L10n.t("تعذر الوصول لموقع VPN Gate الرسمي من شبكتك، فجلبنا نفس القائمة من مرآة عامة احتياطية."),
                style = MaterialTheme.typography.bodySmall,
                color = hero.textLo
            )
        }

        error?.let { message ->
            Spacer(Modifier.height(10.dp))
            HeroBanner(text = message, isError = true)
        }

        if (tab == FreeTab.OPENVPN && lastTriedOpenVpnId != null &&
            filteredOpenVpn.size > 1
        ) {
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = {
                    val index = filteredOpenVpn.indexOfFirst {
                        it.id == lastTriedOpenVpnId
                    }
                    val next = filteredOpenVpn[(index + 1).mod(filteredOpenVpn.size)]
                    connectOpenVpn(next)
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            ) {
                Text(
                    L10n.t("ما اتصلش؟ جرّب الخادم التالي في القائمة"),
                    color = hero.textHi
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        if (loading && count == 0) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(color = hero.primary)
                Spacer(Modifier.width(10.dp))
                Text(L10n.t("جارٍ جلب الخوادم المجانية…"), color = hero.textLo)
            }
        } else if (count == 0) {
            Text(
                L10n.t("لا توجد خوادم مطابقة. حدّث القائمة أو غيّر البحث والفلاتر."),
                color = hero.textLo,
                style = MaterialTheme.typography.bodyMedium
            )
        } else if (tab == FreeTab.OPENVPN) {
            filteredOpenVpn.take(visibleCount).forEach { server ->
                FreeOpenVpnCard(
                    server = server,
                    measuredPing = measured[server.id],
                    probed = measured.containsKey(server.id)
                ) { connectOpenVpn(server) }
                Spacer(Modifier.height(10.dp))
            }
        } else {
            filteredXray.take(visibleCount).forEach { server ->
                FreeXrayCard(
                    server = server,
                    measuredPing = measured[server.id],
                    probed = measured.containsKey(server.id)
                ) { connectXray(server) }
                Spacer(Modifier.height(10.dp))
            }
        }

        if (count > visibleCount) {
            OutlinedButton(
                onClick = { visibleCount += PAGE_SIZE },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            ) {
                Text(L10n.t("عرض المزيد من الخوادم"), color = hero.textHi)
            }
        }

        Spacer(Modifier.height(6.dp))
        Text(
            text = L10n.t("الضغط على خادم يحفظه كبروفايل مشفّر في «بروفايلاتي» ويتصل به، وإن علّق أو فشل ينتقل تلقائياً لأفضل خادم ردّاد بعده بحد 5 محاولات، والفصل اليدوي يوقف السلسلة فوراً. الفحص يرسل حزمة OpenVPN أولى وينتظر رد الخادم فعلياً على TCP وUDP، لكنه لا يثبت اكتمال المصافحة ولا صحة بيانات الدخول، وخادم يفرض tls-auth قد يظهر صامتاً رغم أنه يعمل بملفه. الردّاد الأسرع في المقدمة والصامت معلَّم في الآخر."),
            style = MaterialTheme.typography.bodySmall,
            color = hero.textLo
        )

        }
    }

    pendingUdp?.let { server ->
        AlertDialog(
            onDismissRequest = { pendingUdp = null },
            containerColor = hero.surface,
            shape = RoundedCornerShape(28.dp),
            title = { Text(L10n.t("تحذير: خادم UDP"), color = hero.textHi) },
            text = {
                Text(
                    L10n.t("خوادم UDP كثيراً ما تُحجب على شبكات الموبايل فلا يرد الخادم أصلاً، بينما TCP 443 أرجح عبوراً. جرّب TCP 443 أولاً إن كنت على بيانات الموبايل."),
                    color = hero.textLo,
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingUdp = null
                        protocolFilter = "tcp443"
                        visibleCount = PAGE_SIZE
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = hero.primary,
                        contentColor = hero.onPrimary
                    )
                ) { Text(L10n.t("عرض TCP 443")) }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingUdp = null
                        connectOpenVpn(server, confirmedUdp = true)
                    }
                ) { Text(L10n.t("اتصل رغم ذلك")) }
            }
        )
    }

    pendingXray?.let { server ->
        AlertDialog(
            onDismissRequest = { pendingXray = null },
            containerColor = hero.surface,
            shape = RoundedCornerShape(28.dp),
            title = { Text(L10n.t("تحذير أمان قبل الاتصال"), color = hero.textHi) },
            text = {
                Text(
                    L10n.t("الخادم ده من قائمة عامة ومشغّله مجهول ويرى وجهات اتصالك. استخدمه للتجربة والتصفح فقط، ولا تدخل حسابات حساسة أو بنوك أو كلمات مرور مهمة أثناء الاتصال به."),
                    color = hero.textLo,
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        cache.xrayWarningAcknowledged = true
                        pendingXray = null
                        runCatching { server.toProfile() }
                            .onSuccess(onConnectXray)
                            .onFailure {
                                onMessage(
                                    L10n.t("الخادم المجاني ده غير صالح للاتصال. جرّب غيره."),
                                    true
                                )
                            }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = hero.primary,
                        contentColor = hero.onPrimary
                    )
                ) { Text(L10n.t("فاهم، اتصل")) }
            },
            dismissButton = {
                TextButton(onClick = { pendingXray = null }) {
                    Text(L10n.t("إلغاء"))
                }
            }
        )
    }
}

@Composable
private fun FreeTabButton(
    label: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val hero = LocalHeroColors.current
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(15.dp))
            .background(if (active) hero.primary else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            fontSize = 12.sp,
            maxLines = 1,
            softWrap = false,
            color = if (active) hero.onPrimary else hero.textLo,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun FilterChip(label: String, active: Boolean, onClick: () -> Unit) {
    val hero = LocalHeroColors.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (active) hero.primary else hero.surface)
            .border(
                1.dp,
                if (active) hero.primary else hero.line,
                RoundedCornerShape(50)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = if (active) hero.onPrimary else hero.textLo,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal
        )
    }
}

@Composable
private fun PingLabel(measuredPing: Int?, probed: Boolean, fallbackPing: Int?) {
    val hero = LocalHeroColors.current
    val ping = if (probed) measuredPing else measuredPing ?: fallbackPing
    val text = when {
        ping != null -> "$ping ms"
        probed -> L10n.t("صامت")
        else -> "— ms"
    }
    val color = when {
        ping == null -> hero.textLo
        ping < 150 -> hero.connected
        ping < 400 -> hero.gold
        else -> hero.danger
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(50))
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = color,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun FreeOpenVpnCard(
    server: FreeOpenVpnServer,
    measuredPing: Int?,
    probed: Boolean,
    onClick: () -> Unit
) {
    val hero = LocalHeroColors.current
    val silent = probed && measuredPing == null
    HeroCard(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (silent) 0.55f else 1f),
        onClick = onClick
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(flagEmoji(server.countryCode), fontSize = 26.sp)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    server.country,
                    style = MaterialTheme.typography.titleMedium,
                    color = hero.textHi,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "${server.ip}:${server.port}",
                    style = MaterialTheme.typography.bodySmall,
                    color = hero.textLo
                )
            }
            PingLabel(measuredPing, probed, server.pingMs)
        }
        Spacer(Modifier.height(10.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val recommended = server.protocol.equals("tcp", ignoreCase = true) &&
                server.port == 443
            val badgeColor = if (recommended) hero.connected else hero.gold
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(badgeColor.copy(alpha = 0.14f))
                    .border(1.dp, badgeColor.copy(alpha = 0.45f), RoundedCornerShape(50))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(
                    text = "${server.protocol.uppercase()} · ${server.port}" +
                        if (recommended) " · " + L10n.t("موصى به") else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = badgeColor,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                text = when {
                    measuredPing != null -> L10n.t("رد على فحص OpenVPN ✓")
                    probed -> L10n.t("صامت — لا يرد على فحص OpenVPN")
                    else -> L10n.t("غير مختبر")
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (silent) hero.danger else hero.textLo,
                fontWeight = if (silent) FontWeight.Bold else FontWeight.Normal
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            ServerFact(
                L10n.t("السرعة المعلنة"),
                formatMbps(server.speedBps)
            )
            ServerFact(L10n.t("الجلسات"), server.sessions.toString())
            ServerFact(L10n.t("المصدر"), server.source)
        }
    }
}

@Composable
private fun FreeXrayCard(
    server: FreeXrayServer,
    measuredPing: Int?,
    probed: Boolean,
    onClick: () -> Unit
) {
    val hero = LocalHeroColors.current
    HeroCard(modifier = Modifier.fillMaxWidth(), onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(flagEmoji(server.countryCode), fontSize = 26.sp)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    server.countryCode.ifEmpty { L10n.t("غير معروف") },
                    style = MaterialTheme.typography.titleMedium,
                    color = hero.textHi,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "${server.parsed.host}:${server.parsed.port}",
                    style = MaterialTheme.typography.bodySmall,
                    color = hero.textLo
                )
            }
            PingLabel(measuredPing, probed, null)
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            ServerFact(L10n.t("البروتوكول"), server.parsed.protocol.label)
            ServerFact(L10n.t("الشبكة"), server.parsed.network.uppercase())
            if (server.parsed.security != "none") {
                ServerFact(L10n.t("الأمان"), server.parsed.security.uppercase())
            }
            if (server.source.isNotEmpty()) {
                ServerFact(L10n.t("المصدر"), server.source)
            }
        }
    }
}

@Composable
private fun ServerFact(label: String, value: String) {
    val hero = LocalHeroColors.current
    Column {
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            color = hero.textHi,
            fontWeight = FontWeight.Bold
        )
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = hero.textLo
        )
    }
}

private fun formatMbps(bps: Long): String {
    if (bps <= 0) return "—"
    val mbps = bps / 1_000_000.0
    return if (mbps >= 100) {
        String.format(Locale.US, "%.0f Mbps", mbps)
    } else {
        String.format(Locale.US, "%.1f Mbps", mbps)
    }
}

private fun formatUpdateTime(timeMs: Long): String =
    SimpleDateFormat("dd/MM HH:mm", Locale.US).format(Date(timeMs))

/** بطاقة إرشاد لخوادم SSH المجانية دون بيانات دخول مضمّنة. */
@Composable
private fun FreeGuideCard(
    title: String,
    body: String,
    primaryLabel: String,
    onPrimary: () -> Unit,
    secondaryLabel: String? = null,
    onSecondary: () -> Unit = {}
) {
    val hero = LocalHeroColors.current
    HeroCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            color = hero.textHi,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(8.dp))
        Text(
            body,
            style = MaterialTheme.typography.bodyMedium,
            color = hero.textLo
        )
        Spacer(Modifier.height(14.dp))
        Button(
            onClick = onPrimary,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = hero.primary,
                contentColor = hero.onPrimary
            ),
            shape = RoundedCornerShape(14.dp)
        ) { Text(primaryLabel) }
        if (secondaryLabel != null) {
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = onSecondary,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            ) { Text(secondaryLabel, color = hero.textHi) }
        }
    }
}

private fun openExternalUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
