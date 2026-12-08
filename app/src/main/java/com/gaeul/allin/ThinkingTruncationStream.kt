package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

/** Narrow client compatibility for a reasoning-only Chat SSE stopped by token limit. */
internal class ThinkingTruncationStream(source: InputStream) : InputStream() {

    private val input: BufferedReader = BoundedSseReader(InputStreamReader(source, StandardCharsets.UTF_8))
    private var buffer: ByteArray = ByteArray(0)
    private var offset = 0
    private var reasoning = false
    private var content = false
    private var tools = false

    @Throws(IOException::class)
    private fun fill(): Boolean {
        while (offset >= buffer.size) {
            val line = input.readLine() ?: return false
            var emitted = line
            if (line.startsWith("data:")) {
                val raw = line.substring(5).trim()
                if (raw.isNotEmpty() && "[DONE]" != raw) {
                    try {
                        val j = JSONObject(raw)
                        val cs = j.optJSONArray("choices")
                        if (j.has("error") && !j.isNull("error")) tools = true
                        if (cs != null && cs.length() == 1) {
                            val c = cs.optJSONObject(0)
                            val d = c?.optJSONObject("delta")
                            if (d != null) {
                                val r = d.opt("reasoning_content")
                                val t = d.opt("content")
                                if (r is String && r.isNotEmpty()) reasoning = true
                                if (t is String && t.isNotEmpty()) content = true
                                val toolCalls = d.optJSONArray("tool_calls")
                                if ((toolCalls != null && toolCalls.length() > 0) ||
                                    (d.has("function_call") && !d.isNull("function_call")) ||
                                    (d.has("refusal") && !d.isNull("refusal"))
                                ) tools = true
                            }
                            if (c != null && "length" == c.optString("finish_reason") &&
                                reasoning && !content && !tools
                            ) {
                                val injected = JSONObject(j.toString())
                                val ic = injected.getJSONArray("choices").getJSONObject(0)
                                ic.put("delta", JSONObject().put("content", NOTICE))
                                ic.put("finish_reason", JSONObject.NULL)
                                c.put("finish_reason", "stop")
                                emitted = "data: " + injected.toString() + "\n\ndata: " + j.toString()
                                content = true
                            }
                        } else if (cs != null && cs.length() > 1) {
                            tools = true
                        }
                    } catch (ignored: RuntimeException) {
                        tools = true
                    }
                }
            }
            buffer = (emitted + "\n").toByteArray(StandardCharsets.UTF_8)
            offset = 0
        }
        return true
    }

    @Throws(IOException::class)
    override fun read(): Int = if (fill()) (buffer[offset++].toInt() and 255) else -1

    @Throws(IOException::class)
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (!fill()) return -1
        val n = minOf(len, buffer.size - offset)
        System.arraycopy(buffer, offset, b, off, n)
        offset += n
        return n
    }

    @Throws(IOException::class)
    override fun close() {
        input.close()
    }

    companion object {
        @JvmField
        val NOTICE: String = "（思考输出已达到上限，未生成正文）"
    }
}