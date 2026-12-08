package com.gaeul.allin

import com.gaeul.allin.json.JSONObject
import java.util.Locale

/** A rejection is different from an unknown result after sending. No general inference retry. */
class UpstreamFailure private constructor(
    @JvmField val kind: Kind,
    @JvmField val code: String,
    @JvmField val fallback: Boolean,
    @JvmField val sameCredentialReplay: Boolean
) {
    enum class Kind {
        RATE, ACCOUNT_THROUGHPUT, QUOTA, AUTH, REQUEST, OVERLOAD, NETWORK, PROXY, UNKNOWN_EXECUTION, OTHER
    }

    companion object {
        @JvmStatic
        fun classify(provider: String?, status: Int, body: String?, sent: Boolean, business: Boolean): UpstreamFailure {
            var code = ""
            val text = body?.lowercase(Locale.ROOT) ?: ""
            try {
                val j = JSONObject(body)
                val e = j.optJSONObject("error")
                code = if (e != null) e.optString("code", "") else j.optString("code", "")
            } catch (ignored: Exception) { }

            if (business) return UpstreamFailure(Kind.UNKNOWN_EXECUTION, code, false, false)
            if (status <= 0) return UpstreamFailure(if (sent) Kind.UNKNOWN_EXECUTION else Kind.NETWORK, code, false, false)
            if (status == 407) return UpstreamFailure(Kind.PROXY, code, false, false)
            if ("raccoon" == provider && "user_model_rate_limited" == code)
                return UpstreamFailure(Kind.ACCOUNT_THROUGHPUT, code, true, false)
            if (text.contains("insufficient_quota") || text.contains("balance") ||
                text.contains("credit") || status == 402)
                return UpstreamFailure(Kind.QUOTA, code, true, false)
            if (status == 401 || status == 403) return UpstreamFailure(Kind.AUTH, code, true, false)
            if (status == 400 || status == 413 || status == 422) return UpstreamFailure(Kind.REQUEST, code, false, false)
            if (status == 429) return UpstreamFailure(Kind.RATE, code, true, false)
            if (status == 503 || status == 502) return UpstreamFailure(Kind.OVERLOAD, code, false, false)
            return UpstreamFailure(Kind.OTHER, code, false, false)
        }
    }
}