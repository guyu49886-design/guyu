package com.gaeul.allin

import com.gaeul.allin.json.JSONObject
import java.math.BigDecimal

/** Strict structural validation only; never rewrites tool IDs or argument fragments. */
internal object ToolContract {

    @JvmStatic
    fun index(value: Any?): Int {
        if (value !is Number) throw IllegalArgumentException("tool index must be an integer")
        try {
            val index = BigDecimal(value.toString()).intValueExact()
            if (index < 0) throw ArithmeticException()
            return index
        } catch (invalid: RuntimeException) {
            throw IllegalArgumentException("tool index must be a nonnegative integer")
        }
    }

    @JvmStatic
    fun input(text: String?): JSONObject {
        try {
            Syntax(text).run()
            if (text!!.trim().isEmpty() || text.trim()[0] != '{') throw IllegalArgumentException()
            return JSONObject(text)
        } catch (invalid: RuntimeException) {
            throw IllegalArgumentException("tool arguments must be a strict JSON object")
        }
    }

    private class Syntax(private val s: String?) {
        private var i = 0

        init {
            if (s == null) throw IllegalArgumentException()
        }

        fun fail(): Nothing = throw IllegalArgumentException()

        private fun ws() {
            while (i < s!!.length && " \t\r\n".indexOf(s[i]) >= 0) i++
        }

        private fun take(c: Char): Boolean {
            ws()
            if (i < s!!.length && s[i] == c) {
                i++
                return true
            }
            return false
        }

        fun run() {
            value(0)
            ws()
            if (i != s!!.length) fail()
        }

        private fun value(depth: Int) {
            if (depth > 128) fail()
            ws()
            if (i >= s!!.length) fail()
            val c = s[i]
            if (c == '"') {
                str()
                return
            }
            if (c == '{') {
                i++
                if (take('}')) return
                do {
                    ws()
                    str()
                    if (!take(':')) fail()
                    value(depth + 1)
                    if (take('}')) return
                } while (take(','))
                fail()
            } else if (c == '[') {
                i++
                if (take(']')) return
                do {
                    value(depth + 1)
                    if (take(']')) return
                } while (take(','))
                fail()
            } else {
                val start = i
                while (i < s!!.length && ",]} \t\r\n".indexOf(s[i]) < 0) i++
                val token = s.substring(start, i)
                if (token != "true" && token != "false" && token != "null" &&
                    !Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?").matches(token)
                ) fail()
            }
        }

        private fun str() {
            if (i >= s!!.length || s[i++] != '"') fail()
            while (i < s!!.length) {
                val c = s[i++]
                if (c == '"') return
                if (c < ' ') fail()
                if (c == '\\') {
                    if (i >= s!!.length) fail()
                    val esc = s[i++]
                    if (esc == 'u') {
                        var j = 0
                        while (j < 4) {
                            if (i >= s!!.length || "0123456789abcdefABCDEF".indexOf(s[i++]) < 0) fail()
                            j++
                        }
                    } else if ("\"\\/bfnrt".indexOf(esc) < 0) fail()
                }
            }
            fail()
        }
    }
}