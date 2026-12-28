package org.aerovision.hub

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.UUID

/** Safe projections only: no producer messages, credentials, addresses, names or session IDs. */
data class SetupHealth(val code: String, val component: String = "HUB", val level: String = "WARN", val count: Long? = null)

class SetupDiagnostics(private val now: () -> Long, private val utc: () -> Instant? = { null }) {
    private var scope = UUID.randomUUID().toString()
    private var sequence = 0L
    private val rows = ArrayDeque<JSONObject>()
    private val seen = linkedSetOf<String>()
    private var healthCodes = emptySet<String>()
    private val errorCodes = WifiSetupError.entries.map { it.name }.toSet()
    private val states = setOf("WIFI_SCANNING", "WIFI_CONNECTING", "WIFI_SCAN_COMPLETE", "WIFI_CONNECTED",
        "EQUIPMENT_SCANNING", "EQUIPMENT_CONNECTING", "EQUIPMENT_READY", "EQUIPMENT_SAVED",
        "ACCOUNT_PREPARING", "ACCOUNT_PREPARED", "ACCOUNT_CONNECTING", "ACCOUNT_CONNECTED", "CONDITION_CLEARED")
    private val healthAllowlist = setOf("WIFI_OFF", "WIFI_DISCONNECTED", "INTERNET_UNAVAILABLE", "WIFI_STATUS_UNKNOWN",
        "PERMISSION_REQUIRED", "LOCATION_REQUIRED", "MANAGED_DEVICE_REQUIRED", "NO_CONNECTED_DEVICE",
        "GLASSES_NOT_CONNECTED", "ATLAS_NOT_CONNECTED", "HR_NOT_CONNECTED", "TIME_UNVERIFIED",
        "HEALTH_UNAVAILABLE", "RECORDING_ERROR", "STORAGE_LOW", "UPLOAD_BLOCKED", "UPLOAD_PENDING", "CONFIGURATION_PENDING")

    fun clear() { rows.clear(); scope = UUID.randomUUID().toString(); sequence = 0; healthCodes = emptySet() }
    fun observe(family: String, state: JSONObject) {
        val component = if (family == "equipment") when (state.optString("kind")) {
            "GLASSES" -> "MAVERICK"; "ATLAS" -> "VAKAROS_ATLAS"; "HR" -> "GARMIN_HRM"; else -> "HUB"
        } else "HUB"
        val request = safeId(state.optString("request_id"))
        val error = state.optString("error").takeIf { it in errorCodes }
        val code = error ?: "${family.uppercase()}_${state.optString("state")}".takeIf { it in states } ?: return
        val key = "$family:$request:$code:${state.optLong("sequence", -1)}"
        if (!seen.add(key)) return
        while (seen.size > 256) seen.remove(seen.first())
        append(code, component, if (error == null) "INFO" else "WARN", request)
    }
    fun rejected(family: String, code: WifiSetupError, requestId: String?) {
        val id = safeId(requestId)
        val key = "$family:$id:${code.name}"
        // State observation and command result for the same failure are one event.
        if (rows.any { it.optString("request_id") == id && it.optString("code") == code.name }) return
        if (!seen.add(key)) return
        while (seen.size > 256) seen.remove(seen.first())
        append(code.name, "HUB", "WARN", id)
    }
    private fun append(code: String, component: String, level: String, request: String? = null, count: Long? = null) {
        if (sequence >= 1_000_000_000L) clear()
        val at = runCatching { utc()?.toString() }.getOrNull()
        val row = JSONObject().put("event_id", UUID.randomUUID().toString()).put("sequence", ++sequence)
            .put("at_ms", now()).put("occurred_at", at ?: JSONObject.NULL)
            .put("code", code).put("component", component).put("level", level)
            .put("request_id", request ?: JSONObject.NULL)
        if (count != null) row.put("count", count.coerceIn(0, 1_000_000_000))
        check(row.toString().toByteArray(Charsets.UTF_8).size <= 512)
        rows.addLast(row)
        while (rows.size > 50 || rows.sumOf { it.toString().toByteArray(Charsets.UTF_8).size } > 16 * 1024) rows.removeFirst()
    }
    fun page(after: Long, conditions: List<SetupHealth>): ByteArray {
        require(after in 0..1_000_000_000)
        val safe = conditions.filter { it.code in healthAllowlist }.distinctBy { it.code }.take(12)
        val active = safe.map { it.code }.toSet()
        for (item in safe) if (item.code !in healthCodes) append(item.code,
            item.component.takeIf { it in setOf("HUB", "STORAGE", "CLOUD_UPLOAD", "MAVERICK", "VAKAROS_ATLAS", "GARMIN_HRM") } ?: "HUB",
            item.level.takeIf { it in setOf("INFO", "WARN", "ERROR") } ?: "WARN", count = item.count)
        for (code in healthCodes - active) append("CONDITION_CLEARED", "HUB", "INFO")
        healthCodes = active
        val effective = if (after > sequence) 0 else after
        val items = JSONArray()
        val selected = rows.filter { it.getLong("sequence") > effective }
        val first = rows.firstOrNull()?.getLong("sequence") ?: (sequence + 1)
        val body = JSONObject().put("scope_id", scope).put("now_ms", now())
            .put("latest_sequence", sequence).put("first_sequence", first)
            .put("truncated", effective < first - 1)
            .put("health", JSONArray(safe.map { item -> JSONObject().put("code", item.code)
                .put("component", item.component.takeIf { it in setOf("HUB", "STORAGE", "CLOUD_UPLOAD", "MAVERICK", "VAKAROS_ATLAS", "GARMIN_HRM") } ?: "HUB")
                .put("level", item.level.takeIf { it in setOf("INFO", "WARN", "ERROR") } ?: "WARN")
                .put("count", item.count?.coerceIn(0, 1_000_000_000) ?: JSONObject.NULL) }))
            .put("items", items).put("next_after", JSONObject.NULL)
        fun encoded() = JSONObject().put("version", 1).put("diagnostics", body).toString().toByteArray(Charsets.UTF_8)
        for (row in selected) {
            items.put(row)
            body.put("next_after", row.getLong("sequence")) // Reserve cursor bytes while testing size.
            if (encoded().size > 4096) { items.remove(items.length() - 1); break }
        }
        body.put("next_after", if (items.length() < selected.size && items.length() > 0)
            items.getJSONObject(items.length() - 1).getLong("sequence") else JSONObject.NULL)
        return encoded().also { check(it.size <= 4096) }
    }
    private fun safeId(value: String?): String? = value?.takeIf {
        runCatching { UUID.fromString(it).toString() == it }.getOrDefault(false)
    }
}
