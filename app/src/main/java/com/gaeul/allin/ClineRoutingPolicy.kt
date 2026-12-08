package com.gaeul.allin

import com.gaeul.allin.json.JSONObject

/** Default request routing constraints for the official Cline endpoint. */
internal object ClineRoutingPolicy {
    @JvmStatic
    fun apply(payload: JSONObject?, model: String?, exactUrl: String?) {
        // Cline rejects client-supplied providerOptions routing (HTTP 403).
        // Upstream pinning is opt-in; without an explicit Gateway setting, leave
        // both caller routing and the provider's own routing untouched.
    }
}