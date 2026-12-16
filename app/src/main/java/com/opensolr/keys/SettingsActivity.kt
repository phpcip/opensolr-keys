package com.opensolr.keys

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.view.Gravity
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.SeekBar
import android.widget.Switch

class SettingsActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var feedback: Feedback

    override fun onDestroy() { feedback.release(); super.onDestroy() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Bars.underBars(window)
        setContentView(R.layout.activity_settings)
        prefs = Prefs(this)
        feedback = Feedback(this, prefs)
        val scroll = findViewById<android.widget.ScrollView>(R.id.scroll)
        val field = findViewById<android.view.View>(R.id.try_it)
        var imeShown = false
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            val bars = Bars.page(insets)
            val side = Bars.side(resources.displayMetrics.widthPixels, resources.displayMetrics.density)
            v.setPadding(side, bars.top, side, bars.bottom)
            // The field you type in is brought above the keyboard when the keyboard comes up; a keyboard that only
            // changes height (the size and offset sliders) leaves the page where it is
            val ime = Bars.keyboardUp(insets)
            if (ime && !imeShown && field.isFocused) revealAfterLayout(scroll, field)
            imeShown = ime
            insets
        }
        // the field tapped while the keyboard is already up
        field.setOnFocusChangeListener { _, has -> if (has && imeShown) revealAfterLayout(scroll, field) }

        bindSections()

        findViewById<android.view.View>(R.id.btn_enable).setOnClickListener {
            Outside.start(this, Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        findViewById<TextView>(R.id.version).text = getString(R.string.s_version, BuildConfig.VERSION_NAME)
        findViewById<android.view.View>(R.id.btn_update).setOnClickListener { Updates.open(this) }
        findViewById<android.view.View>(R.id.btn_defaults).setOnClickListener { v ->
            Motor.feel(v, android.view.HapticFeedbackConstants.CONFIRM)
            prefs.restoreDefaults()
            // in place: a recreate() would hide the keyboard and give the controls back their old state
            bindValues()
        }
        findViewById<android.view.View>(R.id.btn_export).setOnClickListener {
            val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json")
                .putExtra(Intent.EXTRA_TITLE, "opensolr-keys-settings.json")
            Outside.pick(this, i, REQ_EXPORT)
        }
        findViewById<android.view.View>(R.id.btn_import).setOnClickListener {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain", "application/octet-stream"))
            Outside.pick(this, i, REQ_IMPORT)
        }
        findViewById<android.view.View>(R.id.btn_learned).setOnClickListener {
            startActivity(Intent(this, WordsActivity::class.java))
        }
        findViewById<android.view.View>(R.id.btn_choose).setOnClickListener {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
        }

        val en = findViewById<CheckBox>(R.id.lang_en)
        val ro = findViewById<CheckBox>(R.id.lang_ro)
        val saveLangs = { _: Any ->
            val set = LinkedHashSet<String>()
            if (en.isChecked) set.add("en")
            if (ro.isChecked) set.add("ro")
            prefs.langs = set
        }
        en.setOnCheckedChangeListener { b, _ -> if (!binding) saveLangs(b) }
        ro.setOnCheckedChangeListener { b, _ -> if (!binding) saveLangs(b) }

        slider(R.id.size, R.id.size_value, { prefs.sizePercent - 80 }, { "${prefs.sizePercent}%" }) { prefs.sizePercent = it + 80 }
        slider(R.id.offset, R.id.offset_value, { prefs.bottomOffsetDp }, { "${prefs.bottomOffsetDp} dp" }) { prefs.bottomOffsetDp = it }
        slider(R.id.longpress, R.id.longpress_value, { prefs.longPressMs / 50 - 1 }, { "${prefs.longPressMs} ms" }) { prefs.longPressMs = (it + 1) * 50 }
        slider(R.id.preview, R.id.preview_value, { prefs.previewMs / 10 - 1 }, { "${prefs.previewMs} ms" }) { prefs.previewMs = (it + 1) * 10 }
        slider(R.id.balloon, R.id.balloon_value, { prefs.balloonPercent - 80 }, { "${prefs.balloonPercent}%" }) { prefs.balloonPercent = it + 80 }
        findViewById<SeekBar>(R.id.haptic_strength).max = 3
        feedback.view = findViewById(R.id.haptic_strength)
        slider(R.id.haptic_strength, R.id.haptic_strength_value, { prefs.hapticLevel }, { getString(R.string.s_strength) + ": ${prefs.hapticLevel + 1} / 4" }, tick = false) { prefs.hapticLevel = it; feedback.vibrate() }
        slider(R.id.volume, R.id.volume_value, { prefs.volume - 1 }, { getString(R.string.s_volume) + ": ${prefs.volume}%" }) { prefs.volume = it + 1 }

        findViewById<Switch>(R.id.balloon_on).setOnCheckedChangeListener { _, on -> if (!binding) prefs.balloonOn = on }
        val haptic = findViewById<Switch>(R.id.haptic)
        haptic.setOnCheckedChangeListener { _, on -> if (!binding) prefs.haptic = on }
        val sound = findViewById<Switch>(R.id.sound)
        sound.setOnCheckedChangeListener { _, on -> if (!binding) prefs.sound = on }
        // codes from messages: turned on, it asks the phone for access to notifications when it does not have it yet
        findViewById<Switch>(R.id.codes).setOnCheckedChangeListener { sw, on ->
            if (binding) return@setOnCheckedChangeListener
            prefs.codes = on
            if (on) CodeListener.wake(this)
            if (on && !CodeListener.allowed(this)) Outside.start(this, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        findViewById<Switch>(R.id.codes_fill).setOnCheckedChangeListener { _, on -> if (!binding) prefs.codesFill = on }
        bindValues()
    }

    override fun onResume() {
        super.onResume()
        // back from the phone's settings: the switch shows whether codes are really caught
        bindValues()
    }

    private var binding = false

    /**
     * Scrolls [field] wholly into view above the keyboard, once the page has been laid out again with the keyboard's
     * room at its bottom (scrolling before that finds no room to scroll into).
     */
    private fun revealAfterLayout(scroll: android.widget.ScrollView, field: android.view.View) {
        scroll.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                scroll.viewTreeObserver.removeOnGlobalLayoutListener(this)
                val r = android.graphics.Rect()
                field.getDrawingRect(r)
                scroll.offsetDescendantRectToMyCoords(field, r)
                val margin = (16 * resources.displayMetrics.density).toInt()
                val visible = scroll.height - scroll.paddingTop - scroll.paddingBottom
                val bottomNow = scroll.scrollY + scroll.paddingTop + visible
                if (r.bottom + margin > bottomNow || r.top < scroll.scrollY) {
                    scroll.smoothScrollTo(0, (r.bottom + margin - visible - scroll.paddingTop).coerceAtLeast(0))
                }
            }
        })
        scroll.requestLayout()
    }

    /**
     * Each section is a band that opens and folds what is under it, as in Opensolr Photos; the open ones are remembered.
     * Until the keyboard is turned on, its setup stays open.
     */
    private fun bindSections() {
        val on = (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).enabledInputMethodList.any { it.packageName == packageName }
        val open = prefs.settingsOpen
        for ((key, head, body) in SECTIONS) {
            val h = findViewById<TextView>(head)
            val b = findViewById<android.view.View>(body)
            fun show(o: Boolean) {
                b.visibility = if (o) android.view.View.VISIBLE else android.view.View.GONE
                h.setCompoundDrawablesRelativeWithIntrinsicBounds(if (o) R.drawable.ic_chevron_down else R.drawable.ic_chevron_right, 0, 0, 0)
            }
            show(key in open || (key == "setup" && !on))
            h.setOnClickListener { v ->
                Motor.feel(v, android.view.HapticFeedbackConstants.CLOCK_TICK)
                val now = b.visibility != android.view.View.VISIBLE
                show(now)
                prefs.settingsOpen = if (now) prefs.settingsOpen + key else prefs.settingsOpen - key
            }
        }
    }

    @Deprecated("Activity result API of the platform Activity")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        val status = findViewById<TextView>(R.id.backup_status)
        val msg = when (requestCode) {
            REQ_EXPORT -> try {
                contentResolver.openOutputStream(uri, "wt")!!.use { it.write(prefs.export().toByteArray(Charsets.UTF_8)) }
                R.string.s_export_done
            } catch (e: Exception) { R.string.s_backup_io }
            REQ_IMPORT -> try {
                val text = contentResolver.openInputStream(uri)!!.use { s ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(64 * 1024)
                    while (out.size() <= MAX_FILE) { val n = s.read(buf); if (n < 0) break; out.write(buf, 0, n) }
                    if (out.size() > MAX_FILE) null else out.toString("UTF-8")
                }
                if (text != null && prefs.import(text)) { bindValues(); R.string.s_import_done } else R.string.s_import_bad
            } catch (e: Exception) { R.string.s_backup_io }
            else -> return
        }
        status.text = getString(msg)
        status.visibility = android.view.View.VISIBLE
    }

    /** Every control shows what is saved; only the user's own touches write back. */
    private fun bindValues() {
        // codes may have been turned on by a restore or an import too
        CodeListener.wake(this)
        binding = true
        val langs = prefs.langs
        findViewById<CheckBox>(R.id.lang_en).isChecked = "en" in langs
        findViewById<CheckBox>(R.id.lang_ro).isChecked = "ro" in langs
        for (r in sliderRefresh) r()
        findViewById<Switch>(R.id.balloon_on).isChecked = prefs.balloonOn
        findViewById<Switch>(R.id.haptic).isChecked = prefs.haptic
        findViewById<Switch>(R.id.sound).isChecked = prefs.sound
        val catching = prefs.codes && CodeListener.allowed(this)
        findViewById<Switch>(R.id.codes).isChecked = catching
        findViewById<Switch>(R.id.codes_fill).isChecked = prefs.codesFill
        findViewById<Switch>(R.id.codes_fill).isEnabled = catching
        findViewById<android.widget.TextView>(R.id.codes_hint).setText(if (prefs.codes && !catching) R.string.s_codes_needs else R.string.s_codes_hint)
        binding = false
    }

    override fun onRestoreInstanceState(state: Bundle) {
        // the saved view state is older than the prefs; the prefs win
        binding = true
        super.onRestoreInstanceState(state)
        bindValues()
    }

    private companion object {
        val SECTIONS = listOf(
            Triple("setup", R.id.head_setup, R.id.body_setup),
            Triple("autocorrect", R.id.head_autocorrect, R.id.body_autocorrect),
            Triple("size", R.id.head_size, R.id.body_size),
            Triple("keys", R.id.head_keys, R.id.body_keys),
            Triple("sound", R.id.head_sound, R.id.body_sound),
            Triple("codes", R.id.head_codes, R.id.body_codes),
            Triple("backup", R.id.head_backup, R.id.body_backup),
            Triple("updates", R.id.head_updates, R.id.body_updates),
        )
        const val REQ_EXPORT = 1
        const val REQ_IMPORT = 2
        const val MAX_FILE = 8 * 1024 * 1024
    }

    /** Puts every slider and its exact value back from the saved prefs. */
    private val sliderRefresh = ArrayList<() -> Unit>()

    private fun slider(id: Int, labelId: Int, position: () -> Int, label: () -> String, tick: Boolean = true, onChange: (Int) -> Unit) {
        val s = findViewById<SeekBar>(id)
        val l = findViewById<TextView>(labelId)
        sliderRefresh.add { s.progress = position(); l.text = label() }
        s.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                // a tick at every step, so the slider is felt as well as seen; the strength slider gives the key tap itself instead
                if (tick) Motor.feel(sb, android.view.HapticFeedbackConstants.CLOCK_TICK)
                onChange(p)
                l.text = label()
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
    }
}
