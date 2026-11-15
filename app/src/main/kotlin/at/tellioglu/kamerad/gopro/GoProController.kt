package at.tellioglu.kamerad.gopro

import android.Manifest
import android.bluetooth.BluetoothGattCharacteristic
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
import at.tellioglu.kamerad.dji.DjiRSdk
import at.tellioglu.kamerad.dji.DjiUuids
import at.tellioglu.kamerad.dji.RSdkFrame
import at.tellioglu.kamerad.dji.RSdkLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

data class PairedCamera(val address: String, val name: String, val brand: CameraBrand = CameraBrand.GOPRO)

sealed interface CameraState {
    /** No camera has been paired in the Kamerad app yet. */
    data object NotPaired : CameraState

    /** Bluetooth permission has not been granted yet (open the Kamerad app). */
    data object NoPermission : CameraState

    /** Paired, but nobody needs the camera right now, so it's not connected. */
    data object Standby : CameraState

    /** Trying to connect; the camera may be off or out of range. */
    data object Searching : CameraState

    /** The camera has answered (Bluetooth link is up) and is starting up; not ready for commands yet. */
    data object Starting : CameraState

    /**
     * Switched off from Kamerad; not connecting, as that would wake the camera up again.
     * @param canWake the camera wakes up when Kamerad connects; if false (e.g. HERO8) it must be
     *   switched on with its own button
     */
    data class Off(val canWake: Boolean) : CameraState

    data class Connected(
        val recording: Boolean = false,
        /** [SystemClock.elapsedRealtime] when the current recording started. */
        val recordingSince: Long? = null,
        val batteryPercent: Int? = null,
        val busy: Boolean = false,
        /** DJI capture mode (see [DjiRSdk.Status] mode constants), null when unknown. */
        val captureMode: Int? = null,
        /** 0 = the camera's general mode, 1..5 = its custom modes, null when unknown. */
        val userMode: Int? = null,
        /** The mode's settings as read from the status push, e.g. "4K60/RS+". */
        val captureSettings: String? = null,
        /** The camera's own name for the mode (a custom mode's name), null when unknown. */
        val captureModeName: String? = null,
        /** The mode's shooting settings as the camera writes them, e.g. "4K60/RS+". */
        val captureModeParams: String? = null,
    ) : CameraState
}

/**
 * Owns the BLE connection to the paired GoPro.
 *
 * The camera is only connected (and kept awake) while someone holds a lease via [acquire]:
 * a visible data field, the open app, or a pending button press. After the last lease is
 * released the connection lingers for [LINGER] so page switches don't reconnect.
 */
object GoProController {
    private const val TAG = "Kamerad"
    private const val PREFS = "gopro"
    private const val KEY_ADDRESS = "address"
    private const val KEY_NAME = "name"
    private const val KEY_BRAND = "brand"
    private const val KEY_SWITCHED_OFF = "switched_off"
    private const val KEY_MODEL = "model"
    private const val KEY_EMPTY_PERCENT = "empty_percent"
    private const val KEY_EMPTY_AT = "empty_at"
    private const val KEY_LAST_BATTERY = "last_battery"
    private const val KEY_IDLE_MINUTES = "idle_minutes"
    private const val KEY_PRESET = "preset"
    private const val DEFAULT_IDLE_MINUTES = 5

    /** Name the DJI camera remembers Kamerad under (shown on its screen as the pairing token). */
    private const val DJI_PAIRING_ID = "kamerad"

    /** Identity Kamerad presents to the camera as a DJI remote controller (R SDK protocol). */
    private const val DJI_REMOTE_DEVICE_ID = 0x4B4D5244 // "KMRD"
    private val DJI_REMOTE_MAC = byteArrayOf(0x02, 0x00, 0x00, 0x00, 0x00, 0x01)

    private const val PRESS = 0
    private const val RELEASE = 1

    /** A camera that vanishes while its battery was at or below this level has probably run out of battery. */
    private const val EMPTY_BATTERY_THRESHOLD = 10
    private val LINGER = 2.minutes

    /** While the camera cannot be reached, holding the connection adds nothing: let go sooner. */
    private val LINGER_UNREACHABLE = 30.seconds
    private val KEEP_ALIVE_INTERVAL = 3.seconds
    private val READY_TIMEOUT = 20.seconds
    private val DIRECT_CONNECT_TIMEOUT = 8.seconds

    private val RSSI_INTERVAL = 10.seconds
    private val PRESET_POLL_INTERVAL = 5.seconds
    private val ADVERTISING_LISTEN = 10.seconds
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

    /**
     * Status pushes arrive at about 1.5 Hz. A camera that powers itself off stops pushing but keeps
     * the Bluetooth link, so a pause this long means it is off, not that a single frame was lost.
     */
    private val STATUS_SILENCE_TIMEOUT = 10.seconds

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var appContext: Context
    private lateinit var prefs: SharedPreferences

    private val _pairedCamera = MutableStateFlow<PairedCamera?>(null)
    val pairedCamera: StateFlow<PairedCamera?> = _pairedCamera.asStateFlow()

    /** Model name reported by the paired camera, e.g. "HERO8 Black" (remembered, as a sleeping camera can't be asked). */
    /**
     * The camera vanished from Bluetooth (not switched off by Kamerad) while its battery was low: it has
     * probably run out of battery. The camera can't tell this, so it is a guess from the last battery level.
     */
    data class ProbablyEmpty(val percent: Int, val atMillis: Long)

    private val _probablyEmpty = MutableStateFlow<ProbablyEmpty?>(null)
    val probablyEmpty: StateFlow<ProbablyEmpty?> = _probablyEmpty.asStateFlow()

    @Volatile
    private var lastBattery: Int? = null

    @Volatile
    private var sleepRequestedAt = 0L

    @Volatile
    private var sessionReady = false
    private var connectLogged = false

    private var lastLoggedBattery: Int? = null
    private var lastReportedRecording: Boolean? = null

