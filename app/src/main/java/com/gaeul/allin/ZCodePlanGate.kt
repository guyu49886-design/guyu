package com.gaeul.allin

import com.gaeul.allin.json.JSONException
import com.gaeul.allin.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.util.LinkedHashMap
import java.util.concurrent.TimeUnit
import java.util.function.LongSupplier

/** Verify entitlement before using a key created as part of a ZCode session login. */
internal class ZCodePlanGate {

    enum class State { ACTIVE, NO_PLAN, UNKNOWN }

    private class Reading {
        var result: State = State.UNKNOWN
        var until: Long = 0
        var reading: Boolean = false
    }

    private val readings = LinkedHashMap<String, Reading>()
    private val now: LongSupplier

    constructor() : this(LongSupplier { System.nanoTime() })

    constructor(now: LongSupplier) {
        this.now = now
    }

    fun state(
        identity: String,
        site: String?,
        key: String,
        factory: GatewayServer.VendorConnectionFactory
    ): State {
        val reading: Reading
        synchronized(this) {
            reading = readings.getOrPut(identity) {
                if (readings.size >= 128) readings.remove(readings.keys.iterator().next())
                Reading()
            }
            if (reading.reading) {
                val end = System.nanoTime() + 1_000_000_000L
                try {
                    while (reading.reading && end - System.nanoTime() > 0) {
                        TimeUnit.NANOSECONDS.timedWait(this, end - System.nanoTime())
                    }
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
                if (reading.reading || Thread.currentThread().isInterrupted) {
                    return if (reading.result == State.NO_PLAN) State.NO_PLAN else State.UNKNOWN
                }
            }
            if (now.asLong < reading.until) return reading.result
            reading.reading = true
        }
        val fresh = read(site, key, factory)
        synchronized(this) {
            // A transient lookup failure cannot undo a definitive no-plan reading.
            if (fresh != State.UNKNOWN || reading.result != State.NO_PLAN) reading.result = fresh
            reading.until = now.asLong + (if (fresh == State.ACTIVE) ACTIVE_MS else FAILURE_MS) * 1_000_000L
            reading.reading = false
            (this as Object).notifyAll()
            return reading.result
        }
    }

    companion object {
        private val ACTIVE_MS = 60_000L
        private val FAILURE_MS = 15_000L

        @JvmStatic
        fun parse(response: String): State {
            val plans = try {
                ZCodeAuth.parsePersonalList(response)
            } catch (invalid: IOException) {
                return State.UNKNOWN
            } catch (invalid: JSONException) {
                return State.UNKNOWN
            }
            for (i in 0 until plans.length()) {
                val plan = plans.optJSONObject(i) ?: return State.UNKNOWN
                if (plan.opt("status") !is String || plan.optString("status").trim().isEmpty()) {
                    return State.UNKNOWN
                }
                if ("VALID".equals(plan.optString("status"), ignoreCase = true)) return State.ACTIVE
            }
            return State.NO_PLAN
        }

        private fun read(site: String?, key: String, factory: GatewayServer.VendorConnectionFactory): State {
            var connection: HttpURLConnection? = null
            return try {
                val root = if ("bigmodel" == site) ZCodeAuth.BIGMODEL_API else ZCodeAuth.ZAI_API
                connection = factory.open(root + "/api/biz/subscription/list")
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 2500
                connection.readTimeout = 2500
                connection.requestMethod = "GET"
                connection.setRequestProperty("Accept", "application/json")
                connection.setRequestProperty("User-Agent", ZCodeAuth.UA)
                connection.setRequestProperty("Authorization", key)
                if (connection.responseCode != 200) return State.UNKNOWN
                parse(BoundedResponse.readUtf8(connection.inputStream, 128 * 1024, 2500))
            } catch (failure: Exception) {
                State.UNKNOWN
            } finally {
                connection?.disconnect()
            }
        }
    }
}