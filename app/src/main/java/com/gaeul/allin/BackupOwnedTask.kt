package com.gaeul.allin

/** Executor tasks own their secrets from construction until completion or discard. */
internal abstract class BackupOwnedTask : Runnable, AutoCloseable {
    private var started = false
    private var closed = false

    final override fun run() {
        synchronized(this) {
            if (closed) return
            started = true
        }
        try {
            execute()
        } finally {
            synchronized(this) {
                if (!closed) {
                    closed = true
                    clear()
                }
            }
        }
    }

    final override fun close() {
        synchronized(this) {
            if (!started && !closed) {
                closed = true
                clear()
            }
        }
    }

    protected abstract fun execute()

    protected abstract fun clear()
}