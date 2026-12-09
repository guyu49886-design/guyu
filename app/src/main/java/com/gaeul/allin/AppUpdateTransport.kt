package com.gaeul.allin

import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.Socket
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Credential-free, bounded HTTPS. No CookieHandler, Authenticator, automatic redirect or retry. */
internal class AppUpdateTransport : AppUpdateCore.Transport {
    private class HeaderCapture(input: InputStream) : FilterInputStream(input) {
        val head = ByteArrayOutputStream()
        var done = false
        private var a = -1
        private var b = -1
        private var c = -1

        @Throws(IOException::class)
        override fun read(): Int {
            val n = `in`.read()
            if (!done && n >= 0) {
                if (head.size() >= 32768) throw IOException("headers too large")
                head.write(n)
                if (a == 13 && b == 10 && c == 13 && n == 10) done = true
                a = b
                b = c
                c = n
            }
            return n
        }

        @Throws(IOException::class)
        override fun read(bytes: ByteArray, off: Int, len: Int): Int {
            return if (done) `in`.read(bytes, off, len) else super.read(bytes, off, len)
        }

        fun selected(): MutableMap<String, String> {
            val out = HashMap<String, String>()
            val text = String(head.toByteArray(), StandardCharsets.ISO_8859_1)
            for (s in text.split("\r\n")) {
                val i = s.indexOf(':')
                if (i <= 0) continue
                val key = s.substring(0, i).lowercase(Locale.ROOT)
                if (SELECTED.contains(key)) out[key] = s.substring(i + 1).trim()
            }
            return out
        }

        companion object {
            private val SELECTED = setOf("location", "retry-after", "x-ratelimit-reset")
        }
    }

    @Throws(Exception::class)
    override fun get(target: String, limit: Int): AppUpdateCore.Reply {
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT)
        val network = NetworkPolicy.capture()
        var current = target
        for (hop in 0 until 4) {
            if (!allowed(current, hop > 0)) throw IOException("untrusted update URL")
            val uri = URI(current)
            var plain: Socket? = null
            var secure: SSLSocket? = null
            try {
                plain = network.connectTunnel(uri.host, 443, remaining(end), remaining(end))
                secure = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                    .createSocket(plain, uri.host, 443, true) as SSLSocket
                val params: SSLParameters = secure.sslParameters
                params.endpointIdentificationAlgorithm = "HTTPS"
                secure.sslParameters = params
                if ("HTTPS" != secure.sslParameters.endpointIdentificationAlgorithm) {
                    throw SSLException("hostname verification unavailable")
                }
                secure.soTimeout = remaining(end)
                secure.startHandshake()
                secure.outputStream.write(requestBytes(uri))
                secure.outputStream.flush()
                val socket = secure
                val deadline: InputStream = object : FilterInputStream(socket.inputStream) {
                    @Throws(IOException::class)
                    override fun read(): Int {
                        socket.soTimeout = remaining(end)
                        return `in`.read()
                    }

                    @Throws(IOException::class)
                    override fun read(b: ByteArray, o: Int, l: Int): Int {
                        if (l == 0) return 0
                        socket.soTimeout = remaining(end)
                        return `in`.read(b, o, Math.min(l, Math.max(1, `in`.available())))
                    }
                }
                val input = HeaderCapture(deadline)
                val h = QoderAuth.readHead(input)
                val headers = input.selected()
                if (h.status == 301 || h.status == 302 || h.status == 303 || h.status == 307 || h.status == 308) {
                    if (AppUpdateCore.API == current) throw IOException("unexpected API redirect")
                    val next = headers["location"] ?: throw IOException("untrusted redirect")
                    if (!allowed(next, true)) throw IOException("untrusted redirect")
                    current = next
                    continue
                }
                val body = QoderAuth.readBody(input, h, limit)
                remaining(end)
                return AppUpdateCore.Reply(
                    h.status,
                    BoundedResponse.utf8(body),
                    retryMillis(headers, System.currentTimeMillis())
                )
            } finally {
                if (secure != null) {
                    try {
                        secure.close()
                    } catch (ignored: IOException) {
                    }
                } else if (plain != null) {
                    try {
                        plain.close()
                    } catch (ignored: IOException) {
                    }
                }
            }
        }
        throw IOException("too many update redirects")
    }

    companion object {
        @JvmField
        val TIMEOUT: Long = 20000

        @JvmStatic
        fun allowed(target: String, redirected: Boolean): Boolean {
            return try {
                val u = URI(target)
                if ("https" != u.scheme || u.rawUserInfo != null || u.rawFragment != null ||
                    (u.port != -1 && u.port != 443)
                ) return false
                val h = u.host
                val p = u.rawPath
                if (h == null || p == null) return false
                if ("api.github.com" == h) return AppUpdateCore.API == target
                if ("github.com" == h) {
                    return u.rawQuery == null &&
                        p.matches(Regex("/xunianooo/All-in/releases/download/v?[0-9.]+(?:-test)?/update\\.json"))
                }
                redirected && ("release-assets.githubusercontent.com" == h ||
                    "objects.githubusercontent.com" == h) && p.startsWith("/")
            } catch (e: Exception) {
                false
            }
        }

        @JvmStatic
        fun requestBytes(uri: URI): ByteArray {
            var p = uri.rawPath
            if (uri.rawQuery != null) p += "?" + uri.rawQuery
            val accept = if ("api.github.com" == uri.host) "application/vnd.github+json" else "application/octet-stream"
            val head = "GET " + p + " HTTP/1.1\r\nHost: " + uri.host +
                "\r\nUser-Agent: All-In-Android-Update\r\nAccept: " + accept +
                "\r\nAccept-Encoding: identity\r\nX-GitHub-Api-Version: 2022-11-28\r\nConnection: close\r\n\r\n"
            return head.toByteArray(StandardCharsets.US_ASCII)
        }

        @Throws(IOException::class)
        private fun remaining(end: Long): Int {
            val t = end - System.nanoTime()
            if (t <= 0 || Thread.currentThread().isInterrupted) throw InterruptedIOException("update check ended")
            return Math.max(1, Math.min(10000, TimeUnit.NANOSECONDS.toMillis(t).toInt()))
        }

        @JvmStatic
        fun retryMillis(headers: Map<String, String>, now: Long): Long {
            try {
                val retry = headers["retry-after"]
                if (retry != null && retry.matches(Regex("[0-9]{1,12}"))) {
                    return Math.min(AppUpdateCore.MAX_BACKOFF, retry.toLong() * 1000L)
                }
                val reset = headers["x-ratelimit-reset"]
                if (reset != null && reset.matches(Regex("[0-9]{1,12}"))) {
                    return Math.max(0, Math.min(AppUpdateCore.MAX_BACKOFF, reset.toLong() * 1000L - now))
                }
            } catch (ignored: Exception) {
            }
            return AppUpdateCore.ERROR_BACKOFF
        }
    }
}