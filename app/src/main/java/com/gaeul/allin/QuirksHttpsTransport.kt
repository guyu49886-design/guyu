package com.gaeul.allin

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.HashMap
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Anonymous HTTP/1.1 over a policy tunnel; never uses URLConnection, cookies or authenticators. */
internal class QuirksHttpsTransport(private val deadline: Long, private val timeout: Int) : Closeable {

    @Volatile private var socket: Socket? = null

    @Volatile private var closed = false

    @Throws(IOException::class)
    private fun remaining(): Int {
        val n = deadline - System.nanoTime()
        if (closed || n <= 0 || Thread.currentThread().isInterrupted) throw SocketTimeoutException("deadline")
        return maxOf(1, minOf(timeout.toLong(), TimeUnit.NANOSECONDS.toMillis(n) + 1)).toInt()
    }

    @Throws(IOException::class)
    fun fetch(policy: NetworkPolicy.Snapshot, url: String): ByteArray {
        val uri = URI.create(url)
        val host = uri.host
        if ("https" != uri.scheme || host == null || uri.port != -1 || uri.rawUserInfo != null ||
            uri.rawQuery != null || uri.rawFragment != null || uri.rawPath == null ||
            !uri.rawPath.startsWith("/") || uri.normalize() != uri || uri.toASCIIString() != url
        ) throw IOException("invalid endpoint")

        val plain = policy.connectTunnel(host, 443, remaining(), remaining())
        synchronized(this) {
            if (closed) {
                plain.close()
                throw IOException("closed")
            }
            socket = plain
        }
        val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory)
            .createSocket(plain, host, 443, true) as SSLSocket
        synchronized(this) {
            if (closed) {
                tls.close()
                throw IOException("closed")
            }
            socket = tls
        }
        val params = tls.sslParameters
        params.endpointIdentificationAlgorithm = "HTTPS"
        tls.sslParameters = params
        if ("HTTPS" != tls.sslParameters.endpointIdentificationAlgorithm)
            throw SSLException("hostname verification unavailable")
        tls.soTimeout = remaining()
        tls.startHandshake()
        val authority = if (host.indexOf(':') >= 0) "[$host]" else host
        val request = "GET ${uri.rawPath} HTTP/1.1\r\n" +
            "Host: $authority\r\n" +
            "Accept: application/octet-stream\r\n" +
            "Accept-Encoding: identity\r\n" +
            "Connection: close\r\n\r\n"
        tls.outputStream.write(request.toByteArray(StandardCharsets.US_ASCII))
        tls.outputStream.flush()
        return readResponse(DeadlineInput(tls.inputStream, tls), SignedQuirksStore.maxEnvelope())
    }

    override fun close() {
        val s: Socket?
        synchronized(this) {
            closed = true
            s = socket
        }
        if (s != null) try { s.close() } catch (ignored: IOException) { }
    }

    private inner class DeadlineInput(input: InputStream, private val sock: Socket) : FilterInputStream(input) {
        override fun read(): Int {
            sock.soTimeout = remaining()
            return super.read()
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            sock.soTimeout = remaining()
            return super.read(b, off, len)
        }
    }

    companion object {
        @JvmStatic
        @Throws(IOException::class)
        fun readResponse(input: InputStream, max: Int): ByteArray {
            val budget = intArrayOf(16384)
            val status = readLine(input, budget, 1024)
            if (!Regex("HTTP/1\\.[01] 200(?: [\\x20-\\x7e]*)?").matches(status))
                throw IOException("HTTP status")
            val headers = HashMap<String, String>()
            var count = 0
            while (true) {
                val line = readLine(input, budget, 4096)
                if (line.isEmpty()) break
                if (++count > 64) throw IOException("headers")
                val colon = line.indexOf(':')
                if (colon < 1) throw IOException("header")
                val key = line.substring(0, colon).lowercase(Locale.ROOT)
                if (!Regex("[!#$%&'*+.^_`|~0-9a-z-]+").matches(key) ||
                    headers.put(key, line.substring(colon + 1).trim()) != null
                ) throw IOException("duplicate header")
            }
            if (!"application/octet-stream".equals(headers["content-type"], ignoreCase = true))
                throw IOException("content type")
            val encoding = headers["content-encoding"]
            if (encoding != null && !"identity".equals(encoding, ignoreCase = true)) throw IOException("encoding")
            val length = headers["content-length"]
            val transfer = headers["transfer-encoding"]
            if (length != null && transfer != null) throw IOException("ambiguous framing")
            val out = ByteArrayOutputStream()
            if (transfer != null) {
                if (!"chunked".equals(transfer, ignoreCase = true)) throw IOException("transfer encoding")
                while (true) {
                    val size = readLine(input, budget, 32)
                    if (!Regex("[0-9a-fA-F]{1,8}").matches(size)) throw IOException("chunk size")
                    val n = size.toLong(16)
                    if (n > max - out.size()) throw IOException("size")
                    if (n == 0L) {
                        if (readLine(input, budget, 1024).isNotEmpty()) throw IOException("trailers unsupported")
                        break
                    }
                    copy(input, out, n.toInt())
                    if (input.read() != '\r'.code || input.read() != '\n'.code)
                        throw IOException("chunk terminator")
                }
            } else if (length != null) {
                if (!Regex("0|[1-9][0-9]{0,9}").matches(length)) throw IOException("length")
                val n = length.toLong()
                if (n > max) throw IOException("size")
                copy(input, out, n.toInt())
            } else {
                val buf = ByteArray(2048)
                while (true) {
                    val n = input.read(buf)
                    if (n == -1) break
                    if (n == 0) continue
                    if (out.size() > max - n) throw IOException("size")
                    out.write(buf, 0, n)
                }
            }
            return out.toByteArray()
        }

        @Throws(IOException::class)
        private fun copy(input: InputStream, out: OutputStream, total: Int) {
            val b = ByteArray(2048)
            var n = total
            while (n > 0) {
                val r = input.read(b, 0, minOf(n, b.size))
                if (r < 0) throw EOFException()
                if (r == 0) continue
                out.write(b, 0, r)
                n -= r
            }
        }

        @Throws(IOException::class)
        private fun readLine(input: InputStream, budget: IntArray, max: Int): String {
            val out = ByteArrayOutputStream()
            var prev = -1
            while (true) {
                val b = input.read()
                if (b < 0 || --budget[0] < 0) throw IOException("truncated headers")
                if (b == '\n'.code) {
                    if (prev != '\r'.code) throw IOException("line ending")
                    val v = out.toByteArray()
                    return String(v, 0, v.size - 1, StandardCharsets.US_ASCII)
                }
                if (b > 126 || (b < 32 && b != '\r'.code && b != '\t'.code) || prev == '\r'.code ||
                    out.size() >= max
                ) throw IOException("header syntax")
                out.write(b)
                prev = b
            }
        }
    }
}