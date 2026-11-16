package at.tellioglu.kamerad.gopro

import android.os.SystemClock
import at.tellioglu.kamerad.camera.CameraNotAnsweringException
import at.tellioglu.kamerad.camera.CameraSession
import at.tellioglu.kamerad.camera.CameraSessionHost
import at.tellioglu.kamerad.camera.CameraState
import at.tellioglu.kamerad.camera.CameraBle
import at.tellioglu.kamerad.camera.describeDisconnect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Open GoPro BLE session: TLV handshake, status registration, keep-alive, signal strength. */
class GoProSession(
    private val host: CameraSessionHost,
    /** Returns whether Kamerad switched the camera on, and clears the flag. */
    private val consumeWokenByUs: () -> Boolean = { false },
) : CameraSession {
    private lateinit var ble: CameraBle
    private val commandResponses = MutableSharedFlow<TlvResponse>(extraBufferCapacity = 8)
    private val commandMutex = Mutex()

    private var lastLoggedBattery: Int? = null
    private var lastReportedRecording: Boolean? = null

    override suspend fun run(ble: CameraBle, linkTimeout: Duration) = coroutineScope {
        this@GoProSession.ble = ble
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

        val started = SystemClock.elapsedRealtime()
        fun elapsed() = "${(SystemClock.elapsedRealtime() - started) / 1000.0} s"
        val answered = ble.connect(linkTimeout, onLinkUp = {
            // The camera has answered; it may take a few more seconds until it is ready
            host.setState(CameraState.Starting)
            host.event("Camera answered (link up) after ${elapsed()}")
        })
        if (!answered) throw CameraNotAnsweringException()
        host.event("Camera services discovered after ${elapsed()}")
        ble.enableNotifications(GoProUuids.COMMAND_RESPONSE)
        ble.enableNotifications(GoProUuids.SETTING_RESPONSE)
        ble.enableNotifications(GoProUuids.QUERY_RESPONSE)
        // Stay in "Starting" until the camera accepts commands: right after waking up it still rejects them
        val justWokeUp = awaitCameraReady()
        val wokenByUs = consumeWokenByUs()
        // Before "Connected", so a REC tap that woke the camera captures in the restored preset
        if (justWokeUp || wokenByUs) restorePreset()
        host.setState(CameraState.Connected())
        host.markReady()
        lastLoggedBattery = null
        lastReportedRecording = null
        host.event("Camera ready after ${elapsed()}")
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

        // A HERO8 reports its preset only when asked (HERO11: also pushed when it changes)
        launch {
            while (true) {
                delay(PRESET_POLL_INTERVAL)
                askForPreset()
            }
        }

        launch {
            while (true) {
                delay(KEEP_ALIVE_INTERVAL)
                ble.write(GoProUuids.SETTING, GoProCommands.KEEP_ALIVE)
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
        host.event("Camera disconnected (${describeDisconnect(ble.disconnectStatus)}$signal)")
        coroutineContext.cancelChildren()
    }

    override suspend fun shutter() {
        val start = (host.state.value as? CameraState.Connected)?.recording != true
        host.event("Shutter ${if (start) "on" else "off"}")
        sendCommand(GoProCommands.shutter(start), GoProCommands.SET_SHUTTER)
        // Optimistic update; the camera's status push confirms it shortly after
        host.updateState { current ->
            if (current is CameraState.Connected) {
                current.copy(recording = start, recordingSince = if (start) SystemClock.elapsedRealtime() else null)
            } else {
                current
            }
        }
    }

    override suspend fun sleep() {
        // A HERO8 doesn't report a preset changed on the camera: ask for it, so the wake brings back the right one
        askForPreset()
        delay(500)
        repeat(6) { attempt ->
            host.event("Sleep")
            try {
                sendCommand(GoProCommands.SLEEP_COMMAND, GoProCommands.SLEEP)
                return
            } catch (e: IllegalStateException) {
                // "command rejected": camera busy
                if (attempt == 5) throw e
                host.event("Camera not ready to sleep yet: ${e.message}")
                delay(1.seconds)
            }
        }
    }

    override suspend fun cycleMode() {
        throw UnsupportedOperationException("GoPro capture modes are switched on the camera itself")
    }

    /** Writes a command and waits for the camera's response to [commandId]. */
    private suspend fun sendCommand(command: ByteArray, commandId: Int): TlvResponse = commandMutex.withLock {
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
                host.event("Camera model: $model (accepted commands after $attempts attempt(s))")
                if (model != null) host.rememberModel(model)
                return attempts > 1
            } catch (e: TimeoutCancellationException) {
                // No answer within the command timeout: try again like any other failure
                host.event("Camera didn't answer (attempt $attempts)")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                host.event("Camera not ready yet (attempt $attempts): ${e.message}")
            }
            if (SystemClock.elapsedRealtime() - started > READY_TIMEOUT.inWholeMilliseconds) {
                host.event("Camera never accepted the model request; carrying on")
                return true
            }
            delay(500)
        }
    }

    /** Asks the camera for its active preset; the answer is remembered in [onQueryResponse]. */
    private suspend fun askForPreset() {
        try {
            ble.write(GoProUuids.QUERY, GoProCommands.getStatus(GoProStatus.ACTIVE_PRESET))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // the preset is only remembered for the next wake: never fail because of it
        }
    }

    /**
     * Loads the preset the camera had when Kamerad last saw it (e.g. photo), as a camera that wakes up starts in
     * its default preset (usually video). Only after a wake: a camera that was already on may have been switched
     * to another preset by hand on purpose.
     */
    private suspend fun restorePreset() {
        val preset = host.lastPreset() ?: return
        repeat(3) { attempt ->
            try {
                sendCommand(GoProCommands.loadPreset(preset), GoProCommands.LOAD_PRESET)
                host.event("Loaded the camera's last preset again (${presetName(preset)})")
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // e.g. the preset was deleted on the camera: it stays in its default preset
                if (attempt == 2) host.event("Could not load the camera's last preset (${presetName(preset)}): ${e.message}")
                delay(500)
            }
        }
    }

    private fun presetName(id: Int) = "id 0x${Integer.toHexString(id)}"

    private fun onQueryResponse(response: TlvResponse) {
        if (response.status != 0) return
        if (response.id !in setOf(GoProCommands.QUERY_GET_STATUS, GoProCommands.QUERY_REGISTER_STATUS, GoProCommands.QUERY_STATUS_PUSH)) return
        val values = response.values()
        // The duration is pushed every second (and with junk values while idle), so don't log it
        values.filterKeys { it != GoProStatus.VIDEO_DURATION }.takeIf { it.isNotEmpty() }?.let { logged ->
            android.util.Log.d(TAG, "Status: " + logged.entries.joinToString { (id, value) -> "$id=${value.toUnsignedInt()}" })
        }
        values[GoProStatus.BATTERY_PERCENT]?.let {
            val percent = it.toUnsignedInt().toInt()
            host.rememberBattery(percent)
            // Every 10 %, and every single step when it gets low: the trail before a battery runs out
            val logged = lastLoggedBattery
            if (logged == null || percent != logged && (percent <= 20 || kotlin.math.abs(percent - logged) >= 10)) {
                lastLoggedBattery = percent
                host.event("Camera battery: $percent%")
            }
        }
        values[GoProStatus.ACTIVE_PRESET]?.let {
            host.rememberPreset(it.toUnsignedInt().toInt())
        }
        values[GoProStatus.ENCODING]?.let {
            val recording = it.toUnsignedInt() != 0L
            if (recording != lastReportedRecording) {
                lastReportedRecording = recording
                host.event("Camera reports: ${if (recording) "recording" else "not recording"}")
            }
        }
        host.updateState { current ->
            if (current !is CameraState.Connected) return@updateState current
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

    companion object {
        private const val TAG = "Kamerad"
        private val KEEP_ALIVE_INTERVAL = 3.seconds
        private val RSSI_INTERVAL = 10.seconds
        private val READY_TIMEOUT = 20.seconds
        private val PRESET_POLL_INTERVAL = 5.seconds
    }
}
