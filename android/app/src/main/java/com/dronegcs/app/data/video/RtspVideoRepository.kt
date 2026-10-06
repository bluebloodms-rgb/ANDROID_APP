package com.dronegcs.app.data.video

import android.content.Context
import android.net.Uri
import android.view.Surface
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber

/**
 * Repository for RTSP/UDP video streaming using ExoPlayer (Media3).
 *
 * IMPORTANT: ExoPlayer and PlayerView must only be accessed on the MAIN
 * thread (Media3 asserts this), so all player lifecycle work runs on
 * [mainScope] — not on a background dispatcher.
 */
class RtspVideoRepository(
    private val context: Context
) {

    // Media3 requires main-thread access; ExoPlayer internally offloads work.
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var player: ExoPlayer? = null
    private var playerView: PlayerView? = null
    private var watchdogJob: Job? = null

    private companion object {
        // Restart the stream after this long stuck in BUFFERING.
        const val STALL_RESTART_MS = 10_000L
        // Stall restarts allowed before the stream is declared dead. Restarting
        // forever means an unreachable drone looks identical to a slow one: the
        // operator gets an eternal spinner and never learns anything is wrong.
        const val MAX_STALL_RESTARTS = 1
        // TCP connect budget. Bounds the blackhole case — see awaitReachable.
        const val CONNECT_TIMEOUT_MS = 5_000
        // RTSP DESCRIBE/SETUP/PLAY read timeout, i.e. only AFTER the socket connects.
        const val CONTROL_TIMEOUT_MS = 5_000L
        const val RTSP_DEFAULT_PORT = 554
    }

    // Last successfully-started URL, used by the stall watchdog to recover.
    private var lastUrl: String? = null

    // Consecutive stall restarts since the stream last reached STATE_READY. A field,
    // not watchdog-local state: restartPlayback() re-enters startPlayback(), which
    // starts the watchdog again, so a local counter would reset on every restart and
    // the cap would never trip.
    private var stallRestarts = 0

    // Bumped on every play/stop/release. A connect probe is in flight across a
    // suspension point, so it re-checks this before touching the player — otherwise
    // switching to the camera mid-probe would start RTSP playback afterwards.
    private var requestGeneration = 0

    // URL requested via play() before the player/view was ready (e.g. when the
    // source is restored on app launch before the UI binds the PlayerView).
    private var pendingUrl: String? = null

    // State
    private val _isPlaying = MutableStateFlow(false)
    val isPlaying = _isPlaying.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    private val _buffering = MutableStateFlow(false)
    val buffering = _buffering.asStateFlow()

    fun bindToPlayerView(playerView: PlayerView) {
        this.playerView = playerView
        playerView.useController = false
        playerView.setKeepContentOnPlayerReset(true)
        mainScope.launch {
            // Harden every player path: on some devices/drivers ExoPlayer
            // creation or surface attach can throw (seen on older Androids).
            // The app must never crash — surface the error in the UI instead.
            try {
                ensurePlayer()
                playerView.player = player
                // If play() ran before the view was bound (launch restore path),
                // (re)start the requested stream now that the player exists.
                // MUST go through the reachability probe like every other entry
                // point: the view binds moments after the source flips to RTSP, and
                // calling startPlayback() straight from here raced the probe from
                // play(), starting ExoPlayer's unbounded connect and defeating it.
                pendingUrl?.let { url -> probeAndStart(url, requestGeneration) }
            } catch (t: Throwable) {
                Timber.e(t, "Player bind failed")
                _error.value = "Video init failed: ${t.message ?: t.javaClass.simpleName}"
            }
        }
    }

    private fun ensurePlayer() {
        if (player != null) return
        // Low-latency load control: RTSP is live, buffering more than ~1 s of
        // media adds latency that never recovers (ExoPlayer defaults buffer 50s).
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                // Media3 enforces a hard floor on these values (older builds
                // throw "minBufferMs cannot be less than ..." at player init,
                // killing the stream). Use the smallest ALLOWED values: still
                // far below ExoPlayer's 50s default, so RTSP stays low-latency.
                /* minBufferMs = */ 2000,
                /* maxBufferMs = */ 5000,
                /* bufferForPlaybackMs = */ 1000,
                /* bufferForPlaybackAfterRebufferMs = */ 2000
            )
            .build()
        val exoPlayer = ExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .build()
        // NOTE: media3 1.x has no ExoPlayer.setLiveConfiguration(...) top-level
        // Live-window pinning for RTSP is handled via MediaItem.LiveConfiguration below
        // and the low-buffer LoadControl above keeps us near the live edge.

        exoPlayer.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                _isPlaying.value = (playbackState == ExoPlayer.STATE_READY)
                _buffering.value = (playbackState == ExoPlayer.STATE_BUFFERING)
                // Stream is flowing again: give it a fresh stall budget.
                if (playbackState == ExoPlayer.STATE_READY) stallRestarts = 0
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                Timber.e(error, "ExoPlayer error")
                // The failure is terminal until the operator retries; keep the
                // watchdog from restarting the stream behind their back.
                watchdogJob?.cancel()
                _buffering.value = false
                _error.value = error.message
                _isPlaying.value = false
            }
        })

        player = exoPlayer
        Timber.d("ExoPlayer initialized for RTSP")
    }

    /** Live watchdog: restart the stream if it stalls (TCP can block silently
     *  after a heavy loss burst; auto-recover instead of a frozen image), but give
     *  up after [MAX_STALL_RESTARTS] attempts so an unreachable stream reports
     *  itself instead of buffering forever. */
    private fun startWatchdog() {
        // Idempotent: restartPlayback() -> startPlayback() -> startWatchdog() would
        // otherwise cancel the running job from inside itself and churn the loop.
        if (watchdogJob?.isActive == true) return
        var bufferingSinceMs = 0L
        watchdogJob = mainScope.launch {
            while (isActive) {
                delay(2000)
                val p = player ?: break
                if (!p.playWhenReady) continue
                val now = System.currentTimeMillis()
                if (p.playbackState != ExoPlayer.STATE_BUFFERING) {
                    bufferingSinceMs = 0L
                    continue
                }
                if (bufferingSinceMs == 0L) {
                    bufferingSinceMs = now
                    continue
                }
                if (now - bufferingSinceMs <= STALL_RESTART_MS) continue
                bufferingSinceMs = 0L
                if (stallRestarts >= MAX_STALL_RESTARTS) {
                    Timber.e("RTSP stalled ${STALL_RESTART_MS}ms x$MAX_STALL_RESTARTS - giving up")
                    _buffering.value = false
                    _isPlaying.value = false
                    _error.value = "Stream stalled - no video data after ${stallRestarts + 1} attempts"
                    break
                }
                stallRestarts++
                Timber.w(
                    "RTSP stream stalled >${STALL_RESTART_MS / 1000}s - restarting " +
                        "($stallRestarts/$MAX_STALL_RESTARTS)"
                )
                restartPlayback()
            }
        }
    }

    private fun restartPlayback() {
        val url = pendingUrl ?: lastUrl ?: return
        mainScope.launch { probeAndStart(url, requestGeneration) }
    }

    /**
     * Single entry point for starting a stream: probe reachability first, then
     * hand off to ExoPlayer. Every caller must go through here — calling
     * startPlayback() directly reintroduces the unbounded connect.
     *
     * [generation] is the [requestGeneration] value from when the request was made;
     * the probe suspends, so a stop() or a source switch during the probe must not
     * be followed by playback starting anyway.
     */
    private suspend fun probeAndStart(rtspUrl: String, generation: Int) {
        // Consume the pending request up front, on success AND on failure. Leaving
        // it set made every later PlayerView bind re-run the probe, so an
        // unreachable host produced a burst of identical connect attempts.
        if (pendingUrl == rtspUrl) pendingUrl = null
        if (!awaitReachable(rtspUrl)) return
        if (generation != requestGeneration) return
        startPlayback(rtspUrl)
    }

    /**
     * Probes the RTSP endpoint before handing it to ExoPlayer, bounding the TCP
     * connect ourselves.
     *
     * Media3 opens the socket inside `RtspClient.getSocket()` with no connect
     * timeout (`new Socket(host, port)`), so an unrouted or packet-dropping host
     * blocks in the kernel for the full SYN retry period — ~130 s — with no
     * exception ever raised. `setTimeoutMs` does not help: it only bounds the RTSP
     * reads that happen *after* the connect. That is why an unrouted drone used to
     * sit on "Buffering..." forever while a refused connection failed instantly.
     *
     * A short probe turns the hang into a definite, reportable failure in
     * [CONNECT_TIMEOUT_MS]. The probe socket is closed immediately; ExoPlayer opens
     * its own.
     *
     * Note: `RtspMediaSource.Factory.setSocketFactory` would be the tidier hook, but
     * android.jar omits `javax.net.SocketFactory`, so it is not reachable from Kotlin.
     *
     * Returns true if the endpoint accepted a connection.
     */
    private suspend fun awaitReachable(rtspUrl: String): Boolean =
        withContext(Dispatchers.IO) {
            val uri = Uri.parse(rtspUrl)
            val host = uri.host
            val port = if (uri.port > 0) uri.port else RTSP_DEFAULT_PORT
            if (host.isNullOrBlank()) {
                Timber.e("RTSP url has no host: $rtspUrl")
                _buffering.value = false
                _isPlaying.value = false
                _error.value = "Invalid RTSP url: $rtspUrl"
                return@withContext false
            }
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                }
                Timber.d("RTSP endpoint reachable: $host:$port")
                true
            } catch (e: IOException) {
                // The usual case: no route to the drone's subnet, or SYNs dropped.
                Timber.e(e, "RTSP connect failed: $host:$port")
                _buffering.value = false
                _isPlaying.value = false
                _error.value = "Cannot reach $host:$port (${e.javaClass.simpleName})"
                false
            }
        }

    private fun startPlayback(rtspUrl: String) {
        val exoPlayer = player ?: return
        try {
            val mediaItem = MediaItem.Builder()
                .setUri(rtspUrl)
                // Target the live edge; avoid min/max offset setters — they are
                // validated against the window and can throw on some streams.
                .setLiveConfiguration(
                    androidx.media3.common.MediaItem.LiveConfiguration.Builder()
                        .setTargetOffsetMs(0)
                        .build()
                )
                .build()
            val mediaSource = RtspMediaSource.Factory()
                // RTP over TCP (interleaved): UDP loses packets on the lossy SIYI
                // WiFi link and H.264 renders green/magenta macroblock smear.
                // TCP delivers every packet (or stalls) -> no corruption.
                .setForceUseRtpTcp(true)
                .setTimeoutMs(CONTROL_TIMEOUT_MS)
                .createMediaSource(mediaItem)
            exoPlayer.setMediaSource(mediaSource)
            exoPlayer.prepare()
            exoPlayer.playWhenReady = true
            exoPlayer.setPlaybackSpeed(1.0f)
            _buffering.value = true
            _error.value = null
            lastUrl = rtspUrl
            startWatchdog()
            Timber.d("Starting RTSP stream: $rtspUrl")
        } catch (e: Exception) {
            // Never let a bad URL or blocked transport (cleartext policy on
            // Android 9+) crash the app - surface it in the RTSP dialog instead.
            Timber.e(e, "Failed to start RTSP stream: $rtspUrl")
            _buffering.value = false
            _isPlaying.value = false
            _error.value = "Stream error: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    fun play(rtspUrl: String) {
        pendingUrl = rtspUrl
        // Operator-initiated start: previous stall attempts don't count against it.
        stallRestarts = 0
        val generation = ++requestGeneration
        mainScope.launch {
            try {
                ensurePlayer()
                probeAndStart(rtspUrl, generation)
            } catch (t: Throwable) {
                Timber.e(t, "Failed to start RTSP stream: $rtspUrl")
                pendingUrl = null
                _buffering.value = false
                _isPlaying.value = false
                _error.value = "Stream error: ${t.message ?: t.javaClass.simpleName}"
            }
        }
    }

    fun pause() {
        mainScope.launch { player?.playWhenReady = false }
        _isPlaying.value = false
    }

    fun stop() {
        pendingUrl = null
        requestGeneration++
        watchdogJob?.cancel()
        mainScope.launch {
            player?.stop()
        }
        _isPlaying.value = false
        _buffering.value = false
    }

    fun release() {
        pendingUrl = null
        requestGeneration++
        watchdogJob?.cancel()
        mainScope.launch {
            player?.release()
            player = null
            playerView?.player = null
            playerView = null
        }
        _isPlaying.value = false
        _buffering.value = false
    }

    fun setSurface(surface: Surface?) {
        mainScope.launch { player?.setVideoSurface(surface) }
    }

    fun getCurrentPosition(): Long {
        return player?.currentPosition ?: 0
    }

    fun getDuration(): Long {
        return player?.duration ?: 0
    }
}