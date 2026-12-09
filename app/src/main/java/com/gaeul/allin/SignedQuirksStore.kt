package com.gaeul.allin

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.RSAPublicKey

/** Offline signed rules and last-known-good store. No configured key means disabled. */
internal class SignedQuirksStore(
    cache: File,
    trust: PublicKey?,
    builtinBytes: ByteArray
) {
    class OlderRulesException : IllegalArgumentException("verified rules are older than current rules")

    private val cache: File = cache
    private val trust: PublicKey? = trust
    private var current: ProviderQuirks.Snapshot
    private var currentPayload: ByteArray

    init {
        val builtin = ProviderQuirks.parse(builtinBytes)
            ?: throw IllegalArgumentException("missing arguments")
        if (trust != null) {
            if (trust !is RSAPublicKey) throw IllegalArgumentException("RSA trust key required")
            val bits = trust.modulus.bitLength()
            if (bits < 2048 || bits > 4096) throw IllegalArgumentException("RSA trust key required")
        }
        this.current = builtin
        this.currentPayload = builtinBytes.clone()
    }

    fun enabled(): Boolean = trust != null

    fun snapshot(): ProviderQuirks.Snapshot = current

    /** Caller supplies exactly one bounded binary envelope; no network or credentials here. */
    @Synchronized
    @Throws(Exception::class)
    fun install(envelope: ByteArray?): Boolean {
        val v = verify(envelope)
        val cmp = compare(v.snapshot.ruleVersion, current.ruleVersion)
        if (cmp < 0) throw OlderRulesException()
        if (cmp == 0) {
            if (!v.payload.contentEquals(currentPayload)) throw IllegalArgumentException("version collision")
            return false
        }
        writeAtomic(envelope!!)
        currentPayload = v.payload.clone()
        current = v.snapshot.withSource("verified-update")
        return true
    }

    @Synchronized
    @Throws(Exception::class)
    fun restore(): Boolean {
        if (!enabled() || !cache.isFile) return false
        val bytes: ByteArray
        FileInputStream(cache).use { input ->
            bytes = readBounded(input, maxEnvelope())
        }
        val v = verify(bytes)
        val cmp = compare(v.snapshot.ruleVersion, current.ruleVersion)
        if (cmp < 0) throw OlderRulesException()
        if (cmp == 0 && !currentPayload.contentEquals(v.payload)) {
            throw IllegalArgumentException("version collision")
        }
        if (cmp == 0) return false
        currentPayload = v.payload.clone()
        current = v.snapshot.withSource("verified-cache")
        return true
    }

    @Throws(Exception::class)
    private fun verify(bytes: ByteArray?): Verified {
        if (!enabled()) throw IllegalStateException("updates disabled")
        if (bytes == null || bytes.size > maxEnvelope()) throw IllegalArgumentException("envelope size")
        val input = DataInputStream(ByteArrayInputStream(bytes))
        if (input.readInt() != MAGIC) throw IllegalArgumentException("envelope format")
        val n = input.readInt()
        if (n < 1 || n > ProviderQuirks.MAX_BYTES) throw IllegalArgumentException("payload size")
        val payload = ByteArray(n)
        input.readFully(payload)
        val s = input.readUnsignedShort()
        if (s < 1 || s > MAX_SIGNATURE) throw IllegalArgumentException("signature size")
        val sig = ByteArray(s)
        input.readFully(sig)
        if (input.read() != -1) throw IllegalArgumentException("trailing bytes")
        val verifier = Signature.getInstance("SHA256withRSA")
        verifier.initVerify(trust)
        verifier.update(DOMAIN)
        verifier.update(payload)
        if (!verifier.verify(sig)) throw SecurityException("invalid signature")
        val snapshot = ProviderQuirks.parse(payload) ?: throw IllegalArgumentException("payload parse")
        /* The parser and compare() share one grammar, so a parsed document is always orderable.
           Kept as the second half of that invariant: if the parser ever widens again, the store
           still refuses a version it cannot order instead of installing one. */
        compare(snapshot.ruleVersion, snapshot.ruleVersion)
        return Verified(payload, snapshot)
    }

    private fun writeAtomic(bytes: ByteArray) {
        val dir = cache.absoluteFile.parentFile ?: throw IOException("cache directory missing")
        if (!dir.isDirectory) throw IOException("cache directory missing")
        val tmp = File.createTempFile(".q2-", ".tmp", dir)
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            AtomicConfigFile.replace(tmp, cache)
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    private class Verified(@JvmField val payload: ByteArray, @JvmField val snapshot: ProviderQuirks.Snapshot)

    companion object {
        private const val MAGIC = 0x51524b31
        private const val MAX_SIGNATURE = 512
        private val DOMAIN = byteArrayOf(
            'A'.code.toByte(), 'l'.code.toByte(), 'l'.code.toByte(), 'I'.code.toByte(),
            'n'.code.toByte(), '-'.code.toByte(), 'Q'.code.toByte(), '2'.code.toByte(), 0, 1
        )

        @JvmStatic
        fun maxEnvelope(): Int = 4 + 4 + ProviderQuirks.MAX_BYTES + 2 + MAX_SIGNATURE

        @JvmStatic
        @Throws(IOException::class)
        fun readBounded(input: InputStream, max: Int): ByteArray {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(2048)
            while (true) {
                val n = input.read(buf)
                if (n == -1) break
                if (n == 0) continue
                if (out.size() > max - n) throw IOException("too large")
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        private fun compare(a: String, b: String): Int {
            val x = a.split(".", limit = -1)
            val y = b.split(".", limit = -1)
            if (x.size != 3 || y.size != 3) throw IllegalArgumentException("numeric version required")
            val num = Regex("0|[1-9][0-9]{0,8}")
            for (i in 0 until 3) {
                if (!num.matches(x[i]) || !num.matches(y[i])) {
                    throw IllegalArgumentException("numeric version required")
                }
            }
            for (i in 0 until 3) {
                val z = x[i].toInt().compareTo(y[i].toInt())
                if (z != 0) return z
            }
            return 0
        }
    }
}