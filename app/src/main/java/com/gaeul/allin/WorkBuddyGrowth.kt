package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import com.gaeul.allin.json.JSONTokener

/** Request-local WorkBuddy AI activity mark from pinned 0.2.34. No separate report/claim. */
internal object WorkBuddyGrowth {

    private fun block(m: JSONObject?, type: String): Boolean {
        val c = m?.optJSONArray("content") ?: return false
        var i = 0
        while (i < c.length()) {
            val p = c.optJSONObject(i)
            if (p != null && type == p.optString("type")) return true
            i++
        }
        return false
    }

    @JvmStatic
    fun inputLength(messages: JSONArray): Int {
        var i = messages.length() - 1
        while (i >= 0) {
            val m = messages.optJSONObject(i)
            if (m == null || "user" != m.optString("role") || block(m, "tool_result")) {
                i--
                continue
            }
            var j = i - 1
            while (j >= 0 && "system" == (messages.optJSONObject(j)?.optString("role") ?: "")) j--
            val p = if (j < 0) null else messages.optJSONObject(j)
            if (p != null && ("tool" == p.optString("role") || block(p, "tool_result") ||
                        ("assistant" == p.optString("role") &&
                                ((p.optJSONArray("tool_calls")?.length() ?: 0) > 0 || block(p, "tool_use"))))
            ) {
                i--
                continue
            }
            val c = m.opt("content")
            if (c is String) return c.length
            if (c !is JSONArray) return 0
            var n = 0
            var k = 0
            while (k < c.length()) {
                val part = c.optJSONObject(k)
                if (part != null && "text" == part.optString("type", "text") && part.opt("text") is String)
                    n += part.optString("text").length
                k++
            }
            return n
        }
        return 0
    }

    @JvmStatic
    fun apply(provider: String?, chat: JSONObject, conversation: String?, previous: String?): Boolean {
        if ("workbuddy-ai" != provider || conversation.isNullOrEmpty() || chat.optJSONArray("messages") == null)
            return false
        val varsIn = chat.optJSONObject("extra_vars")
        val vars = if (varsIn == null) JSONObject() else JSONObject(varsIn.toString())
        var events = JSONArray()
        val raw = vars.opt("growthEvent")
        if (raw is String && raw.trim().isNotEmpty()) {
            try {
                val parsed = JSONTokener(raw).nextValue()
                events = if (parsed is JSONArray) parsed else JSONArray().put(parsed)
            } catch (ignored: Exception) { }
        }
        val kept = JSONArray()
        var present = false
        var i = 0
        while (i < events.length()) {
            val e = events.opt(i)
            val item = events.optJSONObject(i)
            val send = item != null && "chat_request_send" == item.optString("eventCode")
            if (send && !previous.isNullOrEmpty() && previous == item.optString("id")) {
                i++
                continue
            }
            if (send && conversation == item.optString("id")) present = true
            kept.put(e)
            i++
        }
        val model = chat.optString("model", "")
        if (!present) {
            kept.put(
                JSONObject()
                    .put("eventCode", "chat_request_send")
                    .put("id", conversation)
                    .put(
                        "extra",
                        JSONObject()
                            .put("inputLength", inputLength(chat.getJSONArray("messages")))
                            .put("requestModelId", model)
                            .put("requestModelName", name(model))
                            .put("mode", "craft")
                            .put("command", "")
                    )
            )
        }
        vars.put("growthEvent", kept.toString())
        if (vars.isNull("initiator")) vars.put("initiator", "user")
        chat.put("extra_vars", vars)
        return true
    }

    private fun name(model: String): String {
        val ids = arrayOf(
            "default-model", "fast-model", "balanced-model", "primary-model", "deep-model",
            "gpt-5.5", "gpt-5.4", "gpt-5.3-codex", "gemini-3.1-pro", "gemini-3.5-flash",
            "glm-5.3", "glm-5.2", "hy3", "kimi-k3", "kimi-k2.6", "minimax-m3"
        )
        val names = arrayOf(
            "Default", "Fast", "Balanced", "Primary", "Deep",
            "GPT-5.5", "GPT-5.4", "GPT-5.3-Codex", "Gemini-3.1-Pro", "Gemini-3.5-Flash",
            "GLM-5.3", "GLM-5.2", "Hy3", "Kimi-K3", "Kimi-K2.6", "MiniMax-M3"
        )
        for (i in ids.indices) if (ids[i] == model) return names[i]
        return model
    }
}