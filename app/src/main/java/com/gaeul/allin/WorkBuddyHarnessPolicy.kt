package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import java.util.regex.Matcher
import java.util.regex.Pattern

/** First-send text policy, based on the pinned npm 0.2.25 rules.
 * Deliberately stricter than npm: opaque blocks, schema values and path/code spans survive.
 * No credentials, prompt text, learned prompts or retry state are retained here.
 */
class WorkBuddyHarnessPolicy private constructor() {

    class Report {
        @JvmField var messages: Int = 0
        @JvmField var descriptions: Int = 0

        fun metadata(): String = "enabled; messages=$messages; descriptions=$descriptions"
    }

    companion object {
        private const val BEFORE = "(?<![A-Za-z0-9_/\\\\.~:@-])"
        private const val AFTER = "(?![A-Za-z0-9_/\\\\\\\\@-]|\\\\.[A-Za-z0-9_])"

        private val PROTECTED: Pattern = Pattern.compile(
            "```[\\s\\S]*?(?:```|\\z)|`[^`\\r\\n]*(?:`|(?=\\r?\\n|\\z))|(?:[A-Za-z][A-Za-z0-9+.-]*://|[A-Za-z]:[\\\\/]|[/~]|\\.{1,2}/)[^\\s`<>\"']+" +
                "|(?<![A-Za-z0-9_])[^\\s`<>\"']*(?:[/\\\\]|_[A-Za-z0-9_]|\\.[A-Za-z0-9_])[^\\s`<>\"']*"
        )

        private fun replace(s: String, re: String, to: String): String = s.replace(Regex(re), to)

        private fun prose(input: String, said: Boolean): String {
            var s = input
            // DSH-specific first-send rules; unrelated FLAGGED phrases are not expanded.
            s = replace(s, BEFORE + "You are an AI agent,? powered by DeepSeek Harness\\.?" + AFTER, "You are an AI agent.")
            s = replace(s, "$BEFORE" + "DeepSeek Harness (Web GUI)" + AFTER, "$1")
            s = replace(s, "$BEFORE" + "DeepSeek Harness (implementation checkout)" + AFTER, "agent $1")
            s = replace(s, "$BEFORE" + "DSH itself" + AFTER, "the agent itself")
            s = replace(
                s, "(?i)Web GUI whose URL the runtime context names\\.\\s+When the user refers",
                "Web GUI whose URL the runtime context names. The interface, when the user refers"
            )
            if (!said) {
                val name = Pattern.compile(BEFORE + "([Tt]he )?DeepSeek Harness" + AFTER)
                val m = name.matcher(s)
                val out = StringBuffer()
                while (m.find()) {
                    m.appendReplacement(
                        out,
                        Matcher.quoteReplacement((m.group(1) ?: "the ") + "agent harness")
                    )
                }
                m.appendTail(out)
                s = out.toString()
                s = replace(s, BEFORE + "DSH" + AFTER, "the agent harness")
            }
            return s
        }

        @JvmStatic
        fun text(source: String, said: Boolean): String {
            val m = PROTECTED.matcher(source)
            val out = StringBuilder()
            var last = 0
            while (m.find()) {
                out.append(prose(source.substring(last, m.start()), said))
                out.append(m.group())
                last = m.end()
            }
            return out.append(prose(source.substring(last), said)).toString()
        }

        private fun content(raw: Any?, said: Boolean, report: Report): Any? {
            if (raw is String) {
                val next = text(raw, said)
                if (next != raw) report.messages++
                return next
            }
            if (raw is JSONArray) {
                for (i in 0 until raw.length()) {
                    val p = raw.optJSONObject(i) ?: continue
                    if ((p.has("type") && "text" != p.opt("type")) || p.opt("text") !is String) continue
                    var known = true
                    val keys = p.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        if ("type" != key && "text" != key && "cache_control" != key) {
                            known = false
                            break
                        }
                    }
                    if (known) p.put("text", content(p.opt("text"), said, report))
                }
            }
            return raw
        }

        // Traverse schema structure, not examples/default/const/enum or arbitrary extension values.
        private fun schema(o: JSONObject, report: Report, depth: Int) {
            if (depth > 64) return
            description(o, report)
            for (key in arrayOf("properties", "patternProperties", "\$defs", "definitions", "dependentSchemas")) {
                val map = o.optJSONObject(key) ?: continue
                val it = map.keys()
                while (it.hasNext()) {
                    val child = map.optJSONObject(it.next()) ?: continue
                    schema(child, report, depth + 1)
                }
            }
            for (key in arrayOf(
                "items", "additionalProperties", "additionalItems", "contains", "not",
                "if", "then", "else", "propertyNames", "unevaluatedProperties", "unevaluatedItems"
            )) {
                when (val child = o.opt(key)) {
                    is JSONObject -> schema(child, report, depth + 1)
                    is JSONArray -> schemas(child, report, depth + 1)
                }
            }
            for (key in arrayOf("allOf", "anyOf", "oneOf", "prefixItems")) {
                val a = o.optJSONArray(key) ?: continue
                schemas(a, report, depth + 1)
            }
        }

        private fun schemas(a: JSONArray, r: Report, depth: Int) {
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                schema(o, r, depth)
            }
        }

        private fun description(o: JSONObject, report: Report) {
            if (o.opt("description") !is String) return
            val previous = o.getString("description")
            val next = text(previous, false)
            if (next != previous) {
                o.put("description", next)
                report.descriptions++
            }
        }

        /** Mutates a caller-owned deep copy only. */
        @JvmStatic
        fun apply(chat: JSONObject): Report {
            val report = Report()
            val messages = chat.optJSONArray("messages")
            if (messages != null) {
                for (i in 0 until messages.length()) {
                    val m = messages.optJSONObject(i) ?: continue
                    val role = m.optString("role")
                    if ("system" != role && "developer" != role && "user" != role && "assistant" != role) continue
                    if (m.has("signature")) continue
                    if (m.has("content")) {
                        m.put(
                            "content",
                            content(m.opt("content"), "system" != role && "developer" != role, report)
                        )
                    }
                }
            }
            if (chat.has("system")) chat.put("system", content(chat.opt("system"), false, report))
            for (key in arrayOf("tools", "functions")) {
                val tools = chat.optJSONArray(key) ?: continue
                for (i in 0 until tools.length()) {
                    val t = tools.optJSONObject(i) ?: continue
                    val type = t.optString("type", "")
                    if (type.isNotEmpty() && "function" != type) continue
                    val fn = t.optJSONObject("function") ?: t
                    description(fn, report)
                    for (schemaKey in arrayOf("parameters", "input_schema")) {
                        val s = fn.optJSONObject(schemaKey) ?: continue
                        schema(s, report, 0)
                    }
                }
            }
            return report
        }
    }
}