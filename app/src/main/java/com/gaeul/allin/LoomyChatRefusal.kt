package com.gaeul.allin

import com.gaeul.allin.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale

/** Loomy 0.1.12 chat refusal policy. Only confirmed business codes prove expiry. */
internal object LoomyChatRefusal {

    @JvmField
    val BODY_LIMIT: Int = 64 * 1024

    @JvmStatic
    fun isJson(contentType: String?): Boolean {
        if (contentType == null) return false
        val type = contentType.lowercase(Locale.ROOT)
        return type.contains("json") && !type.contains("event-stream")
    }

    @JvmStatic
    fun businessCode(body: ByteArray, expectedLength: Long): String {
        if (body.size > BODY_LIMIT || (expectedLength >= 0 && expectedLength != body.size.toLong())) return ""
        return try {
            val text = BoundedResponse.utf8(body)
            BoundedStrictJson(text).run()
            val value = JSONObject(text)
            if (value.has("choices")) return ""
            val code = value.opt("code")
            if (code is String || code is Number) code.toString().trim() else ""
        } catch (invalid: Exception) {
            ""
        }
    }

    @JvmStatic
    fun expired(code: String?): Boolean =
        "020002" == code || "100002" == code

    @JvmStatic
    fun errorDetail(upstreamStatus: Int, code: String): JSONObject {
        val expired = expired(code)
        val message = when {
            expired -> "Loomy 登录态已失效，请重新登录"
            upstreamStatus == 401 || upstreamStatus == 403 -> "Loomy 上游拒绝访问，当前登录状态未确认失效"
            else -> "Loomy 上游返回业务拒绝"
        }
        val detail = JSONObject()
            .put("type", if (expired) "authentication_error" else "upstream_error")
            .put("message", message)
            .put("upstream_status", upstreamStatus)
        if (Regex("[0-9]{1,9}").matches(code)) detail.put("upstream_business_code", code)
        return detail
    }

    @JvmStatic
    @Throws(IOException::class)
    fun readPrefix(input: InputStream): ByteArray {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (bytes.size() <= BODY_LIMIT) {
            val read = input.read(buffer, 0, minOf(buffer.size, BODY_LIMIT + 1 - bytes.size()))
            if (read < 0) break
            if (read > 0) bytes.write(buffer, 0, read)
        }
        return bytes.toByteArray()
    }
}