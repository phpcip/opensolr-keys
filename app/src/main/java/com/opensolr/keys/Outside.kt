package com.opensolr.keys

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast

/**
 * Everything another app of the device has to show (a browser, a file picker, a settings page) is opened from here: with
 * none installed or turned on to take it, the user is told, and the app goes on. Each returns whether it opened.
 */
object Outside {

    fun web(context: Context, url: String): Boolean = web(context, Uri.parse(url))

    fun web(context: Context, uri: Uri): Boolean =
        start(context, Intent(Intent.ACTION_VIEW, uri), if (uri.scheme == "http" || uri.scheme == "https") R.string.no_browser else R.string.no_app)

    fun start(context: Context, intent: Intent, missing: Int = R.string.no_app): Boolean =
        guarded(context, missing) { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }

    /** A system screen that gives something back: the file picker, "save as". */
    fun pick(activity: Activity, intent: Intent, request: Int): Boolean =
        guarded(activity, R.string.no_files_app) { @Suppress("DEPRECATION") activity.startActivityForResult(intent, request) }

    private inline fun guarded(context: Context, missing: Int, open: () -> Unit): Boolean = try {
        open()
        true
    } catch (e: ActivityNotFoundException) {
        say(context, missing)
        false
    } catch (e: SecurityException) {
        say(context, missing)
        false
    }

    private fun say(context: Context, text: Int) {
        Handler(Looper.getMainLooper()).post { Toast.makeText(context, text, Toast.LENGTH_LONG).show() }
    }
}
