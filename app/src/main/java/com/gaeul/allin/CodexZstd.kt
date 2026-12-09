package com.gaeul.allin

import com.github.luben.zstd.ZstdCompressCtx
import com.github.luben.zstd.ZstdInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI

/**
 * Codex POST /backend-api/codex/responses request-body zstd compression.
 * Mirrors Magpie internal/provider/codex_zstd.go: level 3, 2 MiB window cap
 * (windowLog=21), checksum disabled, applied only to ChatGPT Codex /responses
 * turns and never double-compressed.
 */
internal object CodexZstd {
    const val LEVEL: Int = 3

    /** 2 << 20 = 2 MiB */
    const val WINDOW_LOG: Int = 21
    const val CHECKSUM: Boolean = false

    class WireBody(@JvmField val bytes: ByteArray, @JvmField val compressed: Boolean)

    @JvmStatic
    fun isCodexResponsesUrl(targetUrl: String?): Boolean {
        if (targetUrl.isNullOrBlank()) return false
        return try {
            val u = URI(targetUrl.trim())
            val host = u.host
            val path = u.path
            host != null && "chatgpt.com".equals(host, ignoreCase = true) &&
                "/backend-api/codex/responses" == path
        } catch (invalid: Exception) {
            false
        }
    }

    @JvmStatic
    fun shouldCompress(
        method: String?,
        targetUrl: String?,
        authMode: String?,
        existingContentEncoding: String?
    ): Boolean {
        if (!"POST".equals(method, ignoreCase = true)) return false
        if ("apikey".equals(authMode, ignoreCase = true)) return false
        if (!isCodexResponsesUrl(targetUrl)) return false
        if (existingContentEncoding != null) {
            val trimmed = existingContentEncoding.trim()
            if (trimmed.isNotEmpty() && !"identity".equals(trimmed, ignoreCase = true)) return false
        }
        return true
    }

    @JvmStatic
    @Throws(IOException::class)
    fun compress(plain: ByteArray?): ByteArray {
        val input = plain ?: ByteArray(0)
        try {
            ZstdCompressCtx().use { ctx ->
                ctx.setLevel(LEVEL)
                ctx.setWindowLog(WINDOW_LOG)
                ctx.setChecksum(CHECKSUM)
                return ctx.compress(input)
            }
        } catch (failure: RuntimeException) {
            throw IOException("Codex zstd compression failed", failure)
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun prepare(
        method: String?,
        targetUrl: String?,
        authMode: String?,
        existingContentEncoding: String?,
        plain: ByteArray?
    ): WireBody {
        val input = plain ?: ByteArray(0)
        if (!shouldCompress(method, targetUrl, authMode, existingContentEncoding)) {
            return WireBody(input, false)
        }
        return try {
            WireBody(compress(input), true)
        } catch (unavailable: LinkageError) {
            // Fallback to plain JSON only if native JNI library cannot load on an unsupported ABI.
            WireBody(input, false)
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun decompress(compressed: ByteArray?, maxBytes: Int): ByteArray {
        if (compressed == null || compressed.isEmpty()) return ByteArray(0)
        if (maxBytes < 0) throw IllegalArgumentException("maxBytes < 0")
        try {
            ZstdInputStream(ByteArrayInputStream(compressed)).use { input ->
                ByteArrayOutputStream().use { out ->
                    val buf = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n == -1) break
                        total += n
                        if (total > maxBytes) throw IOException("zstd decompressed payload exceeds limit")
                        out.write(buf, 0, n)
                    }
                    return out.toByteArray()
                }
            }
        } catch (failure: RuntimeException) {
            throw IOException("Codex zstd decompression failed", failure)
        }
    }
}