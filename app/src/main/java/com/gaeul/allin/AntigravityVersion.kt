package com.gaeul.allin

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Resolves the public compatibility version according to the Antigravity 0.2.4 plugin. */
internal object AntigravityVersion {
    private const val MANIFEST_URL =
        "https://antigravity-hub-auto-updater-974169037036.us-central1.run.app/manifest/latest-arm64-mac.yml"
    private val CACHE_MS = TimeUnit.HOURS.toMillis(6)
    private val RETRY_MS = TimeUnit.MINUTES.toMillis(1)
    private const val TIMEOUT_MS = 15_000
    private const val MANIFEST_BYTES = 64 * 1024
    private val LOCK = Any()

    // All state is process-local and protected by LOCK.
    private var version: String = AntigravityProtocol.VERSION
    private var checkedAt: Long = 0
    private var cacheMs: Long = 0
    private var startedAt: Long = 0
    private var pending: FutureTask<String>? = null

    @JvmStatic
    fun resolve(): String {
        val refresh: FutureTask<String>
        val remaining: Long
        synchronized(LOCK) {
            val now = System.nanoTime()
            if (cacheMs > 0 && elapsedMs(checkedAt, now) < cacheMs) return version
            if (pending == null) {
                val network = NetworkPolicy.capture()
                val start = now
                val task = FutureTask<String> { refresh(network, start) }
                pending = task
                startedAt = start
                val worker = Thread(task, "antigravity-version")
                worker.isDaemon = true
                worker.start()
            }
            refresh = pending!!
            remaining = TIMEOUT_MS - elapsedMs(startedAt, now)
            if (remaining <= 0) return version
        }
        try {
            return refresh.get(remaining, TimeUnit.MILLISECONDS)
        } catch (ignored: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (ignored: ExecutionException) {
            // The metadata lookup is best-effort. Requests can use the last known version.
        } catch (ignored: TimeoutException) {
        }
        synchronized(LOCK) {
            return version
        }
    }

    private fun refresh(network: NetworkPolicy.Snapshot, started: Long): String {
        var resolved: String? = null
        try {
            resolved = fetch(network, started)
        } catch (ignored: IOException) {
            // Keep the last known version and retry on demand after the short cooldown.
        } catch (ignored: RuntimeException) {
        }
        synchronized(LOCK) {
            if (remainingMs(started) <= 0) resolved = null
            if (resolved != null) version = resolved
            checkedAt = System.nanoTime()
            cacheMs = if (resolved == null) RETRY_MS else CACHE_MS
            pending = null
            return version
        }
    }

    @Throws(IOException::class)
    private fun fetch(network: NetworkPolicy.Snapshot, started: Long): String? {
        val connection: HttpURLConnection = network.openHttp(MANIFEST_URL)
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            // This unauthenticated GET never carries an account credential.
            connection.setRequestProperty("User-Agent", "electron-builder")
            val timeout = remainingMs(started)
            if (timeout <= 0) return null
            connection.connectTimeout = timeout
            connection.readTimeout = timeout
            val status = connection.responseCode
            if (status < 200 || status >= 300) return null
            val data = ByteArrayOutputStream(4096)
            connection.inputStream.use { input ->
                val chunk = ByteArray(4096)
                while (data.size() < MANIFEST_BYTES) {
                    if (remainingMs(started) <= 0) return null
                    val count = input.read(chunk, 0, Math.min(chunk.size, MANIFEST_BYTES - data.size()))
                    if (count < 0) break
                    data.write(chunk, 0, count)
                }
            }
            var text = String(data.toByteArray(), Charsets.UTF_8)
            // Don't parse a potentially truncated final line at the size limit.
            if (data.size() == MANIFEST_BYTES) text = text.substring(0, text.lastIndexOf('\n') + 1)
            return parse(text)
        } finally {
            connection.disconnect()
        }
    }

    private fun parse(text: String): String? {
        for (line in text.split(Regex("\r?\n"))) {
            if (!line.startsWith("version:")) continue
            var value = line.substring("version:".length).trim()
            if (value.length >= 2 && ((value.startsWith("'") && value.endsWith("'")) ||
                    (value.startsWith("\"") && value.endsWith("\"")))
            ) {
                value = value.substring(1, value.length - 1)
            }
            return if (value.length <= 32 && value.matches(Regex("[0-9]+(?:\\.[0-9]+)+"))) value else null
        }
        return null
    }

    private fun elapsedMs(then: Long, now: Long): Long = TimeUnit.NANOSECONDS.toMillis(now - then)

    private fun remainingMs(started: Long): Int =
        Math.max(0, TIMEOUT_MS - elapsedMs(started, System.nanoTime())).toInt()
}