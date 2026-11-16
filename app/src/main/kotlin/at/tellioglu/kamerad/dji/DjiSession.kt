package at.tellioglu.kamerad.dji

import android.bluetooth.BluetoothGattCharacteristic
import android.os.SystemClock
import at.tellioglu.kamerad.camera.CameraSession
import at.tellioglu.kamerad.camera.CameraSessionHost
import at.tellioglu.kamerad.camera.CameraState
import at.tellioglu.kamerad.camera.GoProBle
import at.tellioglu.kamerad.camera.describeDisconnect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * DJI Osmo Action session over the R SDK protocol (`0xAA` frames on `0xFFF4`/`0xFFF5`):
 * connection handshake, status subscription, shutter, quick-switch and sleep.
 *
 * A DJI camera keeps its Bluetooth link while asleep and cannot be woken from an Android app
 * (see `DJI_KNOWN_ISSUES.md`), so the session survives a sleep and only its own button wakes it.
 */
class DjiSession(private val host: CameraSessionHost) : CameraSession {
    /** Identity Kamerad presents to the camera as a DJI remote controller (R SDK protocol). */
    private val remoteDeviceId = 0x4B4D5244 // "KMRD"
    private val remoteMac = byteArrayOf(0x02, 0x00, 0x00, 0x00, 0x00, 0x01)

    private var link: RSdkLink? = null
    private var connected = false

    /** The camera was put to sleep: it keeps the link but must not be sent anything. */
    private var sleeping = false

    /** One signal per status push, so the silence watchdog can wait instead of polling. */
    private val statusUpdates = Channel<Unit>(Channel.CONFLATED)

    private var lastRecording: Boolean? = null
    private var lastMode: Int? = null
    private var lastUserMode: Int? = null
    private var lastLoggedBattery: Int? = null

