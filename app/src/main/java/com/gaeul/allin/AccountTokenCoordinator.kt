package com.gaeul.allin

import com.gaeul.allin.json.JSONObject

/** Coordinates refreshes for accounts sharing this instance. No persistence is performed here. */
class AccountTokenCoordinator {

    /** Implementations must coordinate their CAS with every writer of the underlying account. */
    interface Store {
        /** Returns a deep snapshot, or null if the account is absent or its provider is disabled. */
        @Throws(Exception::class)
        fun read(provider: String, accountId: String): JSONObject?

        /**
         * Atomically verify the provider and account are still enabled and the complete current
         * account equals expected, then persist candidate before publishing it. Throw on conflict
         * or persistence failure; return a deep snapshot of the committed account on success.
         * Implementations must detect deletion/replacement even if account IDs are reused.
         * Never mutate either input.
         */
        @Throws(Exception::class)
        fun commit(provider: String, accountId: String, expected: JSONObject?, candidate: JSONObject?): JSONObject?
    }

    interface Refresher {
        /** May mutate snapshot. Return the candidate, or null on refresh failure. */
        @Throws(Exception::class)
        fun refresh(snapshot: JSONObject?, force: Boolean): JSONObject?
    }

    private val stripes: Array<Any> = Array(64) { Any() }

    private fun stripe(provider: String, accountId: String): Any {
        val hash = 31 * provider.hashCode() + accountId.hashCode()
        return stripes[(hash xor (hash ushr 16)) and (stripes.size - 1)]
    }

    /**
     * Returns the current/committed snapshot, or null when absent, disabled, or refresh failed.
     * failedAccess != null means recovery from a 401 and forces refresh unless a different usable
     * token has already been committed. expires is an epoch timestamp in milliseconds; absent or
     * nonpositive expiry preserves an existing token. Exceptions from store/refresher propagate.
     */
    @Throws(Exception::class)
    fun ensure(
        provider: String?, accountId: String?, marginMs: Long, failedAccess: String?,
        store: Store?, refresher: Refresher?
    ): JSONObject? {
        if (provider == null || accountId == null || store == null || refresher == null)
            throw IllegalArgumentException("provider, accountId, store and refresher are required")
        if (marginMs < 0) throw IllegalArgumentException("negative margin")
        synchronized(stripe(provider, accountId)) {
            val current = store.read(provider, accountId)
            if (current == null || !current.optBoolean("enabled", true)) return null
            val expected = copy(current)!!
            val token = access(expected)
            val expires = expected.optLong("expires", 0L)
            val now = System.currentTimeMillis()
            if (token.isNotEmpty()) {
                val reusable = expires <= 0 || (expires > now && expires - now > marginMs)
                if (failedAccess != null && token != failedAccess && reusable) return copy(expected)
                if (failedAccess == null && reusable) return copy(expected)
            }
            val candidate = refresher.refresh(copy(expected), failedAccess != null) ?: return null
            if (access(candidate).isEmpty()) throw IllegalStateException("refresher returned no access token")
            val committed = store.commit(provider, accountId, expected, copy(candidate))
                ?: throw IllegalStateException("store returned no committed account")
            return copy(committed)
        }
    }

    companion object {
        @Throws(Exception::class)
        private fun copy(obj: JSONObject?): JSONObject? =
            if (obj == null) null else JSONObject(obj.toString())

        private fun access(account: JSONObject): String {
            val token = account.optString("access", "")
            return if (token.isEmpty()) account.optString("token", "") else token
        }
    }
}