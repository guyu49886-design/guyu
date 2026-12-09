package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.math.BigDecimal

/** Read-only MiniMax Code credits, independent of an optional CN M Plan. */
internal class MiniMaxAllowance private constructor() {

    companion object {
        private fun interrupted() {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("interrupted")
        }

        @Throws(Exception::class)
        private fun checked(result: JSONObject?): JSONObject {
            if (result == null || result.optInt("_status", 0) != 200) throw IOException("MiniMax account unavailable")
            val body = result.optJSONObject("_body", null)
                ?: throw IOException("MiniMax account response invalid")
            val status: JSONObject? = body.optJSONObject("statusInfo", null)
            val base: JSONObject? = body.optJSONObject("base_resp", null)
            if ((status != null && status.optInt("code", -1) != 0) ||
                (base != null && base.optInt("status_code", -1) != 0)
            ) throw IOException("MiniMax account refused")
            return body
        }

        private fun data(body: JSONObject): JSONObject = body.optJSONObject("data", null) ?: body

        private fun extractDisplayName(u: JSONObject?, uid: String?): String {
            if (u != null) {
                for (key in arrayOf(
                    "userEmail", "email", "userMail", "user_email", "phone", "mobile", "name", "userName", "user_name"
                )) {
                    val v = u.optString(key, "").trim()
                    if (v.isNotEmpty() && v.length <= 80 && !v.matches(Regex("(?s).*[\\x00-\\x1f\\x7f].*"))) {
                        if (key == "phone" || key == "mobile") {
                            val m = RaccoonAccountService.maskPhone(v)
                            if (m.isNotEmpty()) return m
                        } else {
                            return v
                        }
                    }
                }
            }
            return uid ?: ""
        }

        @JvmStatic
        @Throws(Exception::class)
        fun fetch(access: String?, group: String?, factory: MiniMaxAuth.AllowanceConnectionFactory?): JSONObject {
            if (access == null || access.isEmpty()) throw IOException("MiniMax access unavailable")
            val now = System.currentTimeMillis()
            interrupted()
            val identity = checked(MiniMaxAuth.signedAllowanceGet("/v1/api/user/info", access, "", now, factory))
            val d = data(identity)
            val u: JSONObject? = d.optJSONObject("userInfo", null) ?: d.optJSONObject("user_info", null)
            val uid: String = if (u == null) "" else u.optString("realUserID", u.optString("real_user_id", ""))
            if (!uid.matches(Regex("[A-Za-z0-9_-]{1,128}"))) throw IOException("MiniMax account identity unavailable")
            val displayName = extractDisplayName(u, uid)
            val details = JSONArray()
            val pageBodies = HashSet<String>()
            var expected = -1
            for (page in 1..10) {
                interrupted()
                val path = "/minimax-cloud/api/v1/credit/details?page_number=" + page +
                    "&page_size=20&include_expired=true"
                val ledger = data(checked(MiniMaxAuth.signedAllowanceGet(path, access, uid, System.currentTimeMillis(), factory)))
                val total: Any? = ledger.opt("total_count")
                val rows: JSONArray? = ledger.optJSONArray("details", null)
                if (total !is Number || total.toDouble() != total.toInt().toDouble() ||
                    total.toInt() < 0 || rows == null || rows.length() > 20
                ) throw IOException("MiniMax credits incomplete")
                val count = total.toInt()
                if (expected >= 0 && count != expected) throw IOException("MiniMax credits changed during pagination")
                expected = count
                if (rows.length() > 0 && !pageBodies.add(rows.toString())) throw IOException("MiniMax repeated credit page")
                for (i in 0 until rows.length()) {
                    val row: JSONObject = rows.optJSONObject(i, null) ?: throw IOException("MiniMax credit row invalid")
                    details.put(row)
                }
                if (details.length() > expected) throw IOException("MiniMax credit count invalid")
                if (details.length() == expected) {
                    val out = fromCredits(details, now)
                    // Plan windows are additional metadata, never a reason to lose known credits.
                    if (group != null && group.isNotEmpty()) {
                        interrupted()
                        try {
                            val plan: JSONObject? =
                                ProviderAllowance.fromMiniMax(MiniMaxAuth.fetchAllowance(access, group, factory), now)
                            if (plan != null) {
                                out.put("windows", plan.getJSONArray("windows"))
                                if (plan.has("modelPools")) out.put("modelPools", plan.opt("modelPools"))
                            }
                        } catch (e: InterruptedIOException) {
                            if (Thread.currentThread().isInterrupted) throw e
                        } catch (ignored: Exception) {
                        }
                    }
                    if (displayName.isNotEmpty()) out.put("_displayName", displayName)
                    return out
                }
                if (rows.length() == 0) throw IOException("MiniMax credit page missing")
            }
            throw IOException("MiniMax credits exceed bounded pagination")
        }

        @JvmStatic
        @Throws(IOException::class)
        private fun amount(raw: Any?, clampNegative: Boolean): BigDecimal {
            if (raw !is String && raw !is Number) throw IOException("MiniMax credit amount unknown")
            val s = raw.toString().replace(",", "").trim()
            if (!s.matches(Regex("-?[0-9]+(?:\\.[0-9]+)?"))) throw IOException("MiniMax credit amount invalid")
            var n = BigDecimal(s)
            if (n.signum() < 0) {
                if (!clampNegative) throw IOException("MiniMax credit grant invalid")
                n = BigDecimal.ZERO
            }
            return n
        }

        @JvmStatic
        @Throws(Exception::class)
        fun fromCredits(rows: JSONArray?, now: Long): JSONObject {
            if (rows == null) throw IOException("MiniMax credit rows missing")
            var sum = BigDecimal.ZERO
            var total = BigDecimal.ZERO
            var expiring = BigDecimal.ZERO
            var soonest = 0L
            for (i in 0 until rows.length()) {
                val row: JSONObject = rows.optJSONObject(i, null) ?: throw IOException("MiniMax credit row invalid")
                val type: Any? = row.opt("credit_type")
                if (type !is Number) throw IOException("MiniMax credit type unknown")
                val kind = type.toInt()
                if (kind != 1 && kind != 2) continue
                val expires: Any? = row.opt("expire_at_ms")
                val expiry: String = expires?.toString() ?: ""
                if (!expiry.matches(Regex("[0-9]{1,16}"))) throw IOException("MiniMax credit expiry unknown")
                val at = expiry.toLong()
                if (at <= now) continue
                val granted = amount(row.opt("granted_amount"), false)
                val left = amount(row.opt("remaining_amount"), true).min(granted)
                sum = sum.add(left)
                total = total.add(granted)
                if (left.signum() > 0) {
                    if (soonest == 0L || at < soonest) {
                        soonest = at
                        expiring = left
                    } else if (at == soonest) {
                        expiring = expiring.add(left)
                    }
                }
            }
            val remaining = sum.toDouble()
            if (!remaining.isFinite()) throw IOException("MiniMax credit balance invalid")
            val out = JSONObject().put("kind", "allowance").put("scope", "account").put("unit", "credits")
                .put("remaining", remaining).put("windows", JSONArray()).put("observedAt", now)
            val cap = total.toDouble()
            if (cap.isFinite() && cap > 0) out.put("total", cap)
            if (soonest > now && expiring.toDouble().isFinite()) {
                out.put("runsOutAt", soonest).put("runsOut", expiring.toDouble())
            }
            return out
        }
    }
}
