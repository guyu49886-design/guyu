package com.gaeul.allin

import com.gaeul.allin.json.JSONObject

/**
 * The refusal Android answers from what it knows, instead of asking Qoder: a model the account's
 * own listing states off while the account's credits are used up.
 *
 * Qoder's listing is what names a model at all, and on international personal accounts it takes
 * the models that cost credits off once the credits are spent, on again when they refresh.
 * Such a request is answered as Qoder's own quota codes are answered - 429 - so a routing group
 * fails over and rests the account.
 *
 * Only that pair is a 429 here, and every input has to be confirmed:
 * the model is stated off by a listing read at request time; the usage envelope says the account
 * has none of the pools it spends in turn left; every account of the provider that could serve
 * the model has been confirmed the same way.
 *
 * The sentence never lends one account's numbers to another. Anything unconfirmed returns null.
 * Null is "keep what you answer today", never "some other refusal".
 */
class QoderRefusal private constructor() {

    companion object {
        /** The status Qoder's own quota codes are answered with. */
        const val QUOTA: Int = 429

        /** The kind the gateway's ledger and diagnostics record for a quota. */
        const val QUOTA_KIND: String = "quota"

        /** Qoder's own word for the answer, as the plugin gives it for a quota. */
        const val QUOTA_SAID: String = "usage limit reached: "

        /**
         * The refusal for a request of [model] on one account, or null when nothing is confirmed.
         */
        @JvmStatic
        @Throws(Exception::class)
        fun disabledModel(liveListing: Set<String>?, model: String?, usage: JSONObject?): JSONObject? =
            one(liveListing, model, usage)

        /** The same, from a usage envelope this caller already read as spent. */
        @JvmStatic
        @Throws(Exception::class)
        fun disabledModel(liveListing: Set<String>?, model: String?, spent: String?): JSONObject? =
            confirmed(liveListing, model, if (spent == null) null else java.util.Collections.singletonList(spent))

        /**
         * The refusal once every account that could serve the model has been confirmed, each with
         * its own reading.
         */
        @JvmStatic
        @Throws(Exception::class)
        fun confirmed(liveListing: Set<String>?, model: String?, spentPerAccount: List<String>?): JSONObject? {
            val key = QoderCatalog.key(model)
            if (key.isEmpty()) return null
            if (liveListing == null || !liveListing.contains(key)) return null
            if (spentPerAccount == null || spentPerAccount.isEmpty()) return null
            for (spent in spentPerAccount) {
                if (spent.trim().isEmpty()) return null
            }
            val accounts = spentPerAccount.size
            val counted = StringBuilder()
            for (i in 0 until accounts) {
                if (i > 0) counted.append("; ")
                if (accounts > 1) counted.append("account ").append(i + 1).append(": ")
                counted.append(spentPerAccount[i].trim())
            }
            val out = JSONObject()
            out.put("status", QUOTA)
            out.put("error_kind", QUOTA_KIND)
            out.put(
                "error",
                QUOTA_SAID +
                    (if (accounts > 1) "the accounts' credits are used up (" else "the account's credits are used up (") +
                    counted + "), and Qoder lists \"" + key + "\" off for " +
                    (if (accounts > 1) "them" else "it") + " until they refresh"
            )
            // A quota is the account's usage, not its sign-in: the token is still good for the models
            // the listing has on and for its usage read.
            out.put("sign_in", "")
            return out
        }

        /** One account's confirmation, or null. */
        @Throws(Exception::class)
        private fun one(liveListing: Set<String>?, model: String?, usage: JSONObject?): JSONObject? {
            val spent = QoderCredits.spent(usage)
            if (spent.isEmpty()) return null
            return confirmed(liveListing, model, java.util.Collections.singletonList(spent))
        }

        /**
         * Whether a listing states this model off. Only ever true on that positive statement: a
         * listing that keeps the model on, or never names it, is not this refusal's business.
         */
        @JvmStatic
        fun statedOff(liveListing: Set<String>?, model: String?): Boolean {
            val key = QoderCatalog.key(model)
            return key.isNotEmpty() && liveListing != null && liveListing.contains(key)
        }

        /** The status of a refusal this class returned, 0 when it returned none. */
        @JvmStatic
        fun status(refusal: JSONObject?): Int = refusal?.optInt("status", 0) ?: 0

        /** The sentence of a refusal this class returned, "" when it returned none. */
        @JvmStatic
        fun message(refusal: JSONObject?): String = refusal?.optString("error", "") ?: ""

        /** The off models a listing has, as a catalog record keeps them (for a sync to persist). */
        @JvmStatic
        @Throws(Exception::class)
        fun disabled(listing: JSONObject?): List<JSONObject> = QoderCatalog.disabled(listing)

        /**
         * The refusal as the exception a caller's own error path can carry, null when nothing is
         * confirmed.
         */
        @JvmStatic
        @Throws(Exception::class)
        fun quota(liveListing: Set<String>?, model: String?, usage: JSONObject?): Quota? {
            val refusal = disabledModel(liveListing, model, usage)
            return refusal?.let { Quota(it) }
        }

        /** The same, once every account has been confirmed. */
        @JvmStatic
        @Throws(Exception::class)
        fun quota(liveListing: Set<String>?, model: String?, spentPerAccount: List<String>?): Quota? {
            val refusal = confirmed(liveListing, model, spentPerAccount)
            return refusal?.let { Quota(it) }
        }
    }

    /** A confirmed refusal: Qoder's 429, its sentence, and nothing said about the sign-in. */
    class Quota internal constructor(refusal: JSONObject) : Exception(message(refusal)) {
        private val status: Int = QoderRefusal.status(refusal)
        private val said: String = QoderRefusal.message(refusal)

        /** 429 for a refusal this class confirmed, 0 for none. */
        fun status(): Int = status

        /** Qoder's sentence, as the request's body says it. */
        fun said(): String = said

        /** "" - a quota is the account's usage, not its sign-in. */
        fun signIn(): String = ""

        companion object {
            private const val serialVersionUID = 1L
        }
    }
}
