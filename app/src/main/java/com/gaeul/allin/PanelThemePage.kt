package com.gaeul.allin

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets

/** A trusted local page gets the native theme snapshot before any head script runs. */
internal object PanelThemePage {

    @JvmStatic
    fun seed(html: String, dark: Boolean): String {
        val head = html.indexOf("<head>")
        if (head < 0) throw IllegalArgumentException("Local panel head is missing")
        val at = head + "<head>".length
        val script = "\n<script>window.__allinInitialSystemDark=${if (dark) "true" else "false"};</script>\n"
        return html.substring(0, at) + script + html.substring(at)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun readAndSeed(input: InputStream?, dark: Boolean): InputStream {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        input!!.use { source ->
            while (true) {
                val count = source.read(buffer)
                if (count == -1) break
                if (bytes.size() + count > 2 * 1024 * 1024)
                    throw IOException("Local panel exceeds theme bootstrap limit")
                bytes.write(buffer, 0, count)
            }
        }
        val seeded = seed(String(bytes.toByteArray(), StandardCharsets.UTF_8), dark)
        return ByteArrayInputStream(seeded.toByteArray(StandardCharsets.UTF_8))
    }
}