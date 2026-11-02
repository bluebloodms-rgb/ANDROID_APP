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

        // On-device log file (FULL flavor only): planted in DEBUG AND RELEASE
        // so field problems are reviewable later — in-app (control panel →
        // LOG) or via `adb pull .../files/logs/` (HANDOFF §"On-device log
        // files"). Level policy (DEBUG+) lives in the tree. LogSessions names
        // this app-open's file: gcs-<session>.log (MainActivity re-opens a
        // session per launch when the process is still alive — see there).
        //
        // The NoLog flavor (BuildConfig.LOGGING = false) plants NOTHING: no
        // file session, no crash dumps, no LOG/MARK — Timber calls become
        // no-ops when no tree is planted. So the field build handed to
        // third parties keeps zero logs (owner request 2026-11-02).
        if (BuildConfig.LOGGING) {
            Timber.plant(fileTree)
            LogSessions.onProcessStart(fileTree)
            CrashLogger.install(fileTree)
        }

        // Live adb workflow unchanged: logcat mirror only in debug builds
        // (in the NoLog flavor this is the ONLY channel that ever logs).
        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }
    }
}
