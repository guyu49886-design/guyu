package com.gaeul.allin

import com.gaeul.allin.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException

/**
 * Qoder's account usage envelope, {displayMode, qoderUsage}, read as the vendored plugin reads it:
 * the account pages' usage, asked with the device token rather than the job token the chat runs on.
 *
 * This class is that read, and nothing else: it decodes, it does not decide. What the envelope
 * means ("spent" or not) belongs to [QoderCredits], and what a spent account means for one model
 * belongs to [QoderRefusal].
 *
 * One address, and only that one: scheme, host and path come from constants, redirects are never
 * followed, and no other host is ever opened.
 *
 * A whole-read deadline, not a socket timeout: the response read timeout is the whole budget left,
 * and the body is read in a loop that checks one deadline for the whole of it.
 *
 * One request, asked once: the status is read with a single getResponseCode() bounded by the same
 * deadline, never retried. No thread is started anywhere in here.
 *
 * Every failure is an exception and none is a verdict: a read that fails says the usage is unknown.
 */
class QoderUsage private constructor() {

    /** A transport for one GET: the gateway passes its own policy-bound opener. */
    fun interface Transport {
        @Throws(Exception::class)
        fun open(url: String?): HttpURLConnection?
    }

    /**
     * What the surrounding request allows: how much time is left for the whole read, whether it
     * was cancelled, and the connection to cancel.
     */
    interface Budget {
        /** Milliseconds left for the whole read; [Long.MAX_VALUE] for none. */
        fun remainingMillis(): Long

        /** Whether the request was cancelled. */
        fun cancelled(): Boolean

        /** Why, for the failure's message; never a token or an upstream body. */
        fun reason(): String?

        /** Register a connection the request may cancel, or do nothing. */
        @Throws(Exception::class)
        fun attach(connection: HttpURLConnection?)

        /** Forget an attached connection. */
        fun detach(connection: HttpURLConnection?)

        companion object {
            /** A read inside no request at all: only its own timeout bounds it. */
            @JvmField
            val NONE: Budget = object : Budget {
                override fun remainingMillis(): Long = Long.MAX_VALUE
                override fun cancelled(): Boolean = false
                override fun reason(): String = ""
                override fun attach(connection: HttpURLConnection?) {}
                override fun detach(connection: HttpURLConnection?) {}
            }
        }
    }

