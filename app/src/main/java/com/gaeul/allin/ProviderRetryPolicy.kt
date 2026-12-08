package com.gaeul.allin

import java.util.Locale

/** Validates an upstream Retry-After and returns bounded seconds, or null. */
object ProviderRetryPolicy {
    private const val MAX_SECONDS = 6L * 60 * 60

    @JvmStatic
    fun safeRetryAfter(header: String?): String? = safeRetryAfter(header, System.currentTimeMillis())

    @JvmStatic
    fun safeRetryAfter(header: String?, now: Long): String? {
        if (header == null || header.length > 128) return null
        val s = header.trim()
        if (Regex("[0-9]+").matches(s)) {
            return try {
                java.lang.Long.toString(minOf(s.toLong(), MAX_SECONDS))
            } catch (e: NumberFormatException) {
                java.lang.Long.toString(MAX_SECONDS)
            }
        }
        val formats = arrayOf(
            "EEE, dd MMM yyyy HH:mm:ss 'GMT'",
            "EEEE, dd-MMM-yy HH:mm:ss 'GMT'",
            "EEE MMM d HH:mm:ss yyyy"
        )
        for (format in formats) {
            val parser = java.text.SimpleDateFormat(format, Locale.US)
            parser.isLenient = false
            parser.timeZone = java.util.TimeZone.getTimeZone("GMT")
            val pos = java.text.ParsePosition(0)
            val date = parser.parse(s, pos)
            if (date != null && pos.index == s.length) {
                val delta = maxOf(0L, date.time - now)
                val secs = delta / 1000 + if (delta % 1000 == 0L) 0 else 1
                return java.lang.Long.toString(minOf(MAX_SECONDS, secs))
            }
        }
        return null
    }
}