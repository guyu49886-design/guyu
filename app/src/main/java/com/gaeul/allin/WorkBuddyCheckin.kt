package com.gaeul.allin

import com.gaeul.allin.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.nio.charset.StandardCharsets

/** WorkBuddy China 0.2.34 meter contract. No AI endpoint, refresh replay or alternate claim path. */
internal object WorkBuddyCheckin {

    @JvmField val STATUS: String = "/v2/billing/meter/checkin-activity-status"
    @JvmField val CLAIM: String = "/v2/billing/meter/daily-checkin"

    private class Reply {
        var http = 0
        var code = 0
        var data: JSONObject? = null
    }

    @Throws(Exception::class)
    private fun request(
        a: JSONObject, path: String, factory: WorkBuddyLogin.ConnectionFactory
    ): Reply {
        if (STATUS == path) CheckinEvidence.query()
        val origin = WorkBuddyAuth.origin("workbuddy")
        val headers = WorkBuddyPolicy.catalogHeaders(
            "workbuddy", "$origin/v3/config",
            a.optString("access", a.optString("token", "")), a
        )
        if (headers.isEmpty()) throw IOException("sign in required")
        val c: HttpURLConnection = factory.open(origin + path)
        try {
            c.instanceFollowRedirects = false
            c.requestMethod = "POST"
            c.connectTimeout = 5000
            c.readTimeout = 5000
            for (h in arrayOf(
                "Authorization", "X-User-Id", "X-Domain", "X-Enterprise-Id",
                "X-Tenant-Id", "X-Product", "X-IDE-Type"
            )) {
                if (headers.containsKey(h)) c.setRequestProperty(h, headers[h])
            }
            c.setRequestProperty("User-Agent", "WorkBuddy/5.9.3")
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("Content-Type", "application/json")
            c.doOutput = true
            c.setFixedLengthStreamingMode(2)
            val o: OutputStream = c.outputStream
            try {
                if (CLAIM == path) CheckinEvidence.claim()
                o.write(byteArrayOf('{'.code.toByte(), '}'.code.toByte()))
            } finally {
                o.close()
            }

            val out = Reply()
            out.http = c.responseCode
            CheckinEvidence.reply(out.http, "")
            val input: InputStream? = if (out.http in 200..299) c.inputStream else c.errorStream
            if (input == null) {
                out.code = -1
                return out
            }
            val bytes = ByteArrayOutputStream()
            val deadline = System.nanoTime() + 5000000000L
            input.use { stream ->
                val b = ByteArray(4096)
                while (true) {
                    val n = stream.read(b)
                    if (n == -1) break
                    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                    if (bytes.size() + n > 65536 || System.nanoTime() > deadline)
                        throw IOException("checkin response bound")
                    bytes.write(b, 0, n)
                }
            }
            val json = JSONObject(String(bytes.toByteArray(), StandardCharsets.UTF_8))
            val code = json.opt("code")
            if (code is Number) {
                val n = code.toDouble()
                if (!n.isFinite() || n != code.toLong().toDouble() || n < 0 || n > Int.MAX_VALUE)
                    throw IOException("invalid checkin code")
            } else if (code !is String || !Regex("[0-9]{1,9}").matches(code)) {
                throw IOException("invalid checkin code")
            }
            out.code = json.optInt("code", -1)
            CheckinEvidence.reply(out.http, out.code.toString())
            out.data = json.optJSONObject("data")
            return out
        } finally {
            c.disconnect()
        }
    }

