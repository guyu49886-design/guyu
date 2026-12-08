package com.gaeul.allin

import com.gaeul.allin.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.nio.charset.StandardCharsets
import java.util.Locale

/** Persist this entire identity with the account; never log its private key. */
object TraeDevice {

    private val RNG = SecureRandom()
    private const val B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    @JvmStatic
    fun b64(a: ByteArray): String {
        val b = StringBuilder()
        var i = 0
        while (i < a.size) {
            var n = (a[i].toInt() and 255) shl 16
            if (i + 1 < a.size) n = n or ((a[i + 1].toInt() and 255) shl 8)
            if (i + 2 < a.size) n = n or (a[i + 2].toInt() and 255)
            b.append(B64[n ushr 18])
                .append(B64[(n ushr 12) and 63])
                .append(if (i + 1 < a.size) B64[(n ushr 6) and 63] else '=')
                .append(if (i + 2 < a.size) B64[n and 63] else '=')
            i += 3
        }
        return b.toString()
    }

    @JvmStatic
    @Throws(Exception::class)
    fun unb64(input: String): ByteArray {
        var s = input
        s = s.replace(Regex("\\s"), "")
        if (s.length % 4 != 0 || !Regex("[A-Za-z0-9+/]*={0,2}").matches(s))
            throw Exception("invalid base64")
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            val a = B64.indexOf(s[i])
            val b = B64.indexOf(s[i + 1])
            val c = if (s[i + 2] == '=') -1 else B64.indexOf(s[i + 2])
            val d = if (s[i + 3] == '=') -1 else B64.indexOf(s[i + 3])
            if (a < 0 || b < 0 || (c < 0 && d >= 0) || (i + 4 < s.length && (c < 0 || d < 0)))
                throw Exception("invalid base64")
            out.write((a shl 2) or (b shr 4))
            if (c >= 0) out.write((b shl 4) or (c shr 2))
            if (d >= 0) out.write((c shl 6) or d)
            i += 4
        }
        return out.toByteArray()
    }

    @JvmStatic
    fun hex(b: ByteArray): String {
        val s = StringBuilder()
        for (x in b) s.append(String.format(Locale.ROOT, "%02x", x.toInt() and 255))
        return s.toString()
    }

    @JvmStatic
    fun randomHex(n: Int): String {
        val b = ByteArray(n)
        RNG.nextBytes(b)
        return hex(b)
    }

    private fun pem(type: String, b: ByteArray): String {
        val s = b64(b)
        val o = StringBuilder("-----BEGIN $type-----\n")
        var i = 0
        while (i < s.length) {
            o.append(s.substring(i, minOf(i + 64, s.length))).append('\n')
            i += 64
        }
        return o.append("-----END $type-----\n").toString()
    }

    @Throws(Exception::class)
    private fun parsePem(input: String, type: String): ByteArray {
        val h = "-----BEGIN $type-----"
        val t = "-----END $type-----"
        val s = input.trim()
        if (!s.startsWith(h) || !s.endsWith(t)) throw Exception("invalid PEM")
        return unb64(s.substring(h.length, s.length - t.length))
    }

    @JvmStatic
    @Throws(Exception::class)
    fun create(): JSONObject {
        val gen = KeyPairGenerator.getInstance("EC")
        gen.initialize(ECGenParameterSpec("secp256r1"), RNG)
        val p = gen.generateKeyPair()
        val id = StringBuilder().append(1 + RNG.nextInt(9))
        for (i in 1 until 16) id.append(RNG.nextInt(10))
        return JSONObject()
            .put("deviceId", id.toString())
            .put("machineId", randomHex(16))
            .put("devicePublicKey", pem("PUBLIC KEY", p.public.encoded))
            .put("devicePrivateKey", pem("PRIVATE KEY", p.private.encoded))
    }

    @JvmStatic
    @Throws(Exception::class)
    fun privateKey(pem: String): PrivateKey =
        KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(parsePem(pem, "PRIVATE KEY")))

    @JvmStatic
    @Throws(Exception::class)
    fun publicKey(pem: String): PublicKey =
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(parsePem(pem, "PUBLIC KEY")))

    @JvmStatic
    @Throws(Exception::class)
    fun validate(a: JSONObject) {
        if (!Regex("[1-9][0-9]{15}").matches(a.optString("deviceId")) ||
            !Regex("[0-9a-f]{32}").matches(a.optString("machineId"))
        ) throw Exception("invalid device identity")
        val priv = privateKey(a.optString("devicePrivateKey"))
        val pub = publicKey(a.optString("devicePublicKey"))
        val params = AlgorithmParameters.getInstance("EC")
        params.init(ECGenParameterSpec("secp256r1"))
        val expected = params.getParameterSpec(ECParameterSpec::class.java)
        if (!sameCurve((priv as ECKey).params, expected) || !sameCurve((pub as ECKey).params, expected))
            throw Exception("invalid EC key")
        val challenge = "trae-device-key-pair".toByteArray(StandardCharsets.UTF_8)
        val sig = Signature.getInstance("SHA256withECDSA")
        sig.initSign(priv)
        sig.update(challenge)
        val signed = sig.sign()
        sig.initVerify(pub)
        sig.update(challenge)
        if (!sig.verify(signed)) throw Exception("device keys do not match")
    }

    private fun sameCurve(a: ECParameterSpec?, b: ECParameterSpec?): Boolean =
        a != null && b != null && a.curve == b.curve && a.generator == b.generator &&
            a.order == b.order && a.cofactor == b.cofactor

    @JvmStatic
    @Throws(Exception::class)
    fun proofOf(path: String, clientId: String?, refresh: String?, privatePem: String): JSONObject =
        proofOf(path, clientId, refresh, privatePem, System.currentTimeMillis() / 1000, randomHex(16))

    @JvmStatic
    @Throws(Exception::class)
    fun proofOf(
        path: String, clientId: String?, refresh: String?, privatePem: String,
        at: Long, nonce: String
    ): JSONObject {
        val s = Signature.getInstance("SHA256withECDSA")
        s.initSign(privateKey(privatePem), RNG)
        s.update("POST\n$path\n$clientId\n$refresh\n$at\n$nonce".toByteArray(StandardCharsets.UTF_8))
        return JSONObject()
            .put("Signature", b64(s.sign()))
            .put("Timestamp", at)
            .put("Nonce", nonce)
    }
}