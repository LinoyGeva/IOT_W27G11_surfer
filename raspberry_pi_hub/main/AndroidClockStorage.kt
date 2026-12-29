package org.aerovision.hub

import android.content.Context
import java.time.Instant

/** One private calibration; source and boot identity are validated before reuse. */
class AndroidClockStorage(context: Context, name: String = "controller-clock") : ClockStorage {
    private val preferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    override fun load(): ClockAnchor? = runCatching {
        ClockAnchor(preferences.getString("source", null) ?: return@runCatching null,
            preferences.getInt("boot", -1), Instant.parse(preferences.getString("utc", null)),
            preferences.getLong("elapsed_ns", -1), preferences.getLong("uncertainty_ms", -1))
    }.getOrNull()

    override fun save(anchor: ClockAnchor) {
        check(preferences.edit().putString("source", anchor.source).putInt("boot", anchor.bootCount)
            .putString("utc", anchor.utc.toString()).putLong("elapsed_ns", anchor.elapsedNanos)
            .putLong("uncertainty_ms", anchor.uncertaintyMillis).commit()) { "Clock cache unavailable" }
    }
}
