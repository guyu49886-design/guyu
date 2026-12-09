package com.gaeul.allin

import com.gaeul.allin.json.JSONObject
import java.math.BigDecimal
import java.util.LinkedHashMap

/** Reconciles a cumulative account/session bill with a single finished inference. */
internal class TraeSettlement {
    class Reading(
        @JvmField val input: Long,
        @JvmField val output: Long,
        @JvmField val cache: Long,
        @JvmField val credits: BigDecimal?
    )

    internal class Slot {
        var active: Int = 0
        var unsafe: Boolean = false
        var baseline: Reading? = null
    }

    fun interface Reader {
        @Throws(Exception::class)
        fun read(): Reading
    }

    inner class Turn internal constructor(private val slot: Slot) : AutoCloseable {
        private var closed = false
        private var completed = false

        fun finish(usage0: JSONObject?, reader: Reader): JSONObject? {
            val usage = usage0 ?: return null
            synchronized(this@TraeSettlement) {
                if (closed || completed || slot.unsafe) return usage
                completed = true
            }
            val reading: Reading? = try {
                reader.read()
            } catch (unavailable: Exception) {
                null
            }
            synchronized(this@TraeSettlement) {
                if (closed || slot.unsafe) return usage
                val before = slot.baseline
                val input = if (reading == null) -1L else reading.input - (before?.input ?: 0L)
                val output = if (reading == null) -1L else reading.output - (before?.output ?: 0L)
                if (input <= 0 || output < 0 || input != usage.optLong("prompt_tokens", -1L) ||
                    output != usage.optLong("completion_tokens", -1L)
                ) {
                    // An unsettled or ambiguous turn can never be billed as the next turn.
                    slot.unsafe = true
                    return usage
                }
                slot.baseline = reading
                val baselineCache = before?.cache ?: 0L
                val cache = if (baselineCache < 0 || (reading?.cache ?: -1L) < 0) -1L
                else (reading?.cache ?: 0L) - baselineCache
                val enriched = JSONObject(usage.toString())
                val prior = CacheUsage.read(usage)
                if (cache >= 0 && cache <= input &&
                    (prior == null || (prior == 0L && usage.optBoolean("magpie_cache_unknown", false)))
                ) {
                    val details = enriched.optJSONObject("prompt_tokens_details") ?: JSONObject()
                    details.put("cached_tokens", cache)
                    enriched.put("prompt_tokens_details", details)
                    enriched.remove("magpie_cache_unknown")
                }
                val baselineCredits = before?.credits ?: BigDecimal.ZERO
                val credits = reading?.credits
                if (credits != null) {
                    val delta = credits.subtract(baselineCredits)
                    if (delta.signum() >= 0) enriched.put("credits", delta)
                }
                return enriched
            }
        }

        override fun close() {
            synchronized(this@TraeSettlement) {
                if (closed) return
                closed = true
                if (!completed) slot.unsafe = true
                slot.active--
            }
        }
    }

    private val sessions = LinkedHashMap<String, Slot>(16, 0.75f, true)

    @Synchronized
    fun begin(key: String): Turn? {
        var slot = sessions[key]
        if (slot == null) {
            if (sessions.size == MAX_SESSIONS) {
                val it = sessions.values.iterator()
                while (it.hasNext()) {
                    if (it.next().active == 0) {
                        it.remove()
                        break
                    }
                }
                if (sessions.size == MAX_SESSIONS) return null
            }
            slot = Slot()
            sessions[key] = slot
        }
        if (slot.active++ != 0) slot.unsafe = true
        return Turn(slot)
    }

    companion object {
        private const val MAX_SESSIONS = 128

        private fun field(obj: JSONObject, first: String, second: String): Any? {
            val value = obj.opt(first)
            return if (value == null || value === JSONObject.NULL) obj.opt(second) else value
        }

        private fun number(value: Any?): BigDecimal? {
            if (value !is Number && value !is String) return null
            val text = value.toString()
            if (!text.matches(Regex("[0-9]{1,15}(?:[.][0-9]{1,12})?"))) return null
            return BigDecimal(text)
        }

        private fun count(value: Any?): Long {
            val n = number(value) ?: return -1
            return try {
                n.longValueExact()
            } catch (invalid: ArithmeticException) {
                -1
            }
        }

        @JvmStatic
        fun parse(envelope: JSONObject?): Reading? {
            if (envelope == null) return null
            var data = envelope.optJSONObject("data")
            if (data == null) data = envelope
            if ("0" != data.optString("code", envelope.optString("code", "0"))) return null
            val group = field(data, "user_usage_group_by_session", "userUsageGroupBySession")
            val bill = if (group is JSONObject) group else data
            val extra = field(bill, "extra_info", "extraInfo")
            if (extra !is JSONObject) return null
            val input = count(field(extra, "input_token", "inputToken"))
            val output = count(field(extra, "output_token", "outputToken"))
            val cache = count(field(extra, "cache_read_token", "cacheReadToken"))
            if (input < 0 || output < 0 || cache > input || (input == 0L && output == 0L)) return null
            var credits: BigDecimal? = null
            val source = field(bill, "credits_by_source", "creditsBySource")
            if (source is JSONObject && source.length() > 0) {
                var sum: BigDecimal? = BigDecimal.ZERO
                val keys = source.keys()
                while (keys.hasNext()) {
                    val fee = number(source.opt(keys.next()))
                    if (fee == null) {
                        sum = null
                        break
                    }
                    sum = sum!!.add(fee)
                }
                credits = sum
            } else {
                credits = number(field(bill, "credits_float", "creditsFloat"))
                if (credits == null) credits = number(field(bill, "credits_consumed", "consumed_credits"))
            }
            return Reading(input, output, cache, credits)
        }
    }
}