package com.gaeul.allin

import java.util.Locale

/**
 * 原生桥的 HTTP 请求行校验（纯 Java，不依赖 android.*，可直接用 javac/java 隔离验证）。
 *
 * 面板里的 `AllInNative.request/requestAsync/startStream` 会把 JS 传入的 method 与
 * pathAndQuery 直接拼进 raw socket 的请求行：`method + ' ' + path + " HTTP/1.1"`。
 * 只要面板出现一处 XSS（账号昵称、模型名、用户自己填的 baseUrl 都曾被拼进 innerHTML），
 * 注入脚本就能构造 `"/api/x HTTP/1.1\r\nX-...: ..."` 或绝对 URI 形式的 request-target，
 * 污染发往本机网关的请求行/头，甚至借绝对 URI 绕过按路径判断的网关策略。
 *
 * 这里只做请求行必需的最小校验，保持与真实面板兼容：
 * - method：缺省/空串按 GET（沿用旧行为）；大小写不敏感；只允许标准方法白名单。
 * - pathAndQuery：允许 null/空串（按 "/" 处理）与旧行为里的相对路径（补前导 "/"）；
 *   必须是可见 ASCII、无空白/控制字符/反斜杠/片段标识符；禁止绝对 URI 与 "//" 协议相对形式；
 *   路径部分额外拒绝百分号编码的 CR/LF/NUL（查询串是数据，允许编码后的换行，避免误伤
 *   baseUrl 之类的用户输入）。
 * - 长度：method 上限 [MAX_METHOD_LENGTH]，pathAndQuery 上限 [MAX_PATH_LENGTH]。
 */
class BridgeRequestValidator private constructor() {

    /** 校验并归一化后的请求行目标。 */
    class Request internal constructor(
        @JvmField val method: String,
        @JvmField val pathAndQuery: String
    ) {
        override fun toString(): String = "$method $pathAndQuery"
    }

    companion object {
        /** HTTP method token 的合理上限；标准方法最长 7（OPTIONS），留余量。 */
        const val MAX_METHOD_LENGTH: Int = 16

        /** 请求行 target 上限；真实面板最长几十字节，8 KiB 足够且能挡住异常长串。 */
        const val MAX_PATH_LENGTH: Int = 8192

        private val ALLOWED_METHODS = arrayOf(
            "GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"
        )

        /**
         * 校验 method 与 pathAndQuery，返回可直接拼请求行的归一化结果。
         *
         * @throws IllegalArgumentException 任一字段非法；调用方应直接拒绝请求，不要退回旧行为
         */
        @JvmStatic
        fun validate(method: String?, pathAndQuery: String?): Request =
            Request(normalizeMethod(method), normalizePath(pathAndQuery))

        @JvmStatic
        fun normalizeMethod(raw: String?): String {
            if (raw == null) return "GET"
            for (i in 0 until raw.length) {
                val c = raw[i]
                if (c.code < 0x20 || c.code == 0x7f) {
                    // 先于 trim 检查：避免 "\r\nGET" 被 trim 成看似合法的 GET 而掩盖注入尝试。
                    throw IllegalArgumentException("method 含控制字符")
                }
            }
            val method = raw.trim().uppercase(Locale.ROOT)
            if (method.isEmpty()) return "GET"
            if (method.length > MAX_METHOD_LENGTH) {
                throw IllegalArgumentException("method 长度异常（上限 $MAX_METHOD_LENGTH 字符）")
            }
            for (i in 0 until method.length) {
                val c = method[i]
                if (c < 'A' || c > 'Z') {
                    throw IllegalArgumentException("method 含非法字符（只允许 A-Z）")
                }
            }
            for (allowed in ALLOWED_METHODS) {
                if (allowed == method) return method
            }
            throw IllegalArgumentException("method 不在白名单")
        }

        @JvmStatic
        fun normalizePath(raw: String?): String {
            if (raw.isNullOrEmpty()) return "/"
            if (raw.length > MAX_PATH_LENGTH) {
                throw IllegalArgumentException("path 长度异常（上限 $MAX_PATH_LENGTH 字符）")
            }
            if (raw.startsWith("//")) {
                throw IllegalArgumentException("path 不允许绝对 URI / 协议相对形式")
            }
            for (i in 0 until raw.length) {
                val c = raw[i]
                if (c == '\r' || c == '\n') {
                    throw IllegalArgumentException("path 含 CRLF")
                }
                if (c.code < 0x20 || c.code == 0x7f) {
                    throw IllegalArgumentException("path 含控制字符")
                }
                if (c == ' ') {
                    throw IllegalArgumentException("path 含空白字符")
                }
                if (c.code > 0x7e) {
                    throw IllegalArgumentException("path 含非 ASCII 字符")
                }
            }

            var path = raw
            if (path[0] != '/') {
                // 兼容旧行为的相对路径补 "/"；但 "scheme:..." 这类绝对 URI 直接拒绝。
                val query = path.indexOf('?')
                val beforeQuery = if (query >= 0) path.substring(0, query) else path
                if (beforeQuery.indexOf(':') >= 0) {
                    throw IllegalArgumentException("path 不允许绝对 URI / scheme")
                }
                path = "/$path"
            }
            val queryStart = path.indexOf('?')
            val pathOnly = if (queryStart >= 0) path.substring(0, queryStart) else path
            if (pathOnly.indexOf("://") >= 0) {
                throw IllegalArgumentException("path 不允许绝对 URI")
            }
            if (pathOnly.indexOf('\\') >= 0) {
                throw IllegalArgumentException("path 不允许反斜杠")
            }
            if (path.indexOf('#') >= 0) {
                throw IllegalArgumentException("path 不允许片段标识符 #")
            }
            if (hasEncodedCrLfOrNul(pathOnly)) {
                throw IllegalArgumentException("path 含编码后的 CRLF/NUL")
            }
            return path
        }

        /** 拒绝 %0d/%0a/%00，避免下游解码后重新变成行终止符。 */
        private fun hasEncodedCrLfOrNul(path: String): Boolean {
            var i = 0
            while (i + 2 < path.length) {
                if (path[i] == '%') {
                    val hi = hexValue(path[i + 1])
                    val lo = hexValue(path[i + 2])
                    if (hi >= 0 && lo >= 0) {
                        val value = (hi shl 4) or lo
                        if (value == 0x0d || value == 0x0a || value == 0x00) return true
                    }
                }
                i++
            }
            return false
        }

        private fun hexValue(c: Char): Int {
            if (c in '0'..'9') return c - '0'
            if (c in 'a'..'f') return c - 'a' + 10
            if (c in 'A'..'F') return c - 'A' + 10
            return -1
        }
    }
}