package com.gaeul.allin

/** Base64 for media uploads and job IDs, including Android API 24 and 25. */
internal object MediaBase64 {
    private const val STANDARD = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private const val URL = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    @JvmStatic
    fun standard(bytes: ByteArray): String = encode(bytes, STANDARD, true)

    @JvmStatic
    fun urlNoPadding(bytes: ByteArray): String = encode(bytes, URL, false)

    private fun encode(bytes: ByteArray, alphabet: String, padding: Boolean): String {
        val result = StringBuilder((bytes.size + 2) / 3 * 4)
        var i = 0
        while (i < bytes.size) {
            val remaining = bytes.size - i
            val a = bytes[i].toInt() and 255
            val b = if (remaining > 1) bytes[i + 1].toInt() and 255 else 0
            val c = if (remaining > 2) bytes[i + 2].toInt() and 255 else 0
            result.append(alphabet[a ushr 2]).append(alphabet[((a and 3) shl 4) or (b ushr 4)])
            if (remaining > 1) result.append(alphabet[((b and 15) shl 2) or (c ushr 6)])
            else if (padding) result.append('=')
            if (remaining > 2) result.append(alphabet[c and 63])
            else if (padding) result.append('=')
            i += 3
        }
        return result.toString()
    }

    @JvmStatic
    fun decodeStandard(text: String): ByteArray {
        var end = text.length
        while (end > 0 && text[end - 1] == '=') end--
        val padding = text.length - end
        val tail = end % 4
        if (tail == 1 || (padding > 0 && (tail == 0 || padding != 4 - tail)))
            throw IllegalArgumentException("Invalid base64 padding")
        val result = ByteArray((end.toLong() * 6 / 8).toInt())
        var bits = 0
        var count = 0
        var offset = 0
        for (i in 0 until end) {
            val value = STANDARD.indexOf(text[i])
            if (value < 0) throw IllegalArgumentException("Invalid base64 character")
            bits = (bits shl 6) or value
            count += 6
            if (count >= 8) {
                count -= 8
                result[offset++] = (bits ushr count).toByte()
            }
        }
        return result
    }
}