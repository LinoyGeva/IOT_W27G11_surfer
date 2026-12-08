package org.aerovision.hub

import org.aerovision.hub.garmin_hrm.HeartRateReading
import org.aerovision.hub.vakaros_atlas.AtlasProtocol
import org.aerovision.hub.vakaros_atlas.AtlasSample

/** In-memory live inputs, with host monotonic reception times; no inferred GNSS fix. */
class LiveTelemetry {
    private var hr: HeartRateReading? = null
    private var hrAt: Long? = null
    private var atlas: AtlasSample? = null
    private var atlasAt: Long? = null

    fun heartRate(reading: HeartRateReading, receivedMs: Long) {
        hr = reading
        hrAt = receivedMs
    }

    fun atlas(reading: AtlasSample, receivedMs: Long) {
        atlas = reading
        atlasAt = receivedMs
    }

    fun clearHeartRate() { hr = null; hrAt = null }
    fun clearAtlas() { atlas = null; atlasAt = null }
    fun heartRateFresh(nowMs: Long) = fresh(hrAt, nowMs, HR_STALE_MS)
    fun atlasFresh(nowMs: Long) = fresh(atlasAt, nowMs, ATLAS_STALE_MS)

    fun metrics(nowMs: Long): UiMetrics {
        val heart = hr.takeIf { heartRateFresh(nowMs) && it?.contactDetected != false }
        val board = atlas.takeIf { atlasFresh(nowMs) }
        return UiMetrics(
            heartRateBpm = heart?.bpm?.toDouble()?.takeIf { it > 0 },
            courseDegrees = board?.cogDegrees?.toDouble(),
            speedMetresPerSecond = board?.sogMetersPerSecond?.toDouble(),
            heelDegrees = board?.let { AtlasProtocol.signed(it.heelRaw).toDouble() },
            trimDegrees = board?.let { AtlasProtocol.signed(it.trimRaw).toDouble() },
            // Same packet/reception time as COG. Reference remains Atlas-configured, uncorrected.
            headingDegrees = board?.headingCandidateDegrees?.toDouble()?.takeIf { it in 0.0..360.0 },
        )
    }

    fun availability(nowMs: Long) = SensorAvailability(
        heartRate = metrics(nowMs).heartRateBpm != null,
        atlas = atlasFresh(nowMs),
    )

    fun heartRateQuality(nowMs: Long): String = when {
        !heartRateFresh(nowMs) -> "Waiting / stale"
        hr?.contactDetected == false -> "No skin contact"
        hr?.bpm == 0 -> "No pulse reading"
        else -> "Live"
    }

    companion object {
        const val HR_STALE_MS = 5_000L
        const val ATLAS_STALE_MS = 2_000L
        private fun fresh(at: Long?, now: Long, limit: Long) = at != null && now - at in 0 until limit
    }
}
