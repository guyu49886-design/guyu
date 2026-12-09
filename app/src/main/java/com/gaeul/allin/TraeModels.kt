package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import java.util.ArrayList
import java.util.LinkedHashMap
import java.util.Locale

/** Read-only account-specific live model catalog. Unknown capabilities are omitted. */
class TraeModels private constructor() {

    private class Entry(@JvmField val fn: String, @JvmField val model: JSONObject)

    companion object {
        private val FUNCTIONS = arrayOf(
            "chat_v3", "solo_work_lite", "solo_agent", "solo_agent_lite", "solo_coder", "builder_v3", "builder"
        )
        private const val LIMIT = 512
        private const val MAX_SUFFIX = "-max"

        // Consumer CN models whose ordinary mode has been observed above the Dev window.
        private val WIDER_CONTEXT: Set<String> = HashSet(
            listOf(
                "deepseek-v4.1-flash", "deepseek-v4-flash", "glm-5.4", "glm-5.3", "glm-5.3-flash",
                "glm-5.3-flashx", "glm-5.2", "doubao-seed-2.1-pro", "doubao-seed-evolving"
            )
        )

        @Throws(Exception::class)
        private fun check(r: JSONObject) {
            val e: JSONObject = r.optJSONObject("error", null) ?: r
            var code = e.optString("code", e.optString("Code", r.optString("code", "")))
            val meta = r.optJSONObject("ResponseMetadata", null)
            val me = meta?.optJSONObject("Error", null)
            if (me != null) code = me.optString("Code", code)
            if ("1001" == code || "401" == code) throw TraeAuth.Failure("http_401")
            if (code.isNotEmpty() && "0" != code) throw TraeAuth.Failure("models_rejected")
        }

        private fun unauthorized(e: Exception): Boolean =
            e is TraeAuth.Failure && "http_401" == e.code

        private fun groups(r: JSONObject): JSONArray? {
            val a = r.optJSONArray("function_configs", null)
            if (a != null) return a
            val data = r.optJSONObject("data", null)
            return data?.optJSONArray("function_configs", null)
        }

        @JvmStatic
        @Throws(Exception::class)
        fun sync(account: JSONObject?, network: NetworkPolicy.Snapshot?, request: RequestContext?): JSONObject {
            var last: Exception? = null
            try {
                val body = JSONObject()
                    .put("functions", JSONArray(FUNCTIONS))
                    .put("agent_type", "")
                    .put("current_config_info", JSONObject().put("config_name", "").put("is_custom_model", false))
                    .put("mode_type", 0)
                    .put("access_type", 0)
                    .put("ab_force_vids", "")
                    .put("ab_autotest_advanced_mode", 0)
                    .put("show_custom_model", true)
                val response = TraeAuth.modelRequest(
                    account, "/api/ide/v1/batch_get_detail_param", body, network, request
                )
                check(response)
                val parsed = parse(response, System.currentTimeMillis())
                if (parsed.getJSONArray("models").length() > 0) return parsed
            } catch (e: Exception) {
                if (unauthorized(e)) throw e
                request?.check()
                last = e
            }
            val all = JSONArray()
            for (fn in FUNCTIONS) {
                try {
                    val b = JSONObject()
                        .put("function", fn)
                        .put("config_names", JSONObject.NULL)
                        .put("need_prompt", false)
                        .put("current_config_info", JSONObject.NULL)
                        .put("poly_prompt", true)
                        .put("mode_type", JSONObject.NULL)
                        .put("agent_type", JSONObject.NULL)
                    val r = TraeAuth.modelRequest(account, "/api/ide/v1/get_detail_param", b, network, request)
                    check(r)
                    var a = r.optJSONArray("config_info_list", null)
                    val data = r.optJSONObject("data", null)
                    if (a == null && data != null) a = data.optJSONArray("config_info_list", null)
                    if (a != null) all.put(JSONObject().put("function", fn).put("config_info_list", a))
                } catch (e: Exception) {
                    if (unauthorized(e)) throw e
                    request?.check()
                    last = e
                }
            }
            if (all.length() == 0) {
                if (last != null) throw last
                throw TraeAuth.Failure("invalid_response")
            }
            val parsed = parse(JSONObject().put("function_configs", all), System.currentTimeMillis())
            if (parsed.getJSONArray("models").length() == 0) throw TraeAuth.Failure("empty_catalog")
            return parsed
        }

        private fun valid(m: JSONObject): Boolean {
            val id = m.optString("config_name")
            val d = m.optJSONObject("display_config", null)
            return id.isNotEmpty() && !id.lowercase(Locale.ROOT).startsWith("custom_model") &&
                (m.optString("usage").isEmpty() || "chat_completion" == m.optString("usage")) &&
                m.opt("config_switch") != false &&
                m.opt("is_custom_model") != true &&
                !(d != null && d.opt("is_custom_model") == true) &&
                m.opt("is_invisible_to_user") != true
        }

        private fun detail(m: JSONObject, suffix: String): JSONObject? {
            val a = m.optJSONArray("model_detail_list", null) ?: return null
            for (i in 0 until Math.min(a.length(), LIMIT)) {
                val d = a.optJSONObject(i, null)
                if (d != null && d.optString("model_name").endsWith(suffix)) return d
            }
            return null
        }

        @Throws(Exception::class)
        private fun metadata(m: JSONObject, fn: String, d: JSONObject?, catalogObservedAt: Long): JSONObject {
            val out = JSONObject().put("function", fn).put("maxSupported", false)
            if (d != null) {
                out.put("modelName", d.optString("model_name"))
                val n = positiveInt(d.opt("max_tokens"))
                if (n > 0) out.put("maxOutput", n)
            }
            val display = m.optJSONObject("display_config", null)
            var multi = m.opt("multimodal")
            if (multi !is Boolean && display != null) multi = display.opt("multimodal")
            if (multi is Boolean) out.put("multimodal", multi)
            val levels = m.optJSONObject("reasoning_effort_config", null)
            if (levels != null) {
                val options = levels.optJSONArray("options", null)
                if (options != null) {
                    val wire = JSONArray()
                    for (i in 0 until Math.min(options.length(), LIMIT)) {
                        val value = options.opt(i)
                        if (value is String && value.trim().isNotEmpty()) wire.put(value)
                    }
                    out.put("levels", wire)
                }
            }
            val ctx = m.optJSONObject("context_window_tokens", null)
            var window = if (ctx == null) 0 else positiveInt(ctx.opt("dev"))
            if (window == 0) {
                val sizes = m.optJSONObject("context_window_size", null)
                var v: Any? = sizes?.opt("max")
                if (v is JSONArray) v = v.opt(0)
                window = positiveInt(v)
            }
            if (window == 0 && ctx != null) window = positiveInt(ctx.opt("max"))
            if (window == 0) window = positiveInt(m.opt("prompt_max_tokens"))
            if (window > 0) out.put("contextWindow", window)
            var name = if (display == null) "" else display.optString("display_name")
            if (name.isEmpty()) name = m.optString("display_name", m.optString("display_model_name"))
            if (name.isNotEmpty()) out.put("displayName", name)
            if (m.has("display_contact_config")) out.put("display_contact_config", m.opt("display_contact_config"))
            if (catalogObservedAt > 0) out.put("catalogObservedAt", catalogObservedAt)
            return ModelBillingMetadata.normalize("trae", out)
        }

        private fun positiveInt(value: Any?): Int {
            if (value !is Number) return 0
            val n = value.toDouble()
            return if (n.isFinite() && n >= 1 && n <= Int.MAX_VALUE && n == Math.rint(n)) n.toInt() else 0
        }

        private fun nameOf(m: JSONObject): String {
            val d = m.optJSONObject("display_config", null)
            var s = if (d == null) "" else d.optString("display_name", "")
            if (s.isEmpty()) s = m.optString("display_name", "")
            if (s.isEmpty()) s = m.optString("display_model_name", "")
            return if (s.isEmpty()) m.optString("config_name", "") else s
        }

        private fun hasLevels(m: JSONObject): Boolean {
            val c = m.optJSONObject("reasoning_effort_config", null)
            val a = c?.optJSONArray("options", null)
            if (a != null) {
                for (i in 0 until Math.min(a.length(), LIMIT)) {
                    val v = a.opt(i)
                    if (v is String && (v == "light" || v == "medium" || v == "high" ||
                        v == "extra_high" || v == "max")
                    ) return true
                }
            }
            return false
        }

        private fun maxDetail(model: JSONObject): JSONObject? {
            val a = model.optJSONArray("model_detail_list", null) ?: return null
            for (i in 0 until Math.min(a.length(), LIMIT)) {
                val d = a.optJSONObject(i, null)
                if (d != null && d.optString("model_name").endsWith("__max")) return d
            }
            return null
        }

        private fun window(model: JSONObject, key: String): Int {
            val w = model.optJSONObject("context_window_tokens", null) ?: return 0
            return positiveInt(w.opt(key))
        }

        @JvmStatic
        @Throws(Exception::class)
        fun parse(batch: JSONObject): JSONObject = parse(batch, 0)

        @JvmStatic
        @Throws(Exception::class)
        fun parse(batch: JSONObject, catalogObservedAt: Long): JSONObject {
            val groups = groups(batch) ?: throw TraeAuth.Failure("invalid_response")
            val entries = ArrayList<Entry>()
            var scanned = 0
            var recognized = false
            for (fn in FUNCTIONS) {
                var g = 0
                while (g < Math.min(groups.length(), LIMIT) && scanned < LIMIT) {
                    val group = groups.optJSONObject(g, null)
                    g++
                    if (group == null || fn != group.optString("function")) continue
                    val a = group.optJSONArray("config_info_list", null)
                        ?: throw TraeAuth.Failure("invalid_response")
                    recognized = true
                    var i = 0
                    while (i < a.length() && scanned < LIMIT) {
                        scanned++
                        val m = a.optJSONObject(i, null)
                        i++
                        if (m != null && valid(m)) entries.add(Entry(fn, m))
                    }
                }
            }
            if (!recognized) throw TraeAuth.Failure("invalid_response")
            val names = LinkedHashMap<String, LinkedHashMap<String, Int>>()
            for (e in entries) {
                val id = e.model.optString("config_name")
                val name = nameOf(e.model)
                val by = names.getOrPut(id) { LinkedHashMap() }
                val n = by[name]
                by[name] = if (n == null) 1 else n + 1
            }
            val agreed = LinkedHashMap<String, String>()
            for ((id, counts) in names) {
                var top = 0
                var best = ""
                var tie = false
                for ((name, count) in counts) {
                    if (count > top) {
                        top = count
                        best = name
                        tie = false
                    } else if (count == top) {
                        tie = true
                    }
                }
                agreed[id] = if (tie) "" else best
            }
            val selected = LinkedHashMap<String, Entry>()
            val scores = LinkedHashMap<String, Int>()
            for (e in entries) {
                val id = e.model.optString("config_name")
                val name = nameOf(e.model)
                var bad = false
                val idNames = names[id]
                if (idNames != null && idNames.size > 1) {
                    for (other in entries) {
                        if (other.fn == e.fn && id != other.model.optString("config_name") &&
                            name == nameOf(other.model)
                        ) {
                            bad = true
                            break
                        }
                    }
                }
                val score = ((if (detail(e.model, "__dev") != null) 2 else 0) + (if (bad) 0 else 1) +
                    (if (name == agreed[id]) 1 else 0)) * 2 + (if (hasLevels(e.model)) 1 else 0)
                val prev = scores[id]
                if (!selected.containsKey(id) || prev == null || score > prev) {
                    selected[id] = e
                    scores[id] = score
                }
            }
            val models = JSONArray()
            val meta = JSONObject()
            for ((id, e) in selected) {
                models.put(id)
                meta.put(id, metadata(e.model, e.fn, detail(e.model, "__dev"), catalogObservedAt))
            }
            for ((id, base) in selected) {
                val alias = id + MAX_SUFFIX
                if (selected.containsKey(alias)) continue
                val siblings = ArrayList<Entry>()
                siblings.add(base)
                for (fn in FUNCTIONS) {
                    var g = 0
                    while (g < Math.min(groups.length(), LIMIT)) {
                        val group = groups.optJSONObject(g, null)
                        g++
                        if (group == null || fn != group.optString("function")) continue
                        val list = group.optJSONArray("config_info_list", null) ?: continue
                        var i = 0
                        while (i < Math.min(list.length(), LIMIT)) {
                            val candidate = list.optJSONObject(i, null)
                            i++
                            if (candidate != null && id == candidate.optString("config_name") && valid(candidate)) {
                                siblings.add(Entry(fn, candidate))
                            }
                        }
                    }
                }
                var maxEntry: Entry? = null
                var maxDetail: JSONObject? = null
                for (sibling in siblings) {
                    val d = maxDetail(sibling.model)
                    if (d != null) {
                        maxEntry = sibling
                        maxDetail = d
                        break
                    }
                }
                val chosen = maxEntry ?: continue
                val windowOrder = ArrayList<Entry>()
                windowOrder.add(chosen)
                for (sibling in siblings) if (sibling !== chosen) windowOrder.add(sibling)
                var maxWindow = 0
                var devWindow = 0
                for (sibling in windowOrder) {
                    if (maxWindow == 0) maxWindow = window(sibling.model, "max")
                    if (devWindow == 0) devWindow = window(sibling.model, "dev")
                }
                if (maxWindow <= devWindow) continue
                val baseMeta = meta.getJSONObject(id)
                if (WIDER_CONTEXT.contains(id.lowercase(Locale.ROOT))) {
                    baseMeta.put("contextWindow", Math.max(baseMeta.optInt("contextWindow"), maxWindow))
                }
                val mm = metadata(base.model, base.fn, maxDetail, catalogObservedAt)
                mm.put("function", chosen.fn).put("base", id).put("maxMode", true)
                    .put("contextWindow", maxWindow).put("maxSupported", true)
                models.put(alias)
                meta.put(alias, mm)
            }
            return JSONObject().put("models", models).put("modelMeta", meta)
        }
    }
}
