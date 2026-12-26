package com.opensolr.keys

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.PopupWindow
import kotlin.math.max
import kotlin.math.min
import kotlin.math.abs
import kotlin.math.roundToInt

/** The keys: keys of one size, their corners barely rounded, with thin gaps and a faint shadow, the preview balloon above a pressed letter. */
// the round keys' colours, read once
private val ReturnPressed = Color.parseColor("#A9C3EE")
private val ReturnFill = Color.parseColor("#C9DAF5")
private val ReturnRim = Color.parseColor("#9DB4DC")

class KeyboardView(ctx: Context) : View(ctx) {
    interface Listener {
        fun onKey(key: Key, text: String?)
        fun onPressed(key: Key)
        /** A pressed key let go without typing (a slide off it, an alternative left unchosen). */
        fun onDropped(key: Key)
        /** A held key (delete) acting again. */
        fun onRepeat(key: Key)
    }

    enum class Shift { OFF, ON, LOCK }

    var listener: Listener? = null
    var sizePercent = 100
        set(v) { field = v; requestLayout() }
    /** The key height at 100% size, in dp: shorter on the floating keyboard of landscape. */
    var baseKeyDp = 48f
        set(v) { if (v != field) { field = v; requestLayout() } }
    var enterLabel = "return"
        set(v) { if (v != field) baseDirty = true; field = v; invalidate() }
    var mode = Mode.LETTERS
        set(v) { field = v; rows = Layouts.rows(v); keys = rows.flatten(); splitRows = false; layoutKeys(width); baseDirty = true; invalidate() }
    var longPressMs = 300L
    /** Likelihood of each letter a..z coming next in the word being typed; null when unknown. Set by the service. */
    @Volatile var nextLetter: FloatArray? = null
    var previewLingerMs = 40L
    /** Balloon size in percent; above 100 the balloon also rises higher above the key. */
    var balloonPercent = 100
    var balloonOn = true
    /** The shift only picks which recorded layer of keys is shown: nothing is drawn again when it changes. */
    var shift = Shift.OFF
        set(v) { if (v != field) invalidate(); field = v }

    // always the light iOS look: white keys, whatever the system theme
    private val dark = false
    private val d = resources.displayMetrics.density

