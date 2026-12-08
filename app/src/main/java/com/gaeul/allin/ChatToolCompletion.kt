package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import java.util.HashMap

/** Bounded tool-name validation for one Chat choice. Parameter-only deltas are valid. */
internal class ChatToolCompletion {

    private val named: MutableMap<Int, Boolean> = HashMap()

    fun observe(calls: JSONArray?): Boolean {
        var i = 0
        while (calls != null && i < calls.length()) {
            val call = calls.optJSONObject(i) ?: return false
            val index = call.optInt("index", i)
            if (named.size >= 1024 && !named.containsKey(index)) return false
            val hasName = string(call.optJSONObject("function"), "name").trim().isNotEmpty()
            named[index] = hasName || java.lang.Boolean.TRUE == named[index]
            i++
        }
        return true
    }

    fun valid(finish: String?): Boolean =
        ("tool_calls" != finish || named.isNotEmpty()) && !named.containsValue(false)

    companion object {
        @JvmField
        val ERROR: String = "Incomplete upstream tool call: missing function name or tool list"

        @JvmStatic
        fun string(obj: JSONObject?, field: String): String {
            val value = obj?.opt(field)
            return if (value is String) value else ""
        }

        @JvmStatic
        fun mergeIdentity(current: String, fragment: String): String =
            if (current == fragment) current else current + fragment
    }
}