package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import java.io.IOException

/** Pure conversion for WorkBuddy chat bodies. The caller must use the returned copy. */
class WorkBuddyRequestPolicy private constructor() {

    companion object {
        private fun bad(s: String): IOException = IOException("WorkBuddy: $s")

        @Throws(IOException::class)
        private fun limit(v: Any?): Long {
            if (v !is Number) throw bad("invalid output limit")
            val d = v.toDouble()
            if (!d.isFinite() || d < 1 || d > Int.MAX_VALUE || d != Math.rint(d)) throw bad("invalid output limit")
            return d.toLong()
        }

        // Exact known harness sentences only; never rewrite user input, tool results,
        // tool identifiers, arguments, or the harness name itself.
        private fun harnessText(text: String): String =
            text.replace(
                Regex("(?im)^You are an AI agent powered by DeepSeek Harness(?=\\.?[ \\t]*(?:$|\\r?$))"),
                "You are an AI agent, powered by DeepSeek Harness"
            ).replace(
                "Web GUI whose URL the runtime context names. When the user refers",
                "Web GUI whose URL the runtime context names. The interface, when the user refers"
            )

        private fun harnessMessage(message: JSONObject) {
            val role = message.optString("role", "")
            if ("system" != role && "assistant" != role) return
            val content = message.opt("content")
            if (content is String) {
                message.put("content", harnessText(content))
            } else if (content is JSONArray) {
                for (i in 0 until content.length()) {
                    val part = content.optJSONObject(i, null)
                    if (part != null && "text" == part.optString("type") && part.opt("text") is String) {
                        part.put("text", harnessText(part.getString("text")))
                    }
                }
            }
        }

        // WorkBuddy 0.2.37: only Kimi K3.1 Pro rejects call-only assistant turns
        // with null/empty text. Do not erase images, user/tool text, or tool payloads.
        private fun callTextModel(model: String?): Boolean =
            model != null && model.matches(Regex("(?i)^kimi-k3\\.1-pro(?:-.*)?$"))

        private fun emptyCallText(value: Any?): Boolean {
            if (value == null || value === JSONObject.NULL || "" == value) return true
            if (value !is JSONArray) return false
            for (i in 0 until value.length()) {
                val part = value.optJSONObject(i, null) ?: return false
                if ("text" != part.optString("type")) return false
                val fields = part.keys()
                while (fields.hasNext()) {
                    val field = fields.next()
                    if ("type" != field && "text" != field) return false
                }
                val text = part.opt("text")
                if (text != null && text !== JSONObject.NULL && "" != text) return false
            }
            return true
        }

        @JvmStatic
        @Throws(Exception::class)
        fun transform(input: JSONObject?): JSONObject = transform(input, false)

        @JvmStatic
        @Throws(Exception::class)
        fun transform(input: JSONObject?, hideDsh: Boolean): JSONObject = transform(input, hideDsh, null)

        @JvmStatic
        @Throws(Exception::class)
        fun transform(input: JSONObject?, hideDsh: Boolean, report: WorkBuddyHarnessPolicy.Report?): JSONObject {
            if (input == null) throw bad("missing request")
            val out = JSONObject(input.toString())
            if (hideDsh) {
                val changed = WorkBuddyHarnessPolicy.apply(out)
                if (report != null) {
                    report.messages = changed.messages
                    report.descriptions = changed.descriptions
                }
            }
            if (out.has("n") && !out.isNull("n") &&
                (out.opt("n") !is Number || (out.opt("n") as Number).toDouble() != 1.0)
            ) throw bad("only n=1 supported")
            // WorkBuddy keeps a chat's own max_tokens and only fills it from max_completion_tokens when
            // it is absent. The two are not interchangeable caps.
            val a = out.has("max_tokens") && !out.isNull("max_tokens")
            val b = out.has("max_completion_tokens") && !out.isNull("max_completion_tokens")
            if (a) out.put("max_tokens", limit(out.opt("max_tokens")))
            else if (b) out.put("max_tokens", limit(out.opt("max_completion_tokens")))
            out.remove("max_completion_tokens")
            val messages = out.optJSONArray("messages", null) ?: throw bad("missing messages")
            val needsCallText = callTextModel(out.optString("model", ""))
            for (i in 0 until messages.length()) {
                val m = messages.optJSONObject(i, null) ?: throw bad("invalid message")
                if ("developer" == m.optString("role")) m.put("role", "system")
                if (!hideDsh) harnessMessage(m)
                if ("assistant" != m.optString("role")) continue
                val calls = m.optJSONArray("tool_calls", null)
                if (needsCallText && calls != null && calls.length() > 0 && emptyCallText(m.opt("content"))) {
                    m.put("content", " ")
                }
                val existing = m.opt("reasoning")
                if (existing != null && existing !== JSONObject.NULL && existing !is String) {
                    throw bad("invalid reasoning")
                }
                var text = ""
                val rc = m.opt("reasoning_content")
                val rd = m.opt("reasoning_details")
                if (rc != null && rc !== JSONObject.NULL && rc !is String) throw bad("invalid reasoning_content")
                if (rc is String) text = rc
                if (rd != null && rd !== JSONObject.NULL) {
                    if (rd !is JSONArray) throw bad("invalid reasoning_details")
                    val pieces = StringBuilder()
                    for (j in 0 until rd.length()) {
                        val item = rd.optJSONObject(j, null) ?: throw bad("invalid reasoning_details")
                        val part = if (item.has("text")) item.opt("text") else item.opt("summary")
                        if (part !is String) throw bad("unsupported reasoning detail")
                        pieces.append(part)
                    }
                    if (text.isEmpty()) text = pieces.toString()
                }
                val ex = existing as String?
                if ((ex == null || ex.isEmpty()) && text.isNotEmpty()) m.put("reasoning", text)
                m.remove("reasoning_content")
                m.remove("reasoning_details")
            }
            if (messages.length() > 0 && "system" != messages.getJSONObject(0).optString("role")) {
                val replacement = JSONArray().put(JSONObject().put("role", "system").put("content", "You are a helpful assistant."))
                for (i in 0 until messages.length()) replacement.put(messages.get(i))
                out.put("messages", replacement)
            }
            val choice = out.opt("tool_choice")
            if (choice != null && choice !== JSONObject.NULL) {
                val c: String
                if (choice is String) {
                    c = choice.trim()
                } else if (choice is JSONObject) {
                    val type = choice.optString("type")
                    if ("function" == type) {
                        val fn = choice.optJSONObject("function", null)
                        c = fn?.optString("name")?.trim() ?: ""
                        if (c.isEmpty()) throw bad("invalid forced tool")
                    } else if ("none" == type || "auto" == type || "required" == type) {
                        c = type
                    } else {
                        throw bad("unsupported tool choice")
                    }
                } else {
                    throw bad("unsupported tool choice")
                }
                when {
                    "none" == c -> {
                        out.remove("tool_choice")
                        out.remove("tools")
                        out.remove("functions")
                    }
                    "auto" == c || "required" == c -> out.put("tool_choice", c)
                    c.matches(Regex("[A-Za-z0-9_-]+")) && choice is JSONObject -> out.put("tool_choice", c)
                    else -> throw bad("unsupported tool choice")
                }
            }
            return out
        }
    }
}
