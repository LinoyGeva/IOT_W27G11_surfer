package org.aerovision.hub.maverick

import org.aerovision.hub.*

/** Physical Maverick Sport coordinates, in pixels. No bitmaps or uploaded fonts. */
object HudLayout {
    const val WIDTH = 640
    const val HEIGHT = 400
    const val MARGIN = 32f
}

sealed interface HudMark
data class HudStroke(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val thickness: Int = 3, val colorArgb: Int? = null) : HudMark
data class HudCaption(val value: String, val centerX: Float, val top: Float) : HudMark
data class HudSessionDot(val centerX: Float = 600f, val centerY: Float = 24f, val radius: Float = 5f) : HudMark
data class HudRing(val centerX: Float, val centerY: Float, val radius: Float, val colorArgb: Int) : HudMark
data class HudRect(val x: Float, val y: Float, val width: Float, val height: Float, val colorArgb: Int, val filled: Boolean) : HudMark

data class HudFrame(val marks: List<HudMark>, val description: String)

/** One scene shared by the PU preview and the SDK display adapter. */
object HudScene {
    private val availableColor = 0xffb8c4c7.toInt()
    private val unavailableColor = 0xff788487.toInt()
    private val unavailableCrossColor = 0xffff4444.toInt()

    fun frame(state: SessionUiState): HudFrame {
        val marks = mutableListOf<HudMark>()
        fun caption(value: String, x: Float, y: Float) { marks += HudCaption(value, x, y) }
        fun described(value: String) = HudFrame(marks,
            "${if (state.simulatorEnabled) "Mock data. " else ""}$value ${state.statusDescription()}")
        marks += statusMarks(state)
        if (state.endRequestedAtMillis != null) {
            caption("END SESSION?", 320f, 244f)
            caption("End", 320f, 304f)
            caption("Cancel", 320f, 350f)
            return described("End session? End. Cancel.")
        }
        if (!state.active) {
            // Routine session states use icons. Keep actionable errors and pending disk work visible.
            if (state.recordingError != null) caption("CHECK PI", 320f, 270f)
            else if (state.recordingBusy) caption("SAVING", 320f, 270f)
            return described(if (state.hasSession) "Session paused. Tap to resume; swipe to end."
                else "Ready. Tap to start a session.")
        }
        val metrics = state.metrics
        val heel = metrics.heelDisplay()
        val trim = metrics.trimDisplay()
        val speed = state.speedUnit.display(metrics.speedMetresPerSecond)
        when (state.page) {
            MetricsPage.HEART_RATE -> {
                // A simple vector heart, independent of font glyph coverage.
                val heart = listOf(76f to 83f, 65f to 72f, 53f to 72f, 45f to 82f,
                    45f to 94f, 76f to 120f, 107f to 94f, 107f to 82f,
                    99f to 72f, 87f to 72f, 76f to 83f)
                heart.zipWithNext().forEach { (a, b) -> marks += HudStroke(a.first, a.second + 76f, b.first, b.second + 76f) }
                caption("HR", 326f, 144f)
                marks += digits(metrics.heartRateText(), 140f, 184f, 360f, 164f, 3)
                caption("bpm", 320f, 362f)
            }
            MetricsPage.COURSE_SPEED -> {
                caption("COG", 148f, 188f)
                caption("SPEED", 492f, 188f)
                marks += digits(metrics.courseText(), 32f, 230f, 232f, 120f, 3)
                marks += digits(speed, 376f, 230f, 232f, 120f, 4)
                caption(state.speedUnit.label, 492f, 362f)
            }
            MetricsPage.SPEED_HEEL_TRIM -> {
                caption("SPEED", 320f, 108f)
                marks += digits(speed, 180f, 146f, 280f, 88f, 4)
                caption(state.speedUnit.label, 320f, 246f)
                caption("HEEL", 164f, 282f)
                caption("TRIM", 476f, 282f)
                heel.direction?.let { marks += directionArrow(it, 40f, 335f) }
                trim.direction?.let { marks += directionArrow(it, 352f, 335f) }
                marks += digits(heel.magnitude, 88f, 320f, 208f, 58f, 5)
                marks += digits(trim.magnitude, 400f, 320f, 208f, 58f, 5)
            }
            MetricsPage.COURSE_HEADING_OFFSET -> {
                caption("COG", 170f, 64f)
                caption("HDG", 470f, 64f)
                marks += digits(metrics.courseText(), 70f, 102f, 200f, 86f, 3)
                marks += digits(metrics.headingText(), 370f, 102f, 200f, 86f, 3)
                // Native vector en dash: the stock font does not need to cover Unicode punctuation.
                caption("COURSE", 205f, 207f)
                marks += HudStroke(258f, 219f, 274f, 219f, 2)
                caption("HEADING OFFSET", 386f, 207f)
                val offset = metrics.courseHeadingOffset()
                marks += digits(offset?.text() ?: "--", 122f, 252f, 316f, 108f, 5)
                marks += degreeSymbol(466f, 258f)
                offset?.side?.let { marks += courseOffsetArrow(it, 512f, 306f) }
            }
            MetricsPage.BLANK -> Unit
        }
        val description = when (state.page) {
            MetricsPage.HEART_RATE -> "HR ${metrics.heartRateText()} bpm"
            MetricsPage.COURSE_SPEED -> "COG ${metrics.courseText()} degrees. Speed $speed ${state.speedUnit.label}"
            MetricsPage.SPEED_HEEL_TRIM -> "Speed $speed ${state.speedUnit.label}. Heel ${heel.description()}. Trim ${trim.description()}"
            MetricsPage.COURSE_HEADING_OFFSET -> {
                val offset = metrics.courseHeadingOffset()
                "COG ${metrics.courseText()} degrees. HDG ${metrics.headingText()} degrees. Course–Heading Offset ${offset?.text() ?: "--"} degrees${offset?.side?.let { " ${it.name.lowercase()}" }.orEmpty()}."
            }
            MetricsPage.BLANK -> "Blank page. Session active."
        }
        return described(description)
    }

