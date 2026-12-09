package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import java.util.regex.Pattern

/**
 * 尾轮助手预填充（assistant prefill）兼容性退让（对齐 magpie `prefill.go`）：
 * 当来自 Chat / Responses 等非 Anthropic 直传客户端的请求以纯助手消息结尾，且上游明确拒绝
 * assistant prefill / model-turn ending 时，自动补一条最小 user 轮次并允许单次重放；
 * 原生 Anthropic `/v1/messages` 客户端发起的预填充保留原样错误，不替客户端猜测补全。
 */
internal object PrefillCompat {
    const val CONTINUE_TEXT: String = "Continue."
    const val COMPACT_TEXT: String = "Write the summary of the conversation above that the system prompt asks for."

    private val PREFILL_REFUSAL = Pattern.compile(
        "(?i)does not support (?:assistant message )?prefill|requests ending with a model turn are not supported"
    )
    private val COMPACTING_HINT = Pattern.compile(
        "(?i)\\b(compact|compacting|summariz|summary of the conversation)\\b"
    )

    @JvmStatic
    fun isPrefillRefusal(status: Int, errBody: String?): Boolean {
        if (status != 400 && status != 422) return false
        if (errBody.isNullOrEmpty()) return false
        return PREFILL_REFUSAL.matcher(ContextLimitRetry.extractErrorText(errBody)).find()
    }

    /** Chat / translated Anthropic 格式下以非 tool_calls 的 assistant 结尾时补一轮 user。 */
    @JvmStatic
    fun appendContinueIfMessagesRefused(
        payload: JSONObject?,
        status: Int,
        errBody: String?,
        nativeAnthropicClient: Boolean
    ): JSONObject? {
        if (nativeAnthropicClient || payload == null || !isPrefillRefusal(status, errBody)) return null
        val messages = payload.optJSONArray("messages") ?: return null
        if (messages.length() == 0) return null
        val last = messages.optJSONObject(messages.length() - 1) ?: return null
        if ("assistant" != last.optString("role", "")) return null
        if (!isTextPrefill(last)) return null
        return try {
            val next = JSONObject(payload.toString())
            val outMsgs = next.optJSONArray("messages") ?: return null
            val text = if (isCompactingPrompt(next)) COMPACT_TEXT else CONTINUE_TEXT
            outMsgs.put(JSONObject().put("role", "user").put("content", text))
            next
        } catch (ignored: Exception) {
            null
        }
    }

    /** Responses 格式（input 数组以非 function_call 的 assistant 消息结尾）补一轮 user。 */
    @JvmStatic
    fun appendContinueIfResponsesRefused(
        request: JSONObject?,
        status: Int,
        errBody: String?,
        nativeAnthropicClient: Boolean
    ): JSONObject? {
        if (nativeAnthropicClient || request == null || !isPrefillRefusal(status, errBody)) return null
        val rawInput = request.opt("input")
        if (rawInput !is JSONArray) return null
        if (rawInput.length() == 0) return null
        val last = rawInput.optJSONObject(rawInput.length() - 1) ?: return null
        val type = last.optString("type", "")
        if (type.isNotEmpty() && "message" != type) return null
        if ("assistant" != last.optString("role", "") || !isTextPrefill(last)) return null
        return try {
            val next = JSONObject(request.toString())
            val outInput = next.optJSONArray("input") ?: return null
            val text = if (isCompactingResponses(next)) COMPACT_TEXT else CONTINUE_TEXT
            outInput.put(
                JSONObject()
                    .put("type", "message")
                    .put("role", "user")
                    .put("content", JSONArray().put(JSONObject().put("type", "input_text").put("text", text)))
            )
            next
        } catch (ignored: Exception) {
            null
        }
    }

    private fun isTextPrefill(message: JSONObject): Boolean {
        val calls = message.opt("tool_calls")
        if (calls != null && calls !== JSONObject.NULL &&
            (calls !is JSONArray || calls.length() > 0)
        ) return false
        if (message.has("function_call") && !message.isNull("function_call")) return false
        val content = message.opt("content")
        if (content is String) return content.trim().isNotEmpty()
        if (content !is JSONArray) return false
        if (content.length() == 0) return false
        for (i in 0 until content.length()) {
            val block = content.optJSONObject(i) ?: return false
            if (block.opt("text") !is String) return false
            val type = block.optString("type")
            if ("text" != type && "output_text" != type && "input_text" != type) return false
        }
        return true
    }

    private fun isCompactingPrompt(payload: JSONObject): Boolean {
        val sys = payload.opt("system")
        if (sys != null && COMPACTING_HINT.matcher(sys.toString()).find()) return true
        val messages = payload.optJSONArray("messages") ?: return false
        for (i in 0 until messages.length()) {
            val m = messages.optJSONObject(i) ?: continue
            if ("system" == m.optString("role", "") &&
                COMPACTING_HINT.matcher(m.opt("content").toString()).find()
            ) return true
        }
        return false
    }

    private fun isCompactingResponses(request: JSONObject): Boolean {
        val inst = request.opt("instructions")
        if (inst != null && COMPACTING_HINT.matcher(inst.toString()).find()) return true
        val input = request.optJSONArray("input") ?: return false
        for (i in 0 until input.length()) {
            val item = input.optJSONObject(i) ?: continue
            val role = item.optString("role", "")
            if (("system" == role || "developer" == role) &&
                COMPACTING_HINT.matcher(item.opt("content").toString()).find()
            ) return true
        }
        return false
    }
}