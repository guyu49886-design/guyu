package com.gaeul.allin

import java.util.ArrayList
import java.util.HashMap
import java.util.HashSet

/**
 * Atomic ownership registry for NativeBridge LocalBridge.Call instances.
 * Registers a cancellable call BEFORE worker submission so fast cancelRequest(reqId)
 * cannot race ahead of worker startup, and guarantees cleanup on rejection or completion.
 */
internal class BridgeRequestRegistry {

    private val activeCalls = HashSet<LocalBridge.Call>()
    private val byId = HashMap<String, LocalBridge.Call>()
    private var destroyed = false
    private var pageGeneration = 0L

    @Synchronized
    fun generation(): Long = pageGeneration

    fun register(reqId: String?, call: LocalBridge.Call, expectedGeneration: Long): Boolean {
        var replaced: LocalBridge.Call? = null
        synchronized(this) {
            if (destroyed || pageGeneration != expectedGeneration) {
                call.cancel()
                return false
            }
            activeCalls.add(call)
            if (reqId != null && reqId.isNotEmpty()) {
                replaced = byId.put(reqId, call)
                val previous = replaced
                if (previous != null && previous !== call) {
                    activeCalls.remove(previous)
                }
            }
        }
        val previous = replaced
        if (previous != null && previous !== call) {
            previous.cancel()
        }
        return true
    }

    fun cancelById(reqId: String?): Boolean {
        if (reqId == null || reqId.isEmpty()) return false
        val target: LocalBridge.Call?
        synchronized(this) {
            target = byId.remove(reqId)
            if (target != null) activeCalls.remove(target)
        }
        if (target != null) {
            target.cancel()
            return true
        }
        return false
    }

    fun release(reqId: String?, call: LocalBridge.Call) {
        synchronized(this) {
            activeCalls.remove(call)
            if (reqId != null && reqId.isNotEmpty() && byId[reqId] === call) {
                byId.remove(reqId)
            }
        }
        call.close()
    }

    fun cancelAll(markDestroyed: Boolean) {
        val snapshot: List<LocalBridge.Call>
        synchronized(this) {
            if (markDestroyed) destroyed = true
            pageGeneration++
            snapshot = ArrayList(activeCalls)
            activeCalls.clear()
            byId.clear()
        }
        for (call in snapshot) {
            call.cancel()
        }
    }

    @Synchronized
    fun activeCount(): Int = activeCalls.size

    @Synchronized
    fun idCount(): Int = byId.size
}