package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import java.net.URI
import java.util.Locale

/** Cross-protocol image syntax. Validation scans encoded data without decoding it. */
internal object ImageContent {

    class InvalidImage(message: String) : IllegalArgumentException(message)

    private val MIME_EXTRA = "!#$&^_.+-"
    private val B64_ALPHABET = Regex("[A-Za-z0-9+/]")
    private val BASE64_PAD_CHECK = Regex("[A-Za-z0-9+/]*={0,2}")

    @JvmStatic
    fun keys(value: JSONObject, vararg allowed: String) {
        val it = value.keys()
        outer@ while (it.hasNext()) {
            val key = it.next()
            for (a in allowed) if (a == key) continue@outer
            throw InvalidImage("Unsupported image/content field")
        }
    }

    @JvmStatic
    fun validateUrl(value: String?) {
        if (value == null || value.isEmpty()) throw InvalidImage("Image URL is required")
        if (value.startsWith("data:")) {
            val comma = value.indexOf(',')
            if (comma < 0) throw InvalidImage("Invalid image data URI")
            val header = value.substring(5, comma)
            if (!header.endsWith(";base64")) throw InvalidImage("Image data URI requires base64")
            val mime = header.substring(0, header.length - 7)
            // Schema-level MIME syntax, not a claim of provider format support.
            if (!mime.startsWith("image/") || mime.length == 6) throw InvalidImage("Image MIME required")
            for (i in 6 until mime.length) {
                val c = mime[i]
                if (!((c in 'a'..'z') || (c in 'A'..'Z') || (c in '0'..'9') || MIME_EXTRA.indexOf(c) >= 0))
                    throw InvalidImage("Invalid image MIME")
            }
            val n = value.length - comma - 1
            if (n == 0 || n % 4 != 0) throw InvalidImage("Invalid image base64")
            var pads = 0
            for (i in comma + 1 until value.length) {
                val c = value[i]
                if (c == '=') {
                    pads++
                    if (pads > 2 || i < value.length - 2) throw InvalidImage("Invalid image base64")
                } else if (pads > 0 || !B64_ALPHABET.matches(c.toString()))
                    throw InvalidImage("Invalid image base64")
            }
            // Reject non-canonical unused bits without decoding the image.
            if (pads > 0) {
                val c = value[value.length - pads - 1]
                val x = when {
                    c in 'A'..'Z' -> c - 'A'
                    c in 'a'..'z' -> c - 'a' + 26
                    c in '0'..'9' -> c - '0' + 52
                    c == '+' -> 62
                    else -> 63
                }
                if ((pads == 2 && (x and 15) != 0) || (pads == 1 && (x and 3) != 0))
                    throw InvalidImage("Invalid image base64 padding")
            }
            return
        }
        try {
            val lower = value.lowercase(Locale.ROOT)
            if (lower.contains("%0d") || lower.contains("%0a")) throw InvalidImage("Invalid image HTTP URL")
            val uri = URI(value)
            val scheme = uri.scheme
            if (!("http".equals(scheme, ignoreCase = true) || "https".equals(scheme, ignoreCase = true)) ||
                uri.isOpaque || uri.host == null || uri.host.isEmpty() ||
                uri.rawUserInfo != null || uri.rawFragment != null || uri.port > 65535 ||
                uri.rawAuthority == null || uri.rawAuthority.endsWith(":")
            ) throw InvalidImage("Invalid image HTTP URL")
        } catch (e: java.net.URISyntaxException) {
            throw InvalidImage("Invalid image HTTP URL")
        }
    }

    @JvmStatic
    fun chatUrl(part: JSONObject, anthropic: Boolean): String {
        keys(part, "type", "image_url")
        val raw = part.opt("image_url")
        val url: String = when (raw) {
            is String -> raw
            is JSONObject -> {
                keys(raw, "url", "detail")
                if (raw.opt("url") !is String) throw InvalidImage("Image URL is required")
                val u = raw.opt("url") as String
                if (raw.has("detail")) {
                    val d = raw.opt("detail")
                    if (d !is String || !java.util.Arrays.asList("auto", "low", "high").contains(d))
                        throw InvalidImage("Invalid image detail")
                    if (anthropic && "auto" != d)
                        throw InvalidImage("Image detail cannot be represented by Anthropic")
                }
                u
            }
            else -> throw InvalidImage("Image URL is required")
        }
        validateUrl(url)
        return url
    }

    @JvmStatic
    @Throws(Exception::class)
    fun toAnthropic(part: JSONObject): JSONObject {
        val url = chatUrl(part, true)
        val source = JSONObject()
        if (url.startsWith("data:")) {
            val comma = url.indexOf(',')
            source.put("type", "base64")
                .put("media_type", url.substring(5, comma - 7))
                .put("data", url.substring(comma + 1))
        } else {
            source.put("type", "url").put("url", url)
        }
        return JSONObject().put("type", "image").put("source", source)
    }

    // Projection may omit opaque native metadata only behind requiresNative's guard.
    @JvmStatic
    fun needsNative(block: JSONObject): Boolean {
        return try {
            keys(block, "type", "source")
            val src = block.optJSONObject("source") ?: return true
            val type = src.optString("type")
            when (type) {
                "base64" -> keys(src, "type", "media_type", "data")
                "url" -> keys(src, "type", "url")
                else -> return true
            }
            false
        } catch (opaque: IllegalArgumentException) {
            true
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun projectNative(block: JSONObject): JSONObject {
        val src = block.optJSONObject("source") ?: throw InvalidImage("Image source required")
        val type = src.optString("type")
        if ("base64" != type && "url" != type)
            return JSONObject().put("type", "text").put("text", "[Native image omitted from projection]")
        val image = JSONObject().put("type", "image")
        val clean = JSONObject().put("type", type)
        if ("base64" == type) {
            if (src.opt("media_type") !is String || src.opt("data") !is String)
                throw InvalidImage("Image media type and data required")
            clean.put("media_type", src["media_type"]).put("data", src["data"])
        } else {
            if (src.opt("url") !is String) throw InvalidImage("Image URL required")
            clean.put("url", src["url"])
        }
        return fromAnthropic(image.put("source", clean))
    }

    @JvmStatic
    @Throws(Exception::class)
    fun fromAnthropic(block: JSONObject): JSONObject {
        keys(block, "type", "source")
        val src = block.optJSONObject("source") ?: throw InvalidImage("Image source required")
        val url: String
        val kind = src.optString("type")
        if ("base64" == kind) {
            keys(src, "type", "media_type", "data")
            if (src.opt("media_type") !is String || src.opt("data") !is String)
                throw InvalidImage("Image media type and data required")
            url = "data:" + src.getString("media_type") + ";base64," + src.getString("data")
        } else if ("url" == kind) {
            keys(src, "type", "url")
            if (src.opt("url") !is String) throw InvalidImage("Image URL required")
            url = src.getString("url")
            if (url.startsWith("data:")) throw InvalidImage("URL source requires HTTP URL")
        } else {
            throw InvalidImage("Unsupported image source")
        }
        validateUrl(url)
        return JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", url))
    }
}