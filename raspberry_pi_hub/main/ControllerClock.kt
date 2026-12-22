package org.aerovision.hub

import java.time.Instant
import java.util.UUID
import org.json.JSONObject

data class ClockAnchor(val source: String, val bootCount: Int, val utc: Instant,
                       val elapsedNanos: Long, val uncertaintyMillis: Long)

interface ClockStorage {
    fun load(): ClockAnchor?
    fun save(anchor: ClockAnchor)
}

/** App UTC, independent of Android wall time. Refresh only on the serial network worker. */
class ControllerClock(private val endpoints: ControllerEndpoints?, private val bootCount: Int,
                      private val storage: ClockStorage, private val elapsedNanos: () -> Long,
                      private val http: ControllerTransport = UrlControllerTransport(3_000),
                      private val nonce: () -> String = { UUID.randomUUID().toString() }) {
    @Volatile private var anchor: ClockAnchor? = runCatching { storage.load() }.getOrNull()?.takeIf {
        bootCount >= 0 && it.bootCount == bootCount && it.source == endpoints?.api &&
            it.elapsedNanos in 0..elapsedNanos() && it.uncertaintyMillis in 0..MAX_ROUND_TRIP_MILLIS / 2 + 1
    }
    private var nextAttemptNanos = 0L
    private var lastAttemptNanos = -1L
    private var failures = 0
    val ready: Boolean get() = anchor?.let { elapsedNanos() >= it.elapsedNanos } == true
    @Volatile var status: String = when {
        ready -> "Clock ready · calibration restored for this boot"
        endpoints == null -> "Clock unavailable · configure a backend for calibration"
        else -> "Clock waiting · connect Wi-Fi before live recording"
    }
        private set

    fun now(): Instant {
        val saved = anchor ?: error("Connect Wi-Fi to calibrate time before starting a live session.")
        val elapsed = elapsedNanos() - saved.elapsedNanos
        check(elapsed >= 0) { "Clock needs calibration before starting a live session." }
        return saved.utc.plusNanos(elapsed)
    }

    fun networkAvailable() {
        val now = elapsedNanos()
        // Coalesce startup/network flaps without delaying the first calibration.
        nextAttemptNanos = if (lastAttemptNanos < 0) now else maxOf(now, lastAttemptNanos + RETRY_MIN_NANOS)
    }

    fun refreshIfDue() {
        val endpoint = endpoints ?: return
        val sent = elapsedNanos()
        if (sent < nextAttemptNanos) return
        lastAttemptNanos = sent
        try {
            val requestNonce = nonce()
            val response = http.send("GET", endpoint.api + "/controller/time?nonce=$requestNonce", null, null, false)
            val received = elapsedNanos()
            val roundTrip = received - sent
            check(response.status == 200 && roundTrip in 0..MAX_ROUND_TRIP_MILLIS * 1_000_000) { "Unreliable clock response" }
            val reply = JSONObject(response.body)
            check(reply.length() == 3 && reply.get("contract_version") == 1 && reply.getString("nonce") == requestNonce)
            val text = reply.getString("server_time")
            check(text.matches(Regex("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,9})?Z")))
            val utc = Instant.parse(text)
            // The response's UTC belongs inside this measured interval; midpoint estimates transit.
            val calibrated = ClockAnchor(endpoint.api, bootCount, utc, sent + roundTrip / 2,
                (roundTrip + 1_999_999) / 2_000_000 + 1)
            anchor = calibrated
            val cached = bootCount >= 0 && runCatching { storage.save(calibrated) }.isSuccess
            failures = 0
            nextAttemptNanos = received + REFRESH_NANOS
            status = if (cached) "Clock ready · synchronized over Wi-Fi" else
                "Clock ready · Wi-Fi needed again after app restart"
        } catch (_: Exception) {
            val backoff = minOf(60L, 2L shl minOf(failures++, 5)) * 1_000_000_000
            nextAttemptNanos = elapsedNanos() + backoff
            status = if (ready) "Clock ready · using last calibration; retrying online" else
                "Clock waiting · cannot verify time; check Wi-Fi and Android date"
        }
    }

    companion object {
        const val MAX_ROUND_TRIP_MILLIS = 5_000L
        const val REFRESH_NANOS = 30L * 60 * 1_000_000_000
        const val RETRY_MIN_NANOS = 2_000_000_000L
    }
}
