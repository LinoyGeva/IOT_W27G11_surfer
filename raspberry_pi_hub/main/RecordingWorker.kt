package org.aerovision.hub

import java.io.Closeable
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

interface RecordingActions {
    fun start(mode: RecordingMode, done: (Result<LocalRecording>) -> Unit)
    fun pause(sessionId: String, done: (Result<Unit>) -> Unit)
    fun resume(sessionId: String, done: (Result<Unit>) -> Unit)
    fun stop(sessionId: String, done: (Result<Unit>) -> Unit)
    fun capture(sessionId: String, stream: String, fields: Map<String, Any?>, monotonicNanos: Long)
}

/** Ordered local disk work. Bounded sample backlog; control writes retain queue space. */
class RecordingWorker(private val open: () -> RecordingStore,
                      private val owner: () -> String,
                      private val dispatch: (() -> Unit) -> Unit,
                      private val onFailure: (String) -> Unit,
                      private val wallClock: () -> Instant = Instant::now,
                      private val monotonicClock: () -> Long = System::nanoTime,
                      private val freeBytes: () -> Long = { Long.MAX_VALUE },
                      private val maxQueuedSamples: Int = 256,
                      private val onPending: () -> Unit = {},
                      private val liveTime: () -> RecordingTime = {
                          RecordingTime(wallClock(), RecordingTimeQuality.DEVICE_UNVERIFIED)
                      }, private val grant: () -> String? = { null }) : RecordingActions, Closeable {
    private val executor = Executors.newSingleThreadExecutor()
    private val queuedSamples = AtomicInteger()
    @Volatile private var store: RecordingStore? = null
    private var active: LocalRecording? = null
    @Volatile private var acceptingId: String? = null
    @Volatile private var acceptingAfterNanos = Long.MAX_VALUE
    @Volatile private var fault: String? = null

    init {
        executor.execute {
            try { store = open().also { it.recover() } }
            catch (_: Exception) { fail("Local recording storage is unavailable; existing data is retained.") }
        }
    }

    override fun start(mode: RecordingMode, done: (Result<LocalRecording>) -> Unit) {
        executor.execute {
            val result = runCatching {
                check(fault == null) { fault ?: "Recording unavailable" }
                check(active == null) { "A recording is already active" }
                requireSpace()
                val mono = monotonicClock()
                val time = if (mode == RecordingMode.LIVE) liveTime() else null
                val at = time?.utc ?: wallClock()
                val ownerId = if (mode == RecordingMode.SYNTHETIC) SYNTHETIC_OWNER else owner()
                check(ownerId.isNotEmpty()) { "Configure a surfer before starting a live recording" }
                store!!.start(ownerId, mode, at, mono, time?.quality, if (mode == RecordingMode.LIVE) grant() else null).also {
                    active = it; acceptingAfterNanos = mono; acceptingId = it.sessionId
                    if (mode == RecordingMode.LIVE) runCatching { onPending() }
                }
            }
            dispatch { done(result) }
        }
    }

    override fun pause(sessionId: String, done: (Result<Unit>) -> Unit) {
        acceptingId = null
        val pausedAt = monotonicClock()
        executor.execute {
            // Already accepted samples drain first. Pause does not finalize the session.
            val result = runCatching {
                val session = active
                check(session?.sessionId == sessionId) { fault ?: "No session to pause" }
                store!!.captureState(sessionId, "paused", receptionTime(session!!, pausedAt))
                if (session.mode == RecordingMode.LIVE) runCatching { onPending() }
                Unit
            }
            if (result.isFailure) fail("Unable to persist pause; local data is retained for recovery.")
            dispatch { done(result) }
        }
    }

    override fun resume(sessionId: String, done: (Result<Unit>) -> Unit) {
        val resumedAt = monotonicClock()
        executor.execute {
            val result = runCatching {
                check(fault == null && active?.sessionId == sessionId) { fault ?: "No session to resume" }
                requireSpace()
                store!!.captureState(sessionId, "recording", receptionTime(active!!, resumedAt))
                acceptingAfterNanos = resumedAt
                acceptingId = sessionId
                if (active!!.mode == RecordingMode.LIVE) runCatching { onPending() }
            }
            if (result.isFailure) fail("Unable to resume recording; local data is retained for recovery.")
            dispatch { done(result) }
        }
    }

    override fun stop(sessionId: String, done: (Result<Unit>) -> Unit) {
        acceptingId = null // Reject new callbacks; already queued samples finish before Stop.
        val stopNanos = monotonicClock()
        executor.execute {
            val result = runCatching {
                val session = active ?: error(fault ?: "No recording is active")
                check(session.sessionId == sessionId)
                store!!.stop(sessionId, receptionTime(session, stopNanos))
                active = null
                if (session.mode == RecordingMode.LIVE) runCatching { onPending() }
            }
            if (result.isFailure) fail("Unable to save recording stop; data is retained for recovery.")
            dispatch { done(result) }
        }
    }

    override fun capture(sessionId: String, stream: String, fields: Map<String, Any?>, monotonicNanos: Long) {
        if (acceptingId != sessionId || monotonicNanos < acceptingAfterNanos) return
        if (queuedSamples.incrementAndGet() > maxQueuedSamples) {
            queuedSamples.decrementAndGet()
            acceptingId = null
            executor.execute { fail("Local recording could not keep up; capture stopped and data retained.") }
            return
        }
        executor.execute {
            try {
                val session = active
                if (session != null && session.sessionId == sessionId) {
                    requireSpace()
                    store!!.append(session, stream, receptionTime(session, monotonicNanos), fields)
                    if (session.mode == RecordingMode.LIVE) runCatching { onPending() }
                }
            } catch (_: Exception) {
                fail("Unable to save sensor data; recording stopped and pending data retained.")
            } finally { queuedSamples.decrementAndGet() }
        }
    }

    private fun requireSpace() = check(freeBytes() >= RESERVED_BYTES) {
        "Local storage is nearly full; pending data is retained"
    }
    private fun receptionTime(session: LocalRecording, nanos: Long): Instant {
        require(nanos >= session.monotonicStartNanos) { "Callback predates this recording" }
        return session.startedAt.plusNanos(nanos - session.monotonicStartNanos)
    }
    private fun fail(message: String) {
        acceptingId = null
        fault = message
        active?.let { session -> runCatching { store?.failRecording(session.sessionId) } }
        active = null
        dispatch { onFailure(message) }
    }
    override fun close() {
        acceptingId = null
        executor.execute { store?.close() }
        executor.shutdown()
    }
    fun storeForSync(): RecordingStore? = store
    fun inspectPendingUploads(done: (Result<Long>) -> Unit) {
        executor.execute {
            val result = runCatching { checkNotNull(store) { "Recording queue is not ready" }.pendingLiveUploads() }
            dispatch { done(result) }
        }
    }
    fun inspectGrant(id: String?, done: (Result<Pair<Long, Set<String>>>) -> Unit) {
        executor.execute {
            val result = runCatching { checkNotNull(store).let { it.grantSequence(id) to it.grantIds() } }
            dispatch { done(result) }
        }
    }
    companion object {
        const val SYNTHETIC_OWNER = "00000000-0000-4000-8000-000000000999"
        const val RESERVED_BYTES = 8L * 1024 * 1024
    }
}
