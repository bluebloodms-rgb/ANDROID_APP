package com.dronegcs.app.data.bluetooth

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.dronegcs.app.MainActivity
import com.dronegcs.app.R
import com.dronegcs.app.domain.model.Command
import com.dronegcs.app.domain.model.ConnectionState
import com.dronegcs.app.domain.protocol.MavlinkProtocol
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber
import java.io.IOException
import java.util.UUID
import kotlin.concurrent.thread

/**
 * Foreground Service for Bluetooth SPP (RFCOMM) communication
 * Handles connection, reading, and writing to the flight controller
 */
@AndroidEntryPoint
class BluetoothSppService : Service() {

    @Inject lateinit var link: BluetoothLink

    private val binder = LocalBinder()

    // Coroutine scope for service operations
    private var serviceScope: CoroutineScope = CoroutineScope(Dispatchers.IO)
    private var readJob: Job? = null
    private var connectJob: Job? = null
    private var connectWatchdogJob: Job? = null

    /** Set by the connect watchdog so the IOException handler can say WHY. */
    @Volatile
    private var connectTimedOut = false

    // Bluetooth objects
    private var bluetoothSocket: BluetoothSocket? = null
    private var bluetoothDevice: BluetoothDevice? = null
    private var isConnected = false

    // Notification
    private val NOTIFICATION_ID = 1001
    private val CHANNEL_ID = "bluetooth_spp_channel"

    inner class LocalBinder : Binder() {
        fun getService(): BluetoothSppService = this@BluetoothSppService
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        // Must enter foreground immediately after startForegroundService()
        // or Android 12+ throws ForegroundServiceDidNotStartInTimeException
        startForeground(NOTIFICATION_ID, buildNotification())
        startWriteWorker()
        Timber.d("BluetoothSppService created")
    }

