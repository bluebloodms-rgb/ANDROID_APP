package com.dronegcs.app.data.logging

import android.os.Build
import com.dronegcs.app.BuildConfig
import timber.log.Timber
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Session lifecycle for the on-device log files (HANDOFF §5).
 *
 * A session = one app OPEN, not one process: the Bluetooth foreground service
 * keeps the process alive after the app is closed, so a second open re-enters
 * [com.dronegcs.app.MainActivity] in the SAME process. Both entry points call
 * [open] — Application.onCreate for cold starts, MainActivity.onCreate
 * (fresh launch, `savedInstanceState == null`) for re-entry — so every
 * close-open cycle rotates to a new `gcs-<session>.log` and the previous
 * file is finished (stops growing) the moment the new one starts.
 */
object LogSessions {

    /** `261101-193042-a1b2` — open date-time + 4 hex digits of entropy. */
    fun newSessionId(): String {
        val ts = SimpleDateFormat("yyMMdd-HHmmss", Locale.US).format(Date())
        val rand = (0..0xFFFF).random()
        return String.format(Locale.US, "%s-%04x", ts, rand)
    }

    /**
     * Rotate [tree] onto a fresh session file and stamp the version header —
     * every file starts with the same identifying line the old process-scoped
     * session printed, so any file on disk tells which build opened it.
     */
    fun open(tree: FileLogTree) {
        tree.startNewSession(newSessionId())
        Timber.i(
            "======== DroneGCS %s (%d) %s [%s] | %s %s | Android %s | session %s ========",
            BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.BUILD_TYPE,
            BuildConfig.GIT_SHA,
            Build.MANUFACTURER, Build.MODEL, Build.VERSION.RELEASE, tree.sessionId
        )
    }
}
