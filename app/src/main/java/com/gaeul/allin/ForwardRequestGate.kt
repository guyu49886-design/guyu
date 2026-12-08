package com.gaeul.allin

/** Admission and recovery share one lock so an idle observation cannot race a new stream. */
internal class ForwardRequestGate {
    private var active = 0
    private var draining = false

    @Synchronized
    fun enter(): Boolean {
        if (draining) return false
        active++
        return true
    }

    @Synchronized
    fun leave() { if (active > 0) active-- }

    @Synchronized
    fun active(): Int = active

    @Synchronized
    fun beginRecovery(): Boolean {
        if (draining || active != 0) return false
        draining = true
        return true
    }
}