    private var lastDjiRecording: Boolean? = null
    private var lastDjiMode: Int? = null
    private var lastDjiUserMode: Int? = null

    /** The R SDK link of the current DJI session (null when not connected). */
    @Volatile
    private var djiRsdk: RSdkLink? = null

    @Volatile
    private var djiConnected = false

    /** The camera was put to sleep: it keeps the link but must not be sent anything. */
    @Volatile
    private var djiSleeping = false

    /** Device id the camera reported in its connection request; commands must carry it. */
    @Volatile
    private var djiDeviceId = 0

    private val _cameraModel = MutableStateFlow<String?>(null)
    val cameraModel: StateFlow<String?> = _cameraModel.asStateFlow()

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

    /**
     * The camera was switched on again by Kamerad after it switched it off: it wakes up in its default preset
     * (usually video), so the preset it had before is loaded again (see [restorePreset]).
     */
    @Volatile
    private var wokenByUs = false

    /** Minutes without recording after which the camera is switched off; 0 = never. */
    private val _idleMinutes = MutableStateFlow(DEFAULT_IDLE_MINUTES)
    val idleMinutes: StateFlow<Int> = _idleMinutes.asStateFlow()

    /** Counts what the user did with the camera, so the idle timer starts over. */
    private val activity = MutableStateFlow(0)

    /** The camera recorded since it was last switched on: only then does the idle timer run. */
    @Volatile
    private var recordedSinceOn = false

    private val users = MutableStateFlow(0)
    private val commandResponses = MutableSharedFlow<TlvResponse>(extraBufferCapacity = 8)
    private val commandMutex = Mutex()
    private val actionRunning = AtomicBoolean(false)
    private val qsRequests = Channel<Unit>(Channel.UNLIMITED)
    private val qsPending = AtomicInteger(0)

    /** One signal per status push, so the silence watchdog can wait instead of polling. */
    private val djiStatusUpdates = Channel<Unit>(Channel.CONFLATED)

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