    private fun SessionUiState.statusDescription() =
        "${if (active && recordingId != null) "Recording. " else ""}${glassesBattery.description()} ${wifi.description}. ${sensorDescription()}"

    private fun SessionUiState.sensorDescription() =
        "HR band ${if (sensors.heartRate) "available" else "unavailable"}. Atlas ${if (sensors.atlas) "available" else "unavailable"}. ${page.requirement}."

    internal fun statusMarks(state: SessionUiState): List<HudMark> =
        sessionMarks(state) +
            batteryMarks(state.glassesBattery) + sensorMarks(state.sensors) + wifiMarks(state.wifi)

    /** One fixed position: no open session, active recording, or paused session. */
    internal fun sessionMarks(state: SessionUiState): List<HudMark> = when {
        state.active && state.recordingId != null -> listOf(HudSessionDot())
        !state.active && state.hasSession -> listOf(
            HudRect(594f, 17f, 4f, 14f, BatteryTone.ORANGE.argb, true),
            HudRect(602f, 17f, 4f, 14f, BatteryTone.ORANGE.argb, true),
        )
        else -> listOf(HudRing(600f, 24f, 7f, unavailableColor))
    }

    /** Uses the sensor palette; disconnected/unconfirmed internet share the same slash. */
    internal fun wifiMarks(wifi: WifiStatus): List<HudMark> {
        val marks = mutableListOf<HudMark>()
        val color = if (wifi == WifiStatus.CONNECTED) availableColor else unavailableColor
        listOf(
            listOf(377f to 19f, 384f to 14f, 392f to 12f, 400f to 14f, 407f to 19f),
            listOf(382f to 25f, 387f to 21f, 392f to 20f, 397f to 21f, 402f to 25f),
            listOf(387f to 31f, 392f to 28f, 397f to 31f),
        ).forEach { band -> band.zipWithNext().forEach { (a, b) ->
            marks += HudStroke(a.first, a.second, b.first, b.second, 2, color)
        } }
        marks += HudRect(390f, 34f, 4f, 3f, color, true)
        if (wifi == WifiStatus.DISCONNECTED)
            marks += HudStroke(378f, 38f, 406f, 10f, 3, unavailableCrossColor)
        return marks
    }

