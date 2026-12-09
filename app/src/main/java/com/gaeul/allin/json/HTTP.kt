package com.gaeul.allin.json

import java.util.Locale

/*
Public Domain.
*/

/**
 * Convert an HTTP header to a JSONObject and back.
 */
object HTTP {
    /** Carriage return/line feed. */
    const val CRLF: String = "\r\n"

    /**
     * Convert an HTTP header string into a JSONObject. It can be a request
     * header or a response header. A request header will contain
     * `{"Method":"POST","Request-URI":"/","HTTP-Version":"HTTP/1.1"}`.
     * A response header will contain
     * `{"HTTP-Version":"HTTP/1.1","Status-Code":"200","Reason-Phrase":"OK"}`.
     *
     * In addition, the other parameters in the header will be captured, using
     * the HTTP field names as JSON names. It does no further checking or conversion.
     * It does not parse dates. It does not do '%' transforms on URLs.
     *
     * @throws JSONException if a called function fails
     */
    @JvmStatic
    @Throws(JSONException::class)
    fun toJSONObject(string: String): JSONObject {
        val jo = JSONObject()
        val x = HTTPTokener(string)
        val token = x.nextToken()
        if (token.uppercase(Locale.ROOT).startsWith("HTTP")) {
            // Response
            jo.put("HTTP-Version", token)
            jo.put("Status-Code", x.nextToken())
            jo.put("Reason-Phrase", x.nextTo('\u0000'))
            x.next()
        } else {
            // Request
            jo.put("Method", token)
            jo.put("Request-URI", x.nextToken())
            jo.put("HTTP-Version", x.nextToken())
        }
        // Fields
        while (x.more()) {
            val name = x.nextTo(':')
            x.next(':')
            jo.put(name, x.nextTo('\u0000'))
            x.next()
        }
        return jo
    }

    /**
     * Convert a JSONObject into an HTTP header. The result will end with two CRLF pairs.
     *
     * @throws JSONException if the object does not contain enough information.
     */
    @JvmStatic
    @Throws(JSONException::class)
    fun toString(jo: JSONObject): String {
        val sb = StringBuilder()
        if (jo.has("Status-Code") && jo.has("Reason-Phrase")) {
            sb.append(jo.getString("HTTP-Version"))
            sb.append(' ')
            sb.append(jo.getString("Status-Code"))
            sb.append(' ')
            sb.append(jo.getString("Reason-Phrase"))
        } else if (jo.has("Method") && jo.has("Request-URI")) {
            sb.append(jo.getString("Method"))
            sb.append(' ')
            sb.append('"')
            sb.append(jo.getString("Request-URI"))
            sb.append('"')
            sb.append(' ')
            sb.append(jo.getString("HTTP-Version"))
        } else {
            throw JSONException("Not enough material for an HTTP header.")
        }
        sb.append(CRLF)
        for (key in jo.keySet()) {
            val value = jo.optString(key)
            if ("HTTP-Version" != key && "Status-Code" != key &&
                "Reason-Phrase" != key && "Method" != key &&
                "Request-URI" != key && JSONObject.NULL.toString() != value
            ) {
                sb.append(key)
                sb.append(": ")
                sb.append(jo.optString(key))
                sb.append(CRLF)
            }
        }
        sb.append(CRLF)
        return sb.toString()
    }
}