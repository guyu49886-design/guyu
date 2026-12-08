package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import java.util.regex.Pattern

/**
 * The domestic WorkBuddy Claude Messages relay's one recovery: a thinking block whose signature
 * WorkBuddy's own signing did not make is refused (internal code 11159, or 11133 naming
 * `thinking_signature_invalid`); the same history asked again without any thinking block is
 * accepted.
 *
 * Pure transformations: no HTTP, no credentials, no retry state. Every signed thinking block is
 * dropped, because none of them can be told apart from a foreign one before sending; visible text,
 * tool calls, tool results and `redacted_thinking` blocks are kept byte for byte.
 */
object WorkBuddyNativeSignatureRecovery {

    /** The words WorkBuddy uses for a thinking signature it did not make. */
    private val BAD_SIGNATURE: Pattern = Pattern.compile(
        "thinking_signature_invalid|invalid\\s+`?signature`?\\s+in\\s+`?thinking" +
            "|block is bound to a different conversation" +
            "|[\"']internal_code[\"']\\s*:\\s*[\"']?11159(?![0-9])",
        Pattern.CASE_INSENSITIVE
    )

    /**
     * Whether a definitive HTTP refusal is WorkBuddy rejecting a thinking signature. A locally
     * thrown transport failure has no status and is never a signature refusal, so an exchange whose
     * outcome is unknown can never satisfy this.
     */
    @JvmStatic
    fun isSignatureRefusal(status: Int, errorBody: String?): Boolean {
        if (status < 400 || status > 599) return false
        if (errorBody == null || errorBody.isEmpty() || errorBody.length > 1024 * 1024) return false
        return BAD_SIGNATURE.matcher(errorBody).find()
    }

    /**
     * The same Messages body without any `thinking` block, or `null` when there is none to drop.
     * An assistant message left with no content keeps one empty text block, as upstream leaves it.
     */
    @JvmStatic
    fun withoutThinkingBlocks(body: JSONObject?): JSONObject? {
        if (body == null) return null
        val candidate = try {
            JSONObject(body.toString())
        } catch (copyFailure: Exception) {
            return null
        }
        val messages = candidate.optJSONArray("messages")
        var dropped = 0
        var i = 0
        while (messages != null && i < messages.length()) {
            val message = messages.optJSONObject(i)
            i++
            if (message == null || "assistant" != message.optString("role", "")) continue
            val content = message.optJSONArray("content") ?: continue
            val kept = JSONArray()
            var removed = false
            var j = 0
            while (j < content.length()) {
                val part = content.opt(j)
                j++
                val block = part as? JSONObject
                if (block != null && "thinking" == block.optString("type", "")) {
                    removed = true
                    dropped++
                } else {
                    kept.put(part)
                }
            }
            if (!removed) continue
            if (kept.length() == 0) kept.put(JSONObject().put("type", "text").put("text", ""))
            message.put("content", kept)
        }
        return if (dropped == 0) null else candidate
    }
}