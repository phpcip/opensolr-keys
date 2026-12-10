package com.opensolr.keys

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration

/**
 * The dock under the keys: one band of discreet silver glass across the whole width, light falling on it from above and a
 * rim that catches it. The emoji button sits at its far left (held, it opens the keyboard's settings), the hide button at
 * its far right. A touched button flips to ink, as in the Opensolr apps, and holds that a moment after the finger lifts.
 */
class DockView(
    ctx: Context,
    private val onEmoji: () -> Unit,
    private val onSettings: () -> Unit,
    private val onHide: () -> Unit,
    private val onDown: () -> Unit,
    /** A touch on the band away from the buttons, handed to the keys. */
    private val forward: (View, MotionEvent) -> Boolean
) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val glass = Glass.silver(d)
    private val band = RectF()
    private val cell = RectF()
    private val press = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = INK }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val arc = RectF()

    /** The band's distance from the view's top. */
    var top = 4 * d

    /** 0 none, 1 emoji, 2 hide. */
    private var held = 0
    private var heldUntil = 0L
    private var handed = false
    private var longDone = false
    private val release = Runnable { held = 0; invalidate() }
    private val longPress = Runnable {
        if (held != EMOJI) return@Runnable
        longDone = true
        held = 0; invalidate()
        onSettings()
    }

    private fun layoutBand() { band.set(0f, top, width.toFloat(), top + HEIGHT * d) }

    /** The button [which] (emoji or hide) at its end of the band. */
    private fun cellOf(which: Int, out: RectF) {
        val w = BUTTON * d; val m = MARGIN * d
        if (which == EMOJI) out.set(m, band.top + 2 * d, m + w, band.bottom - 2 * d)
        else out.set(band.right - m - w, band.top + 2 * d, band.right - m, band.bottom - 2 * d)
    }

    override fun onDraw(c: Canvas) {
        layoutBand()
        glass.round(c, band, 0f, false)
        for (which in intArrayOf(EMOJI, HIDE)) {
            cellOf(which, cell)
            val on = held == which
            if (on) c.drawRoundRect(cell, CELL_RADIUS * d, CELL_RADIUS * d, press)
            val ink = if (on) Color.WHITE else INK
            if (which == EMOJI) smiley(c, cell.centerX(), cell.centerY(), ink) else chevron(c, cell.centerX(), cell.centerY(), ink)
        }
    }

    private fun smiley(c: Canvas, cx: Float, cy: Float, ink: Int) {
        val rad = ICON * d * 0.45f
        stroke.color = ink; stroke.strokeWidth = 1.7f * d
        c.drawCircle(cx, cy, rad, stroke)
        arc.set(cx - rad * 0.6f, cy - rad * 0.45f, cx + rad * 0.6f, cy + rad * 0.6f)
        c.drawArc(arc, 20f, 140f, false, stroke)
        dot.color = ink
        c.drawCircle(cx - rad * 0.38f, cy - rad * 0.25f, rad * 0.13f, dot)
        c.drawCircle(cx + rad * 0.38f, cy - rad * 0.25f, rad * 0.13f, dot)
    }

    private fun chevron(c: Canvas, cx: Float, cy: Float, ink: Int) {
        val k = ICON * d * 0.32f
        stroke.color = ink; stroke.strokeWidth = 2f * d
        path.reset(); path.moveTo(cx - k, cy - k * 0.4f); path.lineTo(cx, cy + k * 0.5f); path.lineTo(cx + k, cy - k * 0.4f)
        c.drawPath(path, stroke)
    }

    /** The button under the finger, with a little room around it; 0 for the rest of the band. */
    private fun at(x: Float, y: Float): Int {
        layoutBand()
        if (y < band.top - 4 * d) return 0
        for (which in intArrayOf(EMOJI, HIDE)) {
            cellOf(which, cell)
            if (x >= cell.left - 6 * d && x < cell.right + 6 * d) return which
        }
        return 0
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            val which = at(e.x, e.y)
            handed = which == 0
            if (!handed) {
                removeCallbacks(release); removeCallbacks(longPress)
                held = which; longDone = false
                heldUntil = SystemClock.uptimeMillis() + HOLD_MS
                onDown(); invalidate()
                if (which == EMOJI) postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
            }
        }
        if (handed) return forward(this, e)
        when (e.actionMasked) {
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                val which = held
                // a quick tap still shows the whole flash
                postDelayed(release, (heldUntil - SystemClock.uptimeMillis()).coerceAtLeast(0))
                if (!longDone && which != 0 && at(e.x, e.y) == which) { if (which == EMOJI) onEmoji() else onHide() }
            }
            MotionEvent.ACTION_CANCEL -> { removeCallbacks(longPress); held = 0; invalidate() }
        }
        return true
    }

    companion object {
        /** The band's height in dp. */
        const val HEIGHT = 32f
        private const val EMOJI = 1
        private const val HIDE = 2
        /** Each button's width, and its distance from its side of the screen, in dp. */
        private const val BUTTON = 44f
        private const val MARGIN = 4f
        private const val ICON = 20f
        private const val CELL_RADIUS = 10f
        private const val HOLD_MS = 260L
        /** The icons' ink, and the touched button's fill, as in the Opensolr apps. */
        private val INK = Color.parseColor("#111111")
    }
}
