package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import java.util.regex.Pattern

/** Safe, bounded signature-rejection retry rules for WorkBuddy. */
class WorkBuddySignatureRetryPolicy private constructor() {

    enum class StopReason {
        NOT_SIGNATURE_REJECTION,
        HTTP_STATUS_NOT_RETRYABLE,
        RETRY_DISABLED,
        ALREADY_RETRIED,
        OUTCOME_UNKNOWN,
        ENTERPRISE_SKIPPED,
        PROTECTED_HISTORY,
        RETRY_WOULD_BE_LOSSY,
        NOTHING_SAFE_TO_RETRY
    }

    class Decision internal constructor(
        @JvmField val retry: Boolean,
        /** A deep copy of the retry body when retry=true; otherwise the original body copy. */
        @JvmField val body: JSONObject?,
        @JvmField val reason: StopReason?
    )

    /** Request-scoped one-retry budget; create one session per logical WorkBuddy request. */
    class Session internal constructor(
        private val retryEnabled: Boolean,
        private val enterpriseAccount: Boolean
    ) {
        private var retryCandidateIssued: Boolean = false

        /** Issues at most one retry candidate, even if the caller examines multiple responses. */
        @Synchronized
        fun decide(sent: JSONObject?, status: Int, errorBody: String?, outcomeUnknown: Boolean): Decision {
            val decision = evaluate(
                sent, status, errorBody, retryEnabled, retryCandidateIssued,
                outcomeUnknown, enterpriseAccount
            )
            if (decision.retry) retryCandidateIssued = true
            return decision
        }

        @Synchronized
        fun retryCandidateIssued(): Boolean = retryCandidateIssued
    }

    companion object {
        private val SIGNATURE_REJECTION: Pattern = Pattern.compile(
            "thinking_signature_invalid|invalid\\s+`?signature`?\\s+in\\s+`?thinking|" +
                "block is bound to a different conversation|[\\\"']internal_code[\\\"']\\s*:\\s*[\\\"']?11159(?![0-9])",
            Pattern.CASE_INSENSITIVE
        )

        @JvmStatic
        fun newSession(retryEnabled: Boolean, enterpriseAccount: Boolean): Session =
            Session(retryEnabled, enterpriseAccount)

        /** Retry only a definitive first 400 refusal and only after explicit gateway opt-in. */
        @JvmStatic
        fun decide(
            sent: JSONObject?,
            status: Int,
            errorBody: String?,
            retryEnabled: Boolean,
            alreadyRetried: Boolean,
            outcomeUnknown: Boolean,
            enterpriseAccount: Boolean
        ): Decision = evaluate(sent, status, errorBody, retryEnabled, alreadyRetried, outcomeUnknown, enterpriseAccount)

        private fun evaluate(
            sent: JSONObject?,
            status: Int,
            errorBody: String?,
            retryEnabled: Boolean,
            alreadyRetried: Boolean,
            outcomeUnknown: Boolean,
            enterpriseAccount: Boolean
        ): Decision {
            if (enterpriseAccount) return stop(sent, StopReason.ENTERPRISE_SKIPPED)
            if (outcomeUnknown) return stop(sent, StopReason.OUTCOME_UNKNOWN)
            if (alreadyRetried) return stop(sent, StopReason.ALREADY_RETRIED)
            if (status != 400) return stop(sent, StopReason.HTTP_STATUS_NOT_RETRYABLE)
            if (errorBody == null || !SIGNATURE_REJECTION.matcher(errorBody).find()) {
                return stop(sent, StopReason.NOT_SIGNATURE_REJECTION)
            }
            if (!retryEnabled) return stop(sent, StopReason.RETRY_DISABLED)
            if (containsProtectedHistory(sent)) return stop(sent, StopReason.PROTECTED_HISTORY)
            val candidate = emptyUnsignedThinkingOnly(sent)
                ?: return stop(sent, StopReason.RETRY_WOULD_BE_LOSSY)
            return Decision(true, candidate, null)
        }

        private fun stop(body: JSONObject?, reason: StopReason): Decision =
            Decision(false, body?.let { JSONObject(it.toString()) }, reason)

        /**
         * An empty unsigned thinking block carries no text to preserve. Only that exact
         * shape may be removed. Nonempty reasoning, opaque fields, signed blocks and
         * redacted blocks make the retry lossy or protected and stop it.
         */
        private fun emptyUnsignedThinkingOnly(source: JSONObject?): JSONObject? {
            if (source == null) return null
            val candidate = JSONObject(source.toString())
            val messages = candidate.optJSONArray("messages")
            var changed = false
            if (messages != null) {
                for (i in 0 until messages.length()) {
                    val message = messages.optJSONObject(i) ?: continue
                    if ("assistant" != message.optString("role")) continue
                    val content = message.optJSONArray("content") ?: continue
                    val kept = JSONArray()
                    var removed = false
                    for (j in 0 until content.length()) {
                        val partValue = content.opt(j)
                        val part = partValue as? JSONObject
                        if (part == null || "thinking" != part.optString("type", "")) {
                            kept.put(partValue)
                            continue
                        }
                        if (part.has("signature")) return null
                        if (part.opt("thinking") !is String || part.optString("thinking", "").isNotEmpty() ||
                            part.length() != 2 || !part.has("type") || !part.has("thinking")
                        ) return null
                        removed = true
                    }
                    if (removed) {
                        if (kept.length() == 0) kept.put(JSONObject().put("type", "text").put("text", ""))
                        message.put("content", kept)
                        changed = true
                    }
                }
            }
            return if (changed) candidate else null
        }

        private fun containsProtectedHistory(body: JSONObject?): Boolean {
            val messages = body?.optJSONArray("messages") ?: return false
            for (i in 0 until messages.length()) {
                val message = messages.optJSONObject(i) ?: continue
                if ("assistant" != message.optString("role")) continue
                if (containsProtected(message)) return true
            }
            return false
        }

        private fun containsProtected(value: Any?): Boolean {
            if (value is JSONObject) {
                if (value.has("signature") || "redacted_thinking" == value.optString("type", "")) return true
                val keys = value.keys()
                while (keys.hasNext()) {
                    if (containsProtected(value.opt(keys.next()))) return true
                }
            } else if (value is JSONArray) {
                for (i in 0 until value.length()) {
                    if (containsProtected(value.opt(i))) return true
                }
            }
            return false
        }
    }
}