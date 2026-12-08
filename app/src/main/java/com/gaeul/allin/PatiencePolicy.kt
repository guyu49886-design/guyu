package com.gaeul.allin

import com.gaeul.allin.json.JSONObject
import java.util.Arrays

/** Explicit rejection-only retry policy. No inference replay on transport errors or arbitrary 5xx. */
class PatiencePolicy(
    @JvmField val patienceMillis: Int,
    @JvmField val heartbeat: Boolean
) {
    init {
        if (patienceMillis < 0 || patienceMillis > 60000)
            throw IllegalArgumentException("patienceMillis must be 0..60000")
    }

    fun json(): JSONObject =
        JSONObject().put("patienceMillis", patienceMillis).put("heartbeat", heartbeat)

    /** Measured from first exhausted pass, bounded by request's original absolute monotonic deadline. */
    class Window(durationMillis: Int) {
        private val durationNanos: Long = maxOf(0, durationMillis) * 1000000L
        private var start: Long = 0
        private var started: Boolean = false

        fun remainingMillis(now: Long, requestDeadline: Long): Long {
            if (!started) {
                started = true
                start = now
            }
            val left = minOf(
                durationNanos - maxOf(0L, now - start),
                requestDeadline - now
            )
            return maxOf(0L, left / 1000000L)
        }
    }

    companion object {
        @JvmStatic
        fun parse(json: JSONObject?): PatiencePolicy {
            if (json == null) return PatiencePolicy(0, false)
            val fields = json.keys()
            while (fields.hasNext()) {
                if (!Arrays.asList("patienceMillis", "heartbeat").contains(fields.next()))
                    throw IllegalArgumentException("unknown resilience field")
            }
            val ms = json.opt("patienceMillis")
            val beat = json.opt("heartbeat")
            if (ms != null && (ms !is Int && ms !is Long ||
                    (ms as Number).toLong() < 0 || (ms as Number).toLong() > 60000)
            ) throw IllegalArgumentException("invalid patienceMillis")
            if (beat != null && beat !is Boolean) throw IllegalArgumentException("invalid heartbeat")
            return PatiencePolicy(
                if (ms == null) 0 else (ms as Number).toInt(),
                java.lang.Boolean.TRUE == beat
            )
        }

        /** Explicit structured overload codes are evidence of rejection, unlike generic HTTP 503. */
        @JvmStatic
        fun rejection(provider: String?, status: Int, body: String?): Boolean {
            val failure = UpstreamFailure.classify(provider, status, body, true, false)
            if (failure.kind != UpstreamFailure.Kind.RATE && failure.kind != UpstreamFailure.Kind.OVERLOAD)
                return false
            if (status != 429 && status != 503) return false
            var code = ""
            var type = ""
            try {
                val j = JSONObject(body)
                val e = j.optJSONObject("error") ?: return false
                code = e.optString("code", "")
                type = e.optString("type", "")
            } catch (invalid: Exception) {
                return false
            }
            // Both structured fields must agree with the rejection family. An unknown or
            // contradictory nonempty field is not evidence that replay is safe.
            return if (status == 429) {
                (code.isEmpty() || Arrays.asList(
                    "rate_limit", "rate_limit_error", "rate_limit_exceeded", "requests_rate_limited"
                ).contains(code)) &&
                    (type.isEmpty() || "rate_limit_error" == type) &&
                    (code.isNotEmpty() || type.isNotEmpty())
            } else {
                (code.isEmpty() || "overloaded_error" == code) &&
                    (type.isEmpty() || "overloaded_error" == type) &&
                    (code.isNotEmpty() || type.isNotEmpty())
            }
        }

        /** Invalid/missing Retry-After retains the existing conservative fallback, never 2s bypass. */
        @JvmStatic
        fun retryDeadline(header: String?, wallNow: Long): Long =
            CommercialKeyPool.retryAfterDeadline(header, wallNow, 60000)

        @JvmStatic
        fun delayMillis(completedRounds: Int, retryRemaining: Long, jitterMillis: Long): Long {
            val base = if (completedRounds <= 0) 2000L else if (completedRounds == 1) 4000L else 8000L
            return maxOf(maxOf(0L, retryRemaining), base + maxOf(0L, minOf(250L, jitterMillis)))
        }
    }
}