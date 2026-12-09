package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import java.util.Collections
import java.util.LinkedHashMap
import java.util.Locale
import java.util.regex.Pattern

/** Doubao Work (豆包工作) office-mode model catalog, multipliers, and effort mapping. */
class DoubaoWorkModels private constructor() {

    class RateInfo internal constructor(
        @JvmField val rate: Double?,
        @JvmField val free: Boolean,
        @JvmField val text: String
    )

    class Entry internal constructor(
        @JvmField val id: String,
        @JvmField val name: String,
        @JvmField val key: String,
        @JvmField val itemId: Int,
        @JvmField val modeId: String,
        @JvmField val agentMode: Int,
        @JvmField val extraParams: JSONObject?,
        @JvmField val levels: Map<String, Int>,
        @JvmField val defaultEffort: String,
        @JvmField val contextWindow: Int,
        @JvmField val tag: String,
        @JvmField val rate: Double?,
        @JvmField val free: Boolean,
        @JvmField val rateText: String
    ) {
        @Throws(Exception::class)
        fun toMetaJson(observedAt: Long): JSONObject {
            val out = JSONObject()
            out.put("name", name)
            out.put("displayName", name)
            out.put("key", key)
            out.put("itemId", itemId)
            out.put("modeId", modeId)
            out.put("agentMode", agentMode)
            if (extraParams != null && extraParams.length() > 0) {
                out.put("extraParams", JSONObject(extraParams.toString()))
            }
            if (contextWindow > 0) out.put("contextWindow", contextWindow)
            out.put("multimodal", true)
            val efforts = JSONArray()
            val levelMap = JSONObject()
            for ((k, v) in levels) {
                efforts.put(k)
                levelMap.put(k, v)
            }
            if (efforts.length() > 0) {
                out.put("efforts", efforts)
                out.put("levelMap", levelMap)
            }
            if (defaultEffort.isNotEmpty()) out.put("defaultEffort", defaultEffort)
            if (tag.isNotEmpty()) out.put("tag", tag)
            if (rateText.isNotEmpty()) out.put("rateText", rateText)
            val r = rate
            if (r != null && r.isFinite()) {
                out.put("doubaoRate", r)
                out.put("multiplier", r)
                out.put("free", r == 0.0)
            } else if (free) {
                out.put("doubaoRate", 0.0)
                out.put("multiplier", 0.0)
                out.put("free", true)
            }
            if (observedAt > 0) out.put("catalogObservedAt", observedAt)
            return ModelBillingMetadata.normalize(PROVIDER_ID, out)
        }

        companion object {
            @JvmStatic
            fun fromMeta(id: String, meta: JSONObject?): Entry? {
                if (meta == null) return null
                val key = meta.optString("key", "").trim()
                if (key.isEmpty()) return null
                val levels = LinkedHashMap<String, Int>()
                val lm = meta.optJSONObject("levelMap", null)
                if (lm != null) {
                    for (k in lm.keys()) {
                        val v = lm.optInt(k, 0)
                        if (v > 0) levels[k] = v
                    }
                }
                if (levels.isEmpty()) {
                    val effs = meta.optJSONArray("efforts", null)
                    if (effs != null) {
                        for (i in 0 until effs.length()) {
                            val e = effs.optString(i, "")
                            val v: Int? = EFFORT_LEVELS[e]
                            if (v != null) levels[e] = v
                        }
                    }
                }
                var def = meta.optString("defaultEffort", "")
                if (def.isEmpty() || !levels.containsKey(def)) {
                    def = if (levels.isEmpty()) "" else levels.keys.iterator().next()
                }
                val extra = meta.optJSONObject("extraParams", null)
                val extraCopy = if (extra == null) JSONObject() else JSONObject(extra.toString())
                val ctx = meta.optInt("contextWindow", 256000)
                if (!extraCopy.has("total_window_size") && ctx > 0) {
                    extraCopy.put("total_window_size", ctx.toString())
                }
                if (!extraCopy.has("memory_profile")) {
                    extraCopy.put("memory_profile", if (ctx >= 300000) "300k_230" else "256k")
                }
                val m = meta.opt("multiplier")
                val rate = if (meta.has("multiplier") && m is Number) m.toDouble() else null
                return Entry(
                    id, meta.optString("name", id), key, meta.optInt("itemId", 10001),
                    meta.optString("modeId", "3"), meta.optInt("agentMode", 1), extraCopy, levels, def, ctx,
                    meta.optString("tag", ""), rate, meta.optBoolean("free", false), meta.optString("rateText", "")
                )
            }
        }
    }

