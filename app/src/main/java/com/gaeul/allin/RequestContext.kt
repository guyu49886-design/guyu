package com.gaeul.allin

import java.io.IOException
import java.net.HttpURLConnection
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Explicit request lifetime. Only the gateway response writer advances delivery phases. */
class RequestContext @JvmOverloads constructor(
    @JvmField val protocol: String,
    @JvmField val network: NetworkPolicy.Snapshot,
    durationMillis: Long,
    @JvmField val quirks: ProviderQuirks.Snapshot?,
    @JvmField internal val explicitSession: String,
    @JvmField internal val authScope: String,
    @JvmField internal val affinityEpoch: Long
) : OutboundLimiter.Cancellation, AutoCloseable {

    enum class Phase { UNCOMMITTED, HEADERS, BUSINESS, TERMINAL }

    @JvmField
    val requestId: String = UUID.randomUUID().toString()

    @JvmField
    val deadlineNanos: Long

    @JvmField
    var copilotConversationScope: String = ""

    // Opaque conversation state, acquired before account selection and owned by this request.
    @JvmField
    var conversationSession: String = ""

    @JvmField
    var conversationModel: String = ""

    @JvmField
    var conversationKey: SessionAffinity.Key? = null

    @JvmField
    var conversationLease: SessionAffinity.Lease? = null

    @JvmField
    var accountConversation: Boolean = false

    @JvmField
    var accountRouteReason: String = ""

    @JvmField
    val conversationRotations: MutableMap<String, LongArray> = HashMap()

    @JvmField
    val conversationRotationSlots: MutableMap<String, MutableList<String>> = HashMap()

    @JvmField var conversationHistory: ConversationHistory.Context? = null

    @JvmField
    var heldResponse: Boolean = false

    @Volatile
    @JvmField
    var affinitySemantic: AtomicBoolean = AtomicBoolean()

    @Volatile
    @Transient
    @JvmField
    var ownerServer: GatewayServer? = null

    @JvmField
    val entryCounted: AtomicBoolean = AtomicBoolean(false)

    @JvmField
    val accountRoutingLeases: MutableMap<String, RecentUsageScheduler.Lease> = HashMap()

    @JvmField
    val diagnosticScope: RequestDiagnostics.Logical = RequestDiagnostics.Logical()

    private val cancelled = AtomicBoolean()
    private val connections = HashSet<HttpURLConnection>()
    private val cleanups = HashSet<Runnable>()

    @Volatile
    private var phase: Phase = Phase.UNCOMMITTED

    @Volatile
    private var reason: String = ""

    private var antigravityBare429CooledAccount: String? = null

    // The existing generic body observer also sees HTTP framing. Do not promote it to diagnostic BUSINESS.
    private var diagnosticHeadersSeen = false

    constructor(protocol: String, network: NetworkPolicy.Snapshot, durationMillis: Long) :
        this(protocol, network, durationMillis, null, "", "", 0)

    init {
        deadlineNanos = System.nanoTime() +
            Math.max(1, Math.min(RequestTiming.MAX_REQUEST_MS, durationMillis)) * 1000000L
    }

    @Synchronized
    fun diagnosticResponsePhase(): String = if (diagnosticHeadersSeen) "headers" else "uncommitted"

    fun remainingMillis(): Long =
        Math.max(0, (deadlineNanos - System.nanoTime() + 999999L) / 1000000L)

    override fun isCancelled(): Boolean =
        cancelled.get() || Thread.currentThread().isInterrupted || remainingMillis() == 0L

    @Synchronized
    fun phase(): Phase = phase

    @Synchronized
    fun headersWritten() {
        diagnosticHeadersSeen = true
        if (phase == Phase.UNCOMMITTED) phase = Phase.HEADERS
    }

    @Synchronized
    fun businessWritten() {
        if (phase != Phase.TERMINAL) phase = Phase.BUSINESS
    }

    fun mayReplay(): Boolean = phase == Phase.UNCOMMITTED && !isCancelled()

    /** Only for a fully read, explicit upstream rejection. Waiting SSE comments
     * may commit headers; they are not model output or evidence of execution. */
    @Synchronized
    fun mayContinueAfterRejection(): Boolean =
        (phase == Phase.UNCOMMITTED || phase == Phase.HEADERS) && !isCancelled()

    fun cancelReason(): String = reason

    @Synchronized
    fun claimAntigravityBare429Cooldown(accountIdentity: String?): Boolean {
        if (accountIdentity == null || accountIdentity.isEmpty()) return false
        if (antigravityBare429CooledAccount == null) {
            antigravityBare429CooledAccount = accountIdentity
            return true
        }
        return antigravityBare429CooledAccount == accountIdentity
    }

    @Synchronized
    @Throws(IOException::class, InterruptedException::class)
    fun awaitMillis(millis: Long) {
        val end = System.nanoTime() + Math.max(0L, Math.min(millis, remainingMillis())) * 1000000L
        while (true) {
            check()
            val left = Math.min(end - System.nanoTime(), deadlineNanos - System.nanoTime())
            if (left <= 0) {
                check()
                return
            }
            TimeUnit.NANOSECONDS.timedWait(this, left)
        }
    }

    @Throws(IOException::class)
    fun check() {
        if (isCancelled()) throw IOException("Request cancelled or deadline exceeded")
    }

    @Throws(IOException::class)
    fun attach(connection: HttpURLConnection) {
        synchronized(this) {
            check()
            connections.add(connection)
        }
    }

    @Synchronized
    fun detach(connection: HttpURLConnection) {
        connections.remove(connection)
    }

    fun onClose(action: Runnable) {
        synchronized(this) {
            if (!cancelled.get()) {
                cleanups.add(action)
                return
            }
        }
        action.run()
    }

    @Synchronized
    fun removeCleanup(action: Runnable) {
        cleanups.remove(action)
    }

    fun cancel(why: String) {
        if (!cancelled.compareAndSet(false, true)) return
        val conns: List<HttpURLConnection>
        val actions: List<Runnable>
        synchronized(this) {
            reason = why
            phase = Phase.TERMINAL
            conns = ArrayList(connections)
            connections.clear()
            actions = ArrayList(cleanups)
            cleanups.clear()
            (this as Object).notifyAll()
        }
        for (c in conns) {
            try {
                c.disconnect()
            } catch (ignored: Throwable) {
            }
        }
        for (r in actions) {
            try {
                r.run()
            } catch (ignored: Throwable) {
            }
        }
    }

    override fun close() {
        cancel("finished")
    }
}