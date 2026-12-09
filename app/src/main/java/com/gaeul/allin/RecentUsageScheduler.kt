package com.gaeul.allin

import java.util.concurrent.TimeUnit

/**
 * Process-local token load; refs must identify provider/model and never contain credentials.
 * No work is scheduled in the background. A lease must be completed or cancelled.
 * At capacity, the oldest idle entry is evicted. If all entries are in flight,
 * previously unseen refs cannot be reserved: reserve/pickAndReserve return null
 * if no eligible tracked ref can be selected. Active entries are never evicted.
 */
class RecentUsageScheduler {

    fun interface Clock {
        fun now(): Long
    }

    internal class Entry(var time: Long, var touched: Long) {
        var score: Double = 0.0
        var inFlight: Int = 0
    }

    private val clock: Clock
    private val entries = HashMap<String, Entry>()
    private var sequence: Long = 0

    constructor() : this(Clock { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) })

    constructor(clock: Clock?) {
        this.clock = clock ?: throw IllegalArgumentException("clock")
    }

    private fun decay(e: Entry, now: Long) {
        if (now > e.time) {
            // Double subtraction avoids overflow for deliberately extreme test clocks.
            e.score *= Math.pow(0.5, (now.toDouble() - e.time.toDouble()) / HALF_LIFE_MS)
            e.time = now
        }
    }

    private fun valid(ref: String?): Boolean = ref != null && ref.isNotEmpty()

    private fun ensure(ref: String, now: Long): Entry? {
        entries[ref]?.let { return it }
        if (entries.size >= LIMIT) {
            var oldest: String? = null
            var age = Long.MAX_VALUE
            for ((key, candidate) in entries) {
                if (candidate.inFlight == 0 && candidate.touched < age) {
                    age = candidate.touched
                    oldest = key
                }
            }
            val victim = oldest ?: return null
            entries.remove(victim)
        }
        val created = Entry(now, ++sequence)
        entries[ref] = created
        return created
    }

    @Synchronized
    fun reserve(ref: String?): Lease? {
        if (!valid(ref)) return null
        val now = clock.now()
        val e = ensure(ref!!, now) ?: return null
        decay(e, now)
        e.inFlight++
        e.touched = ++sequence
        return Lease(this, ref, e)
    }

    /** Atomic selection and reservation; equal loads retain input order. */
    @Synchronized
    fun pickAndReserve(orderedEligibleRefs: List<String>?): Lease? {
        if (orderedEligibleRefs == null) return null
        val now = clock.now()
        var best: String? = null
        var bestLoad = Double.POSITIVE_INFINITY
        var hasIdle = entries.size < LIMIT
        if (!hasIdle) {
            for (e in entries.values) {
                if (e.inFlight == 0) {
                    hasIdle = true
                    break
                }
            }
        }
        for (ref in LinkedHashSet(orderedEligibleRefs)) {
            if (!valid(ref)) continue
            val e = entries[ref]
            if (e == null && !hasIdle) continue
            if (e != null) decay(e, now)
            val load = if (e == null) 0.0 else e.score + e.inFlight * RESERVATION
            if (best == null || load < bestLoad) {
                best = ref
                bestLoad = load
            }
        }
        val chosen = best ?: return null
        val e = ensure(chosen, now) ?: return null
        e.inFlight++
        e.touched = ++sequence
        return Lease(this, chosen, e)
    }

    /** Diagnostic ordering only: does not reserve, insert, or evict. */
    @Synchronized
    fun order(refs: List<String>?): List<String> {
        if (refs == null) return emptyList()
        val now = clock.now()
        val result = ArrayList<String>()
        for (ref in LinkedHashSet(refs)) if (valid(ref)) result.add(ref)
        result.sortWith { a: String, b: String -> load(a, now).compareTo(load(b, now)) }
        return result
    }

    private fun load(ref: String, now: Long): Double {
        val e = entries[ref] ?: return 0.0
        decay(e, now)
        return e.score + e.inFlight * RESERVATION
    }

    @Synchronized
    internal fun score(ref: String): Double {
        val e = entries[ref] ?: return 0.0
        decay(e, clock.now())
        return e.score
    }

    @Synchronized
    internal fun inFlight(ref: String): Int = entries[ref]?.inFlight ?: 0

    @Synchronized
    internal fun size(): Int = entries.size

    /** Capture only reported, trustworthy dimensions; reasoning is included in output. */
    private fun weightOf(r: UsageLedger.Row?): Double {
        if (r != null) {
            if (r.status < 200 || r.status >= 300 || (r.err != null && r.err.isNotEmpty())) return 0.0
            val source: String? = r.usageSource
            val known = "known" == source
            val partial = "partial" == source
            var n = 0.0
            if (known || (partial && r.inputKnown)) n += Math.max(0, r.`in`).toDouble()
            if (known || (partial && r.outputKnown)) n += Math.max(0, r.out).toDouble()
            if (r.cacheInputExcludesCache && !r.cacheUnknown && "known" == r.cacheSource) {
                n += Math.max(0, r.cacheRead).toDouble()
                n += Math.max(0, r.cacheWrite).toDouble()
            }
            return if (n > 0) n else 1.0
        }
        return 0.0
    }

    class Lease internal constructor(
        private val owner: RecentUsageScheduler,
        @JvmField val target: String,
        private val entry: Entry
    ) : AutoCloseable {
        private var done = false
        private var rowReceived = false
        private var deliveryRequired = false
        private var deliveryReceived = false
        private var rowWeight = 0.0

        /** Enable the delivery gate before the first complete or deliveryComplete call. */
        fun requiresDelivery(): Boolean = synchronized(owner) { deliveryRequired }

        fun requireDelivery() {
            synchronized(owner) {
                if (done || rowReceived || deliveryReceived) {
                    throw IllegalStateException("delivery gate must be enabled before completion")
                }
                deliveryRequired = true
            }
        }

        /** The first row result is accepted once, even while waiting for delivery. */
        fun complete(row: UsageLedger.Row?): Boolean = synchronized(owner) {
            if (done || rowReceived) return false
            rowWeight = owner.weightOf(row)
            rowReceived = true
            if (rowWeight == 0.0 || !deliveryRequired || deliveryReceived) settle(rowWeight)
            true
        }

        /** First delivery result wins. Failure cancels immediately; success waits for the row. */
        fun deliveryComplete(success: Boolean) {
            synchronized(owner) {
                if (done || deliveryReceived) return
                deliveryReceived = true
                if (!success) settle(0.0)
                else if (rowReceived) settle(rowWeight)
            }
        }

        // owner lock held; never call external code while holding it.
        private fun settle(amount: Double) {
            done = true
            owner.decay(entry, owner.clock.now())
            entry.inFlight--
            entry.score += amount
            entry.touched = ++owner.sequence
        }

        fun cancel() {
            synchronized(owner) {
                if (!done) settle(0.0)
            }
        }

        override fun close() {
            cancel()
        }
    }

    private companion object {
        private const val LIMIT = 4096
        private const val HALF_LIFE_MS = 3600000.0
        private const val RESERVATION = 1024.0
    }
}
