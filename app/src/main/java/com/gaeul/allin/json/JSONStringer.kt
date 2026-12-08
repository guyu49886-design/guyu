package com.gaeul.allin.json

/*
Public Domain.
*/

import java.io.StringWriter

/**
 * JSONStringer provides a quick and convenient way of producing JSON text.
 * The texts produced strictly conform to JSON syntax rules. No whitespace is added,
 * so the results are ready for transmission or storage. Each instance of
 * JSONStringer can produce one JSON text.
 */
class JSONStringer : JSONWriter(StringWriter()) {

    /**
     * Return the JSON text, or `null` when the construction was not balanced
     * (the original Java `toString` contract).
     *
     * Kotlin 的 `Any.toString()` 必须返回非空 `String`，因此该可空结果由独立方法承载；
     * [toString] 保持 Kotlin 契约并在可空时回退为空串。
     */
    fun jsonText(): String? =
        if (this.mode == 'd') this.writer.toString() else null

    override fun toString(): String = jsonText() ?: ""
}