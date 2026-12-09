package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Provider-local ordering. No credentials, network calls, replay decisions or background loops here.
 * References must be stable opaque account/key identities. Unknown is never exhausted.
 * Quota proportions and expiry pressure follow Magpie's usage/pace split; token fallback uses
 * the existing bounded, atomic recent-usage scheduler (including in-flight reservations).
 */
internal class AccountRoutingPolicy {

    private class Reading(val fingerprint: String?, val allowance: JSONObject, val at: Long)

    class Seat(@JvmField val ref: String?, @JvmField val fingerprint: String?)

    private val recent: RecentUsageScheduler
    private val readings = LinkedHashMap<String, Reading>()

    constructor() {
        recent = RecentUsageScheduler()
    }

    constructor(clock: RecentUsageScheduler.Clock) {
        recent = RecentUsageScheduler(clock)
    }

    @Synchronized
    fun observe(seat: Seat, allowance: JSONObject?, now: Long) {
        if (allowance == null) {
            readings.remove(seat.ref)
            return
        }
        if (readings.size >= 512 && !readings.containsKey(seat.ref)) {
            readings.remove(readings.keys.iterator().next())
        }
        readings[seat.ref ?: ""] = Reading(seat.fingerprint, JSONObject(allowance.toString()), now)
    }

    private fun fresh(seat: Seat, now: Long): JSONObject? {
        val r = readings[seat.ref] ?: return null
        if (r.fingerprint != seat.fingerprint || now < r.at || now - r.at > FRESH_MS) return null
        return r.allowance
    }

    /** Atomic reservation also spreads concurrent first requests before any response exists. */
    @Synchronized
    fun select(mode: String?, seats: List<Seat>, model: String?, now: Long): RecentUsageScheduler.Lease? {
        if (seats.isEmpty()) return null
        val all = ArrayList<String>()
        val ranked = ArrayList<String>()
        for (s in seats) all.add(s.ref ?: "")
        if ("pace" == mode) {
            var best = -1.0
            for (s in seats) {
                val p = pressure(fresh(s, now), model, now)
                if (p > best) {
                    best = p
                    ranked.clear()
                }
                if (p >= 0 && p.compareTo(best) == 0) ranked.add(s.ref ?: "")
            }
        }
        if (ranked.isEmpty()) {
            // Compare quotas only when every candidate has a fresh reading in this unit.
            // With incomplete coverage use the same token metric for all candidates.
            var most = -1.0
            var complete = true
            for (s in seats) {
                val n = remainingPercent(fresh(s, now), model, now)
                if (n == null) {
                    complete = false
                    break
                }
                most = Math.max(most, n)
            }
            if (complete) {
                for (s in seats) {
                    val n = remainingPercent(fresh(s, now), model, now)
                    if (n != null && n >= most - 0.5) ranked.add(s.ref ?: "")
                }
            }
        }
        return recent.pickAndReserve(if (ranked.isEmpty()) all else ranked)
    }

    @Synchronized
    fun basis(seats: List<Seat>, model: String?, now: Long, mode: String?): String {
        if ("rotate" == mode) return "requests"
        if ("pace" == mode) {
            for (s in seats) if (pressure(fresh(s, now), model, now) >= 0) return "expiry"
        }
        var all = seats.isNotEmpty()
        for (s in seats) if (remainingPercent(fresh(s, now), model, now) == null) all = false
        return if (all) "allowance" else "recent_tokens"
    }

