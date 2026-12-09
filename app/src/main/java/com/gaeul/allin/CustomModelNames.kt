package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/** Public model ids are readable labels; persisted provider ids remain private routing identities. */
internal class CustomModelNames(cfg: JSONObject?) {
    private val byProvider = LinkedHashMap<String, JSONObject>()
    private val inbound = LinkedHashMap<String, String>()
    private val used = HashSet<String>()
    private val exactReserved = HashSet<String>()
    private val unselected = LinkedHashMap<String, String>()
    private val builtinBare = HashSet<String>()
    private val namespaces = HashSet<String>()
    private val providers: JSONArray?

    init {
        namespaces.add("group")
        providers = cfg?.optJSONArray("providers")
        val groups = cfg?.optJSONArray("groups")
        if (groups != null) {
            for (i in 0 until groups.length()) {
                val g = groups.optJSONObject(i)
                if (g != null) exactReserved.add("group/" + g.optString("id"))
            }
        }
        if (providers != null) {
            for (i in 0 until providers.length()) {
                val p = providers.optJSONObject(i) ?: continue
                val id = p.optString("id")
                namespaces.add(id)
                val models = p.optJSONArray("models")
                if (models != null) {
                    for (j in 0 until models.length()) {
                        val m = models.optString(j)
                        exactReserved.add("$id/$m")
                        if (!CustomProvider.isCustom(p)) {
                            used.add(m)
                            builtinBare.add(m)
                        }
                    }
                }
            }
        }
        used.addAll(exactReserved)
        // Existing aliases own their label even when unchecked, preserving history and preventing
        // a later provider from silently taking an old client's previously configured model id.
        if (providers != null) {
            for (i in 0 until providers.length()) {
                val p = providers.optJSONObject(i) ?: continue
                if (!CustomProvider.isCustom(p)) continue
                val aliases = p.optJSONObject("modelAliases")
                val own = if (aliases == null) JSONObject() else JSONObject(aliases.toString())
                byProvider[p.optString("id")] = own
                for (model in own.keySet()) {
                    val raw = own.opt(model)
                    if (raw !is String || !validAlias(raw) || exactReserved.contains(raw)) {
                        throw IllegalArgumentException("自定义模型别名无效或占用了既有调用地址")
                    }
                    val alias = raw
                    val ref = p.optString("id") + "/" + model
                    if (inbound.containsKey(alias) && ref != inbound[alias]) {
                        throw IllegalArgumentException("自定义模型别名重复")
                    }
                    inbound[alias] = ref
                    used.add(alias)
                }
            }
        }
        if (providers != null) {
            for (i in 0 until providers.length()) {
                val p = providers.optJSONObject(i) ?: continue
                if (!CustomProvider.isCustom(p)) continue
                val own = byProvider[p.optString("id")] ?: JSONObject()
                val models = p.optJSONArray("models")
                if (models != null) {
                    for (j in 0 until models.length()) {
                        val model = models.optString(j)
                        if (own.has(model)) continue
                        val slash = model.indexOf('/')
                        val reservedNamespace = slash > 0 && namespaces.contains(model.substring(0, slash))
                        // Do not resemble group/vendor routes: their ingress may run special auth before
                        // generic alias resolution. The upstream model itself still stays byte-for-byte.
                        val readable = if (reservedNamespace) model.replace('/', '~') else model
                        var alias = readable
                        if (used.contains(alias) || reservedNamespace) {
                            val stem = readable + "@" + shortName(p)
                            alias = stem
                            if (used.contains(alias)) alias = stem + "-" + shortHash(p.optString("id"))
                            var k = 2
                            while (used.contains(alias)) {
                                alias = stem + "-" + shortHash(p.optString("id")) + "-" + k
                                k++
                            }
                        }
                        own.put(model, alias)
                        used.add(alias)
                        inbound[alias] = p.optString("id") + "/" + model
                    }
                }
            }
        }
        if (providers != null) {
            for (i in 0 until providers.length()) {
                val p = providers.optJSONObject(i) ?: continue
                if (!CustomProvider.isCustom(p)) continue
                val catalog = p.optJSONArray("catalogModels")
                if (catalog != null) {
                    for (j in 0 until catalog.length()) {
                        val m = catalog.optString(j)
                        val slash = m.indexOf('/')
                        // explicit built-in/legacy routes retain their identity
                        if (slash > 0 && namespaces.contains(m.substring(0, slash))) continue
                        if (!inbound.containsKey(m) && !builtinBare.contains(m)) {
                            unselected.putIfAbsent(m, p.optString("id") + "/" + m)
                        }
                    }
                }
            }
        }
    }

    fun publicId(p: JSONObject, model: String): String {
        val own = byProvider[p.optString("id")]
        return if (own == null) p.optString("id") + "/" + model else own.optString(model, p.optString("id") + "/" + model)
    }

    fun canonical(value: String): String = inbound[value] ?: unselected.getOrDefault(value, value)

    fun persist(cfg: JSONObject) {
        val providers = cfg.optJSONArray("providers") ?: return
        for (i in 0 until providers.length()) {
            val p = providers.optJSONObject(i) ?: continue
            if (!CustomProvider.isCustom(p)) continue
            val own = byProvider[p.optString("id")]
            if (own != null) p.put("modelAliases", JSONObject(own.toString()))
        }
    }

    companion object {
        private fun validAlias(alias: String): Boolean {
            if (alias.isEmpty() || alias.length > 320) return false
            for (c in alias.toCharArray()) if (c.code <= 32 || c.code == 127) return false
            return true
        }

        private fun shortName(p: JSONObject): String {
            var s = p.optString("name").replace(Regex("[^\\p{L}\\p{N}_-]"), "-").replace(Regex("-+"), "-")
            while (s.startsWith("-")) s = s.substring(1)
            while (s.endsWith("-")) s = s.substring(0, s.length - 1)
            if (s.isEmpty()) s = "relay"
            if (s.length > 12) s = s.substring(0, 12)
            return s
        }

        private fun shortHash(value: String): String {
            try {
                val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8))
                val s = StringBuilder()
                for (i in 0 until 4) s.append(String.format(Locale.ROOT, "%02x", bytes[i].toInt() and 255))
                return s.toString()
            } catch (e: Exception) {
                throw IllegalStateException(e)
            }
        }
    }
}