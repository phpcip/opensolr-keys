package com.opensolr.keys

import android.app.Notification
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Login codes that arrive by SMS, email, WhatsApp or any other app's notification are copied to the clipboard the
 * moment they show up, so the keyboard's bar offers them for one tap. Only the notification's own text is read,
 * on the phone; nothing is kept but the last code, and nothing leaves the phone.
 */
class CodeListener : NotificationListenerService() {

    // access just given (or the service started again): a code that arrived in the last minutes is caught too
    override fun onListenerConnected() {
        connected = true
        val since = System.currentTimeMillis() - RECENT_MS
        runCatching { activeNotifications }.getOrNull()?.filter { it.postTime >= since }?.sortedBy { it.postTime }?.forEach { onNotificationPosted(it) }
    }

    override fun onListenerDisconnected() {
        connected = false
        // the phone let it go: it asks to be started again, so codes keep coming
        runCatching { requestRebind(ComponentName(this, CodeListener::class.java)) }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (!Prefs(this).codes || sbn.packageName == packageName) return
        val n = sbn.notification ?: return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val code = CodeFinder.find(textOf(n)) ?: return
        val now = System.currentTimeMillis()
        // the same code again (an update of the same message, a second app showing it) is not copied twice
        if (code == last && now - lastAt < REPEAT_MS) return
        last = code; lastAt = now
        runCatching {
            val clip = ClipData.newPlainText(getString(R.string.s_code_label), code)
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
        }
        Codes.arrived(code)
    }

    private fun textOf(n: Notification): String {
        val e: Bundle = n.extras ?: return ""
        val parts = ArrayList<String>()
        fun add(v: CharSequence?) { if (!v.isNullOrBlank()) parts += v.toString() }
        add(e.getCharSequence(Notification.EXTRA_TITLE))
        add(e.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: e.getCharSequence(Notification.EXTRA_TEXT))
        e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.forEach { add(it) }
        // a chat (SMS, WhatsApp): only the newest message counts
        @Suppress("DEPRECATION")
        e.getParcelableArray(Notification.EXTRA_MESSAGES)?.lastOrNull()?.let { m -> (m as? Bundle)?.getCharSequence("text")?.let { add(it) } }
        return parts.joinToString("\n")
    }

    companion object {
        private const val REPEAT_MS = 120_000L
        private const val RECENT_MS = 300_000L
        @Volatile private var last: String? = null
        @Volatile private var lastAt = 0L

        /**
         * Asks the phone to start the listener again when it has access but is not running (a phone that stops
         * background services, an access just given): without it no code is caught. Cheap when it already runs.
         */
        fun wake(ctx: Context) {
            if (!Prefs(ctx).codes || !allowed(ctx) || connected) return
            runCatching { requestRebind(ComponentName(ctx, CodeListener::class.java)) }
        }

        @Volatile private var connected = false

        /** Whether the owner gave this app access to notifications in the phone's settings. */
        fun allowed(ctx: Context): Boolean {
            val me = ComponentName(ctx, CodeListener::class.java).flattenToString()
            return Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners")?.split(':')?.contains(me) == true
        }
    }
}

/** Finds the one-time code in a message: digits (or a short prefix and digits) next to a word that says it is a code. */
object CodeFinder {

    private val word = Regex(
        "(code|cod\\b|codul|otp|\\bpin\\b|passcode|password|parol|verif|confirm|login|log in|sign[ -]?in|autentific|" +
            "securit|one[- ]time|2fa|token|código|codice|bestätig|anmelde|验证码|驗證碼|認証|確認コード|ワンタイム)",
        RegexOption.IGNORE_CASE,
    )

    // 4 to 8 digits standing alone, also written in two halves (123 456, 123-456), or with a letter prefix (G-123456)
    private val number = Regex("(?<![\\w.,/:+-])(?:[A-Z]{1,3}-)?(\\d{3,4}[ -]\\d{3,4}|\\d{4,8})(?![\\w%]|[.,/:]\\d)")

    fun find(text: String): String? {
        if (text.isBlank()) return null
        val words = word.findAll(text).map { it.range.first }.toList()
        if (words.isEmpty()) return null
        var best: String? = null
        var bestScore = Int.MAX_VALUE
        for (m in number.findAll(text)) {
            val raw = m.value
            val digits = m.groupValues[1].filter { it.isDigit() }
            if (digits.length < 4 || digits.length > 8) continue
            // a year alone (2026) is not a code
            if (digits.length == 4 && raw == digits && digits.toInt() in 1900..2099) continue
            val distance = words.minOf { kotlin.math.abs(it - m.range.first) }
            // six digits is what most services send: preferred when two candidates are as close
            val score = distance + if (digits.length == 6) 0 else 15
            if (score < bestScore) { bestScore = score; best = if (raw.contains('-') && raw.first().isLetter()) raw else digits }
        }
        return best
    }
}

/** The last code caught, for the keyboard: typed into the code field that is open, or into the next one opened. */
object Codes {
    private const val FRESH_MS = 180_000L
    @Volatile private var code: String? = null
    @Volatile private var at = 0L
    /** Set by the keyboard while it runs; called on the main thread. */
    @Volatile var listener: ((String) -> Unit)? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    fun arrived(c: String) {
        code = c; at = System.currentTimeMillis()
        main.post { listener?.invoke(c) }
    }

    /** A code from the last minutes not typed anywhere yet. */
    fun fresh(): String? = code?.takeIf { System.currentTimeMillis() - at < FRESH_MS }

    /** Typed into a field: not offered again. */
    fun used() { code = null }
}
