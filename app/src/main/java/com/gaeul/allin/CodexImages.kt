package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject

/** ChatGPT subscriptions expose a single drawer independently of the Codex chat catalog. */
internal object CodexImages {
    @JvmField val PROVIDER: String = "codex"
    @JvmField val MODEL: String = "gpt-image-2"
    @JvmField val REF: String = "$PROVIDER/$MODEL"
    @JvmField val ENDPOINT: String = "https://chatgpt.com/backend-api/codex/images/generations"
    @JvmField val MAX_RESPONSE_BYTES: Int = 24 * 1024 * 1024

    private val MODEL_PATTERN = Regex("gpt-image-[a-z0-9][a-z0-9.-]{0,79}")

    @JvmStatic
    fun matches(value: String): Boolean {
        var model = value.trim()
        if (model.startsWith("$PROVIDER/")) model = model.substring(PROVIDER.length + 1)
        return MODEL_PATTERN.matches(model)
    }

    @JvmStatic
    fun access(account: JSONObject): String {
        val access = account.optString("access").trim()
        return if (access.isEmpty()) account.optString("token").trim() else access
    }

    @JvmStatic
    fun usable(account: JSONObject?, now: Long): Boolean {
        if (account == null || !account.optBoolean("enabled", true) || account.optBoolean("off", false) ||
            !"chatgpt".equals(account.optString("authMode", "chatgpt"), ignoreCase = true)
        ) return false
        val token = access(account)
        val renew = account.optString("refresh").trim().isNotEmpty()
        val expires = account.optLong("expires", 0)
        return !token.startsWith("sk-") && (renew || (token.isNotEmpty() && (expires <= 0 || expires > now)))
    }

    @JvmStatic
    fun pick(provider: JSONObject?, now: Long): JSONObject? {
        if (provider == null || !provider.optBoolean("enabled", true)) return null
        val accounts = provider.optJSONArray("accounts")
        var i = 0
        while (accounts != null && i < accounts.length()) {
            val account = accounts.optJSONObject(i)
            i++
            if (usable(account, now)) return account
        }
        return null
    }

    @JvmStatic
    fun catalogEntry(provider: JSONObject?): JSONObject = JSONObject()
        .put("id", REF)
        .put("name", "GPT Image")
        .put("display_name", "GPT Image")
        .put("provider", PROVIDER)
        .put("providerName", provider?.optString("name", "Codex") ?: "Codex")
        .put("kind", "model")
        .put("media_type", "image")
        .put(
            "modalities",
            JSONObject().put("input", JSONArray().put("text"))
                .put("output", JSONArray().put("image"))
        )

    @JvmStatic
    fun request(input: JSONObject, prompt: String): JSONObject {
        if (prompt.trim().isEmpty()) throw IllegalArgumentException("Image prompt is required")
        val count = input.opt("n")
        var n = 1
        if (count != null && count != JSONObject.NULL) {
            if (count !is Int && count !is Long || (count as Number).toLong() > 4)
                throw IllegalArgumentException("n must be an integer, at most 4")
            n = maxOf(1, (count as Number).toLong()).toInt()
        }
        var model = input.optString("model").trim()
        if (model.startsWith("$PROVIDER/")) model = model.substring(PROVIDER.length + 1)
        val out = JSONObject().put("model", model).put("prompt", prompt).put("n", n)
        for (field in arrayOf("size", "quality", "background", "output_format")) {
            val value = input.opt(field)
            if (value == null || value == JSONObject.NULL) continue
            if (value !is String) throw IllegalArgumentException("$field must be a string")
            if (value.isNotEmpty()) out.put(field, value)
        }
        return out
    }

    @JvmStatic
    fun hasImage(response: JSONObject): Boolean {
        val images = response.optJSONArray("data")
        var i = 0
        while (images != null && i < images.length()) {
            val image = images.optJSONObject(i)
            i++
            if (image == null) continue
            for (field in arrayOf("b64_json", "url")) {
                val value = image.opt(field)
                if (value is String && value.trim().isNotEmpty()) return true
            }
        }
        return false
    }
}