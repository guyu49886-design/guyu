package com.gaeul.allin

import com.gaeul.allin.json.JSONObject
import java.io.EOFException
import java.io.IOException
import java.net.ProtocolException
import java.net.SocketException
import java.util.Locale

/** Fixed diagnostic vocabulary. Exception messages and request data do not enter this snapshot. */
internal class WorkBuddyFailure private constructor(
    @JvmField val phase: Phase,
    @JvmField val cause: Cause
) {
    enum class Phase {
        REQUEST_PREPARATION, ACCOUNT_REFRESH, OPEN_CONNECTION, OUTBOUND_ADMISSION,
        OPEN_REQUEST_STREAM, WRITE_REQUEST_BODY, AWAIT_RESPONSE_HEADERS,
        OPEN_RESPONSE_BODY, READ_RESPONSE_BODY, DOWNSTREAM_DELIVERY
    }

    enum class Cause {
        DNS, TLS, TIMEOUT, REFUSED, NETWORK, SOCKET, EOF, IO, PROTOCOL,
        HTTP_REJECTION, NO_HTTP_STATUS, LOCAL_REJECTION, CANCELLED, DELIVERY_UNCONFIRMED, UNKNOWN
    }

    fun phaseName(): String = phase.name.lowercase(Locale.ROOT)

    fun causeName(): String = cause.name.lowercase(Locale.ROOT)

    fun json(): JSONObject = JSONObject().put("phase", phaseName()).put("cause", causeName())

    companion object {
        const val SAID_MAX_CODE_POINTS: Int = 300
        private const val REQUEST_ID_MAX_LEN = 128

        @JvmStatic
        fun record(row: UsageLedger.Row?, phase: Phase, cause: Cause) {
            if (row != null && ("workbuddy" == row.prov || "workbuddy-ai" == row.prov) && row.workBuddyFailure == null) {
                row.workBuddyFailure = WorkBuddyFailure(phase, cause)
            }
        }

        @JvmStatic
        fun classify(failure: Throwable?): Cause {
            when (FailureLayers.transport(failure)) {
                FailureLayers.Kind.DNS -> return Cause.DNS
                FailureLayers.Kind.TLS -> return Cause.TLS
                FailureLayers.Kind.TIMEOUT -> return Cause.TIMEOUT
                FailureLayers.Kind.REFUSED -> return Cause.REFUSED
                FailureLayers.Kind.NETWORK -> return Cause.NETWORK
                else -> {}
            }
            var io = false
            var cursor = failure
            var depth = 0
            while (cursor != null && depth < 8) {
                if (cursor is EOFException) return Cause.EOF
                if (cursor is ProtocolException) return Cause.PROTOCOL
                if (cursor is SocketException) return Cause.SOCKET
                io = io || cursor is IOException
                cursor = cursor.cause
                depth++
            }
            return if (io) Cause.IO else Cause.UNKNOWN
        }

        @JvmStatic
        fun parse(value: JSONObject?): WorkBuddyFailure? {
            if (value == null) return null
            return try {
                WorkBuddyFailure(
                    Phase.valueOf(value.optString("phase").uppercase(Locale.ROOT)),
                    Cause.valueOf(value.optString("cause").uppercase(Locale.ROOT))
                )
            } catch (invalid: IllegalArgumentException) {
                null
            }
        }

        /** 只保留已知的标量诊断字段，交由网关脱敏。 */
        @JvmStatic
        fun stripUnsafeExtErrorPayloads(envelope: JSONObject?) {
            if (envelope == null) return
            retainExtErrorDetails(envelope)
            retainExtErrorDetails(envelope.optJSONObject("data", null))
            val error = envelope.optJSONObject("error", null)
            if (error != null) {
                retainExtErrorDetails(error)
                retainExtErrorDetails(error.optJSONObject("data", null))
            }
        }

        private fun retainExtErrorDetails(envelope: JSONObject?) {
            if (envelope == null || !envelope.has("extError")) return
            val ext = envelope.optJSONObject("extError", null)
            envelope.remove("extError")
            if (ext == null) return
            val details = JSONObject()
            for (key in arrayOf("message", "param", "code")) {
                val value = ext.opt(key)
                if (value is String || ("code" == key && value is Number)) {
                    details.put(key, value)
                }
            }
            if (details.length() > 0) envelope.put("extError", details)
        }

        /**
         * 对齐 opencode-workbuddy-auth 0.2.47 saidOf()：从 WorkBuddy 错误信封
         * {code, msg, requestId, extError} 提取真实原因（extError.message / param / code，
         * 限 300 字符），返回拼装后的 msg；若 extError 无增量信息则返回 null。
         */
        @JvmStatic
        fun saidOf(envelope: JSONObject?): String? {
            if (envelope == null || envelope.has("error")) return null
            val rawMsg = envelope.opt("msg")
            if (rawMsg !is String) return null
            val msg = rawMsg.trim()
            if (msg.isEmpty()) return null
            val ext = envelope.optJSONObject("extError", null) ?: return null

            val rawSaid = ext.opt("message")
            val said = if (rawSaid is String) clip(rawSaid, SAID_MAX_CODE_POINTS) else ""
            val more = if (said.isNotEmpty() && !msg.lowercase(Locale.ROOT).contains(said.lowercase(Locale.ROOT))) said else ""

            val named = ArrayList<String>(2)
            val rawParam = ext.opt("param")
            if (rawParam is String && rawParam.trim().isNotEmpty()) {
                named.add("param " + clip(rawParam, SAID_MAX_CODE_POINTS))
            }
            if (more.isEmpty() && named.isEmpty()) return null

            val rawExtCode = ext.opt("code")
            val extCode = if (rawExtCode is String || rawExtCode is Number) {
                clip(rawExtCode.toString(), SAID_MAX_CODE_POINTS)
            } else ""
            val topCode = envelope.opt("code")
            val topCodeStr = if (topCode == null || topCode === JSONObject.NULL) "" else topCode.toString()
            if (extCode.isNotEmpty() && extCode != topCodeStr) {
                named.add("model provider's code $extCode")
            }

            val out = StringBuilder(msg)
            if (more.isNotEmpty()) out.append(": ").append(more)
            if (named.isNotEmpty()) {
                out.append(" (")
                for (i in named.indices) {
                    if (i > 0) out.append(", ")
                    out.append(named[i])
                }
                out.append(')')
            }
            return out.toString()
        }

        /** 对齐 opencode-workbuddy-auth 0.2.47 requestIdOf()：提取可引用排障的请求 ID。 */
        @JvmStatic
        fun requestIdOf(envelope: JSONObject?): String {
            if (envelope == null) return ""
            val err = envelope.optJSONObject("error", null)
            val errData = err?.optJSONObject("data", null)
            val topData = envelope.optJSONObject("data", null)
            val candidates = arrayOf(
                envelope.opt("requestId"),
                envelope.opt("request_id"),
                err?.opt("requestId"),
                err?.opt("request_id"),
                errData?.opt("requestId"),
                topData?.opt("requestId")
            )
            for (c in candidates) {
                if (c !is String) continue
                val id = c.trim()
                if (id.isEmpty() || id.length > REQUEST_ID_MAX_LEN) continue
                var safe = true
                for (ch in id) {
                    if (ch.code < 32 || ch.code == 127) {
                        safe = false
                        break
                    }
                }
                if (safe) return id
            }
            return ""
        }

        /** 对已脱敏的 WorkBuddy 错误 JSON 补齐 extError 详情到 msg，并统一保留 request_id。 */
        @JvmStatic
        fun enrichErrorEnvelope(safeEnvelope: JSONObject?): JSONObject? {
            if (safeEnvelope == null) return null
            stripUnsafeExtErrorPayloads(safeEnvelope)
            val enriched = saidOf(safeEnvelope)
            if (enriched != null) safeEnvelope.put("msg", enriched)
            val requestId = requestIdOf(safeEnvelope)
            if (requestId.isNotEmpty()) {
                val err = safeEnvelope.optJSONObject("error", null)
                if (err != null) {
                    if (!err.has("request_id") || err.optString("request_id", "").trim().isEmpty()) {
                        err.put("request_id", requestId)
                    }
                } else if (!safeEnvelope.has("request_id") ||
                    safeEnvelope.optString("request_id", "").trim().isEmpty()
                ) {
                    safeEnvelope.put("request_id", requestId)
                }
            }
            return safeEnvelope
        }

        private fun clip(raw: String?, maxCodePoints: Int): String {
            if (raw == null) return ""
            val normalized = raw.trim().replace(Regex("\\s+"), " ")
            if (normalized.isEmpty()) return ""
            val count = normalized.codePointCount(0, normalized.length)
            if (count <= maxCodePoints) return normalized
            val endIndex = normalized.offsetByCodePoints(0, maxCodePoints)
            return normalized.substring(0, endIndex) + "\u2026"
        }
    }
}
