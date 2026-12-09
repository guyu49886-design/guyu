package com.gaeul.allin

import com.gaeul.allin.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.math.BigInteger

/** Offline-testable parser for the browser authorization-code exchange used by the Raccoon plugin. */
class RaccoonLoginProtocol private constructor() {
    class Credentials internal constructor(
        @JvmField val access: String,
        @JvmField val refresh: String,
        /** JWT exp converted to epoch milliseconds, matching the reference plugin's `expires`. */
        @JvmField val expires: Long,
        @JvmField val uid: String,
        @JvmField val name: String
    ) {
        @JvmField
        val providerId: String = PROVIDER_ID

        @JvmField
        val source: String = "browser"

        @JvmField
        val accountId: String = if (name.isNotEmpty()) {
            name
        } else if (uid.isNotEmpty()) {
            "Raccoon-$uid"
        } else {
            "商汤小浣熊"
        }
    }

    companion object {
        const val PROVIDER_ID: String = "raccoon"
        const val LOGIN_PATH: String = "/api/web/auth/v1/login_with_authorization_code"

        /** Build the exact authorization-code exchange body shown in the local reference source. */
        @JvmStatic
        fun exchangeBody(authorizationCode: String?): JSONObject {
            val code = authorizationCode?.trim() ?: ""
            if (code.isEmpty() || code.length > 4096) {
                throw IllegalArgumentException("authorization code missing or too long")
            }
            return JSONObject().put("authorization_code", code)
        }

        /**
         * Parse only the successful browser code-exchange shape. A cookie access token has no refresh
         * credential and must continue through the legacy path instead of being upgraded here.
         */
        @JvmStatic
        @Throws(IOException::class)
        fun parseExchange(httpStatus: Int, payload: JSONObject?): Credentials {
            if (payload == null) {
                throw RaccoonAccountService.Failure("Raccoon login response missing", false)
            }
            if (payload.has("code") && !payload.isNull("code") && payload.optInt("code", -1) != 0) {
                val code = payload.optInt("code", -1)
                val expiredCode = code == 200035
                throw RaccoonAccountService.Failure(
                    error(payload, if (expiredCode) "authorization code expired" else "Raccoon API error $code"),
                    expiredCode
                )
            }
            if (httpStatus < 200 || httpStatus >= 300) {
                throw RaccoonAccountService.Failure(
                    error(payload, "HTTP $httpStatus"),
                    httpStatus >= 400 && httpStatus < 500
                )
            }
            val data = payload.optJSONObject("data")
            val access = clean(data?.optString("access_token", "") ?: "")
            val refresh = clean(data?.optString("refresh_token", "") ?: "")
            if (access.isEmpty() || refresh.isEmpty()) {
                throw RaccoonAccountService.Failure(
                    "Raccoon login response requires access_token and refresh_token", false
                )
            }
            val claims = jwtClaims(access)
            val expires = expiryMillis(claims)
            val uid = userId(claims)
            val name = claims?.optString("name", "")?.trim() ?: ""
            return Credentials(access, refresh, expires, uid, name)
        }

        private fun error(payload: JSONObject?, fallback: String): String {
            if (payload != null) {
                for (key in arrayOf("details", "message", "msg")) {
                    val value = payload.optString(key, "").trim()
                    if (value.isNotEmpty()) return value
                }
            }
            return fallback
        }

        private fun jwtClaims(token: String): JSONObject? {
            val parts = token.split(".", limit = -1)
            if (parts.size < 2 || parts[1].isEmpty()) return null
            return try {
                JSONObject(String(decodeBase64Url(parts[1]), Charsets.UTF_8))
            } catch (ignored: Exception) {
                null
            }
        }

        private fun expiryMillis(claims: JSONObject?): Long {
            if (claims == null) return 0L
            val value = claims.opt("exp")
            var seconds = 0L
            if (value is Number) {
                seconds = value.toLong()
            } else if (value is String) {
                try {
                    seconds = value.trim().toLong()
                } catch (ignored: NumberFormatException) {
                }
            }
            return if (seconds > 0 && seconds <= Long.MAX_VALUE / 1000L) seconds * 1000L else 0L
        }

        private fun userId(claims: JSONObject?): String {
            if (claims == null) return ""
            val hexPattern = Regex("(?i)[0-9a-f]+")
            for (key in arrayOf("sid", "iss")) {
                val hex = claims.optString(key, "").trim().replaceFirst(Regex("(?i)^0x"), "")
                if (hex.isNotEmpty() && hexPattern.matches(hex)) {
                    try {
                        return BigInteger(hex, 16).toString(10)
                    } catch (ignored: NumberFormatException) {
                    }
                }
            }
            for (key in arrayOf("sub", "id", "user_id")) {
                val value = claims.optString(key, "").trim()
                if (value.isNotEmpty()) return value
            }
            return ""
        }

        private fun decodeBase64Url(encoded: String): ByteArray {
            val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
            val out = ByteArrayOutputStream((encoded.length * 3) / 4)
            var buffer = 0
            var bits = 0
            for (i in 0 until encoded.length) {
                val c = encoded[i]
                if (c == '=') break
                val value = alphabet.indexOf(c)
                if (value < 0) throw IllegalArgumentException("invalid base64url")
                buffer = (buffer shl 6) or value
                bits += 6
                if (bits >= 8) {
                    bits -= 8
                    out.write((buffer shr bits) and 0xff)
                }
            }
            return out.toByteArray()
        }

        private fun clean(value: String?): String {
            if (value == null) return ""
            return value.trim().replaceFirst(Regex("(?i)^Bearer\\s+"), "").trim()
        }
    }
}