package com.gaeul.allin

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Quick Settings tile (API 24+): lets users wake, repair, or toggle the gateway directly
 * from the shade using user-interaction FGS exemption without opening a floating window.
 */
class GatewayTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTileState()
    }

    override fun onClick() {
        super.onClick()
        val app = applicationContext
        val enabled = GatewayService.isGatewayEnabled(app)
        val running = GatewayService.isRunning()
        if (enabled && !running) {
            // Enabled but frozen/stopped: tap repairs and restarts it under tile interaction exemption.
            GatewayService.clearStartErrors()
            GatewayService.markStartRequested()
            GatewayService.requestHealthCheck(app, "manual")
        } else {
            val next = !enabled
            val sp = app.getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            sp.edit().putBoolean(PREF_GATEWAY_ENABLED, next).apply()
            if (next) {
                GatewayService.clearStartErrors()
                GatewayService.markStartRequested()
                val serviceIntent = Intent(app, GatewayService::class.java)
                serviceIntent.putExtra(GatewayService.EXTRA_MANUAL_START, true)
                try {
                    if (Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent)
                    else startService(serviceIntent)
                } catch (failure: Throwable) {
                    GatewayService.recordStartFailure(failure)
                    KeepAliveScheduler.recordStartRestricted(app)
                }
                KeepAliveScheduler.schedule(app)
            } else {
                KeepAliveScheduler.cancel(app)
                try {
                    stopService(Intent(app, GatewayService::class.java))
                } catch (ignored: Throwable) { }
            }
        }
        updateTileState()
    }

    private fun updateTileState() {
        val tile = qsTile ?: return
        val app = applicationContext
        val enabled = GatewayService.isGatewayEnabled(app)
        val running = GatewayService.isRunning()
        val port = GatewayPort.current(app)
        tile.label = getString(R.string.tile_gateway_label)
        try {
            tile.icon = Icon.createWithResource(this, R.drawable.ic_tile_gateway)
        } catch (ignored: Throwable) { }
        if (!enabled) {
            tile.state = Tile.STATE_INACTIVE
            if (Build.VERSION.SDK_INT >= 29) tile.subtitle = "已关闭"
        } else if (running) {
            tile.state = Tile.STATE_ACTIVE
            if (Build.VERSION.SDK_INT >= 29) tile.subtitle = ":$port 运行中"
        } else {
            tile.state = Tile.STATE_ACTIVE
            if (Build.VERSION.SDK_INT >= 29) tile.subtitle = ":$port 待恢复"
        }
        tile.updateTile()
    }

    companion object {
        private const val PREFS_NAME = "magpie_prefs"
        private const val PREF_GATEWAY_ENABLED = "gateway_enabled"

        @JvmStatic
        fun sync(ctx: Context?) {
            if (ctx == null || Build.VERSION.SDK_INT < 24) return
            try {
                TileService.requestListeningState(
                    ctx.applicationContext,
                    android.content.ComponentName(ctx, GatewayTileService::class.java)
                )
            } catch (ignored: Throwable) { }
        }
    }
}