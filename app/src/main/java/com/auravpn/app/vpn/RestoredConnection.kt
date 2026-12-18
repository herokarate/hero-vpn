package com.auravpn.app.vpn

import com.auravpn.app.data.DesiredMode
import kotlinx.coroutines.CancellationException

/**
 * منطق نقي (1.14.1) لاستعادة الوضع/البروفايل عند إنشاء واجهة جديدة
 * بينما نفق قائم، ولحالة زر الاتصال في بطاقة كل بروفايل، ولحماية
 * مسارات الاتصال من أي Throwable (بما فيه Error من مكتبة أصلية)
 * دون قتل العملية. قابل للاختبار دون أندرويد.
 */

/** نفق نشط فعلياً الآن (مرحلته ليست IDLE/ERROR) وبروفايله إن عُرف. */
data class ActiveTunnel(val mode: VpnMode, val profileId: String?)

object RestoredModeLogic {

    /** تحويل وضع الاتصال المطلوب المحفوظ إلى وضع الواجهة. */
    fun desiredToVpnMode(desiredMode: String?): VpnMode? = when (desiredMode) {
        DesiredMode.SSH -> VpnMode.SSH_TLS
        DesiredMode.XRAY -> VpnMode.XRAY
        DesiredMode.OPENVPN -> VpnMode.OPENVPN
        DesiredMode.DNS -> VpnMode.DNS_ONLY
        else -> null
    }

    /**
     * الوضع الذي يجب أن تعرضه واجهة جديدة: النفق النشط فعلياً أولاً،
     * ثم الاتصال المطلوب المحفوظ، ثم آخر اختيار، وإلا TLS/SSH.
     */
    fun chooseMode(
        activeMode: VpnMode?,
        desiredMode: String?,
        lastMode: VpnMode?
    ): VpnMode =
        activeMode ?: desiredToVpnMode(desiredMode) ?: lastMode ?: VpnMode.SSH_TLS

    /**
     * معرّف البروفايل المستعاد لوضع معين: بروفايل النفق النشط إن كان
     * هذا وضعه، وإلا المطلوب المحفوظ إن كان هذا وضعه، وإلا آخر
     * اختيار إن كان هذا وضعه، وإلا null (تختار الواجهة الأول).
     */
    fun profileIdFor(
        mode: VpnMode,
        active: ActiveTunnel?,
        desiredMode: String?,
        desiredProfileId: String?,
        last: LastConnection?
    ): String? {
        if (active != null && active.mode == mode &&
            !active.profileId.isNullOrBlank()
        ) {
            return active.profileId
        }
        if (desiredToVpnMode(desiredMode) == mode &&
            !desiredProfileId.isNullOrBlank()
        ) {
            return desiredProfileId
        }
        if (last != null && last.mode == mode && last.profileId.isNotBlank()) {
            return last.profileId
        }
        return null
    }

    /** الاختيار الابتدائي لقائمة: المستعاد إن وُجد فيها، وإلا الأول. */
    fun <T> pickInitial(items: List<T>, restoredId: String?, idOf: (T) -> String): T? =
        items.firstOrNull { idOf(it) == restoredId } ?: items.firstOrNull()
}

/** حالة زر الاتصال في بطاقة بروفايل بعينه. */
enum class ProfileConnectState { DISCONNECTED, CONNECTING, CONNECTED }

object ProfileConnectLogic {

    /**
     * حالة بروفايل واحد بناءً على النفق النشط فعلياً لا المختار:
     * بروفايل آخر نشط = هذا غير متصل (والضغط يبدّل إليه)، ونفس
     * البروفايل بمرحلة خطأ/خمول = غير متصل (والضغط يعيد المحاولة).
     */
    fun state(
        activeProfileId: String?,
        profileId: String,
        connected: Boolean,
        connecting: Boolean
    ): ProfileConnectState {
        if (activeProfileId.isNullOrBlank() || activeProfileId != profileId) {
            return ProfileConnectState.DISCONNECTED
        }
        return when {
            connected -> ProfileConnectState.CONNECTED
            connecting -> ProfileConnectState.CONNECTING
            else -> ProfileConnectState.DISCONNECTED
        }
    }
}

/**
 * حماية مسارات الاتصال: أي Throwable (Exception أو Error مثل
 * UnsatisfiedLinkError من مكتبة أصلية، أو
 * ForegroundServiceStartNotAllowedException عند بدء الخدمة) يتحول
 * لمعالجة خطأ واضحة بدل قتل العملية. إلغاء الكوروتين وحده يُعاد
 * رميه كما هو حتى لا نكسر الإلغاء المنظم.
 */
object ConnectGuard {

    fun <T> guard(onError: (Throwable) -> Unit, block: () -> T): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            onError(e)
            null
        }

    suspend fun <T> guardSuspend(
        onError: (Throwable) -> Unit,
        block: suspend () -> T
    ): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            onError(e)
            null
        }
}
