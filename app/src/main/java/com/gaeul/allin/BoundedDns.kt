package com.gaeul.allin

import com.gaeul.allin.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Bounds otherwise synchronous platform DNS without an unbounded task/thread queue.
 * A resolver that ignores interruption continues occupying its original slot, never a replacement
 * thread. Saturation rejects instead of spawning more work; numeric literals need no DNS slot.
 */
internal object BoundedDns {

    fun interface Resolver {
        @Throws(UnknownHostException::class)
        fun resolve(host: String?): Array<InetAddress>
    }

    @Volatile
    var resolver: Resolver = Resolver { host -> InetAddress.getAllByName(host) }

    private val IDS = AtomicInteger()
    private val TIMEOUTS = AtomicLong()
    private val REJECTIONS = AtomicLong()
    private val POOL = ThreadPoolExecutor(
        0, 4, 30, TimeUnit.SECONDS, SynchronousQueue(),
        { r ->
            val t = Thread(r, "allin-outbound-dns-" + IDS.incrementAndGet())
            t.isDaemon = true
            t
        },
        ThreadPoolExecutor.AbortPolicy()
    )

    @JvmStatic
    fun active(): Int = POOL.activeCount

    /** Process counters contain no hostnames, addresses or credentials. They do not cover openHttp. */
    @JvmStatic
    fun diagnostics(): JSONObject {
        val busy = active()
        return JSONObject()
            .put("scope", "raw_socket")
            .put("active", busy)
            .put("limit", 4)
            .put("queued", 0)
            .put("saturated", busy >= 4)
            .put("timeouts", TIMEOUTS.get())
            .put("rejections", REJECTIONS.get())
    }

    @JvmStatic
    @Throws(IOException::class)
    fun resolve(host: String, deadline: Long): Array<InetAddress> {
        if (Thread.currentThread().isInterrupted) throw IOException("Outbound DNS cancelled")
        remainingMillis(deadline) // An already-expired caller must not occupy a DNS slot.
        if (host.indexOf(':') >= 0 || Regex("[0-9]+(?:\\.[0-9]+){3}").matches(host))
            return arrayOf(InetAddress.getByName(host))
        val current = resolver
        val task: java.util.concurrent.Future<Array<InetAddress>> = try {
            POOL.submit<Array<InetAddress>> { remainingMillis(deadline); current.resolve(host) }
        } catch (full: RejectedExecutionException) {
            REJECTIONS.incrementAndGet()
            throw IOException("Outbound DNS concurrency limit reached")
        }
        try {
            val left = deadline - System.nanoTime()
            if (left <= 0) throw TimeoutException()
            val addresses = task.get(left, TimeUnit.NANOSECONDS)
                ?: throw UnknownHostException("No outbound DNS addresses")
            if (addresses.isEmpty()) throw UnknownHostException("No outbound DNS addresses")
            return addresses
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("Outbound DNS cancelled")
        } catch (e: TimeoutException) {
            TIMEOUTS.incrementAndGet()
            throw SocketTimeoutException("Outbound DNS/connect deadline exceeded")
        } catch (e: ExecutionException) {
            if (e.cause is IOException) throw e.cause as IOException
            throw IOException("Outbound DNS failed")
        } finally {
            task.cancel(true)
        }
    }

    @JvmStatic
    @Throws(SocketTimeoutException::class)
    fun remainingMillis(deadline: Long): Int {
        val left = deadline - System.nanoTime()
        if (left <= 0) throw SocketTimeoutException("Outbound DNS/connect deadline exceeded")
        return minOf(Int.MAX_VALUE.toLong(), maxOf(1L, TimeUnit.NANOSECONDS.toMillis(left))).toInt()
    }
}