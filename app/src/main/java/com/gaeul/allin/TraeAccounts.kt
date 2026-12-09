package com.gaeul.allin

import com.gaeul.allin.json.JSONObject
import java.util.HashMap

/** Account refresh coordinator. Store.replace must be an atomic full-object CAS. */
class TraeAccounts internal constructor(private val refresher: Refresher) {

    interface Store {
        @Throws(Exception::class)
        fun current(id: String): JSONObject?

        @Throws(Exception::class)
        fun replace(id: String, expected: JSONObject?, next: JSONObject?)
    }

    fun interface Refresher {
        @Throws(Exception::class)
        fun refresh(account: JSONObject, network: NetworkPolicy.Snapshot?, request: RequestContext?): JSONObject?
    }

    private val locks: MutableMap<String, Any> = HashMap()
    private val quarantine: MutableMap<String, String> = HashMap()

    @Volatile
    private var retired: Boolean = false

    constructor() : this(Refresher { a, n, r -> TraeAuth.refresh(a, n, r) })

    fun retire() {
        retired = true
    }

    @Synchronized
    @Throws(Exception::class)
    private fun lock(id: String): Any {
        if (retired) throw IllegalStateException("retired")
        return locks.getOrPut(id) { Any() }
    }

    @Throws(Exception::class)
    fun lease(id: String?, store: Store?, network: NetworkPolicy.Snapshot?, request: RequestContext?): JSONObject {
        if (id == null || id.isEmpty() || store == null) throw IllegalArgumentException("invalid_account")
        synchronized(lock(id)) {
            val original = store.current(id)
            if (original == null || id != original.optString("id"))
                throw IllegalStateException("account_missing")
            val expected = copy(original)
            val fingerprint = identity(expected)
            if (!expected.optBoolean("enabled", true)) throw IllegalStateException("account_disabled")
            val state = expected.optString("refreshState")
            synchronized(this) {
                if (retired) throw IllegalStateException("retired")
                if (fingerprint == quarantine[id]) throw IllegalStateException("outcome_unknown")
            }
            if ("pending" == state || "outcome_unknown" == state) throw IllegalStateException("outcome_unknown")
            if ("requires_relogin" == state) throw IllegalStateException(state)
            if (state.isNotEmpty()) throw IllegalStateException("outcome_unknown")
            if (expected.optString("token").isEmpty()) throw IllegalStateException("requires_relogin")

            val expires = expected.optLong("expires", 0)
            if (expires > 0 && expires - System.currentTimeMillis() > 300000L) {
                if (retired) throw IllegalStateException("retired")
                return expected
            }

            val pending = copy(expected)
            pending.put("refreshState", "pending")
            // The durable intent must be committed before any refresh bytes can be sent.
            store.replace(id, expected, pending)

            // Retired here means the exchange never started: nothing was sent, so put the record back.
            // Left pending it reads as outcome_unknown for good, with no request to blame.
            if (retired) {
                undoLocal(id, store, pending, expected, fingerprint)
                throw IllegalStateException("retired")
            }

            val next: JSONObject
            try {
                next = refresher.refresh(copy(expected), network, request)
                    ?: throw IllegalStateException("invalid_refresh_result")
                if (id != next.optString("id") || next.optString("token").isEmpty())
                    throw IllegalStateException("invalid_refresh_result")
            } catch (e: Exception) {
                val unsent = e is TraeAuth.Failure &&
                    (e.code == "network_error" || e.code.startsWith("outbound_"))
                val relogin = e is TraeAuth.Failure && e.code == "requires_relogin"
                if (!unsent) synchronized(this) { quarantine[id] = fingerprint }
                // A failure that never left this device is undone even while retiring: the rollback
                // writes nothing outward, and a stranded "pending" would block the account for good.
                if (unsent || relogin) {
                    val marked = copy(expected)
                    if (relogin) marked.put("refreshState", "requires_relogin")
                    try {
                        store.replace(id, pending, marked)
                        if (relogin) synchronized(this) { quarantine.remove(id) }
                    } catch (saveFailure: Exception) {
                        synchronized(this) { quarantine[id] = fingerprint }
                        e.addSuppressed(saveFailure)
                    }
                }
                throw e
            }

            try {
                if (retired) throw IllegalStateException("retired")
                next.remove("refreshState")
                store.replace(id, pending, copy(next))
                synchronized(this) { quarantine.remove(id) }
                val published = store.current(id) ?: throw IllegalStateException("account_changed")
                return copy(published)
            } catch (e: Exception) {
                synchronized(this) { quarantine[id] = fingerprint }
                throw e
            }
        }
    }

    /** Nothing left this device: undo the local pending mark, and fail closed if it cannot be undone. */
    private fun undoLocal(id: String, store: Store, pending: JSONObject, expected: JSONObject, fingerprint: String) {
        try {
            store.replace(id, pending, copy(expected))
        } catch (failed: Exception) {
            synchronized(this) { quarantine[id] = fingerprint }
        }
    }

    companion object {
        @Throws(Exception::class)
        private fun copy(a: JSONObject): JSONObject = JSONObject(a.toString())

        private fun identity(a: JSONObject): String =
            a.optString("id") + "\u0000" + a.optString("generation") + "\u0000" +
                a.optString("revision") + "\u0000" + a.optString("deviceId") + "\u0000" +
                a.optString("devicePrivateKey") + "\u0000" + a.optString("token") + "\u0000" +
                a.optString("refresh")
    }
}