    class Selected internal constructor(
        @JvmField val entry: Entry,
        @JvmField val effort: String,
        @JvmField val level: Int
    )

    companion object {
        const val PROVIDER_ID: String = "doubao-work"
        private const val LIMIT = 256

        private val RATE_X = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*[xX×]")
        private val RATE_BEI = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*倍")
        private val DATE_SUFFIX = Pattern.compile("-(261017|261111|260813|261010|\\d{6})$")

        @JvmField
        val EFFORT_NAMES: Map<Int, String>

        @JvmField
        val EFFORT_LEVELS: Map<String, Int>

        private val STABLE_IDS: Map<String, String>

        init {
            val names = LinkedHashMap<Int, String>()
            names[3] = "low"
            names[4] = "medium"
            names[5] = "high"
            names[6] = "xhigh"
            names[7] = "max"
            names[8] = "auto"
            EFFORT_NAMES = Collections.unmodifiableMap(names)
            val levels = LinkedHashMap<String, Int>()
            for ((k, v) in names) levels[v] = k
            EFFORT_LEVELS = Collections.unmodifiableMap(levels)

            val m = HashMap<String, String>()
            m["person-qwen4-max"] = "qwen4-max"
            m["person-qwen-4-max"] = "qwen4-max"
            m["person-qwen3-8-max"] = "qwen3-8-max"
            m["person-qwen-3.8-max"] = "qwen3-8-max"
            m["person-qwen3-8-flash"] = "qwen3-8-flash"
            m["person-qwen-3.8-flash"] = "qwen3-8-flash"
            m["person-mimo-v2-6-pro"] = "mimo-v2-6-pro"
            m["person-mimo-v2.6-pro"] = "mimo-v2-6-pro"
            m["person-mimo-v2-6-flash"] = "mimo-v2-6-flash"
            m["person-mimo-v2.6-flash"] = "mimo-v2-6-flash"
            m["person-glm-5-4"] = "glm-5-4"
            m["person-glm-5.4"] = "glm-5-4"
            m["person-glm-5-3"] = "glm-5-3"
            m["person-glm-5.3"] = "glm-5-3"
            m["person-glm-5-3-flash"] = "glm-5-3-flash"
            m["person-glm-5.3-flash"] = "glm-5-3-flash"
            m["person-kimi-k3"] = "kimi-k3"
            m["person-kimi-k3-1-pro"] = "kimi-k3-1-pro"
            m["person-kimi-k3.1-pro"] = "kimi-k3-1-pro"
            m["person-kimi-k3-1-pro-highspeed"] = "kimi-k3-1-pro-highspeed"
            m["person-deepseek-v4-pro-ga"] = "deepseek-v4-pro-ga"
            m["person-deepseek-v4-pro"] = "deepseek-v4-pro"
            m["person-deepseek-v4-1-flash"] = "deepseek-v4-1-flash"
            m["person-deepseek-v4.1-flash"] = "deepseek-v4-1-flash"
            STABLE_IDS = Collections.unmodifiableMap(m)
        }

        @JvmStatic
        fun normalizeFullwidth(raw: String?): String {
            if (raw == null) return ""
            val sb = StringBuilder(raw.length)
            for (c in raw) {
                when {
                    c in '０'..'９' -> sb.append((c.code - 0xfee0).toChar())
                    c == '．' -> sb.append('.')
                    c == 'ｘ' || c == 'Ｘ' -> sb.append('x')
                    else -> sb.append(c)
                }
            }
            return sb.toString().trim()
        }

        @JvmStatic
        fun readRate(tags: JSONArray?): RateInfo {
            if (tags == null) return RateInfo(null, false, "")
            for (i in 0 until tags.length()) {
                val tag = tags.optJSONObject(i, null) ?: continue
                val text = normalizeFullwidth(tag.optString("text", ""))
                if (text.isEmpty()) continue
                val r = rateFromText(text)
                if (r != null) return RateInfo(r, r == 0.0, text)
                if (text.contains("免费")) return RateInfo(null, true, text)
            }
            return RateInfo(null, false, "")
        }

        @JvmStatic
        fun rateFromText(raw: String?): Double? {
            val text = normalizeFullwidth(raw)
            for (p in arrayOf(RATE_X, RATE_BEI)) {
                val m = p.matcher(text)
                if (m.find()) {
                    try {
                        val v = m.group(1).toDouble()
                        if (v.isFinite() && v >= 0) return v
                    } catch (ignored: NumberFormatException) {
                    }
                }
            }
            return null
        }

        @JvmStatic
        fun slugify(name: String?, key: String?): String {
            val k = key?.trim() ?: ""
            if (k.matches(Regex("\\d+"))) {
                val n = k.toInt()
                if (n == 0) return "fast"
                if (n == 3) return "expert"
                if (n == 5) return "pro"
                if (n == 9) return "auto"
                val fromName = (name ?: "").replace(Regex("[^a-zA-Z0-9.]+"), "-")
                    .lowercase(Locale.ROOT).replace(Regex("^-+|-+$"), "")
                return if (fromName.matches(Regex(".*[a-z].*"))) fromName else "mode-$k"
            }
            val bare = DATE_SUFFIX.matcher(k).replaceFirst("")
            STABLE_IDS[bare]?.let { return it }
            STABLE_IDS[k]?.let { return it }
            val fromKey = bare.replaceFirst(Regex("^person-"), "")
            val base = if (fromKey.matches(Regex("(?i)^[a-z0-9-]+$"))) fromKey else (name ?: k)
            return base.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9.]+"), "-").replace(Regex("^-+|-+$"), "")
        }