    val colorBg = if (dark) Color.parseColor("#2A2A2C") else Color.parseColor("#D1D3D9")
    val colorKey = if (dark) Color.parseColor("#6E6E70") else Color.WHITE
    val colorSpecial = if (dark) Color.parseColor("#464648") else Color.parseColor("#ADB3BC")
    val colorText = if (dark) Color.WHITE else Color.BLACK
    val colorShadow = if (dark) Color.parseColor("#1A1A1C") else Color.parseColor("#898A8D")
    private val colorHighlight = Color.parseColor("#007AFF")
    private val colorHint = Color.parseColor("#4A4B50")
    private val colorBorder = Color.parseColor("#6E6E73")

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    /** Inter Display Bold: the open font closest to San Francisco, the face of the iOS keys. */
    private val keyFace: Typeface = ctx.resources.getFont(R.font.inter_display_bold)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = keyFace }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val rect = RectF()
    private val glyph = android.graphics.Rect()
    private val path = Path()

    private var rows: List<List<Key>> = Layouts.rows(Mode.LETTERS)
    private var keys: List<Key> = rows.flatten()
    /** On a large screen (an unfolded phone, a tablet) the keys may be split in two halves, as the Samsung keyboard does there. */
    var halves = false
    private var split = false
    private var splitRows = false

    // the keyboard keeps the iOS 27 height; the keys fill it, square, with the same thin gap between them and around them
    private val gap = (5 * d).roundToInt().toFloat()
    private val side = gap
    // the top row right under the bar
    private val topPad = 0f
    private val bottomPad = gap
    private var rowGap = 0f
    private var unit = 0f
    private var keyH = 0f

    private var activeKey: Key? = null
    private var activePointer = -1
    private var downX = 0f; private var downY = 0f
    private var pressedKey: Key? = null
    private var repeatFired = false
    private var lastShiftTap = 0L
    private var activeDownAt = 0L
    private var lastUpKey: Key? = null
    private var lastUpAt = 0L
    private var lastUpX = 0f; private var lastUpY = 0f

    private val preview = PopupWindow(ctx).apply {
        isClippingEnabled = false; isTouchable = false; isFocusable = false
        inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED; animationStyle = 0
        setBackgroundDrawable(null)
    }
    private val previewView = BalloonView(ctx)
    private val accents = PopupWindow(ctx).apply {
        isClippingEnabled = false; isTouchable = false; isFocusable = false
        inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED; animationStyle = 0
        setBackgroundDrawable(null)
    }
    private val accentView = AccentView(ctx)
    private var accentLeft = 0f
    private val winPos = IntArray(2)

    private val longPress = Runnable { onLongPress() }
    // the balloon lingers a moment after the finger lifts, like on iOS
    private val hidePreview = Runnable { if (activeKey?.type != KType.CHAR) previewView.clear() }
    private val repeat = object : Runnable {
        override fun run() {
            val k = activeKey ?: return
            if (k.type == KType.DELETE) { repeatFired = true; listener?.onRepeat(k); listener?.onKey(k, null); postDelayed(this, 50) }
        }
    }

    /**
     * The phone's graphics chip falls asleep some 80 ms after the last thing drawn, and waking it holds the next key back by
     * about 8 ms: while the keys are on the screen a light frame now and then keeps it awake, so the first key after a pause
     * comes as fast as the others. Off the screen nothing runs.
     */
    private val awake = object : Runnable {
        override fun run() { prepare(); invalidate(); postDelayed(this, AWAKE_STEP_MS) }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        removeCallbacks(awake)
        if (isVisible) post(awake)
    }

    /** What a key press would otherwise wait for, made ahead of it, one thing at a time: the balloon's window, then each shift state's keys. */
    private fun prepare() {
        if (width == 0 || activeKey != null || !isAttachedToWindow) return
        if (balloonOn && !mode.pad && !preview.isShowing) { placeBalloon(); return }
        if (android.os.Build.VERSION.SDK_INT < 29 || baseDirty) return
        val next = Shift.entries.firstOrNull { !ready(it) } ?: return
        record(next)
        under = next
    }

    init { isClickable = true }

    fun keyboardHeight(): Int {
        val kh = baseKeyDp * d * sizePercent / 100f
        // a number pad is as tall as the letters: its four rows make bigger keys, and the keyboard never jumps
        val n = if (mode.pad) LETTER_ROWS else rows.size
        val rowsH = if (mode.pad) n * kh else rows.sumOf { r -> (kh * (r.firstOrNull()?.heightScale ?: 1f)).toDouble() }.toFloat()
        return (IOS_TOP * d + rowsH + (n - 1) * kh * ROW_GAP + IOS_BOTTOM * d).roundToInt()
    }

    /** The key height that fills the keyboard's height, all but the pads above and below and the gaps between rows; whole pixels, so every row is exactly as tall as the next. */
    private fun fillKeyH(): Float {
        val scales = rows.sumOf { r -> (r.firstOrNull()?.heightScale ?: 1f).toDouble() }.toFloat()
        return kotlin.math.floor((keyboardHeight() - topPad - bottomPad - (rows.size - 1) * gap) / scales)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), keyboardHeight())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { baseDirty = true; layoutKeys(w) }

    private fun layoutKeys(wInt: Int) {
        baseDirty = true
        if (wInt == 0) return
        val w = wInt.toFloat()
        split = halves && !mode.pad
        if (split != splitRows) { rows = Layouts.rows(mode, split); keys = rows.flatten(); splitRows = split }
        keyH = fillKeyH()
        rowGap = gap
        if (split) { layoutSplit(w); return }
        unit = (w - 2 * side - 9 * gap) / 10f
        var y = topPad
        if (mode.pad) {
            // a number pad is a block of equal square keys in the middle, its columns straight
            unit = kotlin.math.floor(min(keyH, (w - 2 * side - (PAD_COLUMNS - 1) * gap) / PAD_COLUMNS))
            y += kotlin.math.floor((keyH - unit) * rows.size / 2)
            keyH = unit
        }
        val last = rows.size - 1
        for ((r, row) in rows.withIndex()) {
            val rh = keyH * (row.firstOrNull()?.heightScale ?: 1f)
            for (k in row) { k.y = y; k.h = rh }
            when {
                mode.pad -> {
                    var x = (w - PAD_COLUMNS * unit - (PAD_COLUMNS - 1) * gap) / 2
                    for (k in row) { k.x = x; k.w = unit; x += unit + gap }
                }
                r == last -> {
                    var x = side
                    // a round key is a circle as tall as the row
                    fun wide(k: Key) = if (k.round) keyH else k.weight * unit
                    val fixed = row.filter { it.weight > 0f }.sumOf { wide(it).toDouble() }.toFloat()
                    val spaceW = w - 2 * side - fixed - (row.size - 1) * gap
                    for (k in row) { k.x = x; k.w = if (k.weight > 0f) wide(k) else spaceW; x += k.w + gap }
                }
                r == last - 1 -> {
                    // the keys between shift and delete as wide as every other key; shift and delete share the rest
                    val first = row.first(); val lastK = row.last()
                    val mid = row.subList(1, row.size - 1)
                    val kw = min(unit, (w - 2 * side - (mid.size + 1) * gap - (first.weight + lastK.weight) * unit) / mid.size)
                    val sideW = (w - 2 * side - mid.size * kw - (mid.size + 1) * gap) / 2
                    first.x = side; first.w = sideW
                    lastK.w = sideW; lastK.x = w - side - sideW
                    var x = first.x + first.w + gap
                    for (k in mid) { k.x = x; k.w = kw; x += kw + gap }
                }
                else -> {
                    // every key as wide as in a full row: a row of fewer keys is centred, with room at its ends
                    val kw = min(unit, (w - 2 * side - (row.size - 1) * gap) / row.size)
                    var x = (w - row.size * kw - (row.size - 1) * gap) / 2
                    for (k in row) { k.x = x; k.w = kw; x += kw + gap }
                }
            }
            y += rh + rowGap
        }
        // keep the system back gesture off every key
        Bars.keepBackOff(this, android.graphics.Rect(0, 0, wInt, y.roundToInt()))
    }

    /**
     * The split keyboard, laid out as the Samsung keyboard's: each half is half of a real staggered keyboard (1-5, q-t,
     * a-g a half key in, shift and z-v; 6-0 and y-p a half key in, h-l and b-m a key in, delete), a space bar in each
     * half, wide margins at the sides and an empty middle.
     */
    private fun layoutSplit(w: Float) {
        unit = min(baseKeyDp * d * sizePercent / 100f, 0.4f * w / (5.5f * (1 + SPLIT_GAP) - SPLIT_GAP))
        val g = unit * SPLIT_GAP
        val p = unit + g
        val half = 5.5f * p - g
        val wide = 1.5f * p - g
        val left = (w - 2 * half) * 0.22f
        val right = w - left - half
        fun run(ks: List<Key>, x0: Float) { var x = x0; for (k in ks) { k.x = x; k.w = unit; x += p } }
        var y = topPad
        val last = rows.size - 1
        for ((r, row) in rows.withIndex()) {
            val rh = keyH * (row.firstOrNull()?.heightScale ?: 1f)
            for (k in row) { k.y = y; k.h = rh }
            val spaceAt = row.indexOfFirst { it.type == KType.SPACE }
            val cut = if (spaceAt >= 0) spaceAt + 1 else (row.size + 1) / 2
            val l = row.subList(0, cut); val rt = row.subList(cut, row.size)
            when {
                r == last -> {
                    l[0].x = left; l[0].w = wide
                    var x = left + wide + g
                    for (k in l.drop(1)) { k.x = x; k.w = left + half - x }
                    // right half: its keys from the right edge in, the space bar takes what is left
                    var end = right + half
                    for (k in rt.drop(1).reversed()) { k.w = if (k.round) wide else unit * k.weight; k.x = end - k.w; end = k.x - g }
                    rt[0].x = right; rt[0].w = end - right
                }
                r == last - 1 -> {
                    l[0].x = left; l[0].w = wide
                    run(l.drop(1), left + 1.5f * p)
                    run(rt.dropLast(1), right + p)
                    rt.last().x = right + 4 * p; rt.last().w = half - 4 * p
                }
                r == last - 2 -> { run(l, left + 0.5f * p); run(rt, right + p) }
                else -> { run(l, left); run(rt, right + 0.5f * p) }
            }
            for (k in row) if (k.round) {
                val dia = min(k.w, keyH)
                k.x += (k.w - dia) / 2; k.y += (k.h - dia) / 2; k.w = dia; k.h = dia
            }
            y += rh + rowGap
        }
        Bars.keepBackOff(this, android.graphics.Rect(0, 0, w.roundToInt(), y.roundToInt()))
    }

    /**
     * The keys at rest, drawn once into a layer the GPU keeps: a press draws only the pressed key over it. The layer is
     * drawn again only when the keys change (shift, letters or digits, size, the return key's label).
     */
    private val bases: Array<android.graphics.RenderNode?> =
        if (android.os.Build.VERSION.SDK_INT >= 29) arrayOfNulls(3) else emptyArray()
    /** Which shift states have their layer recorded for the keys as they are now. */
    private val recorded = BooleanArray(3)
    private var baseDirty = true

    override fun onDraw(c: Canvas) {
        if (android.os.Build.VERSION.SDK_INT < 29 || bases.isEmpty() || !c.isHardwareAccelerated) {
            drawnShift = shift
            c.drawColor(colorBg)
            for (k in keys) drawKey(c, k)
            return
        }
        if (baseDirty) { recorded.fill(false); baseDirty = false }
        // one layer per shift state, recorded once: switching the shift shows another layer and draws nothing
        if (!ready(shift)) record(shift)
        val node = bases[shift.ordinal] ?: return
        drawnShift = shift
        under?.let { u -> if (u != shift && ready(u)) bases[u.ordinal]?.let { c.drawRenderNode(it) } }
        under = null
        c.drawRenderNode(node)
        pressedKey?.let { drawKey(c, it, true) }
    }

    /** The keys of this shift state are recorded as they are now (the system drops them while the view is hidden, emoji panel up). */
    @android.annotation.TargetApi(29)
    private fun ready(s: Shift): Boolean {
        val node = bases[s.ordinal] ?: return false
        return recorded[s.ordinal] && node.hasDisplayList() && node.width == width && node.height == height
    }

    @android.annotation.TargetApi(29)
    private fun record(s: Shift) {
        val at = s.ordinal
        val node = bases[at] ?: android.graphics.RenderNode("keys$at").apply { setUseCompositingLayer(true, null) }.also { bases[at] = it }
        drawnShift = s
        node.setPosition(0, 0, width, height)
        val rc = node.beginRecording(width, height)
        rc.drawColor(colorBg)
        for (k in keys) drawKey(rc, k, false)
        node.endRecording()
        recorded[at] = true
        drawnShift = shift
    }

    /** Keys just recorded, not on screen yet: drawn once, hidden under the ones on screen, so the graphics chip has them ready. */
    private var under: Shift? = null

    /** The shift state the keys are being drawn in. */
    private var drawnShift = Shift.OFF

    private fun isSpecial(k: Key) = k.special || when (k.type) {
        KType.CHAR, KType.SPACE -> false
        else -> true
    }

    private fun drawKey(c: Canvas, k: Key, pressed: Boolean = k === pressedKey) {
        var color = if (isSpecial(k)) colorSpecial else colorKey
        if (k.type == KType.SHIFT && drawnShift != Shift.OFF) color = Color.WHITE
        else if (isSpecial(k) && pressed) color = colorKey
        else if ((k.type == KType.SPACE || k.type == KType.CHAR) && pressed && !k.special) color = colorSpecial
        if (k.round) {
            // the same shadow as under the keys: the circle again a little lower, fading out over 3 dp
            fill.color = KEY_SHADOW_FADE
            c.drawCircle(k.x + k.w / 2, k.y + k.h / 2 + 3 * d, k.w / 2, fill)
            fill.color = KEY_SHADOW_SOFT
            c.drawCircle(k.x + k.w / 2, k.y + k.h / 2 + 2 * d, k.w / 2, fill)
            fill.color = KEY_SHADOW
            c.drawCircle(k.x + k.w / 2, k.y + k.h / 2 + d, k.w / 2, fill)
            fill.color = if (pressed) ReturnPressed else ReturnFill
            c.drawCircle(k.x + k.w / 2, k.y + k.h / 2, k.w / 2, fill)
            stroke.color = ReturnRim; stroke.strokeWidth = 1f * d
            c.drawCircle(k.x + k.w / 2, k.y + k.h / 2, k.w / 2 - 0.5f * d, stroke)
            if (k.type == KType.ENTER) drawSend(c, k.x + k.w / 2 + k.w * 0.03f, k.y + k.h / 2, k.w * 0.62f, pressed)
            else {
                text.color = colorText; text.textSize = keyH * 0.36f
                val room = k.w * 0.74f; val wide = text.measureText(k.label)
                if (wide > room) text.textSize *= room / wide
                c.drawText(k.label, k.x + k.w / 2, k.y + k.h / 2 - (text.descent() + text.ascent()) / 2, text)
            }
            return
        }
        if (k.type == KType.ENTER) {
            // The pads' return: a rounded key filling its slot, in blue with the white return arrow
            val er = ENTER_RADIUS * d
            rect.set(k.x, k.y + 1.5f * d, k.x + k.w, k.y + k.h + 1.5f * d)
            fill.color = colorShadow
            c.drawRoundRect(rect, er, er, fill)
            rect.set(k.x, k.y, k.x + k.w, k.y + k.h)
            fill.color = if (pressed) colorKey else colorHighlight
            c.drawRoundRect(rect, er, er, fill)
            drawReturn(c, k.x + k.w / 2, k.y + k.h / 2, if (pressed) colorText else Color.WHITE)
            return
        }
        // a flat key, its corners barely rounded, with a soft shadow under it fading out over 3 dp: the key again a little
        // lower each time, the lowest first
        val round = CORNER * d
        for (i in 3 downTo 1) {
            fill.color = when (i) { 3 -> KEY_SHADOW_FADE; 2 -> UNDER_SOFT; else -> UNDER }
            c.drawRoundRect(k.x, k.y + i * d, k.x + k.w, k.y + k.h + i * d, round, round, fill)
        }
        fill.color = color
        c.drawRoundRect(k.x, k.y, k.x + k.w, k.y + k.h, round, round, fill)

        val cx = k.x + k.w / 2; val cy = k.y + k.h / 2
        val shiftOn = k.type == KType.SHIFT && drawnShift != Shift.OFF
        val ink = if (shiftOn) Color.BLACK else colorText
        when (k.type) {
            KType.CHAR -> {
                val hint = if (mode == Mode.LETTERS) Accents.hint(k.text) else if (mode.pad) Accents.ofPad(k.text, mode) else null
                // a key with a symbol carries its letter a little smaller and higher, so the symbol has the corner to itself
                text.color = ink
                text.textSize = k.h * (if (hint != null) LETTER_WITH_HINT else 0.6f)
                val s = if (mode == Mode.LETTERS && drawnShift != Shift.OFF) k.text.uppercase() else k.text
                val lift = if (hint != null) k.h * LETTER_LIFT else 0f
                c.drawText(s, cx, cy - (text.descent() + text.ascent()) / 2 - lift, text)
                if (hint != null) {
                    // in the bottom right corner, wholly under the letter's baseline, where it touches no stroke of the letter;
                    // a letter with a tail below the line (g j p q y) has its top right corner free instead
                    text.getTextBounds(s, 0, s.length, glyph)
                    val tail = mode.pad || glyph.bottom > text.textSize * TAIL
                    text.color = colorHint
                    text.textSize = k.h * HINT_SIZE
                    val hx = k.x + k.w - 5 * d - text.measureText(hint) / 2
                    if (tail) c.drawText(hint, hx, k.y + k.h * HINT_BOTTOM - text.ascent(), text)
                    else c.drawText(hint, hx, k.y + k.h * (1 - HINT_BOTTOM) - text.descent(), text)
                } else if (!mode.pad && Accents.of(k.text, false) != null) {
                    // a digit or a sign with more characters held on it
                    fill.color = colorHint
                    moreDots(c, k.x + k.w - 4 * d, k.y + k.h - 5 * d, d, fill)
                }
            }
            KType.SPACE, KType.MODE, KType.ENTER -> {
                text.color = ink
                text.textSize = keyH * 0.36f
                val s = when (k.type) { KType.ENTER -> enterLabel; else -> k.label }
                val room = k.w - 8 * d; val wide = text.measureText(s)
                if (wide > room) text.textSize *= room / wide
                c.drawText(s, cx, cy - (text.descent() + text.ascent()) / 2, text)
            }
            KType.SHIFT -> drawShift(c, cx, cy, ink, drawnShift)
            KType.DELETE -> drawDelete(c, cx, cy, ink)
            KType.EMOJI -> drawEmoji(c, cx, cy, ink)
        }
    }

    private fun drawShift(c: Canvas, cx: Float, cy: Float, ink: Int, state: Shift) {
        val s = keyH * 0.2f
        val dy = if (state == Shift.LOCK) -s * 0.15f else 0f
        path.reset()
        path.moveTo(cx, cy - s + dy); path.lineTo(cx + s, cy + dy); path.lineTo(cx + s * 0.5f, cy + dy)
        path.lineTo(cx + s * 0.5f, cy + s * 0.85f + dy); path.lineTo(cx - s * 0.5f, cy + s * 0.85f + dy)
        path.lineTo(cx - s * 0.5f, cy + dy); path.lineTo(cx - s, cy + dy); path.close()
        if (state == Shift.OFF) {
            stroke.color = ink; stroke.strokeWidth = 1.6f * d
            c.drawPath(path, stroke)
        } else {
            fill.color = ink
            c.drawPath(path, fill)
            if (state == Shift.LOCK) {
                stroke.color = ink; stroke.strokeWidth = 1.6f * d
                c.drawLine(cx - s * 0.5f, cy + s * 1.25f, cx + s * 0.5f, cy + s * 1.25f, stroke)
            }
        }
    }

    private fun drawReturn(c: Canvas, cx: Float, cy: Float, ink: Int) {
        val s = keyH * 0.18f
        stroke.color = ink; stroke.strokeWidth = 2f * d
        path.reset()
        path.moveTo(cx + s, cy - s * 0.9f); path.lineTo(cx + s, cy + s * 0.2f); path.lineTo(cx - s, cy + s * 0.2f)
        c.drawPath(path, stroke)
        path.reset()
        path.moveTo(cx - s * 0.3f, cy - s * 0.5f); path.lineTo(cx - s, cy + s * 0.2f); path.lineTo(cx - s * 0.3f, cy + s * 0.9f)
        c.drawPath(path, stroke)
    }

    /** The send arrow: a white dart with a black outline and a short line in from its notch, inside its blue circle. */
    private fun drawSend(c: Canvas, cx: Float, cy: Float, s: Float, pressed: Boolean) {
        val edge = Color.BLACK
        path.reset()
        path.moveTo(cx - 0.37f * s, cy - 0.36f * s); path.lineTo(cx + 0.37f * s, cy)
        path.lineTo(cx - 0.37f * s, cy + 0.36f * s); path.lineTo(cx - 0.24f * s, cy); path.close()
        fill.color = if (pressed) edge else Color.WHITE
        c.drawPath(path, fill)
        stroke.color = edge; stroke.strokeWidth = 0.08f * s
        c.drawPath(path, stroke)
        c.drawLine(cx - 0.24f * s, cy, cx - 0.04f * s, cy, stroke)
    }

    private fun drawDelete(c: Canvas, cx: Float, cy: Float, ink: Int) {
        val s = keyH * 0.19f
        path.reset()
        path.moveTo(cx - s * 1.25f, cy); path.lineTo(cx - s * 0.5f, cy - s * 0.8f); path.lineTo(cx + s * 1.15f, cy - s * 0.8f)
        path.lineTo(cx + s * 1.15f, cy + s * 0.8f); path.lineTo(cx - s * 0.5f, cy + s * 0.8f); path.close()
        stroke.color = ink; stroke.strokeWidth = 1.6f * d
        c.drawPath(path, stroke)
        val ox = cx + s * 0.3f; val r = s * 0.33f
        c.drawLine(ox - r, cy - r, ox + r, cy + r, stroke)
        c.drawLine(ox - r, cy + r, ox + r, cy - r, stroke)
    }

    private fun drawEmoji(c: Canvas, cx: Float, cy: Float, ink: Int) {
        val r = keyH * 0.2f
        stroke.color = ink; stroke.strokeWidth = 1.5f * d
        c.drawCircle(cx, cy, r, stroke)
        fill.color = ink
        c.drawCircle(cx - r * 0.38f, cy - r * 0.25f, r * 0.13f, fill)
        c.drawCircle(cx + r * 0.38f, cy - r * 0.25f, r * 0.13f, fill)
        rect.set(cx - r * 0.6f, cy - r * 0.45f, cx + r * 0.6f, cy + r * 0.6f)
        c.drawArc(rect, 20f, 140f, false, stroke)
    }

    /** Any touch on the keyboard goes to the nearest key: edges and gaps count as the key beside them. */
    /**
     * The key under the finger: the touch point is lifted a little (fingers land below the centre of what they aim at).
     * The letters the dictionary expects next may take a touch only near their own edge: a letter competes only when the
     * touch is within [EDGE_REACH] of its square, so most of every key, its middle, is always that key.
     */
    private fun keyAt(x: Float, yRaw: Float): Key? {
        val y = yRaw - keyH * TOUCH_LIFT
        var best: Key? = null; var bestD = Float.MAX_VALUE
        // a touch level with a row is one of its keys: the room at the ends of a shorter row belongs to its end keys
        val band = rows.firstOrNull { row -> row.firstOrNull { !it.round }?.let { k0 -> y >= k0.y - rowGap / 2 && y < k0.y + k0.h + rowGap / 2 } == true }
        for (k in band ?: keys) {
            val dx = when { x < k.x -> k.x - x; x > k.x + k.w -> x - k.x - k.w; else -> 0f }
            val dy = when { y < k.y -> k.y - y; y > k.y + k.h -> y - k.y - k.h; else -> 0f }
            val dist = dx * dx + dy * dy
            if (dist < bestD) { bestD = dist; best = k }
        }
        // split or a number pad: a touch in the empty middle or the margins types nothing
        if ((split || mode.pad) && bestD > unit * unit * 0.36f) return null
        // return is typed only by a touch on its circle: the space around it, under delete, belongs to the other keys
        if (best != null && best.round && best.type == KType.ENTER && bestD > 0f) {
            best = null; bestD = Float.MAX_VALUE
            for (k in keys) {
                if (k.round) continue
                val dx = when { x < k.x -> k.x - x; x > k.x + k.w -> x - k.x - k.w; else -> 0f }
                val dy = when { y < k.y -> k.y - y; y > k.y + k.h -> y - k.y - k.h; else -> 0f }
                val dist = dx * dx + dy * dy
                if (dist < bestD) { bestD = dist; best = k }
            }
        }
        val geometric = best ?: return null
        val p = nextLetter ?: return geometric
        if (mode != Mode.LETTERS || !isLetterKey(geometric)) return geometric
        var pick = geometric; var bestScore = -1f
        for (k in keys) {
            if (!isLetterKey(k)) continue
            if (k !== geometric) {
                val ex = when { x < k.x -> k.x - x; x > k.x + k.w -> x - k.x - k.w; else -> 0f }
                val ey = when { y < k.y -> k.y - y; y > k.y + k.h -> y - k.y - k.h; else -> 0f }
                if (ex > k.w * EDGE_REACH || ey > k.h * EDGE_REACH) continue
            }
            val dxn = (x - (k.x + k.w / 2)) / k.w
            val dyn = (y - (k.y + k.h / 2)) / k.h
            val likely = p[k.text[0] - 'a'] + LIKELY_FLOOR
            val score = likely * kotlin.math.exp(-(dxn * dxn + dyn * dyn) / (2f * TARGET_SIGMA * TARGET_SIGMA))
            if (score > bestScore) { bestScore = score; pick = k }
        }
        return pick
    }

    private fun isLetterKey(k: Key) = k.type == KType.CHAR && k.text.length == 1 && k.text[0] in 'a'..'z'

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = e.actionIndex
                val x = e.getX(idx); val y = e.getY(idx)
                val held = activeKey
                if (held != null && e.actionMasked == MotionEvent.ACTION_DOWN) finish(held, true)
                else if (held != null) {
                    // one fingertip read by the screen as two contacts is still one touch: a second contact on the key
                    // already held, or beside the first one in the same instant, types nothing
                    val at = e.findPointerIndex(activePointer)
                    val beside = at >= 0 && e.eventTime - activeDownAt < NOISE_MS &&
                        abs(x - e.getX(at)) < unit * NOISE_REACH && abs(y - e.getY(at)) < keyH * NOISE_REACH
                    if (beside || keyAt(x, y) === held) return true
                    finish(held, true)
                }
                val k = keyAt(x, y) ?: return true
                // a finger leaving the glass can flicker off and on again: the same key, on the same spot, an instant later, is that flicker
                if (k === lastUpKey && e.eventTime - lastUpAt < NOISE_MS && abs(x - lastUpX) < unit * NOISE_REACH && abs(y - lastUpY) < keyH * NOISE_REACH) return true
                activePointer = e.getPointerId(idx)
                activeDownAt = e.eventTime
                downX = x; downY = y
                press(k)
            }
            MotionEvent.ACTION_MOVE -> {
                val idx = e.findPointerIndex(activePointer)
                if (idx < 0) return true
                val x = e.getX(idx); val y = e.getY(idx)
                if (accents.isShowing) {
                    // the default alternative (the symbol) stays chosen until the finger really slides: at the edge of the
                    // keyboard the strip is pushed aside and the finger may rest over another alternative
                    if (!accentSlid && abs(x - downX) < 10 * d) return true
                    accentSlid = true
                    accentView.select(((x - accentLeft) / accentView.cellW).toInt()); return true
                }
                // The key touched first is the key typed: a finger that slips onto a neighbour while pressing
                // (m to k on the way down) does not change it. Only the long press is dropped once it slides.
                if (abs(x - downX) > 10 * d || abs(y - downY) > 10 * d) removeCallbacks(longPress)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (e.getPointerId(e.actionIndex) == activePointer) activeKey?.let {
                    lastUpKey = it; lastUpAt = e.eventTime; lastUpX = e.getX(e.actionIndex); lastUpY = e.getY(e.actionIndex)
                    finish(it, true)
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                // the system cancels edge touches it mistakes for a gesture: a finger that barely moved still typed
                val idx = e.findPointerIndex(activePointer)
                val moved = idx >= 0 && (kotlin.math.abs(e.getX(idx) - downX) > 12 * d || kotlin.math.abs(e.getY(idx) - downY) > 12 * d)
                activeKey?.let { finish(it, !moved && !accents.isShowing) }
            }
        }
        return true
    }

    private fun press(k: Key) {
        activeKey = k; pressedKey = k; repeatFired = false
        // two taps in a row lock the shift, not two taps with a letter between them
        if (k.type != KType.SHIFT) lastShiftTap = 0L
        listener?.onPressed(k)
        when (k.type) {
            KType.CHAR -> { showPreview(k); postDelayed(longPress, longPressMs) }
            KType.DELETE -> { listener?.onKey(k, null); postDelayed(repeat, 350) }
            KType.SHIFT -> {
                val now = SystemClock.uptimeMillis()
                shift = when {
                    now - lastShiftTap < 300 -> Shift.LOCK
                    shift == Shift.OFF -> Shift.ON
                    else -> Shift.OFF
                }
                lastShiftTap = now
                listener?.onKey(k, null)
            }
            KType.MODE, KType.EMOJI -> listener?.onKey(k, null)
            else -> {}
        }
        invalidate()
    }

    private fun finish(k: Key, fire: Boolean) {
        removeCallbacks(longPress); removeCallbacks(repeat)
        var typed = false
        if (accents.isShowing) {
            val chosen = accentView.selected()
            accents.dismiss()
            if (fire && chosen != null) { listener?.onKey(k, chosen); typed = true }
        } else if (fire) {
            when (k.type) {
                KType.CHAR -> { listener?.onKey(k, if (mode == Mode.LETTERS && shift != Shift.OFF) k.text.uppercase() else k.text); typed = true }
                KType.SPACE, KType.ENTER -> { listener?.onKey(k, k.text); typed = true }
                else -> {}
            }
        }
        if (!typed && (k.type == KType.CHAR || k.type == KType.SPACE || k.type == KType.ENTER)) listener?.onDropped(k)
        activeKey = null; pressedKey = null; activePointer = -1
        if (preview.isShowing) { removeCallbacks(hidePreview); postDelayed(hidePreview, previewLingerMs) }
        invalidate()
    }

    private var accentSlid = false

    private fun onLongPress() {
        val k = activeKey ?: return
        val alts = (if (mode.pad) Accents.ofPad(k.text, mode) else Accents.of(k.text, mode == Mode.LETTERS && shift != Shift.OFF)) ?: return
        // only the alternatives: the key's own letter is what a plain tap already gives
        val chars = alts
        previewView.clear()
        // a long row (the dot's twelve) narrows its cells to fit between the keyboard's edges: nothing leaves the screen
        val room = width - 2 * side - accentView.pad * 2
        val cellW = min(unit, room / chars.length)
        accentView.setup(chars.map { it.toString() }, cellW, keyH * 1.1f, min(keyH * 0.5f, cellW * 0.75f))
        val pw = accentView.cellW * chars.length + accentView.pad * 2
        accentLeft = (k.x - accentView.pad).coerceIn(side, max(side, width - side - pw))
        getLocationInWindow(winPos)
        val px = (winPos[0] + accentLeft).roundToInt()
        val py = (winPos[1] + k.y - keyH * 1.1f - accentView.pad * 2 - 4 * d).roundToInt().coerceAtLeast(0)
        val ph = (keyH * 1.1f + accentView.pad * 2).roundToInt()
        accentSlid = false
        accentView.select(Accents.defaultIndex(k.text, chars))
        if (accents.isShowing) accents.update(px, py, pw.roundToInt(), ph) else { accents.width = pw.roundToInt(); accents.height = ph; accents.contentView = accentView; accents.showAtLocation(this, android.view.Gravity.NO_GRAVITY, px, py) }
    }

    /**
     * The balloon is drawn inside one window that covers the keys and the room above them and never moves:
     * from one key to the next only the drawing changes, so the balloon appears in place.
     */
    private fun showPreview(k: Key) {
        removeCallbacks(hidePreview)
        // the number pads' keys are big enough to show what they type: no balloon there
        if (!balloonOn || mode.pad) return
        val label = if (mode == Mode.LETTERS && shift != Shift.OFF) k.text.uppercase() else k.text
        val s = balloonPercent / 100f
        // the body scales with the setting; the stem grows with it, so a bigger balloon also sits higher
        val stem = k.h * (1.15f + 0.6f * (s - 1f))
        val pw = k.w * 1.8f * s
        val ph = k.h * 1.6f * s + stem
        val above = roomAbove()
        // centred over the key; a key at the keyboard's edge gets a body that starts at its outer side and widens inwards
        val centred = k.x + k.w / 2 - pw / 2
        val flush = when { centred < 0f -> -1; centred + pw > width -> 1; else -> 0 }
        val bx = when (flush) { -1 -> k.x; 1 -> k.x + k.w - pw; else -> centred }
        previewView.set(label, k.w, stem, keyH * 1.15f * s, bx, above + k.y + k.h - ph, pw, ph, flush)
        placeBalloon()
        previewView.invalidate()
    }

    /** Room above the keys for the tallest balloon of the top row. */
    private fun roomAbove(): Int { val s = balloonPercent / 100f; return (keyH * 1.3f * (1.6f * s + 1.15f + 0.6f * (s - 1f))).roundToInt() }

    /** The balloon's window over the keys as they are now; it stays there, empty, between keys. */
    private fun placeBalloon() {
        val above = roomAbove()
        getLocationInWindow(winPos)
        val wx = winPos[0]; val wy = winPos[1] - above
        val ww = width; val wh = height + above
        if (!preview.isShowing) { preview.width = ww; preview.height = wh; preview.contentView = previewView; preview.showAtLocation(this, android.view.Gravity.NO_GRAVITY, wx, wy) }
        else if (wx != previewX || wy != previewY || ww != preview.width || wh != preview.height) preview.update(wx, wy, ww, wh)
        previewX = wx; previewY = wy
    }

    private var previewX = 0; private var previewY = 0

    fun dismissPopups() {
        removeCallbacks(longPress); removeCallbacks(repeat); removeCallbacks(hidePreview)
        previewView.clear()
        if (preview.isShowing) preview.dismiss()
        if (accents.isShowing) accents.dismiss()
        activeKey = null; pressedKey = null
    }

    override fun onDetachedFromWindow() { dismissPopups(); super.onDetachedFromWindow() }

    private companion object {

        /** The touch point is read this much of a key height above the finger. */
        const val TOUCH_LIFT = 0.08f
        /** How far outside its square, in its own width and height, a likely letter may still take a touch. */
        const val EDGE_REACH = 0.25f
        /** The shadow under a key: the iOS shadow grey, mostly opaque, then fading out. */
        const val KEY_SHADOW = 0xB3898A8D.toInt()
        const val KEY_SHADOW_SOFT = 0x66898A8D
        const val KEY_SHADOW_FADE = 0x26898A8D
        /** The same shadow under a rounded key, whose layers lie over one another: together they read as the ones above. */
        const val UNDER = 0x80898A8D.toInt()
        const val UNDER_SOFT = 0x4B898A8D
        /** How round a key's corners are, in dp: just enough to take the edge off. */
        const val CORNER = 3f
        /** The spread of the touch around the aimed key; at a key's centre nothing else can win. */
        const val TARGET_SIGMA = 0.35f
        /** Every letter keeps some chance, so an unexpected letter is still typed from its own key. */
        const val LIKELY_FLOOR = 0.03f
        /** A letter key's symbol: its size, and its distance from the key's bottom, in key heights; the letter above it. */
        const val HINT_SIZE = 0.23f
        const val HINT_BOTTOM = 0.05f
        const val LETTER_WITH_HINT = 0.57f
        const val LETTER_LIFT = 0.03f
        /** How far below the line a letter must reach, in its own size, to count as having a tail. */
        const val TAIL = 0.12f
        /** The gap between split keys, as a share of a key's width (the Samsung keyboard's). */
        const val SPLIT_GAP = 0.24f
        /** The iOS 27 keyboard's pads above and below the keys (dp), which with its row gaps make the keyboard's height. */
        const val IOS_TOP = 7f
        const val IOS_BOTTOM = 4f
        /** iOS 27, as a share of the key height: row gap 11 on 43 keys. */
        const val ROW_GAP = 11f / 43f
        /** The letters' rows, whose height a number pad takes. */
        const val LETTER_ROWS = 5
        /** The number pads' columns. */
        const val PAD_COLUMNS = 4
        /** The pads' return key keeps its own corner, in dp. */
        const val ENTER_RADIUS = 5f
        /** Touch noise: a contact this soon after another, this close to it (in key sizes), is the same touch. */
        const val NOISE_MS = 40L
        const val NOISE_REACH = 0.6f
        /** How often the light frame that keeps the graphics awake is drawn. */
        const val AWAKE_STEP_MS = 55L
    }

    /** The enlarged key shown above a pressed letter. */
    private inner class BalloonView(ctx: Context) : View(ctx) {
        private var label = ""; private var keyW = 0f; private var stemH = 0f; private var fontPx = 0f
        private var left = 0f; private var top0 = 0f; private var bw = 0f; private var bh = 0f
        private var shown = false
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = keyFace }
        private val shape = Path()
        private var shapeW = -1f; private var shapeH = -1f; private var shapeKey = -1f; private var shapeStem = -1f; private var shapeFlush = 0
        /** -1: the stem runs down the body's left side, 1: its right side, 0: under the middle. */
        private var flush = 0
        fun set(l: String, w: Float, stem: Float, f: Float, x: Float, y: Float, pw: Float, ph: Float, side: Int) {
            label = l; keyW = w; stemH = stem; fontPx = f; left = x; top0 = y; bw = pw; bh = ph; flush = side; shown = true
        }
        fun clear() { if (shown) { shown = false; invalidate() } }
        override fun onDraw(c: Canvas) {
            if (!shown) return
            c.translate(left, top0)
            val w = bw; val h = bh
            val top = 0f; val bodyBottom = h - stemH
            val r = 8 * d
            // the outline is made once per size: the same outline drawn again is drawn from what the GPU already has
            val path = shape
            if (w != shapeW || h != shapeH || keyW != shapeKey || stemH != shapeStem || flush != shapeFlush) {
            shapeW = w; shapeH = h; shapeKey = keyW; shapeStem = stemH; shapeFlush = flush
            val kx0 = when (flush) { -1 -> 0f; 1 -> w - keyW; else -> (w - keyW) / 2 }; val kx1 = kx0 + keyW
            path.reset()
            path.moveTo(r, top); path.lineTo(w - r, top); path.quadTo(w, top, w, top + r)
            if (flush == 1) {
                // the body's right side runs straight down into the stem's
                path.lineTo(w, h)
            } else {
                path.lineTo(w, bodyBottom - r); path.quadTo(w, bodyBottom, w - r, bodyBottom)
                path.lineTo(kx1 + r, bodyBottom); path.quadTo(kx1, bodyBottom, kx1, bodyBottom + r)
                path.lineTo(kx1, h)
            }
            if (flush == -1) {
                path.lineTo(0f, h)
                path.lineTo(0f, top + r); path.quadTo(0f, top, r, top)
            } else {
                path.lineTo(kx0, h)
                path.lineTo(kx0, bodyBottom + r); path.quadTo(kx0, bodyBottom, kx0 - r, bodyBottom)
                path.lineTo(r, bodyBottom); path.quadTo(0f, bodyBottom, 0f, bodyBottom - r)
                path.lineTo(0f, top + r); path.quadTo(0f, top, r, top)
            }
            path.close()
            }
            p.color = colorKey; p.style = Paint.Style.FILL
            c.drawPath(path, p)
            p.color = colorBorder; p.style = Paint.Style.STROKE; p.strokeWidth = 1.5f * d
            c.drawPath(path, p)
            t.color = colorText; t.textSize = fontPx
            c.drawText(label, w / 2, bodyBottom / 2 - (t.descent() + t.ascent()) / 2, t)
        }
    }

    /** The row of alternative characters shown on long press. */
    private inner class AccentView(ctx: Context) : View(ctx) {
        private var items: List<String> = emptyList()
        var cellW = 0f; private var cellH = 0f; private var fontPx = 0f
        val pad = 4 * d
        private var sel = 0
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = keyFace }
        fun setup(list: List<String>, w: Float, h: Float, f: Float) { items = list; cellW = w; cellH = h; fontPx = f; sel = 0 }
        fun select(i: Int) { val n = i.coerceIn(0, items.size - 1); if (n != sel) { sel = n; invalidate() } }
        fun selected(): String? = items.getOrNull(sel)
        override fun onDraw(c: Canvas) {
            rect.set(0f, 0f, width.toFloat(), height.toFloat())
            p.color = colorShadow; p.style = Paint.Style.STROKE; p.strokeWidth = 1 * d
            c.drawRoundRect(rect, 8 * d, 8 * d, p)
            p.color = colorKey; p.style = Paint.Style.FILL
            c.drawRoundRect(rect, 8 * d, 8 * d, p)
            t.textSize = fontPx
            for ((i, s) in items.withIndex()) {
                val x0 = pad + i * cellW
                if (i == sel) {
                    rect.set(x0 + 2 * d, pad, x0 + cellW - 2 * d, pad + cellH)
                    p.color = colorHighlight
                    c.drawRoundRect(rect, 5 * d, 5 * d, p)
                }
                t.color = if (i == sel) Color.WHITE else colorText
                c.drawText(s, x0 + cellW / 2, pad + cellH / 2 - (t.descent() + t.ascent()) / 2, t)
            }
        }
    }
}
