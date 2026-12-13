package com.fraczekkrzysztof.kamerad.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.fraczekkrzysztof.kamerad.dji.DjiSession
import io.hammerhead.karooext.KarooSystemService
import io.hammerhead.karooext.models.ReleaseBluetooth
import io.hammerhead.karooext.models.RequestBluetooth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Facade between the tiles/app and the DJI camera protocol.
 *
 * Owns the connection policy (leases, retries, backoff, linger), the UI-facing state,
 * preferences and notices. The protocol itself lives in [DjiSession] behind [CameraSession].
 *
 * The camera is only connected (and kept awake) while someone holds a lease via [acquire]:
 * a visible data field, the open app, or a pending button press. After the last lease is
 * released the connection lingers for [LINGER] so page switches don't reconnect.
 */
object CameraController {
    private const val TAG = "Kamerad"

    private const val PREFS = "kamerad"
    private const val KEY_ADDRESS = "address"
    private const val KEY_NAME = "name"
    private const val KEY_SWITCHED_OFF = "switched_off"
    private const val KEY_IDLE_MINUTES = "idle_minutes"
    private const val DEFAULT_IDLE_MINUTES = 5

    /**
     * The app's own Bluetooth lease, apart from the extension's. Karoo 3 switches Bluetooth off
     * unless a lease is held (`io.hammerhead.sensorservice` BluetoothCoordinator), so without this
     * the radio is off while the app is open: no camera is found and no connection can be made.
     */
    private const val BLUETOOTH_LEASE = "kamerad-app"

    private val LINGER = 2.minutes

    /** While the camera cannot be reached, holding the connection adds nothing: let go sooner. */
    private val LINGER_UNREACHABLE = 30.seconds
    private val DIRECT_CONNECT_TIMEOUT = 8.seconds

    private val BACKGROUND_CONNECT_WINDOW = 30.seconds

    /** Nobody waits longer than this for a camera that is switched on while a tile is visible. */
    private val MAX_RETRY_WAIT_WATCHING = 30.seconds

    /** How long the camera may take to report the mode it switched to (it animates its carousel). */
    private val MODE_SWITCH_SETTLE = 2.seconds

    /**
     * Queued quick-switch presses must reach the camera while its carousel is still open. The
     * carousel closes before [MODE_SWITCH_SETTLE] has passed, so pace queued presses by this
     * shorter window; [MODE_SWITCH_SETTLE] stays the upper bound.
     */
    private val QS_CAROUSEL_INTERVAL = 1.seconds

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var appContext: Context
    private lateinit var prefs: SharedPreferences

    // KarooSystemService keeps the application context, not an activity, so the singleton is safe
    @SuppressLint("StaticFieldLeak")
    private lateinit var karooSystem: KarooSystemService

    /** Whether the app holds its Bluetooth lease; see [BLUETOOTH_LEASE]. */
    private val bluetoothLease = MutableStateFlow(false)

    private val _pairedCamera = MutableStateFlow<PairedCamera?>(null)
    val pairedCamera: StateFlow<PairedCamera?> = _pairedCamera.asStateFlow()

    @Volatile
    private var sessionReady = false

    private val _state = MutableStateFlow<CameraState>(CameraState.NotPaired)
    val state: StateFlow<CameraState> = _state.asStateFlow()

    /** User-facing notices (e.g. for in-ride alerts). */
    private val _notices = MutableSharedFlow<Notice>(extraBufferCapacity = 8)
    val notices: SharedFlow<Notice> = _notices.asSharedFlow()

    /** A short [title] carries the message; [detail] is an optional short second line. */
    data class Notice(
        val title: String,
        val detail: String? = null,
        val isError: Boolean,
        /** Overrides the usual 3 s / 8 s display time, e.g. for the brief mode change alert. */
        val durationMs: Long? = null,
    )

    /** Switched off from Kamerad: don't connect until switched on again. */
    private val switchedOff = MutableStateFlow(false)

    /** Minutes without recording after which the camera is switched off; 0 = never. */
    private val _idleMinutes = MutableStateFlow(DEFAULT_IDLE_MINUTES)
    val idleMinutes: StateFlow<Int> = _idleMinutes.asStateFlow()

    /** Counts what the user did with the camera, so the idle timer starts over. */
    private val activity = MutableStateFlow(0)

    /** The camera recorded since it was last switched on: only then does the idle timer run. */
    @Volatile
    private var recordedSinceOn = false

