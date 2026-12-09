package com.gaeul.allin

import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/** Downloads caller-provided images using only public addresses validated by the connection's DNS resolver. */
internal object DoubaoWorkImageSource {
    private const val MAX_REDIRECTS = 3
    private const val MAX_DOWNLOAD_MS = 30_000L

    private val CLIENT: OkHttpClient = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                requirePublicAnswers(Dns.SYSTEM.lookup(hostname))
        })
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    @JvmStatic
    @Throws(IOException::class)
    fun validateUrl(url: HttpUrl?): HttpUrl {
        if (url == null || url.username.isNotEmpty() || url.password.isNotEmpty() ||
            url.port != (if (url.isHttps) 443 else 80)
        ) throw blocked()
        val host = url.host
        if (host.contains(':') || host.matches(Regex("[0-9.]+"))) {
            if (!publicAddress(InetAddress.getByName(host))) throw blocked()
        }
        return url
    }

    @JvmStatic
    @Throws(UnknownHostException::class)
    fun requirePublicAnswers(addresses: List<InetAddress>): List<InetAddress> {
        if (addresses.isEmpty()) throw UnknownHostException("No public image address")
        for (address in addresses) {
            if (!publicAddress(address)) throw UnknownHostException("Non-public image address")
        }
        return addresses
    }

    private fun publicAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress
        ) return false
        val bytes = address.address
        val first = bytes[0].toInt() and 255
        val second = bytes[1].toInt() and 255
        val third = bytes[2].toInt() and 255
        if (bytes.size == 4) {
            return first != 0 && first < 224 &&
                !(first == 100 && second in 64..127) &&
                !(first == 192 && second == 0 && (third == 0 || third == 2)) &&
                !(first == 192 && second == 88 && third == 99) &&
                !(first == 198 && (second == 18 || second == 19 || (second == 51 && third == 100))) &&
                !(first == 203 && second == 0 && third == 113)
        }
        // Exclude private and special-purpose networks, including IPv4 tunneling prefixes.
        return (first and 0xe0) == 0x20 && !(first == 0x20 && second == 2) &&
            !(first == 0x20 && second == 1 && (third < 2 || (third == 0x0d && (bytes[3].toInt() and 255) == 0xb8))) &&
            !(first == 0x3f && (second and 0xf0) == 0xf0)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun download(value: String, request: RequestContext?): ByteArray {
        var url = validateUrl(value.toHttpUrlOrNull())
        val network = request?.network ?: NetworkPolicy.capture()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(MAX_DOWNLOAD_MS)
        for (redirects in 0..MAX_REDIRECTS) {
            requireDirect(network, url)
            request?.check()
            var remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (request != null) remaining = Math.min(remaining, request.remainingMillis())
            if (remaining <= 0) throw SocketTimeoutException("Image download deadline exceeded")
            val call = CLIENT.newCall(Request.Builder().url(url).header("Accept", "image/*").build())
            call.timeout().timeout(remaining, TimeUnit.MILLISECONDS)
            val cancel = Runnable { call.cancel() }
            request?.onClose(cancel)
            var next: HttpUrl? = null
            try {
                call.execute().use { response ->
                    if (response.isRedirect) {
                        if (redirects == MAX_REDIRECTS) throw blocked()
                        next = resolveRedirect(url, response.header("Location"))
                        return@use
                    }
                    val body = response.body
                    if (!response.isSuccessful || body == null) {
                        throw DoubaoWorkAuth.Failure(
                            502, "image_fetch_failed", "下载图片失败（HTTP " + response.code + "）"
                        )
                    }
                    if (body.contentLength() > DoubaoWorkImage.MAX_IMAGE_BYTES) {
                        throw DoubaoWorkAuth.Failure(400, "image_too_large", "图片超过 20MB 限制")
                    }
                    return DoubaoWorkImage.readBounded(body.byteStream(), DoubaoWorkImage.MAX_IMAGE_BYTES)
                }
            } catch (failure: DoubaoWorkAuth.Failure) {
                throw failure
            } catch (rejected: UnknownHostException) {
                throw blocked()
            } finally {
                request?.removeCleanup(cancel)
            }
            url = next ?: throw blocked()
        }
        throw blocked()
    }

    @JvmStatic
    @Throws(IOException::class)
    fun resolveRedirect(origin: HttpUrl, location: String?): HttpUrl {
        val target = validateUrl(location?.let { origin.resolve(it) })
        if (origin.isHttps && !target.isHttps) throw blocked()
        return target
    }

    @Throws(IOException::class)
    private fun requireDirect(network: NetworkPolicy.Snapshot, url: HttpUrl) {
        var configured = network.httpProxy(url.toUrl())
        val selector = ProxySelector.getDefault()
        if (configured == null && selector != null) {
            val proxies = selector.select(url.toUri())
            configured = if (proxies.isNullOrEmpty()) null else proxies[0]
        }
        if (configured != null && configured.type() != Proxy.Type.DIRECT) {
            throw DoubaoWorkAuth.Failure(
                400, "image_proxy_unsupported", "代理模式下请使用内嵌图片，无法安全校验远程图片目标"
            )
        }
    }

    private fun blocked(): DoubaoWorkAuth.Failure = DoubaoWorkAuth.Failure(
        400, "unsafe_image_url", "远程图片地址不符合安全要求，请提供公网图片地址或内嵌图片"
    )
}