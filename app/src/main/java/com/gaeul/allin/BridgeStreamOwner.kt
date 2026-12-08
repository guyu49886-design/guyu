package com.gaeul.allin

/** One page-owned test stream; this never cancels independent gateway clients. */
internal class BridgeStreamOwner : AutoCloseable {

    class Ticket internal constructor(id: String, generation: Long, timeout: Int) {
        @JvmField val id: String = id
        @JvmField val generation: Long = generation
        @JvmField val call: LocalBridge.Call = LocalBridge.Call(timeout.toLong())
    }

    private var generation: Long = 0
    private var active: Ticket? = null
    private var closed: Boolean = false

    @Synchronized
    fun begin(id: String?, timeout: Int): Ticket? {
        if (closed || active != null || id == null || !Regex("[A-Za-z0-9_-]{1,128}").matches(id)) return null
        val t = Ticket(id, ++generation, timeout)
        active = t
        return t
    }

    @Synchronized
    fun activeId(id: String?): Boolean = active != null && active!!.id == id

    @Synchronized
    fun accepts(ticket: Ticket?): Boolean =
        !closed && ticket != null && ticket.generation == generation

    @Synchronized
    fun finished(ticket: Ticket?) {
        if (active === ticket) active = null
    }

    fun cancel(id: String) {
        var old: Ticket? = null
        synchronized(this) {
            val a = active
            if (a == null || a.id != id) return
            old = a
            active = null
            generation++
        }
        old?.call?.cancel()
    }

    fun cancelAll() {
        var old: Ticket? = null
        synchronized(this) {
            old = active
            active = null
            generation++
        }
        old?.call?.cancel()
    }

    override fun close() {
        synchronized(this) { closed = true }
        cancelAll()
    }
}