    @JvmStatic
    fun checkin(provider: String?, a: JSONObject, factory: WorkBuddyLogin.ConnectionFactory): JSONObject {
        CheckinEvidence.prepare()
        if ("workbuddy" != provider || !WorkBuddyAllowance.eligible(a))
            return JSONObject().put("outcome", "ineligible").put("message", "此 WorkBuddy 版本或 API Key 不支持签到")

        val status: Reply = try {
            request(a, STATUS, factory)
        } catch (e: Exception) {
            return CheckinEvidence.failure(e)
        }
        if (status.http in 200..299 && status.code == 1001)
            return JSONObject().put("outcome", "done").put("verified", true)
        if (status.http !in 200..299 || status.code != 0)
            return JSONObject().put("outcome", if (status.http == 401) "ineligible" else "failed")
                .put("safeToRetry", true).put("message", "签到状态查询被上游拒绝，未发送领取请求")

        val s = status.data
            ?: return JSONObject().put("outcome", "failed").put("safeToRetry", true)
                .put("message", "签到活动状态不完整，未发送领取请求")
        if (s.opt("active") !is Boolean)
            return JSONObject().put("outcome", "failed").put("safeToRetry", true)
                .put("message", "签到活动状态不完整，未发送领取请求")
        if (!s.optBoolean("active")) return JSONObject().put("outcome", "inactive")

        val checked = if (s.has("today_checked_in")) s.opt("today_checked_in") else s.opt("todayCheckedIn")
        if (checked !is Boolean)
            return JSONObject().put("outcome", "failed").put("safeToRetry", true)
                .put("message", "今日签到状态不完整，未发送领取请求")
        if (java.lang.Boolean.TRUE == checked) {
            val r = JSONObject().put("outcome", "done").put("verified", true)
            number(r, "credit", if (s.has("today_credit")) s.opt("today_credit") else s.opt("daily_credit"))
            return r
        }

        // One mutation only. A lost answer is not permission to send the claim again.
        val claim: Reply = try {
            request(a, CLAIM, factory)
        } catch (lost: Exception) {
            return CheckinEvidence.failure(lost)
        }
        if (claim.http == 401)
            return JSONObject().put("outcome", "ineligible")
                .put("message", "WorkBuddy 拒绝当前客户端领取，请在官方客户端签到")
        if (claim.http !in 200..299)
            return JSONObject().put("outcome", "unknown").put("message", "领取未得到可确认答复，今天不重复发送")
        if (claim.code == 1001) return JSONObject().put("outcome", "done").put("verified", true)
        if (claim.code == 1002) return JSONObject().put("outcome", "ineligible")
        if (claim.code == 1003) return JSONObject().put("outcome", "inactive")
        if (claim.code != 0)
            return JSONObject().put("outcome", "unknown").put("message", "领取未得到成功确认，今天不重复发送")

        val result = JSONObject().put("outcome", "claimed").put("verified", true)
            .put("evidenceType", "official_claim")
        val data = claim.data
        if (data != null) {
            number(result, "credit", data.opt("credit"))
            number(result, "streak", data.opt("streak_days"))
            val message = data.optString("message", "")
            if (message.isNotEmpty()) result.put("message", message)
        }
        return result
    }

    @JvmStatic
    fun status(provider: String?, a: JSONObject, factory: WorkBuddyLogin.ConnectionFactory): JSONObject {
        CheckinEvidence.prepare()
        if ("workbuddy" != provider || !WorkBuddyAllowance.eligible(a))
            return JSONObject().put("outcome", "ineligible").put("message", "此版本或凭据不支持签到")
        return try {
            val r = request(a, STATUS, factory)
            if (r.http in 200..299 && r.code == 1001)
                return JSONObject().put("outcome", "done").put("verified", true)
                    .put("message", "今日已签到，无需重复签到")
            if (r.http !in 200..299 || r.code != 0)
                return CheckinEvidence.failure(IOException("status refused"))
            val data = r.data
                ?: return JSONObject().put("outcome", "failed").put("safeToRetry", true)
                    .put("claimPossible", false).put("message", "上游签到状态缺少 active 字段，未发送领取请求")
            if (data.opt("active") !is Boolean)
                return JSONObject().put("outcome", "failed").put("safeToRetry", true)
                    .put("claimPossible", false).put("message", "上游签到状态缺少 active 字段，未发送领取请求")
            if (!data.optBoolean("active"))
                return JSONObject().put("outcome", "inactive").put("verified", true)
                    .put("message", "签到活动未开放")
            val checked = if (data.has("today_checked_in")) data.opt("today_checked_in") else data.opt("todayCheckedIn")
            if (checked !is Boolean)
                return JSONObject().put("outcome", "failed").put("safeToRetry", true)
                    .put("claimPossible", false).put("message", "上游没有明确的今日签到标记，未发送领取请求")
            val done = java.lang.Boolean.TRUE == checked
            val out = JSONObject().put("outcome", if (done) "done" else "not_checked")
                .put("verified", true)
                .put("message", if (done) "今日已签到，无需重复签到" else "今日尚未签到")
            if (done) {
                number(out, "credit", if (data.has("today_credit")) data.opt("today_credit") else data.opt("daily_credit"))
                number(out, "streak", data.opt("streak_days"))
            }
            out
        } catch (e: Exception) {
            CheckinEvidence.failure(e)
        }
    }

    private fun number(out: JSONObject, key: String, raw: Any?) {
        if (raw !is Number && raw !is String) return
        try {
            val n = raw.toString().toDouble()
            if (n.isFinite() && n >= 0) out.put(key, n)
        } catch (ignored: Exception) { }
    }
}