    override suspend fun run(ble: GoProBle, linkTimeout: Duration) = coroutineScope {
        host.event("Connecting to DJI Action (${ble.address})...")
        val started = SystemClock.elapsedRealtime()
        fun elapsed() = "${(SystemClock.elapsedRealtime() - started) / 1000.0} s"

        val answered = ble.connect(linkTimeout, onLinkUp = {
            host.setState(CameraState.Starting)
            host.event("DJI link up after ${elapsed()}")
        })
        if (!answered) {
            host.event("DJI camera not answering within timeout")
            return@coroutineScope
        }

        host.event("DJI services discovered after ${elapsed()}")

        try {
            ble.requestMtu(247)
            host.event("DJI MTU ${ble.mtu}")
        } catch (e: Exception) {
            host.event("DJI MTU request failed: ${e.message}")
        }

        val link = RSdkLink(
            send = { bytes -> ble.write(DjiUuids.COMMAND_WRITE, bytes, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) },
            log = { host.event(it) },
        )
        this@DjiSession.link = link
        connected = false
        sleeping = false

        launch(start = CoroutineStart.UNDISPATCHED) {
            ble.notifications.collect { (uuid, data) -> link.onNotification(uuid, data) }
        }

        try {
            ble.enableNotifications(DjiUuids.PAIRING_AND_TELEMETRY)
            host.event("DJI notifications enabled on 0xFFF4")
        } catch (e: Exception) {
            host.event("DJI failed subscribing to 0xFFF4: ${e.message}")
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
                        frame.payload.size >= 29 -> onConnectionRequest(link, frame)
                    frame.cmdSet == DjiRSdk.CmdSet.CAMERA && frame.cmdId == DjiRSdk.CmdId.STATUS_PUSH ->
                        onStatus(frame.payload)
                    frame.cmdSet == DjiRSdk.CmdSet.CAMERA && frame.cmdId == DjiRSdk.CmdId.STATUS_PUSH_V2 ->
                        onModeInfo(frame.payload)
                }
            }
        }

        delay(200)
        val verify = kotlin.random.Random.nextInt(0x10000) and 0xFFFF
        link.send(
            DjiRSdk.CmdSet.GENERAL,
            DjiRSdk.CmdId.CONNECTION_REQUEST,
            DjiRSdk.connectionRequest(remoteDeviceId, remoteMac, verifyMode = 0, verifyData = verify),
            DjiRSdk.CmdType.WAIT_RESULT,
        )
        host.event("DJI RSDK connection request sent (code 0x%04X)".format(verify))

        val cameraConnected = withTimeoutOrNull(30.seconds) {
            while (!connected) delay(200)
            true
        } ?: false
        if (!cameraConnected) host.event("DJI RSDK not connected within 30 s")

        if (host.state.value !is CameraState.Connected) {
            host.setState(CameraState.Connected(recording = false, batteryPercent = host.lastBattery(), captureMode = lastMode))
        }
        host.markReady()
        host.event("DJI Action ready after ${elapsed()}")

        val watching = host.watching

        // The camera pushes its status at 2 Hz (fixed). Pause it while nobody is looking: no tile /
        // no app, or the display is off. Resubscribing makes the camera push the current status at
        // once, so the tiles are up to date when they come back.
        launch {
            watching.collect { watchingNow ->
                if (!connected || sleeping || host.switchedOff.value) return@collect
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
                if (!watchingNow || !connected || sleeping || host.switchedOff.value) return@collectLatest
                // A signal left over from before the pause would hide the first timeout
                while (statusUpdates.tryReceive().isSuccess) { }
                while (true) {
                    val status = withTimeoutOrNull(STATUS_SILENCE_TIMEOUT) { statusUpdates.receive() }
                    if (status != null) continue
                    if (sleeping || host.switchedOff.value) return@collectLatest
                    if (host.state.value is CameraState.Connected) noteSilent()
                }
            }
        }

        // Asleep (switched off from Kamerad): the Bluetooth link stays up, but the camera must not be
        // sent anything. It can only be woken with its own button (an app cannot send the wake packet
        // from a public address); switching it on drops the link, and the loop reconnects.
        launch(start = CoroutineStart.UNDISPATCHED) {
            host.switchedOff.collect { off ->
                if (off) {
                    host.setState(CameraState.Off(canWake = false))
                    host.event("DJI asleep, keeping the link")
                }
            }
        }
        ble.disconnected.await()
        if (host.switchedOff.value) {
            // The camera was switched on with its button: it drops the link when it wakes
            host.event("DJI link gone while asleep (camera switched on?)")
            host.clearSwitchedOff()
        }

        host.event("DJI disconnected (${describeDisconnect(ble.disconnectStatus)})")
        this@DjiSession.link = null
        connected = false
        sleeping = false
        coroutineContext.cancelChildren()
    }

    override suspend fun shutter() {
        pressKey(DjiRSdk.Key.RECORD, "DJI shutter press")
    }

    override suspend fun cycleMode() {
        pressKey(DjiRSdk.Key.QUICK_SWITCH, "DJI quick switch", pressRelease = true)
    }

    override suspend fun sleep() {
        val link = link ?: throw IllegalStateException("DJI link not ready")
        if (!connected) throw IllegalStateException("DJI not connected")
        host.event("DJI sleep")
        sleeping = true
        try {
            link.send(
                DjiRSdk.CmdSet.GENERAL,
                DjiRSdk.CmdId.POWER_MODE,
                DjiRSdk.powerMode(DjiRSdk.PowerMode.SLEEP),
                DjiRSdk.CmdType.WAIT_RESULT,
            )
        } catch (e: Exception) {
            sleeping = false
            throw e
        }
    }

    /** Handles the camera's connection request (`00/19`, verify_mode 2) that completes the handshake. */
    private suspend fun onConnectionRequest(link: RSdkLink, frame: RSdkFrame) {
        val cameraDeviceId = DjiRSdk.readIntLE(frame.payload, 0)
        val verifyMode = frame.payload[26].toInt() and 0xFF
        val result = (frame.payload[27].toInt() and 0xFF) or ((frame.payload[28].toInt() and 0xFF) shl 8)
        host.event("DJI RSDK camera 0x%08X, verify_mode=%d, result=%d".format(cameraDeviceId, verifyMode, result))
        if (verifyMode != 2) return
        if (result != 0) {
            host.event("DJI RSDK connection rejected by the camera")
            return
        }
        link.respond(frame, DjiRSdk.connectionResponse(remoteDeviceId, retCode = 0, cameraNumber = 0))
        connected = true
        host.event("DJI RSDK connected")
        // The initial subscription is sent once the session is ready, and only while somebody is
        // watching (see the subscription collector in run).
    }

    /** Camera status push (`1D/02`): battery, capture mode and recording state. */
    private fun onStatus(payload: ByteArray) {
        // Any status frame proves the camera is alive, even when this payload cannot be parsed
        statusUpdates.trySend(Unit)
        val status = DjiRSdk.Status.parse(payload) ?: return
        if (host.state.value is CameraState.Off && !sleeping && !host.switchedOff.value) {
            // A status frame after the silence: the camera did not power off after all
            host.event("DJI status is back: camera is on")
            host.cameraBackOn()
        }
        if (status.battery in 0..100) {
            host.rememberBattery(status.battery)
            val logged = lastLoggedBattery
            if (logged == null || status.battery != logged && (status.battery <= 20 || kotlin.math.abs(status.battery - logged) >= 10)) {
                lastLoggedBattery = status.battery
                host.event("DJI battery: ${status.battery}%")
            }
        }
        if (status.mode != lastMode || status.userMode != lastUserMode) {
            lastMode = status.mode
            lastUserMode = status.userMode
            val custom = if (status.userMode in 1..5) ", custom mode ${status.userMode}" else ""
            host.event("DJI capture mode: ${DjiRSdk.Status.modeName(status.mode)}$custom")
            val name = if (status.userMode in 1..5) {
                "C${status.userMode}"
            } else {
                DjiRSdk.Status.modeName(status.mode)
            }
            host.captureModeChanged(name, DjiRSdk.Status.settingsText(status.mode, status.resolution, status.fps, status.eis))
        }
        val recording = status.recording
        if (recording != lastRecording) {
            lastRecording = recording
            host.event("DJI reports: ${if (recording) "recording" else "not recording"}")
        }
        val busy = status.status == DjiRSdk.Status.PRE_RECORDING
        host.updateState { current ->
            if (current !is CameraState.Connected) return@updateState current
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
    private fun onModeInfo(payload: ByteArray) {
        val info = DjiRSdk.ModeInfo.parse(payload) ?: return
        host.event("DJI mode info: ${info.name ?: "?"} / ${info.params ?: "?"}")
        host.updateState { current ->
            if (current is CameraState.Connected) {
                current.copy(captureModeName = info.name, captureModeParams = info.params)
            } else {
                current
            }
        }
    }

    /**
     * Reports a button press; a camera that does not answer is asleep (it keeps the link but ignores
     * commands until its own button wakes it).
     * @param pressRelease send a physical press and release instead of a single short-press event
     *   (the camera's QS button only reacts to the former)
     */
    private suspend fun pressKey(key: Int, what: String, pressRelease: Boolean = false) {
        val link = link ?: throw IllegalStateException("DJI link not ready")
        if (!connected) throw IllegalStateException("DJI not connected")
        host.event(what)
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
                noteAsleep()
            }
            return
        }
        val answer = link.request(
            DjiRSdk.CmdSet.GENERAL,
            DjiRSdk.CmdId.KEY_REPORT,
            DjiRSdk.keyReport(key),
            timeout = 3.seconds,
        )
        if (answer == null) noteAsleep()
    }

    /**
     * A sleeping camera keeps the Bluetooth link but answers nothing, so a command that gets no reply
     * means it fell asleep on its own. It can only be woken with its own button (Android cannot send
     * DJI's wake packet), so say so instead of silently doing nothing.
     */
    private fun noteAsleep() {
        host.event("DJI camera does not answer (asleep)")
        sleeping = true
        host.cameraOff("Camera is asleep", "Switch it on with its button", stopReconnecting = true)
    }

    /**
     * The camera stopped pushing status while the subscription is active: it powered itself off and
     * kept the Bluetooth link. Show it as off without sending anything, so the UI does not stay on
     * the last status. A later status frame brings it back if this was only a pause.
     */
    private fun noteSilent() {
        host.event("DJI status silent for ${STATUS_SILENCE_TIMEOUT.inWholeSeconds} s: camera is off")
        host.cameraOff("Camera is off", "Switch it on with its button", stopReconnecting = false)
    }

    companion object {
        private const val PRESS = 0
        private const val RELEASE = 1

        /**
         * Status pushes arrive at about 1.5 Hz. A camera that powers itself off stops pushing but keeps
         * the Bluetooth link, so a pause this long means it is off, not that a single frame was lost.
         */
        private val STATUS_SILENCE_TIMEOUT = 10.seconds
    }
}
