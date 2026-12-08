package com.gaeul.allin

import java.io.BufferedReader
import java.io.EOFException
import java.io.IOException
import java.io.Reader
import java.util.concurrent.atomic.AtomicLong

/**
 * Incremental, bounded SSE framing. There is deliberately no whole-stream size limit.
 * Reservations cover builders, decoded strings and the current downstream frame until the
 * caller requests its next frame/line or closes. Oversubscription fails closed, never waits.
 */
internal class BoundedSseReader : BufferedReader {

    private var held: Long = 0
    private var used: Long = 0
    private var skipLf: Boolean = false
    private var closedFlag: Boolean = false
    private val maxLine: Int
    private val trackBudget: Boolean

    constructor(input: Reader) : this(input, MAX_LINE_CHARS, true)

    constructor(input: Reader, limit: Int) : this(input, limit, true)

    constructor(input: Reader, limit: Int, trackBudget: Boolean) : super(input, 4096) {
        this.maxLine = limit
        this.trackBudget = trackBudget
    }

    class Event internal constructor(
        @JvmField val data: String,
        @JvmField val metadata: String,
        @JvmField val hasData: Boolean
    ) {
        fun wire(transformed: String): String {
            val out = StringBuilder(metadata)
            if (hasData) {
                val lines = transformed.split("\n")
                for (line in lines) out.append("data: ").append(line).append('\n')
            }
            return out.append('\n').toString()
        }
    }

    fun releaseBudget() {
        release()
    }

    private fun reserve() {
        if (!trackBudget) return
        // Conservative eight bytes per character includes builder capacity/copies and UTF-8.
        // Reserve a bounded chunk; only replenishment touches the global atomic.
        if (used == held) {
            while (true) {
                val current = ACTIVE.get()
                var amount = minOf(RESERVATION_BYTES, MAX_ACTIVE_BYTES - current)
                amount -= amount % 8
                if (amount < 8) throw IOException("SSE active framing budget exceeded")
                if (ACTIVE.compareAndSet(current, current + amount)) {
                    held += amount
                    break
                }
            }
        }
        used += 8
    }

    private fun release() {
        if (!trackBudget) return
        val n = held
        held = 0
        used = 0
        if (n != 0L) ACTIVE.addAndGet(-n)
    }

    @Throws(IOException::class)
    private fun readLineInternal(): String? {
        val b = StringBuilder()
        while (true) {
            val c = super.read()
            if (skipLf) {
                skipLf = false
                if (c == '\n'.code) continue
            }
            if (c < 0) return if (b.length == 0) null else b.toString()
            if (c == '\r'.code) {
                skipLf = true
                return b.toString()
            }
            if (c == '\n'.code) return b.toString()
            if (b.length >= maxLine) throw IOException("SSE line buffer limit exceeded")
            reserve()
            b.append(c.toChar())
        }
    }

    @Throws(IOException::class)
    override fun readLine(): String? {
        release()
        try {
            return readLineInternal()
        } catch (t: Throwable) {
            release()
            throw t
        }
    }

    @Throws(IOException::class)
    fun readEvent(): Event? {
        release()
        val data = StringBuilder()
        val meta = StringBuilder()
        var has = false
        var any = false
        var size = 0
        try {
            while (true) {
                val l = readLineInternal()
                if (l == null) {
                    if (has) throw EOFException("Truncated SSE event before blank line")
                    release()
                    return null
                }
                if (l.isEmpty()) {
                    if (any) return Event(data.toString(), meta.toString(), has)
                    continue
                }
                any = true
                size += l.length + 1
                if (size > MAX_EVENT_CHARS) throw IOException("SSE event buffer limit exceeded")
                val colon = l.indexOf(':')
                val field = if (colon < 0) l else l.substring(0, colon)
                var value = if (colon < 0) "" else l.substring(colon + 1)
                if (value.startsWith(" ")) value = value.substring(1)
                if ("data" == field) {
                    if (has) data.append('\n')
                    data.append(value)
                    has = true
                } else {
                    meta.append(l).append('\n')
                }
            }
        } catch (t: Throwable) {
            release()
            throw t
        }
    }

    @Throws(IOException::class)
    override fun close() {
        if (closedFlag) return
        closedFlag = true
        try {
            super.close()
        } finally {
            release()
        }
    }

    companion object {
        @JvmField val MAX_LINE_CHARS: Int = 256 * 1024
        @JvmField val MAX_EVENT_CHARS: Int = 512 * 1024
        @JvmField val MAX_ACTIVE_BYTES: Long = 16L * 1024 * 1024

        private val ACTIVE = AtomicLong()
        private const val RESERVATION_BYTES: Long = 4096L * 8

        @JvmStatic
        fun activeBytes(): Long = ACTIVE.get()
    }
}