    override fun onBind(intent: Intent): IBinder {
        return binder
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        when (action) {
            ACTION_CONNECT -> {
                val device = intent.getParcelableExtra<BluetoothDevice>(EXTRA_DEVICE)
                device?.let { connect(it) }
            }
            ACTION_DISCONNECT -> disconnect()
            ACTION_SEND_BYTES -> {
                val bytes = intent.getByteArrayExtra(EXTRA_BYTES)
                bytes?.let { link.sendRaw(it) }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        disconnectInternal()
        serviceScope.cancel()
        stopForeground(true)
        Timber.d("BluetoothSppService destroyed")
    }

    // --- Public API ---

    fun connect(device: BluetoothDevice) {
        // Tear down whatever is in flight or active FIRST. Overlapping
        // connects used to race on bluetoothSocket: the old job's late
        // `bluetoothSocket = socket` assignment overwrote the new socket, and
        // a stale connect() completing later could publish Connected and
        // resurrect a connection the user had already cancelled.
        disconnectInternal()
        connectTimedOut = false

        try {
            link.publishState(ConnectionState.Connecting(device.name))
            bluetoothDevice = device

            connectJob = serviceScope.launch {
                val socket = try {
                    device.createRfcommSocketToServiceRecord(UUID.fromString(MavlinkProtocol.SPP_UUID))
                } catch (e: SecurityException) {
                    Timber.e(e, "Missing BLUETOOTH_CONNECT permission")
                    link.publishState(ConnectionState.Error("Bluetooth permission missing"))
                    return@launch
                }

                bluetoothSocket = socket

                try {
                    // THE blocking call. createRfcommSocketToServiceRecord()
                    // above is instant — the old withTimeoutOrNull(10s) wrapped
                    // IT instead of this connect(), so a wedged RFCOMM
                    // peer (accepts ACL, never completes the channel — HANDOFF
                    // §4) blocked this thread FOREVER: no timeout, and plain
                    // coroutine cancel() cannot unblock it. The watchdog below
                    // aborts it the only way possible: socket.close().
                    socket.connect()

                    // connect() is not a suspension point: if the user (or a
                    // newer connect()) superseded us while we were blocked,
                    // silently drop this socket instead of publishing state.
                    if (!isActive || bluetoothSocket !== socket) {
                        Timber.d("Stale RFCOMM connect completed after being superseded — discarded")
                        closeAsync(socket)
                        return@launch
                    }

                    isConnected = true
                    link.publishState(ConnectionState.Connected(device.name ?: "Unknown", device.address))
                    Timber.d("Connected to ${device.name} (${device.address})")
                    startReadLoop()
                    // Write worker is started ONCE in onCreate(); starting a
                    // second one here duplicated every frame sent (two workers
                    // racing on the same channel) and the disconnect path only
                    // cancelled one of them.
                    updateNotification()
                } catch (e: IOException) {
                    Timber.e(e, "Connection failed")
                    val stale = bluetoothSocket
                    if (stale === socket || stale == null) {
                        // We still own the slot: report and clean up.
                        bluetoothSocket = null
                        closeAsync(stale ?: socket)
                        link.publishState(
                            if (connectTimedOut) ConnectionState.Error("Connect timed out (radio not accepting)")
                            else ConnectionState.Error("Connection failed: ${e.message}")
                        )
                    } else {
                        // A newer connect() owns bluetoothSocket now — just
                        // discard this socket without touching shared state.
                        closeAsync(socket)
                    }
                    connectTimedOut = false
                }
            }

            // Connect watchdog: the RFCOMM connect can block forever on a
            // wedged radio; socket.close() from here turns it into an
            // IOException on the connect thread → normal error path.
            connectWatchdogJob = serviceScope.launch {
                delay(CONNECT_TIMEOUT_MS)
                if (connectJob?.isActive == true && !isConnected) {
                    Timber.w("RFCOMM connect timed out after ${CONNECT_TIMEOUT_MS}ms — closing socket to abort")
                    connectTimedOut = true
                    closeAsync(bluetoothSocket)
                }
            }
        } catch (e: SecurityException) {
            Timber.e(e, "SecurityException in connect()")
            link.publishState(ConnectionState.Error("Bluetooth permission missing"))
        }
    }

    fun disconnect() {
        disconnectInternal()
        link.publishState(ConnectionState.Disconnected("User disconnected"))
        updateNotification()
    }

    fun sendCommand(command: Command) {
        val text = command.toStatustextString()
        val frame = MavlinkProtocol.encodeStatustext(text)
        link.sendRaw(frame)
        Timber.d("Sent command: $text")
    }

    fun sendRaw(bytes: ByteArray) {
        link.sendRaw(bytes)
    }

    // --- Private Implementation ---

    private fun startReadLoop() {
        readJob = serviceScope.launch(Dispatchers.IO) {
            val inputStream = bluetoothSocket?.inputStream ?: return@launch
            val buffer = ByteArray(1024)
            val accumulatedBuffer = java.io.ByteArrayOutputStream()
            var loggedFirstRx = false

            while (isConnected && coroutineContext.isActive) {
                try {
                    val bytesRead = inputStream.read(buffer)
                    if (bytesRead > 0) {
                        if (!loggedFirstRx) {
                            Timber.d("First data received from flight controller: $bytesRead bytes")
                            loggedFirstRx = true
                        }
                        accumulatedBuffer.write(buffer, 0, bytesRead)
                        // Emit accumulated data for MAVLink parsing
                        val data = accumulatedBuffer.toByteArray()
                        link.publishData(data)
                        accumulatedBuffer.reset()
                    }
                } catch (e: IOException) {
                    if (isConnected) {
                        Timber.e(e, "Read error")
                        handleDisconnect("Read error: ${e.message}")
                    }
                    break
                }
            }
        }
    }

    private fun startWriteWorker() {
        // The worker owns the §9a invariant: one instance, started once in
        // onCreate(), never cancelled, survives write errors and reconnects.
        SppWriteWorker(
            outgoing = link.outgoing,
            isConnected = { isConnected },
            write = { bytes ->
                bluetoothSocket?.outputStream?.let { out ->
                    out.write(bytes)
                    out.flush()
                }
            },
            onWriteError = { e ->
                Timber.e(e, "Write error")
                handleDisconnect("Write error: ${e.message}")
            },
            onStalled = {
                Timber.w("Write stalled past limit — closing link to force reconnect")
                handleDisconnect("Write stalled (radio not draining)")
            },
            scope = serviceScope,
        )
    }

    private fun handleDisconnect(reason: String) {
        if (!isConnected) return
        isConnected = false
        // Publish BEFORE closing: BluetoothSocket.close() can block on a wedged
        // stack (observed on the MK15, Android 9 — both loops errored at
        // 13:33:17 and the Disconnected state never got published, so
        // auto-reconnect never fired and the UI stayed "Connected" while TX
        // was dead). State first, always; the close runs off-thread and only
        // touches the socket captured here, so a slow close can also never
        // race a reconnect's fresh socket.
        link.publishState(ConnectionState.Disconnected(reason))
        updateNotification()
        val stale = bluetoothSocket
        bluetoothSocket = null
        closeAsync(stale)
    }

    private fun disconnectInternal() {
        isConnected = false
        connectJob?.cancel()
        connectWatchdogJob?.cancel()
        readJob?.cancel()
        // Deliberately NOT touching the write worker: the single SppWriteWorker
        // started in onCreate() must outlive disconnects (it drops frames while
        // !isConnected and picks them up again on the next connection).
        val stale = bluetoothSocket
        bluetoothSocket = null
        closeAsync(stale)
        bluetoothDevice = null
    }

    /** Close off-thread: a hung close must never block state publication or onDestroy. */
    private fun closeAsync(sock: BluetoothSocket?) {
        thread(start = true, isDaemon = true, name = "spp-close") { closeQuietly(sock) }
    }

    private fun closeQuietly(sock: BluetoothSocket?) {
        sock ?: return
        try {
            sock.close()
        } catch (e: IOException) {
            Timber.w(e, "Error closing socket")
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Bluetooth SPP Connection",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows Bluetooth connection status to flight controller"
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val state = link.currentState()
        val contentTitle = when (state) {
            is ConnectionState.Connected -> "Connected to ${state.deviceName}"
            is ConnectionState.Connecting -> "Connecting to ${state.deviceName}..."
            is ConnectionState.Error -> "Connection Error"
            else -> "Drone GCS ready"
        }

        val contentText = when (state) {
            is ConnectionState.Connected -> "Flight controller link active"
            is ConnectionState.Connecting -> "Establishing RFCOMM connection..."
            is ConnectionState.Error -> state.message
            else -> "Waiting for Bluetooth connection"
        }

        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(contentTitle)
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_bluetooth)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    private fun updateNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
    }

    // --- Intent Actions ---
    companion object {
        const val ACTION_CONNECT = "com.dronegcs.app.ACTION_CONNECT"
        const val ACTION_DISCONNECT = "com.dronegcs.app.ACTION_DISCONNECT"
        const val ACTION_SEND_COMMAND = "com.dronegcs.app.ACTION_SEND_COMMAND"
        const val ACTION_SEND_BYTES = "com.dronegcs.app.ACTION_SEND_BYTES"
        const val EXTRA_DEVICE = "device"
        const val EXTRA_COMMAND = "command"
        const val EXTRA_BYTES = "bytes"

        /** The connect() watchdog aborts an RFCOMM connect still blocked after this. */
        const val CONNECT_TIMEOUT_MS = 10_000L
    }
}