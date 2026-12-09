package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import com.gaeul.allin.json.JSONTokener
import java.io.IOException
import java.io.InterruptedIOException
import java.math.BigInteger
import java.util.concurrent.atomic.AtomicLong

/** Public release metadata only. Does not read, write or export gateway/account configuration. */
internal class AppUpdateCore(
    @JvmField val store: Store,
    @JvmField val transport: Transport,
    @JvmField val clock: Clock,
    @JvmField val currentCode: Int,
    @JvmField val currentName: String
) {

    interface Store {
        @Throws(Exception::class)
        fun read(): JSONObject

        @Throws(Exception::class)
        fun write(state: JSONObject)
    }

    fun interface Clock {
        fun now(): Long
    }

    interface Transport {
        @Throws(Exception::class)
        fun get(url: String, limit: Int): Reply
    }

    class Reply(
        @JvmField val status: Int,
        @JvmField val body: String?,
        @JvmField val retryMillis: Long
    )

    class Failure(
        @JvmField val code: String,
        @JvmField val delay: Long
    ) : IOException(code)

    private var busy: Boolean = false
    private val eventSequence = AtomicLong()

    @Synchronized
    fun snapshot(manual: Boolean): JSONObject =
        try {
            view(load(), manual, true)
        } catch (e: Exception) {
            error("storage_error", manual)
        }

    fun check(manual: Boolean): JSONObject {
        try {
            if (currentCode <= 0) throw IOException()
            normalized(currentName)
        } catch (invalid: Exception) {
            return error("current_version_unknown", manual)
        }
        val start: JSONObject
        val when0 = clock.now()
        synchronized(this) {
            start = try {
                load()
            } catch (e: Exception) {
                return error("storage_error", manual)
            }
            if (busy) return view(start, manual, true)
            if (blocked(start, when0) && (!manual || "rate_limited" == start.optString("error")))
                return view(start, manual, true)
            if (!manual && !due(start, when0)) return view(start, false, true)
            busy = true
        }

        var latest: JSONObject? = null
        var failure = ""
        var delay = ERROR_BACKOFF
        try {
            latest = fetch()
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        } catch (e: Exception) {
            failure = when {
                e is Failure -> e.code
                Thread.currentThread().isInterrupted -> "cancelled"
                else -> "network_error"
            }
            if (e is Failure) delay = maxOf(ERROR_BACKOFF, minOf(MAX_BACKOFF, e.delay))
        }

        synchronized(this) {
            busy = false
            return try {
                val state = load()
                if (failure == "cancelled") return view(state, manual, true)
                val now = clock.now()
                state.put("lastAttempt", now)
                if (latest != null) {
                    state.put("latest", latest).put("lastChecked", now).put("retryAfter", 0).put("error", "")
                } else {
                    state.put("error", failure).put("retryAfter", now + delay)
                }
                store.write(state)
                view(state, manual, false)
            } catch (e: Exception) {
                error("storage_error", manual)
            }
        }
    }

    @Synchronized
    fun dismiss(key: String): JSONObject =
        try {
            val s = load()
            val latest = s.optJSONObject("latest")
            if (latest != null && latest.optString("releaseKey") == key) {
                s.put("dismissedKey", key).put("dismissedUntil", clock.now() + INTERVAL)
                store.write(s)
            }
            view(s, false, true)
        } catch (e: Exception) {
            error("storage_error", false)
        }

    @Throws(Exception::class)
    private fun fetch(): JSONObject {
        val r = transport.get(API, 1024 * 1024)
        if (r.status != 200)
            throw Failure(if (r.status == 403 || r.status == 429) "rate_limited" else "github_unavailable", r.retryMillis)
        val release = `object`(r.body)
        if (java.lang.Boolean.FALSE != release.opt("draft") || java.lang.Boolean.FALSE != release.opt("prerelease"))
            throw Failure("invalid_release", ERROR_BACKOFF)
        val tag = release.optString("tag_name", "")
        normalized(tag)
        val releaseUrl = "$RELEASE_TAG_PREFIX$tag"
        if (releaseUrl != release.optString("html_url", "")) throw Failure("invalid_release", ERROR_BACKOFF)
        val latest = JSONObject()
            .put("versionName", tag.replaceFirst(Regex("^v"), ""))
            .put("tag", tag)
            .put("summary", summary(release.optString("body", "")))
            .put("releaseUrl", releaseUrl)
            .put("versionCode", 0)
        val assets = release.optJSONArray("assets")
        var manifests = 0
        var i = 0
        while (assets != null && i < assets.length()) {
            val asset = assets.optJSONObject(i)
            i++
            if (asset == null || "update.json" != asset.optString("name")) continue
            if (++manifests > 1) throw Failure("invalid_manifest", ERROR_BACKOFF)
            val expected = "$RELEASE_DOWNLOAD_PREFIX$tag/update.json"
            if (expected != asset.optString("browser_download_url")) throw Failure("invalid_manifest", ERROR_BACKOFF)
            val m = transport.get(expected, 65536)
            if (m.status != 200)
                throw Failure(if (m.status == 403 || m.status == 429) "rate_limited" else "manifest_unavailable", m.retryMillis)
            val info = `object`(m.body)
            if (integer(info.opt("schema")) != 1 || tag != info.optString("tag") ||
                normalized(tag) != normalized(info.optString("versionName"))
            ) throw Failure("invalid_manifest", ERROR_BACKOFF)
            if (info.has("releaseUrl") && releaseUrl != info.optString("releaseUrl"))
                throw Failure("invalid_manifest", ERROR_BACKOFF)
            latest.put("versionCode", integer(info.opt("versionCode")))
        }
        val id = release.opt("id")
        val key = tag + "#" + (if (id is Number) id.toLong() else 0L) + ":" + latest.optInt("versionCode")
        return latest.put("releaseKey", key)
    }

    @Throws(Exception::class)
    private fun load(): JSONObject = copy(store.read())

    private fun due(s: JSONObject, now: Long): Boolean {
        val last = s.optLong("lastChecked", 0)
        return last <= 0 || last > now || now - last >= INTERVAL
    }

    private fun blocked(s: JSONObject, now: Long): Boolean {
        val until = s.optLong("retryAfter", 0)
        return until > now && until - now <= MAX_BACKOFF
    }

    private fun view(s: JSONObject, manual: Boolean, cached: Boolean): JSONObject {
        val out = JSONObject()
            .put("sequence", eventSequence.incrementAndGet())
            .put("currentVersion", currentName)
            .put("currentVersionCode", currentCode)
            .put("busy", busy)
            .put("manual", manual)
            .put("cached", cached)
            .put("lastChecked", s.optLong("lastChecked", 0))
            .put("retryAfter", s.optLong("retryAfter", 0))
            .put("error", s.optString("error", ""))
            .put("downloadUrl", DOWNLOAD)
            .put("intervalHours", 9)
            .put("updateAvailable", false)
            .put("showPrompt", false)
        val latest = s.optJSONObject("latest")
        if (latest != null) {
            try {
                val code = latest.optInt("versionCode", 0)
                val comparison =
                    if (code > 0) code.compareTo(currentCode)
                    else compareVersions(latest.optString("versionName"), currentName)
                out.put("latestVersion", latest.optString("versionName"))
                    .put("summary", latest.optString("summary"))
                    .put("releaseKey", latest.optString("releaseKey"))
                    .put("updateAvailable", comparison > 0)
                    .put("aheadOfRelease", comparison < 0)
                val now = clock.now()
                val until = s.optLong("dismissedUntil", 0)
                val ignored = latest.optString("releaseKey") == s.optString("dismissedKey") &&
                    until > now && until - now <= INTERVAL
                out.put("showPrompt", comparison > 0 && out.optString("error").isEmpty() && (manual || !ignored))
            } catch (invalid: Exception) {
                out.put("error", "invalid_cache")
            }
        }
        return out
    }

    private fun error(code: String, manual: Boolean): JSONObject = JSONObject()
        .put("sequence", eventSequence.incrementAndGet())
        .put("currentVersion", currentName)
        .put("currentVersionCode", currentCode)
        .put("error", code)
        .put("busy", false)
        .put("manual", manual)
        .put("updateAvailable", false)
        .put("showPrompt", false)
        .put("downloadUrl", DOWNLOAD)

    companion object {
        @JvmField val API: String = "https://api.github.com/repos/xunianooo/All-in/releases/latest"
        @JvmField val DOWNLOAD: String = "https://github.com/xunianooo/All-in/releases/latest"
        @JvmField val INTERVAL: Long = 9 * 60 * 60 * 1000L
        @JvmField val ERROR_BACKOFF: Long = 15 * 60 * 1000L
        @JvmField val MAX_BACKOFF: Long = 24 * 60 * 60 * 1000L

        private const val RELEASE_TAG_PREFIX = "https://github.com/xunianooo/All-in/releases/tag/"
        private const val RELEASE_DOWNLOAD_PREFIX = "https://github.com/xunianooo/All-in/releases/download/"

        @JvmStatic
        @Throws(IOException::class)
        fun `object`(text: String?): JSONObject =
            try {
                val t = JSONTokener(text)
                val v = t.nextValue()
                if (v !is JSONObject || t.nextClean().code != 0) throw IOException("invalid metadata")
                v
            } catch (e: Exception) {
                throw IOException("invalid metadata")
            }

        @JvmStatic
        @Throws(IOException::class)
        fun normalized(name: String?): String {
            if (name == null || !Regex("v?[0-9]{1,16}\\.[0-9]{1,16}\\.[0-9]{1,16}(?:-test)?").matches(name))
                throw IOException("invalid release version")
            return name.replaceFirst(Regex("^v"), "").replaceFirst(Regex("-test$"), "")
        }

        @JvmStatic
        @Throws(IOException::class)
        fun compareVersions(a: String?, b: String?): Int {
            val x = normalized(a).split(".")
            val y = normalized(b).split(".")
            for (i in 0 until 3) {
                val c = BigInteger(x[i]).compareTo(BigInteger(y[i]))
                if (c != 0) return c
            }
            return 0
        }

        @JvmStatic
        @Throws(IOException::class)
        fun integer(n: Any?): Int {
            if (n !is Number) throw IOException("invalid versionCode")
            val d = n.toDouble()
            val l = n.toLong()
            if (l <= 0 || l > Int.MAX_VALUE || !d.isFinite() || d != l.toDouble())
                throw IOException("invalid versionCode")
            return l.toInt()
        }

        @JvmStatic
        fun summary(body: String?): String {
            if (body == null) return ""
            val s = body
                .replace(Regex("(?s)<[^>]*>"), "")
                .replace(Regex("!\\[[^]]*\\]\\([^)]*\\)"), "")
                .replace(Regex("\\[([^]]+)\\]\\([^)]*\\)"), "$1")
                .replace(Regex("[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f\\x7f]"), "")
            val b = StringBuilder()
            var lines = 0
            for (raw in s.split(Regex("\\r?\\n"))) {
                val line = raw.replaceFirst(Regex("^[#*>\\s-]+"), "").trim()
                if (line.isEmpty() || line.startsWith("```")) continue
                if (lines++ == 3) break
                if (b.isNotEmpty()) b.append('\n')
                b.append(line)
                if (b.length > 320) break
            }
            return if (b.length > 320) b.substring(0, 320) else b.toString()
        }

        @JvmStatic
        fun copy(s: JSONObject?): JSONObject = if (s == null) JSONObject() else JSONObject(s.toString())
    }
}