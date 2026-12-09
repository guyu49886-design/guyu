package com.gaeul.allin

import okhttp3.Call
import okhttp3.Headers
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.ProtocolException
import java.net.Proxy
import java.net.URL
import java.util.concurrent.TimeUnit

/** POST transport for held inference. Call.cancel closes a blocked exchange without joining its reader. */
internal class HeldHttpConnection(
    url: URL,
    private val proxy: Proxy?,
    private val context: RequestContext
) : HttpURLConnection(url) {

    private class InferenceBody(
        content: ByteArrayOutputStream?,
        private val context: RequestContext
    ) : RequestBody() {
        private var pending: ByteArrayOutputStream? = content ?: ByteArrayOutputStream(0)
        private val size: Long = pending!!.size().toLong()

        override fun contentType(): MediaType? = null

        override fun contentLength(): Long = size

        override fun isOneShot(): Boolean = true

        @Throws(IOException::class)
        override fun writeTo(sink: BufferedSink) {
            val content = pending
            pending = null
            if (content == null) throw ProtocolException("Inference body already sent")
            context.check()
            content.writeTo(sink.outputStream())
        }
    }

    private val headers = Headers.Builder()
    private val callLock = Any()
    private var body: ByteArrayOutputStream? = null
    private var cancelled = false
    private var call: Call? = null

    @Volatile
    private var response: Response? = null

    @Volatile
    private var failure: IOException? = null

    init {
        instanceFollowRedirects = false
    }

    override fun setRequestProperty(name: String, value: String?) {
        headers.set(name, value ?: "")
    }

    override fun addRequestProperty(name: String, value: String?) {
        headers.add(name, value ?: "")
    }

    override fun getRequestProperty(name: String?): String? = headers.get(name ?: "")

    @Suppress("UNCHECKED_CAST")
    override fun getRequestProperties(): MutableMap<String, MutableList<String>> =
        headers.build().toMultimap() as MutableMap<String, MutableList<String>>

    @Throws(IOException::class)
    override fun getOutputStream(): OutputStream {
        if (!doOutput || connected) throw ProtocolException("Output is unavailable")
        synchronized(callLock) {
            context.check()
            if (cancelled) throw IOException("Request cancelled")
            val current = body ?: ByteArrayOutputStream().also { body = it }
            return current
        }
    }

    @Throws(IOException::class)
    private fun prepareCall(): Call {
        val data: ByteArrayOutputStream?
        synchronized(callLock) {
            data = body
            body = null
        }
        val declared = if (fixedContentLengthLong >= 0) fixedContentLengthLong else fixedContentLength.toLong()
        val payload = InferenceBody(data, context)
        if (declared >= 0 && payload.contentLength() != declared) {
            throw ProtocolException("Declared request length mismatch")
        }
        val remaining = Math.max(1L, context.remainingMillis()).toInt()
        val client = CLIENT.newBuilder().proxy(proxy)
            .connectTimeout(capped(connectTimeout, remaining).toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(capped(readTimeout, remaining).toLong(), TimeUnit.MILLISECONDS)
            .writeTimeout(remaining.toLong(), TimeUnit.MILLISECONDS).build()
        val request = Request.Builder().url(url).headers(headers.build()).method(method, payload).build()
        synchronized(callLock) {
            context.check()
            if (cancelled) throw IOException("Request cancelled")
            val created = client.newCall(request)
            call = created
            return created
        }
    }

    @Synchronized
    @Throws(IOException::class)
    override fun connect() {
        failure?.let { throw it }
        if (connected) return
        connected = true
        try {
            val received = prepareCall().execute()
            synchronized(callLock) {
                if (!cancelled) {
                    response = received
                    return
                }
            }
            received.close()
            throw IOException("Request cancelled")
        } catch (error: IOException) {
            failure = error
            throw error
        }
    }

    @Throws(IOException::class)
    override fun getResponseCode(): Int {
        connect()
        return response!!.code
    }

    @Throws(IOException::class)
    override fun getResponseMessage(): String? {
        connect()
        return response!!.message
    }

    @Throws(IOException::class)
    override fun getInputStream(): InputStream {
        if (responseCode >= 400) throw IOException("Upstream HTTP " + response!!.code)
        return response!!.body!!.byteStream()
    }

    override fun getErrorStream(): InputStream? {
        return try {
            if (responseCode >= 400) response!!.body!!.byteStream() else null
        } catch (unavailable: IOException) {
            null
        }
    }

    override fun getHeaderField(name: String?): String? {
        return try {
            connect()
            response!!.header(name ?: "")
        } catch (unavailable: IOException) {
            null
        }
    }

    @Suppress("UNCHECKED_CAST")
    override fun getHeaderFields(): MutableMap<String, MutableList<String>> {
        return try {
            connect()
            response!!.headers.toMultimap() as MutableMap<String, MutableList<String>>
        } catch (unavailable: IOException) {
            java.util.Collections.emptyMap()
        }
    }

    override fun usingProxy(): Boolean = proxy != null && proxy.type() != Proxy.Type.DIRECT

    override fun disconnect() {
        val current: Call?
        synchronized(callLock) {
            cancelled = true
            body = null
            current = call
            call = null
        }
        current?.cancel()
        context.detach(this)
    }

    companion object {
        private val CLIENT: OkHttpClient = OkHttpClient.Builder()
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .build()

        private fun capped(configured: Int, remaining: Int): Int =
            if (configured == 0) remaining else Math.min(configured, remaining)
    }
}