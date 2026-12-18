package com.auravpn.app.vpn

import com.auravpn.app.ui.L10n

import android.app.PendingIntent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * بلاطة إعدادات سريعة (Quick Settings): حالة النفق وتشغيل/فصل بلمسة.
 *
 * التشغيل/الفصل عبر TunnelControl (آلية BootReceiver القائمة: آخر
 * بروفايل). عند حاجة إذن VPN أو غياب بروفايل أو وجود VPN لتطبيق آخر
 * تُفتح الواجهة بـ Intent يحمل إجراء toggle موثقاً في TunnelControl،
 * لأن إذن VPN لا يُطلب إلا من واجهة. الحالة تُحدَّث عند ظهور البلاطة
 * (onStartListening) وبعد كل لمسة، ويطلبها TunnelControl.refreshSurfaces
 * عند تغيّر الحالة أثناء حياة العملية.
 */
class HeroTileService : TileService() {

    override fun onTileAdded() {
        super.onTileAdded()
        updateTile()
    }

    override fun onStartListening() {
        super.onStartListening()
        // إيقاظ مراقب قواعد الشبكة إن قتل النظام العملية
        NetworkRulesMonitor.start(this)
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        val action = {
            TunnelControl.toggle(this, source = "tile") { openApp() }
            updateTile()
        }
        if (isLocked) unlockAndRun(action) else action()
    }

    private fun openApp() {
        val intent = TunnelControl.openAppIntent(
            this, TunnelControl.ACTION_TOGGLE, source = "tile"
        )
        if (Build.VERSION.SDK_INT >= 34) {
            val pending = PendingIntent.getActivity(
                this, 72, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pending)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun updateTile() {
        val tile = qsTile ?: return
        val state = TunnelControl.state(this)
        tile.label = "Hero VPN"
        tile.state = when (state) {
            TunnelUiState.CONNECTED, TunnelUiState.CONNECTING -> Tile.STATE_ACTIVE
            TunnelUiState.OFF -> Tile.STATE_INACTIVE
            TunnelUiState.UNKNOWN_VPN -> Tile.STATE_UNAVAILABLE
        }
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = when (state) {
                TunnelUiState.CONNECTED -> L10n.t("متصل — اضغط للفصل")
                TunnelUiState.CONNECTING -> L10n.t("جاري الاتصال…")
                TunnelUiState.OFF ->
                    if (TunnelControl.hasLastProfile(this)) {
                        L10n.t("غير متصل — اضغط للاتصال")
                    } else {
                        L10n.t("افتح التطبيق لاختيار بروفايل")
                    }
                TunnelUiState.UNKNOWN_VPN -> L10n.t("VPN آخر نشط")
            }
        }
        tile.contentDescription = "Hero VPN: " + when (state) {
            TunnelUiState.CONNECTED -> L10n.t("متصل")
            TunnelUiState.CONNECTING -> L10n.t("جاري الاتصال")
            TunnelUiState.OFF -> L10n.t("غير متصل")
            TunnelUiState.UNKNOWN_VPN -> L10n.t("VPN آخر نشط")
        }
        tile.updateTile()
    }
}
