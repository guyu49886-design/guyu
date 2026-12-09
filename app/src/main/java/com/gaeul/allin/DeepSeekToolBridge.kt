package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONException
import com.gaeul.allin.json.JSONObject
import com.gaeul.allin.json.JSONTokener
import java.util.UUID
import java.util.regex.Matcher
import java.util.regex.Pattern

/** Prompt-based tool calling for DeepSeek Web; no tools are executed here. */
class DeepSeekToolBridge private constructor() {

    interface Listener {
        fun onText(text: String)
        fun onToolCall(call: ToolCall)
    }

    class ToolCall internal constructor(
        @JvmField val name: String,
        @JvmField val arguments: String
    ) {
        @JvmField
        val id: String = "call_" + UUID.randomUUID().toString().replace("-", "")
    }

    class Prepared(  // Java callers need public
        @JvmField internal val messages: JSONArray,
        @JvmField internal val tools: JSONArray,
        private val names: Set<String>,
        @JvmField val isEnabled: Boolean
    ) {
        fun allowedNames(): Set<String> = names

        fun newParser(listener: Listener): StreamParser = StreamParser(isEnabled, names, listener)

        fun buildPrompt(): String = buildPrompt(0)

        fun buildPrompt(from: Int): String {
            val parts = ArrayList<String>()
            if (isEnabled) {
                val s = StringBuilder()
                s.append("[Tool calling]\nYou can call the tools listed at the end of this block. ")
                s.append("To call one, end your reply with a line of exactly this shape:\n")
                s.append("<tool_call>{\"name\":\"tool name\",\"arguments\":{}}</tool_call>\n")
                s.append("- \"arguments\" carries the tool's parameters as JSON, following its schema.\n")
                s.append("You may output several <tool_call> blocks in one reply to call tools in parallel.\n")
                s.append("Do not wrap a call in code fences, and write nothing after the calls: their results arrive with the next turn.\n")
                s.append("Use exactly this markup — never the DSML/内部工具 format, never any other tag style.\n")
                s.append("When no tool fits, answer normally and call nothing.\nThe tools:")
                for (i in 0 until tools.length()) {
                    val f = tools.optJSONObject(i)?.optJSONObject("function") ?: continue
                    val row = JSONObject()
                    try {
                        row.put("name", f.optString("name"))
                        row.put("description", f.optString("description", ""))
                        row.put("parameters", f.opt("parameters") ?: JSONObject())
                    } catch (e: JSONException) {
                        throw IllegalStateException(e)
                    }
                    s.append('\n').append(row)
                }
                parts.add(s.toString())
            }
            val ids = HashMap<String, String>()
            for (i in 0 until messages.length()) {
                val m = messages.optJSONObject(i) ?: continue
                val cs = m.optJSONArray("tool_calls") ?: continue
                for (j in 0 until cs.length()) {
                    val c = cs.optJSONObject(j) ?: continue
                    val f = c.optJSONObject("function") ?: continue
                    ids[c.optString("id")] = f.optString("name")
                }
            }
            var index = Math.max(0, from)
            var spoke = false
            while (index < messages.length()) {
                val m = messages.optJSONObject(index)
                index++
                if (m == null) continue
                val role = m.optString("role")
                val text = content(m.opt("content"))
                if ("system" == role || "developer" == role) {
                    if (text.isNotEmpty()) parts.add(text)
                    continue
                }
                if ("assistant" == role) {
                    val b = StringBuilder(text)
                    val cs = m.optJSONArray("tool_calls")
                    if (cs != null) {
                        for (j in 0 until cs.length()) {
                            val c = cs.optJSONObject(j) ?: continue
                            val f = c.optJSONObject("function") ?: continue
                            if (f.optString("name").isEmpty()) continue
                            val arg = f.opt("arguments")
                            val a = when (arg) {
                                is String -> arg
                                is JSONObject -> arg.toString()
                                else -> "{}"
                            }
                            if (!validObject(a)) continue
                            if (b.length > 0) b.append('\n')
                            b.append("<tool_call>{")
                            if (c.opt("id") is String) {
                                b.append("\"id\":").append(JSONObject.quote(c.optString("id"))).append(',')
                            }
                            b.append("\"name\":").append(JSONObject.quote(f.optString("name")))
                            b.append(",\"arguments\":").append(a).append("}</tool_call>")
                        }
                    }
                    if (b.length > 0) parts.add("Assistant: $b")
                    continue
                }
                if ("tool" == role) {
                    if (text.isNotEmpty()) {
                        val name = ids[m.optString("tool_call_id")]
                        val id = if (m.opt("tool_call_id") is String) m.optString("tool_call_id") else ""
                        val label = if (name == null || name.isEmpty()) {
                            if (id.isEmpty()) "" else " (id=$id)"
                        } else {
                            if (id.isEmpty()) " ($name)" else " ($name, id=$id)"
                        }
                        parts.add("Tool result$label: $text")
                    }
                    continue
                }
                if (text.isNotEmpty()) {
                    parts.add((if (spoke) "User: " else "") + text)
                    spoke = true
                }
            }
            return join(parts, "\n\n")
        }
    }