    /** Always show both source states; crossed-out icons mean no fresh usable source data. */
    internal fun sensorMarks(sensors: SensorAvailability): List<HudMark> {
        val marks = mutableListOf<HudMark>()
        fun lines(points: List<Pair<Float, Float>>, color: Int) {
            points.zipWithNext().forEach { (a, b) -> marks += HudStroke(a.first, a.second, b.first, b.second, 2, color) }
        }
        lines(listOf(442f to 18f, 437f to 13f, 432f to 13f, 428f to 18f,
            428f to 23f, 442f to 36f, 456f to 23f, 456f to 18f,
            452f to 13f, 447f to 13f, 442f to 18f), if (sensors.heartRate) availableColor else unavailableColor)
        val color = if (sensors.atlas) availableColor else unavailableColor
        // Central bus, solar panels, links and antenna: a compact satellite outline.
        lines(listOf(486f to 20f, 494f to 20f, 494f to 29f, 486f to 29f, 486f to 20f), color)
        lines(listOf(473f to 16f, 483f to 16f, 483f to 33f, 473f to 33f, 473f to 16f), color)
        lines(listOf(497f to 16f, 507f to 16f, 507f to 33f, 497f to 33f, 497f to 16f), color)
        lines(listOf(483f to 24f, 486f to 24f), color)
        lines(listOf(494f to 24f, 497f to 24f), color)
        lines(listOf(490f to 20f, 495f to 11f, 499f to 14f), color)
        fun cross(x: Float) {
            marks += HudStroke(x - 15, 10f, x + 15, 38f, 3, unavailableCrossColor)
            marks += HudStroke(x - 15, 38f, x + 15, 10f, 3, unavailableCrossColor)
        }
        if (!sensors.heartRate) cross(442f)
        if (!sensors.atlas) cross(490f)
        return marks
    }

    private fun degreeSymbol(x: Float, y: Float): List<HudMark> {
        val points = listOf(-3f to -5f, 3f to -5f, 5f to -3f, 5f to 3f,
            3f to 5f, -3f to 5f, -5f to 3f, -5f to -3f, -3f to -5f)
        return points.zipWithNext().map { (a, b) -> HudStroke(x + a.first, y + a.second, x + b.first, y + b.second, 2) }
    }

    internal fun courseOffsetArrow(side: CourseSide, x: Float, y: Float): List<HudMark> {
        val tip = if (side == CourseSide.RIGHT) x + 40 else x
        val tail = if (side == CourseSide.RIGHT) x else x + 40
        val wing = if (side == CourseSide.RIGHT) tip - 13 else tip + 13
        return listOf(HudStroke(tail, y, tip, y, 4), HudStroke(tip, y, wing, y - 11, 4),
            HudStroke(tip, y, wing, y + 11, 4))
    }

    private fun GlassesBattery.description() = if (percentage == null) "Glasses battery unavailable."
        else "Glasses battery $percentage percent${if (charging) ", charging" else if (chargeRequired) ", charge required" else ""}."

    /** Compact 32×14 body beside the session dot; no percentage text, flashing or popup. */
    internal fun batteryMarks(battery: GlassesBattery): List<HudMark> {
        val color = battery.tone.argb
        val marks = mutableListOf<HudMark>(
            HudRect(548f, 17f, 32f, 14f, color, false),
            HudRect(581f, 21f, 3f, 6f, color, true),
        )
        val percentage = battery.percentage
        if (percentage == null) marks += HudStroke(559f, 24f, 569f, 24f, 2, color)
        else if (percentage > 0) marks += HudRect(551f, 20f, 26f * percentage / 100f, 8f, color, true)
        if (battery.chargeRequired) {
            // Small plug silhouette, distinct from a "currently charging" lightning bolt.
            marks += listOf(
                HudStroke(532f, 18f, 532f, 23f, 2, color),
                HudStroke(537f, 18f, 537f, 23f, 2, color),
                HudStroke(530f, 23f, 539f, 23f, 2, color),
                HudStroke(530f, 23f, 532f, 28f, 2, color),
                HudStroke(539f, 23f, 537f, 28f, 2, color),
                HudStroke(532f, 28f, 537f, 28f, 2, color),
                HudStroke(534.5f, 28f, 534.5f, 32f, 2, color),
            )
        }
        return marks
    }

