package com.opensolr.keys

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout

/**
 * The autofill suggestions (passwords, addresses, cards: Google's or another autofill service's) in the keyboard's
 * suggestion bar, as Gboard shows them: chips drawn by the service, laid over the bar, scrolled sideways when they do
 * not fit; the pinned ones (the service's own button) first, always in sight.
 */
class InlineStrip(ctx: Context) : LinearLayout(ctx) {
    private val d = resources.displayMetrics.density
    private val pinned = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val scroll = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER }
    private val row = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding((PAD * d).toInt(), 0, (PAD * d).toInt(), 0)
        addView(pinned, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        scroll.addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        addView(scroll, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        visibility = GONE
    }

    /** Shows [chips] (each with whether it is pinned), or hides the strip when there are none. */
    fun show(chips: List<Pair<View, Boolean>>) {
        pinned.removeAllViews()
        row.removeAllViews()
        for ((v, pin) in chips) {
            // the size the service drew the chip at: a surface does not measure itself
            val w = v.layoutParams?.width ?: LayoutParams.WRAP_CONTENT
            val h = v.layoutParams?.height ?: LayoutParams.WRAP_CONTENT
            (if (pin) pinned else row).addView(v, LayoutParams(w, h).apply {
                marginEnd = (GAP * d).toInt(); gravity = Gravity.CENTER_VERTICAL
            })
        }
        scroll.scrollTo(0, 0)
        visibility = if (chips.isEmpty()) GONE else VISIBLE
    }

    val showing: Boolean get() = visibility == VISIBLE

    private companion object {
        const val PAD = 12f
        const val GAP = 6f
    }
}
