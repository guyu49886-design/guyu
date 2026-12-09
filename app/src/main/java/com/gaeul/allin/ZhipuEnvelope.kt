package com.gaeul.allin

import com.gaeul.allin.json.JSONObject
import com.gaeul.allin.json.JSONTokener
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.net.HttpURLConnection
import java.net.URI
import java.util.Locale

/** Normalizes the documented Zhipu platform refusal envelope on its coding endpoints. */
internal object ZhipuEnvelope {
    private const val LIMIT = 64 * 1024
    private const val FIELD_LIMIT = 4096

    class Result(
        @JvmField val body: InputStream?,
        @JvmField val status: Int,
        @JvmField val errorBody: String?,
        @JvmField val code: String?,
        @JvmField val adapted: Boolean
    )

    private class ReplayFailure(
        prefix: ByteArray,
        private val original: InputStream,
        failure: IOException?
    ) : InputStream() {
        private val prefix = ByteArrayInputStream(prefix)
        private var failure: IOException? = failure

        @Throws(IOException::class)
        override fun read(): Int {
            val b = prefix.read()
            if (b >= 0) return b
            failure?.let {
                failure = null
                throw it
            }
            return original.read()
        }

        @Throws(IOException::class)
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val n = prefix.read(b, off, len)
            if (n >= 0) return n
            failure?.let {
                failure = null
                throw it
            }
            return original.read(b, off, len)
        }

        @Throws(IOException::class)
        override fun close() {
            original.close()
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun inspect(conn: HttpURLConnection, stream: InputStream?, actualUrl: String?): Result =
        inspect(conn, stream, actualUrl, false)

    // Test hook only: production must use the three-argument overload.
    @JvmStatic
    @Throws(IOException::class)
    fun inspect(
        conn: HttpURLConnection,
        stream: InputStream?,
        actualUrl: String?,
        trustedOriginForTest: Boolean
    ): Result {
        val status = conn.responseCode
        if (stream == null || !applicable(
                actualUrl, status, conn.contentType, conn.contentEncoding, trustedOriginForTest
            )
        ) {
            return Result(stream, status, null, null, false)
        }
        val buffer = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        var failure: IOException? = null
        try {
            while (buffer.size() <= LIMIT) {
                val n = stream.read(chunk, 0, Math.min(chunk.size, LIMIT + 1 - buffer.size()))
                if (n < 0) break
                if (n == 0) {
                    val one = stream.read()
                    if (one < 0) break
                    buffer.write(one)
                } else {
                    buffer.write(chunk, 0, n)
                }
            }
        } catch (e: IOException) {
            failure = e
        }
        val prefix = buffer.toByteArray()
        if (failure != null) {
            return Result(ReplayFailure(prefix, stream, failure), status, null, null, false)
        }
        val replay = SequenceInputStream(ByteArrayInputStream(prefix), stream)
        if (prefix.size > LIMIT) return Result(replay, status, null, null, false)
        return try {
            val tokener = JSONTokener(String(prefix, Charsets.UTF_8))
            val parsed = tokener.nextValue()
            if (parsed !is JSONObject || tokener.nextClean() != '\u0000') {
                return Result(replay, status, null, null, false)
            }
            val nested = parsed.optJSONObject("error")
            if (java.lang.Boolean.FALSE != parsed.opt("success") && nested == null) {
                return Result(replay, status, null, null, false)
            }
            // An error envelope must never replace a normal model message or choices.
            if (parsed.has("choices") || parsed.has("content") || parsed.has("output")) {
                return Result(replay, status, null, null, false)
            }
            val rawCode = if (nested == null) parsed.opt("code") else nested.opt("code")
            var number = 0
            if (rawCode is String || rawCode is Number) {
                try {
                    number = rawCode.toString().toInt()
                } catch (ignored: NumberFormatException) {
                }
            }
            val rawMsg = if (nested == null) parsed.opt("msg") else nested.opt("message")
            var message = if (rawMsg is String) rawMsg.trim() else ""
            if (number == 0 && message.isEmpty()) {
                return Result(replay, status, null, null, false)
            }
            if (message.isEmpty()) message = "request failed"
            if (message.length > FIELD_LIMIT) message = message.substring(0, FIELD_LIMIT)
            val code = if (number == 0) null else number.toString()
            val error = JSONObject().put("message", message)
            if (code != null) error.put("code", code)
            val json = JSONObject().put("error", error).toString()
            val adapted = SequenceInputStream(
                ByteArrayInputStream(json.toByteArray(Charsets.UTF_8)), stream
            )
            Result(adapted, codeStatus(number), json, code, true)
        } catch (ignored: Exception) {
            Result(replay, status, null, null, false)
        }
    }

    @JvmStatic
    fun applicable(
        url: String?,
        status: Int,
        ct: String?,
        encoding: String?,
        trusted: Boolean
    ): Boolean {
        if (status < 200 || status >= 300 || ct == null) return false
        val type = ct.lowercase(Locale.ROOT)
        if (!type.contains("json") || type.contains("event-stream")) return false
        if (!encoding.isNullOrBlank() && !"identity".equals(encoding.trim(), ignoreCase = true)) return false
        return try {
            val uri = URI(url)
            var host = uri.host ?: return false
            val schemeOk = if (trusted) {
                "http".equals(uri.scheme, ignoreCase = true) || "https".equals(uri.scheme, ignoreCase = true)
            } else {
                "https".equals(uri.scheme, ignoreCase = true)
            }
            if (!schemeOk || uri.userInfo != null || uri.rawQuery != null ||
                uri.rawFragment != null || (!trusted && uri.port != -1 && uri.port != 443)
            ) return false
            host = host.lowercase(Locale.ROOT)
            if (!trusted && host != "open.bigmodel.cn" && host != "api.z.ai") return false
            val path = uri.rawPath
            path != null && (path == "/api/v1" || path == "/api/v1/responses" ||
                path == "/api/monitor" || path.startsWith("/api/monitor/") ||
                path == "/api/anthropic/v1/messages" ||
                path == "/api/coding/paas/v4/messages" ||
                path == "/api/coding/paas/v4/chat/completions")
        } catch (e: Exception) {
            false
        }
    }

    @JvmStatic
    fun codeStatus(code: Int): Int {
        if (code in 1000..1005) return 401
        if (code == 1113 || code in 1302..1399) return 429
        if (code == 1220) return 403
        if (code == 3012) return 405
        if (code in 1210..1229 || code == 1261 || code == 1301) return 400
        return 502
    }
}