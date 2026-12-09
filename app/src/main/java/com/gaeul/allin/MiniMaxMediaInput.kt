package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.regex.Pattern
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal class MiniMaxMediaInput private constructor() {

    class UploadForm(
        @JvmField val boundary: String,
        @JvmField val start: ByteArray,
        @JvmField val end: ByteArray
    )

    companion object {
        @JvmField
        val MAX_VIDEO_BYTES: Long = 256L * 1024 * 1024

        private val BOUNDARY = Pattern.compile("(?i)(?:^|;)\\s*boundary=(?:\"([^\"]+)\"|([^;\\s]+))")
        private val DISPOSITION = Pattern.compile(
            "(?i)^Content-Disposition: *form-data; *name=\"([^\"]+)\"(?:; *filename=\"([^\"]*)\")? *$"
        )

        @JvmStatic
        fun multipart(contentType: String?): Boolean =
            contentType != null && contentType.lowercase(Locale.ROOT).startsWith("multipart/form-data;")

        @JvmStatic
        @Throws(MiniMaxMedia.Failure::class)
        fun parse(raw: String?, contentType: String?): JSONObject {
            try {
                if (!multipart(contentType)) {
                    val text = raw!!
                    BoundedStrictJson(text).run()
                    return JSONObject(text)
                }
                return parseMultipart(raw!!, contentType!!)
            } catch (invalid: Exception) {
                if (invalid is MiniMaxMedia.Failure) throw invalid
                throw MiniMaxMedia.Failure(400, "Invalid MiniMax media request body")
            }
        }

        // Ingress hands multipart bytes over in ISO-8859-1 for a lossless, bounded parse.
        @Throws(Exception::class)
        private fun parseMultipart(raw: String, type: String): JSONObject {
            val boundary = BOUNDARY.matcher(type)
            if (!boundary.find()) throw IllegalArgumentException()
            val token: String = boundary.group(1) ?: boundary.group(2)
            if (!token.matches(Regex("[A-Za-z0-9'()+_,./:=? -]{1,70}"))) throw IllegalArgumentException()
            val marker = "--$token"
            val fields = JSONObject()
            val images = JSONArray()
            var at = 0
            for (count in 0 until 48) {
                if (!raw.startsWith(marker, at)) throw IllegalArgumentException()
                at += marker.length
                if (raw.substring(at) == "--\r\n" || raw.substring(at) == "--") {
                    if (images.length() > 0) {
                        if (fields.has("reference_images")) throw IllegalArgumentException()
                        fields.put("reference_images", images)
                    }
                    return fields
                }
                if (!raw.startsWith("\r\n", at)) throw IllegalArgumentException()
                val headersEnd = raw.indexOf("\r\n\r\n", at + 2)
                if (headersEnd < 0 || headersEnd - at > 8192) throw IllegalArgumentException()
                var name: String? = null
                var file: String? = null
                var mime = ""
                for (header in raw.substring(at + 2, headersEnd).split("\r\n")) {
                    val disposition = DISPOSITION.matcher(header)
                    if (disposition.matches() && name == null) {
                        name = disposition.group(1)
                        file = disposition.group(2)
                    } else if (header.regionMatches(0, "Content-Type:", 0, 13, ignoreCase = true) && mime.isEmpty()) {
                        mime = header.substring(13).trim().lowercase(Locale.ROOT)
                    } else {
                        throw IllegalArgumentException()
                    }
                }
                val fieldName: String = name ?: throw IllegalArgumentException()
                val from = headersEnd + 4
                var end = raw.indexOf("\r\n$marker", from)
                while (end >= 0 && !raw.startsWith("\r\n", end + 2 + marker.length) &&
                    !raw.startsWith("--", end + 2 + marker.length)
                ) end = raw.indexOf("\r\n$marker", end + 1)
                if (end < 0) throw IllegalArgumentException()
                val data = raw.substring(from, end).toByteArray(StandardCharsets.ISO_8859_1)
                if (file != null) {
                    if ("mask" == fieldName) {
                        throw MiniMaxMedia.Failure(400, "MiniMax Image does not support mask edits")
                    }
                    if (data.isEmpty() || !mime.matches(Regex("image/(jpeg|png|webp|heic|heif)"))) {
                        throw IllegalArgumentException()
                    }
                    val encoded = "data:$mime;base64," + MediaBase64.standard(data)
                    if ("image" == fieldName || "image[]" == fieldName ||
                        "reference_images" == fieldName || "reference_images[]" == fieldName
                    ) {
                        if (images.length() >= 10) throw IllegalArgumentException()
                        images.put(encoded)
                    } else if (fieldName.matches(Regex("input_reference|input_image|last_frame|last_frame_image")) &&
                        !fields.has(fieldName)
                    ) {
                        fields.put(fieldName, encoded)
                    } else {
                        throw IllegalArgumentException()
                    }
                } else {
                    if (fields.has(fieldName)) throw IllegalArgumentException()
                    val value = BoundedResponse.utf8(data)
                    if ("reference_images" == fieldName) fields.put(fieldName, JSONArray(value))
                    else fields.put(fieldName, value)
                }
                at = end + 2
            }
            throw IllegalArgumentException()
        }

        @JvmStatic
        fun modelExposed(exposed: JSONObject?, id: String): Boolean {
            if (exposed == null || !exposed.optBoolean("enabled", false)) return true
            val items = exposed.optJSONArray("items", null)
            var i = 0
            while (items != null && i < items.length()) {
                if (id == items.optString(i)) return true
                i++
            }
            return false
        }

        @JvmStatic
        @Throws(Exception::class)
        fun handle(task: String, model: String, account: String, caller: String, key: String): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
            val id = "$model::$task"
            val material = JSONArray().put("minimax-cn-video/v1").put(id).put(account).put(caller).toString()
            val tag = mac.doFinal(material.toByteArray(StandardCharsets.UTF_8))
            return id + "." + MediaBase64.urlNoPadding(tag)
        }

        @JvmStatic
        @Throws(Exception::class)
        fun matches(handle: String, task: String, model: String, account: String, caller: String, key: String): Boolean =
            account.isNotEmpty() && MessageDigest.isEqual(
                handle.toByteArray(StandardCharsets.UTF_8),
                handle(task, model, account, caller, key).toByteArray(StandardCharsets.UTF_8)
            )

        // The gateway never fetches a client reference URL itself. Signed upload/downloads use
        // known MiniMax and object-storage hosts, with no authentication headers or redirects.
        @JvmStatic
        @Throws(Exception::class)
        fun checkAssetHost(url: String) {
            if (!MiniMaxMedia.https(url)) throw MiniMaxMedia.upstream("Invalid MiniMax media transfer URL")
            val host = (URI(url).host ?: "").lowercase(Locale.ROOT)
            if (!(host.matches(
                    Regex("(?:[a-z0-9-]+\\.)*(?:minimax\\.cn|minimaxi\\.com|minimax\\.io|hailuoai\\.video|minimax-cdn\\.com")
                ) || host.matches(Regex("[a-z0-9-]+\\.oss-[a-z0-9-]+\\.aliyuncs\\.com")))
            ) {
                throw MiniMaxMedia.upstream("MiniMax media transfer host is not allowlisted")
            }
        }

        @JvmStatic
        @Throws(MiniMaxMedia.Failure::class)
        fun uploadForm(fields: JSONObject?, field: String, mime: String, length: Int): UploadForm {
            if (!field.matches(Regex("[a-zA-Z0-9_.-]{1,80}")) || length <= 0 ||
                !mime.matches(Regex("image/(jpeg|png|webp|heic|heif)"))
            ) throw MiniMaxMedia.upstream("Invalid MiniMax signed upload form")
            val boundary = "AllIn" + UUID.randomUUID().toString().replace("-", "")
            val prefix = StringBuilder()
            if (fields != null) {
                val it = fields.keys()
                while (it.hasNext()) {
                    val name = it.next()
                    val value = fields.opt(name)
                    if (!name.matches(Regex("[A-Za-z0-9_.-]{1,80}")) || value !is String ||
                        prefix.length > 128 * 1024
                    ) throw MiniMaxMedia.upstream("Invalid MiniMax signed upload form")
                    prefix.append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=\"")
                        .append(name).append("\"\r\n\r\n").append(value).append("\r\n")
                }
            }
            prefix.append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=\"")
                .append(field).append("\"; filename=\"reference.").append(mime.substring(6))
                .append("\"\r\nContent-Type: ").append(mime).append("\r\n\r\n")
            return UploadForm(
                boundary,
                prefix.toString().toByteArray(StandardCharsets.UTF_8),
                ("\r\n--$boundary--\r\n").toByteArray(StandardCharsets.US_ASCII)
            )
        }
    }
}
