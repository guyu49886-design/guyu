package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import java.util.Locale
import java.util.TreeMap

internal object RaccoonThinking {

    private val LEVEL_PATTERN = Regex("(?i)level[_-]?[1-5]")
    private val EFFORT_PATTERN = Regex("(?:level[_-]?)?[1-5]")
    private val LEVEL_KEY = Regex("(?i)level[_-]?([1-5])")

    @JvmStatic
    fun apply(payload: JSONObject, catalog: JSONObject?, model: String?) {
        if (catalog == null || model == null || !payload.has("reasoning_effort")) return
        var entry = catalog.optJSONObject(model)
        if (entry == null)
            entry = catalog.optJSONObject(if (model.endsWith("-p")) model.substring(0, model.length - 2) else "$model-p")
        val params = entry?.optJSONObject("params")
        val thinking = params?.optJSONObject("raccoon_thinking")
        val levels = thinking?.optJSONArray("display_levels") ?: return

        val allowed = TreeMap<Int, String>()
        val byLabel = HashMap<String, String>()
        var i = 0
        while (i < levels.length()) {
            val level = levels.optJSONObject(i)
            i++
            if (level == null) continue
            val value = level.optString("value", level.optString("level", "")).trim()
            if (LEVEL_PATTERN.matches(value)) {
                val key = value[value.length - 1] - '0'
                allowed[key] = value
                val label = level.optString("label", "").trim().lowercase(Locale.ROOT)
                if (label.isNotEmpty() && !byLabel.containsKey(label)) byLabel[label] = value
            }
        }
        if (allowed.isEmpty()) return

        val effort = payload.optString("reasoning_effort", "").trim().lowercase(Locale.ROOT)
        payload.remove("reasoning_effort")
        if ("none" == effort || "off" == effort || "disabled" == effort) {
            payload.remove("raccoon_thinking_level")
            return
        }
        val labelled = byLabel[effort]
        if (labelled != null) {
            payload.put("raccoon_thinking_level", labelled)
            return
        }
        val requested = when (effort) {
            "minimal" -> 1
            "low" -> 2
            "medium" -> 3
            "high" -> 4
            "max", "xhigh" -> 5
            else -> {
                if (!EFFORT_PATTERN.matches(effort)) return
                effort[effort.length - 1] - '0'
            }
        }
        val supported = allowed.ceilingEntry(requested)
        payload.put(
            "raccoon_thinking_level",
            (supported ?: allowed.lastEntry()).value
        )
    }
}