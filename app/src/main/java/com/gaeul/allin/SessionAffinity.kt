package com.gaeul.allin

import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.LinkedHashMap
import java.util.Objects
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Optional, process-local preference. Callers must revalidate every preferred target. */
class SessionAffinity {

    /** monotonic */
    fun interface Clock {
        fun nowMillis(): Long
    }

    enum class State {
        BYPASS, OWNER, WAIT, BOUND
    }

    class Key internal constructor(private val digest: String) {
        override fun equals(o: Any?): Boolean = o is Key && digest == o.digest
        override fun hashCode(): Int = digest.hashCode()
        override fun toString(): String = "SessionAffinity.Key"
    }

    /** Identity values only: never pass a credential secret. */
    class Target(
        @JvmField val provider: String?,
        @JvmField val origin: String?,
        @JvmField val model: String?,
        @JvmField val credentialId: String?
    ) {
        init {
            required(provider)
            required(origin)
            required(model)
            required(credentialId)
        }

        override fun equals(o: Any?): Boolean {
            if (o !is Target) return false
            return provider == o.provider && origin == o.origin && model == o.model && credentialId == o.credentialId
        }

        override fun hashCode(): Int = Objects.hash(provider, origin, model, credentialId)

        override fun toString(): String = "SessionAffinity.Target"
    }

    internal class Entry(now: Long, pendingMillis: Long) {
        val done = CountDownLatch(1)
        @JvmField val started: Long = now
        @JvmField val pendingUntil: Long = now + pendingMillis
        @JvmField var boundAt: Long = 0
        @JvmField var target: Target? = null
    }

    inner class Lease internal constructor(
        @JvmField val state: State,
        @JvmField val preferred: Target?,
        private val key: Key?,
        private val entry: Entry?
    ) : AutoCloseable {

        /** WAIT only; outside the map lock. Reacquire after return, cancellation or timeout. */
        @Throws(InterruptedException::class)
        fun await(millis: Long): Boolean {
            if (state != State.WAIT || millis < 0) throw IllegalStateException()
            return entry!!.done.await(millis, TimeUnit.MILLISECONDS)
        }

        /** OWNER only, after successful complete delivery; false if expired/cleared/replaced. */
        fun bind(target: Target?): Boolean {
            Objects.requireNonNull(target)
            if (state != State.OWNER) return false
            synchronized(this@SessionAffinity) {
                val now = clock.nowMillis()
                val e = entry!!
                if (entries[key] !== e || e.target != null || expired(e, now)) {
                    if (entries[key] === e && e.target == null) remove(key!!, e)
                    return false
                }
                e.target = target
                e.boundAt = now
                e.done.countDown()
                return true
            }
        }

        /** Refresh a successful existing binding without letting a stale reply replace it. */
        fun renew(target: Target?): Boolean {
            if (state == State.OWNER) return bind(target)
            if (state != State.BOUND || target == null) return false
            synchronized(this@SessionAffinity) {
                val now = clock.nowMillis()
                val e = entry!!
                if (entries[key] !== e || expired(e, now) || target != e.target) return false
                e.boundAt = now
                return true
            }
        }

        /** Releasing an owner is idempotent and cannot erase its successful binding. */
        override fun close() {
            if (state != State.OWNER) return
            synchronized(this@SessionAffinity) {
                val e = entry!!
                if (entries[key] === e && e.target == null) remove(key!!, e)
            }
        }
    }

    private val clock: Clock
    private val capacity: Int
    private val ttlMillis: Long
    private val reservationMillis: Long
    private val secret = ByteArray(32)
    private val entries = LinkedHashMap<Key, Entry>(16, 0.75f, true)

    constructor() : this({ System.nanoTime() / 1000000L }, 1024, 30L * 24 * 60 * 60 * 1000L, 60000L)

    constructor(clock: Clock, capacity: Int, ttlMillis: Long, reservationMillis: Long) {
        this.clock = Objects.requireNonNull(clock)
        if (capacity < 1 || ttlMillis < 1 || reservationMillis < 1) throw IllegalArgumentException()
        this.capacity = capacity
        this.ttlMillis = ttlMillis
        this.reservationMillis = reservationMillis
        SecureRandom().nextBytes(secret)
    }

