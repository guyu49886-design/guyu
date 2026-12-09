package com.gaeul.allin

import com.gaeul.allin.json.JSONObject
import java.util.Locale
import java.util.regex.Pattern

/**
 * Provider-specific, privacy-safe classification of Cline chat refusals.
 *
 * The order matters: routing rejection -> entitlement -> balance -> signed out -> rate limit.
 * A 403 only becomes 401 when the whole message is the sign-out wording; ordinary permission
 * 403s keep their own category. Phrases match on whole words, codes on exact tokens.
 * Output is always safe self-authored text, never upstream text.
 */
object ClineFailurePolicy {

    /** 上游 index.mjs 的 NOT_SUBSCRIBED：带 ClinePass 的模型而账号没订阅。 */
    private const val NOT_SUBSCRIBED = "the user is not subscribed to required model plan"

    /** 上游 index.mjs 的 NOT_SUBSCRIBED_FORMATTED：同一件事的另一种措辞。 */
    private const val NOT_SUBSCRIBED_FORMATTED =
        "no access to clinepass subscription models yet. subscribe to clinepass"

    /** 整句即登录失效（上游 SIGNED_OUT 的等价式；matches() 自带首尾锚定）。 */
    private val SIGNED_OUT: Pattern = Pattern.compile(
        "(?:unauthorized|invalid[ _]token|sign[ -]?in|not signed in|token (?:expired|invalid|revoked)" +
            "|(?:access |refresh )?token expired)"
    )

    /** 限流或支出上限，按整词匹配。 */
    private val LIMIT: Pattern = Pattern.compile(
        "\\b(?:rate limit|too many requests|quota exceeded|spend limit)\\b"
    )

    /** Cline 拒收客户端自带 providerOptions 路由（2026-11-06 起），整句才认。 */
    private val ROUTING_REJECTION: Pattern = Pattern.compile(
        "(?s)^(?:error\\s+403:\\s*)?client-supplied [\"“]provideroptions[\"”] model routing is not supported\\.?$"
    )

    /** Returns {status, error:{type,code,message}}; never returns upstream text. */
    @JvmStatic
    fun classify(httpStatus: Int, body: String?): JSONObject {
        var status = if (httpStatus in 400..599) httpStatus else 502
        var code = ""
        var message = ""
        try {
            val outer = JSONObject(body ?: "")
            val inner = outer.optJSONObject("error")
            code = inner?.optString("code", "") ?: ""
            if (code.isEmpty()) code = outer.optString("code", "")
            if (code.isEmpty() && inner != null) code = inner.optString("error", "")
            message = if (inner == null) outer.optString("message", "")
            else inner.optString("message", outer.optString("message", ""))
        } catch (ignored: Exception) { }

        code = code.lowercase(Locale.ROOT)
        val low = message.lowercase(Locale.ROOT)
        val whole = low.trim()
        val safe: String
        if (status == 403 && ROUTING_REJECTION.matcher(whole).matches()) {
            safe = "Cline has disabled client-supplied providerOptions model routing; remove providerOptions and retry"
        } else if (code == "entitlement_error" || whole.contains(NOT_SUBSCRIBED) ||
            whole.contains(NOT_SUBSCRIBED_FORMATTED)
        ) {
            // 账号本身没问题，缺的是那份订阅：绝不能报成余额不足或登录失效。
            status = 403
            safe = "该模型需要 ClinePass 订阅"
        } else if (status == 402 || code == "insufficient_credits" ||
            low.contains("insufficient_credits") ||
            (low.contains("insufficient balance") && low.contains("cline credits balance"))
        ) {
            status = 429
            safe = "Cline 账号余额不足，请到 app.cline.bot/credits 充值"
        } else if (status == 401 || (status == 403 && SIGNED_OUT.matcher(whole).matches())) {
            // 上游在这里把"措辞明确的 403"归一成 401：调用方据此重新登录，而普通 403 不会。
            status = 401
            safe = "Cline 登录已失效，请重新登录"
        } else if (status == 429 || code == "spend_limit_exceeded" || LIMIT.matcher(low).find()) {
            status = 429
            safe = "Cline 用量或支出限额已达到"
        } else {
            safe = "Cline 请求失败 (HTTP $status)"
        }

        val result = JSONObject()
        val error = JSONObject()
        try {
            error.put("type", "cline_error")
            error.put("code", status)
            error.put("message", safe)
            result.put("status", status)
            result.put("error", error)
        } catch (impossible: Exception) {
            throw IllegalStateException(impossible)
        }
        return result
    }
}