package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject

import java.util.Arrays
import java.util.HashSet

/** Validates consumed configuration fields while preserving unrelated legacy fields. */
internal object BackupConfigSchema {

    private val PROTOCOLS: Set<String> = HashSet(
        Arrays.asList(
            "openai", "anthropic", "responses", "gemini", "antigravity", "qoder",
            "codex", "copilot", "minimax", "deepseek-web", "cline", "catpaw",
            "trae", "doubao-work"
        )
    )

    @JvmStatic
    @Throws(Exception::class)
    fun validate(root: JSONObject) {
        val server = obj(root, "server", true)!!
        optionalString(server, "authKey")
        optionalString(server, "host")
        if (server.has("port")) integer(server.opt("port"), 1, 65535)

        val providers = arr(root, "providers", true)!!
        val ids = HashSet<String>()
        var i = 0
        while (i < providers.length()) {
            val raw = providers.opt(i)
            if (raw !is JSONObject) bad()
            val p = raw
            val id = p.opt("id")
            if (id !is String || id.trim().isEmpty() || !ids.add(id)) bad()
            if (p.has("protocol")) {
                val proto = p.opt("protocol")
                if (proto !is String || !PROTOCOLS.contains(proto)) bad()
            }
            if (CustomProvider.isCustom(p)) CustomProvider.validate(p)

            val models = arr(p, "models", false)
            val keys = arr(p, "keys", false)
            val accounts = arr(p, "accounts", false)

            if (models != null) {
                var j = 0
                while (j < models.length()) {
                    if (models.opt(j) !is String) bad()
                    j++
                }
            }
            if (accounts != null) {
                var j = 0
                while (j < accounts.length()) {
                    if (accounts.opt(j) !is JSONObject) bad()
                    j++
                }
            }

            if ("trae-cn" == id && "trae" == p.optString("protocol") && accounts != null) {
                val accountIds = HashSet<String>()
                var j = 0
                while (j < accounts.length()) {
                    val a = accounts.getJSONObject(j)
                    if (a.optString("id").isEmpty() || !accountIds.add(a.optString("id")) ||
                        a.optString("generation").isEmpty()
                    ) bad()
                    TraeDevice.validate(a)
                    j++
                }
            }

            if (keys != null) {
                var j = 0
                while (j < keys.length()) {
                    val k = keys.opt(j)
                    if (k is String) {
                        if (k.length > 16384) bad()
                    } else if (k is JSONObject) {
                        val value = k.opt("key")
                        if (value !is String || value.length > 16384) bad()
                        optionalBoolean(k, "off")
                        optionalBoolean(k, "enabled")
                    } else bad()
                    j++
                }
            }
            i++
        }

        val network = obj(root, "network", false)
        if (network != null) NetworkPolicy.parse(network)
        val resilience = obj(root, "resilience", false)
        if (resilience != null) PatiencePolicy.parse(resilience)
        val affinity = obj(root, "affinity", false)
        if (affinity != null) {
            only(affinity, "enabled")
            optionalBoolean(affinity, "enabled")
        }

        val outbound = obj(root, "outbound", false)
        if (outbound != null) {
            if (outbound.length() > 256) bad()
            val it = outbound.keys()
            while (it.hasNext()) {
                val id = it.next()
                if (id.isEmpty() || id.length > 128) bad()
                val domains = obj(outbound, id, true)!!
                only(domains, "credential", "shared")
                for (name in arrayOf("credential", "shared"))
                    if (domains.has(name)) OutboundLimiter.Policy.fromJson(obj(domains, name, true)!!)
            }
        }
    }

    private fun only(o: JSONObject, vararg fields: String) {
        val allowed = HashSet(Arrays.asList(*fields))
        val i = o.keys()
        while (i.hasNext()) if (!allowed.contains(i.next())) bad()
    }

    private fun obj(o: JSONObject, key: String, required: Boolean): JSONObject? {
        val v = o.opt(key)
        if (!o.has(key) && !required) return null
        if (v !is JSONObject) bad()
        return v
    }

    private fun arr(o: JSONObject, key: String, required: Boolean): JSONArray? {
        val v = o.opt(key)
        if (!o.has(key) && !required) return null
        if (v !is JSONArray) bad()
        return v
    }

    private fun optionalString(o: JSONObject, key: String) {
        if (o.has(key) && o.opt(key) !is String) bad()
    }

    private fun optionalBoolean(o: JSONObject, key: String) {
        if (o.has(key) && o.opt(key) !is Boolean) bad()
    }

    private fun integer(v: Any?, min: Int, max: Int) {
        if (v !is Number) bad()
        val d = v.toDouble()
        if (d < min || d > max || d != Math.floor(d)) bad()
    }

    private fun bad(): Nothing = throw IllegalArgumentException("invalid backup configuration")
}