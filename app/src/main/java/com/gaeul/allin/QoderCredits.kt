package com.gaeul.allin

import com.gaeul.allin.json.JSONObject
import java.math.BigDecimal
import java.math.MathContext

/**
 * Qoder's credits, read from an account's usage envelope as Qoder's own panel counts them.
 *
 * A port of the vendored plugin's `spentOf` (opencode-qoder-auth 0.2.64, index.mjs:2810-2843),
 * which is the only statement the plugin accepts as "this account has none left": the pools
 * Qoder spends one after another (the plan's credits, the account's own add-on credits and, on
 * a team, the organisation's shared add-on credits) must all be used up *together*. A plan used
 * up beside add-on credits is no account used up (magpie-community/plugins#454), and a usage
 * read that cannot be made says nothing.
 *
 * Everything here is a pure function of the envelope it is given: no network, no account state.
 */
class QoderCredits private constructor() {
    companion object {
        /**
         * The pools Qoder spends in turn before an account stops, by the names `parseUsage`
         * gives them. Only these three count together; dedicated packages do not.
         */
        @JvmField
        val TURN_POOLS: Array<String> = arrayOf("Credits", "Add-on credits", "Shared credits")

        /** The envelope's fields for those pools, camel case first as Qoder sends them. */
        private val POOL_FIELDS: Array<Array<String>> = arrayOf(
            arrayOf("userQuota", "user_quota"),
            arrayOf("addOnQuota", "add_on_quota"),
            arrayOf("orgResourcePackage", "org_resource_package")
        )

        /**
         * The credits an envelope says the account has used of what it has ("800 / 800 credits"),
         * and "" when some are left, when it names no pool at all, or when it cannot be read.
         *
         * An empty answer is the *only* answer a caller may treat as unknown; it is never
         * "the account has credits". A free account's pools of 0 have none left either, as Qoder's
         * client counts them, so those read "0 / 0 credits".
         */
        @JvmStatic
        fun spent(envelope: JSONObject?): String {
            if (envelope == null) return ""
            // Qoder and Qoder CN send displayMode "qoder"; an enterprise account sends another,
            // and its usage is not these pools.
            if ("qoder" != envelope.optString("displayMode", "")) return ""
            val usage = envelope.opt("qoderUsage")
            if (usage !is JSONObject) return ""
            var used = 0.0
            var total = 0.0
            var pools = 0
            for (names in POOL_FIELDS) {
                // The plugin reads `u[a] !== undefined ? u[a] : u[b]`: presence decides, not the
                // value. A pool named with null is *present* there, so it takes the null and skips.
                var value: Any? = null
                var present = false
                if (usage.has(names[0])) {
                    present = true
                    value = usage.opt(names[0])
                } else if (usage.has(names[1])) {
                    present = true
                    value = usage.opt(names[1])
                }
                if (!present) continue
                // JSONObject.NULL (and any scalar or array) is not a pool: skipped, and not replaced
                // by the other spelling either.
                if (value !is JSONObject) continue
                var cap = number(opt(value, "total"))
                if (cap == null) cap = number(opt(value, "cap"))
                if (cap == null || cap < 0.0) continue
                val have = cap
                var left = number(opt(value, "used"))
                if (left == null) {
                    val remaining = number(opt(value, "remaining"))
                    if (remaining != null) left = have - remaining
                }
                // A pool that holds credits but says neither how many are used nor how many are
                // left is no statement at all: the whole envelope is unknown then.
                if (have > 0.0 && left == null) return ""
                pools++
                total += have
                used += if (have > 0.0) Math.min(Math.max(left!!, 0.0), have) else 0.0
            }
            if (pools == 0 || used < total) return ""
            return count(used) + " / " + count(total) + " credits"
        }

        /** Whether an envelope says the account has none left. False when it does not say. */
        @JvmStatic
        fun exhausted(envelope: JSONObject?): Boolean = spent(envelope).isNotEmpty()

        /**
         * A pool's own field, or null when it carries none. JSONObject.NULL reads as null here because
         * the inner fields are read with `??` and `typeof … === "number"` in the plugin.
         */
        private fun opt(o: JSONObject?, key: String): Any? {
            if (o == null || !o.has(key) || o.isNull(key)) return null
            return o.opt(key)
        }

        /**
         * The number a pool states, or null when it states none: only a JSON number counts, as the
         * plugin's `typeof p.used === "number"` does, so "800" is not 800 and NaN is nothing.
         */
        private fun number(value: Any?): Double? {
            if (value !is Number) return null
            val n = value.toDouble()
            if (n.isNaN() || n.isInfinite()) return null
            return n
        }

        /**
         * A credit count as the plugin prints it (`gfmt`, index.mjs:2762-2767): plain for the
         * counts an account holds, exponent notation to two digits outside 1e-4..1e6.
         */
        @JvmStatic
        fun count(n: Double): String {
            if (n.isNaN() || n.isInfinite() || n == 0.0) return "0"
            val magnitude = Math.abs(n)
            if (magnitude < 1e-4 || magnitude >= 1e6) {
                val exponent = Math.floor(Math.log10(magnitude)).toInt()
                val mantissa = n / Math.pow(10.0, exponent.toDouble())
                var digits = Math.abs(exponent).toString()
                if (digits.length < 2) digits = "0$digits"
                // log10/pow are not exact (5e-05 / 1e-05 is 5.000000000000001): the mantissa is
                // held to the 15 digits a double carries, which is the shortest form the plugin
                // prints.
                val shown = BigDecimal(mantissa).round(MathContext(15)).stripTrailingZeros().toPlainString()
                return shown + "e" + (if (exponent < 0) "-" else "+") + digits
            }
            if (n == Math.rint(n) && magnitude < 1e15) return n.toLong().toString()
            return shortest(n)
        }

        /** A double in its shortest plain form, as JavaScript's Number#toString gives it. */
        private fun shortest(n: Double): String =
            BigDecimal.valueOf(n).stripTrailingZeros().toPlainString()
    }
}