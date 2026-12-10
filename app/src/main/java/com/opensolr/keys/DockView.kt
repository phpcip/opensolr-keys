package com.opensolr.keys

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View

/**
 * The keyboard's own buttons in one discreet glass dock under the keys, as the toolbars of the Opensolr apps: a rounded
 * band with light falling on it from above, a rim that catches that light, fine lines between the buttons, no labels.
 * A touched button flips to ink, as in the apps, and holds that a moment after the finger lifts.
 */
class DockView(
    ctx: Context,
    private val buttons: List<Button>,
    private val onDown: () -> Unit,
    /** A touch beside the band, handed to the keys. */
    private val forward: (View, MotionEvent) -> Boolean
) : View(ctx) {
    enum class Icon { EMOJI, SETTINGS, OPENSOLR, HIDE }
    class Button(val icon: Icon, val action: () -> Unit)

    private val d = resources.displayMetrics.density
    private val glass = Glass.silver(d)
    private val band = RectF()
    private val cell = RectF()
    private val seam = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Glass.SILVER_RIM; strokeWidth = 1 * d }
    private val press = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = INK }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val arc = RectF()
    private val cog: Drawable = ctx.getDrawable(R.drawable.ic_cog)!!.mutate()
    private val logo: Drawable = ctx.getDrawable(R.drawable.opensolr_logo)!!

    /** The band's place in the view: [top] from the view's top, [side] from its sides. */
    var top = 4 * d
    var side = 12 * d

    private var held = -1
    private var heldUntil = 0L
    private var handed = false
    private val release = Runnable { held = -1; invalidate() }

    private fun layoutBand() { band.set(side, top, width - side, top + HEIGHT * d) }

    override fun onDraw(c: Canvas) {
        layoutBand()
        val r = band.height() / 2
        glass.round(c, band, r, false)
        val n = buttons.size
        val w = band.width() / n
        // fine lines between the buttons, kept off the band's top and bottom
        val inset = band.height() * SEAM_INSET
        for (i in 1 until n) { val x = band.left + i * w; c.drawLine(x, band.top + inset, x, band.bottom - inset, seam) }
        for ((i, b) in buttons.withIndex()) {
            val cx = band.left + w * i + w / 2; val cy = band.centerY()
            val on = i == held
            if (on) {
                cell.set(band.left + w * i + 3 * d, band.top + 3 * d, band.left + w * (i + 1) - 3 * d, band.bottom - 3 * d)
                c.drawRoundRect(cell, CELL_RADIUS * d, CELL_RADIUS * d, press)
            }
            icon(c, b.icon, cx, cy, if (on) Color.WHITE else INK)
        }
    }

    private fun icon(c: Canvas, icon: Icon, cx: Float, cy: Float, ink: Int) {
        val s = ICON * d
        when (icon) {
            Icon.SETTINGS -> { cog.setTint(ink); cog.setBounds((cx - s / 2).toInt(), (cy - s / 2).toInt(), (cx + s / 2).toInt(), (cy + s / 2).toInt()); cog.draw(c) }
            Icon.OPENSOLR -> { logo.setBounds((cx - s / 2).toInt(), (cy - s / 2).toInt(), (cx + s / 2).toInt(), (cy + s / 2).toInt()); logo.draw(c) }
            Icon.EMOJI -> {
                val rad = s * 0.45f
                stroke.color = ink; stroke.strokeWidth = 1.7f * d
                c.drawCircle(cx, cy, rad, stroke)
                arc.set(cx - rad * 0.6f, cy - rad * 0.45f, cx + rad * 0.6f, cy + rad * 0.6f)
                c.drawArc(arc, 20f, 140f, false, stroke)
                dot.color = ink
                c.drawCircle(cx - rad * 0.38f, cy - rad * 0.25f, rad * 0.13f, dot)
                c.drawCircle(cx + rad * 0.38f, cy - rad * 0.25f, rad * 0.13f, dot)
            }
            Icon.HIDE -> {
                val k = s * 0.32f
                stroke.color = ink; stroke.strokeWidth = 2f * d
                path.reset(); path.moveTo(cx - k, cy - k * 0.4f); path.lineTo(cx, cy + k * 0.5f); path.lineTo(cx + k, cy - k * 0.4f)
                c.drawPath(path, stroke)
            }
        }
    }

    private fun at(x: Float, y: Float): Int {
        layoutBand()
        if (y < band.top - 4 * d || x < band.left || x >= band.right) return -1
        return ((x - band.left) / (band.width() / buttons.size)).toInt().coerceIn(0, buttons.size - 1)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            val i = at(e.x, e.y)
            handed = i < 0
            if (!handed) { removeCallbacks(release); held = i; heldUntil = SystemClock.uptimeMillis() + HOLD_MS; onDown(); invalidate() }
        }
        if (handed) return forward(this, e)
        when (e.actionMasked) {
            MotionEvent.ACTION_UP -> {
                val i = held
                // a quick tap still shows the whole flash
                postDelayed(release, (heldUntil - SystemClock.uptimeMillis()).coerceAtLeast(0))
                if (i >= 0 && at(e.x, e.y) == i) buttons[i].action()
            }
            MotionEvent.ACTION_CANCEL -> { held = -1; invalidate() }
        }
        return true
    }

    companion object {
        /** The band's height in dp. */
        const val HEIGHT = 32f
        private const val ICON = 20f
        private const val CELL_RADIUS = 10f
        private const val SEAM_INSET = 0.24f
        private const val HOLD_MS = 260L
        /** The icons' ink, and the touched button's fill, as in the Opensolr apps. */
        private val INK = Color.parseColor("#111111")
    }
}
