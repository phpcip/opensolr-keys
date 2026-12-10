package com.opensolr.keys

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import kotlin.math.roundToInt

/**
 * In landscape the keys float over the app: this fills the keyboard's window, see-through, and holds the keyboard
 * [panel] where the finger last left it (kept in [prefs] as shares of the room it can move in), at the size it was
 * last given: from its smallest (a little over half the width) up to what the screen holds.
 */
class FloatHost(ctx: Context, private val panel: View, private val prefs: Prefs) : FrameLayout(ctx) {
    private val d = resources.displayMetrics.density
    private val margin = 6 * d
    /** Where the keyboard is, as shares of the room it can move in: the finger changes them, every layout puts it there. */
    private var fx = prefs.floatX / 1000f
    private var fy = prefs.floatY / 1000f
    /** The panel's width against its smallest; the keys grow with it (set by the keyboard). */
    var scale = 1f
    /** While the bottom left corner is dragged, the top right one stays put: its place, or NaN. */
    private var holdRight = Float.NaN
    private var holdTop = Float.NaN

    init {
        addView(panel, LayoutParams(0, LayoutParams.WRAP_CONTENT))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        // the keyboard takes a little over half the width; the window is the whole screen, the app shows around the keys
        val pw = (w * WIDTH_SHARE * scale).coerceAtMost(w - 2 * margin).roundToInt()
        if (panel.layoutParams.width != pw) panel.layoutParams = (panel.layoutParams as LayoutParams).apply { width = pw }
        measureChild(panel, MeasureSpec.makeMeasureSpec(pw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST))
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
        if (!holdRight.isNaN()) {
            // resizing: the top right corner where it was, the shares worked out again from it
            val x = (holdRight - panel.width).coerceIn(margin, margin + roomX())
            val y = holdTop.coerceIn(topEdge(), topEdge() + roomY())
            val rx = roomX(); val ry = roomY()
            fx = if (rx > 0f) (x - margin) / rx else 0.5f
            fy = if (ry > 0f) (y - topEdge()) / ry else 1f
        }
        place(fx, fy)
    }

    /** The smallest panel's width: the size the drag of the corner is measured against. */
    fun smallestWidth(): Float = width * WIDTH_SHARE

    /** The largest scale the screen holds, for a panel now [scaleNow] times its smallest and [panelHeight] tall. */
    fun largestScale(scaleNow: Float): Float {
        val byWidth = (width - 2 * margin) / smallestWidth()
        val room = height - topEdge() - bottomEdge()
        // the panel grows less than in proportion (its bars keep their height): this bound is on the safe side
        val byHeight = if (panel.height > 0) scaleNow * room / panel.height else byWidth
        return minOf(byWidth, byHeight).coerceAtLeast(1f)
    }

    /** The bottom left corner is being dragged: the panel grows or shrinks from its top right corner. */
    fun holdCorner() {
        if (holdRight.isNaN()) { holdRight = panel.translationX + panel.width; holdTop = panel.translationY }
        requestLayout()
    }

    /** The status bar above and the gesture bar below stay clear of the keys. */
    private fun topEdge(): Float = margin + (rootWindowInsets?.getInsets(android.view.WindowInsets.Type.statusBars())?.top ?: 0)
    private fun bottomEdge(): Float = margin + (rootWindowInsets?.getInsets(
        android.view.WindowInsets.Type.navigationBars() or android.view.WindowInsets.Type.mandatorySystemGestures())?.bottom ?: 0)

    private fun roomX() = (width - panel.width - 2 * margin).coerceAtLeast(0f)
    private fun roomY() = (height - panel.height - topEdge() - bottomEdge()).coerceAtLeast(0f)

    private fun place(fx: Float, fy: Float) {
        panel.translationX = margin + roomX() * fx.coerceIn(0f, 1f)
        panel.translationY = topEdge() + roomY() * fy.coerceIn(0f, 1f)
    }

    /**
     * The finger moved the grip by [dx], [dy]. A layout follows, so the part of the screen that takes touches moves with
     * the keyboard (a touch beside it goes to the app, never one on it).
     */
    fun moveBy(dx: Float, dy: Float) {
        val x = (panel.translationX + dx).coerceIn(margin, margin + roomX())
        val y = (panel.translationY + dy).coerceIn(topEdge(), topEdge() + roomY())
        val rx = roomX(); val ry = roomY()
        fx = if (rx > 0f) (x - margin) / rx else 0.5f
        fy = if (ry > 0f) (y - topEdge()) / ry else 1f
        place(fx, fy)
        requestLayout()
    }

    /** The finger let go: the place is kept for the next time. */
    fun keep() {
        holdRight = Float.NaN; holdTop = Float.NaN
        prefs.floatX = (fx * 1000).roundToInt()
        prefs.floatY = (fy * 1000).roundToInt()
        prefs.floatScale = (scale * 1000).roundToInt()
        requestLayout()
    }

    private companion object {
        const val WIDTH_SHARE = 0.55f
    }
}

/** The grip on top of the floating keyboard: a short bar to drag the keyboard by. */
class GripView(ctx: Context, pill: Int, private val onDrag: (Float, Float) -> Unit, private val onDrop: () -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = pill }
    private val r = RectF()
    private var lastX = 0f
    private var lastY = 0f

    override fun onDraw(c: Canvas) {
        val w = 40 * d; val h = 4 * d
        r.set(width / 2f - w / 2, height / 2f - h / 2, width / 2f + w / 2, height / 2f + h / 2)
        c.drawRoundRect(r, h / 2, h / 2, p)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { lastX = e.rawX; lastY = e.rawY }
            MotionEvent.ACTION_MOVE -> { onDrag(e.rawX - lastX, e.rawY - lastY); lastX = e.rawX; lastY = e.rawY }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> onDrop()
        }
        return true
    }
}