    private val users = MutableStateFlow(0)
    private val actionRunning = AtomicBoolean(false)
    private val qsRequests = Channel<Unit>(Channel.UNLIMITED)
    private val qsPending = AtomicInteger(0)

    /** A quick-switch series is running: tiles must not swap their view under the user's finger. */
    private val _qsActive = MutableStateFlow(false)
    val qsActive: StateFlow<Boolean> = _qsActive.asStateFlow()

    /** Briefly highlights the mode tile after a quick-switch series. */
    private val _qsFlash = MutableStateFlow(false)
    val qsFlash: StateFlow<Boolean> = _qsFlash.asStateFlow()

    /** When the user last asked for a quick switch; used to show the resulting mode. */
    @Volatile
    private var lastQsAt = 0L

    /** Wakes the connection loop from its backoff wait: the user asked for the camera again. */
    private val retryNow = Channel<Unit>(Channel.CONFLATED)

    /** The display is on. A sleeping display has no consumer, so a DJI status stream is paused. */
    private val _screenOn = MutableStateFlow(true)
    private val screenOn: StateFlow<Boolean> = _screenOn.asStateFlow()

    /** Somebody is looking at the camera: a tile or the app is visible and the display is on. */
    private val watching = combine(users.map { it > 0 }, screenOn) { consumers, screen -> consumers && screen }
        .distinctUntilChanged()

    @Volatile
    private var currentSession: CameraSession? = null

    /** DJI keeps its parsed mode/recording state across reconnects, so one session object is reused. */
    private val djiSession by lazy { DjiSession(sessionHost) }

