package com.gaeul.allin

import java.io.IOException

/**
 * Send-stage evidence for the single Raccoon refresh POST.
 *
 * The refresh token is one-use material: the vendor may rotate it the moment it processes the
 * request. So when the POST produces no usable response, a caller has to tell two very different
 * things apart:
 *
 * - **Provably not executed** - the link was never established, so not one request byte could have
 *   reached the vendor. The same refresh token is still current and may be sent again.
 * - **Unknown** - the request may already have been executed, or the evidence is missing or
 *   contradictory. The old token may be spent, so it must never be replayed.
 *
 * Classification is conservative by construction and is derived from declared stage/byte evidence
 * only, never from the exception type, class or message:
 *
 * ```
 * NOT_EXECUTED  iff  stage is NOT_STARTED or NOT_CONNECTED  and  requestBytesWritten == 0
 * UNKNOWN       otherwise
 * ```
 *
 * Nothing here may carry a credential: messages and [Failure.diagnostic] are built only from stage
 * names and byte counts.
 */
class RaccoonRefreshSend private constructor() {

    /** How far the refresh POST got before it failed. */
    enum class Stage {
        /** Nothing was attempted: no socket was opened and the caller refuses to send. */
        NOT_STARTED,

        /** DNS/TCP/proxy/TLS never completed, so not one request byte was written. */
        NOT_CONNECTED,

        /** A write to the request stream was attempted, whether it acknowledged bytes or not. */
        WRITING,

        /** The complete request was written and the status line is still outstanding. */
        WRITTEN,

        /** Reading the status line/headers; no usable status yet. */
        READING_STATUS,

        /** A status was read, but the body is incomplete, unreadable or over the size limit. */
        READING_BODY,

        /** The transport failed without declaring a stage. */
        UNSPECIFIED
    }

    enum class Execution { NOT_EXECUTED, UNKNOWN }

    /** Transport-level refresh failure with declared send-stage evidence. */
    class Failure internal constructor(
        stage: Stage?,
        @JvmField val requestBytesWritten: Long,
        @JvmField val requestBytesTotal: Long,
        private val declared: Boolean,
        message: String?,
        cause: Throwable?
    ) : IOException(message, cause) {
        @JvmField
        val stage: Stage = stage ?: Stage.UNSPECIFIED

        fun execution(): Execution = executionOf(stage, requestBytesWritten)

        /** True only when the vendor provably never saw a request byte. */
        fun provablyNotExecuted(): Boolean = execution() == Execution.NOT_EXECUTED

        /** True when the transport declared the stage instead of this layer defaulting it. */
        fun declaredEvidence(): Boolean = declared

        /** Credential-free description of the failure: stage names and byte counts only. */
        fun diagnostic(): String {
            val verdict = if (provablyNotExecuted()) {
                "was provably not executed"
            } else {
                "may already have been executed"
            }
            val undeclared = if (declared) "" else ", undeclared"
            return "Raccoon refresh $verdict (stage=${stage.name}, bytes=$requestBytesWritten/" +
                "$requestBytesTotal$undeclared)"
        }

        companion object {
            private const val serialVersionUID = 1L
        }
    }

    companion object {
        /**
         * Strict classifier: a pre-send stage only proves non-execution when the transport also
         * reports that it wrote zero request bytes. Every other combination - including a
         * contradictory one such as NOT_CONNECTED with bytes written - reads as UNKNOWN.
         */
        @JvmStatic
        fun executionOf(stage: Stage?, requestBytesWritten: Long): Execution {
            if (stage == Stage.NOT_STARTED || stage == Stage.NOT_CONNECTED) {
                return if (requestBytesWritten == 0L) Execution.NOT_EXECUTED else Execution.UNKNOWN
            }
            return Execution.UNKNOWN
        }

        /** A failure that happened before any request byte could be written. */
        @JvmStatic
        fun notSent(stage: Stage?, requestBytesTotal: Long, message: String?, cause: Throwable?): Failure {
            require(stage == Stage.NOT_STARTED || stage == Stage.NOT_CONNECTED) {
                "notSent requires NOT_STARTED or NOT_CONNECTED"
            }
            return Failure(stage, 0L, requestBytesTotal, true, message, cause)
        }

        /** A failure whose outcome cannot be proven; `requestBytesWritten` may be -1 (unknown). */
        @JvmStatic
        fun unknown(
            stage: Stage?,
            requestBytesWritten: Long,
            requestBytesTotal: Long,
            message: String?,
            cause: Throwable?
        ): Failure {
            require(stage != Stage.NOT_STARTED && stage != Stage.NOT_CONNECTED) {
                "use notSent for a provable pre-send failure"
            }
            return Failure(stage, requestBytesWritten, requestBytesTotal, true, message, cause)
        }

        /** Fail closed: a transport error without declared evidence is UNKNOWN, never "not sent". */
        @JvmStatic
        fun wrap(transportFailure: IOException?): Failure {
            if (transportFailure is Failure) return transportFailure
            requireNotNull(transportFailure) { "failure required" }
            return Failure(Stage.UNSPECIFIED, -1L, -1L, false, text(transportFailure), transportFailure)
        }

        /** Fail closed for a transport crash: the outcome is unknown, never "not sent". */
        @JvmStatic
        fun wrapCrash(transportCrash: RuntimeException?): Failure {
            requireNotNull(transportCrash) { "failure required" }
            return Failure(Stage.UNSPECIFIED, -1L, -1L, false, text(transportCrash), transportCrash)
        }

        /**
         * Whether a caught failure proves that the one-use value was never sent. A gateway may
         * release its reservation only when this returns true; every other failure must keep it.
         */
        @JvmStatic
        fun releasesReservation(failure: Throwable?): Boolean =
            failure is Failure && failure.provablyNotExecuted()

        /** Keeps the transport's own wording so user-facing text stays unchanged. */
        private fun text(failure: Throwable?): String {
            val message = failure?.message
            return if (message == null || message.trim().isEmpty()) {
                "Raccoon refresh transport failed"
            } else {
                message
            }
        }
    }
}