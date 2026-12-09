package com.gaeul.allin

import com.gaeul.allin.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.util.function.LongConsumer

/** Client-visible evidence of a received rate rejection, never a guess from a broken socket. */
internal object CooldownFeedback {
    const val DEFAULT_MS: Long = 60000L
    const val MAX_MS: Long = 21600000L

    private val NOT_LIMITED_CODES = listOf(
        "insufficient_quota", "quota_exceeded", "credits_exhausted",
        "authentication_error", "permission_error"
    )
    private val LIMITED_CODES = listOf(
        "user_model_rate_limited", "rate_limit", "rate_limit_error",
        "rate_limit_exceeded", "requests_rate_limited"
    )

    @JvmStatic
    fun limited(status: Int, body: String?): Boolean {
        return try {
            val root = JSONObject(body ?: "")
            val error = root.optJSONObject("error") ?: return status == 429
            val code = error.optString("code", error.optString("type", ""))
            if (NOT_LIMITED_CODES.contains(code)) return false
            status == 429 || LIMITED_CODES.contains(code)
        } catch (invalid: Exception) {
            status == 429
        }
    }

    @JvmStatic
    fun waitMillis(header: String?, remaining: Long, now: Long): Long {
        val safe = ProviderRetryPolicy.safeRetryAfter(header, now)
        val upstream = if (safe == null) {
            if (remaining > 0) remaining else DEFAULT_MS
        } else {
            safe.toLong() * 1000L
        }
        return Math.min(MAX_MS, Math.max(Math.max(0L, remaining), upstream))
    }

    @JvmStatic
    fun body(
        provider: String?,
        original: String?,
        header: String?,
        remaining: Long,
        now: Long
    ): JSONObject {
        val name = if (provider != null && provider.matches(Regex("[a-zA-Z0-9_-]{1,64}"))) provider else "upstream"
        val wait = waitMillis(header, remaining, now)
        val seconds = (wait + 999) / 1000
        var code = "rate_limit_error"
        try {
            val e = JSONObject(original ?: "").optJSONObject("error")
            if (e != null) {
                val originalCode = e.optString("code", "")
                if ("user_model_rate_limited" == originalCode || originalCode.matches(Regex("[0-9]{1,9}"))) {
                    code = originalCode
                }
            }
        } catch (ignored: Exception) {
            if ("trae-cn" == name && original != null) {
                val m = Regex("code ([0-9]{1,9})").find(original)
                if (m != null) code = m.groupValues[1]
            }
        }
        val said = ProviderRetryPolicy.safeRetryAfter(header, now) != null
        val message = name + " 已触发限流，" +
            (if (seconds > 0) "请在 $seconds 秒后重试" else "可稍后重试") +
            (if (said) "（参考上游等待提示，恢复时间以供应商为准）" else "（网关保护性冷却时间，非上游恢复保证）")
        val until = if (now > Long.MAX_VALUE - wait) Long.MAX_VALUE else now + wait
        val detail = JSONObject()
            .put("type", "rate_limit_error")
            .put("code", code)
            .put("message", message)
            .put("provider", name)
            .put("retry_after", seconds)
            .put("retry_after_ms", wait)
            .put("cooldown_until", until)
            .put("cooldown_source", if (said) "upstream_hint" else "gateway")
        return JSONObject().put("type", "error").put("error", detail)
    }

    /** Rewrite explicit SSE rate errors before protocol projection; ordinary frames stay intact. */
    class Stream(
        source: InputStream,
        private val provider: String?,
        private val retry: String?,
        private val observe: LongConsumer?
    ) : InputStream() {
        private val source: BufferedReader =
            BufferedReader(InputStreamReader(source, Charsets.UTF_8))
        private var pending: ByteArray = ByteArray(0)
        private var offset: Int = 0
        private var ended: Boolean = false

        @Throws(IOException::class)
        private fun line(): String? {
            val b = StringBuilder()
            var c: Int = -1
            while (true) {
                c = this.source.read()
                if (c == -1) break
                if (c == '\n'.code) break
                if (b.length >= MAX_FRAME) throw IOException("SSE frame exceeds limit")
                b.append(c.toChar())
            }
            if (c == -1 && b.length == 0) return null
            if (b.isNotEmpty() && b[b.length - 1] == '\r') b.setLength(b.length - 1)
            return b.toString()
        }

        @Throws(IOException::class)
        private fun fill(): Boolean {
            while (offset >= pending.size) {
                if (ended) return false
                var frame = StringBuilder()
                val data = StringBuilder()
                var line: String?
                while (true) {
                    line = line()
                    if (line == null) break
                    if (frame.length + line.length + 1 > MAX_FRAME) throw IOException("SSE frame exceeds limit")
                    frame.append(line).append('\n')
                    if (line.startsWith("data:")) {
                        if (data.isNotEmpty()) data.append('\n')
                        data.append(line.substring(5).trim())
                    }
                    if (line.isEmpty()) break
                }
                if (line == null) ended = true
                if (frame.length == 0) return false
                val text = data.toString()
                if (limited(0, text)) {
                    var hint = retry
                    try {
                        val e = JSONObject(text).optJSONObject("error")
                        val seconds = e?.opt("retry_after")
                        if (seconds is Number && seconds.toDouble() == seconds.toLong().toDouble() &&
                            seconds.toLong() >= 0
                        ) hint = seconds.toLong().toString()
                    } catch (ignored: Exception) {
                    }
                    val now = System.currentTimeMillis()
                    val wait = waitMillis(hint, 0, now)
                    observe?.accept(wait)
                    val error = body(provider, text, hint, wait, now)
                    // This is a terminal error, not a normal finish or a synthetic successful [DONE].
                    frame = StringBuilder("event: error\ndata: ").append(error).append("\n\n")
                    ended = true
                }
                pending = frame.toString().toByteArray(Charsets.UTF_8)
                offset = 0
            }
            return true
        }

        @Throws(IOException::class)
        override fun read(): Int = if (fill()) pending[offset++].toInt() and 255 else -1

        @Throws(IOException::class)
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (off < 0 || len < 0 || len > b.size - off) throw IndexOutOfBoundsException()
            if (len == 0) return 0
            if (!fill()) return -1
            val n = Math.min(len, pending.size - offset)
            System.arraycopy(pending, offset, b, off, n)
            offset += n
            return n
        }

        @Throws(IOException::class)
        override fun close() {
            ended = true
            source.close()
        }

        companion object {
            private const val MAX_FRAME = 1024 * 1024
        }
    }
}