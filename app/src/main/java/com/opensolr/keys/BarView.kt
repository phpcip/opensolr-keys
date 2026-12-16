package com.opensolr.keys

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The suggestion bar, drawn by itself: no child views to measure or lay out, so new words cost one redraw of the bar and
 * nothing else. A tap runs the chip's action through [run]; a drag scrolls a row longer than the bar; a touch on the
 * empty bar goes to the keys through [forward].
 */
class BarView(ctx: Context, private val keyColor: Int, private val pressColor: Int, private val ink: Int, private val glass: Glass) : View(ctx) {
    enum class Kind { WORD, EMOJI, FIX, CLIP, SEARCH, CLOSE, ADD, ADDED, PAGE }

    /** One chip: [tap] for the chip, [close] for its × part (the correction and the clipboard have one). */
    class Item(val kind: Kind, val label: String, val tap: () -> Unit, val close: (() -> Unit)? = null)

    /** How a chip's action is run: the keyboard hands it to its text thread. */
    var run: (() -> Unit) -> Unit = { it() }
    /** The sound of a tap. */
    var tapSound: () -> Unit = {}
    /** A touch on the bar's empty space, handed to the keys. */
    var forward: (MotionEvent) -> Unit = {}
    /** The autofill suggestions are over the bar: only its band is drawn, and it takes no touches. */
    var quiet = false
        set(v) { if (field != v) { field = v; invalidate() } }

    private val d = resources.displayMetrics.density
    private val chipH = 26 * d
    private val pad = 12 * d
    private val gap = 6 * d
    private val radius = 5 * d

