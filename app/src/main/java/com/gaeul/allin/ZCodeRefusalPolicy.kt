package com.gaeul.allin

import com.gaeul.allin.json.JSONObject
import java.net.URI
import java.security.MessageDigest
import java.util.Locale

/** Local, in-memory duplicate-refusal protection. 180 seconds is our conservative
 * policy, not an upstream duration or a claim that an IP/account is banned.
 * Callers must provide a stable nonempty account identifier and network-scope ID;
 * identifiers are SHA-256 hashed before storage. Check before every attempt,
 * including metadata requests. This gate does not establish whether a request
 * executed or authorize fallback/retry after an ambiguous failure. */
internal class ZCodeRefusalPolicy {

    enum class Kind { NONE, ACCOUNT, EDGE, UNKNOWN }

    fun interface Clock {
        fun nowMillis(): Long
    }

    class Hold internal constructor(
        @JvmField val kind: Kind,
        /** Monotonic clock domain, not wall-clock timestamp. */
        @JvmField val until: Long,
        now: Long,
        @JvmField val message: String
    ) {
        @JvmField
        val retryAfterMillis: Long = Math.max(0L, until - now)
    }

    private class Entry(@JvmField val kind: Kind, @JvmField val until: Long)

    private val clock: Clock
    private val entries = HashMap<String, Entry>()
    private var lastNow = Long.MIN_VALUE
    private var overflowUntil = Long.MIN_VALUE

    constructor() : this(Clock { System.nanoTime() / 1_000_000L })

    constructor(clock: Clock?) {
        this.clock = clock ?: throw IllegalArgumentException("clock")
    }

    private fun now(): Long {
        val n = clock.nowMillis()
        if (n < lastNow) return lastNow
        lastNow = n
        return n
    }

    private fun prune(now: Long) {
        val it = entries.values.iterator()
        while (it.hasNext()) {
            if (it.next().until <= now) it.remove()
        }
    }

    @Synchronized
    fun before(url: String?, accountScope: String?, networkScope: String?): Hold? {
        val origin = trustedOrigin(url) ?: return null
        val n = now()
        prune(n)
        if (!valid(accountScope) || !valid(networkScope)) {
            return Hold(Kind.UNKNOWN, deadline(n), n, message(Kind.UNKNOWN))
        }
        if (overflowUntil > n) {
            return Hold(
                Kind.EDGE, overflowUntil, n,
                "Local protection capacity reached; temporary shared cooldown is active."
            )
        }
        val edge = entries[key("E", origin, networkScope!!, null)]
        val account = entries[key("A", origin, networkScope, accountScope!!)]
        val e = if (edge == null) account
        else if (account == null || edge.until >= account.until) edge else account
        return if (e == null) null else Hold(e.kind, e.until, n, message(e.kind))
    }

    @Synchronized
    fun observe(
        url: String?,
        accountScope: String?,
        networkScope: String?,
        status: Int,
        body: String?
    ): Kind {
        val origin = trustedOrigin(url) ?: return Kind.NONE
        val kind = classify(status, body)
        if (kind != Kind.ACCOUNT && kind != Kind.EDGE) return kind
        val n = now()
        prune(n)
        if (!valid(accountScope) || !valid(networkScope)) {
            overflowUntil = Math.max(overflowUntil, deadline(n))
            return kind
        }
        val k = key(
            if (kind == Kind.EDGE) "E" else "A",
            origin, networkScope!!,
            if (kind == Kind.EDGE) null else accountScope!!
        )
        if (!entries.containsKey(k) && entries.size >= MAX_ENTRIES) {
            overflowUntil = Math.max(overflowUntil, deadline(n))
        } else {
            entries[k] = Entry(kind, deadline(n))
        }
        return kind
    }

    @Synchronized
    fun clear() {
        entries.clear()
        overflowUntil = Long.MIN_VALUE
    }

    companion object {
        const val HOLD_MILLIS: Long = 180_000L
        const val MAX_ENTRIES: Int = 512

        private fun deadline(now: Long): Long =
            if (now > Long.MAX_VALUE - HOLD_MILLIS) Long.MAX_VALUE else now + HOLD_MILLIS

        @JvmStatic
        fun trustedOrigin(url: String?): String? {
            if (url == null) return null
            return try {
                val u = URI(url)
                if (!"https".equals(u.scheme, ignoreCase = true) || u.userInfo != null ||
                    (u.port != -1 && u.port != 443) || u.fragment != null || u.rawQuery != null
                ) return null
                var host = u.host ?: return null
                host = host.lowercase(Locale.ROOT)
                val path = u.rawPath
                if (host == "zcode.z.ai" && "/api/v1/zcode-plan/anthropic/v1/messages" == path) {
                    return "https://$host"
                }
                if ((host == "api.z.ai" || host == "open.bigmodel.cn") &&
                    ("/api/anthropic/v1/messages" == path ||
                        "/api/coding/paas/v4/messages" == path ||
                        "/api/coding/paas/v4/chat/completions" == path)
                ) return "https://$host"
                null
            } catch (ignored: Exception) {
                null
            }
        }

        @JvmStatic
        fun classify(status: Int, body: String?): Kind {
            if (status in 200..299) return Kind.NONE
            if (body != null) {
                val text = body.trim()
                if (text.startsWith("{")) {
                    try {
                        val json = JSONObject(text)
                        val code = json.opt("code")
                        val err = json.opt("error")
                        if (is3012(code) || (err is JSONObject && is3012(err.opt("code")))) {
                            return Kind.ACCOUNT
                        }
                    } catch (ignored: Exception) {
                    }
                }
                val lower = text.lowercase(Locale.ROOT)
                val html = lower.contains("<!doctype html") || lower.contains("<html")
                val block = lower.contains("errors.aliyun.com") ||
                    (lower.contains("cloudflare") &&
                        (lower.contains("error 1020") || lower.contains("error code: 1020") ||
                            lower.contains("access denied") || lower.contains("blocked")))
                if ((status == 403 || status == 405 || status == 429) && html && block) return Kind.EDGE
            }
            return if (status == 405) Kind.UNKNOWN else Kind.NONE
        }

        private fun is3012(code: Any?): Boolean = when (code) {
            is Number -> code.toDouble() == 3012.0
            is String -> "3012" == code
            else -> false
        }

        private fun hash(s: String): String {
            return try {
                val b = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
                val out = StringBuilder(64)
                for (v in b) out.append(String.format(Locale.ROOT, "%02x", v.toInt() and 255))
                out.toString()
            } catch (e: Exception) {
                throw IllegalStateException(e)
            }
        }

        private fun valid(s: String?): Boolean = !s.isNullOrBlank()

        private fun key(type: String, origin: String, network: String, account: String?): String =
            type + hash(origin) + hash(network) + (account?.let { hash(it) } ?: "")

        private fun message(kind: Kind): String = when (kind) {
            Kind.ACCOUNT -> "ZCode returned code 3012; local account cooldown is active."
            Kind.EDGE -> "ZCode edge refusal detected; local network cooldown is active."
            else -> "ZCode protection requires valid account and network scopes."
        }
    }
}