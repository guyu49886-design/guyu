package com.gaeul.allin

import com.gaeul.allin.json.JSONObject

/**
 * Raccoon's response side, as the community plugin shapes it: the model a client asked
 * for is the model it reads back, and the sign-in outcome travels as a header.
 *
 * The plugin rewrites only a body that already carries a `model` key, keeps everything
 * else byte for byte, and drops the stale `content-length`. Streaming bodies are rewritten
 * data line by data line, so a frame this class cannot parse is passed through untouched.
 *
 * Pure transformations: no HTTP, no credentials.
 */
object RaccoonResponsePolicy {

    /** Header the plugin always sets: `kept`, `renewed` or `expired`. */
    @JvmField
    val SIGN_IN_HEADER: String = "X-Magpie-Sign-In"

    /**
     * The sign-in outcome of one exchange: a rejected request is `expired`, a request
     * whose token was just rotated is `renewed`, and everything else — including a
     * failure that never touched the credential — is `kept`.
     */
    @JvmStatic
    fun signInState(status: Int, renewed: Boolean, ok: Boolean): String {
        if (status == 401) return "expired"
        return if (renewed && ok) "renewed" else "kept"
    }

    /**
     * A JSON response whose `model` names the client's model. Returns the original text
     * whenever it is not a JSON object, carries no `model` key, or when the caller named
     * no model; a caller reading the result must also drop `Content-Length`.
     */
    @JvmStatic
    fun rewriteJson(text: String?, requestedModel: String?): String? {
        if (text == null || text.isEmpty() || requestedModel == null || requestedModel.isEmpty()) return text
        val body: JSONObject = try {
            JSONObject(text)
        } catch (notJson: Exception) {
            return text
        }
        if (!body.has("model")) return text
        body.put("model", requestedModel)
        return body.toString()
    }

    /**
     * One line of a server-sent event stream, rewritten when it is a `data:` frame naming
     * a different model. Non-data lines, `[DONE]`, empty payloads and anything unparseable
     * come back unchanged, as the plugin passes them through.
     */
    @JvmStatic
    fun rewriteSseLine(line: String?, requestedModel: String?): String? {
        if (line == null || requestedModel == null || requestedModel.isEmpty()) return line
        if (!line.startsWith("data:")) return line
        val data = line.substring(5).trim()
        if (data.isEmpty() || "[DONE]" == data) return line
        val frame: JSONObject = try {
            JSONObject(data)
        } catch (notJson: Exception) {
            return line
        }
        if (!frame.has("model") || requestedModel == frame.optString("model", "")) return line
        frame.put("model", requestedModel)
        return "data: " + frame.toString()
    }
}