package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import java.util.HashMap
import java.util.LinkedHashMap

/** Public Qoder names from the saved official catalog; upstream keys remain untouched. */
internal class QoderModelIdentity private constructor(provider: JSONObject?) {

    private val names: MutableMap<String, String> = LinkedHashMap()
    private val ids: MutableMap<String, String> = LinkedHashMap()

    init {
        if (provider != null && "qoder" == provider.optString("protocol")) {
            val models = provider.optJSONArray("models")
            var i = 0
            while (models != null && i < models.length()) {
                val key = models.optString(i, "")
                i++
                if (key.isNotEmpty()) names[key] = label(metadata(provider, key), key)
            }
            val counts = HashMap<String, Int>()
            for (name in names.values) counts[name] = counts.getOrDefault(name, 0) + 1
            val raw = names.keys
            val idCounts = HashMap<String, Int>()
            for ((key, name) in names) {
                var id = name
                if (name != key && ((counts[name] ?: 0) > 1 || raw.contains(name))) {
                    id = "$name ($key)"
                    // Reserve all raw keys and all original labels, including ones visited later.
                    if (raw.contains(id) || counts.containsKey(id)) id = key
                }
                ids[key] = id
                idCounts[id] = idCounts.getOrDefault(id, 0) + 1
            }
            // Pathological labels can also collide after disambiguation; never merge routes.
            for ((k, v) in ids) if ((idCounts[v] ?: 0) > 1) ids[k] = k
        }
    }

    fun publicId(raw: String): String = ids[raw] ?: raw

    fun name(raw: String): String = names[raw] ?: raw

    fun upstreamId(requested: String): String {
        // A pre-existing raw route always wins, even when another model's label resembles it.
        if (names.containsKey(requested)) return requested
        for ((k, v) in ids) if (v == requested) return k
        return requested
    }

    companion object {
        @JvmStatic
        fun of(provider: JSONObject?): QoderModelIdentity = QoderModelIdentity(provider)

        /** Canonical reference for existing allow lists and group targets; does not select an account. */
        @JvmStatic
        fun upstreamRef(config: JSONObject?, ref: String?): String? {
            if (ref == null || config == null) return ref
            val slash = ref.indexOf('/')
            if (slash <= 0) return ref
            val providerId = ref.substring(0, slash)
            val providers = config.optJSONArray("providers")
            var i = 0
            while (providers != null && i < providers.length()) {
                val provider = providers.optJSONObject(i)
                i++
                if (provider != null && providerId == provider.optString("id"))
                    return "$providerId/" + of(provider).upstreamId(ref.substring(slash + 1))
            }
            return ref
        }

        private fun metadata(provider: JSONObject, key: String): JSONObject? {
            val all = provider.optJSONObject("modelMeta")
            val meta = all?.optJSONObject(key)
            if (meta != null) return meta
            val accounts = provider.optJSONArray("accounts")
            var i = 0
            while (accounts != null && i < accounts.length()) {
                val account = accounts.optJSONObject(i)
                i++
                if (account == null || !account.optBoolean("enabled", true) || account.optBoolean("off", false) ||
                    "off".equals(account.optString("status"), ignoreCase = true)
                ) continue
                val accountMeta = account.optJSONObject("modelMeta")
                val m = accountMeta?.optJSONObject(key)
                if (m != null && key == m.optString("key")) return m
            }
            return null
        }

        private fun label(meta: JSONObject?, fallback: String): String {
            // Same field priority as dashboard.modelDisplayName; no fixed slot-to-family table.
            for (field in arrayOf("display_name", "displayName", "name")) {
                val value = meta?.opt(field) ?: continue
                if (value !is String) continue
                val text = value.trim()
                if (text.isEmpty() || text.length > 256) continue
                var valid = true
                for (c in text) if (Character.isISOControl(c)) {
                    valid = false
                    break
                }
                if (valid) return text
            }
            return fallback
        }
    }
}