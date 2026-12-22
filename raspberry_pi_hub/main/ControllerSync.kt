package org.aerovision.hub

import java.io.Closeable
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min
import kotlin.random.Random

data class ControllerSyncStatus(val message: String, val pending: Long, val blocked: Boolean = false)

/** One bounded pass, with injectable clocks/transport for deterministic offline tests. */
class ControllerSync(private val store: RecordingStore, private val auth: ControllerAuth,
                     private val endpoints: ControllerEndpoints, private val http: ControllerTransport,
                     private val clock: () -> Long = System::currentTimeMillis,
                     private val jitter: () -> Double = { Random.nextDouble(0.75, 1.25) }) {
    private val queue = RecordingUploads(store)
    private var attempts = 0
    private var lastOwner: String? = null
    private var lastMessage = "Ready"

    fun networkAvailable() { auth.current?.ownerId?.let { queue.clearDelay(it, transientOnly = true) } }
    fun signedIn() { auth.current?.ownerId?.let(queue::authorized); attempts = 0 }
    fun retryHeld() {
        auth.current?.ownerId?.let(queue::retryHeld)
        attempts = 0
    }
    fun pass(): ControllerSyncStatus {
        val account = auth.current ?: return status("Sign in to synchronize; local data is retained")
        if (account.ownerId != lastOwner) { lastOwner = account.ownerId; attempts = 0 }
        if (clock() < queue.retryAt(account.ownerId)) return status(lastMessage)
        repeat(4) {
            val request = queue.next(account.ownerId) ?: return status(
                if (queue.blocked(account.ownerId)) "Uploads held for review; data retained" else "Connected · no pending uploads for this surfer",
                queue.blocked(account.ownerId))
            try {
                var reply = send(request, auth.token(request.ownerId))
                if (reply.status == 401) reply = send(request, auth.token(request.ownerId, force = true))
                when {
                    reply.status == 200 -> {
                        try { queue.acknowledge(request, reply.body) }
                        catch (_: Exception) { return delayed("Invalid acknowledgment; data retained") }
                        attempts = 0; queue.clearDelay(account.ownerId)
                    }
                    reply.status in listOf(401, 403) -> {
                        queue.blockOwner(account.ownerId, "HTTP_${reply.status}")
                        return status("Sign in again as the original surfer; data retained", true)
                    }
                    reply.status in listOf(409, 422) || reply.status in 300..499 && reply.status != 429 -> {
                        queue.quarantine(request, "HTTP_${reply.status}")
                        // Other valid sessions can continue on the next iteration/pass.
                    }
                    else -> return delayed("Reconnecting · local data retained", reply.retryAfterMillis)
                }
            } catch (_: ControllerAuthError) {
                queue.blockOwner(account.ownerId, "AUTH_REQUIRED")
                return status("Sign in again as the original surfer; data retained", true)
            } catch (failure: ControllerUnavailable) {
                return delayed("Authentication reconnecting; data retained", failure.retryAfterMillis)
            } catch (_: IOException) {
                return delayed("Offline · local data retained")
            } catch (_: Exception) {
                return delayed("Synchronization unavailable; local data retained")
            }
        }
        return status("Synchronizing pending records", queue.blocked(account.ownerId))
    }
    private fun send(request: UploadRequest, token: String) =
        http.send(request.method, endpoints.api + request.path, request.payload, token, false)
    private fun delayed(message: String, serverDelay: Long = 0): ControllerSyncStatus {
        val backoff = ((1000L shl min(attempts++, 6)) * jitter().coerceIn(0.75, 1.25)).toLong().coerceAtMost(60_000)
        auth.current?.ownerId?.let { queue.delay(it, clock() + maxOf(backoff, serverDelay.coerceIn(0, 86_400_000)), serverDelay > 0) }
        lastMessage = message
        return status(message)
    }
    private fun status(message: String, blocked: Boolean = false) = ControllerSyncStatus(message, store.stats().pending, blocked)
}

/** Application-scoped serial network worker. Disk locks never span requests. */
class ControllerSyncRunner(private val auth: ControllerAuth,
                           private val store: () -> RecordingStore?,
                           private val endpoints: ControllerEndpoints,
                           private val dispatch: (() -> Unit) -> Unit,
                           private val clock: ControllerClock? = null) : Closeable {
    private val executor = Executors.newSingleThreadScheduledExecutor()
    private val queued = AtomicBoolean(false)
    private var sync: ControllerSync? = null
    @Volatile var status = ControllerSyncStatus("Connecting", 0)
        private set
    @Volatile var accountBusy = false
        private set
    var onChange: () -> Unit = {}
    init { executor.scheduleWithFixedDelay({ pump() }, 0, 2, TimeUnit.SECONDS) }
    fun wake() {
        if (!queued.compareAndSet(false, true)) return
        executor.execute { queued.set(false); clock?.networkAvailable(); sync?.networkAvailable(); pump() }
    }
    private fun pump() {
        try {
            clock?.refreshIfDue() // Before sign-in; time metadata does not require an account.
            val database = store() ?: return
            val engine = sync ?: ControllerSync(database, auth, endpoints, UrlControllerTransport()).also { sync = it }
            status = engine.pass()
        } catch (_: Exception) { status = ControllerSyncStatus("Local queue unavailable; data retained", 0, true) }
        dispatch { onChange() }
    }
    fun signIn(email: String, password: String, done: (Result<Unit>) -> Unit) {
        if (accountBusy) { dispatch { done(Result.failure(ControllerAuthError("Another account operation is in progress."))) }; return }
        accountBusy = true
        executor.execute {
            val result = runCatching { auth.signIn(email, password) }.map { account ->
                // Queue maintenance cannot turn a successful account connection into a failed sign-in.
                runCatching {
                    store()?.let { RecordingUploads(it).authorized(account.ownerId) }
                    sync?.signedIn()
                }
                Unit
            }
            status = ControllerSyncStatus(if (result.isSuccess) "Surfer connected" else
                "Sign-in failed; check account verification and connection", status.pending)
            accountBusy = false
            dispatch { done(result); onChange() }
            if (result.isSuccess) pump()
        }
    }
    fun signOut(done: () -> Unit) {
        if (accountBusy) return
        accountBusy = true
        executor.execute {
            val success = runCatching { auth.signOut() }.isSuccess
            if (!success) status = ControllerSyncStatus("Unable to clear saved sign-in; retry", status.pending)
            accountBusy = false
            dispatch { done(); onChange() }
            pump()
        }
    }
    fun retryHeld() { executor.execute { sync?.retryHeld(); pump() } }
    fun backgroundPass(done: (Boolean) -> Unit) {
        executor.execute {
            pump()
            val retry = runCatching {
                val database = store() ?: return@runCatching true
                if (clock != null && !clock.ready) return@runCatching true
                val owner = auth.current?.ownerId ?: return@runCatching false
                RecordingUploads(database).next(owner) != null
            }.getOrDefault(false)
            dispatch { done(retry) }
        }
    }
    override fun close() { executor.shutdownNow() }
}
