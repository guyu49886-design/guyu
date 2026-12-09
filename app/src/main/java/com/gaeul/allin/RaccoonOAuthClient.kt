package com.gaeul.allin

import com.gaeul.allin.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.nio.charset.StandardCharsets

/** HTTPS authorization-code exchange with bounded IO and no redirect credential forwarding. */
class RaccoonOAuthClient(private val transport: Transport) {

    fun interface Transport {
        @Throws(IOException::class)
        fun postJson(url: String, body: JSONObject): Response?
    }

    class Response(
        @JvmField val status: Int,
        @JvmField val body: JSONObject
    )

    init {
        requireNotNull(transport) { "transport required" }
    }

    @Throws(IOException::class)
    fun exchangeAuthorizationCode(code: String?): RaccoonLoginProtocol.Credentials {
        val request: JSONObject = try {
            RaccoonLoginProtocol.exchangeBody(code)
        } catch (invalid: IllegalArgumentException) {
            throw IOException("Invalid Raccoon authorization code", invalid)
        }
        val response = transport.postJson("$AUTH_BASE/login_with_authorization_code", request)
            ?: throw IOException("Raccoon authorization exchange failed")
        return RaccoonLoginProtocol.parseExchange(response.status, response.body)
    }

    companion object {
        @JvmField val AUTH_BASE: String = "https://xiaohuanxiong.com/api/web/auth/v1"
        @JvmField val MAX_RESPONSE_BYTES: Int = 128 * 1024
        @JvmField val TIMEOUT_MILLIS: Int = 20000

        @JvmStatic
        fun production(): RaccoonOAuthClient = RaccoonOAuthClient(Transport(::postJson))

        @JvmStatic
        @Throws(IOException::class)
        private fun postJson(url: String, body: JSONObject): Response {
            if ("$AUTH_BASE/login_with_authorization_code" != url)
                throw IOException("Unexpected Raccoon authorization endpoint")
            val connection = NetworkPolicy.openHttp(url)
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = TIMEOUT_MILLIS
                connection.readTimeout = TIMEOUT_MILLIS
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Accept", "application/json")
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.setRequestProperty("Cache-Control", "no-store")
                val payload = body.toString().toByteArray(StandardCharsets.UTF_8)
                connection.setFixedLengthStreamingMode(payload.size)
                connection.outputStream.use { out -> out.write(payload) }

                val status = connection.responseCode
                val input: InputStream? =
                    if (status in 200..399) connection.inputStream else connection.errorStream
                val text = if (input == null) "" else readBounded(input, MAX_RESPONSE_BYTES)
                val parsed: JSONObject = try {
                    if (text.isEmpty()) JSONObject() else JSONObject(text)
                } catch (invalidJson: Exception) {
                    JSONObject()
                }
                return Response(status, parsed)
            } finally {
                connection.disconnect()
            }
        }

        @Throws(IOException::class)
        private fun readBounded(input: InputStream, limit: Int): String {
            input.use { stream ->
                ByteArrayOutputStream().use { out ->
                    val buffer = ByteArray(4096)
                    var total = 0
                    while (true) {
                        val count = stream.read(buffer)
                        if (count == -1) break
                        total += count
                        if (total > limit) throw IOException("Raccoon authorization response too large")
                        out.write(buffer, 0, count)
                    }
                    return String(out.toByteArray(), StandardCharsets.UTF_8)
                }
            }
        }
    }
}