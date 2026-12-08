package com.gaeul.allin

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.nio.channels.SocketChannel

/** An accepted socket's real peer bytes with a numeric display name. No PTR or privilege change. */
internal class NumericPeerSocket(socket: Socket) : Socket() {

    private val delegate: Socket = socket
    private val peer: InetAddress

    init {
        val actual = socket.inetAddress ?: throw IOException("Accepted socket has no peer")
        peer = InetAddress.getByAddress(actual.hostAddress, actual.address)
    }

    override fun getInetAddress(): InetAddress = peer

    override fun getRemoteSocketAddress(): SocketAddress = InetSocketAddress(peer, delegate.port)

    override fun getLocalAddress(): InetAddress = delegate.localAddress

    override fun getLocalSocketAddress(): SocketAddress? = delegate.localSocketAddress

    override fun getPort(): Int = delegate.port

    override fun getLocalPort(): Int = delegate.localPort

    @Throws(IOException::class)
    override fun getInputStream(): InputStream = delegate.getInputStream()

    @Throws(IOException::class)
    override fun getOutputStream(): OutputStream = delegate.getOutputStream()

    @Throws(IOException::class)
    override fun close() { delegate.close() }

    @Throws(IOException::class)
    override fun shutdownInput() { delegate.shutdownInput() }

    @Throws(IOException::class)
    override fun shutdownOutput() { delegate.shutdownOutput() }

    override fun isClosed(): Boolean = delegate.isClosed

    override fun isConnected(): Boolean = delegate.isConnected

    override fun isBound(): Boolean = delegate.isBound

    override fun isInputShutdown(): Boolean = delegate.isInputShutdown

    override fun isOutputShutdown(): Boolean = delegate.isOutputShutdown

    override fun getChannel(): SocketChannel? = delegate.channel

    @Throws(SocketException::class)
    override fun setSoTimeout(timeout: Int) { delegate.soTimeout = timeout }

    @Throws(SocketException::class)
    override fun getSoTimeout(): Int = delegate.soTimeout

    @Throws(SocketException::class)
    override fun setTcpNoDelay(on: Boolean) { delegate.tcpNoDelay = on }

    @Throws(SocketException::class)
    override fun getTcpNoDelay(): Boolean = delegate.tcpNoDelay

    @Throws(SocketException::class)
    override fun setKeepAlive(on: Boolean) { delegate.keepAlive = on }

    @Throws(SocketException::class)
    override fun getKeepAlive(): Boolean = delegate.keepAlive

    @Throws(SocketException::class)
    override fun setSendBufferSize(size: Int) { delegate.sendBufferSize = size }

    @Throws(SocketException::class)
    override fun getSendBufferSize(): Int = delegate.sendBufferSize

    @Throws(SocketException::class)
    override fun setReceiveBufferSize(size: Int) { delegate.receiveBufferSize = size }

    @Throws(SocketException::class)
    override fun getReceiveBufferSize(): Int = delegate.receiveBufferSize

    @Throws(SocketException::class)
    override fun setSoLinger(on: Boolean, linger: Int) { delegate.setSoLinger(on, linger) }

    @Throws(SocketException::class)
    override fun getSoLinger(): Int = delegate.soLinger

    @Throws(SocketException::class)
    override fun setReuseAddress(on: Boolean) { delegate.reuseAddress = on }

    @Throws(SocketException::class)
    override fun getReuseAddress(): Boolean = delegate.reuseAddress

    @Throws(SocketException::class)
    override fun setOOBInline(on: Boolean) { delegate.oobInline = on }

    @Throws(SocketException::class)
    override fun getOOBInline(): Boolean = delegate.oobInline

    @Throws(SocketException::class)
    override fun setTrafficClass(tc: Int) { delegate.trafficClass = tc }

    @Throws(SocketException::class)
    override fun getTrafficClass(): Int = delegate.trafficClass

    @Throws(IOException::class)
    override fun sendUrgentData(data: Int) { delegate.sendUrgentData(data) }

    @Throws(IOException::class)
    override fun connect(endpoint: SocketAddress?) { delegate.connect(endpoint) }

    @Throws(IOException::class)
    override fun connect(endpoint: SocketAddress?, timeout: Int) { delegate.connect(endpoint, timeout) }

    @Throws(IOException::class)
    override fun bind(bindpoint: SocketAddress?) { delegate.bind(bindpoint) }
}