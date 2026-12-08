package com.gaeul.allin

import com.gaeul.allin.json.JSONObject

/** Pure Raccoon refresh decisions and token-response parsing for gateway wiring. */
object RaccoonRefreshPolicy {

    /**
     * How long before expiry a request-time check renews the browser sign-in: five minutes.
     *
     * Anchored to the reference plugin `@magpie-community/opencode-raccoon-auth 0.1.8`. Its host
     * drives `auth.refresh` at the lead; All-in plays that same host role in
     * `GatewayServer.ensureRaccoonToken`, the request-time pre-flight before forwarding.
     */
    @JvmField
    val EARLY_REFRESH_MILLIS: Long = 5 * 60 * 1000L

    class Credentials(
        access: String?,
        refresh: String?,
        @JvmField val expiresAtMillis: Long,
        @JvmField val desktop: Boolean
    ) {
        @JvmField val access: String = clean(access)
        @JvmField val refresh: String = clean(refresh)

        companion object {
            private fun clean(value: String?): String =
                value?.trim()?.replaceFirst(Regex("(?i)^Bearer\\s+"), "")?.trim() ?: ""
        }
    }

    @JvmStatic
    fun shouldRefresh(c: Credentials?, nowMillis: Long): Boolean =
        c != null && !c.desktop && c.refresh.isNotEmpty() && c.expiresAtMillis > 0 &&
            nowMillis >= c.expiresAtMillis - EARLY_REFRESH_MILLIS

    /** One replay is permitted only for a rejected 401 and non-desktop credentials. */
    @JvmStatic
    fun mayRetry401(c: Credentials?, status: Int, attempts: Int): Boolean =
        c != null && !c.desktop && c.refresh.isNotEmpty() && status == 401 && attempts == 0

    /** Validate refresh response and retain the old refresh token if rotation is omitted. */
    @JvmStatic
    @Throws(RaccoonAccountService.Failure::class)
    fun parseRefresh(response: JSONObject?, old: Credentials?, expiresAtMillis: Long): Credentials {
        if (old == null || old.desktop)
            throw RaccoonAccountService.Failure("Raccoon refresh not allowed for desktop credentials", true)
        val data = response?.optJSONObject("data")
        val access = (data?.optString("access_token", "") ?: "")
            .trim().replaceFirst(Regex("(?i)^Bearer\\s+"), "").trim()
        if (access.isEmpty())
            throw RaccoonAccountService.Failure("Raccoon refresh returned no access token", true)
        var refresh = (data?.optString("refresh_token", "") ?: "")
            .trim().replaceFirst(Regex("(?i)^Bearer\\s+"), "").trim()
        if (refresh.isEmpty()) refresh = old.refresh
        return Credentials(access, refresh, expiresAtMillis, false)
    }
}