    class StreamParser internal constructor(
        private val isEnabled: Boolean,
        private val names: Set<String>,
        private val listener: Listener
    ) {
        private val pending = StringBuilder()
        private val calls = ArrayList<ToolCall>()
        private var finished = false

        init {
            require(true)
        }

        fun feed(text: String?) {
            if (finished) throw IllegalStateException("already finished")
            if (text.isNullOrEmpty()) return
            if (!isEnabled) {
                listener.onText(text)
                return
            }
            // incremental to bound even a single huge feed
            var i = 0
            while (i < text.length) {
                var next = Math.min(
                    text.length,
                    i + Math.max(1, Math.min(4096, MAX_BLOCK + 1 - pending.length))
                )
                val gt = text.indexOf('>', i)
                if (gt >= 0 && gt < next) next = gt + 1
                pending.append(text, i, next)
                i = next
                scan(false)
            }
        }

        fun finish(): List<ToolCall> {
            if (!finished) {
                scan(true)
                finished = true
            }
            return java.util.Collections.unmodifiableList(ArrayList(calls))
        }

        private fun emit(s: String) {
            if (s.isNotEmpty()) listener.onText(s)
        }

        private fun scan(end: Boolean) {
            while (pending.length > 0) {
                val s = pending.toString()
                val start = START.matcher(s)
                if (start.find()) {
                    val pos = start.start()
                    if (pos > 0) {
                        emit(s.substring(0, pos))
                        pending.delete(0, pos)
                        continue
                    }
                    val opening = start.group()
                    val plain = opening == "<tool_call>"
                    val close = if (plain) "</tool_call>" else null
                    var kind: String? = null
                    if (!plain) {
                        val dm = DS_OPEN.matcher(opening)
                        if (dm.matches()) kind = dm.group(1)
                    }
                    val closing = if (plain) null else Pattern.compile(
                        "<[｜|\\s]*/[｜|\\s]*DSML[｜|\\s]*" + kind + "\\s*>"
                    ).matcher(s)
                    val stop = if (plain) findToolClose(s, opening.length) else -1
                    var finish = if (stop < 0) -1 else stop + (close?.length ?: 0)
                    if (closing != null && closing.find(opening.length)) finish = closing.end()
                    if (finish >= 0 && finish <= MAX_BLOCK) {
                        val block = s.substring(0, finish)
                        val parsed = if (plain) parsePlain(block) else parseDsml(block)
                        if (parsed.isEmpty()) {
                            emit(block)
                        } else {
                            for (c in parsed) {
                                calls.add(c)
                                listener.onToolCall(c)
                            }
                        }
                        pending.delete(0, finish)
                        continue
                    }
                    if (pending.length > MAX_BLOCK || end) {
                        emit(s)
                        pending.setLength(0)
                    }
                    return
                }
                // Hold possible marker prefix from the last '<'; cap malformed openings too.
                val lt = s.lastIndexOf('<')
                if (lt < 0) {
                    emit(s)
                    pending.setLength(0)
                    return
                }
                if (lt > 0) {
                    emit(s.substring(0, lt))
                    pending.delete(0, lt)
                    continue
                }
                if (end || s.length > MAX_BLOCK || !possibleStart(s)) {
                    emit(s)
                    pending.setLength(0)
                }
                return
            }
        }

        // Closing tags inside JSON strings, including escaped quotes and fenced JSON, are data.
        private fun findToolClose(s: String, offset: Int): Int {
            var quoted = false
            var escaped = false
            var i = offset
            while (i < s.length) {
                val c = s[i]
                if (quoted) {
                    if (escaped) escaped = false
                    else if (c == '\\') escaped = true
                    else if (c == '"') quoted = false
                } else {
                    if (c == '"') quoted = true
                    else if (c == '<' && s.startsWith("</tool_call>", i)) return i
                }
                i++
            }
            return -1
        }

        private fun possibleStart(s: String): Boolean {
            if ("<tool_call>".startsWith(s)) return true
            return POSSIBLE_START.matcher(s).matches()
        }

        private fun parsePlain(block: String): List<ToolCall> {
            try {
                var inner = block.substring(11, block.length - 12).trim()
                if (inner.startsWith("```")) {
                    val nl = inner.indexOf('\n')
                    if (nl < 0 || !inner.endsWith("```")) return emptyList()
                    inner = inner.substring(nl + 1, inner.length - 3).trim()
                }
                if (!validObject(inner)) return emptyList()
                val v = JSONObject(inner)
                val n = v.opt("name")
                val a = v.opt("arguments")
                if (n !is String || !names.contains(n)) return emptyList()
                val args = when (a) {
                    is String -> a
                    is JSONObject -> a.toString()
                    else -> null
                }
                if (args == null || !validObject(args)) return emptyList()
                return listOf(ToolCall(n, args))
            } catch (e: Exception) {
                return emptyList()
            }
        }

        private fun parseDsml(block: String): List<ToolCall> {
            try {
                val out = ArrayList<ToolCall>()
                val m = INVOKE.matcher(block)
                while (m.find()) {
                    val invokeAttrs = parseAttributes(m.group(1))
                    val n = invokeAttrs?.get("name")
                    if (n == null || !names.contains(n)) return emptyList()
                    val args = JSONObject()
                    val p = PARAM.matcher(m.group(2))
                    val remainder = StringBuilder()
                    var last = 0
                    while (p.find()) {
                        remainder.append(m.group(2), last, p.start())
                        last = p.end()
                        val attrs = parseAttributes(p.group(1)) ?: return emptyList()
                        val key = attrs["name"] ?: return emptyList()
                        if (args.has(key)) return emptyList()
                        val v = p.group(2)
                        val mode = attrs["string"]
                        val parsed: Any?
                        if ("true" == mode) {
                            parsed = v
                        } else if ("false" == mode) {
                            if (!validJson(v)) return emptyList()
                            parsed = JSONTokener(v).nextValue()
                        } else if (mode == null) {
                            parsed = if (validJson(v)) JSONTokener(v).nextValue() else v
                        } else {
                            return emptyList()
                        }
                        args.put(key, parsed)
                    }
                    remainder.append(m.group(2).substring(last))
                    if (remainder.toString().trim().isNotEmpty()) return emptyList()
                    out.add(ToolCall(n, args.toString()))
                }
                // reject stray or incomplete invokes instead of partially executing
                if (out.isEmpty()) return out
                val rest = INVOKE.matcher(block).replaceAll("")
                    .replace(Regex("<[｜|\\s]*/?[｜|\\s]*DSML[｜|\\s]*calls\\s*>"), "").trim()
                return if (rest.isEmpty()) out else emptyList()
            } catch (e: Exception) {
                return emptyList()
            }
        }
    }

