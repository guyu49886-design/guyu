package com.gaeul.allin

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.gaeul.allin.json.JSONObject

/** Retained only across configuration changes; never holds a detached Activity. */
internal class CatPawLoginSession(
    @JvmField val accountId: String,
    private val network: NetworkPolicy.Snapshot
) {
    fun interface Listener {
        fun changed(session: CatPawLoginSession)
    }

    private val main = Handler(Looper.getMainLooper())
    private val path: String = if (accountId.isEmpty()) CatPawRelogin.STANDARD_PATH else CatPawRelogin.PATH

    @JvmField
    var flowId: String = ""

    @JvmField
    var url: String = ""

    @JvmField
    var error: String = ""

    @JvmField
    var result: JSONObject? = null

    private var started = false
    private var authDeadline: Long = 0

    @Volatile
    @JvmField
    var closing: Boolean = false

    @Volatile
    private var abandoned = false

    private var listener: Listener? = null
    private var pollThread: Thread? = null
    private var pollCall: LocalBridge.Call? = null

    fun attach(listener: Listener?) {
        this.listener = listener
        notifyListener()
    }

    fun detach() {
        listener = null
    }

    private fun notifyListener() {
        listener?.changed(this)
    }

    private fun request(action: String, input: JSONObject, timeout: Int, call: LocalBridge.Call?): JSONObject? {
        try {
            NetworkPolicy.use(network).use {
                val response = LocalBridge.requestResult(
                    "POST", path + action, input.toString(),
                    call ?: LocalBridge.Call(timeout.toLong())
                )
                if (response.transportError.isEmpty() && response.status in 200..299) {
                    return JSONObject(response.body)
                }
            }
        } catch (ignored: Exception) {
        }
        return null
    }

    fun start() {
        if (started || closing) return
        started = true
        Thread({
            val reply = request("init", JSONObject().put("accountId", accountId), 25000, null)
            main.post {
                if (reply == null || !reply.optBoolean("ok") || reply.optString("flowId").isEmpty()) {
                    if (!closing && !abandoned) {
                        error = if (reply == null) "无法连接网关，请返回后重试"
                        else reply.optString("error", "无法打开妙手官方授权")
                        notifyListener()
                    }
                    return@post
                }
                flowId = reply.optString("flowId")
                url = reply.optString("url")
                if (closing || abandoned) {
                    cancel()
                } else {
                    notifyListener()
                    poll()
                }
            }
        }, "catpaw-login-init").start()
    }

    fun restore(id: String, savedUrl: String, wasClosing: Boolean) {
        started = true
        authDeadline = SystemClock.elapsedRealtime() + AUTH_WINDOW_MS
        flowId = id
        url = savedUrl
        notifyListener()
        if (id.isEmpty()) {
            result = JSONObject().put("status", "unknown")
            notifyListener()
        } else if (wasClosing) {
            close(false)
        } else {
            poll()
        }
    }

    private fun poll() {
        val id = flowId
        val deadline = SystemClock.elapsedRealtime() + AUTH_WINDOW_MS
        authDeadline = deadline
        val thread = Thread({
            while (!Thread.currentThread().isInterrupted && SystemClock.elapsedRealtime() < deadline) {
                try {
                    Thread.sleep(1200)
                } catch (stopped: InterruptedException) {
                    return@Thread
                }
                val call = LocalBridge.Call(55000L)
                synchronized(this) {
                    if (closing || abandoned) return@Thread
                    pollCall = call
                }
                val reply = request("poll", JSONObject().put("flowId", id), 55000, call)
                synchronized(this) { if (pollCall === call) pollCall = null }
                if (Thread.currentThread().isInterrupted) return@Thread
                if (!terminal(reply)) continue
                main.post {
                    if (!closing && !abandoned) {
                        result = reply
                        notifyListener()
                    }
                }
                return@Thread
            }
            if (Thread.currentThread().isInterrupted) return@Thread
            val status = request("status", JSONObject().put("flowId", id), 1000, null)
            main.post {
                if (closing || abandoned) return@post
                result = if (terminal(status)) status else JSONObject().put("status", "unknown")
                notifyListener()
            }
        }, "catpaw-login-poll")
        pollThread = thread
        thread.start()
    }

    fun close(abandon: Boolean) {
        if (closing) {
            if (abandon) {
                abandoned = true
                detach()
            }
            return
        }
        closing = true
        abandoned = abandon
        if (abandon) detach()
        pollThread?.interrupt()
        synchronized(this) { pollCall?.cancel() }
        notifyListener()
        if (flowId.isNotEmpty()) {
            cancel()
        } else {
            // No poll could have run yet. Finish the Activity while init owns late cleanup.
            result = JSONObject().put("status", "cancelled")
            notifyListener()
        }
    }

    private fun cancel() {
        val id = flowId
        val deadline = authDeadline
        Thread({
            val input = JSONObject().put("flowId", id)
            var reply: JSONObject?
            do {
                reply = request("cancel", input, 1500, null)
                if (!terminal(reply)) reply = request("status", input, 1000, null)
                if (terminal(reply) || SystemClock.elapsedRealtime() >= deadline) break
                try {
                    Thread.sleep(500)
                } catch (stopped: InterruptedException) {
                    return@Thread
                }
            } while (true)
            val confirmed = if (terminal(reply)) reply else JSONObject().put("status", "unknown")
            main.post {
                result = confirmed
                notifyListener()
            }
        }, "catpaw-login-cancel").start()
    }

    companion object {
        private const val AUTH_WINDOW_MS = 180_000L

        private fun terminal(reply: JSONObject?): Boolean {
            if (reply == null) return false
            val status = reply.optString("status")
            return status.isNotEmpty() && "pending" != status
        }
    }
}