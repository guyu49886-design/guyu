package com.gaeul.allin

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/** Bounded ordinary responses; never used to aggregate a successful inference SSE stream. */
internal object BoundedResponse {
    @JvmField
    val MAX_BYTES: Int = 8 * 1024 * 1024

    @JvmStatic
    @Throws(IOException::class)
    fun utf8(bytes: ByteArray): String =
        try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (bad: CharacterCodingException) {
            throw IOException("invalid response UTF-8")
        }

    @JvmStatic
    @Throws(IOException::class)
    fun readUtf8(input: InputStream?, maxBytes: Int, timeoutMillis: Long): String {
        if (input == null) return ""
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(maxOf(1L, timeoutMillis))
        input.use { stream ->
            ByteArrayOutputStream().use { out ->
                val buffer = ByteArray(8192)
                while (true) {
                    check(deadline)
                    var want = minOf(buffer.size, maxBytes - out.size() + 1)
                    // Do not ask a filtering stream to fill a whole buffer while a peer trickles bytes.
                    // Its socket read timeout still bounds a completely idle individual read.
                    want = minOf(want, maxOf(1, stream.available()))
                    val n = stream.read(buffer, 0, want)
                    check(deadline)
                    if (n < 0) break
                    if (n == 0) continue
                    if (n > maxBytes - out.size()) throw IOException("response body too large")
                    out.write(buffer, 0, n)
                }
                return utf8(out.toByteArray())
            }
        }
    }

    @Throws(IOException::class)
    private fun check(deadline: Long) {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("response cancelled")
        if (System.nanoTime() - deadline >= 0) throw SocketTimeoutException("response deadline exceeded")
    }
}