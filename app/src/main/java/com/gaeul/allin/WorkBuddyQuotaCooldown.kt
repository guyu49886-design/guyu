package com.gaeul.allin

import com.gaeul.allin.json.JSONObject
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.LinkedHashMap
import java.util.TimeZone
import java.util.regex.Pattern

/** An explicit WorkBuddy model-window refusal, kept for the life of the gateway. */
internal class WorkBuddyQuotaCooldown {
    private val deadlines = LinkedHashMap<String, Long>()

    @Synchronized
    fun active(key: String, now: Long): Long {
        val reset = deadlines[key] ?: return 0
        if (reset > now) return reset
        deadlines.remove(key)
        return 0
    }

    @Synchronized
    fun observe(key: String, reset: Long, now: Long) {
        if (reset <= now) return
        deadlines.entries.removeIf { it.value <= now }
        if (deadlines.size == MAX_ENTRIES && !deadlines.containsKey(key)) {
            deadlines.remove(deadlines.keys.iterator().next())
        }
        deadlines.merge(key, reset) { a, b -> Math.max(a, b) }
    }

    companion object {
        private const val MODEL = "deepseek-v4.1-flash"
        private const val MAX_WINDOW_MS = 24 * 60 * 60 * 1000L + 5 * 60 * 1000L
        private const val MAX_ENTRIES = 256

        private val RESET: Pattern = Pattern.compile(
            "(?:您的使用量已超出频率限制[，,]\\s*将在\\s*" +
                "|usage exceeds frequency limit,\\s*but don['’]t worry,\\s*your usage will reset at\\s+)" +
                "(\\d{4})-(\\d{2})-(\\d{2})[ T](\\d{2}):(\\d{2}):(\\d{2})\\s*" +
                "(?:UTC|GMT)([+-])(\\d{1,2})(?::?(\\d{2}))?(?![\\w:+-])",
            Pattern.CASE_INSENSITIVE
        )

        @JvmStatic
        fun window(provider: String?, model: String?): String? {
            if ("workbuddy" != provider && "workbuddy-ai" != provider) return null
            return if (MODEL == model || (MODEL + "-sg") == model) MODEL else null
        }

        @JvmStatic
        fun resetAt(status: Int, errorBody: String?, now: Long): Long {
            if (status != 429 || errorBody == null || errorBody.length > 65536) return 0
            val message: String
            try {
                val body = JSONObject(errorBody)
                if (creditExhausted(body) || "11140" == code(body)) return 0
                val error = body.optJSONObject("error")
                var value: Any? = error?.opt("message")
                if (value !is String) value = body.opt("msg")
                if (value !is String) value = body.opt("message")
                if (value !is String) value = body.opt("error")
                if (value !is String) return 0
                message = value
            } catch (invalidJson: Exception) {
                return 0
            }
            val match = RESET.matcher(message)
            if (!match.find()) return 0
            return try {
                val hours = match.group(8).toInt()
                val minutes = match.group(9)?.toInt() ?: 0
                if (minutes > 59 || hours > 14 || (hours == 14 && minutes != 0)) return 0
                val sign = if ("-" == match.group(7)) -1 else 1
                val calendar = GregorianCalendar(TimeZone.getTimeZone("UTC"))
                calendar.clear()
                calendar.isLenient = false
                calendar.set(
                    number(match, 1), number(match, 2) - 1, number(match, 3),
                    number(match, 4), number(match, 5), number(match, 6)
                )
                val reset = calendar.timeInMillis - sign * (hours * 60L + minutes) * 60000L
                if (reset > now && reset - now <= MAX_WINDOW_MS) reset else 0
            } catch (invalidTime: IllegalArgumentException) {
                0
            }
        }

        @JvmStatic
        fun creditExhausted(errorBody: String?): Boolean {
            return try {
                creditExhausted(JSONObject(errorBody))
            } catch (invalidJson: Exception) {
                false
            }
        }

        private fun creditExhausted(body: JSONObject): Boolean {
            val code = code(body)
            return "14018" == code || "credits_exhausted" == code
        }

        private fun code(body: JSONObject): String {
            val error = body.optJSONObject("error")
            return error?.optString("code", body.optString("code", "")) ?: body.optString("code", "")
        }

        private fun number(match: java.util.regex.Matcher, group: Int): Int = match.group(group).toInt()
    }
}