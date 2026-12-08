package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import java.util.regex.Pattern

/** Explicit conversation identities only. Never infer a conversation from a user/IP/prompt. */
internal object ConversationSession {

    private val USER_SESSION = Pattern.compile(
        "^user_.+_session_([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})$"
    )

    private fun safe(raw: Any?): String {
        if (raw !is String) return ""
        val value = raw.trim()
        if (value.isEmpty() || value.length > 512) return ""
        for (c in value) if (c < ' ' || c == '\u007f') return ""
        return value
    }

    private fun header(headers: Map<String, String>?, vararg names: String): String {
        if (headers == null) return ""
        for (name in names) {
            for ((key, raw) in headers) {
                if (name.equals(key, ignoreCase = true)) {
                    val value = safe(raw)
                    if (value.isNotEmpty()) return value
                }
            }
        }
        return ""
    }

    @JvmStatic
    fun header(headers: Map<String, String>?): String = identity(headers, null)

    @JvmStatic
    fun body(body: JSONObject?): String = identity(null, body)

    @JvmStatic
    fun identity(headers: Map<String, String>?, input: JSONObject?): String {
        var session = header(
            headers, "x-magpie-session", "x-claude-code-session-id", "x-session-id", "session_id",
            "x-conversation-id", "x-opencode-session-id", "x-opencode-session",
            "x-session-affinity", "session-id"
        )
        var thread = header(headers, "thread-id", "thread_id", "x-thread-id")
        val agent = header(headers, "x-claude-code-agent-id")

        if (input != null) {
            if (session.isEmpty()) session = safe(input.opt("conversation_id"))
            if (session.isEmpty()) session = safe(input.opt("session_id"))
            if (thread.isEmpty()) thread = safe(input.opt("thread_id"))
        }

        val metadata = input?.optJSONObject("metadata")
        if (metadata != null) {
            if (session.isEmpty()) session = safe(metadata.opt("session_id"))
            if (thread.isEmpty()) thread = safe(metadata.opt("thread_id"))
            val user = safe(metadata.opt("user_id"))
            if ((session.isEmpty() || thread.isEmpty()) && user.startsWith("{")) {
                try {
                    val identity = JSONObject(user)
                    if (session.isEmpty()) session = safe(identity.opt("session_id"))
                    if (thread.isEmpty()) thread = safe(identity.opt("thread_id"))
                } catch (ignored: Exception) { }
            }
            if (session.isEmpty()) {
                val m = USER_SESSION.matcher(user)
                if (m.matches()) session = m.group(1)
            }
        }

        if (session.isEmpty()) session = thread
        if (session.isEmpty()) return ""
        return if (thread.isEmpty() && agent.isEmpty()) session
        else JSONArray().put(session).put(thread).put(agent).toString()
    }
}