        private fun toEntry(item: JSONObject?, modeId: String?, modeAgentMode: Int): Entry? {
            if (item == null) return null
            val sub = item.optJSONObject("subscribe_config", null)
            if ((sub != null && sub.optBoolean("need_upgrade", false)) || item.optBoolean("needUpgrade", false)) {
                return null
            }
            val key = item.optString("model_item_key", item.optString("key", "")).trim()
            if (key.isEmpty()) return null
            var modesList = item.optJSONArray("conversation_mode_list", null)
            if (modesList == null) modesList = item.optJSONArray("modes", null)
            if (modesList != null && modesList.length() > 0) {
                var hasOffice = false
                for (i in 0 until modesList.length()) {
                    if ("office" == modesList.optString(i, "")) {
                        hasOffice = true
                        break
                    }
                }
                if (!hasOffice) return null
            }
            val name = item.optString("name", key)
            val id = slugify(name, key)
            if (id.isEmpty()) return null

            val levels = LinkedHashMap<String, Int>()
            val rcfg = item.optJSONObject("reasoning_effort_config", null)
            val optList = rcfg?.optJSONArray("option_list", null)
            if (optList != null) {
                for (i in 0 until optList.length()) {
                    val o = optList.optJSONObject(i, null)
                    val lvl = if (o == null) 0 else o.optInt("level", 0)
                    val eff: String? = EFFORT_NAMES[lvl]
                    if (eff != null && !levels.containsKey(eff)) levels[eff] = lvl
                }
            } else {
                val rawLevels = item.optJSONArray("levels", null)
                if (rawLevels != null) {
                    for (i in 0 until rawLevels.length()) {
                        val lvl = rawLevels.optInt(i, 0)
                        val eff: String? = EFFORT_NAMES[lvl]
                        if (eff != null && !levels.containsKey(eff)) levels[eff] = lvl
                    }
                }
            }
            val rawDef = if (rcfg != null) rcfg.optInt("default_level", 0) else item.optInt("defaultLevel", 0)
            var defEff: String? = EFFORT_NAMES[rawDef]
            if (defEff == null || !levels.containsKey(defEff)) {
                defEff = if (levels.isEmpty()) "" else levels.keys.iterator().next()
            }

            val extra = item.optJSONObject("model_extra_params", null)
            val extraCopy = if (extra == null) JSONObject() else JSONObject(extra.toString())
            var window = parseIntSafe(extraCopy.opt("total_window_size"))
            if (window <= 0) window = parseIntSafe(item.opt("window"))
            if (!extraCopy.has("total_window_size") && window > 0) {
                extraCopy.put("total_window_size", window.toString())
            }
            if (!extraCopy.has("memory_profile")) {
                extraCopy.put("memory_profile", if (window >= 300000) "300k_230" else "256k")
            }

            var tagList = item.optJSONArray("tag_list", null)
            var tag = ""
            if (tagList != null && tagList.length() > 0 && tagList.optJSONObject(0, null) != null) {
                tag = tagList.optJSONObject(0, null)!!.optString("text", "")
            } else {
                tag = item.optString("tag", "")
                if (tag.isNotEmpty()) tagList = JSONArray().put(JSONObject().put("text", tag))
            }
            val rate = readRate(tagList)
            val itemId = item.optInt("item_id", item.optInt("itemId", 0))
            val agentMode = item.optInt("agent_mode", item.optInt("agentMode", modeAgentMode))
            return Entry(
                id, name, key, itemId, modeId ?: "3", agentMode,
                extraCopy, levels, defEff ?: "", Math.max(0, window), tag, rate.rate, rate.free, rate.text
            )
        }

