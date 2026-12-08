package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject

internal object CatPawUsage {
    private val COUNTERS = arrayOf("prompt_tokens", "completion_tokens", "total_tokens")
    private val CACHE = arrayOf("cached_tokens", "cache_write_tokens")

    private fun counter(obj: JSONObject?, vararg keys: String): Long? {
        if (obj == null) return null
        var zero: Long? = null
        for (key in keys) {
            val raw = obj.opt(key)
            if (raw !is Number) continue
            val n = raw.toDouble()
            if (n > 0 && n <= Int.MAX_VALUE && n == Math.rint(n)) return n.toLong()
            if (n == 0.0) zero = 0L
        }
        return zero
    }

    @JvmStatic
    fun fromFrame(frame: JSONObject): JSONObject? {
        val context = frame.optJSONObject("contextInfo") ?: return null
        val usage = context.optJSONObject("usage") ?: context
        val input = counter(usage, "prompt_tokens", "promptTokens")
        val output = counter(usage, "completion_tokens", "completionTokens")
        val read = counter(usage, "cache_read_tokens", "cacheReadTokens")
        val write = counter(usage, "cache_write_tokens", "cacheWriteTokens")
        val total = counter(usage, "total_tokens", "totalTokens")
        val result = JSONObject()
        val details = JSONObject()
        if (read != null) details.put(CACHE[0], read)
        if (write != null) details.put(CACHE[1], write)
        if (details.length() > 0) result.put("prompt_tokens_details", details)
        if (input != null) {
            var inclusive = input + (read ?: 0L) + (write ?: 0L)
            if (total != null && output != null && total >= output && total - output >= inclusive)
                inclusive = total - output
            if (inclusive <= Int.MAX_VALUE) result.put(COUNTERS[0], inclusive)
        }
        if (output != null) result.put(COUNTERS[1], output)
        if (total != null) result.put(COUNTERS[2], total)
        else if (result.has(COUNTERS[0]) && output != null)
            result.put(COUNTERS[2], result.optLong(COUNTERS[0]) + output)
        return if (result.length() == 0) null else result
    }

    private fun sum(out: JSONObject, first: JSONObject?, second: JSONObject?, keys: Array<String>) {
        for (key in keys) {
            val a = counter(first, key)
            val b = counter(second, key)
            if (a != null && b != null && a + b <= Int.MAX_VALUE) out.put(key, a + b)
        }
    }

    /** Only publish complete totals when both independent turns reported a dimension. */
    @JvmStatic
    fun bothTurns(first: JSONObject?, second: JSONObject?): JSONObject? {
        if (first == null || second == null) return null
        val out = JSONObject()
        val details = JSONObject()
        sum(out, first, second, COUNTERS)
        sum(details, first.optJSONObject("prompt_tokens_details"),
            second.optJSONObject("prompt_tokens_details"), CACHE)
        if (details.length() > 0) out.put("prompt_tokens_details", details)
        return if (out.length() == 0) null else out
    }

    @JvmStatic
    fun chunk(id: String?, created: Long, model: String?, usage: JSONObject?): JSONObject =
        JSONObject().put("id", id).put("created", created).put("model", model)
            .put("object", "chat.completion.chunk")
            .put("choices", JSONArray())
            .put("usage", usage)
}