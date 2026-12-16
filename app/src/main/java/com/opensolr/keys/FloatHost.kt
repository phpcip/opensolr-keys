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
 * The keys float over the app (a phone in landscape, a large screen when asked to): this fills the keyboard's window, see-through, and holds the keyboard
 * [panel] where the finger last left it (kept in [place] as shares of the room it can move in), at the size it was
 * last given: from its smallest ([least] px wide for a window that wide) up to what the screen holds.
 */
class FloatHost(ctx: Context, private val panel: View, private val place: Prefs.Float, private val least: (Int) -> kotlin.Float) : FrameLayout(ctx) {
    private val d = resources.displayMetrics.density
    private val margin = 6 * d
    /** Where the keyboard is, as shares of the room it can move in: the finger changes them, every layout puts it there. */
    private var fx = place.x / 1000f
    private var fy = place.y / 1000f
    /** The panel's width against its smallest; the keys grow with it (set by the keyboard). */
    var scale = 1f
    /** Width the panel has on top of its share, in px: the room at its sides for the resize line. */
    var extraWidth = 0f
    /** The panel's corner radius: the resize line in its bottom left corner runs along it. */
    var radius = 0f
        set(v) { field = v; mark = null; invalidate() }
    /** The resize line's colour (the grip's), and its colour while pulled. */
    var markColor = 0
    var markPressed = 0
    /** The bottom left corner pulled by ([dx], [dy]); let go; first touched. */
    var onResize: ((Int, Float, Float) -> Unit)? = null
    var onResized: () -> Unit = {}
    var onGrab: () -> Unit = {}

    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    /** The line, drawn as for the top left corner and mirrored to the bottom left one. */
    private var mark: android.graphics.Path? = null
    /** Whether the corner is being pulled. */
    private var pulled = false
    private var lastX = 0f
    private var lastY = 0f

    /** While a corner is dragged, the opposite one stays put: which one ([Corner]), and its place (NaN when none is). */
    private var holdCorner = Corner.TOP_RIGHT
    private var holdX = Float.NaN
    private var holdY = Float.NaN
    /** The size the panel is shown at while a corner is dragged, its own drawing scaled to it; 0 when it is shown as it is. */
    private var shownW = 0
    private var shownH = 0
    private var shownScale = 1f
    private val panelW: Int get() = if (shownW > 0) shownW else panel.width
    /** The panel's height as it is seen. */
    val panelH: Int get() = if (shownH > 0) shownH else panel.height

    init {
        panel.pivotX = 0f; panel.pivotY = 0f
        addView(panel, LayoutParams(0, LayoutParams.WRAP_CONTENT))
    }

