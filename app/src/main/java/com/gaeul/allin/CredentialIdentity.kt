package com.gaeul.allin

import com.gaeul.allin.json.JSONObject
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.WeakHashMap

/** Internal opaque domain IDs; never emitted in dashboard, errors or diagnostics. */
object CredentialIdentity {
    private val LEGACY: MutableMap<JSONObject, String> =
        Collections.synchronizedMap(WeakHashMap<JSONObject, String>())

    @JvmStatic
    fun origin(provider: String?, baseUrl: String?): String {
        var origin = baseUrl?.trim() ?: ""
        try {
            val u = URI(origin)
            origin = URI(
                u.scheme?.lowercase(Locale.ROOT), null,
                u.host?.lowercase(Locale.ROOT), u.port, u.path, null, null
            ).toString()
        } catch (ignored: Exception) { }
        return digest("$provider\n$origin")
    }

    @JvmStatic
    fun credential(provider: String?, baseUrl: String?, credentialId: String?, account: JSONObject?, key: String?): String {
        var id: String? = credentialId
        if (account != null) {
            id = ""
            for (field in arrayOf("id", "accountId", "uid", "userId")) {
                val v = account.optString(field, "")
                if (v.isNotEmpty()) { id = "$field:$v"; break }
            }
            // Legacy account objects keep a process-private ID; never modify persisted account data.
            if (id!!.isEmpty()) {
                synchronized(LEGACY) {
                    id = LEGACY[account]
                    if (id == null) {
                        id = UUID.randomUUID().toString()
                        LEGACY[account] = id!!
                    }
                }
            }
            // One uid can own personal and enterprise accounts; those quotas are not interchangeable.
            id = id!! + "\nuid:" + account.optString("uid", "") +
                "\nenterprise:" + account.optString("enterpriseId", "") +
                "\ndomain:" + account.optString("domain", "") +
                "\nsite:" + account.optString("site", "")
        }
        if (id.isNullOrEmpty()) id = digest(key ?: "")
        return digest(origin(provider, baseUrl) + "\n" + id)
    }

    private fun digest(text: String): String {
        try {
            val bytes = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(StandardCharsets.UTF_8))
            val s = StringBuilder(64)
            for (b in bytes) s.append(String.format(Locale.ROOT, "%02x", b.toInt() and 255))
            return s.toString()
        } catch (e: Exception) {
            throw IllegalStateException(e)
        }
    }
}