package com.gaeul.allin

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.text.TextUtils
import android.view.accessibility.AccessibilityEvent

/**
 * Optional, user-enabled keep-alive binding for aggressive OEM App Freezer ROMs.
 * Reads zero window content and ignores all accessibility events; existence of this bound
 * system service elevates process scheduling exemption without drawing overlays.
 */
class KeepAliveAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        connected = true
        val app = applicationContext
        if (GatewayService.isGatewayEnabled(app)) {
            GatewayService.requestHealthCheck(app, "accessibility")
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Deliberately no-op: never inspect other apps' events or content.
    }

    override fun onInterrupt() {
        // Nothing to interrupt.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        connected = false
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        connected = false
        super.onDestroy()
    }

    companion object {
        @Volatile
        private var connected: Boolean = false

        @JvmStatic
        fun isConnected(): Boolean = connected

        @JvmStatic
        fun isEnabledInSettings(ctx: Context?): Boolean {
            if (ctx == null) return false
            try {
                val enabled = Settings.Secure.getInt(
                    ctx.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0
                )
                if (enabled != 1) return false
                val flat = Settings.Secure.getString(
                    ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                )
                if (flat == null || flat.trim().isEmpty()) return false
                val target = ComponentName(ctx, KeepAliveAccessibilityService::class.java)
                val fullName = target.flattenToString()
                val shortName = target.flattenToShortString()
                val splitter = TextUtils.SimpleStringSplitter(':')
                splitter.setString(flat)
                while (splitter.hasNext()) {
                    val entry = splitter.next()
                    if (fullName.equals(entry, ignoreCase = true) || shortName.equals(entry, ignoreCase = true)) {
                        return true
                    }
                }
            } catch (ignored: Throwable) { }
            return false
        }
    }
}