        private fun parseIntSafe(v: Any?): Int {
            if (v is Number) {
                val d = v.toDouble()
                return if (d.isFinite() && d > 0 && d <= Int.MAX_VALUE) d.toInt() else 0
            }
            if (v is String) {
                try {
                    return v.trim().toInt()
                } catch (ignored: NumberFormatException) {
                }
            }
            return 0
        }

        @JvmStatic
        fun parseModels(payload: JSONObject?): MutableMap<String, Entry>? {
            if (payload == null) return null
            var data = payload.optJSONObject("data", null)
            if (data == null) data = payload
            val modeSelect = data.optJSONObject("modeSelectData", null)
            val conf = if (modeSelect != null) modeSelect.optJSONObject("menuConfV2", null) else data.optJSONObject("menuConfV2", null)
            val modeList = conf?.optJSONObject("mode_list", null)
            val modes = modeList?.optJSONArray("item_list", null)
            if (modes == null || modes.length() == 0) return null

            var workMode: JSONObject? = null
            for (i in 0 until Math.min(modes.length(), LIMIT)) {
                val m = modes.optJSONObject(i, null)
                if (m != null && "office" == m.optString("default_conversation_mode", "")) {
                    val ml = m.optJSONObject("model_list", null)
                    val items = ml?.optJSONArray("item_list", null)
                    if (items != null && items.length() > 0) {
                        workMode = m
                        break
                    }
                }
            }
            val selected = workMode ?: return null
            val modeId = selected.optString("mode_id", "3")
            val modeAgent = selected.optInt("agent_mode", 1)
            val items = selected.getJSONObject("model_list").getJSONArray("item_list")
            val out = LinkedHashMap<String, Entry>()
            for (i in 0 until Math.min(items.length(), LIMIT)) {
                val e = toEntry(items.optJSONObject(i, null), modeId, modeAgent)
                if (e != null && !out.containsKey(e.id)) out[e.id] = e
            }
            return if (out.isEmpty()) null else out
        }

        @JvmStatic
        fun parseSsrModels(html: String?): MutableMap<String, Entry>? {
            if (html.isNullOrEmpty()) return null
            val key = "\"modeSelectData\""
            var at = 0
            while (true) {
                val found = html.indexOf(key, at)
                if (found < 0) return null
                at = found + key.length
                var i = at
                while (i < html.length && html[i].isWhitespace()) i++
                if (i >= html.length || html[i] != ':') continue
                i++
                while (i < html.length && html[i].isWhitespace()) i++
                if (i >= html.length || html[i] != '{') continue
                val end = endOfJsonObject(html, i)
                if (end < 0) continue
                try {
                    val obj = JSONObject(html.substring(i, end))
                    val parsed = parseModels(JSONObject().put("modeSelectData", obj))
                    if (parsed != null && parsed.isNotEmpty()) return parsed
                } catch (ignored: Exception) {
                }
            }
        }

        @JvmStatic
        fun endOfJsonObject(source: String, start: Int): Int {
            var depth = 0
            var quoted = false
            var escaped = false
            for (i in start until source.length) {
                val c = source[i]
                if (escaped) {
                    escaped = false
                    continue
                }
                if (quoted && c == '\\') {
                    escaped = true
                    continue
                }
                if (c == '"') {
                    quoted = !quoted
                    continue
                }
                if (quoted) continue
                if (c == '{') {
                    depth++
                } else if (c == '}') {
                    depth--
                    if (depth == 0) return i + 1
                }
            }
            return -1
        }

