package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject

/**
 * Separate total request lifetime from the window for starting safe candidate attempts.
 * Read/connect idle timeouts remain the independent ContextGuard settings.
 */
internal object RequestTiming {

    @JvmField val DEFAULT_REQUEST_MS: Long = 15 * 60 * 1000L
    @JvmField val MAX_REQUEST_MS: Long = 30 * 60 * 1000L
    @JvmField val DEFAULT_ATTEMPT_MS: Long = 60 * 1000L
    @JvmField val MAX_ATTEMPT_MS: Long = 5 * 60 * 1000L

    @JvmStatic
    fun requestMillis(failover: JSONObject?): Long {
        val explicit = positive(failover, "requestBudgetMs")
        if (explicit != null) return clamp(explicit, MAX_REQUEST_MS)
        // Old explicit attemptBudgetMs governed BOTH deadlines. Preserve that user's
        // effective total limit until they explicitly provide the new independent field.
        if (failover != null && failover.has("attemptBudgetMs"))
            return clamp(failover.optLong("attemptBudgetMs", DEFAULT_ATTEMPT_MS), MAX_ATTEMPT_MS)
        return DEFAULT_REQUEST_MS
    }

    @JvmStatic
    fun attemptMillis(failover: JSONObject?): Long =
        if (failover == null) DEFAULT_ATTEMPT_MS
        else clamp(failover.optLong("attemptBudgetMs", DEFAULT_ATTEMPT_MS), MAX_ATTEMPT_MS)

    private fun clamp(value: Long, max: Long): Long = maxOf(1000L, minOf(max, value))

    private fun positive(obj: JSONObject?, key: String): Long? {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return null
        val value = obj.opt(key)
        // Accept decimal integer strings used by older imported configurations.
        if (value !is Number && value !is String) return null
        return try {
            val text = value.toString()
            if (!Regex("[0-9]+").matches(text)) return null
            val number = text.toLong()
            if (number > 0) number else null
        } catch (invalid: RuntimeException) {
            null
        }
    }

    @JvmStatic
    fun snapshot(stored: JSONObject?): JSONObject {
        val out = if (stored == null) JSONObject() else JSONObject(stored.toString())
        out.remove("resting") // Runtime status is never persisted as configuration.
        if (!out.has("enabled")) out.put("enabled", true)
        if (!out.has("maxTargets")) out.put("maxTargets", 3)
        if (!out.has("targets")) out.put("targets", JSONArray())
        return out
    }

    @JvmStatic
    fun merge(stored: JSONObject?, patch: JSONObject?): JSONObject {
        val out = snapshot(stored)
        if (patch != null) {
            for (key in arrayOf("requestBudgetMs", "attemptBudgetMs"))
                if (patch.has(key) && positive(patch, key) == null)
                    throw IllegalArgumentException("$key must be a positive integer in milliseconds")
            val keys = patch.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if ("resting" != key) out.put(key, patch.opt(key))
            }
        }
        return out
    }
}