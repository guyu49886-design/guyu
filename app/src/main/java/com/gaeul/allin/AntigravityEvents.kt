package com.gaeul.allin

import com.gaeul.allin.json.JSONObject
import com.gaeul.allin.json.JSONTokener
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader

/** Reads Code Assist data lines and standalone JSON errors appended to the stream. */
internal class AntigravityEvents : AutoCloseable {
    private val reader: BoundedSseReader
    private val aggregateLimit: Int
    private var aggregateChars: Int = 0
    private var pending: String? = null

    constructor(upstream: InputStream) : this(upstream, 0)

    constructor(upstream: InputStream, aggregateLimit: Int) {
        this.aggregateLimit = aggregateLimit
        reader = BoundedSseReader(InputStreamReader(upstream, Charsets.UTF_8))
    }

    @Throws(IOException::class)
    private fun readLine(): String? {
        val line = reader.readLine()
        if (line != null && aggregateLimit > 0) {
            val cost = line.length + 1
            if (cost > aggregateLimit - aggregateChars) {
                throw IOException("Antigravity completion exceeded the aggregate response limit")
            }
            aggregateChars += cost
        }
        return line
    }

    @Throws(IOException::class)
    fun next(): JSONObject? {
        var line: String?
        while (takeLine().also { line = it } != null) {
            val current = line!!
            if (current.startsWith("data:")) {
                val event = objectOf(current.substring(5).trim())
                if (event != null) return event
            } else if (current.trim().startsWith("{")) {
                val event = bareObject(current)
                if (event != null && error(event) != null) return event
            }
        }
        return null
    }

    @Throws(IOException::class)
    private fun takeLine(): String? {
        val line = pending ?: return readLine()
        pending = null
        return line
    }

    @Throws(IOException::class)
    private fun bareObject(line0: String?): JSONObject? {
        val body = StringBuilder()
        var depth = 0
        var quoted = false
        var escaped = false
        var line = line0
        while (line != null) {
            if (body.length + line.length + 1 > BoundedSseReader.MAX_EVENT_CHARS) {
                throw IOException("Antigravity error frame exceeded the stream limit")
            }
            body.append(line).append('\n')
            for (i in 0 until line.length) {
                val c = line[i]
                if (quoted) {
                    if (escaped) escaped = false
                    else if (c == '\\') escaped = true
                    else if (c == '"') quoted = false
                } else if (c == '"') {
                    quoted = true
                } else if (c == '{' || c == '[') {
                    depth++
                } else if (c == '}' || c == ']') {
                    depth--
                }
            }
            if (quoted || depth <= 0) return objectOf(body.toString())
            if (depth > 64) throw IOException("Antigravity error frame exceeds the nesting limit")
            line = readLine()
            if (line != null && (line.startsWith("data:") || line.startsWith("event:") || line.startsWith(":"))) {
                pending = line
                break
            }
        }
        return null
    }

    override fun close() {
        try {
            reader.close()
        } catch (ignored: IOException) {
            // Result already determined.
        }
    }

    companion object {
        private fun objectOf(text: String): JSONObject? {
            if (!text.trim().startsWith("{")) return null
            return try {
                val parser = JSONTokener(text)
                val value = parser.nextValue()
                if (value is JSONObject && parser.nextClean() == '\u0000') value else null
            } catch (invalid: Exception) {
                null
            }
        }

        @JvmStatic
        fun error(event: JSONObject): String? {
            val response = event.optJSONObject("response")
            var value: Any? = event.opt("error")
            if (value == null && response != null) value = response.opt("error")
            val type = event.optString("type", "")
            if (value == null && "error" != type && "response.failed" != type) return null
            val fallback = "Antigravity reported an upstream error"
            if (value is JSONObject) {
                val message = value.optString("message", value.optString("type", fallback))
                val code = value.optString("code", "")
                val status = value.optString("status", "")
                var facts = if (code.matches(Regex("[0-9]{1,5}"))) " code=$code" else ""
                if (status.matches(Regex("[A-Z_]{1,48}"))) facts += " status=$status"
                return (if (message.isEmpty()) fallback else message) + facts
            }
            return if (value is String && value.isNotEmpty()) value else fallback
        }
    }
}