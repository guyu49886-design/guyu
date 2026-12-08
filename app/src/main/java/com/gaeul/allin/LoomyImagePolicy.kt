package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import java.util.Locale
import java.util.regex.Pattern

/** Loomy chat image compatibility. Pure transformation; callers decide whether to send. */
object LoomyImagePolicy {

    private val V41 = Pattern.compile("v4[.-]1(?![0-9])", Pattern.CASE_INSENSITIVE)

    @JvmStatic
    fun usesTaggedImages(model: String?): Boolean {
        val m = model?.lowercase(Locale.ROOT) ?: ""
        return m.contains("deepseek") && !V41.matcher(m).find()
    }

    /** Returns a deep copy; only data-URI image_url/input_image blocks for legacy DeepSeek change. */
    @JvmStatic
    @Throws(Exception::class)
    fun prepare(input: JSONObject?, model: String?): JSONObject {
        if (input == null) throw IllegalArgumentException("missing request")
        val out = JSONObject(input.toString())
        if (!usesTaggedImages(model)) return out
        val messages = out.optJSONArray("messages")
        var i = 0
        while (messages != null && i < messages.length()) {
            val message = messages.optJSONObject(i)
            val content = message?.optJSONArray("content")
            if (content != null) {
                var j = content.length() - 1
                while (j >= 0) {
                    val part = content.optJSONObject(j)
                    val type = part?.optString("type", "")?.trim()?.lowercase(Locale.ROOT) ?: ""
                    if ("image_url" == type || "input_image" == type) {
                        val image = part?.opt("image_url")
                        val uri = when (image) {
                            is String -> image
                            is JSONObject -> image.optString("url", "")
                            else -> ""
                        }
                        if (uri.startsWith("data:")) {
                            content.remove(j)
                            val tag = "<image_base64>$uri</image_base64>"
                            val previous = if (j > 0) content.optJSONObject(j - 1) else null
                            if (previous != null && "text" == previous.optString("type")) {
                                previous.put("text", previous.optString("text", "") + "\n" + tag)
                            } else {
                                val next = content.optJSONObject(j)
                                if (next != null && "text" == next.optString("type")) {
                                    next.put("text", tag + "\n" + next.optString("text", ""))
                                } else {
                                    // JSONArray.put(index, value) replaces; shift the remaining blocks to insert.
                                    var k = content.length()
                                    while (k > j) {
                                        content.put(k, content.opt(k - 1))
                                        k--
                                    }
                                    content.put(j, JSONObject().put("type", "text").put("text", tag))
                                }
                            }
                        }
                    }
                    j--
                }
            }
            i++
        }
        return out
    }
}