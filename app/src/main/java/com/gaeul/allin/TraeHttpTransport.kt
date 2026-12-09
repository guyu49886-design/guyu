package com.gaeul.allin

import java.io.Closeable
import java.io.FilterInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.charset.StandardCharsets
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** One-shot Trae JSON transport: no automatic authentication retry or redirect. */
internal class TraeHttpTransport(
    private val network: NetworkPolicy.Snapshot,
    private val context: RequestContext?,
    private val deadline: Long
) : Closeable {

    private val CRLF: String = String(charArrayOf('\r', '\n'))

    @Volatile private var socket: Socket? = null

    @Volatile private var closed = false

    @JvmField var sent: Boolean = false

    @JvmField var status: Int = 0

    @Throws(IOException::class)
    private fun remaining(): Int {
        context?.check()
        val left = deadline - System.nanoTime()
        if (closed || left <= 0 || Thread.currentThread().isInterrupted)
            throw SocketTimeoutException("Trae request ended")
        return maxOf(1, minOf(20000, java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(left) + 1)).toInt()
    }

    @Synchronized
    @Throws(IOException::class)
    private fun own(value: Socket) {
        if (closed) {
            value.close()
            throw IOException("Trae request closed")
        }
        socket = value
    }

    @Throws(IOException::class)
    private fun header(name: String?, value: String?) {
        if (name == null || !Regex("[A-Za-z0-9-]+").matches(name) || value == null)
            throw IOException("invalid request header")
        for (c in value.toCharArray()) if (c.code < 32 || c.code == 127)
            throw IOException("invalid request header")
        if (name.equals("Host", ignoreCase = true) ||
            name.equals("Content-Length", ignoreCase = true) ||
            name.equals("Transfer-Encoding", ignoreCase = true) ||
            name.equals("Connection", ignoreCase = true)
        ) throw IOException("reserved request header")
    }

    @Throws(Exception::class)
    fun exchange(
        target: String, method: String, body: ByteArray?,
        headers: Map<String, String>, maxBytes: Int, beforeWrite: Runnable
    ): ByteArray {
        val uri = URI(target)
        val host = uri.host
        val tls = "https".equals(uri.scheme, ignoreCase = true)
        if (host == null || uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
            (!tls && !("http".equals(uri.scheme, ignoreCase = true) && "127.0.0.1" == host))
        ) throw IOException("invalid Trae endpoint")
        if ("POST" != method && "GET" != method) throw IOException("invalid Trae method")
        val path = uri.rawPath ?: throw IOException("invalid Trae path")
        if (!path.startsWith("/")) throw IOException("invalid Trae path")
        val port = if (uri.port < 0) (if (tls) 443 else 80) else uri.port
        val authority = host + ((if (tls && port == 443) "" else if (!tls && port == 80) "" else ":$port"))
        val payload = body ?: ByteArray(0)
        if (payload.size > maxBytes) throw IOException("request body too large")

        val head = StringBuilder(method).append(' ').append(path).append(" HTTP/1.1").append(CRLF)
            .append("Host: ").append(authority).append(CRLF)
        var encoding = false
        for ((key, value) in headers) {
            header(key, value)
            if (key.equals("Accept-Encoding", ignoreCase = true)) encoding = true
            head.append(key).append(": ").append(value).append(CRLF)
        }
        if (!encoding) head.append("Accept-Encoding: gzip").append(CRLF)
        head.append("Content-Length: ").append(payload.size).append(CRLF)
            .append("Connection: close").append(CRLF).append(CRLF)
        val requestHead = head.toString().toByteArray(StandardCharsets.UTF_8)
        if (requestHead.size > 131072) throw IOException("request headers too large")

        val plain = network.connectTunnel(host, port, remaining(), remaining())
        own(plain)
        if (tls) {
            val secure = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(plain, host, port, true) as SSLSocket
            own(secure)
            val parameters = secure.sslParameters
            parameters.endpointIdentificationAlgorithm = "HTTPS"
            secure.sslParameters = parameters
            if ("HTTPS" != secure.sslParameters.endpointIdentificationAlgorithm)
                throw SSLException("hostname verification unavailable")
            secure.soTimeout = remaining()
            secure.startHandshake()
        }
        remaining()
        val connected = socket!!
        val out: OutputStream = connected.outputStream
        // Before the first application write, failures are provably unsent. After this point,
        // failures are outcome-unknown unless a complete explicit rejection is received.
        sent = true
        beforeWrite.run()
        out.write(requestHead)
        out.write(payload)
        out.flush()

        val input = object : FilterInputStream(connected.inputStream) {
            @Throws(IOException::class)
            override fun read(): Int {
                connected.soTimeout = remaining()
                return super.read()
            }

            @Throws(IOException::class)
            override fun read(b: ByteArray, offset: Int, length: Int): Int {
                if (length == 0) return 0
                connected.soTimeout = remaining()
                return super.read(b, offset, minOf(length, maxOf(1, connected.inputStream.available())))
            }
        }
        // Reuse the project's strict, bounded framing/gzip parser; all statuses retain bodies,
        // including 401, unlike fixed-length HttpURLConnection on some Java runtimes.
        val response = QoderAuth.readHead(input)
        status = response.status
        if (status < 100 || status > 599) throw IOException("invalid response status")
        remaining()
        return QoderAuth.readBody(input, response, maxBytes)
    }

    override fun close() {
        val active: Socket?
        synchronized(this) {
            if (closed) return
            closed = true
            active = socket
        }
        try {
            active?.close()
        } catch (ignored: IOException) { }
    }
}