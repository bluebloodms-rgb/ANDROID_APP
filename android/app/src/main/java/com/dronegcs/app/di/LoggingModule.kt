package com.dronegcs.app.di

import android.content.Context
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
 */
@Module
@InstallIn(SingletonComponent::class)
object LoggingModule {

    @Provides
    @Singleton
    fun provideFileLogTree(@ApplicationContext context: Context): FileLogTree =
        FileLogTree(FileLogTree.logDirectory(context))

    @Provides
    @Singleton
    fun provideLogFilesRepository(fileTree: FileLogTree, @ApplicationContext context: Context): LogFilesRepository =
        LogFilesRepository(fileTree, FileLogTree.logDirectory(context))
}
