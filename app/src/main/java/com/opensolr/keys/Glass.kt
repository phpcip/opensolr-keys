package com.opensolr.keys

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader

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
