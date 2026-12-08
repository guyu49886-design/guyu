package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.function.Consumer

/** Response name restoration helpers for the WorkBuddy Chat compatibility policy. */
object WorkBuddyChatResponsePolicy {

    /** Restores names on JSON or SSE response text through its request-local map. */
    @JvmStatic
    fun restore(prepared: WorkBuddyChatPolicy.Prepared?, contentType: String?, response: String?): String? =
        if (prepared == null) response else prepared.restoreResponse(contentType, response)

    /** Restores names on a parsed OpenAI response or one streamed Chat chunk. */
    @JvmStatic
    fun restoreChatObject(response: JSONObject?, upstreamToClient: Map<String, String>?) {
        if (response == null || upstreamToClient == null || upstreamToClient.isEmpty()) return
        val choices = response.optJSONArray("choices")
        var i = 0
        while (choices != null && i < choices.length()) {
            val choice = choices.optJSONObject(i)
            i++
            if (choice == null) continue
            restoreCalls(choice.optJSONObject("message"), upstreamToClient)
            restoreCalls(choice.optJSONObject("delta"), upstreamToClient)
        }
    }

    /** Decode UTF-8 incrementally, restore whole SSE events, then let existing bridges consume them. */
    @JvmStatic
    fun restoreStream(prepared: WorkBuddyChatPolicy.Prepared?, source: InputStream): InputStream =
        restoreStream(prepared, source, null)

    @JvmStatic
    fun restoreStream(
        prepared: WorkBuddyChatPolicy.Prepared?, source: InputStream, observer: Consumer<String>?
    ): InputStream {
        if (prepared == null || (prepared.upstreamToClientNames().isEmpty() && observer == null)) return source
        return object : InputStream() {
            private val reader = InputStreamReader(source, StandardCharsets.UTF_8)
            private val restorer = prepared.newSseRestorer(observer)
            private val chars = CharArray(2048)
            private var ready: ByteArray = ByteArray(0)
            private var position = 0
            private var eof = false

            @Throws(IOException::class)
            private fun fill(): Boolean {
                while (position == ready.size && !eof) {
                    val count = reader.read(chars)
                    eof = count < 0
                    val restored: String = try {
                        restorer.feed(if (eof) null else String(chars, 0, count), eof)
                    } catch (invalid: RuntimeException) {
                        throw IOException("Invalid WorkBuddy Chat SSE", invalid)
                    }
                    ready = restored.toByteArray(StandardCharsets.UTF_8)
                    position = 0
                }
                return position < ready.size
            }

            @Throws(IOException::class)
            override fun read(): Int = if (fill()) (ready[position++].toInt() and 255) else -1

            @Throws(IOException::class)
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                if (offset < 0 || length < 0 || offset > bytes.size - length)
                    throw IndexOutOfBoundsException()
                if (length == 0) return 0
                if (!fill()) return -1
                val count = minOf(length, ready.size - position)
                System.arraycopy(ready, position, bytes, offset, count)
                position += count
                return count
            }

            @Throws(IOException::class)
            override fun close() {
                reader.close()
            }
        }
    }

    private fun restoreCalls(message: JSONObject?, names: Map<String, String>) {
        val calls = message?.optJSONArray("tool_calls")
        var i = 0
        while (calls != null && i < calls.length()) {
            val call = calls.optJSONObject(i)
            i++
            val fn = call?.optJSONObject("function") ?: continue
            val original = names[fn.optString("name", "")]
            if (original != null) fn.put("name", original)
        }
    }
}