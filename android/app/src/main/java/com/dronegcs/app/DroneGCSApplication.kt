package com.dronegcs.app

import android.app.Application
import com.dronegcs.app.data.logging.CrashLogger
import com.dronegcs.app.data.logging.FileLogTree
import com.dronegcs.app.data.logging.LogSessions
import dagger.hilt.android.HiltAndroidApp
import timber.log.Timber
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
        // Level policy (DEBUG+) lives in the tree. LogSessions.open names
        // this app-open's file: gcs-<session>.log (MainActivity re-opens a
        // session per launch when the process is still alive — see there).
        Timber.plant(fileTree)
        LogSessions.onProcessStart(fileTree)

        // Live adb workflow unchanged: logcat mirror only in debug builds.
        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }

        CrashLogger.install(fileTree)
    }
}