    /** Process-keyed opaque fingerprint for short-lived request metadata. */
    fun fingerprint(value: String?): String {
        if (value == null || value.trim().isEmpty() || value.length > 1024) return ""
        return fingerprintBytes(value.toByteArray(StandardCharsets.UTF_8))
    }

    @JvmName("fingerprintBytes")
    fun fingerprintBytes(value: ByteArray): String {
        return try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(secret, "HmacSHA256"))
            val digest = mac.doFinal(value)
            val out = StringBuilder(64)
            for (b in digest) {
                out.append(Character.forDigit((b.toInt() ushr 4) and 15, 16))
                    .append(Character.forDigit(b.toInt() and 15, 16))
            }
            out.toString()
        } catch (e: Exception) {
            throw IllegalStateException(e)
        }
    }

    /** Only pass an explicitly supplied trusted session header; disabled/missing means bypass. */
    fun key(
        enabled: Boolean,
        explicitSessionHeader: String?,
        scope: String?,
        protocol: String?,
        requestedModel: String?
    ): Key? {
        if (!enabled || explicitSessionHeader == null || explicitSessionHeader.trim().isEmpty()) return null
        val parts = arrayOf(explicitSessionHeader, required(scope), required(protocol), required(requestedModel))
        return try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(secret, "HmacSHA256"))
            for (part in parts) {
                val b = part!!.toByteArray(StandardCharsets.UTF_8)
                mac.update(byteArrayOf((b.size ushr 24).toByte(), (b.size ushr 16).toByte(), (b.size ushr 8).toByte(), b.size.toByte()))
                mac.update(b)
            }
            val digest = mac.doFinal()
            val hex = StringBuilder(64)
            for (b in digest) {
                hex.append(Character.forDigit((b.toInt() ushr 4) and 15, 16))
                    .append(Character.forDigit(b.toInt() and 15, 16))
            }
            Key(hex.toString())
        } catch (e: Exception) {
            throw IllegalStateException(e)
        }
    }

    private fun expired(e: Entry, now: Long): Boolean {
        val target = e.target ?: return now < e.started || now >= e.pendingUntil
        val age = now - e.boundAt
        return age < 0 || age >= ttlMillis
    }

    private fun remove(key: Key, entry: Entry) {
        entries.remove(key)
        entry.done.countDown()
    }

    private fun purge(now: Long) {
        val it = entries.entries.iterator()
        while (it.hasNext()) {
            val e = it.next().value
            if (expired(e, now)) {
                it.remove()
                e.done.countDown()
            }
        }
    }

    /** Nonblocking; WAIT caller may wait bounded by its own request deadline, or bypass. */
    @Synchronized
    fun acquire(key: Key?): Lease = acquire(key, reservationMillis)

    /** A slow first answer may reserve until its bounded request deadline, never forever. */
    @Synchronized
    fun acquire(key: Key?, pendingMillis: Long): Lease {
        if (key == null) return Lease(State.BYPASS, null, null, null)
        val now = clock.nowMillis()
        purge(now)
        val e = entries[key]
        if (e != null) return Lease(if (e.target == null) State.WAIT else State.BOUND, e.target, key, e)
        if (entries.size >= capacity) {
            val it = entries.entries.iterator()
            var evicted = false
            while (it.hasNext()) {
                val old = it.next().value
                if (old.target != null) {
                    it.remove()
                    old.done.countDown()
                    evicted = true
                    break
                }
            }
            if (!evicted) return Lease(State.BYPASS, null, null, null)
        }
        val created = Entry(
            now,
            Math.max(reservationMillis, Math.min(RequestTiming.MAX_REQUEST_MS + 1000L, Math.max(1L, pendingMillis)))
        )
        entries[key] = created
        return Lease(State.OWNER, null, key, created)
    }

    /** Remove a stale preferred target only if it still matches; then reacquire normally. */
    @Synchronized
    fun invalidate(key: Key?, target: Target?) {
        if (key == null || target == null) return
        val e = entries[key]
        if (e != null && target == e.target) remove(key, e)
    }

    /** Call on configuration epoch change, disabling affinity, or restore. */
    @Synchronized
    fun clear() {
        for (e in entries.values) e.done.countDown()
        entries.clear()
    }

    companion object {
        private fun required(s: String?): String {
            if (s == null || s.trim().isEmpty()) throw IllegalArgumentException("identity required")
            return s
        }
    }
}
