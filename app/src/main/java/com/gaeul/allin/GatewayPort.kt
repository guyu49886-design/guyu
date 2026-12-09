package com.gaeul.allin

import android.content.Context
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket

/**
 * Single source of truth for the local gateway listen port.
 *
 * Persisted in device-local SharedPreferences (decoupled from config.json backups so importing
 * another device's backup never silently disconnects local clients). Default is always 3425;
 * users only change it explicitly (for example when coexisting with another app on 3425).
 */
internal object GatewayPort {
    const val DEFAULT_PORT: Int = 3425
    const val MIN_PORT: Int = 1024
    const val MAX_PORT: Int = 65535
    private const val PREFS_NAME = "magpie_prefs"
    private const val PREF_KEY = "gateway_port"
    private const val PROBE_TIMEOUT_MS = 220

    @Volatile
    private var activePort: Int = DEFAULT_PORT

    @JvmStatic
    fun isValid(port: Int): Boolean = port in MIN_PORT..MAX_PORT

    @JvmStatic
    fun parseOrDefault(value: Int): Int = if (isValid(value)) value else DEFAULT_PORT

    /** Current in-process active port (defaults to 3425 before Context init). */
    @JvmStatic
    fun current(): Int = activePort

    /** Loads persisted port from SharedPreferences (if Context available) and synchronizes activePort. */
    @JvmStatic
    @Synchronized
    fun current(context: Context?): Int {
        if (context == null) return activePort
        return try {
            val sp = context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val saved = parseOrDefault(sp.getInt(PREF_KEY, DEFAULT_PORT))
            activePort = saved
            saved
        } catch (ignored: Throwable) {
            activePort
        }
    }

    @JvmStatic
    fun init(context: Context?): Int = current(context)

    /** Synchronously persists a validated port to SharedPreferences and updates in-process activePort. */
    @JvmStatic
    @Synchronized
    fun save(context: Context?, port: Int): Int {
        if (!isValid(port)) {
            throw IllegalArgumentException("端口必须在 $MIN_PORT–$MAX_PORT 之间")
        }
        if (context != null) {
            val sp = context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (!sp.edit().putInt(PREF_KEY, port).commit()) {
                throw IllegalStateException("无法持久化端口设置")
            }
        }
        activePort = port
        return port
    }

    @JvmStatic
    fun resetToDefault(context: Context?): Int = save(context, DEFAULT_PORT)

    /** Test seam for pure-JVM offline tests without Android Context. */
    @JvmStatic
    fun setForTests(port: Int) {
        activePort = parseOrDefault(port)
    }

    /**
     * Checks whether a candidate TCP port is genuinely free on both 127.0.0.1 and 0.0.0.0.
     *
     * The loopback connect check catches Android/Linux SO_REUSEADDR hijacking where another
     * process bound 127.0.0.1:port while a wildcard bind on 0.0.0.0:port might otherwise appear
     * to succeed.
     */
    @JvmStatic
    fun isPortAvailable(port: Int): Boolean {
        if (!isValid(port)) return false
        // 1) If anything already accepts TCP on 127.0.0.1:port, the port is occupied.
        try {
            Socket(Proxy.NO_PROXY).use { probe ->
                probe.connect(InetSocketAddress("127.0.0.1", port), PROBE_TIMEOUT_MS)
                return false
            }
        } catch (unavailable: IOException) {
            // Anything accepting on loopback has already been ruled out.
        }
        // Match NanoHTTPD so recently closed connections do not block a switch back.
        return try {
            ServerSocket().use { ss ->
                ss.reuseAddress = true
                ss.bind(InetSocketAddress("0.0.0.0", port))
                true
            }
        } catch (occupied: IOException) {
            false
        }
    }

    /** Finds the first genuinely available port starting from preferredStart (scanning up to 32 ports). */
    @JvmStatic
    fun suggestAvailablePort(preferredStart: Int): Int {
        val start = if (isValid(preferredStart)) preferredStart else DEFAULT_PORT + 1
        for (i in 0 until 32) {
            var candidate = start + i
            if (candidate > MAX_PORT) candidate = MIN_PORT + (candidate - MAX_PORT - 1)
            if (isPortAvailable(candidate)) return candidate
        }
        return start
    }
}