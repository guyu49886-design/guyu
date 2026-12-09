package com.gaeul.allin

import com.gaeul.allin.json.JSONObject
import java.util.Locale
import java.util.regex.Pattern

/** Extracts only provider-documented model multipliers; never token prices. */
class ModelBillingMetadata private constructor() {

    companion object {
        private val WORK = Pattern.compile("(?i)^\\s*[x×]\\s*(\\d+(?:\\.\\d+)?)\\s*(?:credits)?\\s*$")
        private val LOOMY = Pattern.compile("(?i)\\(\\s*x\\s*(\\d+(?:\\.\\d+)?)\\s*\\)\\s*$")
        private val CAT = Pattern.compile("(?i)^\\s*(?:[x×]\\s*)?(\\d+(?:\\.\\d+)?)(?:\\s*[x×])?\\s*$")

        private fun number(o: Any?, strings: Boolean): Double? {
            if (o !is Number && !(strings && o is String && o.trim().isNotEmpty())) return null
            return try {
                val n = if (o is Number) o.toDouble() else (o as String).trim().toDouble()
                if (n.isFinite() && n >= 0) n else null
            } catch (e: RuntimeException) {
                null
            }
        }

        private fun first(o: JSONObject?, a: String, b: String): Any? {
            if (o == null) return null
            val v = o.opt(a)
            return if (v == null || v === JSONObject.NULL) o.opt(b) else v
        }

        private fun obj(o: Any?): JSONObject? {
            if (o is JSONObject) return o
            if (o is String) {
                try {
                    return JSONObject(o)
                } catch (ignored: Exception) {
                }
            }
            return null
        }

        private fun match(o: Any?, p: Pattern): Double? {
            if (o !is String) return null
            val m = p.matcher(o)
            return if (m.find()) number(m.group(1), true) else null
        }

        /** Deep-copy raw and attach billing when an official model multiplier is present. */
        @JvmStatic
        @Throws(Exception::class)
        fun normalize(provider: String?, raw: JSONObject?): JSONObject {
            val out = if (raw == null) JSONObject() else UpstreamCatalog.metadata(provider, raw)
            if (raw == null || provider == null) return out
            val p = provider.lowercase(Locale.ROOT)
            var rate: Double? = null
            var original: Double? = null
            var source: String? = null
            var schedule: JSONObject? = null
            when (p) {
                "qoder" -> {
                    val price = first(raw, "price_factor", "priceFactor")
                    rate = number(price, false)
                    source = if (raw.has("price_factor")) "price_factor" else "priceFactor"
                    val promo = obj(first(raw, "promotion", "prommotion"))
                    val before = number(first(promo, "before_promotion_price_factor", "beforePromotionPriceFactor"), false)
                    val discount = number(first(promo, "discount_factor", "discountFactor"), false)
                    if (rate != null && promo != null && promo.opt("active") == true && before != null && before > 0) {
                        if (rate == 0.0) {
                            if (discount == null) {
                                rate = null
                            } else {
                                rate = before * discount
                                source = "promotion.discount_factor"
                            }
                        }
                        val r = rate
                        if (r != null && before > r) original = before
                    } else if (rate != null) {
                        val was = number(first(raw, "original_price_factor", "originalPriceFactor"), false)
                        if (was != null && was > rate!!) original = was
                    }
                    // is_free alone is not a numeric multiplier. Invalid explicit prices do not imply free.
                }
                "trae", "trae-cn", "trae-international" -> {
                    val cfg = obj(raw.opt("display_contact_config")) ?: return out
                    val consumption = cfg.optJSONObject("consumption_rate", null)
                    val data = consumption?.optJSONObject("data", null)
                    if (consumption != null && consumption.opt("enable") != false && data != null) {
                        rate = number(data.opt("rate"), true)
                    }
                    source = "display_contact_config.consumption_rate.data.rate"
                    val disc = cfg.optJSONObject("discount", null)
                    val dd = disc?.optJSONObject("data", null)
                    if (disc != null && disc.opt("enable") == true && dd != null) {
                        val after = number(dd.opt("consumption_rate"), true)
                        val before = number(dd.opt("original_consumption_rate"), true)
                        if (after != null) {
                            rate = after
                            source = "display_contact_config.discount.data.consumption_rate"
                        }
                        val r = rate
                        if (before != null && r != null && before > r) original = before
                    }
                    val activity = cfg.optJSONObject("activity_discount", null)
                    val ad = activity?.optJSONObject("data", null)
                    val off = ad?.optJSONObject("off_peak", null)
                    if (activity != null && activity.opt("enable") == true && off != null &&
                        off.optJSONArray("time_windows", null) != null
                    ) {
                        // Persist the official schedule, never freeze the rate observed inside a window.
                        schedule = JSONObject(activity.toString())
                        val base = number(off.opt("before_consumption_rate"), true)
                        if (base != null) {
                            rate = base
                            source = "display_contact_config.activity_discount.data.off_peak.before_consumption_rate"
                            original = null
                        } else {
                            rate = null
                            original = null
                        }
                    }
                }
                "workbuddy", "workbuddy-ai" -> {
                    rate = match(raw.opt("credits"), WORK)
                    source = "credits"
                }
                "raccoon" -> {
                    val base = number(raw.opt("billing_multiplier"), true)
                    val eff = number(raw.opt("billing_effective_multiplier"), true)
                    rate = eff ?: base
                    source = if (eff != null) "billing_effective_multiplier" else "billing_multiplier"
                    if (rate == null) {
                        rate = number(raw.opt("multiplier"), false)
                        source = "saved_catalog.multiplier"
                    }
                    if (eff != null && base != null && base > eff) original = base
                }
                "catpaw" -> {
                    val ext = obj(raw.opt("extendedInfo"))
                    val v = ext?.opt("rateMultiplier")
                    rate = if (v is String) match(v, CAT) else number(v, false)
                    if (v is String && v.trim().matches(Regex("(?i)^[x×].*[x×]$"))) rate = null
                    source = "extendedInfo.rateMultiplier"
                }
                "loomy" -> {
                    rate = match(raw.opt("name"), LOOMY)
                    source = "name"
                    if (rate == null) {
                        rate = match(raw.opt("display_name"), LOOMY)
                        source = "display_name"
                    }
                }
                "copilot", "github-copilot" -> {
                    val pricing = raw.optJSONObject("pricing", null)
                    val premium = pricing?.optJSONObject("premium_requests", null)
                    rate = if (premium == null) null else number(premium.opt("multiplier"), true)
                    source = "pricing.premium_requests.multiplier"
                }
                "doubao-work" -> {
                    rate = number(raw.opt("doubaoRate"), true)
                    source = "doubaoRate"
                    if (rate == null) {
                        rate = number(raw.opt("multiplier"), true)
                        source = "saved_catalog.multiplier"
                    }
                }
                else -> return out
            }

            val previousBilling = raw.optJSONObject("billing", null)
            var observed: Any? = previousBilling?.opt("observedAt")
            if (observed !is Number || !observed.toDouble().isFinite() || observed.toDouble() <= 0) {
                observed = raw.opt("catalogObservedAt")
            }
            if (observed !is Number || !observed.toDouble().isFinite() || observed.toDouble() <= 0) {
                observed = null
            }
            // Normalized fields are owned by this adapter, not inherited from an unrelated source.
            out.remove("billing")
            out.remove("billingSchedule")
            out.remove("multiplier")
            out.remove("free")
            if (schedule != null) {
                out.put(
                    "billingSchedule",
                    JSONObject().put("source", "display_contact_config.activity_discount")
                        .put("activity", schedule)
                )
            }
            val r = rate
            if (r != null && r.isFinite()) {
                val billing = JSONObject().put("kind", "multiplier").put("value", r)
                    .put("source", source).put("scope", "model")
                if (observed != null) billing.put("observedAt", observed)
                else billing.put("sourceObservation", "saved_catalog")
                if (original != null) billing.put("original", original)
                if (schedule != null) billing.put("rateRole", "base")
                out.put("billing", billing)
                if (schedule == null) out.put("multiplier", r).put("free", r == 0.0)
            } else if ("qoder" == p && !raw.has("price_factor") && !raw.has("priceFactor") &&
                first(raw, "is_free", "isFree") == true
            ) {
                out.put("free", true)
            }
            return out
        }
    }
}
