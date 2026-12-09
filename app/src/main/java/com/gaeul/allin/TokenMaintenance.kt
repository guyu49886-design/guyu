package com.gaeul.allin

import java.util.HashMap
import java.util.HashSet
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.function.BooleanSupplier
import java.util.function.LongSupplier

/** Process-local, best-effort refresh scheduling for a single running gateway. */
internal class TokenMaintenance(
    private val source: Source,
    private val exchange: Exchange,
    private val network: BooleanSupplier,
    private val elapsed: LongSupplier,
    private val wallClock: LongSupplier,
    private val diagnostics: ProviderDiagnostics
) : AutoCloseable {

    class Candidate(
        @JvmField val provider: String,
        @JvmField val identity: String,
        @JvmField val revision: Long,
        @JvmField val expires: Long,
        @JvmField val dueAt: Long
    )

    fun interface Source {
        fun candidates(): List<Candidate>
    }

    fun interface Exchange {
        @Throws(Exception::class)
        fun refresh(candidate: Candidate, ready: BooleanSupplier): Boolean
    }

    class Deferred : Exception()

    class AttemptFailure(
        @JvmField val failure: FailureLayers.Kind,
        @JvmField val retryable: Boolean,
        @JvmField val blocked: Boolean
    ) : Exception()

    private class Retry(
        @JvmField val revision: Long,
        @JvmField val nextAttempt: Long,
        @JvmField val failures: Int
    )

    private val retries = HashMap<String, Retry>()

    @Volatile
    private var closed = false

    private var worker: ScheduledThreadPoolExecutor? = null
    private var wake: ScheduledFuture<*>? = null
    private var wakeGeneration = 0L
    private var nextSweep = 0L

    @Synchronized
    fun start() {
        if (closed || worker != null) return
        val executor = ScheduledThreadPoolExecutor(1) { runnable ->
            Thread(runnable, "token-maintenance").apply { isDaemon = true }
        }
        executor.removeOnCancelPolicy = true
        executor.executeExistingDelayedTasksAfterShutdownPolicy = false
        worker = executor
        signal()
    }

    fun signal() {
        schedule(elapsed.asLong + SIGNAL_DELAY_MS)
    }

    @Synchronized
    private fun schedule(at: Long) {
        val executor = worker
        if (closed || executor == null || at == Long.MAX_VALUE) return
        val delay = Math.max(0L, at - elapsed.asLong)
        // Compare the executor's remaining delay. Its clock can lag elapsed time after deep sleep.
        val current = wake
        if (current != null && current.getDelay(TimeUnit.MILLISECONDS) <= delay) return
        current?.cancel(false)
        val generation = ++wakeGeneration
        wake = executor.schedule({ runWake(generation) }, delay, TimeUnit.MILLISECONDS)
    }

    private fun runWake(generation: Long) {
        synchronized(this) {
            if (closed || generation != wakeGeneration) return
            wake = null
        }
        schedule(sweep())
    }

    private fun ready(): Boolean = !closed && network.asBoolean

    // The executor is serial. Offline tests drive the same pass with a synthetic monotonic clock.
    @Synchronized
    fun sweep(): Long {
        if (closed) return Long.MAX_VALUE
        val now = elapsed.asLong
        val online = ready()
        if (online && now < nextSweep) return nextSweep
        if (online) nextSweep = now + MIN_SWEEP_INTERVAL_MS
        val wall = wallClock.asLong
        val candidates = source.candidates()
        val current = HashSet<String>()
        for (candidate in candidates) current.add(key(candidate))
        retries.keys.retainAll(current)
        var nextWake = Long.MAX_VALUE
        var attempts = 0
        for (candidate in candidates) {
            if (closed) return Long.MAX_VALUE
            val key = key(candidate)
            var previous = retries[key]
            if (previous != null && previous.revision != candidate.revision) {
                retries.remove(key)
                previous = null
            }
            var eligibleAt = now + Math.max(0L, candidate.dueAt - wall)
            if (previous != null) eligibleAt = Math.max(eligibleAt, previous.nextAttempt)
            if (eligibleAt > now || attempts == MAX_ATTEMPTS) {
                nextWake = Math.min(nextWake, eligibleAt)
                continue
            }
            if (!ready()) {
                observe(candidate, ProviderDiagnostics.Schedule.DEFERRED, FailureLayers.Kind.NONE)
                continue
            }
            attempts++
            observe(candidate, ProviderDiagnostics.Schedule.STARTED, FailureLayers.Kind.NONE)
            var retryAt: Long
            try {
                val committed = exchange.refresh(candidate) { ready() }
                observe(
                    candidate,
                    if (committed) ProviderDiagnostics.Schedule.COMPLETED else ProviderDiagnostics.Schedule.SKIPPED,
                    FailureLayers.Kind.NONE
                )
                retryAt = elapsed.asLong + INITIAL_BACKOFF_MS
                retries[key] = Retry(candidate.revision, retryAt, 0)
            } catch (deferred: Deferred) {
                observe(candidate, ProviderDiagnostics.Schedule.DEFERRED, FailureLayers.Kind.NONE)
                retryAt = nextSweep
            } catch (failure: Exception) {
                val observed = failure as? AttemptFailure
                observe(
                    candidate,
                    if (observed != null && observed.blocked) {
                        ProviderDiagnostics.Schedule.SKIPPED
                    } else {
                        ProviderDiagnostics.Schedule.FAILED
                    },
                    observed?.failure ?: FailureLayers.transport(failure)
                )
                val failures = if (previous == null) 1 else Math.min(6, previous.failures + 1)
                val backoff = Math.min(MAX_BACKOFF_MS, INITIAL_BACKOFF_MS shl (failures - 1))
                retryAt = if (observed != null && !observed.retryable) {
                    Long.MAX_VALUE
                } else {
                    elapsed.asLong + backoff
                }
                retries[key] = Retry(candidate.revision, retryAt, failures)
            }
            nextWake = Math.min(nextWake, retryAt)
        }
        // A connectivity callback or resume will restart deadline evaluation after a pause.
        return if (ready()) Math.max(nextSweep, nextWake) else Long.MAX_VALUE
    }

    private fun observe(candidate: Candidate, outcome: ProviderDiagnostics.Schedule, failure: FailureLayers.Kind) {
        diagnostics.recordSchedule(candidate.provider, outcome, failure)
    }

    @Synchronized
    override fun close() {
        closed = true
        // Let any exchange that already crossed the send boundary finish its provider cleanup.
        worker?.shutdown()
    }

    companion object {
        const val MAX_ATTEMPTS: Int = 2
        private const val SIGNAL_DELAY_MS = 10_000L
        private const val MIN_SWEEP_INTERVAL_MS = 30_000L
        private const val INITIAL_BACKOFF_MS = 120_000L
        private const val MAX_BACKOFF_MS = 30 * 60_000L

        @JvmStatic
        private fun key(candidate: Candidate): String = candidate.provider + '/' + candidate.identity
    }
}