package com.auravpn.app.vpn

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Build
import com.auravpn.app.MainActivity
import com.auravpn.app.R
import com.auravpn.app.ui.L10n
import java.security.MessageDigest

/**
 * اختصارات شاشة رئيسية مثبتة لكل بروفايل: ضغطة تفتح التطبيق
 * وتتصل بالبروفايل المحدد مباشرة (مع طلب إذن VPN إن غاب).
 * الاختصار يحمل الوضع ومعرّف البروفايل فقط — لا أي سر.
 * يتطلب Android 8+ ودعماً من المشغّل (launcher).
 */
object ProfileShortcuts {

    enum class Result { REQUESTED, UNSUPPORTED_ANDROID, UNSUPPORTED_LAUNCHER, FAILED }

    /** معرّف اختصار ثابت ومشتق من الوضع والمعرّف دون كشفهما. */
    fun shortcutId(ref: ProfileRef): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(ref.key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(24)
        return "hero-profile-$digest"
    }

    fun requestPin(context: Context, ref: ProfileRef): Result {
        if (Build.VERSION.SDK_INT < 26) return Result.UNSUPPORTED_ANDROID
        val app = context.applicationContext
        val manager = app.getSystemService(ShortcutManager::class.java)
            ?: return Result.FAILED
        if (!manager.isRequestPinShortcutSupported) {
            return Result.UNSUPPORTED_LAUNCHER
        }
        val intent = Intent(app, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(TunnelControl.EXTRA_ACTION, TunnelControl.ACTION_CONNECT_PROFILE)
            putExtra(TunnelControl.EXTRA_MODE, ref.mode.name)
            putExtra(TunnelControl.EXTRA_PROFILE_ID, ref.id)
            putExtra(TunnelControl.EXTRA_SOURCE, "shortcut")
            putExtra(TunnelControl.EXTRA_TOKEN, TunnelControl.internalToken(app))
        }
        val label = ref.name.trim().ifBlank { ref.kindLabel }.take(30)
        val info = ShortcutInfo.Builder(app, shortcutId(ref))
            .setShortLabel(label)
            .setLongLabel(L10n.t("اتصال بـ «${ref.name.trim().ifBlank { ref.kindLabel }}»"))
            .setIcon(Icon.createWithResource(app, R.mipmap.ic_launcher))
            .setIntent(intent)
            .build()
        return runCatching {
            if (manager.requestPinShortcut(info, null)) Result.REQUESTED
            else Result.FAILED
        }.getOrDefault(Result.FAILED)
    }

    /**
     * تعطيل اختصارات مثبتة تشير لوضع أُزيل (WireGuard في 1.15.0):
     * تُفحص Intentات الاختصارات المثبتة نفسها لأن معرّف البروفايل
     * القديم لم يعد معروفاً بعد مسح الـ config.
     */
    fun disablePinnedForMode(context: Context, modeName: String) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.applicationContext
            .getSystemService(ShortcutManager::class.java) ?: return
        runCatching {
            val ids = manager.pinnedShortcuts.filter { info ->
                info.intent?.getStringExtra(TunnelControl.EXTRA_MODE) == modeName
            }.map { it.id }
            if (ids.isNotEmpty()) {
                manager.disableShortcuts(
                    ids, L10n.t("حُذف هذا البروفايل من Hero VPN")
                )
            }
        }
    }

    /** تعطيل اختصار بروفايل محذوف حتى لا يتصل بلا بروفايل. */
    fun disable(context: Context, ref: ProfileRef) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.applicationContext
            .getSystemService(ShortcutManager::class.java) ?: return
        runCatching {
            manager.disableShortcuts(
                listOf(shortcutId(ref)),
                L10n.t("حُذف هذا البروفايل من Hero VPN")
            )
        }
    }
}
