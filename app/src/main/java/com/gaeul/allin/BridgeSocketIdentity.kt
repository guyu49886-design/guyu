package com.gaeul.allin

import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Pairs each outbound bridge socket with the socket accepted by this in-process listener. */
internal class BridgeSocketIdentity {

    private val pending = ConcurrentHashMap<InetSocketAddress, CountDownLatch>()

    @Throws(IOException::class)
    fun connect(socket: Socket, port: Int, timeoutMs: Int) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong())
        val target = InetSocketAddress(LocalBridge.HOST, port)
        socket.bind(InetSocketAddress(target.address, 0))
        val source = socket.localSocketAddress as InetSocketAddress
        val accepted = CountDownLatch(1)
        if (pending.putIfAbsent(source, accepted) != null) throw IOException("Bridge address already pending")
        try {
            socket.connect(target, minOf(ACCEPT_TIMEOUT_MS, timeoutMs))
            val wait = minOf(
                deadline - System.nanoTime(),
                TimeUnit.MILLISECONDS.toNanos(ACCEPT_TIMEOUT_MS.toLong())
            )
            if (wait <= 0 || !accepted.await(wait, TimeUnit.NANOSECONDS)) {
                throw SocketTimeoutException("Gateway did not accept the bridge connection")
            }
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Bridge connection interrupted")
        } finally {
            pending.remove(source, accepted)
        }
    }

    fun accepted(socket: Socket) {
        if (LocalBridge.HOST != socket.localAddress.hostAddress) return
        val match = pending[socket.remoteSocketAddress]
        match?.countDown()
    }

    companion object {
        private const val ACCEPT_TIMEOUT_MS = 1200

        @JvmStatic
        fun newSocket(): Socket = Socket(Proxy.NO_PROXY)
    }
}