package com.gaeul.allin

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** An alarm requests a check; it does not guarantee that the OS delivers it. */
class KeepAliveReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null || ACTION_TICK != intent.action) return
        val app = context.applicationContext ?: context
        val alarm = intent.getBooleanExtra(EXTRA_ALARM, false)
        val repair = intent.getBooleanExtra(EXTRA_REPAIR, false)
        val pending = goAsync()
        try {
            Thread({
                try {
                    if (!GatewayService.isGatewayEnabled(app)) {
                        KeepAliveScheduler.cancel(app)
                        return@Thread
                    }
                    if (alarm) KeepAliveScheduler.rearmAfterDelivery(app)
                    if (repair) GatewayService.forceRecover(app)
                    else GatewayService.requestHealthCheck(app, if (alarm) "alarm" else "manual")
                } catch (t: Throwable) {
                    Log.w("Magpie", "Keepalive dispatch: " + t.javaClass.simpleName)
                } finally {
                    pending.finish()
                }
            }, "keepalive-dispatch").start()
        } catch (t: Throwable) {
            Log.w("Magpie", "Keepalive dispatch start: " + t.javaClass.simpleName)
            pending.finish()
        }
    }

    companion object {
        @JvmField
        val ACTION_TICK: String = "com.gaeul.allin.KEEPALIVE_TICK"

        @JvmField
        val EXTRA_ALARM: String = "scheduledAlarm"

        @JvmField
        val EXTRA_REPAIR: String = "manualRepair"
    }
}