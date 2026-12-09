package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import java.util.regex.Pattern

/**
 * Anthropic Messages 形状兼容性收口：当部分中继/官方端点因 `messages[i].role == "system"`
 * 拒绝请求（返回 `messages.N.role` 或 `messages[N]` 且该下标确认为 `system`）时，
 * 仅将该类内联 `system` 消息安全折叠到顶层 `system` 字段并允许单次重放。
 */
internal object AnthropicShapesPolicy {
    private val INDEXED_MESSAGE_ERR =
        Pattern.compile("\\bmessages(?:\\.(\\d+)|\\[(\\d+)\\])(?:\\.role\\b|:)")

    @JvmStatic
    fun collapseSystemOnRefusal(anth: JSONObject?, status: Int, errBody: String?): JSONObject? {
        if (anth == null || (status != 400 && status != 422) || errBody.isNullOrEmpty()) return null
        val messages = anth.optJSONArray("messages") ?: return null
        if (messages.length() == 0) return null

        val idx = refusedMessageIndex(ContextLimitRetry.extractErrorText(errBody)) ?: return null
        if (idx < 0 || idx >= messages.length()) return null
        val badMsg = messages.optJSONObject(idx) ?: return null
        if ("system" != badMsg.optString("role", "")) return null

        return try {
            val next = JSONObject(anth.toString())
            val nextMessages = next.optJSONArray("messages") ?: return null
            val keptMessages = JSONArray()
            val foldedBlocks = ArrayList<JSONObject>()
            val topSystem = next.opt("system")
            if (topSystem != null && topSystem !== JSONObject.NULL &&
                topSystem !is String && topSystem !is JSONArray
            ) return null

            for (i in 0 until nextMessages.length()) {
                val m = nextMessages.optJSONObject(i) ?: return null
                if ("system" == m.optString("role", "")) {
                    if (!collectSystemContent(m.opt("content"), foldedBlocks)) return null
                    continue
                }
                keptMessages.put(m)
            }
            if (keptMessages.length() == 0) return null

            next.put("messages", keptMessages)
            mergeTopSystem(next, foldedBlocks)
            next
        } catch (ignored: Exception) {
            null
        }
    }

    private fun refusedMessageIndex(errBody: String): Int? {
        val m = INDEXED_MESSAGE_ERR.matcher(errBody)
        if (!m.find()) return null
        val num = m.group(1) ?: m.group(2)
        if (num.isNullOrEmpty()) return null
        return try {
            num.toInt()
        } catch (ignored: NumberFormatException) {
            null
        }
    }

    private fun collectSystemContent(content: Any?, out: MutableList<JSONObject>): Boolean {
        if (content is String) {
            if (content.trim().isNotEmpty()) {
                out.add(JSONObject().put("type", "text").put("text", content))
            }
            return true
        }
        if (content is JSONArray) {
            for (i in 0 until content.length()) {
                val b = content.optJSONObject(i) ?: return false
                if ("text" != b.optString("type") || b.opt("text") !is String) return false
                out.add(b)
            }
            return true
        }
        return false
    }

    private fun mergeTopSystem(body: JSONObject, foldedBlocks: List<JSONObject>) {
        if (foldedBlocks.isEmpty()) return
        val existing = body.opt("system")
        var plainOnly = existing !is JSONArray
        if (plainOnly) {
            for (b in foldedBlocks) {
                if ("text" != b.optString("type", "") || b.length() != 2) {
                    plainOnly = false
                    break
                }
            }
        }
        if (plainOnly) {
            val sb = StringBuilder()
            if (existing is String && existing.isNotEmpty()) sb.append(existing)
            for (b in foldedBlocks) {
                val t = b.optString("text", "")
                if (t.isEmpty()) continue
                if (sb.length > 0) sb.append("\n\n")
                sb.append(t)
            }
            if (sb.length > 0) body.put("system", sb.toString())
            return
        }
        val sysArr = JSONArray()
        if (existing is String) {
            if (existing.isNotEmpty()) sysArr.put(JSONObject().put("type", "text").put("text", existing))
        } else if (existing is JSONArray) {
            for (i in 0 until existing.length()) {
                val item = existing.opt(i)
                if (item != null && item !== JSONObject.NULL) sysArr.put(item)
            }
        }
        for (b in foldedBlocks) sysArr.put(b)
        if (sysArr.length() > 0) body.put("system", sysArr)
    }
}