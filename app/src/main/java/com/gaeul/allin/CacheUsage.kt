package com.gaeul.allin

import com.gaeul.allin.json.JSONObject

/** Documented cache aliases and input conventions; absent counters stay absent. */
internal object CacheUsage {

    @JvmStatic
    fun count(obj: JSONObject?, key: String): Long? {
        val value = obj?.opt(key)
        if (value !is Number) return null
        val n = value.toDouble()
        if (!n.isFinite() || n < 0 || n != Math.rint(n) || n > 9007199254740991.0) return null
        return value.toLong()
    }

    private fun first(o: JSONObject?, vararg keys: String): Long? {
        for (key in keys) {
            val n = count(o, key)
            if (n != null) return n
        }
        return null
    }

    // A populated canonical counter wins; an explicit zero permits a documented alias fallback.
    private fun prefer(vararg values: Long?): Long? {
        var zero: Long? = null
        for (n in values) {
            if (n != null) {
                if (n > 0) return n
                zero = n
            }
        }
        return zero
    }

    @JvmStatic
    fun read(u: JSONObject?): Long? {
        if (u == null) return null
        return prefer(
            count(u.optJSONObject("prompt_tokens_details"), "cached_tokens"),
            count(u.optJSONObject("input_tokens_details"), "cached_tokens"),
            count(u, "prompt_cache_hit_tokens"),
            count(u, "cached_tokens"),
            count(u, "num_cached_tokens"),
            count(u, "cache_read_input_tokens"),
            count(u, "cacheReadInputTokens"),
            count(u, "cachedContentTokenCount")
        )
    }

    @JvmStatic
    fun write(u: JSONObject?): Long? {
        if (u == null) return null
        return prefer(
            count(u.optJSONObject("prompt_tokens_details"), "cache_write_tokens"),
            count(u.optJSONObject("input_tokens_details"), "cache_write_tokens"),
            count(u, "cache_creation_input_tokens"),
            count(u, "cacheCreationInputTokens")
        )
    }

    /** Null leaves a prior partial frame's convention alone. OpenAI/Responses count cached input. */
    @JvmStatic
    fun excludesCache(u: JSONObject?): Boolean? {
        if (u == null) return null
        val prompt = first(u, "prompt_tokens", "promptTokens", "promptTokenCount")
        if (prompt != null) {
            val detail = u.optJSONObject("prompt_tokens_details")
            val standard = count(detail, "cached_tokens") != null ||
                count(detail, "cache_write_tokens") != null ||
                first(u, "prompt_cache_hit_tokens", "cached_tokens", "num_cached_tokens", "cachedContentTokenCount") != null
            val read = first(u, "cache_read_input_tokens", "cacheReadInputTokens")
            val write = first(u, "cache_creation_input_tokens", "cacheCreationInputTokens")
            // The pinned Magpie cUsage treats a relay's prompt below its native cache counters
            // as Anthropic-style input. A canonical Chat count or detail stays inclusive.
            if (!standard && (read != null || write != null))
                return prompt < (read ?: 0L) + (write ?: 0L)
            return false
        }
        val detail = u.optJSONObject("input_tokens_details")
        if (count(detail, "cached_tokens") != null || count(detail, "cache_write_tokens") != null) return false
        if (first(
                u, "cache_read_input_tokens", "cacheReadInputTokens",
                "cache_creation_input_tokens", "cacheCreationInputTokens"
            ) != null
        ) return true
        if (count(u, "cachedContentTokenCount") != null) return false
        return null
    }

    @JvmStatic
    fun toChat(usage: JSONObject?): JSONObject {
        val out = if (usage == null) JSONObject() else JSONObject(usage.toString())
        if (usage == null) return out
        val input = first(usage, "prompt_tokens", "input_tokens", "promptTokenCount", "promptTokens", "inputTokens")
        val output = first(
            usage, "completion_tokens", "output_tokens",
            "candidatesTokenCount", "completionTokens", "outputTokens"
        )
        val read = read(usage)
        val write = write(usage)
        if (input != null) {
            var prompt = input
            if (java.lang.Boolean.TRUE == excludesCache(usage))
                prompt += (read ?: 0L) + (write ?: 0L)
            out.put("prompt_tokens", prompt)
        }
        if (output != null) out.put("completion_tokens", output)
        if (read != null || write != null) {
            val old = out.optJSONObject("prompt_tokens_details")
            val details = if (old == null) JSONObject() else JSONObject(old.toString())
            if (read != null) details.put("cached_tokens", read)
            if (write != null) details.put("cache_write_tokens", write)
            out.put("prompt_tokens_details", details)
        }
        if (input != null && output != null) out.put("total_tokens", out.optLong("prompt_tokens") + output)
        return out
    }
}