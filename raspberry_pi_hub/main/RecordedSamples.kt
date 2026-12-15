package org.aerovision.hub

import org.aerovision.hub.garmin_hrm.HeartRateReading
import org.aerovision.hub.vakaros_atlas.AtlasSample
import org.json.JSONArray

/** Original decoded sensor values. Never record rounded/stale HUD values as live data. */
object RecordedSamples {
    fun heartRate(value: HeartRateReading): Map<String, Any?> = mapOf(
        "bpm" to value.bpm, "contact_detected" to value.contactDetected,
        "energy_expended_kj" to value.energyExpendedKj,
        "rr_intervals_ms" to JSONArray(value.rrIntervalsMs))

    fun atlas(value: AtlasSample): Map<String, Any?> = mapOf(
        "trim_raw_deg" to value.trimRaw.toDouble(), "heel_raw_deg" to value.heelRaw.toDouble(),
        "sog_mps" to value.sogMetersPerSecond?.toDouble(), "latitude" to value.latitude?.toDouble(),
        "longitude" to value.longitude?.toDouble(), "heading_deg" to value.headingCandidateDegrees?.toDouble(),
        "cog_deg" to value.cogDegrees)
}
