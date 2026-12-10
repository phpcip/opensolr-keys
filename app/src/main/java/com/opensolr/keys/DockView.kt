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

/**
 * The dock under the keys: one band of discreet silver glass across the whole width, light falling on it from above and a
 * rim that catches it. The emoji button sits at its far left, the hide button at its far right. Held, the emoji button
 * raises a settings cog above itself: the finger slides onto it and lifts to open the keyboard's settings. A touched
 * button flips to ink, as in the Opensolr apps, and holds that a moment after the finger lifts.
 */
class DockView(
    ctx: Context,
    private val onEmoji: () -> Unit,
    private val onSettings: () -> Unit,
    private val onHide: () -> Unit,
    private val onDown: () -> Unit,
    /** How long the emoji button is held before the settings cog rises: the keys' own long press. */
    private val longPressMs: () -> Long,
    /** A touch on the band away from the buttons, handed to the keys. */
    private val forward: (View, MotionEvent) -> Boolean
) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val glass = Glass.silver(d)
    /** Each button's own glass on the band: a shade lighter, with its own rim, so it reads as a button. */
    private val buttonGlass = Glass(d, BUTTON_FILL, BUTTON_FILL, BUTTON_RIM)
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
        showCog()
    }

    // the settings cog raised above the held emoji button: its own small window, so it can stand over the keys
    private val cogView = CogView(ctx)
    private val cogWindow = android.widget.PopupWindow(ctx).apply {
        isClippingEnabled = false; isTouchable = false; isFocusable = false
        inputMethodMode = android.widget.PopupWindow.INPUT_METHOD_NOT_NEEDED; animationStyle = 0
        setBackgroundDrawable(null)
        contentView = cogView
    }
    /** Where the cog stands, in this view's coordinates. */
    private val cogBox = RectF()
    private val loc = IntArray(2)
    private var fingerX = 0f
    private var fingerY = 0f

    private fun showCog() {
        layoutBand(); cellOf(EMOJI, cell)
        val w = COG_W * d; val h = COG_H * d
        val left = (cell.centerX() - w / 2).coerceAtLeast(MARGIN * d)
        cogBox.set(left, band.top - COG_GAP * d - h, left + w, band.top - COG_GAP * d)
        // a finger already on it when it rises lights it at once
        cogView.lit = onCog(fingerX, fingerY)
        getLocationInWindow(loc)
        cogWindow.width = w.toInt(); cogWindow.height = h.toInt()
        cogWindow.showAtLocation(this, android.view.Gravity.NO_GRAVITY, (loc[0] + cogBox.left).toInt(), (loc[1] + cogBox.top).toInt())
        onDown()
    }

    private fun hideCog() { if (cogWindow.isShowing) cogWindow.dismiss() }

    /** The finger is on the raised cog (with some room around it, as a finger is wider than its point). */
    private fun onCog(x: Float, y: Float) =
        x >= cogBox.left - 10 * d && x < cogBox.right + 10 * d && y >= cogBox.top - 16 * d && y < cogBox.bottom + 6 * d

    override fun onDetachedFromWindow() { hideCog(); super.onDetachedFromWindow() }

    /** The raised cog: silver glass like the dock, ink when the finger is on it. */
    private inner class CogView(ctx: Context) : View(ctx) {
        var lit = false
            set(v) { if (v != field) { field = v; invalidate() } }
        private val box = RectF()
        private val cog = ctx.getDrawable(R.drawable.ic_cog)!!.mutate()
        override fun onDraw(c: Canvas) {
            box.set(0f, 0f, width.toFloat(), height.toFloat())
            if (lit) c.drawRoundRect(box, CELL_RADIUS * d, CELL_RADIUS * d, press)
            else glass.round(c, box, CELL_RADIUS * d, false)
            val s = (ICON * d * 1.1f).toInt(); val cx = width / 2; val cy = height / 2
            cog.setTint(if (lit) Color.WHITE else INK)
            cog.setBounds(cx - s / 2, cy - s / 2, cx + s / 2, cy + s / 2)
            cog.draw(c)
        }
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
            else buttonGlass.round(c, cell, CELL_RADIUS * d, false)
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
        fingerX = e.x; fingerY = e.y
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            val which = at(e.x, e.y)
            handed = which == 0
            if (!handed) {
                removeCallbacks(release); removeCallbacks(longPress)
                held = which; longDone = false
                heldUntil = SystemClock.uptimeMillis() + HOLD_MS
                onDown(); invalidate()
                if (which == EMOJI) postDelayed(longPress, longPressMs())
            }
        }
        if (handed) return forward(this, e)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (cogWindow.isShowing) cogView.lit = onCog(e.x, e.y)
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                val which = held
                val toSettings = cogWindow.isShowing && onCog(e.x, e.y)
                hideCog()
                // a quick tap still shows the whole flash
                postDelayed(release, (heldUntil - SystemClock.uptimeMillis()).coerceAtLeast(0))
                when {
                    toSettings -> onSettings()
                    !longDone && which != 0 && at(e.x, e.y) == which -> if (which == EMOJI) onEmoji() else onHide()
                }
            }
            MotionEvent.ACTION_CANCEL -> { removeCallbacks(longPress); hideCog(); held = 0; invalidate() }
        }
        return true
    }

    companion object {
        /** The band's height in dp. */
        const val HEIGHT = 36f
        private const val EMOJI = 1
        private const val HIDE = 2
        /** Each button's width, and its distance from its side of the screen, in dp. */
        private const val BUTTON = 56f
        private const val MARGIN = 4f
        private const val ICON = 22f
        private const val CELL_RADIUS = 10f
        private const val HOLD_MS = 260L
        /** The raised settings cog: its size, and its distance above the dock (well clear of the finger that holds emoji), in dp. */
        private const val COG_W = 52f
        private const val COG_H = 48f
        private const val COG_GAP = 64f
        /** The icons' ink, and the touched button's fill, as in the Opensolr apps. */
        private val INK = Color.parseColor("#111111")
        private val BUTTON_FILL = Color.parseColor("#F9FAFC")
        private val BUTTON_RIM = Color.parseColor("#B3B9C2")
    }
}
