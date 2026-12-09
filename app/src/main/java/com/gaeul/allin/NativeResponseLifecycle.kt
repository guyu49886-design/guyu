package com.gaeul.allin

import fi.iki.elonen.AllInTrackedResponse
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** One native request's terminal accounting and response-body ownership; never buffers a whole stream. */
class NativeResponseLifecycle @JvmOverloads constructor(
    @JvmField val row: UsageLedger.Row?,
    @JvmField val startedAt: Long,
    @JvmField val context: RequestContext?
) {
    private val recorded = AtomicBoolean()

    @JvmField
    @Volatile
    var handedOff: Boolean = false

    @JvmField
    @Volatile
    var sent: Boolean = row != null && row.outboundAt > 0

    fun account(id: String?) {
        if (row == null || id == null || id.length > 256) return
        for (i in id.indices) if (Character.isISOControl(id[i])) return
        row.accountId = id
    }

    fun markSent() {
        sent = true
        val r = row
        if (r != null) {
            r.attempt = 1
            r.tries++
            r.outboundAt = System.currentTimeMillis()
        }
        RequestDiagnostics.handoff(row)
    }

    fun cancelledStatus(): Int {
        val ctx = context ?: return 499
        return if (ctx.remainingMillis() == 0L || "deadline" == ctx.cancelReason()) 504 else 499
    }

    fun clientCancelled(): Boolean {
        val ctx = context ?: return false
        val reason = ctx.cancelReason()
        return reason.isNotEmpty() && "finished" != reason && "deadline" != reason && ctx.remainingMillis() > 0
    }

    fun complete(status0: Int, error0: String?, delivered: Boolean?) {
        val r = row ?: return
        if (!recorded.compareAndSet(false, true)) return
        var status = status0
        var error = error0
        var deliveredValue = delivered
        // EOF is not delivery: cancellation can arrive while the writer is still flushing.
        val ctx = context
        if (status < 400 && ctx != null && ctx.isCancelled && "finished" != ctx.cancelReason()) {
            status = cancelledStatus()
            error = "Native request cancelled before final delivery"
            deliveredValue = false
            ctx.affinitySemantic.set(false)
        }
        r.status = status
        r.err = error ?: ""
        r.ms = Math.max(0L, System.currentTimeMillis() - startedAt)
        r.terminal = true
        val ok = status in 200..299 && r.err.isEmpty()
        val failure = when (status) {
            499 -> "cancelled"
            504 -> "deadline"
            else -> if (sent) "unknown_execution" else "admission"
        }
        if (!ok) {
            r.failureKind = failure
            if (status == 499 && r.failureReason.isEmpty()) {
                r.failureReason = "downstream_cancelled"
            } else if (status == 504 && r.failureReason.isEmpty()) {
                r.failureReason = "read_timeout"
            } else if ("Native downstream write failed or cancelled" == r.err && r.failureReason.isEmpty()) {
                r.failurePhase = "downstream_delivery"
                r.transportKind = "downstream"
                r.failureReason = "downstream_write_failed"
            }
        }
        if (r.bridgeStatus.isEmpty()) r.bridgeStatus = if (ok) "native" else "upstream_aborted"
        if (r.deliveryStatus.isEmpty()) {
            r.deliveryStatus = if (!ok) {
                if (status == 499 || status == 504) "cancelled" else "failed"
            } else {
                when (deliveredValue) {
                    true -> "delivered"
                    false -> "failed"
                    null -> "unknown"
                }
            }
        }
        RequestDiagnostics.outcome(r, ok, !sent, failure, false)
        if (deliveredValue != null) RequestDiagnostics.nativeCompletion(r, deliveredValue && ok)
        GatewayServer.logGatewayOutcomeSummary(r)
        RequestDiagnostics.freeze(r)
        UsageLedger.record(r)
    }

    fun wrap(source: InputStream, connection: HttpURLConnection?, status: Int): InputStream {
        // ByteArrayInputStream has an exact remaining length, unlike a network InputStream.
        val length = if (source is ByteArrayInputStream) source.available().toLong() else -1L
        handedOff = true
        return Body(source, connection, status, length)
    }

    private inner class Body(
        source: InputStream,
        @JvmField val connection: HttpURLConnection?,
        status0: Int,
        @JvmField val expectedLength: Long
    ) : FilterInputStream(source), AllInTrackedResponse.WriteCompletion {

        private val released = AtomicBoolean()
        private val closed = AtomicBoolean()

        @Volatile
        var writeStarted: Boolean = false

        @Volatile
        var writeFinished: Boolean = false

        @Volatile
        var eof: Boolean = false

        @Volatile
        var failed: Boolean = false

        @Volatile
        var status: Int = status0

        @Volatile
        var error: String = ""

        @JvmField
        var count: Long = 0

        fun completeRead(): Boolean = eof || (expectedLength >= 0 && count >= expectedLength)

        fun release() {
            if (!released.compareAndSet(false, true)) return
            // Disconnect first: close on a buffered reader alone can wait behind a blocked read.
            try {
                connection?.disconnect()
            } catch (ignored: Throwable) {
            } finally {
                val ctx = context
                if (ctx != null && connection != null) ctx.detach(connection)
                try {
                    `in`.close()
                } catch (ignored: IOException) {
                }
            }
        }

        fun fail(code: Int, message: String) {
            if (!failed) {
                failed = true
                status = code
                error = message
            }
        }

        fun finish(delivered: Boolean?) {
            complete(status, if (status >= 400 && error.isEmpty()) "Native upstream request rejected" else error, delivered)
        }

        @Throws(IOException::class)
        fun beforeRead() {
            if (closed.get()) throw IOException("Native response closed")
            context?.check()
        }

        fun observed(n: Int): Int {
            if (n < 0) {
                eof = true
                release()
                if (!writeStarted) finish(null)
            } else {
                count += n.toLong()
            }
            return n
        }

        fun readFailed(failure: IOException): IOException {
            val r = row
            if (r != null) GatewayServer.recordStreamThrowable(r, failure, clientCancelled())
            val ctx = context
            fail(
                if (clientCancelled()) 499 else if (ctx != null && ctx.remainingMillis() == 0L) 504 else 502,
                "Native response interrupted or incomplete"
            )
            release()
            if (!writeStarted) finish(null)
            return failure
        }

        @Throws(IOException::class)
        override fun read(): Int {
            return try {
                beforeRead()
                val n = `in`.read()
                observed(if (n < 0) -1 else 1)
                n
            } catch (e: IOException) {
                throw readFailed(e)
            }
        }

        @Throws(IOException::class)
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (off < 0 || len < 0 || off > b.size - len) throw IndexOutOfBoundsException()
            if (len == 0) return 0
            return try {
                beforeRead()
                observed(`in`.read(b, off, len))
            } catch (e: IOException) {
                throw readFailed(e)
            }
        }

        override fun onWriteStart() {
            writeStarted = true
        }

        override fun onWriteComplete(success: Boolean) {
            writeFinished = true
            if (!success) {
                fail(cancelledStatus(), "Native downstream write failed or cancelled")
            } else if (!completeRead()) {
                fail(502, "Native response incomplete")
            }
            finish(success && completeRead() && !failed)
            release()
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            if (!completeRead()) fail(cancelledStatus(), "Native response cancelled before completion")
            release()
            if (!writeStarted || writeFinished) finish(if (completeRead() && !failed) null else false)
        }
    }

    companion object {
        @JvmStatic
        fun begin(provider: String?, requested: String?, model: String?, session: String?, context: RequestContext?): NativeResponseLifecycle {
            val row = UsageLedger.Row()
            GatewayServer.attachLiveStatsTarget(row, context)
            row.requestId = context?.requestId ?: UUID.randomUUID().toString()
            row.prov = provider ?: ""
            row.req = requested ?: ""
            row.model = model ?: ""
            row.session = session ?: ""
            row.ep = "native"
            row.attempt = 0
            row.tries = 0
            RequestDiagnostics.begin(row, context?.diagnosticScope, context)
            RequestDiagnostics.coverTransport(row)
            return NativeResponseLifecycle(row, System.currentTimeMillis(), context)
        }
    }
}
