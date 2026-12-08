package com.gaeul.allin

import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Dual-lane bounded executor for WebView NativeBridge async requests.
 *
 * Separates fast loopback control/ledger endpoints from slow outbound vendor endpoints so
 * network-bound calls (billing, model sync, endpoint probes, check-in, growth tasks) cannot
 * starve local dashboard endpoints like /api/status, /api/usage 系列, or /api/guard.
 * Both lanes use corePoolSize > 0 with allowCoreThreadTimeOut(true) and bounded queues so bursts
 * queue safely without degenerating to a single worker or blocking the WebView JavaBridge thread.
 */
internal class BridgeRequestExecutor {

    private val fastExecutor: ThreadPoolExecutor
    private val slowExecutor: ThreadPoolExecutor

    constructor() : this(FAST_CORE, FAST_MAX, FAST_QUEUE, SLOW_CORE, SLOW_MAX, SLOW_QUEUE)

    constructor(
        fastCore: Int, fastMax: Int, fastQueue: Int,
        slowCore: Int, slowMax: Int, slowQueue: Int
    ) {
        fastExecutor = createPool(fastCore, fastMax, fastQueue, "AllIn-BridgeFast")
        slowExecutor = createPool(slowCore, slowMax, slowQueue, "AllIn-BridgeSlow")
    }

    fun execute(pathAndQuery: String?, task: Runnable) {
        (if (isSlowPath(pathAndQuery)) slowExecutor else fastExecutor).execute(task)
    }

    fun shutdownNow() {
        fastExecutor.shutdownNow()
        slowExecutor.shutdownNow()
    }

    companion object {
        @JvmField val FAST_CORE = 12
        @JvmField val FAST_MAX = 16
        @JvmField val FAST_QUEUE = 64
        @JvmField val SLOW_CORE = 8
        @JvmField val SLOW_MAX = 12
        @JvmField val SLOW_QUEUE = 32

        private fun createPool(core: Int, max: Int, queueCapacity: Int, threadName: String): ThreadPoolExecutor {
            val safeCore = maxOf(1, core)
            val safeMax = maxOf(safeCore, max)
            val safeQueue = maxOf(1, queueCapacity)
            val exec = ThreadPoolExecutor(
                safeCore, safeMax, 30L, TimeUnit.SECONDS,
                ArrayBlockingQueue<Runnable>(safeQueue),
                { r ->
                    val t = Thread(r, threadName)
                    t.isDaemon = true
                    t
                },
                ThreadPoolExecutor.AbortPolicy()
            )
            exec.allowCoreThreadTimeOut(true)
            return exec
        }

        @JvmStatic
        fun isSlowPath(pathAndQuery: String?): Boolean {
            if (pathAndQuery == null || pathAndQuery.isEmpty()) return false
            val q = pathAndQuery.indexOf('?')
            val path = (if (q >= 0) pathAndQuery.substring(0, q) else pathAndQuery).lowercase(Locale.ROOT)
            if (path.startsWith("/api/providers/billing")) return true
            if (path.startsWith("/api/auth/")) return true
            if (path.startsWith("/api/checkin/")) return true
            if (path.startsWith("/api/workbuddy-tasks")) return true
            if (path.contains("endpoint-probe") || path.contains("/probe")) return true
            if (path.contains("sync-models") || path.startsWith("/api/codex/usage")) return true
            return false
        }
    }
}