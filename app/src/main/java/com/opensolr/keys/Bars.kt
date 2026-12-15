package com.opensolr.keys

import android.graphics.Rect
import android.os.Build
import android.view.View
import android.view.Window
import android.view.WindowInsets

/** The system's bars around a window, asked the way each Android version answers (from 8 on). */
@Suppress("DEPRECATION")
object Bars {
    fun top(i: WindowInsets?): Int = when {
        i == null -> 0
        Build.VERSION.SDK_INT >= 30 -> i.getInsets(WindowInsets.Type.statusBars()).top
        else -> i.systemWindowInsetTop
    }

    /** The navigation bar at the bottom, whatever it is. */
    fun bottom(i: WindowInsets?): Int = when {
        i == null -> 0
        Build.VERSION.SDK_INT >= 30 -> i.getInsets(WindowInsets.Type.navigationBars()).bottom
        else -> i.systemWindowInsetBottom
    }

    /** The bottom the system keeps for itself: the navigation bar and the strip of the home gesture. */
    fun reserved(i: WindowInsets?): Int = when {
        i == null -> 0
        Build.VERSION.SDK_INT >= 30 -> i.getInsets(WindowInsets.Type.navigationBars() or WindowInsets.Type.mandatorySystemGestures()).bottom
        Build.VERSION.SDK_INT >= 29 -> maxOf(i.systemWindowInsetBottom, i.mandatorySystemGestureInsets.bottom)
        else -> i.systemWindowInsetBottom
    }

    /**
     * The bottom bar that takes the touches over it: navigation with buttons, a tablet's taskbar; 0 with gestures. The
     * keyboard's own window also reports the system's strip inside it (its caption bar), which is hidden and does not count.
     */
    fun buttons(i: WindowInsets?): Int = when {
        i == null -> 0
        Build.VERSION.SDK_INT >= 30 -> {
            val bar = i.getInsets(WindowInsets.Type.tappableElement()).bottom
            if (bar > i.getInsets(WindowInsets.Type.captionBar()).bottom) bar else 0
        }
        Build.VERSION.SDK_INT >= 29 -> i.tappableElementInsets.bottom
        else -> i.systemWindowInsetBottom
    }

    /** A page's room at its top and bottom: the bars, and the keyboard while it is up. */
    fun page(i: WindowInsets): Rect = if (Build.VERSION.SDK_INT >= 30) {
        val b = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
        Rect(0, b.top, 0, b.bottom)
    } else Rect(0, i.systemWindowInsetTop, 0, i.systemWindowInsetBottom)

    /** The room on each side of a page [w] pixels wide: none on a phone; on a tablet its column stands in the middle, never stretched from side to side. */
    fun side(w: Int, density: Float): Int = ((w - PAGE_DP * density) / 2f).toInt().coerceAtLeast(0)
    private const val PAGE_DP = 840

    fun keyboardUp(i: WindowInsets): Boolean =
        if (Build.VERSION.SDK_INT >= 30) i.getInsets(WindowInsets.Type.ime()).bottom > 0
        else i.systemWindowInsetBottom > i.stableInsetBottom

    /** The page runs under the bars and keeps its own room from them. */
    fun underBars(w: Window) {
        if (Build.VERSION.SDK_INT >= 30) w.setDecorFitsSystemWindows(false)
        else w.decorView.systemUiVisibility = w.decorView.systemUiVisibility or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }

    /** Keeps the back gesture off [area] of [v] (there is none before Android 10). */
    fun keepBackOff(v: View, area: Rect) {
        if (Build.VERSION.SDK_INT >= 29) v.systemGestureExclusionRects = listOf(area)
    }
}