    private val sessionHost = object : CameraSessionHost {
        override val state: StateFlow<CameraState> get() = _state

        override val watching: Flow<Boolean> get() = CameraController.watching

        override val switchedOff: StateFlow<Boolean> get() = CameraController.switchedOff

        override fun setState(state: CameraState) {
            _state.value = state
        }

        override fun updateState(update: (CameraState) -> CameraState) {
            _state.update(update)
        }

        override fun event(message: String) = CameraController.event(message)

        override fun notice(title: String, detail: String?, isError: Boolean, durationMs: Long?) {
            _notices.tryEmit(Notice(title, detail, isError, durationMs))
        }

        override fun markReady() {
            sessionReady = true
        }

        override fun captureModeChanged(name: String, detail: String?) {
            if (qsActive.value || SystemClock.elapsedRealtime() - lastQsAt <= 2_000) {
                _notices.tryEmit(Notice(name, detail, isError = false, durationMs = 1_200L))
            }
        }

        override fun cameraOff(title: String, detail: String, stopReconnecting: Boolean) {
            if (stopReconnecting) CameraController.setSwitchedOff(true)
            _state.value = CameraState.Off
            _notices.tryEmit(Notice(title, detail, isError = true))
        }

        override fun cameraBackOn() {
            _state.value = CameraState.Connected()
        }

        override fun clearSwitchedOff() {
            CameraController.setSwitchedOff(false)
        }
    }

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(KEY_ADDRESS, null)?.let { address ->
            _pairedCamera.value = PairedCamera(address, prefs.getString(KEY_NAME, null) ?: address)
        }
        switchedOff.value = prefs.getBoolean(KEY_SWITCHED_OFF, false)
        _idleMinutes.value = prefs.getInt(KEY_IDLE_MINUTES, DEFAULT_IDLE_MINUTES)
        watchScreen()
        karooSystem = KarooSystemService(appContext)
        karooSystem.connect { connected ->
            // The lease keeps Bluetooth on; ask again after a reconnect if it is still needed
            if (connected && bluetoothLease.value) karooSystem.dispatch(RequestBluetooth(BLUETOOTH_LEASE))
        }
        scope.launch { keepBluetoothOn() }
        scope.launch { manageConnection() }
        scope.launch { watchIdle() }
        scope.launch { watchBluetooth() }
        scope.launch { sendQuickSwitchPresses() }
    }

    /**
     * Holds a Bluetooth lease while the app or a tile is a consumer, and through the connection
     * linger afterwards so releasing the radio does not cut a link that is still wanted. The
     * extension requests its own lease when it runs; this one covers the app screen, where pairing
     * and the connection are set up outside a ride.
     */
    private suspend fun keepBluetoothOn() {
        users.map { it > 0 }.distinctUntilChanged().collectLatest { wanted ->
            if (wanted) {
                setBluetoothLease(true)
            } else {
                // With no camera paired there is no link to keep; otherwise follow the connection linger
                if (_pairedCamera.value != null) delay(lingerFor())
                setBluetoothLease(false)
            }
        }
    }

    private fun setBluetoothLease(wanted: Boolean) {
        if (bluetoothLease.value == wanted) return
        bluetoothLease.value = wanted
        // While Karoo is not connected, its connect callback asks for the lease if it is still wanted
        if (!karooSystem.connected) return
        val effect = if (wanted) RequestBluetooth(BLUETOOTH_LEASE) else ReleaseBluetooth(BLUETOOTH_LEASE)
        if (karooSystem.dispatch(effect)) {
            event(if (wanted) "Requested the Karoo Bluetooth lease" else "Released the Karoo Bluetooth lease")
        }
    }

    /** Logs when the Karoo's Bluetooth switches on or off, as that also ends the connection to the camera. */
    private suspend fun watchBluetooth() {
        bluetoothStateChanges(appContext).collect { state ->
            event("Karoo Bluetooth ${bluetoothStateName(state)}")
        }
    }

    fun setIdleMinutes(minutes: Int) {
        prefs.edit().putInt(KEY_IDLE_MINUTES, minutes).apply()
        _idleMinutes.value = minutes
    }

    private enum class Activity { NOT_CONNECTED, RECORDING, BUSY, IDLE }

    /**
     * Switches the camera off when it has not recorded for [idleMinutes] while connected, so it is not left on
     * (and draining) after a recording. Waking it again is what pressing the shutter already does.
     */
    private suspend fun watchIdle() {
        val camera = _state
            .map { s ->
                when {
                    s !is CameraState.Connected -> Activity.NOT_CONNECTED
                    s.recording -> Activity.RECORDING
                    s.busy -> Activity.BUSY
                    else -> Activity.IDLE
                }
            }
            .distinctUntilChanged()
        combine(camera, _idleMinutes, activity) { c, minutes, _ -> c to minutes }.collectLatest { (c, minutes) ->
            if (c == Activity.RECORDING) recordedSinceOn = true
            if (c == Activity.IDLE && recordedSinceOn && minutes > 0) {
                delay(minutes.minutes)
                event("Not recording for $minutes min: switching the camera off")
                switchOff(announce = true, detail = "Not recording for $minutes min")
            }
        }
    }

    fun acquire() {
        users.update { it + 1 }
        // A tile or the app appeared: don't sit out a long backoff, try at once
        retryNow.trySend(Unit)
    }

    fun release() = users.update { maxOf(0, it - 1) }

    /**
     * Keeps the current state of the display. A sleeping display means nobody is looking at the
     * tiles, so a 2 Hz DJI status stream is not needed until it comes back on.
     */
    private fun watchScreen() {
        _screenOn.value = appContext.getSystemService(PowerManager::class.java)?.isInteractive ?: true
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val on = intent.action == Intent.ACTION_SCREEN_ON
                _screenOn.value = on
                // The user is looking again: don't make them wait out a backoff
                if (on) retryNow.trySend(Unit)
            }
        }
        ContextCompat.registerReceiver(
            appContext,
            receiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    fun setPairedCamera(camera: PairedCamera?) {
        // Kept in the history so an unexpected unpairing can be traced to what triggered it
        if (camera == null) {
            event("Camera forgotten, called from: " + Throwable().stackTrace.drop(1).take(4).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}" })
        } else {
            event("Paired with ${camera.name}")
        }
        prefs.edit().apply {
            if (camera == null) {
                remove(KEY_ADDRESS)
                remove(KEY_NAME)
            } else {
                putString(KEY_ADDRESS, camera.address)
                putString(KEY_NAME, camera.name)
            }
        }.apply()
        setSwitchedOff(false)
        _pairedCamera.value = camera
    }

    private fun setSwitchedOff(off: Boolean) {
        if (off) recordedSinceOn = false
        prefs.edit().putBoolean(KEY_SWITCHED_OFF, off).apply()
        switchedOff.value = off
    }

    /**
     * Starts or stops recording, switching the camera on and connecting first if needed. Returns immediately.
     * @param announce emit a [Notice] on success too (not only on errors)
     */
    fun toggleRecording(announce: Boolean) = runAction("Toggling recording") { connected ->
        // The shutter button is a toggle for the camera: photo in photo mode, record otherwise
        requireSession().shutter()
        if (announce && _state.value is CameraState.Connected) {
            _notices.emit(Notice(if (connected.recording) "Stopping recording" else "Shutter", isError = false))
        }
    }

    /**
     * Cycles the camera's own quick-switch modes. They are configured on the camera, so this also
     * goes through its custom modes, with the settings and names the user gave them.
     */
    fun cycleCaptureMode() {
        if (_state.value !is CameraState.Connected) return
        // Queued: a quick series of taps on the field must not lose presses while one is in flight
        lastQsAt = SystemClock.elapsedRealtime()
        qsPending.incrementAndGet()
        _qsActive.value = true
        if (!qsRequests.trySend(Unit).isSuccess) {
            qsPending.decrementAndGet()
            if (qsPending.get() <= 0) _qsActive.value = false
        }
    }

    /**
     * Sends the quick-switch presses one after another. After each press it waits for the camera to
     * report the new mode: the camera animates its mode carousel and ignores presses made during it,
     * which is why fast taps used to get lost.
     */
    private suspend fun sendQuickSwitchPresses() {
        for (ignored in qsRequests) {
            qsPending.decrementAndGet()
            try {
                if (_state.value !is CameraState.Connected) continue
                val before = _state.value as? CameraState.Connected
                requireSession().cycleMode()
                // Catch the reported mode change when it comes early, but don't sit out the full
                // settle time: the next queued press has to keep the carousel open.
                withTimeoutOrNull(minOf(MODE_SWITCH_SETTLE, QS_CAROUSEL_INTERVAL)) {
                    state.first { current ->
                        current is CameraState.Connected &&
                            (current.captureMode != before?.captureMode || current.userMode != before?.userMode)
                    }
                }
                delay(100)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                event("DJI quick switch failed: ${e.message}")
            } finally {
                if (qsPending.get() <= 0) {
                    // Let the last mode report arrive before the tiles redraw
                    delay(300)
                    if (qsPending.get() <= 0) {
                        // Start the flash before releasing the freeze, so the first redraw is the
                        // highlighted state and the host's one-second update throttle keeps it visible.
                        _qsFlash.value = true
                        _qsActive.value = false
                        scope.launch {
                            delay(1_200)
                            _qsFlash.value = false
                        }
                    }
                }
            }
        }
    }

    /** Switches the camera on (by connecting to it) or off (sleep). Returns immediately. */
    fun togglePower(announce: Boolean) {
        if (switchedOff.value || _state.value !is CameraState.Connected) {
            switchOn(announce)
        } else {
            switchOff(announce)
        }
    }

    private fun switchOn(announce: Boolean) = runAction("Switching on") {
        if (announce) _notices.emit(Notice("Camera switched on", isError = false))
    }

    private fun switchOff(announce: Boolean, detail: String? = null) = runAction("Switching off", wake = false) {
        if ((_state.value as? CameraState.Connected)?.recording == true) {
            event("Stopping the recording before switching off")
            requireSession().shutter()
            withTimeoutOrNull(8.seconds) { state.first { it is CameraState.Connected && !it.recording } }
        }
        requireSession().sleep()
        // Stop connecting, which would wake the camera again
        setSwitchedOff(true)
        if (announce) _notices.emit(Notice("Camera switched off", detail, isError = false))
    }

    /**
     * Runs [action] once the camera is connected (one action at a time).
     * @param wake switch the camera on if it was switched off from Kamerad
     */
    private fun runAction(name: String, wake: Boolean = true, action: suspend (CameraState.Connected) -> Unit) {
        if (!actionRunning.compareAndSet(false, true)) return
        activity.update { it + 1 }
        scope.launch {
            acquire()
            try {
                if (_pairedCamera.value == null) {
                    _notices.emit(Notice("No camera paired", "Pair it in the Kamerad app", isError = true))
                    return@launch
                }
                if (switchedOff.value) {
                    if (!wake) return@launch
                    setSwitchedOff(false)
                }
                val connected = try {
                    // Waking a switched-off camera takes a few seconds longer
                    withTimeout(30.seconds) { state.first { it is CameraState.Connected } } as CameraState.Connected
                } catch (e: TimeoutCancellationException) {
                    // There is no working way to send DJI's wake packet, so a sleeping camera must be switched on by hand
                    _notices.emit(Notice("Camera not connected", "Switch it on with its button", isError = true))
                    return@launch
                }
                action(connected)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "$name failed", e) // with the stack trace for logcat
                EventLog.add("$name failed: ${e.message}")
                _notices.emit(Notice("Camera error", e.message, isError = true))
            } finally {
                release()
                actionRunning.set(false)
            }
        }
    }

    /** The session of the current connection attempt; actions only run while the camera is connected. */
    private fun requireSession(): CameraSession = currentSession ?: throw IllegalStateException("not connected")

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun manageConnection() {
        val wanted = users
            .map { it > 0 }
            .distinctUntilChanged()
            .transformLatest { active ->
                if (!active) delay(lingerFor())
                emit(active)
            }
            .onStart { emit(false) }
            .distinctUntilChanged()
        combine(_pairedCamera, wanted) { camera, want -> camera to want }.collectLatest { (camera, want) ->
            when {
                camera == null -> _state.value = CameraState.NotPaired
                !want -> _state.value = CameraState.Standby
                else -> connectDjiLoop(camera)
            }
        }
    }

    /**
     * How long to keep the camera after the last consumer is gone. A working connection is held for
     * page switches; an unreachable camera has nothing to hold, so let go sooner.
     */
    private fun lingerFor(): Duration =
        if (sessionReady || _state.value is CameraState.Connected || _state.value is CameraState.Starting) {
            LINGER
        } else {
            LINGER_UNREACHABLE
        }

    /**
     * Waits after a failed attempt, backing off further each time. Returns true when a user action
     * interrupted the wait, so the caller can try a direct connection at once.
     */
    private suspend fun waitBeforeRetry(backoff: ConnectionBackoff): Boolean {
        // An acquire() during the attempt is a request to try again immediately
        if (retryNow.tryReceive().isSuccess) {
            backoff.reset()
            return true
        }
        val cap = if (users.value > 0 && _screenOn.value) MAX_RETRY_WAIT_WATCHING else null
        val wait = if (cap != null) backoff.next(cap) else backoff.next()
        val kicked = withTimeoutOrNull(wait) {
            retryNow.receive()
            true
        } ?: false
        if (kicked) backoff.reset()
        return kicked
    }

    /**
     * Connects a DJI camera and keeps the session while the camera sleeps (its Bluetooth link stays up
     * then). A sleeping DJI camera cannot be woken from an Android app: the wake advertisement would
     * have to come from a public own address, which needs a privileged permission. Switching the
     * camera on with its own button drops the link, and the loop reconnects.
     *
     * Do not add wake advertising or data writes while asleep again; see `docs/FINDINGS.md` and
     * `docs/PROTOCOL.md`.
     */
    private suspend fun connectDjiLoop(camera: PairedCamera) {
        var attempt = 0
        val backoff = ConnectionBackoff()
        sessionReady = false
        while (true) {
            if (switchedOff.value) {
                // Switched off from Kamerad: nothing to do until the user asks for the camera again
                _state.value = CameraState.Off
                switchedOff.first { !it }
                // The camera may have been switched on: try a direct connection first
                attempt = 0
                backoff.reset()
            }
            if (!hasBluetoothPermission()) {
                _state.value = CameraState.NoPermission
                delay(5.seconds)
                continue
            }
            _state.value = CameraState.Searching
            val direct = attempt++ % 2 == 0
            val ble = CameraBle(appContext, camera.address, autoConnect = !direct)
            val session = djiSession
            currentSession = session
            try {
                session.run(ble, linkTimeout = if (direct) DIRECT_CONNECT_TIMEOUT else BACKGROUND_CONNECT_WINDOW)
                // A ready session that ended (the camera went away or slept): start over with a direct attempt
                if (sessionReady) {
                    sessionReady = false
                    attempt = 0
                    backoff.reset()
                }
            } catch (e: TimeoutCancellationException) {
                // Setup got no answer in time (e.g. the camera was still booting): retry
                event("DJI setup timed out (${e.message}), trying again")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                event("DJI session error: ${e.message}")
            } finally {
                currentSession = null
                ble.close()
            }
            if (switchedOff.value) continue
            _state.value = CameraState.Searching
            if (waitBeforeRetry(backoff)) attempt = 0
        }
    }

    /** Logs to logcat and to the event history that can be read later (see [EventLog]). */
    private fun event(message: String) {
        Log.i(TAG, message)
        EventLog.add(message)
    }

    fun hasBluetoothPermission(): Boolean {
        val permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        return permissions.all { ContextCompat.checkSelfPermission(appContext, it) == PackageManager.PERMISSION_GRANTED }
    }
}
