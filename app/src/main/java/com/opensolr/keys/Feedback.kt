package com.opensolr.keys

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View

private val PLAIN_MS = longArrayOf(25, 32, 42, 55)

/** Key click sound (the system's own key tone) and the key tap felt under the finger, both with user-set strength. */
class Feedback(private val ctx: Context, private val prefs: Prefs) {
    /** The view on screen (the keys, or the strength slider): the system plays its own tick through it. */
    var view: View? = null
    enum class Kind { STANDARD, DELETE, SPACE, RETURN }

    private val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        else @Suppress("DEPRECATION") ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator

    private val pool = SoundPool.Builder().setMaxStreams(4).setAudioAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    ).build()
    private val ids = HashMap<Kind, Int>()
    /** The sound and the tap are started from a thread of their own: the key's thread draws the press and nothing else. */
    private val thread = android.os.HandlerThread("keys-feedback", android.os.Process.THREAD_PRIORITY_URGENT_AUDIO).apply { start() }
    private val handler = android.os.Handler(thread.looper)

    init {
        // the Pixel tap sound, bundled so it is the same on every phone
        val id = pool.load(ctx, R.raw.tick, 1)
        for (k in Kind.entries) ids[k] = id
    }

    fun key(kind: Kind) {
        val sound = prefs.sound
        val haptic = prefs.haptic
        if (!sound && !haptic) return
        val vol = prefs.volume / 100f
        val id = ids[kind]
        handler.post {
            if (sound) {
                if (id != null) pool.play(id, vol, vol, 1, 0, 1f)
                else audio.playSoundEffect(AudioManager.FX_KEY_CLICK, vol)
            }
            if (haptic) buzz()
        }
    }

    /**
     * The key tap is one of the phone's own tuned effects, never a raw pulse (a motor without braking turns that into a buzz).
     * Four levels, lightest first: the system's key tap, tick, click, heavy click; motors that take
     * scaled primitives play a soft or full tick, then a soft or full click.
     */
    fun vibrate() { handler.post { buzz() } }

    private fun buzz() {
        val v = vibrator ?: return
        val level = prefs.hapticLevel
        if (Build.VERSION.SDK_INT >= 30 &&
            v.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK, VibrationEffect.Composition.PRIMITIVE_CLICK)) {
            val primitive = if (level < 2) VibrationEffect.Composition.PRIMITIVE_TICK else VibrationEffect.Composition.PRIMITIVE_CLICK
            v.vibrate(VibrationEffect.startComposition().addPrimitive(primitive, if (level % 2 == 0) 0.45f else 1f).compose())
            return
        }
        // a plain motor (most tablets) knows none of those effects and drops the lightest without a sign: a short run of it instead
        if (Motor.plain(ctx)) { Motor.run(ctx, PLAIN_MS[level.coerceIn(0, 3)]); return }
        // the lightest: the phone's own key tap, which the system tunes to its motor (a short, firm tap), never the slider
        // tick, which a motor like this one draws out to some 70 ms
        // (on Xiaomi's this is its own short click at 62%, the one the volume keys give)
        if (level == 0 && view?.performHapticFeedback(HapticFeedbackConstants.TEXT_HANDLE_MOVE) == true) return
        if (Build.VERSION.SDK_INT >= 29) {
            v.vibrate(VibrationEffect.createPredefined(when (level) {
                0, 1 -> VibrationEffect.EFFECT_TICK
                2 -> VibrationEffect.EFFECT_CLICK
                else -> VibrationEffect.EFFECT_HEAVY_CLICK
            }))
            return
        }
        v.vibrate(VibrationEffect.createOneShot(10, if (v.hasAmplitudeControl()) 60 + level * 65 else VibrationEffect.DEFAULT_AMPLITUDE))
    }

    /** The tap alone, without the sound: one for every character a held delete removes. */
    fun tick() { if (prefs.haptic) vibrate() }

    fun release() { handler.post { pool.release() }; thread.quitSafely() }
}
