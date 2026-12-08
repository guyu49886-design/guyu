package com.gaeul.allin.json

/*
Public Domain.
*/

/**
 * The HTTPTokener extends the JSONTokener to provide additional methods
 * for the parsing of HTTP headers.
 */
class HTTPTokener(string: String?) : JSONTokener(string) {

    /**
     * Get the next token or string. This is used in parsing HTTP headers.
     * @return A String.
     * @throws JSONException if a syntax error occurs
     */
    @Throws(JSONException::class)
    fun nextToken(): String {
        var c: Char
        var q: Char
        val sb = StringBuilder()
        do {
            c = next()
        } while (Character.isWhitespace(c))
        if (c == '"' || c == '\'') {
            q = c
            while (true) {
                c = next()
                if (c < ' ') throw syntaxError("Unterminated string.")
                if (c == q) return sb.toString()
                sb.append(c)
            }
        }
        while (true) {
            if (c.code == 0 || Character.isWhitespace(c)) return sb.toString()
            sb.append(c)
            c = next()
        }
    }
}