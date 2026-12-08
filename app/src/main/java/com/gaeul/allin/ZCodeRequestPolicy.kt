package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import java.net.URI

/** Conservative fingerprint for official ZCode coding-plan Messages requests. */
internal object ZCodeRequestPolicy {

    /** Normalize Chat roles on a deep copy; native Messages payloads must not use this. */
    @JvmStatic
    @Throws(Exception::class)
    fun chat(input: JSONObject): JSONObject {
        val copy = JSONObject(input.toString())
        val value = copy.opt("messages")
        if (value !is JSONArray) throw IllegalArgumentException("messages must be an array")
        val messages = value
        for (i in 0 until messages.length()) {
            val item = messages.get(i)
            if (item !is JSONObject) throw IllegalArgumentException("messages[$i] must be an object")
            val message = item
            val role = message.opt("role")
            if (role !is String) throw IllegalArgumentException("messages[$i].role must be a supported string")
            when (role) {
                "developer" -> message.put("role", "system")
                "system", "user", "assistant", "tool" -> { }
                else -> throw IllegalArgumentException("messages[$i].role is unsupported")
            }
        }
        return copy
    }

    @JvmStatic
    fun isOfficialMessages(url: String?): Boolean {
        return try {
            val u = URI(url)
            if (!"https".equals(u.scheme, ignoreCase = true) || u.userInfo != null ||
                u.rawQuery != null || u.rawFragment != null ||
                (u.port != -1 && u.port != 443)
            ) return false
            val host = u.host
            if (!"api.z.ai".equals(host, ignoreCase = true) &&
                !"open.bigmodel.cn".equals(host, ignoreCase = true)
            ) return false
            val p = u.rawPath
            "/api/coding/paas/v4/messages" == p || "/api/anthropic/v1/messages" == p
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Caller provides an account-specific stable device and a session derived with ZCodeGift.sessionOf.
     * Existing metadata.user_id (including opaque or null values) and malformed metadata remain untouched.
     * A clone is always returned; native message blocks and signatures are not edited.
     */
    @JvmStatic
    @Throws(Exception::class)
    fun marked(request: JSONObject, device: String?, session: String?): JSONObject {
        val copy = JSONObject(request.toString())
        if (device == null || device.trim().isEmpty() || session == null || session.trim().isEmpty() ||
            copy.optJSONArray("messages") == null
        ) return copy
        val existing = copy.opt("metadata")
        if (copy.has("metadata") && existing !is JSONObject) return copy
        val metadata = if (existing is JSONObject) existing else JSONObject()
        if (metadata.has("user_id")) return copy
        val user = JSONObject()
        user.put("device_id", device)
        user.put("account_uuid", "")
        user.put("session_id", session)
        metadata.put("user_id", user.toString())
        copy.put("metadata", metadata)
        return copy
    }
}