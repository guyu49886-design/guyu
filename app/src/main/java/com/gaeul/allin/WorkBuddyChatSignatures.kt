package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import java.util.TreeSet
import java.util.concurrent.TimeUnit

/** Scoped in-memory round trips for signed Chat tool replies. */
internal class WorkBuddyChatSignatures {
    private val turns = LinkedHashMap<String, Turn>(16, 0.75f, true)

    private class Turn(val fields: String, val reasoning: String) {
        val created: Long = System.nanoTime()
    }

    inner class Tap(private val scope: String, private val request: RequestContext) {
        private val calls = TreeSet<String>()
        private val reasoning = StringBuilder()
        private val fields = JSONObject()
        private var complete = false
        private var ended = false

        private fun merge(incoming: JSONObject) {
            val it = incoming.keys()
            while (it.hasNext()) {
                val key = it.next()
                val next = incoming.optJSONObject(key)
                val prior = fields.optJSONObject(key)
                if (next == null || prior == null) {
                    fields.put(key, incoming.opt(key))
                    continue
                }
                val sub = next.keys()
                while (sub.hasNext()) {
                    val child = sub.next()
                    prior.put(child, next.opt(child))
                }
            }
        }

        fun event(data: String) {
            if (ended || request.isCancelled) return
            if ("[DONE]" == data) {
                ended = true
                val detail = fields.optJSONObject("reasoning_detail")
                if (complete && calls.isNotEmpty() && detail != null &&
                    detail.opt("content_signature") is String &&
                    detail.optString("content_signature").isNotEmpty() &&
                    (!detail.has("text") || detail.opt("text") is String) &&
                    (!fields.has("_meta") || fields.optJSONObject("_meta") != null)
                ) {
                    remember(
                        scope, calls, fields,
                        if (reasoning.length > 0) reasoning.toString() else detail.optString("text", "")
                    )
                }
                return
            }
            if (data.length > MAX_CHARS * 16) {
                ended = true
                return
            }
            try {
                val frame = JSONObject(data)
                if (!frame.isNull("error")) {
                    ended = true
                    return
                }
                val choices = frame.optJSONArray("choices")
                if (choices != null) {
                    for (i in 0 until choices.length()) {
                        val choice = choices.optJSONObject(i) ?: continue
                        if (choice.optInt("index", 0) != 0) continue
                        if (!choice.isNull("finish_reason")) {
                            complete = "tool_calls" == choice.optString("finish_reason")
                        }
                        val value = choice.optJSONObject("delta") ?: choice.optJSONObject("message") ?: continue
                        collect(calls, value.optJSONArray("tool_calls"))
                        val text = value.optString("reasoning_content", value.optString("reasoning", ""))
                        if (text.length > MAX_CHARS - reasoning.length) {
                            ended = true
                            return
                        }
                        reasoning.append(text)
                        val extra = value.optJSONObject("extra_fields")
                        if (extra != null) {
                            merge(extra)
                            if (fields.toString().length > MAX_CHARS) {
                                ended = true
                                return
                            }
                        }
                    }
                }
            } catch (invalid: RuntimeException) {
                ended = true
            }
        }
    }

    @Synchronized
    fun restore(scope: String, body: JSONObject) {
        val messages = body.optJSONArray("messages") ?: return
        for (i in 0 until messages.length()) {
            val message = messages.optJSONObject(i) ?: continue
            if ("assistant" != message.optString("role") || message.has("extra_fields")) continue
            val calls = TreeSet<String>()
            try {
                collect(calls, message.optJSONArray("tool_calls"))
            } catch (invalid: IllegalArgumentException) {
                continue
            }
            if (calls.isEmpty()) continue
            val key = key(scope, calls)
            val turn = turns[key] ?: continue
            if (System.nanoTime() - turn.created > TTL_NANOS) {
                turns.remove(key)
                continue
            }
            val reasoning = message.optString("reasoning", "")
            if (reasoning.isNotEmpty() && reasoning != turn.reasoning) continue
            message.put("extra_fields", JSONObject(turn.fields))
            if (reasoning.isEmpty() && turn.reasoning.isNotEmpty()) message.put("reasoning", turn.reasoning)
        }
    }

    @Synchronized
    private fun remember(scope: String, ids: Set<String>, fields: JSONObject, reasoning: String) {
        turns[key(scope, ids)] = Turn(fields.toString(), reasoning)
        if (turns.size > MAX_TURNS) turns.remove(turns.keys.iterator().next())
    }

    companion object {
        private const val MAX_TURNS = 64
        private const val MAX_CHARS = 65536
        private const val MAX_IDS = 64
        private val TTL_NANOS = TimeUnit.MINUTES.toNanos(20)

        private fun collect(ids: MutableSet<String>, calls: JSONArray?) {
            if (calls == null) return
            for (i in 0 until calls.length()) {
                val call = calls.optJSONObject(i)
                val id = call?.optString("id", "") ?: ""
                if (id.isEmpty()) continue
                if (id.length > 256 || (ids.size >= MAX_IDS && !ids.contains(id))) {
                    throw IllegalArgumentException()
                }
                ids.add(id)
            }
        }

        private fun key(scope: String, ids: Set<String>): String = scope + JSONArray(ids).toString()
    }
}