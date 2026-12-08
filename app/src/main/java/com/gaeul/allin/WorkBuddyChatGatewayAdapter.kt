package com.gaeul.allin

import com.gaeul.allin.json.JSONObject

/** Request-local wiring surface for WorkBuddy Chat gateways. */
object WorkBuddyChatGatewayAdapter {

    @JvmStatic
    fun supports(providerId: String?): Boolean =
        "workbuddy" == providerId || "workbuddy-ai" == providerId

    /**
     * Prepares one outbound Chat body with selected-model metadata. Keep this returned
     * object with the logical request and use it to restore tool names on its response.
     */
    @JvmStatic
    @Throws(Exception::class)
    fun prepare(
        providerId: String?,
        chat: JSONObject,
        modelCatalog: JSONObject?,
        selectedModel: String?
    ): WorkBuddyChatPolicy.Prepared {
        if (!supports(providerId)) throw IllegalArgumentException("not a WorkBuddy Chat provider")
        val metadata = WorkBuddyChatPolicy.catalogEntry(modelCatalog, selectedModel)
        return WorkBuddyChatPolicy.prepare(chat, metadata)
    }

    /** Restores names in a complete Chat response or SSE body for the same request. */
    @JvmStatic
    fun restoreResponse(
        prepared: WorkBuddyChatPolicy.Prepared?,
        contentType: String?,
        response: String?
    ): String? = WorkBuddyChatResponsePolicy.restore(prepared, contentType, response)

    /** Enterprise WorkBuddy accounts are intentionally excluded from signature retries. */
    @JvmStatic
    fun isEnterpriseAccount(account: JSONObject?): Boolean =
        account != null && account.optString("enterpriseId", "").trim().isNotEmpty()

    /**
     * Gateway retry seam. The returned request-local session issues at most one retry
     * candidate; the caller must send that candidate on a fresh transport attempt.
     */
    @JvmStatic
    fun newSignatureRetrySession(
        account: JSONObject?,
        retryEnabled: Boolean
    ): WorkBuddySignatureRetryPolicy.Session =
        WorkBuddySignatureRetryPolicy.newSession(retryEnabled, isEnterpriseAccount(account))
}