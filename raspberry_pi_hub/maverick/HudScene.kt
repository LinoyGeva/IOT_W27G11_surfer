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
data class HudRect(val x: Float, val y: Float, val width: Float, val height: Float, val colorArgb: Int, val filled: Boolean) : HudMark

data class HudFrame(val marks: List<HudMark>, val description: String)

/** One scene shared by the PU preview and the SDK display adapter. */
object HudScene {
    fun frame(state: SessionUiState): HudFrame {
        val marks = mutableListOf<HudMark>()
        fun caption(value: String, x: Float, y: Float) { marks += HudCaption(value, x, y) }
        if (state.active) {
            marks += HudSessionDot()
            marks += batteryMarks(state.glassesBattery)
        }
        if (!state.active) {
            caption("READY", 320f, 270f)
            caption("Start Session", 320f, 334f)
            return HudFrame(marks, "Ready. Start session.")
        }
        if (state.endRequestedAtMillis != null) {
            caption("END SESSION?", 320f, 244f)
            caption("End", 320f, 304f)
            caption("Cancel", 320f, 350f)
            return HudFrame(marks, "End session? End. Cancel. ${state.glassesBattery.description()}")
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
            MetricsPage.BLANK -> Unit
        }
        val description = when (state.page) {
            MetricsPage.HEART_RATE -> "HR ${metrics.heartRateText()} bpm"
            MetricsPage.COURSE_SPEED -> "COG ${metrics.courseText()} degrees. Speed $speed ${state.speedUnit.label}"
            MetricsPage.SPEED_HEEL_TRIM -> "Speed $speed ${state.speedUnit.label}. Heel ${heel.description()}. Trim ${trim.description()}"
            MetricsPage.BLANK -> "Blank page. Session active."
        }
        return HudFrame(marks, "${if (state.simulatorEnabled) "Mock data. " else ""}$description ${state.glassesBattery.description()}")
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
