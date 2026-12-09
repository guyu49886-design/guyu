package com.gaeul.allin

import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.nio.channels.ClosedByInterruptException
import java.util.concurrent.CancellationException

/**
 * In-memory coordination for one gateway generation. Storage callbacks must perform durable,
 * identity-and-generation-checked replacement under the same configuration transaction lock
 * used for account edits and restore. Never log credential objects.
 */
internal class MiniMaxLifecycle(private val clock: Clock) {

    class Credentials(
        @JvmField val access: String?,
        @JvmField val refresh: String?,
        @JvmField val expires: Long
    ) {
        init {
            if (access == null || access.isEmpty() || refresh == null || refresh.isEmpty()) {
                throw IllegalArgumentException("incomplete credentials")
            }
        }
    }

    fun interface Refresh {
        @Throws(Exception::class)
        fun run(old: Credentials): Credentials?
    }

    fun interface Persist {
        @Throws(Exception::class)
        fun replace(id: String?, generation: Long, expected: Credentials?, next: Credentials?): Boolean
    }

    fun interface Clock {
        fun now(): Long
    }

    enum class Outcome {
        SUCCESS, REJECTED, UNKNOWN, CANCELLED_BEFORE_SEND, CANCELLED_AFTER_SEND
    }

    class Unavailable : Exception {
        @JvmField
        val locallyUnavailable: Boolean

        constructor(message: String?) : super(message) {
            locallyUnavailable = false
        }

        constructor(message: String?, locallyUnavailable: Boolean) : super(message) {
            this.locallyUnavailable = locallyUnavailable
        }

        companion object {
            private const val serialVersionUID = 1L
        }
    }

    /** Local validation failed before any refresh bytes or journal entries were written. */
    class RefreshNotSent(message: String?, cause: Throwable?) : Exception(message, cause) {
        companion object {
            private const val serialVersionUID = 1L
        }
    }

    internal class Entry(@JvmField val generation: Long, var current: Credentials?) {
        @JvmField
        var valid: Boolean = true
        @JvmField
        var refreshing: Boolean = false
        @JvmField
        var poisoned: Boolean = false
        @JvmField
        var locallyUnavailableWhenPoisoned: Boolean = false
        @JvmField
        var cooldownUntil: Long = 0
    }

    class Lease internal constructor(
        @JvmField val id: String?,
        internal val entry: Entry
    ) {
        @JvmField
        val generation: Long = entry.generation
        @JvmField
        val credentials: Credentials? = entry.current
        internal var finished: Boolean = false
    }

    private val entries = HashMap<String, Entry>()
    private var serial: Long = 0
    private var retired: Boolean = false

    /**
     * Call under config transaction lock when introducing an enabled persisted account.
     * The id must be a stable persisted account id, never a token or array position.
     */
    @Synchronized
    fun register(id: String?, persisted: Credentials?): Long {
        if (retired || id == null || id.isEmpty() || persisted == null) {
            throw IllegalStateException("invalid registration")
        }
        invalidate(id)
        val e = Entry(++serial, persisted)
        entries[id] = e
        return e.generation
    }

    @Synchronized
    fun invalidate(id: String?) {
        val e = entries.remove(id)
        if (e != null) e.valid = false
        (this as Object).notifyAll()
    }

    @Synchronized
    fun retire() {
        retired = true
        for (e in entries.values) e.valid = false
        entries.clear()
        (this as Object).notifyAll()
    }

    private fun live(id: String?, e: Entry): Boolean = !retired && e.valid && entries[id] === e

    @Synchronized
    @Throws(Unavailable::class)
    fun acquire(id: String?): Lease {
        val e = entries[id]
        if (retired || (e != null && !live(id, e))) throw Unavailable("account unavailable")
        if (e == null) throw Unavailable("account unavailable", true)
        requireAvailable(e)
        return Lease(id, e)
    }

    @Throws(Unavailable::class)
    private fun requireAvailable(e: Entry) {
        if (e.poisoned) throw Unavailable("account unavailable", e.locallyUnavailableWhenPoisoned)
        if (e.cooldownUntil > clock.now()) throw Unavailable("account cooling", true)
    }

