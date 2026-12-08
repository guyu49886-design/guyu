package com.gaeul.allin

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.UserManager

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        val action = intent.action
        if (Intent.ACTION_BOOT_COMPLETED != action &&
            "android.intent.action.MY_PACKAGE_REPLACED" != action &&
            "android.intent.action.QUICKBOOT_POWERON" != action &&
            "com.htc.intent.action.QUICKBOOT_POWERON" != action
        ) return

        if (Build.VERSION.SDK_INT >= 24) {
            try {
                val um = context.getSystemService(Context.USER_SERVICE) as? UserManager ?: return
                if (!um.isUserUnlocked) return
            } catch (t: Throwable) {
                return
            }
        }

        AppUpdateManager.schedule(context)
        if (!GatewayService.isGatewayEnabled(context)) {
            KeepAliveScheduler.cancel(context)
            return
        }
        KeepAliveScheduler.schedule(context)
        GatewayService.requestHealthCheck(context, "boot")
    }
}