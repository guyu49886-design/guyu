package com.gaeul.allin

import java.io.IOException
import java.net.HttpURLConnection

/** Provider-local seam for GatewayServer; never changes transport behavior for other providers. */
object WorkBuddyNativeGatewayTransport {

    fun interface ConnectionFactory {
        @Throws(IOException::class)
        fun open(url: String): HttpURLConnection
    }

    @JvmStatic
    @Throws(IOException::class)
    fun execute(request: WorkBuddyNativeTransport.Request, factory: ConnectionFactory): WorkBuddyNativeTransport.Response =
        WorkBuddyNativeTransport.execute(request) { url -> factory.open(url) }

    @JvmStatic
    fun connection(response: WorkBuddyNativeTransport.Response?): HttpURLConnection? =
        response?.connection()
}