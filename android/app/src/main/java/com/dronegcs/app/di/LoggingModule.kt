package com.dronegcs.app.di

import android.content.Context
import com.dronegcs.app.BuildConfig
import com.dronegcs.app.data.logging.FileLogTree
import com.dronegcs.app.data.logging.LogFilesRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

/**
 * Provides the process-wide [FileLogTree] singleton.
 *
 * The tree is planted in [com.dronegcs.app.DroneGCSApplication] (field-injected
 * from here), and the SAME instance is handed to [LogFilesRepository] — so the
 * manager's "live file" check and the writer always agree on the session id.
 *
 * The NoLog flavor (BuildConfig.LOGGING = false) still injects the tree
 * (injection targets don't change between flavors) but points it at an
 * app-internal path that is never written and therefore never created; it must
 * NOT call [FileLogTree.logDirectory], because `getExternalFilesDir` would
 * create an (empty) external `logs` folder as a side effect and the
 * zero-logging guarantee is "no logs, no artefacts" (owner request 2026-11-02).
 */
@Module
@InstallIn(SingletonComponent::class)
object LoggingModule {

    private fun logDir(@ApplicationContext context: Context): File =
        if (BuildConfig.LOGGING) {
            FileLogTree.logDirectory(context)
        } else {
            // Never written, never created (internal storage, outside the
            // adb-pullable /Android/data/<pkg>/files tree).
            File(context.filesDir, "logs")
        }

    @Provides
    @Singleton
    fun provideFileLogTree(@ApplicationContext context: Context): FileLogTree =
        FileLogTree(logDir(context))

    @Provides
    @Singleton
    fun provideLogFilesRepository(fileTree: FileLogTree, @ApplicationContext context: Context): LogFilesRepository =
        LogFilesRepository(fileTree, logDir(context))
}
