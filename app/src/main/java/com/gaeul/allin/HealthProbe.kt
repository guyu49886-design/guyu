package com.gaeul.allin

import com.gaeul.allin.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL

internal object HealthProbe {

    class Result(
        @JvmField val ok: Boolean,
        @JvmField val code: Int,
        @JvmField val error: String
    )

    @JvmStatic
    fun probe(expectedInstance: String?): Result = probe(GatewayPort.current(), expectedInstance)

    @JvmStatic
    fun probe(port: Int, expectedInstance: String?): Result {
        var c: HttpURLConnection? = null
        var code = 0
        try {
            c = URL("http://127.0.0.1:$port/api/health").openConnection(Proxy.NO_PROXY) as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 1000
            c.readTimeout = 1500
            c.setRequestProperty("Connection", "close")
            code = c.responseCode
            if (code != 200) return Result(false, code, "HttpStatus")
            val input: InputStream = c.inputStream
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(512)
            val deadline = System.nanoTime() + 3000000000L
            while (true) {
                val n = input.read(buffer)
                if (n == -1) break
                if (System.nanoTime() > deadline) return Result(false, code, "ProbeDeadline")
                if (out.size() + n > 4096) return Result(false, code, "ResponseTooLarge")
                out.write(buffer, 0, n)
            }
            val json = JSONObject(String(out.toByteArray(), Charsets.UTF_8))
            val ok = json.optBoolean("ok", false) &&
                "com.gaeul.allin" == json.optString("service") &&
                !expectedInstance.isNullOrEmpty() &&
                expectedInstance == json.optString("instance")
            return Result(ok, code, if (ok) "" else "IdentityMismatch")
        } catch (t: Throwable) {
            return Result(false, code, t.javaClass.simpleName)
        } finally {
            c?.disconnect()
        }
    }
}