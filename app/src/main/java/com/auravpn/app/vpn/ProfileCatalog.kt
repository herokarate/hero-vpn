package com.auravpn.app.vpn

import android.content.Context
import com.auravpn.app.data.DesiredConnectionStore
import com.auravpn.app.data.DesiredMode
import com.auravpn.app.data.OpenVpnProfileStore
import com.auravpn.app.data.ProfileMetaStore
import com.auravpn.app.data.ScheduleStore
import com.auravpn.app.data.SmartCandidate
import com.auravpn.app.data.SmartConnect
import com.auravpn.app.data.SmartKind
import com.auravpn.app.data.SmartProbe
import com.auravpn.app.data.SmartProbeResult
import com.auravpn.app.data.SshProfileStore
import com.auravpn.app.data.SubscriptionStore
import com.auravpn.app.data.UsageMode
import com.auravpn.app.data.UsageStatsStore
import com.auravpn.app.data.XrayProfileStore
import com.auravpn.app.data.XrayProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** مرجع بروفايل موحد عبر الأوضاع: وضع ومعرّف واسم ومرشح فحص. */
data class ProfileRef(
    val mode: VpnMode,
    val id: String,
    val name: String,
    val candidate: SmartCandidate
) {
    /** مفتاح البيانات الوصفية/الانتهاء: "MODE:id". */
    val key: String get() = ProfileMetaStore.key(mode.name, id)

    val kindLabel: String get() = candidate.kind.label
}

/**
 * كتالوج بروفايلات المستخدم عبر كل الأوضاع (لا سيرفرات تجريبية)،
 * وفحص صحتها دفعة واحدة، وحذف الميت منها مع تنظيف ما يرتبط بها.
 * العناوين والمنافذ داخل المرشح لغرض القياس فقط ولا تظهر في الواجهة.
 */
object ProfileCatalog {

    fun load(context: Context): List<ProfileRef> {
        val app = context.applicationContext
        val refs = mutableListOf<ProfileRef>()
        runCatching { SshProfileStore(app).loadAll() }
            .getOrDefault(emptyList())
            .forEach { profile ->
                val port = if (profile.tlsEnabled) profile.tlsPort else profile.sshPort
                refs += ProfileRef(
                    mode = VpnMode.SSH_TLS,
                    id = profile.id,
                    name = profile.name,
                    candidate = SmartCandidate(
                        id = profile.id,
                        name = profile.name,
                        kind = SmartKind.SSH_TLS,
                        host = profile.host,
                        port = port,
                        probeable = profile.host.isNotBlank() && port in 1..65535
                    )
                )
            }
        runCatching { XrayProfileStore(app).loadAll() }
            .getOrDefault(emptyList())
            .forEach { profile ->
                val link = runCatching { profile.parsed() }.getOrNull()
                val udpOnly = link?.protocol == XrayProtocol.HYSTERIA2 ||
                    link?.protocol == XrayProtocol.TUIC ||
                    (link?.protocol == XrayProtocol.SHADOWSOCKS &&
                        link.network.equals("udp", ignoreCase = true))
                refs += ProfileRef(
                    mode = VpnMode.XRAY,
                    id = profile.id,
                    name = profile.name,
                    candidate = SmartCandidate(
                        id = profile.id,
                        name = profile.name,
                        kind = SmartKind.XRAY,
                        host = link?.host ?: "",
                        port = link?.port ?: 0,
                        probeable = !udpOnly &&
                            !link?.host.isNullOrBlank() &&
                            (link?.port ?: 0) in 1..65535
                    )
                )
            }
        runCatching { OpenVpnProfileStore(app).loadAll() }
            .getOrDefault(emptyList())
            .forEach { profile ->
                val info = runCatching { profile.parsed() }.getOrNull()
                refs += ProfileRef(
                    mode = VpnMode.OPENVPN,
                    id = profile.id,
                    name = profile.name,
                    candidate = SmartCandidate(
                        id = profile.id,
                        name = profile.name,
                        kind = SmartKind.OPENVPN,
                        host = info?.remoteHost ?: "",
                        port = info?.remotePort ?: 0,
                        probeable = info?.protocol == "tcp" &&
                            info.remoteHost.isNotBlank() &&
                            info.remotePort in 1..65535
                    )
                )
            }
        return refs.distinctBy { it.key }
    }

    fun find(context: Context, mode: VpnMode, profileId: String): ProfileRef? =
        load(context).firstOrNull { it.mode == mode && it.id == profileId }

