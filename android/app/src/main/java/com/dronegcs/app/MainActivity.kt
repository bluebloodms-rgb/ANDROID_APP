package com.dronegcs.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dronegcs.app.BuildConfig
import com.dronegcs.app.data.logging.FileLogTree
import com.dronegcs.app.data.logging.LogSessions
import com.dronegcs.app.ui.navigation.AppNavHost
import com.dronegcs.app.ui.navigation.NavigationDestinations
import com.dronegcs.app.ui.theme.DroneGCSTheme
import com.dronegcs.app.viewmodel.SettingsViewModel
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    // Same singleton the log manager uses — the session rotation below and
    // the FILES "live file" guard always agree on the current session id.
    @Inject
    lateinit var fileTree: FileLogTree

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // One log file per app OPEN (owner requirement 2026-11-01): the BT
        // foreground service keeps the process alive after the app is closed,
        // so re-launching lands here in the SAME process. A fresh launch
        // (savedInstanceState == null — not a configuration-change
        // recreation) finishes the previous session file and starts a new
        // one; on a cold start DroneGCSApplication.onCreate already did it
        // for this same launch, and LogSessions dedupes the pair. Skipped in
        // the NoLog flavor: nothing is planted, so there is no file to rotate.
        if (BuildConfig.LOGGING) {
            LogSessions.onMainActivityCreate(
                fileTree,
                isFreshLaunch = savedInstanceState == null
            )
        }

        setContent {
            DroneGCSTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    val settingsViewModel = viewModel<SettingsViewModel>()
                    // Tri-state: null while DataStore loads. Hold on the (empty)
                    // splash surface until known, so the welcome screen only ever
                    // appears on the genuine first run — not on every launch.
                    val isFirstRun by settingsViewModel.isFirstRun.collectAsStateWithLifecycle()

                    if (isFirstRun != null) {
                        AppNavHost(
                            startDestination = if (isFirstRun == true) {
                                NavigationDestinations.ONBOARDING
                            } else {
                                NavigationDestinations.MAIN
                            },
                            settingsViewModel = settingsViewModel
                        )
                    }
                }
            }
        }
    }
}
