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
 * MainActivity in the SAME process. Two entry points call in here:
 *  - [onProcessStart] (Application.onCreate, cold start AND foreground-service
 *    restart): rotates + stamps the header.
 *  - [onMainActivityCreate] (fresh launch): rotates too — BUT a cold start
 *    runs BOTH within the same launch, so the process-start call arms a short
 *    suppress window that the launcher Activity consumes; one launch = one
 *    file. Configuration recreations (`savedInstanceState != null`) never
 *    rotate — they are not an "open". A service restart that is never
 *    followed by an Activity expires its suppress window, so the next real
 *    app open still gets its own file.
 */
object LogSessions {

    /** Suppress window: a cold start's Activity.onCreate lands within this. */
    private const val SUPPRESS_MS = 15_000L

    @Volatile
    private var suppressRotationUntilMs = 0L

    /** Process start (Application.onCreate): rotate + header, arm suppress. */
    fun onProcessStart(tree: FileLogTree) {
        suppressRotationUntilMs = System.currentTimeMillis() + SUPPRESS_MS
        rotate(tree)
    }

    /**
     * MainActivity.onCreate. [isFreshLaunch] = `savedInstanceState == null`
     * (a genuine open, not a configuration-change recreation).
     */
    fun onMainActivityCreate(tree: FileLogTree, isFreshLaunch: Boolean) {
        val suppressed = System.currentTimeMillis() < suppressRotationUntilMs
        suppressRotationUntilMs = 0L // consumed either way — one-shot
        if (!isFreshLaunch || suppressed) return
        rotate(tree)
    }

    private fun rotate(tree: FileLogTree) {
        tree.startNewSession(newSessionId())
        Timber.i(
            "======== DroneGCS %s (%d) %s [%s] | %s %s | Android %s | session %s ========",
            BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.BUILD_TYPE,
            BuildConfig.GIT_SHA,
            Build.MANUFACTURER, Build.MODEL, Build.VERSION.RELEASE, tree.sessionId
        )
    }

    /** `261101-193042-a1b2` — open date-time + 4 hex digits of entropy. */
    fun newSessionId(): String {
        val ts = SimpleDateFormat("yyMMdd-HHmmss", Locale.US).format(Date())
        val rand = (0..0xFFFF).random()
        return String.format(Locale.US, "%s-%04x", ts, rand)
    }
}