    private fun paint(sp: Float, bold: Boolean = false, color: Int = ink) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
        typeface = if (bold) Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) else Typeface.SANS_SERIF
        this.color = color
    }
    private val wordPaint = paint(17f)
    private val emojiPaint = paint(22f)
    private val closePaint = paint(20f)
    private val clipPaint = paint(15f)
    private val fixPaint = paint(17f, true, Color.WHITE)
    private val fixClosePaint = paint(20f, true, Color.WHITE)
    /** The mark before a word the dictionary does not know: + adds it, ✓ once it is added. */
    private val markPaint = paint(19f, true, ADD_BLUE)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    /** The bar itself is a band of silver glass, concentric with the keyboard's top corners; the chips sit and scroll inside it. */
    private val band = RectF()
    private val bandClip = android.graphics.Path()

    /** A chip placed on the row: where it is, how wide, the text it shows and where its × part starts (or -1). */
    private class Laid(val item: Item, val x: Float, val w: Float, val text: String, val closeAt: Float)

    private var laid: List<Laid> = emptyList()
    private var contentW = 0f
    private var items: List<Item> = emptyList()

    private val scroller = OverScroller(ctx)
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private val minFling = ViewConfiguration.get(ctx).scaledMinimumFlingVelocity
    private var velocity: VelocityTracker? = null

    /** Shows [list]; [home] puts the row back at its start. */
    fun show(list: List<Item>, home: Boolean) {
        items = list
        place()
        if (home) { scroller.forceFinished(true); scrollTo(0, 0) } else scrollTo(min(scrollX, maxScroll()), 0)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { place() }

    private fun paintOf(k: Kind) = when (k) {
        Kind.EMOJI -> emojiPaint
        Kind.CLOSE -> closePaint
        Kind.CLIP -> clipPaint
        Kind.FIX -> fixPaint
        else -> wordPaint
    }

    private fun place() {
        val w = width.toFloat()
        if (w <= 0f) return
        val out = ArrayList<Laid>(items.size)
        if (items.all { it.kind == Kind.CLIP }) {
            // nothing to suggest: the clipboard, if there is one, in the middle
            items.firstOrNull()?.let { clip ->
                val text = clipText(clip.label)
                val cw = 20 * d + clipPaint.measureText(text) + gap + 34 * d
                out.add(Laid(clip, (w - cw) / 2, cw, text, (w - cw) / 2 + cw - 34 * d))
            }
            laid = out; contentW = w
            return
        }
        var x = pad
        var clipItem: Item? = null
        for (it in items) {
            if (it.kind == Kind.CLIP) { clipItem = it; continue }
            when (it.kind) {
                Kind.ADD, Kind.ADDED -> {
                    val cw = 10 * d + markPaint.measureText(markOf(it.kind)) + 5 * d + wordPaint.measureText(it.label) + 10 * d
                    out.add(Laid(it, x, cw, it.label, -1f)); x += cw + gap
                }
                Kind.FIX -> {
                    val tw = 12 * d + fixPaint.measureText(it.label) + 8 * d
                    val cw = 8 * d + fixClosePaint.measureText("×") + 12 * d
                    out.add(Laid(it, x, tw + cw, it.label, x + tw)); x += tw + cw + gap
                }
                else -> {
                    val cw = 20 * d + paintOf(it.kind).measureText(it.label)
                    out.add(Laid(it, x, cw, it.label, -1f)); x += cw + gap
                }
            }
        }
        // the clipboard stays at the right end, after the suggestions
        clipItem?.let { clip ->
            val text = clipText(clip.label)
            val cw = 20 * d + clipPaint.measureText(text) + gap + 34 * d
            val at = max(x, w - pad - cw)
            out.add(Laid(clip, at, cw, text, at + cw - 34 * d)); x = at + cw + gap
        }
        laid = out
        contentW = max(w, x - gap + pad)
    }

    /** The clipboard as one line, short enough to leave the suggestions and its × their places. */
    private fun clipText(s: String): String {
        val w = if (width > 0) width else resources.displayMetrics.widthPixels
        if (w != cutFor || s != cutOf) {
            cut = TextUtils.ellipsize(s, clipPaint, w.toFloat() - 170 * d - 20 * d, TextUtils.TruncateAt.END).toString()
            cutOf = s; cutFor = w
        }
        return cut
    }
    /** The last line cut, the width it was cut for and what came out: measured again only when one of them changes. */
    private var cutOf = ""
    private var cutFor = -1
    private var cut = ""

    private fun maxScroll() = max(0, (contentW - width).toInt())
    private fun scrolls() = contentW > width + 1

    override fun onDraw(c: Canvas) {
        // the band stays where it is while the row scrolls: the same band moved along by the scroll, the chips clipped to it
        val inset = BAND_INSET * d
        // the band sits right on the keys' top row and runs on into it: rounded at the top only, concentric with the keyboard's corners
        val radius = (height - 2 * inset) / 2
        if (band.right != width - inset || band.bottom != height.toFloat()) {
            band.set(inset, inset, width - inset, height.toFloat())
            bandClip.reset()
            bandClip.addRoundRect(band, floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f), android.graphics.Path.Direction.CW)
        }
        c.save(); c.translate(scrollX.toFloat(), 0f)
        glass.roundTop(c, band, radius, false)
        if (quiet) { c.restore(); return }
        c.clipPath(bandClip); c.translate(-scrollX.toFloat(), 0f)
        val top = (band.top + band.bottom - chipH) / 2
        for (l in laid) {
            val pressed = l === held
            when (l.item.kind) {
                Kind.FIX -> {
                    rect.set(l.x, top, l.x + l.w, top + chipH)
                    fill.color = FIX_RED; c.drawRoundRect(rect, radius, radius, fill)
                    line.color = FIX_RED_EDGE; line.strokeWidth = 1.5f * d
                    rect.inset(0.75f * d, 0.75f * d); c.drawRoundRect(rect, radius, radius, line)
                    text(c, l.text, l.x + 12 * d, top, fixPaint)
                    text(c, "×", l.closeAt + 8 * d, top, fixClosePaint)
                }
                Kind.CLIP -> {
                    val pillW = l.closeAt - gap - l.x
                    rect.set(l.x, top, l.x + pillW, top + chipH)
                    fill.color = if (pressed && heldPart == 0) pressColor else keyColor
                    c.drawRoundRect(rect, radius, radius, fill)
                    text(c, l.text, l.x + 10 * d, top, clipPaint)
                    rect.set(l.closeAt, top, l.closeAt + 34 * d, top + chipH)
                    fill.color = if (pressed && heldPart == 1) pressColor else keyColor
                    c.drawRoundRect(rect, radius, radius, fill)
                    line.color = pressColor; line.strokeWidth = 1 * d
                    rect.inset(0.5f * d, 0.5f * d); c.drawRoundRect(rect, radius, radius, line)
                    val xw = closePaint.measureText("×")
                    text(c, "×", l.closeAt + 17 * d - xw / 2, top, closePaint)
                }
                Kind.ADD, Kind.ADDED -> {
                    rect.set(l.x, top, l.x + l.w, top + chipH)
                    fill.color = if (pressed && l.item.kind == Kind.ADD) pressColor else keyColor
                    c.drawRoundRect(rect, radius, radius, fill)
                    line.color = ADD_BLUE; line.strokeWidth = 1.5f * d
                    rect.inset(0.75f * d, 0.75f * d); c.drawRoundRect(rect, radius, radius, line)
                    val mark = markOf(l.item.kind)
                    text(c, mark, l.x + 10 * d, top, markPaint)
                    text(c, l.text, l.x + 10 * d + markPaint.measureText(mark) + 5 * d, top, wordPaint)
                }
                else -> {
                    rect.set(l.x, top, l.x + l.w, top + chipH)
                    fill.color = if (pressed) pressColor else keyColor
                    c.drawRoundRect(rect, radius, radius, fill)
                    text(c, l.text, l.x + 10 * d, top, paintOf(l.item.kind))
                }
            }
        }
        c.restore()
    }

    private fun markOf(k: Kind) = if (k == Kind.ADD) "+" else "✓"

    private fun text(c: Canvas, s: String, x: Float, top: Float, p: Paint) {
        val fm = p.fontMetrics
        c.drawText(s, x, top + chipH / 2 - (fm.ascent + fm.descent) / 2, p)
    }

    // ---- touches ----

    private var held: Laid? = null
    /** 0: the chip itself, 1: its × part. */
    private var heldPart = 0
    private var mode = 0 // 0 none, 1 tap, 2 scrolling, 3 handed to the keys
    private var downX = 0f
    private var lastX = 0f

    private fun hit(x: Float): Laid? {
        val cx = x + scrollX
        return laid.firstOrNull { cx >= it.x && cx < it.x + it.w }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (quiet) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                scroller.forceFinished(true)
                downX = e.x; lastX = e.x
                velocity?.recycle(); velocity = VelocityTracker.obtain().also { it.addMovement(e) }
                val h = hit(e.x)
                when {
                    h != null -> { held = h; heldPart = if (h.closeAt >= 0 && e.x + scrollX >= h.closeAt) 1 else 0; mode = 1; invalidate() }
                    scrolls() -> mode = 2
                    else -> { mode = 3; forward(e) }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(e)
                when (mode) {
                    1 -> if (abs(e.x - downX) > slop) {
                        held = null; invalidate()
                        mode = if (scrolls()) 2 else 0
                    }
                    2 -> {
                        scrollTo((scrollX + (lastX - e.x)).toInt().coerceIn(0, maxScroll()), 0)
                    }
                    3 -> forward(e)
                }
                lastX = e.x
            }
            MotionEvent.ACTION_UP -> {
                when (mode) {
                    1 -> held?.let { h ->
                        val action = if (heldPart == 1) h.item.close else h.item.tap
                        held = null; invalidate()
                        if (action != null) { tapSound(); run(action) }
                    }
                    2 -> velocity?.let { v ->
                        v.addMovement(e); v.computeCurrentVelocity(1000)
                        val vx = v.xVelocity
                        if (abs(vx) > minFling) { scroller.fling(scrollX, 0, -vx.toInt(), 0, 0, maxScroll(), 0, 0); postInvalidateOnAnimation() }
                    }
                    3 -> forward(e)
                }
                mode = 0
                velocity?.recycle(); velocity = null
            }
            MotionEvent.ACTION_CANCEL -> {
                if (mode == 3) forward(e)
                held = null; mode = 0; invalidate()
                velocity?.recycle(); velocity = null
            }
        }
        return true
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) { scrollTo(scroller.currX, 0); postInvalidateOnAnimation() }
    }

    private companion object {
        /** The band's distance from the bar's edges: with the keyboard's 16dp top corners and the band's round ends, the curves run together. */
        const val BAND_INSET = 2f
        val FIX_RED = Color.parseColor("#FF1F1F")
        val FIX_RED_EDGE = Color.parseColor("#B30000")
        val ADD_BLUE = Color.parseColor("#007AFF")
    }
}
