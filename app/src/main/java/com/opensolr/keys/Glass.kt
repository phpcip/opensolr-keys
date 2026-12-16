package com.opensolr.keys

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader

/** The mark of a button that has more when it is held: three small dots, their right end at [right], centred on [y]. */
fun moreDots(c: Canvas, right: Float, y: Float, d: Float, paint: Paint) {
    for (i in 0..2) c.drawCircle(right - (1.1f + i * 3.6f) * d, y, 1.1f * d, paint)
}

/**
 * The look of the keyboard's own buttons (settings, Opensolr, emoji, hide), after the docks of the Opensolr apps: a soft
 * see-through fill, light falling on it from above, and a fine rim that catches that light at the top.
 */
class Glass(private val d: Float, private val fill: Int, private val pressFill: Int, private val edge: Int) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1 * d }
    private val r = RectF()
    // the light depends only on where the shape is: made again only when that changes
    private var shadeTop = Float.NaN
    private var shadeBottom = Float.NaN
    private var sheen: Shader? = null
    private var rimShade: Shader? = null

    private fun shade(top: Float, bottom: Float) {
        if (top == shadeTop && bottom == shadeBottom) return
        shadeTop = top; shadeBottom = bottom
        sheen = LinearGradient(0f, top, 0f, bottom, intArrayOf(SHEEN_TOP, SHEEN_MID, SHEEN_BOTTOM), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        rimShade = LinearGradient(0f, top, 0f, bottom, mix(edge, Color.WHITE, RIM_LIGHT), edge, Shader.TileMode.CLAMP)
    }

    /** A rounded rectangle of glass ([radius] half its height for a pill). */
    fun round(c: Canvas, box: RectF, radius: Float, pressed: Boolean) {
        shade(box.top, box.bottom)
        paint.shader = null; paint.color = if (pressed) pressFill else fill
        c.drawRoundRect(box, radius, radius, paint)
        paint.shader = sheen
        c.drawRoundRect(box, radius, radius, paint)
        rim.shader = rimShade
        r.set(box); r.inset(rim.strokeWidth / 2, rim.strokeWidth / 2)
        c.drawRoundRect(r, radius, radius, rim)
    }

    private val shape = Path()
    private val edgeLine = Path()
    /** What the two outlines were made for: the same ones drawn again are drawn from what the GPU already has. */
    private val shapeBox = RectF()
    private var shapeRadius = -1f

    /** Glass rounded at its top corners only and open at the bottom, its rim along the top and the sides: it runs on into what is under it. */
    fun roundTop(c: Canvas, box: RectF, radius: Float, pressed: Boolean) {
        shade(box.top, box.bottom)
        if (box != shapeBox || radius != shapeRadius) { shapeBox.set(box); shapeRadius = radius; outline(box, radius) }
        paint.shader = null; paint.color = if (pressed) pressFill else fill
        c.drawPath(shape, paint)
        paint.shader = sheen
        c.drawPath(shape, paint)
        rim.shader = rimShade
        c.drawPath(edgeLine, rim)
    }

    private fun outline(box: RectF, radius: Float) {
        shape.reset()
        shape.addRoundRect(box, floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f), Path.Direction.CW)
        val h = rim.strokeWidth / 2
        r.set(box); r.inset(h, h)
        val k = (radius - h).coerceIn(0f, minOf(r.width(), r.height()) / 2)
        edgeLine.reset()
        edgeLine.moveTo(r.left, box.bottom)
        edgeLine.lineTo(r.left, r.top + k)
        edgeLine.arcTo(r.left, r.top, r.left + 2 * k, r.top + 2 * k, 180f, 90f, false)
        edgeLine.lineTo(r.right - k, r.top)
        edgeLine.arcTo(r.right - 2 * k, r.top, r.right, r.top + 2 * k, 270f, 90f, false)
        edgeLine.lineTo(r.right, box.bottom)
    }

    /** A disc of glass. */
    fun disc(c: Canvas, cx: Float, cy: Float, radius: Float, pressed: Boolean) {
        r.set(cx - radius, cy - radius, cx + radius, cy + radius)
        round(c, r, radius, pressed)
    }

    companion object {
        private const val SHEEN_TOP = 0x29FFFFFF
        private const val SHEEN_MID = 0x08FFFFFF
        private const val SHEEN_BOTTOM = 0x14000000
        private const val RIM_LIGHT = 0.55f

        private fun mix(a: Int, b: Int, t: Float): Int = Color.argb(
            Color.alpha(a) + ((Color.alpha(b) - Color.alpha(a)) * t).toInt(),
            Color.red(a) + ((Color.red(b) - Color.red(a)) * t).toInt(),
            Color.green(a) + ((Color.green(b) - Color.green(a)) * t).toInt(),
            Color.blue(a) + ((Color.blue(b) - Color.blue(a)) * t).toInt()
        )

        /** Silver glass, cool like the keys' grey it sits on: the suggestion bar and the dock of buttons. */
        val SILVER = Color.parseColor("#ECEEF2")
        val SILVER_RIM = Color.parseColor("#BFC4CC")
        fun silver(d: Float) = Glass(d, SILVER, SILVER, SILVER_RIM)
    }
}