    /**
     * فحص كل البروفايلات: قياس TCP خفيف للقابل للقياس بتوازٍ محدود،
     * ونتائج مرتبة من الأفضل. بروفايلات UDP/QUIC تظهر «غير معروفة»
     * بصدق بدل ادعاء موتها أو حياتها. المستدعي مسؤول عن تحذير
     * المستخدم وفصل أي نفق قائم أولاً حتى يكون القياس على الشبكة
     * الحقيقية لا داخل النفق.
     */
    suspend fun probeAll(
        refs: List<ProfileRef>,
        onProgress: (List<SmartProbeResult>) -> Unit = {}
    ): List<SmartProbeResult> = coroutineScope {
        val semaphore = Semaphore(MAX_PARALLEL)
        val collected = mutableListOf<SmartProbeResult>()
        refs.map { ref ->
            async(Dispatchers.IO) {
                val latencyMs = if (!ref.candidate.probeable) {
                    null
                } else {
                    semaphore.withPermit {
                        SmartProbe.tcpLatencyBlocking(
                            ref.candidate.host, ref.candidate.port
                        )
                    }
                }
                val result = SmartProbeResult(ref.candidate, latencyMs)
                synchronized(collected) {
                    collected += result
                    onProgress(SmartConnect.rank(collected.toList()))
                }
                result
            }
        }.awaitAll()
        SmartConnect.rank(collected.toList())
    }

    /**
     * حذف بروفايلات محددة مع تنظيف ارتباطاتها: وسم الاشتراك،
     * البيانات الوصفية والانتهاء، إحصاءات الاستهلاك، قواعد الجدولة،
     * والاختصار المثبت إن وُجد. يُرجع عدد المحذوف فعلاً.
     */
    /** تنظيف ارتباطات بروفايل حُذف من قسمه مباشرة (لا عبر الكتالوج). */
    fun onProfileDeleted(context: Context, mode: VpnMode, id: String) {
        val app = context.applicationContext
        cleanupDeleted(app, ProfileRef(mode, id, "", SmartCandidate(id, "", SmartKind.SSH_TLS, "", 0, false)))
        ConnectionSchedule.reschedule(app)
    }

    private fun cleanupDeleted(app: Context, ref: ProfileRef) {
        val desiredMode = when (ref.mode) {
            VpnMode.SSH_TLS -> DesiredMode.SSH
            VpnMode.XRAY -> DesiredMode.XRAY
            VpnMode.OPENVPN -> DesiredMode.OPENVPN
            VpnMode.DNS_ONLY -> DesiredMode.DNS
        }
        val desired = DesiredConnectionStore(app).load()
        val activeId = when (ref.mode) {
            VpnMode.SSH_TLS -> com.auravpn.app.ssh.SshTunnelState.profileId
            VpnMode.XRAY -> com.auravpn.app.xray.XrayTunnelState.profileId
            VpnMode.OPENVPN -> com.auravpn.app.openvpn.OpenVpnTunnelState.profileId
            VpnMode.DNS_ONLY -> null
        }
        if (activeId == ref.id ||
            (desired?.mode == desiredMode && desired.profileId == ref.id)
        ) {
            TunnelControl.disconnect(app)
        }
        val last = LastConnectionStore(app).load()
        if (last?.mode == ref.mode && last.profileId == ref.id) {
            LastConnectionStore(app).clear()
        }
        ProfileMetaStore(app).clearProfile(ref.key)
        UsageStatsStore(app).clearProfile(
            ref.id,
            when (ref.mode) {
                VpnMode.SSH_TLS -> UsageMode.SSH_TLS
                VpnMode.XRAY -> UsageMode.XRAY
                VpnMode.OPENVPN -> UsageMode.OPENVPN
                VpnMode.DNS_ONLY -> null
            }
        )
        ScheduleStore(app).deleteForProfile(ref.mode.name, ref.id)
        ProfileShortcuts.disable(app, ref)
    }

    fun delete(context: Context, refs: List<ProfileRef>): Int {
        val app = context.applicationContext
        var deleted = 0
        for (ref in refs.distinctBy { it.key }) {
            val existed = when (ref.mode) {
                VpnMode.SSH_TLS -> {
                    val store = SshProfileStore(app)
                    val had = store.byId(ref.id) != null
                    if (had) store.delete(ref.id)
                    had
                }
                VpnMode.XRAY -> {
                    val store = XrayProfileStore(app)
                    val had = store.byId(ref.id) != null
                    if (had) {
                        store.delete(ref.id)
                        // إزالة المعرّف من وسم أي اشتراك حتى لا يبقى معلقاً
                        val subscriptions = SubscriptionStore(app)
                        subscriptions.loadAll()
                            .filter { ref.id in it.profileIds }
                            .forEach { subscription ->
                                subscriptions.upsert(
                                    subscription.copy(
                                        profileIds = subscription.profileIds - ref.id
                                    )
                                )
                            }
                    }
                    had
                }
                VpnMode.OPENVPN -> {
                    val store = OpenVpnProfileStore(app)
                    val had = store.byId(ref.id) != null
                    if (had) store.delete(ref.id)
                    had
                }
                VpnMode.DNS_ONLY -> false
            }
            if (!existed) continue
            deleted++
            cleanupDeleted(app, ref)
        }
        if (deleted > 0) ConnectionSchedule.reschedule(app)
        return deleted
    }

    private const val MAX_PARALLEL = 6
}
