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
// The RTSP stack deliberately uses media3's unstable-API surface (RtspClient,
// RtspMediaSource internals): media3 marks RTSP @UnstableApi while it evolves.
// One opt-in for the whole repository class; all usage stays inside here.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class RtspVideoRepository(
    private val context: Context
) {

    // Media3 requires main-thread access; ExoPlayer internally offloads work.
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var player: ExoPlayer? = null
    private var playerView: PlayerView? = null
    private var watchdogJob: Job? = null

    private companion object {
        // Restart the stream after this long stuck in BUFFERING. A drone AP on
        // 2.4 GHz is local; a stall that has not recovered in 6 s is a dead
        // session, not a slow one.
        const val STALL_RESTART_MS = 6_000L
        // Watchdog poll period. This is the granularity of stall detection, so a
        // stall is noticed up to one poll late.
        const val WATCHDOG_POLL_MS = 1_000L
        // Stall restarts allowed before the stream is declared dead. Restarting
        // forever means an unreachable drone looks identical to a slow one: the
        // operator gets an eternal spinner and never learns anything is wrong.
        const val MAX_STALL_RESTARTS = 1
        // TCP connect budget. Bounds the blackhole case — see awaitReachable.
        const val CONNECT_TIMEOUT_MS = 2_000
        // RTSP control-message budget (DESCRIBE/SETUP/PLAY), after the socket
        // connects. NOTE: in media3 1.2.1 this value also drives RtspClient's
        // KEEP-ALIVE interval, not a read timeout — the control reads are only
        // bounded by the OS socket default. Keep it modest for that reason.
        const val CONTROL_TIMEOUT_MS = 2_500L
        const val RTSP_DEFAULT_PORT = 554
        // A host confirmed reachable this recently is not re-probed.
        const val REACHABLE_CACHE_MS = 30_000L
        // After an auto-restore probe FAILED, do not re-probe the same host
        // for this long. Without it, every Activity recreation re-ran the
        // restore → probe → 2 s timeout → error cycle (MK15 2026-10-28: nine
        // probes in 3.5 min while the screen dozed/waked). A manual play()
        // always bypasses the backoff.
        const val AUTO_RETRY_BACKOFF_MS = 5 * 60_000L
        // Live drift (ms) past which playback briefly speeds up to catch up.
        const val CATCH_UP_THRESHOLD_MS = 600L
        // Drift (ms) under which playback returns to normal speed.
        const val CATCH_UP_RELAX_MS = 200L
        const val CATCH_UP_SPEED = 1.1f
        const val CATCH_UP_INTERVAL_MS = 2_000L
    }

    // host:port of the last endpoint that answered a probe, and when. Lets the
    // steady state skip the pre-flight connect entirely — it exists to bound the
    // blackhole case, not to be part of every successful start.
    private var lastReachableHost: String? = null
    private var lastReachableAtMs = 0L

    // Last successfully-started URL, used by the stall watchdog to recover, and
    // to tell a genuine URL change from a re-tap of the same stream.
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

    // When the last reachability probe FAILED (0 = last probe succeeded or
    // none yet). Backs the auto-restore backoff; manual play() clears it.
    @Volatile
    private var lastProbeFailAtMs = 0L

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
                // Media3's own defaults are 50 s / 50 s / 2500 ms / 5000 ms, which
                // for a live RTSP feed means tens of seconds of latency that never
                // recovers. Stay far below them.
                //
                // bufferForPlaybackMs = 0 is the important one: it is a hard delay
                // BEFORE THE FIRST FRAME, not a network cost. At 1000 ms every
                // stream start paid a full second of black before any picture.
                // With 0 the first frame renders as soon as it decodes.
                /* minBufferMs = */ 2000,
                /* maxBufferMs = */ 5000,
                /* bufferForPlaybackMs = */ 0,
                /* bufferForPlaybackAfterRebufferMs = */ 500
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

    /** Live watchdog, two jobs of work:
     *  - while BUFFERING past [STALL_RESTART_MS], restart the stream, but give up
     *    after [MAX_STALL_RESTARTS] so an unreachable stream reports itself
     *    instead of buffering forever;
     *  - while playing, briefly speed up when live drift exceeds
     *    [CATCH_UP_THRESHOLD_MS] so latency does not creep up during a flight.
     *    Startup settings cannot help there — only actually watching the drift can.
     */
    private fun startWatchdog() {
        // Idempotent: restartPlayback() -> startPlayback() -> startWatchdog() would
        // otherwise cancel the running job from inside itself and churn the loop.
        if (watchdogJob?.isActive == true) return
        var bufferingSinceMs = 0L
        var lastCatchUpCheckMs = 0L
        var catchingUp = false
        watchdogJob = mainScope.launch {
            while (isActive) {
                delay(WATCHDOG_POLL_MS)
                val p = player ?: break
                if (!p.playWhenReady) continue
                val now = System.currentTimeMillis()

                // Leaving BUFFERING must always clear the stall clock, before any
                // early continue below — otherwise a stale timestamp from an
                // earlier stall makes the next brief stall look long and triggers
                // a spurious restart.
                if (p.playbackState != ExoPlayer.STATE_BUFFERING) {
                    bufferingSinceMs = 0L
                }

                // --- Live drift correction (only while actually playing) ---
                if (p.playbackState == ExoPlayer.STATE_READY) {
                    // Back to normal speed if we stopped playing for any reason.
                    if (catchingUp) {
                        runCatching { p.setPlaybackSpeed(1.0f) }
                        catchingUp = false
                    }
                    if (now - lastCatchUpCheckMs < CATCH_UP_INTERVAL_MS) continue
                    lastCatchUpCheckMs = now
                    val offsetMs = runCatching { p.currentLiveOffset }.getOrDefault(0L)
                    if (catchingUp) {
                        if (offsetMs <= CATCH_UP_RELAX_MS) {
                            p.setPlaybackSpeed(1.0f)
                            catchingUp = false
                            Timber.d("Live offset ${offsetMs}ms - back to 1.0x")
                        }
                    } else if (offsetMs > CATCH_UP_THRESHOLD_MS) {
                        p.setPlaybackSpeed(CATCH_UP_SPEED)
                        catchingUp = true
                        Timber.w("Live offset ${offsetMs}ms - catching up at ${CATCH_UP_SPEED}x")
                    }
                    continue
                }

                if (p.playbackState != ExoPlayer.STATE_BUFFERING) continue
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
            val endpoint = "$host:$port"
            // Recently-confirmed endpoint: skip the pre-flight connect. This probe
            // exists only to bound the blackhole case; on a working link it was an
            // extra TCP round-trip before every real start.
            if (endpoint == lastReachableHost &&
                System.currentTimeMillis() - lastReachableAtMs < REACHABLE_CACHE_MS
            ) {
                Timber.d("RTSP endpoint recently reachable, skipping probe: $endpoint")
                return@withContext true
            }
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                }
                lastReachableHost = endpoint
                lastReachableAtMs = System.currentTimeMillis()
                lastProbeFailAtMs = 0L
                Timber.d("RTSP endpoint reachable: $endpoint")
                true
            } catch (e: IOException) {
                // The usual case: no route to the drone's subnet, or SYNs dropped.
                lastReachableHost = null
                lastProbeFailAtMs = System.currentTimeMillis()
                Timber.e(e, "RTSP connect failed: $endpoint")
                _buffering.value = false
                _isPlaying.value = false
                _error.value = "Cannot reach $endpoint (${e.javaClass.simpleName})"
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
        // Operator-initiated start: previous stall attempts don't count against
        // it, and a recent auto-restore failure must not block the operator.
        stallRestarts = 0
        lastProbeFailAtMs = 0L
        // A different URL means a different host: do not reuse the cached
        // reachability of the previous one.
        if (lastUrl != rtspUrl) lastReachableHost = null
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

    /**
     * Auto-restore variant of [play] (saved video source on app launch).
     * If the endpoint very recently failed a probe, do NOT retry yet — every
     * Activity recreation used to re-run restore → probe → 2 s timeout →
     * error, and the MK15's doze/wake cycle multiplied that into a probe
     * storm (nine probes in 3.5 min). The video source is still switched, so
     * the UI shows the last error; the operator can always press play, which
     * clears the backoff.
     */
    fun playAuto(rtspUrl: String) {
        val sinceFail = System.currentTimeMillis() - lastProbeFailAtMs
        if (lastProbeFailAtMs > 0L && sinceFail < AUTO_RETRY_BACKOFF_MS) {
            Timber.d(
                "Auto-restore skipped: %s failed a probe %ds ago (backoff %ds) — use play to retry",
                rtspUrl, sinceFail / 1000, AUTO_RETRY_BACKOFF_MS / 1000
            )
            return
        }
        play(rtspUrl)
    }

    fun pause() {
        mainScope.launch { player?.playWhenReady = false }
        _isPlaying.value = false
    }

    fun stop() {
        pendingUrl = null
        requestGeneration++
        watchdogJob?.cancel()
        // Forget the endpoint: we deliberately stopped, so the next start must
        // re-probe rather than trust a reachability claim about a session we
        // just tore down.
        lastReachableHost = null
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
        lastReachableHost = null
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