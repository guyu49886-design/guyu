package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject

/** Preserve native Responses fields; configured transformations must never silently discard them. */
internal object NativeResponsesPolicy {

    class Prepared(@JvmField val body: JSONObject, @JvmField val guard: ContextGuard.Result)

    @JvmStatic
    @Throws(Exception::class)
    fun prepare(
        raw: String,
        session: PrivacyMasker.Session?,
        privacy: PrivacyMasker.Config?,
        middleware: JSONObject?,
        guard: ContextGuard.Config
    ): Prepared {
        val body = JSONObject(raw)
        if (body.opt("model") !is String) throw IllegalArgumentException("Responses model must be a string")
        val clientModel = body.getString("model")
        val provider = if (clientModel.contains("/")) clientModel.substring(0, clientModel.indexOf('/')) else ""
        body.put("model", Middleware.mapModel(clientModel, provider, middleware))
        Middleware.applyParamOverride(body, provider, middleware)
        // Native Responses has instructions, not Chat messages; do not manufacture a projection.
        val prompt = middleware?.optString("systemPrompt", "") ?: ""
        val skip = middleware?.optJSONArray("systemPromptSkipProviders")
        var skipPrompt = false
        if (skip != null) {
            for (i in 0 until skip.length()) if (provider == skip.optString(i)) skipPrompt = true
        }
        if (prompt.trim().isNotEmpty() && !skipPrompt) {
            val old = body.opt("instructions")
            if (old != null && old !== JSONObject.NULL && old !is String) {
                throw IllegalArgumentException("Native instructions cannot be safely transformed")
            }
            val current = old as? String ?: ""
            val mode = middleware?.optString("systemPromptMode", "prepend") ?: "prepend"
            body.put(
                "instructions",
                if ("replace" == mode || current.isEmpty()) prompt
                else if ("append" == mode) "$current\n\n$prompt"
                else "$prompt\n\n$current"
            )
        }
        if (Middleware.thinkTagsEnabled(middleware)) {
            throw IllegalArgumentException("Native Responses cannot safely apply configured think-tag rewriting")
        }
        val limitName = if (body.has("max_completion_tokens")) "max_completion_tokens" else "max_tokens"
        if (body.has(limitName)) {
            val cap = body.optInt(limitName, 0)
            val original = body.optInt("max_output_tokens", 0)
            if (cap > 0 && (original <= 0 || cap < original)) body.put("max_output_tokens", cap)
            body.remove("max_tokens")
            body.remove("max_completion_tokens")
        }
        if (guard.enabled && guard.maxOutputTokens > 0) {
            val original = body.optInt("max_output_tokens", 0)
            if (original <= 0 || original > guard.maxOutputTokens) body.put("max_output_tokens", guard.maxOutputTokens)
        }
        transform(body, session, privacy, middleware, false)
        val guardInput = JSONObject(body.toString())
        if (body.optInt("max_output_tokens", 0) > 0) guardInput.put("max_tokens", body.getInt("max_output_tokens"))
        val checked = ContextGuard.fit(guardInput, guard)
        if (checked.error != null || checked.budgetExceeded || checked.changed) {
            throw IllegalArgumentException("Native Responses exceeds configured context/body budget; request was not sent")
        }
        return Prepared(body, checked)
    }

    @Throws(Exception::class)
    private fun transform(
        value: Any?,
        session: PrivacyMasker.Session?,
        privacy: PrivacyMasker.Config?,
        middleware: JSONObject?,
        protocol: Boolean
    ): Any? {
        if (value is String) {
            val original = value
            val masked = PrivacyMasker.maskText(original, session, privacy)
            val hit = Middleware.hitWord(original, middleware)
            if (hit != null && Middleware.wordGuardBlocks(middleware)) {
                throw IllegalArgumentException("Native Responses rejected by word guard")
            }
            if (protocol && (original != masked || hit != null)) {
                throw IllegalArgumentException("Native Responses protocol field cannot be safely transformed")
            }
            return if (hit != null) Middleware.maskWords(masked, middleware) else masked
        }
        if (value is JSONObject) {
            val names = ArrayList<String>()
            val it = value.keys()
            while (it.hasNext()) names.add(it.next())
            for (k in names) {
                val control = protocol || CONTROL_KEYS.contains(k)
                // Structural objects retain their keys. Sensitive keys cannot be rewritten safely.
                if (PrivacyMasker.checkMatch(k, privacy)) {
                    throw IllegalArgumentException("Native Responses key cannot be safely transformed")
                }
                value.put(k, transform(value.opt(k), session, privacy, middleware, control))
            }
        } else if (value is JSONArray) {
            for (i in 0 until value.length()) {
                value.put(i, transform(value.opt(i), session, privacy, middleware, protocol))
            }
        }
        return value
    }

    private val CONTROL_KEYS = listOf(
        "model", "type", "role", "id", "call_id", "tool_call_id", "name",
        "previous_response_id", "conversation", "encrypted_content", "image_url", "file_id", "url"
    )
}