    companion object {
        /** Qoder's openapi origin, the one QoderAuth.OPENAPI holds, kept apart so this read stands alone. */
        const val ORIGIN: String = "https://openapi.qoder.com.cn"

        /** The usage page the plugin reads. */
        const val PATH: String = "/sash/api/v2/me/usage"

        /** The read's ceiling: an envelope is a few kilobytes, and never unbounded. */
        const val MAX_BYTES: Int = 512 * 1024

        /** The longest a read may take, as the plugin allows it (20s). */
        const val TIMEOUT_MS: Long = 20000L

        /** The longest wait for the connection itself. */
        const val CONNECT_MS: Long = 10000L

        /** The one address this read ever opens. */
        @JvmStatic
        fun url(): String = ORIGIN + PATH

        /** The account's usage envelope, under no request's budget. */
        @JvmStatic
        @Throws(Exception::class)
        fun read(token: String?, timeoutMillis: Long, transport: Transport?): JSONObject =
            read(token, timeoutMillis, transport, Budget.NONE)

        /**
         * The account's usage envelope.
         *
         * @param token the account's device token; the job token only when it has no device token
         * @param timeoutMillis the longest this read may take; 0 or less means [TIMEOUT_MS]
         * @param transport where to open [url]
         * @param budget the surrounding request's time and cancellation, or null for none
         */
        @JvmStatic
        @Throws(Exception::class)
        fun read(token: String?, timeoutMillis: Long, transport: Transport?, budget: Budget?): JSONObject {
            if (token == null || token.trim().isEmpty()) {
                throw IllegalArgumentException("Qoder usage: missing device token")
            }
            if (transport == null) throw IllegalArgumentException("Qoder usage: missing transport")
            val limit = budget ?: Budget.NONE
            if (limit.cancelled()) throw IOException("Qoder usage: canceled")
            val allowed = if (timeoutMillis > 0) Math.min(timeoutMillis, TIMEOUT_MS) else TIMEOUT_MS
            val left = limit.remainingMillis()
            if (left <= 0) throw IOException("Qoder usage: no time left for this read")
            val total = Math.min(allowed, left)
            val deadlineNanos = System.nanoTime() + total * 1000000L

            var conn: HttpURLConnection? = null
            var attached = false
            try {
                conn = transport.open(url())
                if (conn == null) throw IOException("Qoder usage: no transport")
                limit.attach(conn)
                attached = true
                conn.instanceFollowRedirects = false
                conn.requestMethod = "GET"
                conn.doOutput = false
                conn.setRequestProperty("Accept", "application/json")
                conn.setRequestProperty("Authorization", "Bearer " + token.trim())
                conn.setRequestProperty("Cosy-ClientType", "10")
                conn.setRequestProperty("User-Agent", "Qoder")
                val status = answer(conn, limit, deadlineNanos)
                val stream: InputStream? = if (status in 200..299) conn.inputStream else conn.errorStream
                val body: String
                try {
                    body = text(stream, limit, deadlineNanos)
                } finally {
                    closeQuietly(stream)
                }
                if (status != 200) throw IOException("Qoder usage: upstream HTTP $status")
                return decode(body)
            } finally {
                if (conn != null) {
                    if (attached) {
                        try {
                            limit.detach(conn)
                        } catch (ignored: Throwable) {
                        }
                    }
                    try {
                        conn.disconnect()
                    } catch (ignored: Throwable) {
                    }
                }
            }
        }

        /**
         * The response status, asked once and bounded by the whole-read deadline: read timeout is
         * all the time this read has.
         */
        @Throws(Exception::class)
        private fun answer(conn: HttpURLConnection, budget: Budget, deadlineNanos: Long): Int {
            if (budget.cancelled()) throw IOException("Qoder usage: canceled")
            val remaining = remainingMillis(deadlineNanos)
            if (remaining <= 0) throw timeout(budget, null)
            conn.connectTimeout = Math.max(1L, Math.min(CONNECT_MS, remaining)).toInt()
            conn.readTimeout = Math.max(1L, Math.min(Int.MAX_VALUE.toLong(), remaining)).toInt()
            return conn.responseCode
        }

        /**
         * The body, read under the one deadline. Each read may block up to the read timeout (the
         * whole remaining budget), so a read that stalls cannot outlast the deadline.
         */
        @Throws(Exception::class)
        private fun text(stream: InputStream?, budget: Budget, deadlineNanos: Long): String {
            if (stream == null) throw IOException("Qoder usage: empty response")
            stream.use { source ->
                ByteArrayOutputStream().use { out ->
                    val buf = ByteArray(8192)
                    var total = 0
                    while (true) {
                        if (budget.cancelled()) throw IOException("Qoder usage: canceled")
                        if (remainingMillis(deadlineNanos) <= 0) throw timeout(budget, null)
                        val n: Int = try {
                            source.read(buf)
                        } catch (stalled: SocketTimeoutException) {
                            // The read timeout is the deadline itself: a socket timeout here means
                            // the deadline arrived, not that another slice should be tried.
                            throw timeout(budget, stalled)
                        }
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) throw IOException("Qoder usage: response too large")
                        out.write(buf, 0, n)
                    }
                    return out.toString("UTF-8")
                }
            }
        }

        private fun timeout(budget: Budget, cause: Throwable?): IOException {
            val reason = budget.reason()
            val why = if (budget.cancelled() && !reason.isNullOrEmpty()) {
                "Qoder usage: canceled ($reason)"
            } else {
                "Qoder usage: timed out"
            }
            val failure = IOException(why)
            if (cause != null) failure.initCause(cause)
            return failure
        }

        private fun remainingMillis(deadlineNanos: Long): Long =
            (deadlineNanos - System.nanoTime() + 999999L) / 1000000L

        /**
         * The envelope a body carries, checked as the plugin checks it: "qoder" or "enterprise", and
         * a "qoder" envelope must name its quota data. Anything else is not an envelope.
         */
        @JvmStatic
        @Throws(Exception::class)
        fun decode(body: String?): JSONObject {
            if (body == null || body.trim().isEmpty()) throw IOException("Qoder usage: empty response")
            val envelope: JSONObject = try {
                JSONObject(body.trim())
            } catch (e: Exception) {
                throw IOException("Qoder usage: decode response")
            }
            val mode = envelope.optString("displayMode", "")
            if ("qoder" != mode && "enterprise" != mode) {
                throw IOException("Qoder usage: unknown display mode")
            }
            if ("qoder" == mode && (envelope.opt("qoderUsage") == null || envelope.isNull("qoderUsage"))) {
                throw IOException("Qoder usage: missing quota data")
            }
            return envelope
        }

        private fun closeQuietly(stream: InputStream?) {
            if (stream == null) return
            try {
                stream.close()
            } catch (ignored: Exception) {
            }
        }
    }
}
