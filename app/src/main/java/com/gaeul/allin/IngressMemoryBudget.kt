package com.gaeul.allin

import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Process-wide ingress allocation budget. Acquisition happens before body buffers. */
internal object IngressMemoryBudget {
    @JvmField
    val MAX_BYTES: Long = maxOf(8L * 1024 * 1024,
        minOf(64L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 4))

    // Exact input buffer + UTF-8 decoder chars + final String, with allocation headroom.
    @JvmStatic
    fun allocationBytes(bodyBytes: Long): Long = bodyBytes * 6L + 8192L

    private val READERS = Semaphore(4)
    private val USED = AtomicLong()

    @JvmStatic
    fun acquire(bytes: Long): Lease? {
        if (bytes <= 0 || bytes > MAX_BYTES || !READERS.tryAcquire()) return null
        while (true) {
            val old = USED.get()
            if (bytes > MAX_BYTES - old) {
                READERS.release()
                return null
            }
            if (USED.compareAndSet(old, old + bytes)) return Lease(bytes)
        }
    }

    @JvmStatic
    fun usedBytes(): Long = USED.get()

    class Lease internal constructor(private val bytes: Long) : AutoCloseable {
        private val closed = AtomicBoolean()
        private val reading = AtomicBoolean(true)

        fun readComplete() {
            if (reading.compareAndSet(true, false)) READERS.release()
        }

        override fun close() {
            readComplete()
            if (closed.compareAndSet(false, true)) USED.addAndGet(-bytes)
        }
    }
}