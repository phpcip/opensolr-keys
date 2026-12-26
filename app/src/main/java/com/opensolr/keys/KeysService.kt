package com.opensolr.keys

import android.icu.text.BreakIterator
import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.max
import kotlin.math.roundToInt

private val Spaces = Regex("\\s+")

class KeysService : InputMethodService(), KeyboardView.Listener {
    private companion object {
        /** Word suggestions on the bar at once. */
        const val WORD_CHIPS = 3
        /** The most unknown words one field keeps track of. */
        const val MAX_UNKNOWN = 500
        /** The suggestion bar's height in dp: only as tall as its chips. */
        const val BAR_DP = 32
        /** The floating keyboard's key height in dp at 100% size, at its smallest: on a phone, on a large screen. */
        const val FLOAT_KEY_DP = 30f
        const val FLOAT_KEY_LARGE_DP = 36f
        /** Screens at least this wide on their short side are large: a tablet, an unfolded phone. */
        const val LARGE_DP = 600
        /** The keyboard's top corners; the settings and Opensolr buttons sit in them, their curves concentric. */
        const val TOP_CORNER_DP = 16f
        /** The floating keyboard's corners, all four. */
        const val FLOAT_CORNER_DP = 24f
        /** The floating keyboard's dock of buttons: its distance from the last row above it. */
        const val DOCK_TOP_DP = 4f
        /** The floating keyboard's grip on top, and its strip under the keys with the emoji and hide buttons. */
        /** The floating keyboard's room at each side for the resize line round the emoji button, and its dock's height
         *  (the button 14dp from the bottom, as from the side: its corner round the same centre as the panel's). */
        const val FLOAT_SIDE_DP = 10f
        const val FLOAT_STRIP_DP = 52
        /** The height of an autofill suggestion's chip in the bar, as the bar's own chips. */
        const val INLINE_CHIP_DP = 26f
    }
    private lateinit var prefs: Prefs
    private lateinit var feedback: Feedback
    private lateinit var kb: KeyboardView
    private lateinit var root: LinearLayout
    private lateinit var bar: BarView
    /** The autofill suggestions over the bar, and the response they come from (a newer one replaces them). */
    private var inline: InlineStrip? = null
    private var inlineGen = 0
    private lateinit var content: FrameLayout
    private lateinit var spacer: DockView
    private var stripLow = false
    private lateinit var glass: Glass
    private var emojiPanel: EmojiPanel? = null
    private var d = 1f

    private var autocorrect = true
    private var capsFlags = 0
    private var lastSpaceAt = 0L
    private var lastCorrection: Pair<String, String>? = null
    private var rejectedWord: String? = null
    /** A correction being taken back by hand: the word written in its place is kept as typed and never corrected again. */
    private class Undo(val typed: String, val fixed: String, val learnedNow: Boolean, var inside: Boolean)
    private var undo: Undo? = null
    /** The corrections made in this field (typed to fixed), newest last: deleting back into one of them takes it back. */
    private val recent = ArrayDeque<Pair<String, String>>()
    /** The words of this field whose correction was deleted (lowercase): written again, they stand as typed and are learned. */
    private val takenBack = HashSet<String>()
    /** The words typed in this field that no dictionary knows, left as written (lowercase): learned once the text goes out with them. */
    private val unknown = LinkedHashSet<String>()
    /** The word at the cursor was changed by hand (letters deleted from it, or put into it later): it is the user's once the writing goes on. */
    private var byHand = false
    /** A word changed by hand that the cursor was then taken away from, and the correction that was being taken back in it. */
    private class Left(val word: String, val undo: Undo?)
    private var left: Left? = null
    /** The cursor was taken somewhere else since the last key. */
    private var moved = false
    private var lastKeyAt = 0L
    /** The last word written that the next word may still change (ca/că, their/there). */
    private class Pending(val prev: String?, val word: String)
    private var pending: Pending? = null
    private var viewWasHidden = true
    /** Non-null while the keys type into the emoji search instead of the app. */
    private var emojiSearch: String? = null
    /** The number pad this field opens with, and whether the user left it for the letters (the bar's ABC and Numpad). */
    @Volatile private var fieldPad: Mode? = null
    @Volatile private var padLeft = false
    /** The emoji suggestions of the word just replaced by one of them: they stay on the bar for more taps. */
    private var stickyEmoji: List<String>? = null
    /** The word just picked from the bar: the space after it is written when the next word starts, so punctuation sits right against it. */
    private var phantom: String? = null
    /** The word just added to the dictionary from the bar: shown there as added until the text moves on. */
    private var justAdded: String? = null
    private var shownSearch: String? = null
    /** The clipboard text taken off the bar with its × (kept as a hash, across restarts): back when something new is copied. */
    private var dismissedClip: String?
        get() = getSharedPreferences("keys", MODE_PRIVATE).getString("clip_dismissed", null)
        set(v) { getSharedPreferences("keys", MODE_PRIVATE).edit().putString("clip_dismissed", v).apply() }
    private val clipboard by lazy { getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager }
    /** The clipboard as last read: read again only when it changes or a field opens, never at every key. */
    private var clipText: String? = null
    private var clipSensitive = false
    private var clipKnown = false
    private val onClipChange = android.content.ClipboardManager.OnPrimaryClipChangedListener {
        work.post {
            dismissedClip = null
            clipKnown = false
            if (viewReady) updateBar()
        }
    }

