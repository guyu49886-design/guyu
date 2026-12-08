package com.gaeul.allin

import com.gaeul.allin.json.JSONObject
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Non-secret check-in phase evidence: a failed read is not a lost claim. */
internal object CheckinEvidence {

    class State {
        @JvmField var phase: String = "unknown"
        @JvmField var claimPossible: Boolean = true
        @JvmField var http: Int = 0
        @JvmField var code: String = ""
    }

    private val CURRENT = ThreadLocal<State>()

    @JvmStatic fun begin() { CURRENT.set(State()) }

    @JvmStatic
    fun prepare() {
        val s = get()
        s.phase = "credential"
        s.claimPossible = false
    }

    @JvmStatic fun query() { get().phase = "status" }

    @JvmStatic
    fun claim() {
        val s = get()
        s.phase = "claim"
        s.claimPossible = true
    }

    @JvmStatic fun confirm() { get().phase = "confirmation" }

    @JvmStatic
    fun reply(http: Int, code: String?) {
        val s = get()
        s.http = http
        s.code = if (code != null && Regex("[0-9]{1,10}").matches(code)) code else ""
    }

    @JvmStatic
    fun get(): State {
        var s = CURRENT.get()
        if (s == null) {
            s = State()
            CURRENT.set(s)
        }
        return s
    }

    @JvmStatic fun clear() { CURRENT.remove() }

    @JvmStatic
    fun failure(error: Throwable?): JSONObject {
        val s = get()
        var kind = "request_failed"
        var type = if (error == null) "unclassified" else error.javaClass.simpleName
        var auth = false
        var loomyUnconfirmedAuth = false
        var depth = 0
        var e: Throwable? = error
        while (e != null && depth++ < 8) {
            when {
                e is SSLException -> { kind = "tls"; break }
                e is UnknownHostException -> { kind = "dns"; break }
                e is SocketTimeoutException -> { kind = "timeout"; break }
                e is ConnectException -> { kind = "connect"; break }
                e is EOFException -> { kind = "incomplete_response"; break }
                e is LoomyAuth.Failure -> {
                    if (e.expired) auth = true else loomyUnconfirmedAuth = true
                }
                e is RaccoonAccountService.Failure -> {
                    if (e.expired) auth = true
                }
            }
            e = e.cause
        }
        if (!loomyUnconfirmedAuth && (s.http == 401 || s.http == 403)) auth = true
        val why = when {
            auth -> "登录状态已失效或没有该接口权限，请重新登录后查询"
            kind == "tls" -> "TLS 证书或握手校验失败"
            kind == "dns" -> "域名解析失败"
            kind == "timeout" -> "请求超时"
            kind == "connect" -> "连接未建立"
            kind == "incomplete_response" -> "上游响应未完整接收"
            s.http > 0 -> "上游 HTTP " + s.http + (if (s.code.isEmpty()) "" else "，业务码 " + s.code)
            else -> "请求或响应解析失败（$type）"
        }
        val queryOnly = !s.claimPossible
        val outcome = when {
            auth -> "auth_required"
            queryOnly -> "failed"
            else -> "unknown"
        }
        return JSONObject()
            .put("outcome", outcome)
            .put("phase", s.phase)
            .put("claimPossible", s.claimPossible)
            .put("reasonCode", kind)
            .put("exceptionType", type)
            .put("httpStatus", s.http)
            .put("businessCode", s.code)
            .put("safeToRetry", queryOnly && !auth)
            .put(
                "message",
                (if (queryOnly) "查询失败：" else "领取后的结果未能确认：") + why +
                    (if (queryOnly) "；未发送领取请求" else "；可查询状态确认，不盲目重复领取")
            )
    }

    @JvmStatic
    fun resultFailure(raw: JSONObject): JSONObject {
        val s = get()
        if (raw.has("claimStatus")) s.http = raw.optInt("claimStatus")
        else if (raw.has("status")) s.http = raw.optInt("status")
        return failure(IOException("provider response rejected"))
    }
}