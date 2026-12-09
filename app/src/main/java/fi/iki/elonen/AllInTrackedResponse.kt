package fi.iki.elonen

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/** Delegates framing unchanged; releases admission only after the complete HTTP send exits. */
class AllInTrackedResponse @JvmOverloads constructor(
    private val delegate: NanoHTTPD.Response,
    private val completed: Runnable,
    private val observer: DeliveryObserver? = null
) : NanoHTTPD.Response(delegate.status, delegate.mimeType, null, 0) {

    /** Optional body notification after HTTP framing and the final flush. */
    interface WriteCompletion {
        fun onWriteStart() {}

        fun onWriteComplete(success: Boolean)
    }

    interface DeliveryObserver {
        fun headers()
        fun body()
        fun failed()
    }

    private val released = AtomicBoolean()

    private fun release() {
        if (released.compareAndSet(false, true)) completed.run()
    }

    override fun send(output: OutputStream) {
        val writeFailed = booleanArrayOf(false)
        var returned = false
        val checked = object : OutputStream() {
            private var headerMatch = 0
            private var headersDone = false

            private fun observed(bytes: ByteArray, off: Int, len: Int) {
                val obs = observer ?: return
                var i = off
                while (i < off + len) {
                    if (headersDone) {
                        obs.body()
                        return
                    }
                    val b = bytes[i].toInt() and 255
                    headerMatch = when {
                        headerMatch == 0 && b == 13 -> 1
                        headerMatch == 1 && b == 10 -> 2
                        headerMatch == 2 && b == 13 -> 3
                        headerMatch == 3 && b == 10 -> 4
                        else -> 0
                    }
                    if (headerMatch == 4) {
                        headersDone = true
                        obs.headers()
                    }
                    i++
                }
            }

            @Throws(IOException::class)
            override fun write(b: Int) {
                try {
                    output.write(b)
                    observed(byteArrayOf(b.toByte()), 0, 1)
                } catch (e: IOException) {
                    writeFailed[0] = true
                    observer?.failed()
                    throw e
                }
            }

            @Throws(IOException::class)
            override fun write(b: ByteArray, off: Int, len: Int) {
                try {
                    output.write(b, off, len)
                    observed(b, off, len)
                } catch (e: IOException) {
                    writeFailed[0] = true
                    observer?.failed()
                    throw e
                }
            }

            @Throws(IOException::class)
            override fun flush() {
                try {
                    output.flush()
                } catch (e: IOException) {
                    writeFailed[0] = true
                    observer?.failed()
                    throw e
                }
            }
        }
        try {
            val body = delegate.data
            if (body is WriteCompletion) body.onWriteStart()
            delegate.send(checked)
            returned = true
        } finally {
            try {
                val body = delegate.data
                if (body is WriteCompletion) body.onWriteComplete(returned && !writeFailed[0])
            } finally {
                try {
                    delegate.close()
                } catch (ignored: IOException) {
                } finally {
                    release()
                }
            }
        }
    }

    @Throws(IOException::class)
    override fun close() {
        try {
            if (!released.get() && delegate.data is WriteCompletion)
                (delegate.data as WriteCompletion).onWriteComplete(false)
        } finally {
            try {
                delegate.close()
            } finally {
                release()
            }
        }
    }

    override fun addHeader(name: String?, value: String?) {
        delegate.addHeader(name, value)
    }

    override fun closeConnection(close: Boolean) {
        delegate.closeConnection(close)
    }

    override fun isCloseConnection(): Boolean = delegate.isCloseConnection

    override fun getData(): InputStream? = delegate.data

    override fun getHeader(name: String?): String? = delegate.getHeader(name)

    override fun getMimeType(): String? = delegate.mimeType

    override fun getRequestMethod(): NanoHTTPD.Method? = delegate.requestMethod

    override fun getStatus(): NanoHTTPD.Response.IStatus? = delegate.status

    override fun setGzipEncoding(gzip: Boolean) {
        delegate.setGzipEncoding(gzip)
    }

    override fun setKeepAlive(keepAlive: Boolean) {
        delegate.setKeepAlive(keepAlive)
    }

    override fun setChunkedTransfer(chunked: Boolean) {
        delegate.setChunkedTransfer(chunked)
    }

    override fun setData(data: InputStream?) {
        delegate.data = data
    }

    override fun setMimeType(mime: String?) {
        delegate.mimeType = mime
    }

    override fun setRequestMethod(method: NanoHTTPD.Method?) {
        delegate.requestMethod = method
    }

    override fun setStatus(status: NanoHTTPD.Response.IStatus?) {
        delegate.status = status
    }
}