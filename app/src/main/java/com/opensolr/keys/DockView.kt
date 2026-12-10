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
    private val onOpensolr: () -> Unit,
    private val onHide: () -> Unit,
    private val onDown: () -> Unit,
    /** How long the emoji button is held before the settings cog rises: the keys' own long press. */
    private val longPressMs: () -> Long,
    /** A touch on the band away from the buttons, handed to the keys. */
    private val forward: (View, MotionEvent) -> Boolean,
    /** The floating keyboard: a resize button in the bottom left corner, dragged by ([dx], [dy]), then let go. */
    private val onResize: ((Float, Float) -> Unit)? = null,
    private val onResized: () -> Unit = {}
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

    /** 0 none, 1 emoji, 2 hide, 3 resize. */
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
    /** Where the cog and, above it, the Opensolr logo stand, in this view's coordinates. */
    private val cogBox = RectF()
    private val logoBox = RectF()
    private val loc = IntArray(2)
    private var fingerX = 0f
    private var fingerY = 0f

    /** The glass tube that rises from the held emoji button up to the cog, in this view's coordinates. */
    private val tube = RectF()

    private fun showCog() {
        layoutBand(); cellOf(EMOJI, cell)
        val p = TUBE_PAD * d
        // the tube grows out of the emoji button, well above the finger: the settings cog, and over it the Opensolr logo
        val cogBottom = band.top - COG_GAP * d
        cogBox.set(cell.left, cogBottom - COG_H * d, cell.right, cogBottom)
        logoBox.set(cell.left, cogBox.top - BUTTON_GAP * d - COG_H * d, cell.right, cogBox.top - BUTTON_GAP * d)
        tube.set((cell.left - p).coerceAtLeast(0f), logoBox.top - p, cell.right + p, cell.bottom + p)
        // a finger already on one when it rises lights it at once
        cogView.lit = pick(fingerX, fingerY)
        getLocationInWindow(loc)
        cogWindow.width = tube.width().toInt(); cogWindow.height = tube.height().toInt()
        cogWindow.showAtLocation(this, android.view.Gravity.NO_GRAVITY, (loc[0] + tube.left).toInt(), (loc[1] + tube.top).toInt())
        onDown()
    }

    private fun hideCog() { if (cogWindow.isShowing) cogWindow.dismiss() }

    /**
     * Which raised button the finger is on: [COG], [LOGO] or 0, with some room around them (a finger is wider than its
     * point); between the two, the nearer one.
     */
    private fun pick(x: Float, y: Float): Int {
        if (x < cogBox.left - 10 * d || x >= cogBox.right + 10 * d) return 0
        val split = (logoBox.bottom + cogBox.top) / 2
        return when {
            y >= split && y < cogBox.bottom + 6 * d -> COG
            y < split && y >= logoBox.top - 16 * d -> LOGO
            else -> 0
        }
    }

    override fun onDetachedFromWindow() { hideCog(); super.onDetachedFromWindow() }

    /**
     * The tube: silver glass like the dock, the held emoji button at its foot, the settings cog above, the Opensolr logo
     * at the top (glass buttons like the dock's own, ink when the finger is on one).
     */
    private inner class CogView(ctx: Context) : View(ctx) {
        /** The button the finger is on: [COG], [LOGO] or 0. */
        var lit = 0
            set(v) { if (v != field) { field = v; invalidate() } }
        private val box = RectF()
        private val btn = RectF()
        private val cog = ctx.getDrawable(R.drawable.ic_cog)!!.mutate()
        private val logo = ctx.getDrawable(R.drawable.opensolr_logo)!!
        override fun onDraw(c: Canvas) {
            box.set(0f, 0f, width.toFloat(), height.toFloat())
            glass.round(c, box, (CELL_RADIUS + TUBE_PAD) * d, false)
            val s = (ICON * d * 1.1f).toInt()
            // the Opensolr logo at the top
            btn.set(logoBox.left - tube.left, logoBox.top - tube.top, logoBox.right - tube.left, logoBox.bottom - tube.top)
            if (lit == LOGO) c.drawRoundRect(btn, CELL_RADIUS * d, CELL_RADIUS * d, press) else buttonGlass.round(c, btn, CELL_RADIUS * d, false)
            var cx = btn.centerX().toInt(); var cy = btn.centerY().toInt()
            logo.setBounds(cx - s / 2, cy - s / 2, cx + s / 2, cy + s / 2)
            logo.draw(c)
            // the settings cog under it
            btn.set(cogBox.left - tube.left, cogBox.top - tube.top, cogBox.right - tube.left, cogBox.bottom - tube.top)
            if (lit == COG) c.drawRoundRect(btn, CELL_RADIUS * d, CELL_RADIUS * d, press) else buttonGlass.round(c, btn, CELL_RADIUS * d, false)
            cx = btn.centerX().toInt(); cy = btn.centerY().toInt()
            cog.setTint(if (lit == COG) Color.WHITE else INK)
            cog.setBounds(cx - s / 2, cy - s / 2, cx + s / 2, cy + s / 2)
            cog.draw(c)
            // the held emoji button at the foot, where the finger is
            btn.set(cell.left - tube.left, cell.top - tube.top, cell.right - tube.left, cell.bottom - tube.top)
            c.drawRoundRect(btn, CELL_RADIUS * d, CELL_RADIUS * d, press)
            smiley(c, btn.centerX(), btn.centerY(), Color.WHITE)
        }
    }

    private fun layoutBand() { band.set(0f, top, width.toFloat(), top + HEIGHT * d) }

    /** The button [which] at its place on the band: resize (floating only) at the far left, emoji next, hide at the far right. */
    private fun cellOf(which: Int, out: RectF) {
        val w = BUTTON * d; val m = MARGIN * d
        val rw = if (onResize != null) RESIZE_W * d + m else 0f
        when (which) {
            RESIZE -> out.set(m, band.top + 2 * d, m + RESIZE_W * d, band.bottom - 2 * d)
            EMOJI -> out.set(m + rw, band.top + 2 * d, m + rw + w, band.bottom - 2 * d)
            else -> out.set(band.right - m - w, band.top + 2 * d, band.right - m, band.bottom - 2 * d)
        }
    }

    private val buttons: IntArray get() = if (onResize != null) intArrayOf(RESIZE, EMOJI, HIDE) else intArrayOf(EMOJI, HIDE)

    /** The resize mark: a double arrow from the bottom left corner to the top right one. */
    private fun resizeMark(c: Canvas, cx: Float, cy: Float, ink: Int) {
        val k = ICON * d * 0.36f
        stroke.color = ink; stroke.strokeWidth = 2f * d
        c.drawLine(cx - k, cy + k, cx + k, cy - k, stroke)
        val a = k * 0.62f
        path.reset(); path.moveTo(cx - k, cy + k - a); path.lineTo(cx - k, cy + k); path.lineTo(cx - k + a, cy + k)
        path.moveTo(cx + k - a, cy - k); path.lineTo(cx + k, cy - k); path.lineTo(cx + k, cy - k + a)
        c.drawPath(path, stroke)
    }

    override fun onDraw(c: Canvas) {
        layoutBand()
        glass.round(c, band, 0f, false)
        for (which in buttons) {
            cellOf(which, cell)
            val on = held == which
            if (on) c.drawRoundRect(cell, CELL_RADIUS * d, CELL_RADIUS * d, press)
            else buttonGlass.round(c, cell, CELL_RADIUS * d, false)
            val ink = if (on) Color.WHITE else INK
            when (which) {
                EMOJI -> smiley(c, cell.centerX(), cell.centerY(), ink)
                HIDE -> chevron(c, cell.centerX(), cell.centerY(), ink)
                else -> resizeMark(c, cell.centerX(), cell.centerY(), ink)
            }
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
        for (which in buttons) {
            cellOf(which, cell)
            val pad = if (which == RESIZE) 2 * d else 6 * d
            if (x >= cell.left - pad && x < cell.right + pad) return which
        }
        return 0
    }

    private var lastRawX = 0f
    private var lastRawY = 0f

    override fun onTouchEvent(e: MotionEvent): Boolean {
        fingerX = e.x; fingerY = e.y
        // the resize button: the finger's moves go to the keyboard's size, nothing else
        if (e.actionMasked == MotionEvent.ACTION_DOWN && onResize != null && at(e.x, e.y) == RESIZE) {
            held = RESIZE; handed = false; lastRawX = e.rawX; lastRawY = e.rawY; onDown(); invalidate()
        }
        if (held == RESIZE && !handed) {
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> { onResize?.invoke(e.rawX - lastRawX, e.rawY - lastRawY); lastRawX = e.rawX; lastRawY = e.rawY }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { held = 0; invalidate(); onResized() }
            }
            return true
        }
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
            MotionEvent.ACTION_MOVE -> if (cogWindow.isShowing) cogView.lit = pick(e.x, e.y)
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                val which = held
                val raised = if (cogWindow.isShowing) pick(e.x, e.y) else 0
                hideCog()
                // a quick tap still shows the whole flash
                postDelayed(release, (heldUntil - SystemClock.uptimeMillis()).coerceAtLeast(0))
                when {
                    raised == COG -> onSettings()
                    raised == LOGO -> onOpensolr()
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
        private const val RESIZE = 3
        /** The floating keyboard's resize button, in the bottom left corner, in dp. */
        private const val RESIZE_W = 40f
        /** Each button's width, and its distance from its side of the screen, in dp. */
        private const val BUTTON = 56f
        private const val MARGIN = 4f
        private const val ICON = 22f
        private const val CELL_RADIUS = 10f
        private const val HOLD_MS = 260L
        /** The raised settings cog: its height, and its distance above the dock (well clear of the finger that holds emoji), in dp. */
        private const val COG_H = 48f
        /** Between the cog and the logo in the tube, in dp. */
        private const val BUTTON_GAP = 6f
        private const val COG = 1
        private const val LOGO = 2
        private const val COG_GAP = 64f
        /** The tube's glass around the two buttons, in dp. */
        private const val TUBE_PAD = 4f
        /** The icons' ink, and the touched button's fill, as in the Opensolr apps. */
        private val INK = Color.parseColor("#111111")
        private val BUTTON_FILL = Color.parseColor("#F9FAFC")
        private val BUTTON_RIM = Color.parseColor("#B3B9C2")
    }
}