    companion object {
        @JvmField
        val FRESH_MS: Long = 120000L

        @JvmStatic
        fun valid(mode: String?): Boolean = "rotate" == mode || "usage" == mode || "pace" == mode

        @JvmStatic
        fun mode(provider: JSONObject?): String {
            val m: String = if (provider == null) "rotate" else provider.optString("accountRouting", "rotate")
            return if (valid(m)) m else "rotate"
        }

        private fun nonnegative(value: Any?): Double? {
            if (value !is Number) return null
            val n = value.toDouble()
            return if (n.isFinite() && n >= 0) n else null
        }

        /** Numeric seconds/ms and strictly parsed vendor dates; never a credential expiry. */
        @JvmStatic
        fun time(raw: Any?): Long {
            if (raw is Number) {
                val n = raw.toDouble()
                if (!n.isFinite() || n <= 0 || n > Long.MAX_VALUE / 2.0) return 0
                return if (n < 1e12) (n * 1000).toLong() else n.toLong()
            }
            if (raw !is String) return 0
            val s = raw.trim()
            if (s.length > 64) return 0
            if (s.matches(Regex("[0-9]{10,13}"))) {
                return try {
                    time(java.lang.Long.valueOf(s))
                } catch (e: Exception) {
                    0
                }
            }
            val formats = arrayOf(
                "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
                "yyyy-MM-dd'T'HH:mm:ssXXX",
                "yyyy-MM-dd HH:mm:ss",
                "yyyy-MM-dd"
            )
            for (f in formats) {
                val parser = SimpleDateFormat(f, Locale.US)
                parser.isLenient = false
                parser.timeZone = TimeZone.getTimeZone("GMT+08:00")
                val pos = ParsePosition(0)
                val d = parser.parse(s, pos)
                if (d != null && pos.index == s.length) return d.time
            }
            return 0
        }

        @JvmStatic
        fun remainingPercent(a: JSONObject?, model: String?, now: Long): Double? {
            if (a == null) return null
            val windows = windows(a, model)
            var least: Double? = null
            val whole = nonnegative(a.opt("total"))
            val remaining = nonnegative(a.opt("remaining"))
            if (whole != null && whole > 0 && remaining != null && remaining <= whole) {
                least = 100 * remaining / whole
            }
            var i = 0
            while (windows != null && i < windows.length()) {
                val w = windows.optJSONObject(i, null)
                i++
                if (w == null || w.optBoolean("aside", false) || !applies(w, model)) continue
                val end = time(w.opt("resetAt"))
                if (end > 0 && end <= now) continue
                var n = nonnegative(w.opt("remainingPercent"))
                if (n == null) {
                    val r = nonnegative(w.opt("remaining"))
                    val t = nonnegative(w.opt("total"))
                    if (r != null && t != null && t > 0 && r <= t) n = 100 * r / t
                }
                if (n != null && n <= 100) least = if (least == null) n else Math.min(least, n)
            }
            return least
        }

        private fun applies(w: JSONObject, model: String?): Boolean =
            "model" != w.optString("scope") || model == w.optString("name")

        private fun windows(a: JSONObject, model: String?): JSONArray? {
            val pools = a.optJSONArray("modelPools", null)
            var i = 0
            while (pools != null && i < pools.length()) {
                val p = pools.optJSONObject(i, null)
                i++
                if (p != null && (model ?: "").lowercase(Locale.ROOT)
                        .startsWith(p.optString("name").lowercase(Locale.ROOT))
                ) return p.optJSONArray("windows", null)
            }
            return a.optJSONArray("windows", null)
        }

        /**
         * Largest share lost per hour. A stated expiring amount only counts that amount.
         * Unknown amounts never become a made-up expiry. Resets use the stated remainder.
         */
        @JvmStatic
        fun pressure(a: JSONObject?, model: String?, now: Long): Double {
            if (a == null) return -1.0
            val ws = windows(a, model)
            var best = -1.0
            val whole = nonnegative(a.opt("total"))
            val expiring = nonnegative(a.opt("runsOut"))
            val expiresAt = time(a.opt("runsOutAt"))
            if (whole != null && whole > 0 && expiring != null && expiring > 0 && expiresAt > now) {
                best = Math.min(100.0, 100 * expiring / whole) / Math.max(1.0, (expiresAt - now) / 3600000.0)
            }
            var i = 0
            while (ws != null && i < ws.length()) {
                val w = ws.optJSONObject(i, null)
                i++
                if (w == null || w.optBoolean("aside", false) || !applies(w, model)) continue
                val total = nonnegative(w.opt("total"))
                val left = nonnegative(w.opt("remaining"))
                var pct = nonnegative(w.opt("remainingPercent"))
                if (pct == null && total != null && total > 0 && left != null && left <= total) {
                    pct = 100 * left / total
                }
                if (pct == null || pct > 100 || pct <= 0) continue
                val reset = time(w.opt("resetAt"))
                val expires = time(w.opt("runsOutAt"))
                val amount = nonnegative(w.opt("runsOut"))
                if (expires > now && amount != null && amount > 0 && total != null && total > 0) {
                    val share = Math.min(pct, 100 * amount / total)
                    best = Math.max(best, share / Math.max(1.0, (expires - now) / 3600000.0))
                }
                // A short throughput window is a limit, not expiring credits. Only spend a
                // short one by its reset when the provider actually calls it a daily budget.
                val name = w.optString("name", "").lowercase(Locale.ROOT)
                val throughput = name.contains("hour") || name == "interval" ||
                    name == "primary_window" || name == "five_hour"
                val outlasts = nonnegative(w.opt("outlasts"))
                val resetShare = if (outlasts != null && total != null && total > 0 &&
                    left != null && outlasts <= left
                ) Math.min(pct, 100 * (left - outlasts) / total) else pct
                if (reset > now && !throughput && !(expires == reset && amount != null)) {
                    best = Math.max(best, resetShare / Math.max(1.0, (reset - now) / 3600000.0))
                }
            }
            return best
        }
    }
}
