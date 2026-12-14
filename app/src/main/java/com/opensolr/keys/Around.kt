package com.opensolr.keys

import android.os.SystemClock
import android.text.TextUtils
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection

/**
 * The text on both sides of the cursor as the keyboard last knew it. The keyboard's own edits keep it current, so a key
 * never waits for the app to answer; it is read from the app again only after something the keyboard did not do: the
 * cursor moved by a tap, the app cleared or rewrote the text, or an edit the app never confirmed.
 */
class Around {
    /** The text before the selection start, and the text after the selection end. */
    private val before = StringBuilder()
    private var after = ""
    /** True when [before] / [after] hold everything up to the start / end of the field. */
    private var beforeWhole = false
    private var afterWhole = false
    private var known = false

    /** The selection as the keyboard expects it after its own edits (-1 when the editor never said). */
    var start = -1
        private set
    var end = -1
        private set
    val selected: Boolean get() = start != end

    /** The selections the keyboard's own edits will produce, oldest first, each with the time of its edit. */
    private class Expect(val start: Int, val end: Int, val at: Long)
    private val waiting = ArrayDeque<Expect>()

    /** A field opens: the selection and, where the editor gives it, the text around it, without asking the app. */
    fun reset(info: EditorInfo) {
        start = info.initialSelStart; end = info.initialSelEnd
        waiting.clear()
        known = false
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val b = info.getInitialTextBeforeCursor(BEFORE, 0)
            val a = info.getInitialTextAfterCursor(AFTER, 0)
            if (b != null && a != null) set(b, a)
        }
    }

    private fun set(b: CharSequence, a: CharSequence) {
        before.setLength(0); before.append(b)
        after = a.toString()
        beforeWhole = b.length < BEFORE
        afterWhole = a.length < AFTER
        known = true
    }

    /**
     * Makes sure [need] characters on each side are known, asking the app only when the copy cannot be trusted; false
     * when the app gives nothing.
     */
    fun ensure(ic: InputConnection, need: Int = NEED): Boolean {
        val overdue = waiting.isNotEmpty() && SystemClock.uptimeMillis() - waiting.first().at > CONFIRM_MS
        if (known && !overdue && (beforeWhole || before.length >= need) && (afterWhole || after.length >= minOf(need, AFTER_NEED))) return true
        val b = ic.getTextBeforeCursor(BEFORE, 0)
        val a = ic.getTextAfterCursor(AFTER, 0)
        if (b == null || a == null) { known = false; return false }
        set(b, a)
        waiting.clear()
        return true
    }

    /** True while the copy follows the field (nothing the keyboard did not do has happened since it was read). */
    val current: Boolean get() = known

    /** The whole text of the field, when the copy is current and holds all of it; else null. */
    fun whole(): String? = if (known && beforeWhole && afterWhole) before.toString() + after else null

    /** The last [n] characters before the cursor (fewer at the start of the field). */
    fun before(n: Int): String = before.substring(maxOf(0, before.length - n))

    /** The first [n] characters after the cursor. */
    fun after(n: Int): String = if (after.length <= n) after else after.substring(0, n)

    /** The capitalization the field asks for at the cursor, worked out on the copy as the editor itself would. */
    fun capsMode(reqModes: Int): Int = TextUtils.getCapsMode(before, before.length, reqModes)

    /** [text] written over the selection, the cursor after it. */
    fun commit(text: CharSequence) {
        before.append(text)
        if (before.length > 2 * BEFORE) { before.delete(0, before.length - BEFORE); beforeWhole = false }
        if (start >= 0) { start += text.length; end = start }
        expect()
    }

    /** [b] characters removed before the selection and [a] after it. */
    fun delete(b: Int, a: Int) {
        val nb = minOf(b, before.length)
        before.setLength(before.length - nb)
        // characters beyond the copy were removed too: what is left of it is no longer the whole start of the field
        if (b > nb) beforeWhole = false
        after = if (a >= after.length) "" else after.substring(a)
        if (start >= 0) {
            val gone = if (b > nb) minOf(b, start) else nb
            start -= gone; end -= gone
        }
        expect()
    }

    private fun expect() {
        waiting.addLast(Expect(start, end, SystemClock.uptimeMillis()))
        if (waiting.size > MAX_WAITING) waiting.removeFirst()
    }

    /**
     * The editor reports its selection; true when that is where the keyboard's own edits left it (the copy holds), false
     * when something else moved it (the copy is read again when next needed).
     */
    fun onSelection(newStart: Int, newEnd: Int): Boolean {
        var i = 0
        for (e in waiting) {
            if (e.start == newStart && e.end == newEnd) {
                repeat(i + 1) { waiting.removeFirst() }
                return true
            }
            i++
        }
        if (waiting.isEmpty() && newStart == start && newEnd == end) return true
        known = false
        waiting.clear()
        start = newStart; end = newEnd
        return false
    }

    /** The app did something the keyboard cannot follow (an editor action, a pasted code): read the text again next time. */
    fun forget() { known = false; waiting.clear() }

    /**
     * The keys shown again on the same field: the text and the selection are read from the app as they are now (the field's
     * opening describes it as it was then); where the app cannot say, they are read again when next needed.
     */
    fun reread(ic: InputConnection) {
        forget()
        if (android.os.Build.VERSION.SDK_INT < 31) return
        val s = ic.getSurroundingText(BEFORE, AFTER, 0) ?: return
        val t = s.text
        val a = s.selectionStart
        val b = s.selectionEnd
        if (a < 0 || b < a || b > t.length) return
        set(t.subSequence(0, a), t.subSequence(b, t.length))
        if (s.offset >= 0) { start = s.offset + a; end = s.offset + b }
    }

    private companion object {
        /** How much text is copied on each side. */
        const val BEFORE = 256
        const val AFTER = 128
        /** What a key needs at least: the word and the one before it, the start of the word after. */
        const val NEED = 96
        const val AFTER_NEED = 48
        /** An edit the editor has not confirmed by then was refused or changed by the app. */
        const val CONFIRM_MS = 400L
        const val MAX_WAITING = 64
    }
}
