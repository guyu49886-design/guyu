package com.gaeul.allin

/** Strict JSON grammar before com.gaeul.allin.json; protects recursive parser and rejects duplicate keys. */
internal class BoundedStrictJson(private val s: String) {
    private var i = 0
    private var nodes = 0

    fun run() {
        value(0)
        ws()
        if (i != s.length) fail()
    }

    private fun fail(): Nothing = throw IllegalArgumentException("invalid strict JSON")

    private fun ws() {
        while (i < s.length && " \t\r\n".indexOf(s[i]) >= 0) i++
    }

    private fun take(c: Char): Boolean {
        ws()
        if (i < s.length && s[i] == c) {
            i++
            return true
        }
        return false
    }

    private fun value(depth: Int) {
        if (depth > EncryptedConfigBackup.MAX_DEPTH || ++nodes > EncryptedConfigBackup.MAX_NODES) fail()
        ws()
        if (i >= s.length) fail()
        val c = s[i]
        if (c == '"') {
            str()
            return
        }
        if (c == '{') {
            i++
            val keys = HashSet<String>()
            if (take('}')) return
            do {
                ws()
                val key = str()
                if (!keys.add(key) || !take(':')) fail()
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
            while (i < s.length && ",]} \t\r\n".indexOf(s[i]) < 0) i++
            val token = s.substring(start, i)
            if (token != "true" && token != "false" && token != "null" &&
                !Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?").matches(token)
            ) fail()
        }
    }

    private fun str(): String {
        if (i >= s.length || s[i++] != '"') fail()
        val decoded = StringBuilder()
        while (i < s.length) {
            var c = s[i++]
            if (c == '"') return decoded.toString()
            if (c < ' ') fail()
            if (c == '\\') {
                if (i >= s.length) fail()
                c = s[i++]
                if (c == 'u') {
                    if (i + 4 > s.length) fail()
                    var v = 0
                    for (j in 0 until 4) {
                        val n = Character.digit(s[i++], 16)
                        if (n < 0) fail()
                        v = (v shl 4) or n
                    }
                    c = v.toChar()
                } else {
                    val at = "\"\\/bfnrt".indexOf(c)
                    if (at < 0) fail()
                    c = "\"\\/\b\u000c\n\r\t"[at]
                }
            }
            decoded.append(c)
        }
        fail()
    }
}