package com.auravpn.app.vpn

import android.content.Context
import com.auravpn.app.data.OpenVpnProfile
import com.auravpn.app.data.OpenVpnProfileStore
import com.auravpn.app.data.SshProfile
import com.auravpn.app.data.SshProfileStore
import com.auravpn.app.data.XrayProfile
import com.auravpn.app.data.XrayProfileStore

/** آخر وضع/بروفايل اختاره المستخدم أو اتصل به، للاتصال التلقائي. */
data class LastConnection(
    val mode: VpnMode,
    /** معرّف بروفايل SSH/Xray/OpenVPN. */
    val profileId: String
)

/**
 * حفظ آخر وضع وبروفايل مختار في SharedPreferences عادية: المعرّفات
 * والوضع ليست أسراراً (البيانات نفسها تبقى مشفرة في مخازنها).
 */
class LastConnectionStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun save(mode: VpnMode, profileId: String) {
        if (profileId.isBlank()) return
        prefs.edit()
            .putString(KEY_MODE, mode.name)
            .putString(KEY_PROFILE_ID, profileId)
            .apply()
    }

    fun load(): LastConnection? {
        val mode = runCatching {
            VpnMode.valueOf(prefs.getString(KEY_MODE, null) ?: return null)
        }.getOrNull() ?: return null
        val profileId = prefs.getString(KEY_PROFILE_ID, null)
            ?.takeIf { it.isNotBlank() } ?: return null
        return LastConnection(mode, profileId)
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    companion object {
        private const val PREFS_NAME = "last_connection"
        private const val KEY_MODE = "mode"
        private const val KEY_PROFILE_ID = "profile_id"
    }
}

/** تحويل [LastConnection] إلى بروفايل/سيرفر فعلي من المخازن المشفرة. */
object LastConnectionResolver {

    fun sshProfile(context: Context, profileId: String): SshProfile? =
        runCatching { SshProfileStore(context).byId(profileId) }.getOrNull()

    fun xrayProfile(context: Context, profileId: String): XrayProfile? =
        runCatching { XrayProfileStore(context).byId(profileId) }.getOrNull()

    fun openVpnProfile(context: Context, profileId: String): OpenVpnProfile? =
        runCatching { OpenVpnProfileStore(context).byId(profileId) }.getOrNull()

}
