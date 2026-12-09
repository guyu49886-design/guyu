package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.LinkedHashMap
import java.util.Locale
import java.util.TimeZone

/** Catalog-only aliases of the pinned npm declarations. Never clamps a request. */
internal class UpstreamCatalog private constructor() {

    companion object {
        private fun integer(raw: Any?): Long? {
            if (raw !is Number) return null
            val n = raw.toDouble()
            return if (n.isFinite() && n >= 0 && n == Math.rint(n) && n <= Int.MAX_VALUE) n.toLong() else null
        }

        private fun first(row: JSONObject, vararg names: String): Any? {
            for (name in names) if (row.has(name) && !row.isNull(name)) return row.opt(name)
            return null
        }

        @JvmStatic
        fun metadata(provider: String?, raw: JSONObject): JSONObject {
            val out = JSONObject(raw.toString())
            val limit = raw.optJSONObject("limit", null)
            var context: Any? = null
            var output: Any? = null
            when (provider) {
                "loomy" -> {
                    context = first(raw, "contextWindow", "context_window", "context_length")
                    output = first(raw, "maxOutput", "max_tokens")
                }
                "workbuddy", "workbuddy-ai" -> {
                    context = first(raw, "contextWindow", "maxInputTokens")
                    output = first(raw, "maxOutput", "maxOutputTokens")
                }
                "raccoon" -> {
                    context = first(raw, "contextWindow", "context_window", "context_length")
                    output = first(raw, "maxOutput", "maxTokens", "max_tokens")
                }
                "qoder_cn", "qoder" -> {
                    context = first(raw, "contextWindow", "context_length", "context_window")
                    output = first(raw, "maxOutput", "max_output_tokens", "maxOutputTokens")
                }
            }
            if (context == null && limit != null) context = limit.opt("context")
            if (output == null && limit != null) output = limit.opt("output")
            val c = integer(context)
            val o = integer(output)
            if (c != null) out.put("contextWindow", c)
            if (o != null) out.put("maxOutput", o)
            return out
        }

        /** CLI order plus server-owned custom: models; never adds local URL/key models. */
        @JvmStatic
        @Throws(IOException::class)
        fun workbuddy(data: JSONObject, metadata: JSONObject): List<String> {
            val agents = data.optJSONArray("agents", null)
            val rows = data.optJSONArray("models", null)
            if (agents == null) throw IOException("WorkBuddy missing agents")
            val ids = ArrayList<String>()
            var cli = false
            for (i in 0 until agents.length()) {
                val agent = agents.optJSONObject(i, null) ?: continue
                if ("cli" != agent.optString("name")) continue
                cli = true
                val models = agent.optJSONArray("models", null)
                if (models == null || models.length() == 0) throw IOException("WorkBuddy empty CLI list")
                for (k in 0 until models.length()) {
                    val raw = models.opt(k)
                    if (raw !is String || raw.trim().isEmpty()) throw IOException("WorkBuddy invalid model id")
                    val id = raw.trim()
                    if (!ids.contains(id)) ids.add(id)
                }
            }
            if (!cli || ids.isEmpty()) throw IOException("WorkBuddy no CLI list")
            val byId = LinkedHashMap<String, JSONObject>()
            var i = 0
            while (rows != null && i < rows.length()) {
                val row = rows.optJSONObject(i, null)
                i++
                if (row == null) continue
                val id = row.optString("id", "").trim()
                if (id.isEmpty()) continue
                byId[id] = row
                if (id.startsWith("custom:") && !ids.contains(id)) ids.add(id)
            }
            val staged = JSONObject()
            val firstName = HashMap<String, String>()
            for (id in ids) {
                val row = byId[id] ?: continue
                val copy = metadata("workbuddy", row)
                val name = copy.optString("name", id)
                val previous: String? = firstName[name]
                if (previous == null) {
                    firstName[name] = id
                } else {
                    val suffix = if (id.startsWith("$previous-")) id.substring(previous.length + 1).uppercase(Locale.ROOT) else id
                    copy.put("name", "$name ($suffix)")
                }
                staged.put(id, copy)
            }
            for (key in staged.keys()) {
                metadata.put(key, staged.opt(key))
            }
            return ids
        }

        /**
         * Extracts image generation/edit models from WorkBuddy /v3/config (models[] and
         * modelPromotions[]) and collects all image/video model IDs that must stay excluded from
         * text chat completions.
         */
        @JvmStatic
        fun workbuddyMedia(
            providerId: String?,
            data: JSONObject?,
            imageIds: MutableList<String>?,
            imageMeta: JSONObject?,
            excludedMediaIds: MutableSet<String>?
        ) {
            if (data == null) return
            val rows = data.optJSONArray("models", null)
            val discoveredImages = LinkedHashMap<String, JSONObject>()
            val disabled = HashSet<String>()
            var i = 0
            while (rows != null && i < rows.length()) {
                val row = rows.optJSONObject(i, null)
                i++
                if (row == null) continue
                val id = row.optString("id", "").trim()
                if (id.isEmpty()) continue
                if (row.optBoolean("disabled", false)) disabled.add(id)
                val tags = row.optJSONArray("tags", null)
                val isImage = WorkBuddyImages.hasImageTag(tags) || WorkBuddyImages.isKnownImageModel(id)
                val isVideo = WorkBuddyImages.hasVideoTag(tags) || WorkBuddyImages.isKnownVideoModel(id)
                if (isImage || isVideo) {
                    excludedMediaIds?.add(id)
                }
                if (isImage && !row.optBoolean("disabled", false) && WorkBuddyImages.allowedForProvider(providerId, id)) {
                    val copy = JSONObject(row.toString())
                    copy.put("media_type", "image")
                    val name = copy.optString("name", copy.optString("displayName", copy.optString("display_name", id))).trim()
                    copy.put("name", if (name.isEmpty()) id else name)
                    copy.put("display_name", copy.optString("name", id))
                    discoveredImages[id] = copy
                }
            }
            val promos = data.optJSONArray("modelPromotions", null)
            var p = 0
            while (promos != null && p < promos.length()) {
                val promo = promos.optJSONObject(p, null)
                p++
                if (promo == null) continue
                val id = promo.optString("id", "").trim()
                if (id.isEmpty()) continue
                val tags = promo.optJSONArray("tags", null)
                val isImage = WorkBuddyImages.hasImageTag(tags) || WorkBuddyImages.isKnownImageModel(id)
                val isVideo = WorkBuddyImages.hasVideoTag(tags) || WorkBuddyImages.isKnownVideoModel(id)
                if (isImage || isVideo) {
                    excludedMediaIds?.add(id)
                }
                if (isImage && !disabled.contains(id) && !promo.optBoolean("disabled", false) &&
                    WorkBuddyImages.allowedForProvider(providerId, id) && !discoveredImages.containsKey(id)
                ) {
                    val name = promo.optString("name", id).trim()
                    val copy = JSONObject()
                        .put("id", id)
                        .put("name", if (name.isEmpty()) id else name)
                        .put("display_name", if (name.isEmpty()) id else name)
                        .put("media_type", "image")
                    if (tags != null) copy.put("tags", tags)
                    discoveredImages[id] = copy
                }
            }
            for ((key, value) in discoveredImages) {
                if (disabled.contains(key)) continue
                if (imageIds != null && !imageIds.contains(key)) imageIds.add(key)
                if (imageMeta != null && !imageMeta.has(key)) imageMeta.put(key, value)
            }
            if (imageMeta != null) {
                for (id in disabled) {
                    if (WorkBuddyImages.isKnownImageModel(id) && WorkBuddyImages.allowedForProvider(providerId, id)) {
                        imageMeta.put(id, JSONObject().put("disabled", true).put("media_type", "image"))
                    }
                }
            }
        }

        /** RFC3339 or epoch seconds/milliseconds, as Qoder's pinned when(). */
        @JvmStatic
        fun reset(raw: Any?): String? {
            var t: Long? = if (raw is String) RaccoonAccountService.billTime(raw) else null
            if (t == null) {
                try {
                    if (raw !is Number && raw !is String) return null
                    val s = raw.toString().trim()
                    if (s.isEmpty()) return null
                    var n = s.toDouble()
                    if (!n.isFinite() || n <= 0) return null
                    n = if (n < 1e12) n * 1000 else n
                    if (n > 8640000000000000L) return null
                    t = n.toLong()
                } catch (ignored: Exception) {
                    return null
                }
            }
            val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
            f.timeZone = TimeZone.getTimeZone("UTC")
            return f.format(Date(t))
        }
    }
}
