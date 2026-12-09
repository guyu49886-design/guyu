package com.gaeul.allin

import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.util.ArrayList
import java.util.HashMap
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.function.BooleanSupplier

/** Metadata-only refreshes. No work queue, no claims, no blocking work on the listing thread. */
class ZCodeCatalogRefresh @JvmOverloads constructor(
    private val clock: Clock = Clock { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
    private val retryMillis: Long = 30_000L,
    private val budgetMillis: Long = 30_000L
) : AutoCloseable {

    fun interface Clock {
        fun now(): Long
    }

    private val workers: ThreadPoolExecutor = ThreadPoolExecutor(
        0, 2, 10L, TimeUnit.SECONDS, SynchronousQueue(),
        threads("allin-catalog-refresh"), ThreadPoolExecutor.AbortPolicy()
    )

    private val deadlines = ScheduledThreadPoolExecutor(1, threads("allin-catalog-deadline"))

    private val active = HashMap<String, Lookup>()

    // Fingerprints only. Raw credentials exist only in the at-most-two running jobs.
    private val retryAt = LinkedHashMap<String, Long>(16, 0.75f, true)

    private var closed = false

    init {
        deadlines.removeOnCancelPolicy = true
        deadlines.setKeepAliveTime(10L, TimeUnit.SECONDS)
        deadlines.allowCoreThreadTimeOut(true)
    }

    /** Scoped only to metadata jobs; ordinary login, claim and inference HTTP is unchanged. */
    class Lookup internal constructor(millis: Long) {
        private val deadline: Long = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis)
        private var connection: HttpURLConnection? = null
        private var worker: Thread? = null
        private var cancelled = false

        @Synchronized
        @Throws(InterruptedIOException::class)
        fun start() {
            check()
            worker = Thread.currentThread()
        }

        @Synchronized
        @Throws(InterruptedIOException::class)
        fun check() {
            if (cancelled || Thread.currentThread().isInterrupted || System.nanoTime() >= deadline) {
                throw InterruptedIOException("catalog lookup cancelled or timed out")
            }
        }

        @Synchronized
        @Throws(InterruptedIOException::class)
        fun timeout(limit: Int): Int {
            check()
            val remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()) + 1
            return Math.max(1, Math.min(limit.toLong(), remaining)).toInt()
        }

        @Synchronized
        @Throws(InterruptedIOException::class)
        fun attach(value: HttpURLConnection) {
            check()
            connection = value
        }

        @Synchronized
        fun detach(value: HttpURLConnection) {
            if (connection === value) connection = null
        }

        fun cancel() {
            val value: HttpURLConnection?
            val thread: Thread?
            synchronized(this) {
                if (cancelled) return
                cancelled = true
                value = connection
                connection = null
                thread = worker
                worker = null
            }
            if (thread != null && thread !== Thread.currentThread()) thread.interrupt()
            if (value != null) {
                try {
                    value.disconnect()
                } catch (ignored: RuntimeException) {
                }
            }
        }
    }

    fun request(jwt: String?, device: String?, network: NetworkPolicy.Snapshot?, current: BooleanSupplier?): Boolean {
        if (jwt == null || jwt.trim().isEmpty() || device == null || network == null || current == null) return false
        val key = fingerprint(jwt, device, network)
        val lookup: Lookup
        synchronized(this) {
            val next = retryAt[key]
            if (closed || active.containsKey(key) || active.size >= 2 || (next != null && clock.now() < next)) {
                return false
            }
            lookup = Lookup(budgetMillis)
            active[key] = lookup
            retryAt[key] = clock.now() + retryMillis
            trimRetries()
        }
        try {
            workers.execute {
                var timeout: ScheduledFuture<*>? = null
                try {
                    lookup.start()
                    CURRENT.set(lookup)
                    timeout = deadlines.schedule({ lookup.cancel() }, budgetMillis, TimeUnit.MILLISECONDS)
                    if (!current.asBoolean) return@execute
                    lookup.check()
                    NetworkPolicy.use(network).use {
                        // Normal summary semantics preserve shared single-flight, rate limits and
                        // cache validity. Never force refresh and never call a claim entry point.
                        ZCodeGiftControl.summary(jwt, device)
                    }
                } catch (stopped: InterruptedIOException) {
                    // Metadata remains unconfirmed. Do not invent zero balance or widen models.
                } catch (stopped: RuntimeException) {
                    // Same: leave the catalog untouched.
                } finally {
                    timeout?.cancel(false)
                    CURRENT.remove()
                    lookup.cancel()
                    synchronized(this@ZCodeCatalogRefresh) {
                        active.remove(key)
                        if (!closed) {
                            retryAt[key] = clock.now() + retryMillis
                            trimRetries()
                        }
                    }
                }
            }
            return true
        } catch (fullOrClosed: RejectedExecutionException) {
            lookup.cancel()
            synchronized(this) {
                active.remove(key)
                retryAt.remove(key)
            }
            return false
        }
    }

    private fun trimRetries() {
        while (retryAt.size > 64) {
            var victim: String? = null
            for (key in retryAt.keys) {
                if (!active.containsKey(key)) {
                    victim = key
                    break
                }
            }
            val found = victim ?: break
            retryAt.remove(found)
        }
    }

    @Synchronized
    fun activeTasks(): Int = active.size

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        val lookups = ArrayList(active.values)
        retryAt.clear()
        workers.shutdownNow()
        deadlines.shutdownNow()
        for (lookup in lookups) lookup.cancel()
    }

    companion object {
        private val CURRENT = ThreadLocal<Lookup?>()

        private fun threads(name: String): ThreadFactory = ThreadFactory { task ->
            Thread(task, name).apply { isDaemon = true }
        }

        @JvmStatic
        fun currentLookup(): Lookup? = CURRENT.get()

        private fun fingerprint(jwt: String, device: String, network: NetworkPolicy.Snapshot): String {
            try {
                val hash = MessageDigest.getInstance("SHA-256")
                for (part in arrayOf(jwt, device, network.toJson().toString())) {
                    val bytes = part.toByteArray(StandardCharsets.UTF_8)
                    val length = bytes.size
                    hash.update(
                        byteArrayOf(
                            (length ushr 24).toByte(),
                            (length ushr 16).toByte(),
                            (length ushr 8).toByte(),
                            length.toByte()
                        )
                    )
                    hash.update(bytes)
                }
                val result = StringBuilder(64)
                for (value in hash.digest()) result.append(String.format(Locale.ROOT, "%02x", value.toInt() and 255))
                return result.toString()
            } catch (impossible: NoSuchAlgorithmException) {
                throw IllegalStateException(impossible)
            }
        }
    }
}