    /** Strict JSON syntax: com.gaeul.allin.json's Android parser accepts non-JSON extensions. */
    private class Strict(private val s: String) {
        private var i = 0

        private fun ws() {
            while (i < s.length && " \t\r\n".indexOf(s[i]) >= 0) i++
        }

        private fun fail(): Nothing = throw IllegalArgumentException()

        private fun take(c: Char): Boolean {
            ws()
            if (i < s.length && s[i] == c) {
                i++
                return true
            }
            return false
        }

        fun run() {
            value(0)
            ws()
            if (i != s.length) fail()
        }

        private fun value(depth: Int) {
            if (depth > 128) fail()
            ws()
            if (i >= s.length) fail()
            val c = s[i]
            if (c == '"') {
                str()
                return
            }
            if (c == '{') {
                i++
                if (take('}')) return
                do {
                    ws()
                    str()
                    if (!take(':')) fail()
                    value(depth + 1)
                    if (take('}')) return
                } while (take(','))
                fail()
            } else if (c == '[') {
                i++
                if (take(']')) return
                do {
                    value(depth + 1)
                    if (take(']')) return
                } while (take(','))
                fail()
            } else {
                val st = i
                while (i < s.length && ",]} \t\r\n".indexOf(s[i]) < 0) i++
                val t = s.substring(st, i)
                if (t != "true" && t != "false" && t != "null" &&
                    !t.matches(Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?"))
                ) fail()
            }
        }

        private fun str() {
            if (i >= s.length || s[i++] != '"') fail()
            while (i < s.length) {
                var c = s[i++]
                if (c == '"') return
                if (c.code < 32) fail()
                if (c == '\\') {
                    if (i >= s.length) fail()
                    c = s[i++]
                    if (c == 'u') {
                        for (j in 0 until 4) {
                            if (i >= s.length || Character.digit(s[i++], 16) < 0) fail()
                        }
                    } else if ("\"\\/bfnrt".indexOf(c) < 0) fail()
                }
            }
            fail()
        }
    }