    /** The word suggestions are worked out here, off the keys' thread: a key never waits for the dictionary. */
    private val words = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "keys-words").apply { isDaemon = true } }
    /** Counts the bars asked for: an answer for an older one is dropped. */
    @Volatile private var barGen = 0
    /**
     * The letters likely to come next (the keys' invisible targets) follow the key presses: each press is counted on the keys'
     * thread, the text thread notes the last press it has written, and only the answer for the latest press reaches the keys.
     */
    @Volatile private var pressSeq = 0
    @Volatile private var textSeq = 0
    private val letterLock = Any()
    /** The shift was tapped after the last character (keys' thread only). */
    private var shiftByHand = false
    private var barQueued = false
    /** The keys' thread: it takes the touches and draws what the finger does, and nothing else. */
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    /**
     * Everything else runs here, one task after another: the text written to the app, autocorrect, what the bar shows, the
     * clipboard. A key hands its character over and is free for the next touch at once.
     */
    private val workThread = android.os.HandlerThread("keys-text").apply { start() }
    private val work = android.os.Handler(workThread.looper)
    /** The keys are on screen (set on the keys' thread, read on the text thread). */
    @Volatile private var viewReady = false
    /** The emoji panel is open (set on the keys' thread, read on the text thread). */
    @Volatile private var panelOpen = false
    private val barNow = Runnable { barQueued = false; buildBar() }
    /** The text around the cursor, kept by the keyboard itself: a key never waits for the app to answer. */
    private val around = Around()
    /** True once the bar was built after the last edit: the editor confirming that edit needs no new bar. */
    private var barFresh = false

    /** Settings changed while the keyboard is up (size, offset sliders) apply right away. */
    private val onPrefChange = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "size" || key == "offset") applyLayoutPrefs()
        // languages ticked while the keyboard is up: their words are loaded now, not at the next field
        if (key == "langs") Dictionary.ensureLoaded(this, prefs.langs)
        if (key == "learned") rebuildLearned()
        if (key == "longpress" && ::kb.isInitialized) kb.longPressMs = prefs.longPressMs.toLong()
        if (key == "preview" && ::kb.isInitialized) kb.previewLingerMs = prefs.previewMs.toLong()
        if (key == "balloon" && ::kb.isInitialized) kb.balloonPercent = prefs.balloonPercent
        if (key == "balloon_on" && ::kb.isInitialized) kb.balloonOn = prefs.balloonOn
    }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        feedback = Feedback(this, prefs)
        d = resources.displayMetrics.density
        getSharedPreferences("keys", MODE_PRIVATE).registerOnSharedPreferenceChangeListener(onPrefChange)
        runCatching { clipboard.addPrimaryClipChangedListener(onClipChange) }
        Codes.listener = { c -> work.post { fillCode(c) } }
        rebuildLearned()
    }

    private fun rebuildLearned() {
        val list = prefs.learned
        words.execute { Learned.rebuild(this, list) }
    }

    /** The fix for [w]: a slip on one of the user's own words first, when [w] is not a word itself; else the dictionary's. */
    private fun chooseFix(prev: String?, w: String, next: String?): String? {
        if (!Dictionary.contains(w)) Learned.fix(w)?.let { return it }
        return Dictionary.choose(prev, w, next)
    }

    private fun used(word: String) {
        if (word.lowercase() in prefs.learned) words.execute { Learned.bump(word) }
    }

    override fun onDestroy() {
        if (Codes.listener != null) Codes.listener = null
        main.removeCallbacksAndMessages(null)
        barGen++
        getSharedPreferences("keys", MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(onPrefChange)
        runCatching { clipboard.removePrimaryClipChangedListener(onClipChange) }
        feedback.release()
        work.removeCallbacksAndMessages(null)
        workThread.quitSafely()
        // the system closes the open field in here, which saves the user's words: their thread ends after it
        super.onDestroy()
        words.execute { Learned.save(this) }
        words.shutdown()
    }

    private fun applyLayoutPrefs() {
        if (!::kb.isInitialized) return
        kb.sizePercent = prefs.sizePercent
        applyBottomSpace()
        val panel = emojiPanel
        if (panel != null) {
            val open = panel.visibility == View.VISIBLE
            content.removeView(panel)
            emojiPanel = null
            if (open) showEmoji()
        }
    }

    // never the system's whole-screen text box: in landscape the keys float over the app, which stays in view
    override fun onEvaluateFullscreenMode(): Boolean = false

    private fun landscape() = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    private fun large() = resources.configuration.smallestScreenWidthDp >= LARGE_DP
    /**
     * A phone in landscape: the keys float over the app in a smaller panel the finger can move. A large screen has them in
     * the shape chosen on the dock's switch, its own in landscape and in portrait: whole, split in two halves, floating.
     */
    private fun floats(): Boolean = if (large()) prefs.shape(landscape()) == Shape.FLOATING else landscape()
    private fun place(): Prefs.Float = if (large()) prefs.largeFloat(landscape()) else prefs.phoneFloat
    private fun floatKeyDp(): Float = if (large()) FLOAT_KEY_LARGE_DP else FLOAT_KEY_DP
    private var floating = false
    private var host: FloatHost? = null

    // the floating keyboard's window covers the screen, see-through; only the panel takes touches
    override fun onConfigureWindow(win: android.view.Window, isFullscreen: Boolean, isCandidatesOnly: Boolean) {
        super.onConfigureWindow(win, isFullscreen, isCandidatesOnly)
        if (floats()) win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    /** Another [shape] chosen on a large screen: the keyboard is built anew in it, on the same field. */
    private fun changeShape(shape: Shape) {
        val info = currentInputEditorInfo ?: return
        if (shape == prefs.shape(landscape())) return
        prefs.keepShape(landscape(), shape)
        kb.dismissPopups()
        hideEmoji()
        work.post { if (emojiSearch != null) endEmojiSearch() }
        window?.window?.let { onConfigureWindow(it, false, false) }
        setInputView(onCreateInputView())
        onStartInputView(info, true)
    }

    override fun onComputeInsets(outInsets: InputMethodService.Insets) {
        super.onComputeInsets(outInsets)
        if (!floating || host == null || !::root.isInitialized) return
        val h = window?.window?.decorView?.height ?: return
        // the app is neither pushed up nor covered by the window: only the keys themselves take touches
        outInsets.contentTopInsets = h
        outInsets.visibleTopInsets = h
        outInsets.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_REGION
        root.getLocationInWindow(loc)
        outInsets.touchableRegion.set(loc[0], loc[1], loc[0] + root.width, loc[1] + root.height)
    }

    override fun onCreateInputView(): View {
        viewReady = false
        work.post { work.removeCallbacks(barNow); barQueued = false }
        barGen++
        floating = floats()
        floatScale = place().scale / 1000f
        kb = KeyboardView(this).apply {
            listener = this@KeysService; sizePercent = prefs.sizePercent
            halves = large() && prefs.shape(landscape()) == Shape.SPLIT
            baseKeyDp = if (floating) floatKeyDp() * floatScale else 48f
        }
        feedback.view = kb
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        glass = Glass.silver(d)

        // the bar draws itself: a chip's action goes to the text thread; a bar with more than fits scrolls sideways under the
        // finger, one that fits hands its empty space to the keys
        bar = BarView(this, kb.colorKey, kb.colorSpecial, kb.colorText, glass)
        bar.run = { a -> work.post(a) }
        bar.tapSound = { feedback.key(Feedback.Kind.STANDARD) }
        bar.forward = { e -> forwardToKeys(bar, e) }
        // the autofill suggestions take the bar's place while there are any, as in Gboard
        val barBox = FrameLayout(this)
        barBox.addView(bar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        inline = InlineStrip(this).also {
            barBox.addView(it, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        root.addView(barBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (BAR_DP * d).roundToInt()))

        content = FrameLayout(this)
        content.addView(kb, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        if (floating) return floatingView()

        // under the keys: the strip over the gesture bar, the keyboard's own buttons in its corners beside the gesture line
        val strip = dock()
        root.addView(strip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (40 * d).roundToInt()))
        spacer = strip
        emojiPanel = null
        panelOpen = false
        viewReady = true
        root.viewTreeObserver.addOnGlobalLayoutListener {
            hideSystemImeBar()
            // the system's bars can change while the keyboard lives (gestures to buttons, a turned tablet)
            applyBottomSpace()
            // the keys are kept from the side edge gestures; the strip over the gesture bar stays the system's
            Bars.keepBackOff(root, android.graphics.Rect(0, 0, root.width, if (floating) root.height else spacer.top))
        }
        // rounded at the top as the iOS keyboard, and at the bottom as the screen's own corners: the box blends into the phone
        val t = TOP_CORNER_DP * d
        val b = screenCorner().coerceAtLeast(t)
        root.background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadii = floatArrayOf(t, t, t, t, b, b, b, b); setColor(kb.colorBg)
        }
        root.clipToOutline = true
        host = null
        return root
    }

    /** The floating keyboard's size against its smallest (1 = the smallest). */
    private var floatScale = 1f

    /**
     * The [corner] dragged by [dx], [dy]: outwards makes the keyboard bigger, inwards smaller, never smaller than it
     * starts nor bigger than the screen holds. Width and key height grow together; the opposite corner stays put.
     */
    private fun resizeFloating(h: FloatHost, corner: Int, dx: Float, dy: Float) {
        val w0 = h.smallestWidth()
        if (w0 <= 0f) return
        // the larger of the two pulls, measured against the smallest keyboard's width and height
        val left = corner == Corner.TOP_LEFT || corner == Corner.BOTTOM_LEFT
        val top = corner == Corner.TOP_LEFT || corner == Corner.TOP_RIGHT
        val byX = (if (left) -dx else dx) / w0
        val byY = (if (top) -dy else dy) / (root.height / floatScale).coerceAtLeast(1f)
        val next = (floatScale + if (kotlin.math.abs(byX) >= kotlin.math.abs(byY)) byX else byY).coerceIn(1f, h.largestScale(floatScale))
        if (next == floatScale) return
        floatScale = next
        h.scale = next
        kb.baseKeyDp = floatKeyDp() * next
        h.holdCorner(corner)
    }

    /** The dock under the keys: emoji at the far left (held, the settings cog and the Opensolr logo rise over it), hide at the far right. */
    private fun dock(sideRoom: Float = 0f): DockView = DockView(this,
        onEmoji = { toggleEmoji() },
        onSettings = {
            feedback.key(Feedback.Kind.STANDARD)
            startActivity(android.content.Intent(this, SettingsActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        },
        onOpensolr = {
            feedback.key(Feedback.Kind.STANDARD)
            Outside.web(this, "https://opensolr.com")
        },
        onHide = { requestHideSelf(0) },
        onDown = { feedback.key(Feedback.Kind.STANDARD) },
        longPressMs = { prefs.longPressMs.toLong() },
        forward = { v, e -> forwardToKeys(v, e) },
        sideRoom = sideRoom,
        shape = if (large()) prefs.shape(landscape()) else null,
        onShape = { changeShape(it) }
    ).apply { bandTop = if (sideRoom > 0f) DOCK_TOP_DP * d else 0f; corner = screenCorner() }

    /** The radius of the screen's bottom corners, as the phone reports it (0 where it does not). */
    private fun screenCorner(): Float {
        if (android.os.Build.VERSION.SDK_INT < 31) return 0f
        val display = (getSystemService(DISPLAY_SERVICE) as android.hardware.display.DisplayManager).getDisplay(android.view.Display.DEFAULT_DISPLAY) ?: return 0f
        return display.getRoundedCorner(android.view.RoundedCorner.POSITION_BOTTOM_LEFT)?.radius?.toFloat() ?: 0f
    }

    /**
     * Landscape: the keys float over the app in a rounded panel: a grip on top to move it by, the emoji and hide buttons
     * under the keys as in portrait; the app shows all around it.
     */
    private fun floatingView(): View {
        val h = FloatHost(this, root, place(), if (large()) { _ -> FloatHost.LARGE_DP * d } else { w -> w * FloatHost.PHONE_SHARE })
        h.scale = floatScale
        // a discreet rounded line in the bottom left corner, along the panel's own curve, like the grip: pulled, it resizes
        h.radius = FLOAT_CORNER_DP * d
        h.markColor = kb.colorSpecial
        h.markPressed = kb.colorText
        h.onResize = { corner, dx, dy -> resizeFloating(h, corner, dx, dy) }
        h.onResized = { h.keep() }
        h.onGrab = { feedback.key(Feedback.Kind.STANDARD) }
        root.addView(GripView(this, kb.colorSpecial, { dx, dy -> h.moveBy(dx, dy) }, { h.keep() }),
            0, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (GripView.HEIGHT * d).roundToInt()))
        // under the keys: the dock of the keyboard's own buttons, the emoji button clear of the resize line
        val strip = dock(FLOAT_SIDE_DP)
        // the keyboard grown by a little at each side and at the bottom: the line fits round the emoji button, which keeps
        // its place against the keys
        h.extraWidth = 2 * FLOAT_SIDE_DP * d
        content.layoutParams = (content.layoutParams as LinearLayout.LayoutParams).apply {
            leftMargin = (FLOAT_SIDE_DP * d).roundToInt(); rightMargin = (FLOAT_SIDE_DP * d).roundToInt()
        }
        root.addView(strip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (FLOAT_STRIP_DP * d).roundToInt()))
        spacer = strip
        emojiPanel = null
        panelOpen = false
        viewReady = true
        root.background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = FLOAT_CORNER_DP * d; setColor(kb.colorBg) }
        root.clipToOutline = true
        root.elevation = 10 * d
        root.viewTreeObserver.addOnGlobalLayoutListener {
            hideSystemImeBar()
            Bars.keepBackOff(root, android.graphics.Rect(0, 0, root.width, root.height))
        }
        host = h
        return h
    }

    private val loc = IntArray(2); private val kbLoc = IntArray(2)

    /** A touch beside the keys (bar above, strip below) is handed to the nearest key. */
    private fun forwardToKeys(from: View, e: android.view.MotionEvent): Boolean {
        if (kb.visibility != View.VISIBLE) return false
        // only the strip's top, right under the keys, reaches them; lower down a touch does nothing
        if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) stripLow = from !== bar && e.y > 6 * d
        if (stripLow) return true
        from.getLocationInWindow(loc); kb.getLocationInWindow(kbLoc)
        val copy = android.view.MotionEvent.obtain(e)
        copy.offsetLocation((loc[0] - kbLoc[0]).toFloat(), (loc[1] - kbLoc[1]).toFloat())
        kb.dispatchTouchEvent(copy)
        copy.recycle()
        return true
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        Dictionary.ensureLoaded(this, prefs.langs)
        Emoji.ensureLoaded(this)
        kb.sizePercent = prefs.sizePercent
        kb.longPressMs = prefs.longPressMs.toLong()
        kb.previewLingerMs = prefs.previewMs.toLong()
        kb.balloonPercent = prefs.balloonPercent
        kb.balloonOn = prefs.balloonOn
        applyBottomSpace()
        root.post { applyBottomSpace(); hideSystemImeBar() }
        // a restart (same field, re-laid out) keeps the emoji panel or search open
        val fresh = !restarting || viewWasHidden
        if (fresh) hideEmoji()
        viewWasHidden = false

        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        val numeric = cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE || cls == InputType.TYPE_CLASS_DATETIME
        // Number fields get a pad that fits them; a numeric password is a PIN
        val numFlags = info.inputType and (InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val page = when {
            cls == InputType.TYPE_CLASS_PHONE -> Mode.PHONE
            cls == InputType.TYPE_CLASS_DATETIME -> Mode.DATETIME
            cls == InputType.TYPE_CLASS_NUMBER && numFlags != 0 -> Mode.DIGITS
            cls == InputType.TYPE_CLASS_NUMBER -> Mode.PIN
            else -> Mode.LETTERS
        }
        // a field's pad left for the letters stays left while the app only restarts the same field
        fieldPad = page.takeIf { it.pad }
        if (!restarting || fieldPad == null) padLeft = false
        if (!padLeft) kb.mode = page
        val password = variation == InputType.TYPE_TEXT_VARIATION_PASSWORD || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD || variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        val plainUri = variation == InputType.TYPE_TEXT_VARIATION_URI || variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
        val correct = !numeric && !password && !plainUri && (info.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) == 0 && prefs.langs.isNotEmpty()
        val caps = info.inputType and (InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)

        val action = info.imeOptions and EditorInfo.IME_MASK_ACTION
        val noEnter = (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        kb.enterLabel = when {
            noEnter -> getString(R.string.s_return)
            action == EditorInfo.IME_ACTION_SEARCH -> "search"
            action == EditorInfo.IME_ACTION_GO -> "go"
            action == EditorInfo.IME_ACTION_SEND -> "send"
            action == EditorInfo.IME_ACTION_NEXT -> "next"
            action == EditorInfo.IME_ACTION_DONE -> "done"
            else -> getString(R.string.s_return)
        }
        if (!restarting) { kb.shift = KeyboardView.Shift.OFF; shiftByHand = false }
        val seq = pressSeq
        val started = inputStarted
        inputStarted = false
        work.post { textSeq = seq; startField(info, started, restarting, fresh, correct, caps) }
    }

    /** The field started (or started again) since the keys were last shown: its EditorInfo holds its text as it is now. */
    @Volatile private var inputStarted = false

    override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        inputStarted = true
    }

    /**
     * A field opens (on the text thread): its text, its rules, a clean slate for what the keyboard remembers of the last one.
     * [started] false: the keys shown again on a field that stayed open, whose text the app may have changed meanwhile.
     */
    private fun startField(info: EditorInfo, started: Boolean, restarting: Boolean, fresh: Boolean, correct: Boolean, caps: Int) {
        clipKnown = false
        if (started) {
            // the same field started again empty (a chat after its send button): the text went out
            if (restarting && android.os.Build.VERSION.SDK_INT >= 30 &&
                info.getInitialTextBeforeCursor(1, 0)?.isEmpty() == true && info.getInitialTextAfterCursor(1, 0)?.isEmpty() == true
            ) textWent()
            around.reset(info)
        } else {
            val ic = currentInputConnection
            if (ic != null) around.reread(ic) else around.forget()
        }
        if (fresh) { emojiSearch = null; stickyEmoji = null }
        autocorrect = correct
        capsFlags = caps
        lastCorrection = null; rejectedWord = null; pending = null; phantom = null
        if (!restarting) { undo = null; recent.clear(); takenBack.clear(); unknown.clear(); byHand = false; left = null; moved = false }
        updateShift()
        updateBar()
        // a code that came in the last minutes goes into a code field the moment it opens
        Codes.fresh()?.let { c -> fillCode(c) }
        CodeListener.wake(this)
    }

    /**
     * A login code caught from a message: typed into the field that is open when it is an empty code field (digits only,
     * or a field whose hint says code / PIN / OTP), then confirmed the way the field's own Enter key would.
     */
    private fun fillCode(code: String) {
        if (!prefs.codes || !prefs.codesFill) return
        val info = currentInputEditorInfo ?: return
        val ic = currentInputConnection ?: return
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        val digitsOnly = cls == InputType.TYPE_CLASS_NUMBER && (info.inputType and (InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL)) == 0
        val hint = listOfNotNull(info.hintText, info.label).joinToString(" ")
        val saysCode = Regex("(code|cod\\b|codul|otp|\\bpin\\b|verif|passcode|código|codice|验证码|認証)", RegexOption.IGNORE_CASE).containsMatchIn(hint)
        if (!digitsOnly && !saysCode) return
        if (cls == InputType.TYPE_CLASS_NUMBER && !code.all { it.isDigit() }) return
        // whatever the code field holds (an older code, a half-typed one) gives way to the new code
        val before = ic.getTextBeforeCursor(64, 0)?.toString() ?: ""
        val after = ic.getTextAfterCursor(64, 0)?.toString() ?: ""
        val there = before + after
        if (there == code) return
        Codes.used()
        ic.beginBatchEdit()
        if (there.isNotEmpty()) erase(ic, before.length, after.length)
        write(ic, code)
        ic.endBatchEdit()
        val action = info.imeOptions and EditorInfo.IME_MASK_ACTION
        if ((info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) == 0 && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic.performEditorAction(action)
            around.forget()
        }
        afterChar()
    }

    /** The system draws its own back/switcher strip inside our window; we draw our own hide key instead. */
    private fun hideSystemImeBar() {
        val decor = window?.window?.decorView as? ViewGroup ?: return
        for (i in 0 until decor.childCount) {
            val v = decor.getChildAt(i)
            // the system's own bar, and the dark band some phones paint under the gesture bar (Samsung, unfolded), go: the strip is ours
            if (v !== root.parent && (v.javaClass.name.contains("NavigationBar") || v.id == android.R.id.navigationBarBackground)) v.visibility = View.GONE
        }
    }

    /**
     * The strip under the keys: the gesture bar's own height, never lower than its buttons need, plus the user's offset.
     * Over a system bar that takes the touches itself (navigation with buttons, a tablet's taskbar) it stands above the bar.
     */
    private fun applyBottomSpace() {
        val insets = window?.window?.decorView?.rootWindowInsets
        val inset = Bars.bottom(insets)
        val taken = Bars.buttons(insets)
        // docked, the emoji and hide buttons stand in the gesture bar's strip and the keys right over it; the user's offset
        // lifts both (floating, the keys are away from the gesture bar)
        val lift = (prefs.bottomOffsetDp * d).roundToInt() + taken
        val h = if (floating) (FLOAT_STRIP_DP * d).roundToInt() else max(inset - taken, (DockView.LOW_MIN * d).roundToInt()) + lift
        if (!floating && spacer.lift != lift.toFloat()) { spacer.lift = lift.toFloat(); spacer.invalidate() }
        if (spacer.layoutParams.height != h) {
            spacer.layoutParams = spacer.layoutParams.apply { height = h }
            spacer.requestLayout()
        }
    }

    /**
     * The keyboard shows the autofill suggestions in its own bar (Android 11 and later): the autofill service (Google's,
     * a password manager) then sends them here instead of showing its list under the field.
     */
    @android.annotation.TargetApi(30)
    override fun onCreateInlineSuggestionsRequest(uiExtras: android.os.Bundle): android.view.inputmethod.InlineSuggestionsRequest {
        val d = resources.displayMetrics.density
        val h = (INLINE_CHIP_DP * d).roundToInt()
        val pad = (10 * d).roundToInt()
        val style = androidx.autofill.inline.v1.InlineSuggestionUi.newStyleBuilder()
            .setChipStyle(androidx.autofill.inline.common.ViewStyle.Builder()
                .setBackground(android.graphics.drawable.Icon.createWithResource(this, R.drawable.inline_chip))
                .setPadding(pad, 0, pad, 0).build())
            .setTitleStyle(androidx.autofill.inline.common.TextViewStyle.Builder()
                .setTextColor(android.graphics.Color.BLACK).setTextSize(15f).build())
            .setSubtitleStyle(androidx.autofill.inline.common.TextViewStyle.Builder()
                .setTextColor(android.graphics.Color.parseColor("#5F6368")).setTextSize(13f).build())
            .setStartIconStyle(androidx.autofill.inline.common.ImageViewStyle.Builder()
                .setLayoutMargin(0, 0, (6 * d).roundToInt(), 0).build())
            .build()
        val styles = androidx.autofill.inline.UiVersions.newStylesBuilder().addStyle(style).build()
        val spec = android.widget.inline.InlinePresentationSpec.Builder(
            android.util.Size((48 * d).roundToInt(), h), android.util.Size(resources.displayMetrics.widthPixels, h)
        ).setStyle(styles).build()
        return android.view.inputmethod.InlineSuggestionsRequest.Builder(listOf(spec))
            .setMaxSuggestionCount(android.view.inputmethod.InlineSuggestionsRequest.SUGGESTION_COUNT_UNLIMITED)
            .build()
    }

    @android.annotation.TargetApi(30)
    override fun onInlineSuggestionsResponse(response: android.view.inputmethod.InlineSuggestionsResponse): Boolean {
        val strip = inline ?: return false
        val list = response.inlineSuggestions
        val gen = ++inlineGen
        if (list.isEmpty()) { showInline(emptyList()); return true }
        // each chip is drawn by the service, a little later: shown all together, in their order, once all are ready
        val views = arrayOfNulls<View>(list.size)
        var left = list.size
        val size = android.util.Size(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        list.forEachIndexed { i, s ->
            s.inflate(this, size, mainExecutor) { v ->
                // the service's drawing goes over the keyboard's own window, not under it (where the bar would hide it)
                v?.setZOrderedOnTop(true)
                views[i] = v
                if (--left == 0 && gen == inlineGen && strip === inline) {
                    showInline(list.indices.mapNotNull { k -> views[k]?.let { it to list[k].info.isPinned } })
                }
            }
        }
        return true
    }

    private fun showInline(chips: List<Pair<View, Boolean>>) {
        inline?.show(chips)
        if (::bar.isInitialized) bar.quiet = chips.isNotEmpty()
    }

    override fun onFinishInput() {
        // the field closes (sent, or left with its text in it): the words kept in it are learned
        work.post { textWent() }
        super.onFinishInput()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        viewWasHidden = true
        inlineGen++
        showInline(emptyList())
        if (::kb.isInitialized) kb.dismissPopups()
        words.execute { Learned.save(this) }
        super.onFinishInputView(finishingInput)
    }

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        // the editor can report its cursor before the keyboard view exists
        if (!::kb.isInitialized) return
        work.post { selectionMoved(oldSelStart, oldSelEnd, newSelStart, newSelEnd) }
    }

    private fun selectionMoved(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int) {
        val back = undo?.takeIf { it.inside }
        // the cursor moved by itself or by a tap elsewhere: the word being taken back is left as it is
        if (undo != null && SystemClock.uptimeMillis() - lastKeyAt > 300 && (newSelStart != oldSelStart || newSelEnd != oldSelEnd)) undo = null
        // the cursor jumped to the start by the app's hand: the field may have been emptied (a chat's send button)
        val toStart = newSelEnd == 0 && oldSelEnd > 0
        val text = if (toStart) around.whole() else null
        val last = if (toStart) wordAtCursor() else ""
        val changed = if (byHand) wordAtCursor() else ""
        val ours = around.onSelection(newSelStart, newSelEnd)
        if (!ours) { main.post { shiftByHand = false }; moved = true; byHand = false; if (changed.isNotEmpty()) left = Left(changed, back) }
        if (toStart && !ours) {
            val ic = currentInputConnection
            if (ic != null && ic.getTextAfterCursor(1, 0)?.isEmpty() == true) { noteUnknown(last); learnKept(text) }
        }
        // the editor confirming the keyboard's own edit: the shift and the bar were already made for it
        if (ours && barFresh) return
        updateShift()
        updateBar()
    }

    private fun remember(typed: String, fixed: String) {
        recent.addLast(typed to fixed)
        if (recent.size > 32) recent.removeFirst()
    }

    /** The word [w] now stands where a correction was taken back: kept as typed when autocorrect would change it again. */
    private fun settle(u: Undo, prev: String?, w: String) {
        if (w.isEmpty() && !u.inside) return
        val lw = w.lowercase()
        if (u.learnedNow && lw != u.typed.lowercase()) prefs.forget(u.typed)
        if (lw.isEmpty() || lw == u.fixed.lowercase() || lw in prefs.learned) return
        if (lw in takenBack || chooseFix(prev, w, null) != null || Dictionary.isAmbiguous(w)) prefs.learn(w) else learnUnknown(w)
    }

    /** The word around the cursor in the keyboard's copy of the text (empty in the emoji search or with a selection). */
    private fun wordAtCursor(): String {
        if (emojiSearch != null || around.selected || !around.current) return ""
        return wordAtEnd(around.before(48)) + wordAtStart(around.after(48))
    }

    /** [w], changed by hand, becomes one of the user's words when no dictionary knows it. */
    private fun learnUnknown(w: String) {
        if (!autocorrect || w.length < 2 || w.startsWith(":")) return
        val lw = w.lowercase()
        if (lw in prefs.learned || Dictionary.knows(lw)) return
        unknown.remove(lw)
        prefs.learn(lw)
    }

    /** The writing goes on away from the word changed by hand: it stands as it was left, and is kept as one written there would be. */
    private fun learnLeft(ic: InputConnection) {
        val l = left ?: return
        left = null
        if (!autocorrect || !around.ensure(ic)) return
        // the cursor only moved inside that word, or came back to it
        if (wordAtCursor() == l.word) { byHand = true; undo = undo ?: l.undo; return }
        if (around.whole()?.let { hasWord(it, l.word.lowercase()) } == false) return
        if (l.undo != null) settle(l.undo, null, l.word) else learnUnknown(l.word)
    }

    /** [w] is tracked when no dictionary knows it and it is not one of the user's words yet. */
    private fun noteUnknown(w: String) {
        if (!autocorrect || w.isEmpty() || w.startsWith(":")) return
        val lw = w.lowercase()
        if (lw in prefs.learned || Dictionary.knows(lw)) return
        unknown.add(lw)
        if (unknown.size > MAX_UNKNOWN) unknown.remove(unknown.first())
    }

    /**
     * The text went out (Enter, the app emptied or restarted the field, the field closed): the unknown words written in it
     * and still there are learned. [text] is the whole field when the keyboard holds all of it; else the words deleted with
     * the keys are already off the list.
     */
    private fun learnKept(text: String?) {
        if (unknown.isEmpty()) return
        val keep = if (text == null) unknown.toList() else unknown.filter { hasWord(text, it) }
        unknown.clear()
        if (keep.isNotEmpty()) prefs.learn(keep)
    }

    private fun textWent() {
        left?.let { noteUnknown(it.word) }
        left = null; byHand = false
        noteUnknown(wordAtCursor())
        learnKept(around.whole())
    }

    /** True when [lw] stands in [text] as a whole word, in any case. */
    private fun hasWord(text: String, lw: String): Boolean {
        var i = text.indexOf(lw, ignoreCase = true)
        while (i >= 0) {
            val e = i + lw.length
            val startOk = i == 0 || !(text[i - 1].isLetter() || text[i - 1] == '\'')
            val endOk = e == text.length || !(text[e].isLetter() || text[e] == '\'')
            if (startOk && endOk) return true
            i = text.indexOf(lw, i + 1, ignoreCase = true)
        }
        return false
    }

    /** The words in [text] (letters and apostrophes), lowercase. */
    private fun wordsIn(text: CharSequence): List<String> =
        Regex("[\\p{L}']+").findAll(text).map { it.value.lowercase() }.toList()

    // ---- keys ----

    override fun onPressed(key: Key) {
        feedback.key(
            when (key.type) {
                KType.DELETE -> Feedback.Kind.DELETE
                KType.SPACE -> Feedback.Kind.SPACE
                KType.ENTER -> Feedback.Kind.RETURN
                else -> Feedback.Kind.STANDARD
            }
        )
        if (key.type == KType.SHIFT || key.type == KType.MODE || key.type == KType.EMOJI) return
        // the letters likely after this one are worked out the moment it is pressed; until they are ready the next touch
        // is read by the keys' squares alone, never by the letters that were likely before this one
        val seq = synchronized(letterLock) { kb.nextLetter = null; ++pressSeq }
        val ch = key.text.takeIf { key.type == KType.CHAR && kb.mode == Mode.LETTERS && it.length == 1 && it[0].isLetter() }
        if (ch == null) offerLetters(seq, null) else work.post { lettersAfter(ch, seq) }
    }

    override fun onDropped(key: Key) {
        // a press that typed nothing: the targets go back to the text as it is
        val seq = pressSeq
        work.post { textSeq = seq; updateBar() }
    }

    /** The keys' targets for the touch after [seq], unless a newer press came meanwhile. */
    private fun offerLetters(seq: Int, v: FloatArray?) {
        synchronized(letterLock) { if (seq == pressSeq) kb.nextLetter = v }
    }

    /** On the text thread: the letters likely after the word at the cursor with [ch] added (the key just pressed). */
    private fun lettersAfter(ch: String, seq: Int) {
        if (seq != pressSeq) return
        val ic = currentInputConnection
        val word = when {
            emojiSearch != null || ic == null || !around.ensure(ic) || around.selected -> null
            wordAtStart(around.after(48)).isNotEmpty() -> null
            else -> {
                val before = around.before(96)
                // after a word picked from the bar this letter starts a new word
                val done = phantom
                if (done != null && before.endsWith(done)) "" else wordAtEnd(before)
            }
        }
        offerLetters(seq, word?.let { Dictionary.nextLetters(it + ch) })
    }

    override fun onRepeat(key: Key) = feedback.tick()

    override fun onKey(key: Key, text: String?) {
        when (key.type) {
            // the keys' own business stays on the keys' thread: pages and the emoji panel
            KType.SHIFT -> shiftByHand = true
            KType.MODE -> kb.mode = when (key.label) { "123" -> Mode.NUMBERS; "#+=" -> Mode.SYMBOLS; else -> Mode.LETTERS }
            KType.EMOJI -> { showEmoji(); work.post { if (emojiSearch != null) { endEmojiSearch(); updateBar() } } }
            else -> {
                shiftByHand = false
                // a one-time shift is used up by the character it capitalized
                if (key.type != KType.DELETE && kb.shift == KeyboardView.Shift.ON) kb.shift = KeyboardView.Shift.OFF
                val ic = currentInputConnection ?: return
                val seq = pressSeq
                work.post { typed(ic, key, text); textSeq = seq }
            }
        }
    }

    /** A key's character written into the app, on the text thread. */
    private fun typed(ic: InputConnection, key: Key, text: String?) {
        lastKeyAt = SystemClock.uptimeMillis()
        if (key.type != KType.DELETE) stickyEmoji = null
        val q = emojiSearch
        if (q != null) {
            when (key.type) {
                KType.CHAR -> emojiSearch = q + (text ?: "")
                KType.SPACE -> emojiSearch = "$q "
                KType.DELETE -> emojiSearch = q.dropLast(1)
                KType.ENTER -> { emojiSearch = null; updateShift() }
                else -> {}
            }
            updateBar()
            return
        }
        // a word picked from the bar is final: no correction on it, and its space comes with the next word
        val picked = phantom?.let { around.ensure(ic) && around.before(it.length) == it } == true
        phantom = null
        learnLeft(ic)
        when (key.type) {
            KType.CHAR -> {
                val t = text ?: return
                // letters put into a word that was already there
                if (t[0].isLetterOrDigit() && (around.selected || moved && currentWord(ic).isNotEmpty() || wordAfter(ic).isNotEmpty())) byHand = true
                moved = false
                undo?.let { u ->
                    // a new word after the one taken back: that one stands as it is; letters inside it edit it
                    if (!u.inside && t[0].isLetterOrDigit() && currentWord(ic).isEmpty()) undo = null
                    else if (t[0].isLetterOrDigit()) u.inside = true
                }
                if (picked) { if (t[0].isLetterOrDigit()) write(ic, " ") }
                else if (t.length == 1 && t[0] in ".,!?;:)") applyCorrection(ic)
                write(ic, t)
                afterChar()
            }
            KType.SPACE -> {
                val now = SystemClock.uptimeMillis()
                val before = if (around.ensure(ic)) around.before(2) else ""
                if (now - lastSpaceAt < 500 && before.length == 2 && before[1] == ' ' && before[0].isLetterOrDigit()) {
                    erase(ic, 1, 0)
                    write(ic, ". ")
                    lastSpaceAt = 0
                } else {
                    if (!picked) applyCorrection(ic)
                    write(ic, " ")
                    lastSpaceAt = now
                }
                afterChar()
            }
            KType.ENTER -> {
                if (!picked) applyCorrection(ic)
                // sent, or a line done: the unknown words kept in the text are learned
                if (around.ensure(ic)) textWent()
                val info = currentInputEditorInfo
                val action = info.imeOptions and EditorInfo.IME_MASK_ACTION
                if ((info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) == 0 && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
                    ic.performEditorAction(action)
                    around.forget()
                } else {
                    write(ic, "\n")
                }
                afterChar()
            }
            KType.DELETE -> {
                val lc = lastCorrection
                if (lc != null) {
                    val before = if (around.ensure(ic, lc.second.length + 1)) around.before(lc.second.length + 1) else ""
                    if (before.length == lc.second.length + 1 && before.startsWith(lc.second)) {
                        erase(ic, before.length, 0)
                        write(ic, lc.first + before.last())
                        rejectedWord = lc.first
                        takenBack.add(lc.first.lowercase())
                        // the word as typed is wanted: kept from now on, unless it is then rewritten
                        val had = lc.first.lowercase() in prefs.learned
                        prefs.learn(lc.first)
                        undo = Undo(lc.first, lc.second, !had, false)
                        recent.remove(lc)
                        lastCorrection = null
                        pending = null
                        updateShift(); updateBar()
                        return
                    }
                }
                lastCorrection = null
                moved = false
                val sel = if (around.selected) ic.getSelectedText(0) else null
                if (sel.isNullOrEmpty()) {
                    val w = currentWord(ic)
                    val u = undo
                    // a letter of the word goes; a space deleted only brings the cursor to the word before it
                    byHand = w.isNotEmpty()
                    // a word being deleted is no longer kept as written
                    if (w.isNotEmpty()) unknown.remove((w + wordAfter(ic)).lowercase())
                    if (u != null) {
                        if (w.isNotEmpty()) u.inside = true
                        // the whole word is gone and the delete goes on into the text before it
                        else if (u.inside) { settle(u, null, ""); undo = null }
                    } else if (w.isNotEmpty()) {
                        // deleting back into a word autocorrect wrote: whatever is written there instead is kept
                        val whole = w + wordAfter(ic)
                        recent.lastOrNull { it.second == whole }?.let { c ->
                            recent.remove(c); takenBack.add(c.first.lowercase()); undo = Undo(c.first, c.second, false, true)
                        }
                    }
                } else {
                    // a selection deleted: its words are no longer kept, and the corrections in it are taken back
                    val gone = wordsIn(sel).toHashSet()
                    unknown.removeAll(gone)
                    for (c in recent) if (c.second.lowercase() in gone) takenBack.add(c.first.lowercase())
                }
                if (!sel.isNullOrEmpty()) { write(ic, ""); byHand = sel[0].isLetter() || wordAtCursor().isEmpty() }
                else {
                    val before = if (around.ensure(ic)) around.before(16) else ""
                    if (before.isNotEmpty()) {
                        val it = BreakIterator.getCharacterInstance()
                        it.setText(before)
                        val last = it.preceding(before.length)
                        erase(ic, before.length - (if (last < 0) 0 else last), 0)
                    }
                }
                updateShift(); updateBar()
            }
            else -> {}
        }
    }

    private fun afterChar() {
        updateShift()
        updateBar()
    }

    /** The capital the field asks for at the cursor, worked out here and handed to the keys. */
    private fun updateShift() {
        if (capsFlags == 0) return
        val ic = currentInputConnection ?: return
        // worked out on the keyboard's copy of the text, as the editor would; the app is asked only when there is no copy
        val caps = (if (around.ensure(ic)) around.capsMode(capsFlags) else ic.getCursorCapsMode(capsFlags)) != 0
        main.post {
            // a shift tapped since the last character stands, whatever the text says about the character before it
            if (shiftByHand || kb.shift == KeyboardView.Shift.LOCK || kb.mode != Mode.LETTERS) return@post
            kb.shift = if (caps) KeyboardView.Shift.ON else KeyboardView.Shift.OFF
        }
    }

    // ---- words, corrections, emoji suggestions ----

    private fun currentWord(ic: InputConnection): String {
        if (!around.ensure(ic)) return ""
        val before = around.before(48)
        var i = before.length
        while (i > 0 && (before[i - 1].isLetter() || before[i - 1] == '\'')) i--
        if (i > 0 && before[i - 1] == ':' && (i == 1 || !before[i - 2].isLetterOrDigit())) i--
        return before.substring(i)
    }

    /** The word before [word] in the text, when only one separator sits between them. */
    private fun previousWord(ic: InputConnection, word: String): String? {
        if (!around.ensure(ic)) return null
        val before = around.before(96)
        if (!before.endsWith(word)) return null
        var i = before.length - word.length
        val sepEnd = i
        while (i > 0 && (before[i - 1] == ' ' || before[i - 1] == ',')) i--
        if (i == sepEnd || i == 0) return null
        val wordEnd = i
        while (i > 0 && (before[i - 1].isLetter() || before[i - 1] == '\'')) i--
        return if (i < wordEnd) before.substring(i, wordEnd) else null
    }

    private fun applyCorrection(ic: InputConnection) {
        lastCorrection = null
        val u = undo
        undo = null
        val hand = byHand
        byHand = false; moved = false
        if (!autocorrect) return
        val typed = currentWord(ic)
        if (typed.isEmpty() || typed.startsWith(":")) { if (u != null) settle(u, null, ""); pending = null; return }
        var word = typed
        var prev = previousWord(ic, word)
        prev = revisePrevious(ic, prev, word)
        // the word written by hand where a correction was taken back is final
        if (u != null) { settle(u, prev, word); pending = null; return }
        // written again after its correction was deleted: it stands as typed, from now on
        if (word.lowercase() in takenBack) { prefs.learn(word); pending = null; return }
        if (word == rejectedWord || word.lowercase() in prefs.learned) { pending = null; used(word); return }
        val fixed = chooseFix(prev, word, null)
        if (fixed != null) {
            erase(ic, word.length, 0)
            write(ic, fixed)
            lastCorrection = word to fixed
            remember(word, fixed)
            word = fixed
            used(fixed)
        } else if (hand) learnUnknown(word) else noteUnknown(word)
        pending = if (Dictionary.isAmbiguous(word) && typed == Dictionary.strip(typed)) Pending(prev, word) else null
    }

    /** With the next word known, rewrites the previous ambiguous word when the context says so. */
    private fun revisePrevious(ic: InputConnection, prev: String?, next: String): String? {
        val p = pending ?: return prev
        pending = null
        if (prev == null || prev != p.word) return prev
        if (prev.lowercase() in prefs.learned) return prev
        val better = Dictionary.choose(p.prev, prev, next, revising = true) ?: return prev
        if (!around.ensure(ic)) return prev
        val before = around.before(96)
        val tail = before.length - next.length
        val start = before.lastIndexOf(prev, tail - 1)
        if (start < 0 || tail - (start + prev.length) > 2) return prev
        erase(ic, before.length - start, 0)
        write(ic, better + before.substring(start + prev.length))
        remember(prev, better)
        return better
    }

    /** The bar is built once for everything that happened since it was last asked for (a key and the cursor it moves). */
    private fun updateBar() {
        if (barQueued) return
        barQueued = true
        work.post(barNow)
    }

    private fun buildBar() {
        val gen = ++barGen
        barFresh = true
        // the words of the bar come from the dictionary, off this thread: the bar stays as it is until they are there
        planBar(gen)?.let { showBar(it) }
    }

    /** What the bar is to show, worked out before anything is drawn. */
    private class Plan {
        var search: String? = null
        var searchTap: () -> Unit = {}
        var searchClose = false
        var fix: String? = null
        var fixApply: () -> Unit = {}
        var fixDismiss: () -> Unit = {}
        /** The word being typed, which no dictionary knows: a tap adds it to the user's words. */
        var add: Pair<String, () -> Unit>? = null
        /** The word just added, shown as added. */
        var added: String? = null
        val words = ArrayList<Pair<String, () -> Unit>>(WORD_CHIPS)
        val emojis = ArrayList<Pair<String, () -> Unit>>()
        /** Back to the start of the row (a row that only changed keeps where the finger left it). */
        var home = true
    }

    /** The clipboard text the bar offers and the line it shows for it, or null; worked out when the clipboard changes or a field opens. */
    private var clipOffer: String? = null
    private var clipLine = ""

    /** Puts [p] on the bar: the list is made here, the keys' thread only draws it. */
    private fun showBar(p: Plan) {
        val empty = p.search == null && p.fix == null && p.add == null && p.added == null && p.words.isEmpty() && p.emojis.isEmpty()
        val clip = clipNow()
        val items = ArrayList<BarView.Item>()
        // a number field: the way to the letters, for a field that asks for numbers and wants more, and back
        if (fieldPad != null && emojiSearch == null && !panelOpen)
            items.add(BarView.Item(BarView.Kind.PAGE, if (padLeft) "Numpad" else "ABC", { turnPage(!padLeft) }))
        if (empty) {
            // nothing to suggest: the clipboard to paste, if there is one
            if (clip != null) items.add(clipItem(clip))
        } else {
            p.search?.let { items.add(BarView.Item(BarView.Kind.SEARCH, it, p.searchTap)) }
            if (p.searchClose) items.add(BarView.Item(BarView.Kind.CLOSE, "×", { endEmojiSearch(); updateShift(); updateBar() }))
            p.add?.let { (w, a) -> items.add(BarView.Item(BarView.Kind.ADD, w, a)) }
            p.added?.let { items.add(BarView.Item(BarView.Kind.ADDED, it, {})) }
            p.fix?.let { items.add(BarView.Item(BarView.Kind.FIX, it, p.fixApply, p.fixDismiss)) }
            for ((w, a) in p.words) items.add(BarView.Item(BarView.Kind.WORD, w, a))
            for ((e, a) in p.emojis) items.add(BarView.Item(BarView.Kind.EMOJI, e, a))
            // suggestions on the bar: the clipboard stays, at the right end after them, until its × is tapped
            if (clip != null && emojiSearch == null && !panelOpen) items.add(clipItem(clip))
        }
        val home = p.home
        main.post { if (viewReady) bar.show(items, home) }
    }

    /**
     * The text on the clipboard as one short line: a tap pastes all of it, as often as wanted. The × beside it empties the
     * clipboard, and only that takes it off the bar. A clip the copying app marked sensitive (a password) shows as dots.
     */
    private fun clipItem(full: String) = BarView.Item(BarView.Kind.CLIP, clipLine, {
        currentInputConnection?.let { ic -> write(ic, full); updateShift(); updateBar() }
    }, {
        val cleared = android.os.Build.VERSION.SDK_INT >= 28 && runCatching { clipboard.clearPrimaryClip() }.isSuccess
        clipKnown = false
        // where the clipboard cannot be emptied, the bar forgets this text until something new is copied
        if (!cleared) dismissedClip = full.hashCode().toString()
        updateBar()
    })

    /** The clipboard as the bar offers it, read again only when it changed or a field opened, never at every key. */
    private fun clipNow(): String? {
        if (!clipKnown) {
            clipKnown = true
            val clip = runCatching { clipboard.primaryClip }.getOrNull()
            clipText = if (clip == null || clip.itemCount == 0) null else runCatching { clip.getItemAt(0).coerceToText(this)?.toString() }.getOrNull()
            clipSensitive = clip != null && android.os.Build.VERSION.SDK_INT >= 33 &&
                clip.description?.extras?.getBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE) == true
            val text = clipText
            clipOffer = if (text.isNullOrBlank() || text.hashCode().toString() == dismissedClip) null else text
            clipOffer?.let { t -> clipLine = if (clipSensitive) "••••••" else t.trim().replace(Spaces, " ") }
        }
        return clipOffer
    }

    /**
     * What the bar shows now; null when its words are being worked out on the dictionary's thread (the bar is then shown when
     * they come). The text around the cursor comes from the keyboard's own copy; the selection is asked for only when there is one.
     */
    private fun planBar(gen: Int): Plan? {
        val p = Plan()
        // the bar sets the keys' targets only for text that holds every key pressed so far (else the press has set them)
        val seq = if (textSeq == pressSeq) pressSeq else -1
        val q = emojiSearch
        if (q != null) {
            p.search = "🔍 " + q.ifEmpty { getString(R.string.s_emoji_search) }
            p.searchClose = true
            for (e in Emoji.search(q)) p.emojis.add(e to { commitEmoji(e) })
            // picking one keeps the row where the finger left it
            p.home = q != shownSearch
            shownSearch = q
            return p
        }
        shownSearch = null
        if (panelOpen) {
            p.search = "🔍 " + getString(R.string.s_emoji_search)
            p.searchTap = { startEmojiSearch() }
            p.home = false
            return p
        }
        val ic = currentInputConnection ?: return p
        // A selection: the words in it that autocorrect would fix, offered as the whole corrected text
        val selected = if (around.selected) ic.getSelectedText(0)?.toString() else null
        if (!selected.isNullOrEmpty()) {
            offerLetters(seq, null)
            val fixed = if (autocorrect) fixedText(selected) else null
            if (fixed != null) {
                p.fix = fixed
                p.fixApply = { write(ic, fixed); updateBar() }
                p.fixDismiss = { updateBar() }
            }
            return p
        }
        val known = around.ensure(ic)
        val before = if (known) around.before(96) else ""
        val afterText = if (known) around.after(48) else ""
        val word = wordAtEnd(before)
        // The rest of the word after the cursor: placed inside or before a word, its suggestion comes back
        val after = wordAtStart(afterText)
        // an emoticon just typed (:) :)) <3 :P): the emoji it stands for
        val tail = if (after.isEmpty()) before.takeLast(24) else null
        val face = tail?.let { Emoji.emoticon(it) }
        if (face != null && tail != null) {
            offerLetters(seq, null)
            val typed = tail.takeLast(face.first)
            for (e in face.second) p.emojis.add(e to { stickyEmoji = face.second; replaceWord(typed, e); prefs.useEmoji(e) })
            return p
        }
        val whole = word + after
        if (whole.isEmpty()) {
            offerLetters(seq, null)
            // the word became an emoji: its suggestions stay, each tap adds one more
            stickyEmoji?.let { for (e in it) p.emojis.add(e to { commitEmoji(e) }) }
            p.home = false
            return p
        }
        stickyEmoji = null
        if (whole != rejectedWord) rejectedWord = null
        // the word just added from the bar: shown as added while the cursor is still at its end
        if (justAdded != null) {
            if (whole == justAdded && after.isEmpty()) { offerLetters(seq, null); p.added = whole; p.home = false; return p }
            justAdded = null
        }
        // the word just picked from the bar is done: nothing more to offer for it
        val done = phantom
        if (done != null) {
            if (after.isEmpty() && before.endsWith(done)) { offerLetters(seq, null); return p }
            phantom = null
        }
        // words first: the correction the space key would make, then what the word may be the start of; the emoji after them
        val words = autocorrect && !whole.startsWith(":")
        val prev = if (words) previousWordIn(before, word) else null
        val wantFix = words && undo?.inside != true && whole != rejectedWord && whole.lowercase().let { it !in prefs.learned && it !in takenBack }
        val ended = after.isEmpty()
        this.words.execute {
            if (gen != barGen) return@execute
            // the letters likely to come next widen their keys' targets: given before the slower words below
            offerLetters(seq, if (ended) Dictionary.nextLetters(word) else null)
            val fixed = if (wantFix) chooseFix(prev, whole, null) else null
            // the user's own words first, then the dictionary's
            val more = if (words && ended) (Learned.complete(word, WORD_CHIPS) + Dictionary.complete(prev, word, WORD_CHIPS)).distinctBy { it.lowercase() } else emptyList()
            val emojis = if (ended) Emoji.suggest(word) else emptyList()
            // a word no dictionary knows and nothing can complete: offered to be added to the user's words
            val lw = whole.lowercase()
            val addable = words && ended && whole.length >= 2 && more.isEmpty() && lw !in prefs.learned && !Dictionary.knows(lw)
            work.post {
                if (gen != barGen) return@post
                val r = Plan()
                if (addable) r.add = whole to { addWord(word) }
                if (fixed != null) {
                    r.fix = fixed
                    r.fixApply = { pickWordIf(word, after, fixed) }
                    r.fixDismiss = { prefs.learn(whole); rejectedWord = whole; updateBar() }
                }
                var room = WORD_CHIPS - (if (fixed != null) 1 else 0)
                for (w in more) {
                    if (room <= 0) break
                    if (w.equals(fixed, ignoreCase = true)) continue
                    r.words.add(w to { pickWordIf(word, "", w) })
                    room--
                }
                for (e in emojis) r.emojis.add(e to { if (stillAt(word, after)) { stickyEmoji = emojis; replaceWord(word, e); prefs.useEmoji(e) } else updateBar() })
                showBar(r)
            }
        }
        return null
    }

    /** The word at the cursor added to the user's words from the bar, while the text is still the one it was offered for. */
    private fun addWord(word: String) {
        if (!stillAt(word, "")) { updateBar(); return }
        prefs.learn(word)
        unknown.remove(word.lowercase())
        rejectedWord = word
        justAdded = word
        updateBar()
    }

    /** Whether the cursor still sits in [word] (then [after]) as when the bar was made for it. */
    private fun stillAt(word: String, after: String): Boolean {
        val ic = currentInputConnection ?: return false
        return currentWord(ic) == word && wordAfter(ic) == after
    }

    /** A word from the bar, taken only while the text is still the one it was offered for (a key typed since makes a new bar). */
    private fun pickWordIf(word: String, after: String, with: String) {
        if (stillAt(word, after)) pickWord(word.length, after.length, with) else updateBar()
    }

    /** The word the text ends with (letters and apostrophes, with a leading ":" for an emoji search). */
    private fun wordAtEnd(before: String): String {
        var i = before.length
        while (i > 0 && (before[i - 1].isLetter() || before[i - 1] == '\'')) i--
        if (i > 0 && before[i - 1] == ':' && (i == 1 || !before[i - 2].isLetterOrDigit())) i--
        return before.substring(i)
    }

    /** The letters the text starts with, up to the end of the word. */
    private fun wordAtStart(after: String): String {
        var i = 0
        while (i < after.length && (after[i].isLetter() || after[i] == '\'')) i++
        return after.substring(0, i)
    }

    /** The word before [word] at the end of [before], when only one separator sits between them. */
    private fun previousWordIn(before: String, word: String): String? {
        if (!before.endsWith(word)) return null
        var i = before.length - word.length
        val sepEnd = i
        while (i > 0 && (before[i - 1] == ' ' || before[i - 1] == ',')) i--
        if (i == sepEnd || i == 0) return null
        val wordEnd = i
        while (i > 0 && (before[i - 1].isLetter() || before[i - 1] == '\'')) i--
        return if (i < wordEnd) before.substring(i, wordEnd) else null
    }

    /** The letters right after the cursor, up to the end of the word. */
    private fun wordAfter(ic: InputConnection): String {
        if (!around.ensure(ic)) return ""
        val after = around.after(48)
        var i = 0
        while (i < after.length && (after[i].isLetter() || after[i] == '\'')) i++
        return after.substring(0, i)
    }

    /** Replaces the word around the cursor: [before] letters behind it, [after] ahead of it. */
    private fun replaceAround(before: Int, after: Int, with: String) {
        val ic = currentInputConnection ?: return
        ic.beginBatchEdit()
        erase(ic, before, after)
        write(ic, with)
        ic.endBatchEdit()
        lastCorrection = null
        updateBar()
    }

    /** A word chosen from the bar replaces the one around the cursor; at the end of the text its space waits for the next word. */
    private fun pickWord(before: Int, after: Int, with: String) {
        phantom = if (after == 0) with else null
        used(with)
        replaceAround(before, after, with)
        updateShift()
    }

    /** [text] with every word autocorrect would fix replaced, each read with its neighbours; null when nothing changes. */
    private fun fixedText(text: String): String? {
        val parts = Regex("[\\p{L}']+|[^\\p{L}']+").findAll(text).map { it.value }.toList()
        val words = parts.indices.filter { parts[it][0].isLetter() }
        var changed = false
        val out = parts.toMutableList()
        for ((n, i) in words.withIndex()) {
            val w = parts[i]
            if (w.lowercase() in prefs.learned) continue
            val prev = words.getOrNull(n - 1)?.let { out[it] }
            val next = words.getOrNull(n + 1)?.let { parts[it] }
            val f = chooseFix(prev, w, next) ?: continue
            if (f != w) { out[i] = f; changed = true }
        }
        return if (changed) out.joinToString("") else null
    }

    /** Every edit goes through these two, so the keyboard's copy of the text around the cursor follows it. */
    private fun write(ic: InputConnection, text: CharSequence) {
        ic.commitText(text, 1)
        around.commit(text)
        barFresh = false
    }

    private fun erase(ic: InputConnection, before: Int, after: Int) {
        ic.deleteSurroundingText(before, after)
        around.delete(before, after)
        barFresh = false
    }

    private fun replaceWord(word: String, with: String) {
        val ic = currentInputConnection ?: return
        erase(ic, word.length, 0)
        write(ic, with)
        lastCorrection = null
        updateShift()
        updateBar()
    }

    // ---- emoji panel ----

    /** An emoji written into the app (text thread); the tap that chose it already sounded. */
    private fun commitEmoji(e: String) {
        currentInputConnection?.let { write(it, e) }
        prefs.useEmoji(e)
    }

    /** The emoji button (keys' thread). */
    private fun toggleEmoji() {
        if (panelOpen) hideEmoji() else showEmoji()
        work.post { if (emojiSearch != null) { endEmojiSearch(); updateShift() }; updateBar() }
    }

    /** A number field's letters, or its pad again (text thread). */
    private fun turnPage(letters: Boolean) {
        val pad = fieldPad ?: return
        padLeft = letters
        main.post { kb.dismissPopups(); kb.shift = KeyboardView.Shift.OFF; kb.mode = if (letters) Mode.LETTERS else pad }
        updateBar()
    }

    /** The emoji search is over (text thread): a number field has its pad back, unless the user had left it. */
    private fun endEmojiSearch() {
        emojiSearch = null
        val pad = fieldPad ?: return
        if (!padLeft) main.post { kb.mode = pad }
    }

    /** The search chip on the bar (text thread): the keys type into the emoji search. */
    private fun startEmojiSearch() {
        emojiSearch = ""
        main.post {
            hideEmoji()
            kb.mode = Mode.LETTERS
            kb.shift = KeyboardView.Shift.OFF
        }
        updateBar()
    }

    /** Keys' thread. */
    private fun showEmoji() {
        kb.dismissPopups()
        // exactly the keys' height: the keyboard keeps its size when the emoji take the place of the keys
        val panel = emojiPanel ?: EmojiPanel(this, kb, kb.keyboardHeight(), { prefs.recentEmoji }, { e ->
            feedback.key(Feedback.Kind.STANDARD)
            work.post { commitEmoji(e) }
        }, { feedback.key(Feedback.Kind.STANDARD); hideEmoji(); work.post { updateBar() } }, {
            feedback.key(Feedback.Kind.DELETE)
            onKey(Key(KType.DELETE), null)
        }).also { emojiPanel = it; content.addView(it) }
        panel.refreshRecent()
        panel.visibility = View.VISIBLE
        kb.visibility = View.INVISIBLE
        panelOpen = true
        work.post { updateBar() }
    }

    /** Keys' thread. */
    private fun hideEmoji() {
        emojiPanel?.visibility = View.GONE
        if (::kb.isInitialized) kb.visibility = View.VISIBLE
        panelOpen = false
    }
}