    @Volatile
    private var currentBle: GoProBle? = null

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _pairedCamera.value = prefs.getString(KEY_ADDRESS, null)?.let { address ->
            val brandName = prefs.getString(KEY_BRAND, null)
            val brand = if (brandName == CameraBrand.DJI.name) CameraBrand.DJI else CameraBrand.GOPRO
            PairedCamera(address, prefs.getString(KEY_NAME, null) ?: address, brand)
        }
        switchedOff.value = prefs.getBoolean(KEY_SWITCHED_OFF, false)
        _cameraModel.value = prefs.getString(KEY_MODEL, null)
        _idleMinutes.value = prefs.getInt(KEY_IDLE_MINUTES, DEFAULT_IDLE_MINUTES)
        if (prefs.contains(KEY_LAST_BATTERY)) lastBattery = prefs.getInt(KEY_LAST_BATTERY, 0)
        if (prefs.contains(KEY_EMPTY_PERCENT)) {
            _probablyEmpty.value = ProbablyEmpty(prefs.getInt(KEY_EMPTY_PERCENT, 0), prefs.getLong(KEY_EMPTY_AT, 0))
        }
        watchScreen()
        scope.launch { manageConnection() }
        scope.launch { watchIdle() }
        scope.launch { watchBluetooth() }
    }

    /** Logs when the Karoo's Bluetooth switches on or off, as that also ends the connection to the camera. */
    private suspend fun watchBluetooth() {
        bluetoothStateChanges(appContext).collect { state ->
            event("Karoo Bluetooth ${bluetoothStateName(state)}")
        }
        scope.launch { sendQuickSwitchPresses() }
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
                remove(KEY_BRAND)
            } else {
                putString(KEY_ADDRESS, camera.address)
                putString(KEY_NAME, camera.name)
                putString(KEY_BRAND, camera.brand.name)
            }
            remove(KEY_MODEL)
            remove(KEY_EMPTY_PERCENT)
            remove(KEY_EMPTY_AT)
            remove(KEY_LAST_BATTERY)
            remove(KEY_PRESET)
        }.apply()
        _cameraModel.value = null
        _probablyEmpty.value = null
        lastBattery = null
        setSwitchedOff(false)
        _pairedCamera.value = camera
    }

    private fun setSwitchedOff(off: Boolean) {
        if (off) recordedSinceOn = false
        if (!off && switchedOff.value) wokenByUs = true
        prefs.edit().putBoolean(KEY_SWITCHED_OFF, off).apply()
        switchedOff.value = off
    }

    /**
     * Starts or stops recording, switching the camera on and connecting first if needed. Returns immediately.
     * @param announce emit a [Notice] on success too (not only on errors)
     */
    fun toggleRecording(announce: Boolean) = runAction("Toggling recording") { connected ->
        if (isDji()) {
            // The shutter button is a toggle for the camera: photo in photo mode, record otherwise
            sendDjiShutter()
            if (announce && _state.value is CameraState.Connected) {
                _notices.emit(Notice(if (connected.recording) "Stopping recording" else "Shutter", isError = false))
            }
        } else {
            val start = !connected.recording
            setRecording(start)
            if (announce) _notices.emit(Notice(if (start) "Recording started" else "Recording stopped", isError = false))
        }
    }

    /**
     * Cycles the camera's own quick-switch modes. They are configured on the camera, so this also
     * goes through its custom modes, with the settings and names the user gave them.
     */
    fun cycleCaptureMode(announce: Boolean = false) {
        if (!isDji()) {
            if (announce) _notices.tryEmit(Notice("Mode needs a DJI camera", null, isError = true))
            return
        }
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
                if (!isDji() || _state.value !is CameraState.Connected) continue
                val before = _state.value as? CameraState.Connected
                sendDjiKey(DjiRSdk.Key.QUICK_SWITCH, "DJI quick switch", pressRelease = true)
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
        if (isDji()) {
            if ((_state.value as? CameraState.Connected)?.recording == true) {
                event("Stopping the recording before switching off")
                sendDjiShutter()
                withTimeoutOrNull(8.seconds) { state.first { it is CameraState.Connected && !it.recording } }
            }
            setDjiPower(off = true)
            // Stop connecting, which would wake the camera again
            setSwitchedOff(true)
            if (announce) _notices.emit(Notice("Camera switched off", detail, isError = false))
            return@runAction
        }
        // The camera rejects "sleep" while it is recording: stop the recording first and let it finish saving
        if ((_state.value as? CameraState.Connected)?.recording == true) {
            event("Stopping the recording before switching off")
            setRecording(false)
            withTimeoutOrNull(8.seconds) { state.first { it is CameraState.Connected && !it.recording && !it.busy } }
        }
        // A HERO8 doesn't report a preset changed on the camera: ask for it, so the wake brings back the right one
        askForPreset()
        delay(500)
        sleepWithRetry()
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
                    _notices.emit(
                        if (isDji()) {
                            // An app cannot send DJI's wake packet, so a sleeping camera must be switched on by hand
                            Notice("Camera not connected", "Switch it on with its button", isError = true)
                        } else {
                            Notice("Camera not found", "Is it switched on?", isError = true)
                        },
                    )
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

    /** Asks the camera for its active preset; the answer is remembered in [onQueryResponse]. */
    private suspend fun askForPreset() {
        try {
            currentBle?.write(GoProUuids.QUERY, GoProCommands.getStatus(GoProStatus.ACTIVE_PRESET))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // the preset is only remembered for the next wake: never fail because of it
        }
    }

    /** Puts the camera to sleep; it may still refuse for a moment while it finishes saving a recording. */
    private suspend fun sleepWithRetry() {
        sleepRequestedAt = SystemClock.elapsedRealtime()
        repeat(6) { attempt ->
            event("Sleep")
            try {
                sendCommand(GoProCommands.SLEEP_COMMAND, GoProCommands.SLEEP)
                return
            } catch (e: IllegalStateException) {
                // "command rejected": camera busy
                if (attempt == 5) throw e
                event("Camera not ready to sleep yet: ${e.message}")
                delay(1.seconds)
            }
        }
    }

    private suspend fun setRecording(on: Boolean) {
        event("Shutter ${if (on) "on" else "off"}")
        sendCommand(GoProCommands.shutter(on), GoProCommands.SET_SHUTTER)
        // Optimistic update; the camera's status push confirms it shortly after
        _state.update { current ->
            if (current is CameraState.Connected) {
                current.copy(recording = on, recordingSince = if (on) SystemClock.elapsedRealtime() else null)
            } else {
                current
            }
        }
    }

    /** Writes a command and waits for the camera's response to [commandId]. */
    private suspend fun sendCommand(command: ByteArray, commandId: Int): TlvResponse {
        val ble = currentBle ?: throw IllegalStateException("not connected")
        return commandMutex.withLock {
            coroutineScope {
                val response = async(start = CoroutineStart.UNDISPATCHED) {
                    commandResponses.first { it.id == commandId }
                }
                ble.write(GoProUuids.COMMAND, command)
                val result = withTimeout(5.seconds) { response.await() }
                if (result.status != 0) throw IllegalStateException("command rejected (status ${result.status})")
                result
            }
        }
    }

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
                camera.brand == CameraBrand.DJI -> connectDjiLoop(camera)
                else -> manageGoProConnection(camera)
            }
        }
    }

    /**
     * GoPro: switched off from Kamerad means not connecting, as connecting would wake it up.
     * (A DJI camera is handled inside [connectDjiLoop]: it keeps its Bluetooth link while asleep, so
     * the session must survive switching it off.)
     */
    /**
     * How long to keep the camera after the last consumer is gone. A working connection is held for
     * page switches; an unreachable camera has nothing to hold, so let go sooner.
     */
    private fun lingerFor(): Duration {
        // The shorter release is a DJI optimisation; GoPro keeps its previous behaviour unchanged.
        if (_pairedCamera.value?.brand != CameraBrand.DJI) return LINGER
        return if (sessionReady || _state.value is CameraState.Connected || _state.value is CameraState.Starting) {
            LINGER
        } else {
            LINGER_UNREACHABLE
        }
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

    private suspend fun manageGoProConnection(camera: PairedCamera) {
        combine(switchedOff, _cameraModel) { off, model -> off to model }.collectLatest { (off, model) ->
            if (off) {
                _state.value = CameraState.Off(canWake = canWakeOverBle(model))
            } else {
                connectLoop(camera)
            }
        }
    }

    /**
     * Keeps trying to connect while the camera is wanted. Android's background connection (autoConnect) is
     * patient but slow (10 to 30 s was normal), a direct connection is quick when the camera is advertising
     * but gives up. So the two alternate, starting with a direct attempt.
     */
    private suspend fun connectLoop(camera: PairedCamera) {
        if (camera.brand == CameraBrand.DJI) {
            connectDjiLoop(camera)
            return
        }
        var attempt = 0
        // A session cancelled because the camera was no longer wanted didn't lose its connection
        sessionReady = false
        while (true) {
            if (!hasBluetoothPermission()) {
                _state.value = CameraState.NoPermission
                delay(5.seconds)
                continue
            }
            _state.value = CameraState.Searching
            val direct = attempt++ % 2 == 0
            val ble = GoProBle(appContext, camera.address, autoConnect = !direct)
            try {
                runSession(ble, direct, linkTimeout = if (direct) DIRECT_CONNECT_TIMEOUT else BACKGROUND_CONNECT_WINDOW)
            } catch (e: CameraNotAnsweringException) {
                // Only the first miss is logged: hundreds of identical lines would push out what matters
                if (attempt == 1) event("No answer from the camera, trying again until it answers")
                if (attempt >= 3) noteUnreachable()
                if (attempt == 3 || attempt % 20 == 0) checkAdvertising(camera, firstCheck = attempt == 3)
                continue
            } catch (e: TimeoutCancellationException) {
                // A step of the setup got no answer (e.g. while the camera shows a notice): a failed attempt, not a cancellation
                event("Camera did not answer during setup (${e.message}), trying again")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                event("Camera session ended: ${e.message}")
            } finally {
                currentBle = null
                ble.close()
            }
            if (sessionReady) {
                sessionReady = false
                noteConnectionLost()
                // After a lost connection start over with a direct attempt, also when the session ended with an
                // error (e.g. a failed write): otherwise the first miss isn't logged and the advertising check comes late
                attempt = 0
            }
            _state.value = CameraState.Searching
            delay(5.seconds)
        }
    }

    /**
     * Connects a DJI camera and keeps the session while the camera sleeps (its Bluetooth link stays up
     * then). A sleeping DJI camera cannot be woken from an Android app: the wake advertisement would
     * have to come from a public own address, which needs a privileged permission. Switching the
     * camera on with its own button drops the link, and the loop reconnects.
     *
     * Do not add wake advertising or data writes while asleep again; see `DJI_KNOWN_ISSUES.md` and
     * `docs/DJI_PROTOCOL.md`.
     */
    private suspend fun connectDjiLoop(camera: PairedCamera) {
        var attempt = 0
        val backoff = ConnectionBackoff()
        sessionReady = false
        while (true) {
            if (switchedOff.value) {
                // Switched off from Kamerad: nothing to do until the user asks for the camera again
                _state.value = CameraState.Off(canWake = false)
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
            val ble = GoProBle(appContext, camera.address, autoConnect = !direct)
            currentBle = ble
            try {
                runDjiSession(ble, camera, linkTimeout = if (direct) DIRECT_CONNECT_TIMEOUT else BACKGROUND_CONNECT_WINDOW)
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
                currentBle = null
                ble.close()
            }
            if (switchedOff.value) continue
            _state.value = CameraState.Searching
            if (waitBeforeRetry(backoff)) attempt = 0
        }
    }

    private suspend fun runDjiSession(ble: GoProBle, camera: PairedCamera, linkTimeout: Duration) = coroutineScope {
        event("Connecting to DJI Action (${camera.address})...")
        val started = SystemClock.elapsedRealtime()
        fun elapsed() = "${(SystemClock.elapsedRealtime() - started) / 1000.0} s"

        val answered = ble.connect(linkTimeout, onLinkUp = {
            _state.value = CameraState.Starting
            event("DJI link up after ${elapsed()}")
        })
        if (!answered) {
            event("DJI camera not answering within timeout")
            return@coroutineScope
        }

        event("DJI services discovered after ${elapsed()}")

        try {
            ble.requestMtu(247)
            event("DJI MTU ${ble.mtu}")
        } catch (e: Exception) {
            event("DJI MTU request failed: ${e.message}")
        }

        val link = RSdkLink(
            send = { bytes -> ble.write(DjiUuids.COMMAND_WRITE, bytes, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) },
            log = { event(it) },
        )
        djiRsdk = link
        djiConnected = false
        djiSleeping = false

        launch(start = CoroutineStart.UNDISPATCHED) {
            ble.notifications.collect { (uuid, data) -> link.onNotification(uuid, data) }
        }

        try {
            ble.enableNotifications(DjiUuids.PAIRING_AND_TELEMETRY)
            event("DJI notifications enabled on 0xFFF4")
        } catch (e: Exception) {
            event("DJI failed subscribing to 0xFFF4: ${e.message}")
        }
        try {
            ble.enableNotifications(DjiUuids.COMMAND_WRITE)
        } catch (_: Exception) {
            // notifications may only be available on 0xFFF4
        }

        launch(start = CoroutineStart.UNDISPATCHED) {
            for (frame in link.incoming) {
                when {
                    frame.cmdSet == DjiRSdk.CmdSet.GENERAL &&
                        frame.cmdId == DjiRSdk.CmdId.CONNECTION_REQUEST &&
                        frame.payload.size >= 29 -> onDjiConnectionRequest(link, frame)
                    frame.cmdSet == DjiRSdk.CmdSet.CAMERA && frame.cmdId == DjiRSdk.CmdId.STATUS_PUSH ->
                        onDjiRSdkStatus(frame.payload)
                    frame.cmdSet == DjiRSdk.CmdSet.CAMERA && frame.cmdId == DjiRSdk.CmdId.STATUS_PUSH_V2 ->
                        onDjiModeInfo(frame.payload)
                }
            }
        }

        delay(200)
        val verify = kotlin.random.Random.nextInt(0x10000) and 0xFFFF
        link.send(
            DjiRSdk.CmdSet.GENERAL,
            DjiRSdk.CmdId.CONNECTION_REQUEST,
            DjiRSdk.connectionRequest(DJI_REMOTE_DEVICE_ID, DJI_REMOTE_MAC, verifyMode = 0, verifyData = verify),
            DjiRSdk.CmdType.WAIT_RESULT,
        )
        event("DJI RSDK connection request sent (code 0x%04X)".format(verify))

        val connected = withTimeoutOrNull(30.seconds) {
            while (!djiConnected) delay(200)
            true
        } ?: false
        if (!connected) event("DJI RSDK not connected within 30 s")

        if (_state.value !is CameraState.Connected) {
            _state.value = CameraState.Connected(recording = false, batteryPercent = lastBattery, captureMode = lastDjiMode)
        }
        sessionReady = true
        event("DJI Action ready after ${elapsed()}")

        val watching = combine(users.map { it > 0 }, screenOn) { consumers, screen -> consumers && screen }
            .distinctUntilChanged()

        // The camera pushes its status at 2 Hz (fixed). Pause it while nobody is looking: no tile /
        // no app, or the display is off. Resubscribing makes the camera push the current status at
        // once, so the tiles are up to date when they come back.
        launch {
            watching.collect { watchingNow ->
                if (!djiConnected || djiSleeping || switchedOff.value) return@collect
                link.send(
                    DjiRSdk.CmdSet.CAMERA,
                    DjiRSdk.CmdId.STATUS_SUBSCRIPTION,
                    DjiRSdk.statusSubscription(
                        pushMode = if (watchingNow) DjiRSdk.PushMode.PERIODIC_AND_CHANGE else DjiRSdk.PushMode.OFF,
                    ),
                    DjiRSdk.CmdType.WAIT_RESULT,
                )
            }
        }

        // A camera that powers itself off stops pushing status while the Bluetooth link stays up, so
        // without this the tiles would keep showing it as Connected until a command goes unanswered.
        // Only the subscription being on proves silence, and the watchdog sends nothing: a camera
        // that is off must not be woken with commands.
        launch {
            watching.collectLatest { watchingNow ->
                if (!watchingNow || !djiConnected || djiSleeping || switchedOff.value) return@collectLatest
                // A signal left over from before the pause would hide the first timeout
                while (djiStatusUpdates.tryReceive().isSuccess) { }
                while (true) {
                    val status = withTimeoutOrNull(STATUS_SILENCE_TIMEOUT) { djiStatusUpdates.receive() }
                    if (status != null) continue
                    if (djiSleeping || switchedOff.value) return@collectLatest
                    if (_state.value is CameraState.Connected) noteDjiSilent()
                }
            }
        }

        // Asleep (switched off from Kamerad): the Bluetooth link stays up, but the camera must not be
        // sent anything. It can only be woken with its own button (an app cannot send the wake packet
        // from a public address); switching it on drops the link, and the loop reconnects.
        launch(start = CoroutineStart.UNDISPATCHED) {
            switchedOff.collect { off ->
                if (off) {
                    _state.value = CameraState.Off(canWake = false)
                    event("DJI asleep, keeping the link")
                }
            }
        }
        ble.disconnected.await()
        if (switchedOff.value) {
            // The camera was switched on with its button: it drops the link when it wakes
            event("DJI link gone while asleep (camera switched on?)")
            setSwitchedOff(false)
        }

        event("DJI disconnected (${describeDisconnect(ble.disconnectStatus)})")
        djiRsdk = null
        djiConnected = false
        djiSleeping = false
        coroutineContext.cancelChildren()
    }

    /** Handles the camera's connection request (`00/19`, verify_mode 2) that completes the handshake. */
    private suspend fun onDjiConnectionRequest(link: RSdkLink, frame: RSdkFrame) {
        val cameraDeviceId = DjiRSdk.readIntLE(frame.payload, 0)
        val verifyMode = frame.payload[26].toInt() and 0xFF
        val result = (frame.payload[27].toInt() and 0xFF) or ((frame.payload[28].toInt() and 0xFF) shl 8)
        event("DJI RSDK camera 0x%08X, verify_mode=%d, result=%d".format(cameraDeviceId, verifyMode, result))
        if (verifyMode != 2) return
        djiDeviceId = cameraDeviceId
        if (result != 0) {
            event("DJI RSDK connection rejected by the camera")
            return
        }
        link.respond(frame, DjiRSdk.connectionResponse(DJI_REMOTE_DEVICE_ID, retCode = 0, cameraNumber = 0))
        djiConnected = true
        event("DJI RSDK connected")
        // The initial subscription is sent once the session is ready, and only while somebody is
        // watching (see the subscription collector in runDjiSession).
    }

    /** Camera status push (`1D/02`): battery, capture mode and recording state. */
    private fun onDjiRSdkStatus(payload: ByteArray) {
        // Any status frame proves the camera is alive, even when this payload cannot be parsed
        djiStatusUpdates.trySend(Unit)
        val status = DjiRSdk.Status.parse(payload) ?: return
        if (_state.value is CameraState.Off && !djiSleeping && !switchedOff.value) {
            // A status frame after the silence: the camera did not power off after all
            event("DJI status is back: camera is on")
            _state.value = CameraState.Connected()
        }
        if (status.battery in 0..100) {
            if (lastBattery != status.battery) prefs.edit().putInt(KEY_LAST_BATTERY, status.battery).apply()
            lastBattery = status.battery
            val logged = lastLoggedBattery
            if (logged == null || status.battery != logged && (status.battery <= 20 || kotlin.math.abs(status.battery - logged) >= 10)) {
                lastLoggedBattery = status.battery
                event("DJI battery: ${status.battery}%")
            }
        }
        if (status.mode != lastDjiMode || status.userMode != lastDjiUserMode) {
            lastDjiMode = status.mode
            lastDjiUserMode = status.userMode
            val custom = if (status.userMode in 1..5) ", custom mode ${status.userMode}" else ""
            event("DJI capture mode: ${DjiRSdk.Status.modeName(status.mode)}$custom")
            if (qsActive.value || SystemClock.elapsedRealtime() - lastQsAt <= 2_000) {
                val name = if (status.userMode in 1..5) {
                    "C${status.userMode}"
                } else {
                    DjiRSdk.Status.modeName(status.mode)
                }
                val detail = DjiRSdk.Status.settingsText(status.mode, status.resolution, status.fps, status.eis)
                _notices.tryEmit(Notice(name, detail, isError = false, durationMs = 1_200L))
            }
        }
        val recording = status.recording
        if (recording != lastDjiRecording) {
            lastDjiRecording = recording
            event("DJI reports: ${if (recording) "recording" else "not recording"}")
        }
        val busy = status.status == DjiRSdk.Status.PRE_RECORDING
        _state.update { current ->
            if (current !is CameraState.Connected) return@update current
            current.copy(
                recording = recording,
                busy = busy,
                batteryPercent = if (status.battery in 0..100) status.battery else current.batteryPercent,
                captureMode = status.mode,
                userMode = status.userMode,
                captureSettings = DjiRSdk.Status.settingsText(status.mode, status.resolution, status.fps, status.eis),
                // The old name/settings belong to the previous mode until a new 1D/06 arrives
                captureModeName = if (status.mode == current.captureMode && status.userMode == current.userMode) {
                    current.captureModeName
                } else {
                    null
                },
                captureModeParams = if (status.mode == current.captureMode && status.userMode == current.userMode) {
                    current.captureModeParams
                } else {
                    null
                },
                recordingSince = when {
                    !recording -> null
                    status.recordSeconds in 1..86400 -> SystemClock.elapsedRealtime() - status.recordSeconds * 1000L
                    else -> current.recordingSince ?: SystemClock.elapsedRealtime()
                },
            )
        }
    }

    /** The mode's own name and shooting settings (`1D/06`), e.g. a custom mode and "4K60/RS+". */
    private fun onDjiModeInfo(payload: ByteArray) {
        val info = DjiRSdk.ModeInfo.parse(payload) ?: return
        event("DJI mode info: ${info.name ?: "?"} / ${info.params ?: "?"}")
        _state.update { current ->
            if (current is CameraState.Connected) {
                current.copy(captureModeName = info.name, captureModeParams = info.params)
            } else {
                current
            }
        }
    }

    private fun isDji() = _pairedCamera.value?.brand == CameraBrand.DJI

    /** Short press of the camera's shutter button: starts/stops recording or takes a photo. */
    private suspend fun sendDjiShutter(snapshot: Boolean = false) {
        sendDjiKey(
            if (snapshot) DjiRSdk.Key.SNAPSHOT else DjiRSdk.Key.RECORD,
            if (snapshot) "DJI snapshot press" else "DJI shutter press",
        )
    }

    /**
     * Reports a button press; false when the camera did not answer (asleep).
     * @param pressRelease send a physical press and release instead of a single short-press event
     *   (the camera's QS button only reacts to the former)
     */
    private suspend fun sendDjiKey(key: Int, what: String, pressRelease: Boolean = false): Boolean {
        val link = djiRsdk ?: throw IllegalStateException("DJI link not ready")
        if (!djiConnected) throw IllegalStateException("DJI not connected")
        event(what)
        if (pressRelease) {
            val press = link.request(
                DjiRSdk.CmdSet.GENERAL,
                DjiRSdk.CmdId.KEY_REPORT,
                DjiRSdk.keyReport(key, DjiRSdk.KeyReportMode.PRESS_RELEASE, PRESS),
                timeout = 3.seconds,
            )
            delay(80)
            val release = link.request(
                DjiRSdk.CmdSet.GENERAL,
                DjiRSdk.CmdId.KEY_REPORT,
                DjiRSdk.keyReport(key, DjiRSdk.KeyReportMode.PRESS_RELEASE, RELEASE),
                timeout = 3.seconds,
            )
            if (press == null || release == null) {
                noteDjiAsleep()
                return false
            }
            return true
        }
        val answer = link.request(
            DjiRSdk.CmdSet.GENERAL,
            DjiRSdk.CmdId.KEY_REPORT,
            DjiRSdk.keyReport(key),
            timeout = 3.seconds,
        )
        if (answer == null) {
            noteDjiAsleep()
            return false
        }
        return true
    }

    /**
     * A sleeping camera keeps the Bluetooth link but answers nothing, so a command that gets no reply
     * means it fell asleep on its own. It can only be woken with its own button (Android cannot send
     * DJI's wake packet), so say so instead of silently doing nothing.
     */
    private fun noteDjiAsleep() {
        event("DJI camera does not answer (asleep)")
        djiSleeping = true
        setSwitchedOff(true)
        _state.value = CameraState.Off(canWake = false)
        _notices.tryEmit(Notice("Camera is asleep", "Switch it on with its button", isError = true))
    }

    /**
     * The camera stopped pushing status while the subscription is active: it powered itself off and
     * kept the Bluetooth link. Show it as off without sending anything, so the UI does not stay on
     * the last status. A later status frame brings it back if this was only a pause.
     */
    private fun noteDjiSilent() {
        event("DJI status silent for ${STATUS_SILENCE_TIMEOUT.inWholeSeconds} s: camera is off")
        _state.value = CameraState.Off(canWake = false)
        _notices.tryEmit(Notice("Camera is off", "Switch it on with its button", isError = true))
    }

    private suspend fun setDjiPower(off: Boolean) {
        val link = djiRsdk ?: throw IllegalStateException("DJI link not ready")
        if (!djiConnected) throw IllegalStateException("DJI not connected")
        event(if (off) "DJI sleep" else "DJI normal power")
        if (off) djiSleeping = true
        try {
            link.send(
                DjiRSdk.CmdSet.GENERAL,
                DjiRSdk.CmdId.POWER_MODE,
                DjiRSdk.powerMode(if (off) DjiRSdk.PowerMode.SLEEP else DjiRSdk.PowerMode.NORMAL),
                DjiRSdk.CmdType.WAIT_RESULT,
            )
        } catch (e: Exception) {
            if (off) djiSleeping = false
            throw e
        }
    }

    private var lastAdvertisingHeard: Boolean? = null

    /**
     * During an outage: is the camera still advertising? Heard: it is in range but doesn't accept the
     * connection; not heard: it is out of range or has stopped advertising. Logged when the answer changes.
     */
    private suspend fun checkAdvertising(camera: PairedCamera, firstCheck: Boolean) {
        val rssi = try {
            listenForCamera(appContext, camera.address, ADVERTISING_LISTEN)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            event("Could not listen for the camera: ${e.message} (Karoo Bluetooth: ${currentBluetoothState(appContext)})")
            return
        }
        val heard = rssi != null
        if (!firstCheck && heard == lastAdvertisingHeard) return
        lastAdvertisingHeard = heard
        event(
            if (rssi != null) "Camera is advertising ($rssi dBm) but does not accept the connection"
            else "Camera not heard advertising for ${ADVERTISING_LISTEN.inWholeSeconds} s: out of range or not advertising",
        )
    }

    private fun describeDisconnect(status: Int?): String = when (status) {
        null -> "closed by Kamerad"
        8 -> "status 8: link timed out, weak signal or out of range"
        19 -> "status 19: ended by the camera"
        22 -> "status 22: ended by the Karoo"
        62 -> "status 62: link could not be set up"
        133 -> "status 133: Bluetooth error"
        else -> "status $status"
    }

    /** Logs to logcat and to the event history that can be read later (see [EventLog]). */
    private fun event(message: String) {
        Log.i(TAG, message)
        EventLog.add(message)
    }

    /** A working connection ended; if the camera was not switched off by us and its battery was low, it is probably empty. */
    private fun noteConnectionLost() {
        val percent = lastBattery
        val switchedOffByUs = SystemClock.elapsedRealtime() - sleepRequestedAt < 15_000 || switchedOff.value
        if (!switchedOffByUs && percent != null && percent <= EMPTY_BATTERY_THRESHOLD) {
            event("Camera vanished at $percent% battery: probably empty")
            setProbablyEmpty(ProbablyEmpty(percent, System.currentTimeMillis()))
        } else if (!switchedOffByUs && percent != null) {
            event("Camera shut down or lost at $percent% battery (more than $EMPTY_BATTERY_THRESHOLD% left): not a plain empty battery")
        } else {
            event("Connection to the camera lost (last battery level: ${percent ?: "unknown"}%, switched off by us: $switchedOffByUs)")
        }
    }

    /**
     * The camera does not answer although we want it: if its last known battery level was low and we did not
     * switch it off, it is probably empty (also when the connection was lost while the app was not running).
     */
    private fun noteUnreachable() {
        val percent = lastBattery ?: return
        val switchedOffByUs = SystemClock.elapsedRealtime() - sleepRequestedAt < 15_000 || switchedOff.value
        if (switchedOffByUs || percent > EMPTY_BATTERY_THRESHOLD || _probablyEmpty.value != null) return
        event("Camera not answering, last battery level was $percent%: probably empty")
        setProbablyEmpty(ProbablyEmpty(percent, System.currentTimeMillis()))
    }

    private fun setProbablyEmpty(value: ProbablyEmpty?) {
        if (_probablyEmpty.value == value) return
        _probablyEmpty.value = value
        prefs.edit().apply {
            if (value == null) {
                remove(KEY_EMPTY_PERCENT)
                remove(KEY_EMPTY_AT)
            } else {
                putInt(KEY_EMPTY_PERCENT, value.percent)
                putLong(KEY_EMPTY_AT, value.atMillis)
            }
        }.apply()
    }

    /** The camera didn't answer within the time allowed for this connection attempt. */
    private class CameraNotAnsweringException : Exception()

    private suspend fun runSession(ble: GoProBle, direct: Boolean, linkTimeout: Duration) = coroutineScope {
        val commandPackets = PacketAccumulator()
        val queryPackets = PacketAccumulator()
        launch(start = CoroutineStart.UNDISPATCHED) {
            ble.notifications.collect { (uuid, data) ->
                when (uuid) {
                    GoProUuids.COMMAND_RESPONSE ->
                        commandPackets.accept(data)?.let(TlvResponse::parse)?.let { commandResponses.emit(it) }
                    GoProUuids.QUERY_RESPONSE ->
                        queryPackets.accept(data)?.let(TlvResponse::parse)?.let(::onQueryResponse)
                }
            }
        }

        // Only logged once per outage: the attempts repeat every few seconds and would fill the history
        if (!connectLogged) {
            connectLogged = true
            event("Connecting to camera")
        }
        val started = SystemClock.elapsedRealtime()
        fun elapsed() = "${(SystemClock.elapsedRealtime() - started) / 1000.0} s"
        val answered = ble.connect(linkTimeout, onLinkUp = {
            // The camera has answered; it may take a few more seconds until it is ready
            _state.value = CameraState.Starting
            event("Camera answered (link up) after ${elapsed()}")
        })
        if (!answered) throw CameraNotAnsweringException()
        event("Camera services discovered after ${elapsed()}")
        ble.enableNotifications(GoProUuids.COMMAND_RESPONSE)
        ble.enableNotifications(GoProUuids.SETTING_RESPONSE)
        ble.enableNotifications(GoProUuids.QUERY_RESPONSE)
        currentBle = ble
        // Stay in "Starting" until the camera accepts commands: right after waking up it still rejects them
        val justWokeUp = awaitCameraReady()
        // Before "Connected", so a REC tap that woke the camera captures in the restored preset
        if (justWokeUp || wokenByUs) restorePreset()
        wokenByUs = false
        _state.value = CameraState.Connected()
        sessionReady = true
        connectLogged = false
        lastLoggedBattery = null
        lastReportedRecording = null
        setProbablyEmpty(null)
        event("Camera ready after ${elapsed()}")
        ble.write(
            GoProUuids.QUERY,
            GoProCommands.registerStatusUpdates(
                GoProStatus.BUSY,
                GoProStatus.ENCODING,
                GoProStatus.VIDEO_DURATION,
                GoProStatus.BATTERY_PERCENT,
                GoProStatus.ACTIVE_PRESET,
            ),
        )

        launch {
            while (true) {
                delay(KEEP_ALIVE_INTERVAL)
                ble.write(GoProUuids.SETTING, GoProCommands.KEEP_ALIVE)
            }
        }

        // A HERO8 reports its preset only when asked (HERO11: also pushed when it changes)
        launch {
            while (true) {
                delay(PRESET_POLL_INTERVAL)
                askForPreset()
            }
        }

        // The signal strength before a lost connection tells a weak link (distance, body in the way) from other causes
        var lastRssi: Int? = null
        var weakestRssi: Int? = null
        launch {
            while (true) {
                delay(RSSI_INTERVAL)
                try {
                    val rssi = ble.readRssi()
                    lastRssi = rssi
                    weakestRssi = minOf(weakestRssi ?: rssi, rssi)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // only a diagnostic: never end the session because of it
                }
            }
        }

        ble.disconnected.await()
        val signal = lastRssi?.let { ", signal before: $it dBm, weakest $weakestRssi dBm" } ?: ""
        event("Camera disconnected (${describeDisconnect(ble.disconnectStatus)}$signal, Karoo Bluetooth: ${currentBluetoothState(appContext)})")
        coroutineContext.cancelChildren()
    }

    /**
     * Loads the preset the camera had when Kamerad last saw it (e.g. photo), as a camera that wakes up starts in
     * its default preset (usually video). Only after a wake: a camera that was already on may have been switched
     * to another preset by hand on purpose.
     */
    private suspend fun restorePreset() {
        if (!prefs.contains(KEY_PRESET)) return
        val preset = prefs.getInt(KEY_PRESET, 0)
        repeat(3) { attempt ->
            try {
                sendCommand(GoProCommands.loadPreset(preset), GoProCommands.LOAD_PRESET)
                event("Loaded the camera's last preset again (${presetName(preset)})")
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // e.g. the preset was deleted on the camera: it stays in its default preset
                if (attempt == 2) event("Could not load the camera's last preset (${presetName(preset)}): ${e.message}")
                delay(500)
            }
        }
    }

    private fun presetName(id: Int) = "id 0x${Integer.toHexString(id)}"

    /**
     * Waits until the camera accepts commands, by asking it for its model (e.g. "HERO8 Black", remembered).
     * A camera that has just woken up answers "not ready" for a moment; gives up after [READY_TIMEOUT]
     * and carries on, so a camera that never answers this command isn't blocked.
     * @return the camera had just woken up (it didn't accept the first request)
     */
    private suspend fun awaitCameraReady(): Boolean {
        val started = SystemClock.elapsedRealtime()
        var attempts = 0
        while (true) {
            attempts++
            try {
                val model = parseModelName(sendCommand(GoProCommands.GET_HARDWARE_INFO_COMMAND, GoProCommands.GET_HARDWARE_INFO).payload)
                event("Camera model: $model (accepted commands after $attempts attempt(s))")
                if (model != null && model != _cameraModel.value) {
                    prefs.edit().putString(KEY_MODEL, model).apply()
                    _cameraModel.value = model
                }
                return attempts > 1
            } catch (e: TimeoutCancellationException) {
                // No answer within the command timeout: try again like any other failure
                event("Camera didn't answer (attempt $attempts)")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                event("Camera not ready yet (attempt $attempts): ${e.message}")
            }
            if (SystemClock.elapsedRealtime() - started > READY_TIMEOUT.inWholeMilliseconds) {
                event("Camera never accepted the model request; carrying on")
                return true
            }
            delay(500)
        }
    }

    private fun onQueryResponse(response: TlvResponse) {
        if (response.status != 0) return
        if (response.id !in setOf(GoProCommands.QUERY_GET_STATUS, GoProCommands.QUERY_REGISTER_STATUS, GoProCommands.QUERY_STATUS_PUSH)) return
        val values = response.values()
        // The duration is pushed every second (and with junk values while idle), so don't log it
        values.filterKeys { it != GoProStatus.VIDEO_DURATION }.takeIf { it.isNotEmpty() }?.let { logged ->
            Log.d(TAG, "Status: " + logged.entries.joinToString { (id, value) -> "$id=${value.toUnsignedInt()}" })
        }
        values[GoProStatus.BATTERY_PERCENT]?.let {
            val percent = it.toUnsignedInt().toInt()
            if (lastBattery != percent) prefs.edit().putInt(KEY_LAST_BATTERY, percent).apply()
            lastBattery = percent
            // Every 10 %, and every single step when it gets low: the trail before a battery runs out
            val logged = lastLoggedBattery
            if (logged == null || percent != logged && (percent <= 20 || kotlin.math.abs(percent - logged) >= 10)) {
                lastLoggedBattery = percent
                event("Camera battery: $percent%")
            }
        }
        values[GoProStatus.ACTIVE_PRESET]?.let {
            val preset = it.toUnsignedInt().toInt()
            if (!prefs.contains(KEY_PRESET) || prefs.getInt(KEY_PRESET, 0) != preset) {
                prefs.edit().putInt(KEY_PRESET, preset).apply()
                event("Camera preset: ${presetName(preset)}")
            }
        }
        values[GoProStatus.ENCODING]?.let {
            val recording = it.toUnsignedInt() != 0L
            if (recording != lastReportedRecording) {
                lastReportedRecording = recording
                event("Camera reports: ${if (recording) "recording" else "not recording"}")
            }
        }
        _state.update { current ->
            if (current !is CameraState.Connected) return@update current
            var next: CameraState.Connected = current
            values[GoProStatus.BUSY]?.let { next = next.copy(busy = it.toUnsignedInt() != 0L) }
            values[GoProStatus.BATTERY_PERCENT]?.let { next = next.copy(batteryPercent = it.toUnsignedInt().toInt()) }
            values[GoProStatus.ENCODING]?.let { encoding ->
                val recording = encoding.toUnsignedInt() != 0L
                next = next.copy(
                    recording = recording,
                    recordingSince = when {
                        !recording -> null
                        else -> next.recordingSince ?: SystemClock.elapsedRealtime()
                    },
                )
            }
            values[GoProStatus.VIDEO_DURATION]?.let { duration ->
                val seconds = duration.toUnsignedInt()
                // Ignore implausible values (seen while idle); a recording is shorter than a day
                if (next.recording && seconds < 24 * 3600) {
                    next = next.copy(recordingSince = SystemClock.elapsedRealtime() - seconds * 1000)
                }
            }
            next
        }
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