        @JvmStatic
        fun fallbackModels(): MutableMap<String, Entry> {
            val out = LinkedHashMap<String, Entry>()
            val specs = arrayOf(
                arrayOf("9", "自动", "9", "256000", "3,8,5", "8", "小额免费"),
                arrayOf("seed-lite-7b", "豆包 2.1 Lite", "10001", "256000", "3,4,5", "5", "限时优惠 0.01x"),
                arrayOf("person-deepseek-v4-1-flash-261017", "DeepSeek V4.1 Flash", "10001", "300000", "3,4,5,6,7", "5", "限时优惠 0.01x"),
                arrayOf("person-kimi-k3-1-pro-261111", "Kimi K3.1 Pro", "10001", "300000", "3,4,5,6,7", "5", "0.95x"),
                arrayOf("person-kimi-k3-1-pro-highspeed-261111", "Kimi K3.1 Pro 高速", "10001", "300000", "3,4,5,6,7", "5", "1.44x"),
                arrayOf("person-kimi-k3-261111", "Kimi K3", "10001", "300000", "3,4,5,6,7", "5", "1.48x"),
                arrayOf("person-glm-5-3-261111", "GLM 5.3", "10001", "300000", "3,5,7", "5", "0.80x"),
                arrayOf("person-glm-5-3-flash-261111", "GLM 5.3 Flash", "10001", "300000", "3,5,7", "5", "0.08x"),
                arrayOf("person-deepseek-v4-pro-ga-260813", "DeepSeek V4 Pro", "10001", "300000", "3,4,5,6,7", "5", "0.46x")
            )
            for (s in specs) {
                val item = JSONObject()
                item.put("key", s[0]).put("name", s[1]).put("itemId", s[2].toInt())
                    .put("agentMode", 1).put("window", s[3].toInt())
                    .put("defaultLevel", s[5].toInt()).put("tag", s[6])
                val lvls = JSONArray()
                for (p in s[4].split(",")) lvls.put(p.toInt())
                item.put("levels", lvls)
                val e = toEntry(item, "3", 1)
                if (e != null) out[e.id] = e
            }
            return out
        }

        @JvmStatic
        @SafeVarargs
        fun mergeCatalogs(vararg catalogs: Map<String, Entry>?): MutableMap<String, Entry> {
            val merged = LinkedHashMap<String, Entry>()
            for (one in catalogs) {
                if (one == null) continue
                for ((k, v) in one) {
                    if (!merged.containsKey(k)) merged[k] = v
                }
            }
            return merged
        }

        @JvmStatic
        @Throws(Exception::class)
        fun toCatalogPayload(catalog: Map<String, Entry>?, observedAt: Long): JSONObject {
            val models = JSONArray()
            val modelMeta = JSONObject()
            if (catalog != null) {
                for (e in catalog.values) {
                    models.put(e.id)
                    modelMeta.put(e.id, e.toMetaJson(observedAt))
                }
            }
            return JSONObject().put("models", models).put("modelMeta", modelMeta)
        }

        @JvmStatic
        @Throws(DoubaoWorkAuth.Failure::class)
        fun selectModel(catalog: Map<String, Entry>?, requestedModel: String?, requestedEffort: String?): Selected {
            if (requestedModel == null || requestedModel.trim().isEmpty()) {
                throw DoubaoWorkAuth.Failure(400, "invalid_request", "请求缺少模型名称")
            }
            val clean = requestedModel.trim()
            var entry = catalog?.get(clean)
            if (entry == null && catalog != null && clean.startsWith("doubao-")) {
                entry = catalog[clean.substring("doubao-".length)]
            }
            val found = entry
                ?: throw DoubaoWorkAuth.Failure(404, "unknown_model", "当前豆包工作账号没有模型 $clean，请先同步模型列表")
            var eff = requestedEffort?.trim()?.lowercase(Locale.ROOT) ?: ""
            if (eff.isEmpty() || !found.levels.containsKey(eff)) {
                eff = found.defaultEffort
            }
            val level = if (found.levels.containsKey(eff)) found.levels[eff] ?: 5 else 5
            return Selected(found, eff, level)
        }
    }
}