    companion object {
        /** UTF-16 code units, including delimiters */
        const val MAX_BLOCK: Int = 65536

        private val START: Pattern = Pattern.compile("<(?:tool_call>|[｜|\\s]*DSML[｜|\\s]*(?:calls|invoke)\\b[^>]*>)")
        private val DS_OPEN: Pattern = Pattern.compile("<[｜|\\s]*DSML[｜|\\s]*(calls|invoke)\\b[^>]*>")
        private val INVOKE: Pattern = Pattern.compile(
            "<[｜|\\s]*DSML[｜|\\s]*invoke\\b([^>]*)>([\\s\\S]*?)<[｜|\\s]*/[｜|\\s]*DSML[｜|\\s]*invoke\\s*>"
        )
        private val PARAM: Pattern = Pattern.compile(
            "<[｜|\\s]*DSML[｜|\\s]*parameter\\b([^>]*)>([\\s\\S]*?)<[｜|\\s]*/[｜|\\s]*DSML[｜|\\s]*parameter\\s*>"
        )
        private val NAME: Pattern = Pattern.compile("\\bname\\s*=\\s*\"([^\"]+)\"")
        private val ATTR: Pattern = Pattern.compile("\\s*([A-Za-z_][A-Za-z0-9_-]*)\\s*=\\s*\"([^\"]*)\"")
        private val POSSIBLE_START: Pattern = Pattern.compile(
            "<[｜|\\s]*(?:D(?:S(?:M(?:L(?:[｜|\\s]*(?:(?:c(?:a(?:l(?:l(?:s(?:\\b[\\s\\S]*)?)?)?)?)?)|" +
                "(?:i(?:n(?:v(?:o(?:k(?:e(?:\\b[\\s\\S]*)?)?)?)?)?)))?)?)?)?)?)?"
        )

        private fun content(o: Any?): String {
            if (o is String) return o
            if (o is JSONArray) {
                val s = StringBuilder()
                for (i in 0 until o.length()) {
                    val p = o.opt(i)
                    if (p is String) s.append(p)
                    else if (p is JSONObject) s.append(p.optString("text", ""))
                }
                return s.toString()
            }
            return ""
        }

        private fun join(a: List<String>, sep: String): String {
            val s = StringBuilder()
            for (v in a) {
                if (s.length > 0) s.append(sep)
                s.append(v)
            }
            return s.toString()
        }

        /** IllegalArgumentException means the caller should return HTTP 400. */
        @JvmStatic
        fun analyze(request: JSONObject?): Prepared {
            if (request == null) throw IllegalArgumentException("request required")
            var choice: Any? = request.opt("tool_choice")
            if (choice == null || choice === JSONObject.NULL) choice = "auto"
            if (choice !is String || (choice != "auto" && choice != "none")) {
                throw IllegalArgumentException("tool_choice required or named is unsupported")
            }
            val raw = request.opt("tools")
            if (raw != null && raw !== JSONObject.NULL && raw !is JSONArray) {
                throw IllegalArgumentException("tools must be an array")
            }
            val tools = if (raw is JSONArray) raw else JSONArray()
            val names = LinkedHashSet<String>()
            for (i in 0 until tools.length()) {
                val t = tools.optJSONObject(i) ?: throw IllegalArgumentException("invalid or duplicate tool name")
                val f = t.optJSONObject("function")
                val name = f?.opt("name")
                if ("function" != t.optString("type") || name !is String || name.trim().isEmpty() ||
                    !names.add(name)
                ) throw IllegalArgumentException("invalid or duplicate tool name")
            }
            val messages = request.optJSONArray("messages") ?: JSONArray()
            val historyIds = HashSet<String>()
            for (i in 0 until messages.length()) {
                val m = messages.optJSONObject(i) ?: continue
                if ("assistant" != m.optString("role")) continue
                val rawCalls = m.opt("tool_calls") ?: continue
                if (rawCalls === JSONObject.NULL) continue
                if (rawCalls !is JSONArray) {
                    throw IllegalArgumentException("messages[$i].tool_calls must be an array")
                }
                for (j in 0 until rawCalls.length()) {
                    val field = "messages[$i].tool_calls[$j]"
                    val c = rawCalls.optJSONObject(j) ?: throw IllegalArgumentException("$field.function.name is invalid")
                    val f = c.optJSONObject("function")
                        ?: throw IllegalArgumentException("$field.function.name is invalid")
                    if (f.opt("name") !is String || f.optString("name").trim().isEmpty()) {
                        throw IllegalArgumentException("$field.function.name is invalid")
                    }
                    val id = c.opt("id")
                    if (id != null && id !== JSONObject.NULL) {
                        if (id !is String || id.isEmpty() || !historyIds.add(id)) {
                            throw IllegalArgumentException("$field.id is invalid or duplicate")
                        }
                    }
                    val a = f.opt("arguments")
                    val args = when (a) {
                        is String -> a
                        is JSONObject -> a.toString()
                        else -> null
                    }
                    if (args == null || !validObject(args)) {
                        throw IllegalArgumentException("$field.function.arguments must be a JSON object")
                    }
                }
            }
            try {
                return Prepared(
                    JSONArray(messages.toString()),
                    JSONArray(tools.toString()),
                    java.util.Collections.unmodifiableSet(names),
                    "none" != choice && names.isNotEmpty()
                )
            } catch (e: JSONException) {
                throw IllegalArgumentException(e)
            }
        }

        private fun name(attrs: String): String? {
            val m = NAME.matcher(attrs)
            return if (m.find()) m.group(1) else null
        }

        private fun parseAttributes(attrs: String): Map<String, String>? {
            val result = HashMap<String, String>()
            val m = ATTR.matcher(attrs)
            var at = 0
            while (at < attrs.length) {
                if (attrs.substring(at).trim().isEmpty()) return result
                m.region(at, attrs.length)
                if (!m.lookingAt() || result.put(m.group(1), m.group(2)) != null) return null
                at = m.end()
            }
            return result
        }

        private fun validObject(s: String): Boolean = validJson(s) && s.trim().startsWith("{")

        private fun validJson(s: String): Boolean {
            return try {
                Strict(s).run()
                true
            } catch (e: RuntimeException) {
                false
            }
        }
    }
}