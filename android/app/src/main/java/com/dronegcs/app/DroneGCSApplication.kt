package com.dronegcs.app

import android.app.Application
import android.os.Build
import com.dronegcs.app.data.logging.CrashLogger
import com.dronegcs.app.data.logging.FileLogTree
import dagger.hilt.android.HiltAndroidApp
import timber.log.Timber
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

@HiltAndroidApp
class DroneGCSApplication : Application() {

    // Hilt field injection happens in super.onCreate() — by the time the
    // body below runs this is the SAME singleton the manager/repository get
    // (di.LoggingModule), so the "live file" check and the writer agree.
    @Inject
    lateinit var fileTree: FileLogTree

    override fun onCreate() {
        super.onCreate()

        // On-device log file: planted in DEBUG AND RELEASE so field problems
        // are reviewable later — in-app (control panel → LOG) or via
        // `adb pull .../files/logs/` (HANDOFF §"On-device log files").
        // Level policy (DEBUG+) lives in the tree. The session stamp set here
        // names this app-open's file: gcs-<session>.log.
        fileTree.sessionId = newSessionId()
        Timber.plant(fileTree)

        // Live adb workflow unchanged: logcat mirror only in debug builds.
        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }

        CrashLogger.install(fileTree)

        Timber.i(
            "======== DroneGCS %s (%d) %s [%s] | %s %s | Android %s | session %s ========",
            BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.BUILD_TYPE,
            BuildConfig.GIT_SHA,
            Build.MANUFACTURER, Build.MODEL, Build.VERSION.RELEASE, fileTree.sessionId
        )
    }

    /** `261027-161203-a1b2` — date-time + 4 hex digits of entropy. */
    private fun newSessionId(): String {
        val ts = SimpleDateFormat("yyMMdd-HHmmss", Locale.US).format(Date())
        val rand = (0..0xFFFF).random()
        return String.format(Locale.US, "%s-%04x", ts, rand)
    }
}
