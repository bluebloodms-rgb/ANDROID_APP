package com.dronegcs.app.ui.components.video

import androidx.camera.view.PreviewView
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dronegcs.app.ui.theme.scaled
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.ui.PlayerView
import com.dronegcs.app.R
import com.dronegcs.app.domain.model.VideoSource
import com.dronegcs.app.viewmodel.CameraViewModel

/**
 * Full-screen video surface: CameraX preview or RTSP stream.
 * Only the active source is composed; binding waits until both the
 * AndroidView exists and the required permission has been granted.
 */
@Composable
fun VideoSurface(
    modifier: Modifier = Modifier.fillMaxSize(),
    cameraViewModel: CameraViewModel,
    cameraPermissionGranted: Boolean = true,
    onTap: ((x: Float, y: Float) -> Unit)? = null
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val videoSource by cameraViewModel.videoSource.collectAsStateWithLifecycle()

    var previewView by remember { mutableStateOf<PreviewView?>(null) }
    var playerView by remember { mutableStateOf<PlayerView?>(null) }

    // ALWAYS read the latest callback at tap time. The pointerInput block below
    // is keyed on Unit (it must not restart on every recomposition), so without
    // rememberUpdatedState it would capture the FIRST composition's `onTap`
    // lambda forever — one whose captured state (e.g. isConnected) is stale.
    // That is exactly why tap-to-position stopped sending while the reticle
    // still appeared: the stale lambda saw isConnected == false.
    val currentOnTap by rememberUpdatedState(onTap)

    val tapModifier = modifier
        .fillMaxSize()
        .pointerInput(Unit) {
            detectTapGestures(
                onTap = { offset -> currentOnTap?.invoke(offset.x, offset.y) }
            )
        }

    Box(modifier = tapModifier) {
        when (val source = videoSource) {
            is VideoSource.PhoneCamera -> {
                if (cameraPermissionGranted) {
                    AndroidView(
                        factory = { ctx ->
                            PreviewView(ctx).apply {
                                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                                scaleType = PreviewView.ScaleType.FILL_CENTER
                                previewView = this
                            }
                        },
                        onRelease = { previewView = null },
                        modifier = Modifier.fillMaxSize()
                    )
                    val error by cameraViewModel.cameraError.collectAsStateWithLifecycle()
                    val isActive by cameraViewModel.isCameraActive.collectAsStateWithLifecycle()
                    if (error != null || !isActive) {
                        ErrorOverlay(
                            message = error ?: "Starting camera…",
                            icon = Icons.Default.VideocamOff
                        )
                    }
                } else {
                    ErrorOverlay(
                        message = "Camera permission is required",
                        icon = Icons.Default.VideocamOff
                    )
                }
            }
            is VideoSource.RtspStream -> {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            useController = false
                            playerView = this
                        }
                    },
                    onRelease = { playerView = null },
                    modifier = Modifier.fillMaxSize()
                )
                val error by cameraViewModel.rtspError.collectAsStateWithLifecycle()
                val isPlaying by cameraViewModel.isRtspPlaying.collectAsStateWithLifecycle()
                val isBuffering by cameraViewModel.rtspBuffering.collectAsStateWithLifecycle()
                if (error != null || (!isPlaying && !isBuffering)) {
                    ErrorOverlay(
                        message = error ?: "Stream not available",
                        icon = Icons.Default.WifiOff
                    )
                } else if (isBuffering) {
                    BufferingOverlay()
                }
            }
            VideoSource.None -> EmptyOverlay()
        }
    }

    // Bind camera once the PreviewView exists and permission is granted
    LaunchedEffect(videoSource, previewView, cameraPermissionGranted, lifecycleOwner) {
        if (videoSource is VideoSource.PhoneCamera && cameraPermissionGranted && previewView != null) {
            cameraViewModel.bindCameraPreview(previewView!!, lifecycleOwner)
        }
    }

    // Bind RTSP player once PlayerView exists
    LaunchedEffect(videoSource, playerView) {
        if (videoSource is VideoSource.RtspStream && playerView != null) {
            cameraViewModel.bindRtspPlayerView(playerView!!)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            cameraViewModel.releaseVideoResources()
        }
    }
}

@Composable
fun ErrorOverlay(
    message: String,
    icon: ImageVector
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.size(220.dp.scaled()),
            shape = RoundedCornerShape(16.dp.scaled()),
            color = Color(0xCC000000)
        ) {
            Column(
                modifier = Modifier.padding(24.dp.scaled()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp.scaled())
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(48.dp.scaled())
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color.White,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
fun BufferingOverlay() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.size(120.dp.scaled()),
            shape = RoundedCornerShape(16.dp.scaled()),
            color = Color(0xCC000000)
        ) {
            Column(
                modifier = Modifier.padding(24.dp.scaled()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp.scaled())
            ) {
                androidx.compose.material3.CircularProgressIndicator(
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(32.dp.scaled())
                )
                Text(
                    text = "Buffering...",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White
                )
            }
        }
    }
}

@Composable
fun EmptyOverlay() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.size(200.dp.scaled()),
            shape = RoundedCornerShape(16.dp.scaled()),
            color = Color(0xCC000000)
        ) {
            Column(
                modifier = Modifier.padding(24.dp.scaled()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp.scaled())
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_drone),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(48.dp.scaled())
                )
                Text(
                    text = "No video source",
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color.White,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}
