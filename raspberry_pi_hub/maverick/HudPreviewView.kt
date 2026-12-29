package org.aerovision.hub.maverick

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import kotlin.math.min

/** Offline preview of the same vector scene. SDK PreviewView is used once glasses are ready. */
class HudPreviewView(context: Context) : View(context) {
    internal var contentColor: Int = configuredHudAppearance().colorArgb
        set(value) { field = value; invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.GREEN
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textSize = 24f
        textAlign = Paint.Align.CENTER
    }
    var frame: HudFrame = HudFrame(emptyList(), "Ready")
        set(value) { field = value; contentDescription = value.description; invalidate() }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val desired = (width * HudLayout.HEIGHT / HudLayout.WIDTH)
        setMeasuredDimension(width, resolveSize(desired, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        val scale = min(width / 640f, height / 400f)
        canvas.save()
        canvas.translate((width - 640 * scale) / 2, (height - 400 * scale) / 2)
        canvas.scale(scale, scale)
        frame.marks.forEach { mark ->
            paint.style = Paint.Style.FILL
            paint.color = when (mark) {
                is HudSessionDot -> Color.RED
                is HudRing -> mark.colorArgb
                is HudRect -> mark.colorArgb
                is HudStroke -> mark.colorArgb ?: contentColor
                else -> contentColor
            }
            when (mark) {
                is HudRect -> {
                    paint.style = if (mark.filled) Paint.Style.FILL else Paint.Style.STROKE
                    paint.strokeWidth = 2f
                    canvas.drawRect(mark.x, mark.y, mark.x + mark.width, mark.y + mark.height, paint)
                }
                is HudSessionDot -> canvas.drawCircle(mark.centerX, mark.centerY, mark.radius, paint)
                is HudRing -> {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 2f
                    canvas.drawCircle(mark.centerX, mark.centerY, mark.radius, paint)
                }
                is HudStroke -> {
                    paint.strokeWidth = mark.thickness.toFloat()
                    canvas.drawLine(mark.x1, mark.y1, mark.x2, mark.y2, paint)
                }
                is HudCaption -> canvas.drawText(mark.value, mark.centerX, mark.top - paint.fontMetrics.top, paint)
            }
        }
        canvas.restore()
    }
}