    /**
     * Force refresh only when the failed request used the current credential snapshot.
     */
    @Synchronized
    @Throws(Exception::class)
    fun refresh(
        observed: Lease,
        force: Boolean,
        leadMillis: Long,
        operation: Refresh,
        persist: Persist
    ): Lease {
        val e = observed.entry
        var old: Credentials? = null
        var decided = false
        while (!decided) {
            if (!live(observed.id, e)) throw Unavailable("account invalidated or cooling")
            requireAvailable(e)
            val current = e.current
            if (current !== observed.credentials) return Lease(observed.id, e)
            if (!force && current != null && current.expires > clock.now() + leadMillis) {
                return Lease(observed.id, e)
            }
            if (!e.refreshing) {
                e.refreshing = true
                old = current
                decided = true
                break
            }
            (this as Object).wait()
        }
        val base = old
        var completed = false
        var provablyNotSent = false
        var locallyUnavailable = false
        try {
            val next: Credentials?
            try {
                next = operation.run(base!!)
            } catch (failure: RefreshNotSent) {
                provablyNotSent = true
                throw failure
            } catch (failure: Exception) {
                val isAuthFailure = failure is MiniMaxAuth.RefreshFailure
                val notSent = isAuthFailure && (failure as MiniMaxAuth.RefreshFailure).definitelyNotSent()
                if (!isAuthFailure && failure !is MiniMaxRefreshJournal.Blocked) throw failure
                provablyNotSent = notSent
                locallyUnavailable = !Thread.currentThread().isInterrupted && cancellationCause(failure) == null
                throw failure
            }
            if (next == null) throw Unavailable("refresh outcome unknown")
            synchronized(this) {
                if (!live(observed.id, e)) throw Unavailable("account invalidated during refresh")
            }
            // External transaction must atomically validate generation and current persisted
            // credentials under the config lock. Never hold this monitor while taking that lock.
            if (!persist.replace(observed.id, e.generation, base, next)) throw Unavailable("persist rejected")
            synchronized(this) {
                if (!live(observed.id, e)) throw Unavailable("account invalidated during persist")
                e.current = next
                completed = true
                return Lease(observed.id, e)
            }
        } finally {
            synchronized(this) {
                // Only keep the entry unpoisoned when the transport proved zero request bytes were sent.
                // Any post-send failure, explicit reject, or unknown error still quarantines the token.
                if (!completed && !provablyNotSent && live(observed.id, e)) {
                    e.poisoned = true
                    e.locallyUnavailableWhenPoisoned = locallyUnavailable
                }
                e.refreshing = false
                (this as Object).notifyAll()
            }
        }
    }

    @Synchronized
    fun isCurrent(lease: Lease?): Boolean {
        if (lease == null) return false
        val e = lease.entry
        return live(lease.id, e) && !e.poisoned && e.current === lease.credentials
    }

    /** A logical request may be finished exactly once. No retry is authorized here. */
    @Synchronized
    fun finish(lease: Lease?, outcome: Outcome, cooldownMillis: Long): Boolean {
        if (lease == null || lease.finished) return false
        lease.finished = true
        val e = lease.entry
        if (live(lease.id, e) && cooldownMillis > 0 &&
            outcome != Outcome.SUCCESS && outcome != Outcome.CANCELLED_BEFORE_SEND
        ) {
            val now = clock.now()
            e.cooldownUntil = Math.max(
                e.cooldownUntil,
                if (now > Long.MAX_VALUE - cooldownMillis) Long.MAX_VALUE else now + cooldownMillis
            )
        }
        return true
    }

    companion object {
        @JvmStatic
        fun cancellationCause(failure: Throwable?): Throwable? {
            var cause: Throwable? = failure
            while (cause != null) {
                if (cause is InterruptedException || cause is ClosedByInterruptException ||
                    (cause is InterruptedIOException && cause !is SocketTimeoutException) ||
                    cause is CancellationException
                ) return cause
                cause = cause.cause
            }
            return null
        }
    }
}