    private fun AttitudeDisplay.description() = "$magnitude degrees${direction?.let { " ${it.name.lowercase()}" }.orEmpty()}"

    /** Three native strokes, avoiding unsupported font arrow glyphs. */
    internal fun directionArrow(direction: AttitudeDirection, x: Float, y: Float, size: Float = 28f): List<HudMark> {
        val (tail, tip) = when (direction) {
            AttitudeDirection.LEFT -> (x + size to y) to (x to y + size)
            AttitudeDirection.RIGHT -> (x to y) to (x + size to y + size)
            AttitudeDirection.UP -> (x + size / 2 to y + size) to (x + size / 2 to y)
            AttitudeDirection.DOWN -> (x + size / 2 to y) to (x + size / 2 to y + size)
        }
        val dx = tip.first - tail.first
        val dy = tip.second - tail.second
        val length = kotlin.math.sqrt(dx * dx + dy * dy)
        val ux = dx / length
        val uy = dy / length
        val backX = tip.first - ux * size * 0.42f
        val backY = tip.second - uy * size * 0.42f
        val wing = size * 0.25f
        return listOf(
            HudStroke(tail.first, tail.second, tip.first, tip.second, 4),
            HudStroke(tip.first, tip.second, backX - uy * wing, backY + ux * wing, 4),
            HudStroke(tip.first, tip.second, backX + uy * wing, backY - ux * wing, 4),
        )
    }

    // Fixed-width numeric cells reserve space for the widest formatted values. Seven-segment
    // strokes keep numbers large without scaling stock text beyond its native capabilities.
    internal fun digits(value: String, x: Float, y: Float, width: Float, height: Float, slots: Int): List<HudMark> {
        require(value.length <= slots)
        val decimalColumn = if (slots >= 4) slots - 2 else -1
        val cell = width / (slots - if (decimalColumn >= 0) 0.65f else 0f)
        if (value == "--" && slots > 2) return digits(value, x + width / 2 - cell, y, cell * 2, height, 2)
        val glyphWidth = minOf(cell * 0.70f, height * 0.58f)
        val thickness = maxOf(5, kotlin.math.round(height * 0.09f).toInt())
        val result = mutableListOf<HudMark>()
        val padded = value.padStart(slots)
        val segments = mapOf('0' to "abcdef", '1' to "bc", '2' to "abged", '3' to "abgcd",
            '4' to "fgbc", '5' to "afgcd", '6' to "afgecd", '7' to "abc", '8' to "abcdefg", '9' to "abfgcd", '-' to "g")
        padded.forEachIndexed { index, character ->
            val columnX = x + cell * (index - if (decimalColumn >= 0 && index > decimalColumn) 0.65f else 0f)
            val left = columnX + (cell - glyphWidth) / 2
            val right = left + glyphWidth
            val middle = y + height / 2
            val bottom = y + height
            if (character == '.') {
                val dotX = columnX + cell * 0.175f
                result += HudStroke(dotX, bottom - 1, dotX + 2, bottom - 1, thickness + 1)
            } else {
                segments[character].orEmpty().forEach { segment ->
                    val line = when (segment) {
                        'a' -> HudStroke(left, y, right, y, thickness)
                        'b' -> HudStroke(right, y, right, middle, thickness)
                        'c' -> HudStroke(right, middle, right, bottom, thickness)
                        'd' -> HudStroke(left, bottom, right, bottom, thickness)
                        'e' -> HudStroke(left, middle, left, bottom, thickness)
                        'f' -> HudStroke(left, y, left, middle, thickness)
                        else -> HudStroke(left, middle, right, middle, thickness)
                    }
                    result += line
                }
            }
        }
        return result
    }
}