    private fun widthAt(scale: Float, w: Int): Int = (least(w) * scale + extraWidth).coerceAtMost(w - 2 * margin).roundToInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        // the window is the whole screen, the app shows around the keys
        val pw = widthAt(scale, w)
        if (panel.layoutParams.width != pw) panel.layoutParams = (panel.layoutParams as LayoutParams).apply { width = pw }
        measureChild(panel, MeasureSpec.makeMeasureSpec(pw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST))
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
        if (shownW > 0) showScaled() else place(fx, fy)
    }

    /** Resizing: the panel drawn at its new size, the held corner where it was, the shares worked out again from it. */
    private fun showScaled() {
        panel.scaleX = shownW / panel.width.toFloat()
        panel.scaleY = shownH / panel.height.toFloat()
        val right = holdCorner == Corner.TOP_RIGHT || holdCorner == Corner.BOTTOM_RIGHT
        val bottom = holdCorner == Corner.BOTTOM_LEFT || holdCorner == Corner.BOTTOM_RIGHT
        val x = (if (right) holdX - shownW else holdX).coerceIn(margin, margin + roomX())
        val y = (if (bottom) holdY - shownH else holdY).coerceIn(topEdge(), topEdge() + roomY())
        val rx = roomX(); val ry = roomY()
        fx = if (rx > 0f) (x - margin) / rx else 0.5f
        fy = if (ry > 0f) (y - topEdge()) / ry else 1f
        place(fx, fy)
    }

    /** The smallest panel's width: the size the drag of the corner is measured against. */
    fun smallestWidth(): Float = least(width)

    /** The largest scale the screen holds, for a panel now [scaleNow] times its smallest and [panelHeight] tall. */
    fun largestScale(scaleNow: Float): Float {
        val byWidth = (width - 2 * margin - extraWidth) / smallestWidth()
        val room = height - topEdge() - bottomEdge()
        // the panel grows less than in proportion (its bars keep their height): this bound is on the safe side
        val byHeight = if (panelH > 0) scaleNow * room / panelH else byWidth
        return minOf(byWidth, byHeight).coerceAtLeast(1f)
    }

    /**
     * The [dragged] corner is being pulled: the panel, [scaleNow] times its smallest and [height] tall, grows or shrinks from
     * the opposite one, which stays put. Nothing is laid out or made again: that is done once, when the finger lifts ([settle]).
     */
    fun holdCorner(dragged: Int, scaleNow: Float, height: Int) {
        if (panel.width == 0 || panel.height == 0) return
        if (holdX.isNaN()) {
            holdCorner = Corner.opposite(dragged)
            val right = holdCorner == Corner.TOP_RIGHT || holdCorner == Corner.BOTTOM_RIGHT
            val bottom = holdCorner == Corner.BOTTOM_LEFT || holdCorner == Corner.BOTTOM_RIGHT
            holdX = panel.translationX + if (right) panel.width.toFloat() else 0f
            holdY = panel.translationY + if (bottom) panel.height.toFloat() else 0f
        }
        shownW = widthAt(scaleNow, width); shownH = height; shownScale = scaleNow
        showScaled()
    }

    /** The finger let go of the corner: the panel gets the size it was shown at, in the same place. */
    fun settle() {
        if (shownW > 0) { scale = shownScale; shownW = 0; shownH = 0; panel.scaleX = 1f; panel.scaleY = 1f }
        keep()
    }

    /** The status bar above and the gesture bar below stay clear of the keys. */
    private fun topEdge(): Float = margin + Bars.top(rootWindowInsets)
    private fun bottomEdge(): Float = margin + Bars.reserved(rootWindowInsets)

    private fun roomX() = (width - panelW - 2 * margin).coerceAtLeast(0f)
    private fun roomY() = (height - panelH - topEdge() - bottomEdge()).coerceAtLeast(0f)

    private fun place(fx: Float, fy: Float) {
        panel.translationX = margin + roomX() * fx.coerceIn(0f, 1f)
        panel.translationY = topEdge() + roomY() * fy.coerceIn(0f, 1f)
        // the corner lines are drawn here, over the panel: they follow it
        invalidate()
    }

    /** The line as for the top left corner: down the side, round the corner concentric with the panel's own, along the top. */
    private fun markPath(): android.graphics.Path = mark ?: android.graphics.Path().also { p ->
        val i = MARK_INSET * d; val len = MARK_LEN * d
        val r = (radius - i).coerceIn(4 * d, len - i)
        p.moveTo(i, len); p.lineTo(i, i + r)
        p.arcTo(RectF(i, i, i + 2 * r, i + 2 * r), 180f, 90f, false)
        p.lineTo(len, i)
        mark = p
    }

    override fun dispatchDraw(c: Canvas) {
        super.dispatchDraw(c)
        if (onResize == null || panel.width == 0) return
        markPaint.color = if (pulled) markPressed else markColor
        markPaint.strokeWidth = MARK_WIDTH * d
        c.save()
        c.translate(panel.translationX, panel.translationY + panelH)
        c.scale(1f, -1f)
        c.drawPath(markPath(), markPaint)
        c.restore()
    }

    /** Whether ([x], [y]) is on the line: in the bottom left corner, outside the emoji button the line wraps. */
    private fun onCorner(x: Float, y: Float): Boolean {
        val lx = x - panel.translationX; val ly = y - panel.translationY
        val z = MARK_ZONE * d; val free = MARK_FREE * d
        if (lx < 0 || lx >= z || ly > panel.height || ly <= panel.height - z) return false
        return lx < free || ly > panel.height - free
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked != MotionEvent.ACTION_DOWN || onResize == null || !onCorner(e.x, e.y)) return false
        pulled = true; lastX = e.rawX; lastY = e.rawY
        onGrab(); invalidate()
        return true
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!pulled) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> { onResize?.invoke(Corner.BOTTOM_LEFT, e.rawX - lastX, e.rawY - lastY); lastX = e.rawX; lastY = e.rawY }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { pulled = false; invalidate(); onResized() }
        }
        return true
    }

    /**
     * The finger moved the grip by [dx], [dy]. The part of the screen that takes touches is sent with every frame drawn, so
     * it moves with the keyboard (a touch beside it goes to the app, never one on it); a layout follows at the end ([keep]).
     */
    fun moveBy(dx: Float, dy: Float) {
        val x = (panel.translationX + dx).coerceIn(margin, margin + roomX())
        val y = (panel.translationY + dy).coerceIn(topEdge(), topEdge() + roomY())
        val rx = roomX(); val ry = roomY()
        fx = if (rx > 0f) (x - margin) / rx else 0.5f
        fy = if (ry > 0f) (y - topEdge()) / ry else 1f
        place(fx, fy)
    }

    /** The finger let go: the place is kept for the next time. */
    fun keep() {
        holdX = Float.NaN; holdY = Float.NaN
        place.x = (fx * 1000).roundToInt()
        place.y = (fy * 1000).roundToInt()
        place.scale = (scale * 1000).roundToInt()
        requestLayout()
    }

    companion object {
        /** The smallest floating keyboard: on a phone a share of the screen's width, on a large screen a width in dp. */
        const val PHONE_SHARE = 0.55f
        const val LARGE_DP = 540f
        /** The corner line, in dp: its middle's distance from the panel's edges (between them and the emoji button, 14dp
         *  in, its corner round the same centre as the panel's), how far along each side it reaches, its stroke (the
         *  grip's thickness); the corner a touch pulls it in, and the strip outside the button within it. */
        private const val MARK_INSET = 9f
        private const val MARK_LEN = 32f
        private const val MARK_WIDTH = 4f
        private const val MARK_ZONE = 44f
        private const val MARK_FREE = 14f
    }
}

/** The four corners of the floating keyboard (the bottom left one resizes it). */
object Corner {
    const val TOP_LEFT = 0
    const val TOP_RIGHT = 1
    const val BOTTOM_LEFT = 2
    const val BOTTOM_RIGHT = 3
    fun opposite(c: Int) = 3 - c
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

    companion object {
        /** The grip's height in dp. */
        const val HEIGHT = 18f
    }
}
