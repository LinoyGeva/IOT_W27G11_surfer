package org.aerovision.hub.maverick

import UIKit.app.FullScreen
import UIKit.app.data.Align
import UIKit.app.data.EvsColor
import UIKit.app.data.TouchDirection
import UIKit.app.resources.Font
import UIKit.widgets.Line
import UIKit.widgets.Text
import UIKit.widgets.Ellipse
import org.aerovision.hub.SideInput

/** Only this adapter knows vendor widgets and touch values. All mutations run on the main thread. */
class SessionHudScreen(private val onSideInput: (SideInput) -> Unit) : FullScreen() {
    internal var latestFrame: HudFrame? = null
        private set

    override fun onCreate() { latestFrame?.let(::render) }

    fun submit(frame: HudFrame) {
        latestFrame = frame
        if (wasCreated()) render(frame)
    }

    private fun render(frame: HudFrame) {
        removeAll()
        frame.marks.forEach { mark ->
            when (mark) {
                is HudSessionDot -> add(Ellipse().apply {
                    setEllipseInfo(mark.centerX, mark.centerY, mark.radius)
                    setForegroundColor(EvsColor.Red)
                    setFillColor(EvsColor.Red)
                })
                is HudStroke -> add(Line(mark.x1, mark.y1, mark.x2, mark.y2).apply {
                    setForegroundColor(EvsColor.Green)
                    setPenThickness(mark.thickness)
                })
                is HudCaption -> add(Text().apply {
                    setResource(Font.StockFont.Small)
                    setText(mark.value)
                    setTextAlign(Align.center)
                    setXY(mark.centerX, mark.top)
                    setForegroundColor(EvsColor.Green)
                })
            }
        }
    }

    // Supported side touch-slider events, verified against the installed Sport SDK 2.6.2.
    public override fun onTouch(touchDirection: TouchDirection): Boolean {
        onSideInput(touchDirection.toSideInput())
        return true
    }
}

internal fun TouchDirection.toSideInput(): SideInput = when (this) {
    TouchDirection.tap -> SideInput.TAP
    TouchDirection.longTap -> SideInput.LONG_TAP
    TouchDirection.forward -> SideInput.FORWARD
    TouchDirection.backward -> SideInput.BACKWARD
    else -> SideInput.UNKNOWN
}
