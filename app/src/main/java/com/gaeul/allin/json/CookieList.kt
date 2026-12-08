package com.gaeul.allin.json

/*
Public Domain.
 */

/**
 * Convert a web browser cookie list string to a JSONObject and back.
 */
class CookieList {

    companion object {
        /**
         * Convert a cookie list into a JSONObject. A cookie list is a sequence
         * of name/value pairs. The names are separated from the values by '='.
         * The pairs are separated by ';'. The names and the values
         * will be unescaped, possibly converting '+' and '%' sequences.
         */
        @JvmStatic
        @Throws(JSONException::class)
        fun toJSONObject(string: String): JSONObject {
            val jo = JSONObject()
            val x = JSONTokener(string)
            while (x.more()) {
                val name = Cookie.unescape(x.nextTo('='))
                x.next('=')
                jo.put(name, Cookie.unescape(x.nextTo(';')))
                x.next()
            }
            return jo
        }

        /**
         * Convert a JSONObject into a cookie list. A cookie list is a sequence
         * of name/value pairs. The names are separated from the values by '='.
         * The pairs are separated by ';'. The characters '%', '+', '=', and ';'
         * in the names and values are replaced by "%hh".
         */
        @JvmStatic
        @Throws(JSONException::class)
        fun toString(jo: JSONObject): String {
            var isEndOfPair = false
            val sb = StringBuilder()
            // Don't use the new entrySet API to maintain Android support
            for (key in jo.keySet()) {
                val value = jo.opt(key)
                if (!JSONObject.NULL.equals(value)) {
                    if (isEndOfPair) {
                        sb.append(';')
                    }
                    sb.append(Cookie.escape(key))
                    sb.append("=")
                    sb.append(Cookie.escape(value.toString()))
                    isEndOfPair = true
                }
            }
            return sb.toString()
        }
    }
}