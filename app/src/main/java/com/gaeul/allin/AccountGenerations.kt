package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import java.util.HashMap
import java.util.HashSet

/** In-memory, account-scoped generations. Caller holds its configuration monitor. */
internal class AccountGenerations {

    private class Entry(
        @JvmField val state: JSONObject,
        @JvmField val revision: Long,
        @JvmField val incarnation: Long
    )

    private var entries: MutableMap<String, Entry> = HashMap()
    private var next: Long = 0

    fun observe(config: JSONObject?) = observe(config, null)

    fun observe(config: JSONObject?, miniMaxCheckinId: String?) {
        val checkinKey = if (miniMaxCheckinId == null) null else key("minimax-code", "id:$miniMaxCheckinId")
        val states = HashMap<String, JSONObject>()
        val duplicateProviders = HashSet<String>()
        val seenProviders = HashSet<String>()
        val providers = config?.optJSONArray("providers")

        var i = 0
        while (providers != null && i < providers.length()) {
            val p = providers.optJSONObject(i)
            if (p != null && !seenProviders.add(p.optString("id")))
                duplicateProviders.add(p.optString("id"))
            i++
        }
        i = 0
        while (providers != null && i < providers.length()) {
            val p = providers.optJSONObject(i)
            i++
            if (!enabled(p) || duplicateProviders.contains(p!!.optString("id"))) continue
            val provider = p.optString("id")
            val accounts = p.optJSONArray("accounts")
            val duplicates = HashSet<String>()
            val seen = HashSet<String>()
            var j = 0
            while (accounts != null && j < accounts.length()) {
                val a = accounts.optJSONObject(j)
                j++
                val id = identity(a) ?: continue
                val k = key(provider, id)
                if (!seen.add(k)) {
                    duplicates.add(k)
                    continue
                }
                if (enabled(a)) states[k] = state(a!!)
            }
            for (k in duplicates) states.remove(k)
        }

        val updated = HashMap<String, Entry>()
        for ((k, v) in states) {
            val old = entries[k]
            val incarnation =
                if (old != null && sameIncarnation(old.state, v, k == checkinKey)) old.incarnation else ++next
            updated[k] =
                if (old != null && old.state.similar(v)) old
                else Entry(v, ++next, incarnation)
        }
        // Deleted/disabled accounts disappear. Re-adding identical bytes gets a NEW revision,
        // unlike copying an unchanged account during an unrelated configuration transaction.
        entries = updated
    }

    fun revision(provider: String, id: String): Long = entries[key(provider, id)]?.revision ?: 0

    fun incarnation(provider: String, id: String): Long = entries[key(provider, id)]?.incarnation ?: 0

    companion object {
        @JvmStatic
        fun identity(a: JSONObject?): String? {
            if (a != null) {
                for (k in arrayOf("id", "accountId", "uid")) {
                    val value = a.optString(k, "").trim()
                    if (value.isNotEmpty()) return "$k:$value"
                }
            }
            return null
        }

        @JvmStatic
        fun enabled(a: JSONObject?): Boolean =
            a != null && a.optBoolean("enabled", true) && !a.optBoolean("off", false) &&
                !"off".equals(a.optString("status", ""), ignoreCase = true)

        /** Display/catalog bookkeeping is not a new credential or account incarnation. */
        @JvmStatic
        fun state(account: JSONObject): JSONObject {
            val state = JSONObject(account.toString())
            for (field in arrayOf(
                "name", "label", "models", "modelMeta", "catalogUpdatedAt",
                "catalogRenewedAt", "checkinDate", "checkinOutcome", "checkinCredit"
            )) state.remove(field)
            return state
        }

        @JvmStatic
        fun sameState(a: JSONObject?, b: JSONObject?): Boolean =
            a != null && b != null && state(a).similar(state(b))

        @JvmStatic
        fun sameExceptLabel(a: JSONObject?, b: JSONObject?): Boolean {
            if (a == null || b == null) return false
            val left = JSONObject(a.toString())
            val right = JSONObject(b.toString())
            left.remove("label")
            right.remove("label")
            return left.similar(right)
        }

        private fun incarnationState(a: JSONObject): JSONObject {
            val out = state(a)
            for (k in arrayOf(
                "access", "token", "refresh", "expires", "idToken", "expiresAt",
                "lastRefresh", "deviceToken", "deviceRefresh"
            )) out.remove(k)
            return out
        }

        private fun sameIncarnation(previous: JSONObject, current: JSONObject, miniMaxCheckin: Boolean): Boolean {
            if (incarnationState(previous).similar(incarnationState(current))) return true
            if (!miniMaxCheckin || previous.optString("uid", "").trim().isNotEmpty() ||
                current.optString("uid", "").trim().isEmpty()
            ) return false
            // Preserve the incarnation when check-in discovers the first UID for the same credentials.
            return JSONObject(previous.toString()).put("uid", current.getString("uid")).similar(current)
        }

        private fun key(provider: String, id: String): String = "${provider.length}:$provider:$id"
    }
}