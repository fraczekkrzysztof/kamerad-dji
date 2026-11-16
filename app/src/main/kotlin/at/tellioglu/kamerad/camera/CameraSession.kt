package at.tellioglu.kamerad.camera

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Duration

/**
 * One camera protocol behind a BLE link: handshake, status parsing and commands for a brand
 * (GoPro TLV, DJI R SDK). A session runs one connection attempt; the connection policy
 * (leases, retries, backoff, linger) lives in [CameraController].
 */
interface CameraSession {
    /**
     * Connects, performs the handshake and keeps the session until the link drops.
     * Status changes go through [CameraSessionHost].
     * @throws CameraNotAnsweringException when the GoPro session got no answer within [linkTimeout]
     */
    suspend fun run(ble: CameraBle, linkTimeout: Duration)

    /** Shutter: start/stop recording, or take a photo when the camera is in photo mode. */
    suspend fun shutter()

    /** Puts the camera to sleep (off); may retry while the camera is still saving a recording. */
    suspend fun sleep()

    /**
     * Cycles the camera's own capture modes.
     * @throws UnsupportedOperationException when the camera has no mode command (GoPro)
     */
    suspend fun cycleMode()
}

/** What a session reports to the controller that owns the UI state and the preferences. */
interface CameraSessionHost {
    val state: StateFlow<CameraState>

    /** A tile or the app is visible and the display is on: needed data should be flowing. */
    val watching: Flow<Boolean>

    /** The user switched the camera off from Kamerad. */
    val switchedOff: StateFlow<Boolean>

    fun setState(state: CameraState)

    fun updateState(update: (CameraState) -> CameraState)

    /** Logs to logcat and to the event history that can be read later. */
    fun event(message: String)

    /** A short in-ride alert: [title] carries the message, [detail] is an optional second line. */
    fun notice(title: String, detail: String? = null, isError: Boolean, durationMs: Long? = null)

    /** Remembers a battery reading for the next session and the "probably empty" guess. */
    fun rememberBattery(percent: Int)

    /** The last known battery level, also when it was read in an earlier session. */
    fun lastBattery(): Int?

    /** Remembers the model name reported by the camera. */
    fun rememberModel(model: String)

    /** The session is ready for commands: reset the unreachable guess and the linger clock. */
    fun markReady()

    /** The preset the camera was last in (e.g. a GoPro photo preset), or null when it was never seen. */
    fun lastPreset(): Int?

    /** Remembers the camera's active preset, so a wake can restore it. */
    fun rememberPreset(preset: Int)

    /** The camera reports a different capture mode; the controller decides whether to show an alert. */
    fun captureModeChanged(name: String, detail: String?)

    /**
     * The camera is off. [stopReconnecting] when it fell asleep and answers nothing (only its own
     * button can wake it); otherwise a later status frame may bring it back.
     */
    fun cameraOff(title: String, detail: String, stopReconnecting: Boolean)

    /** Status frames are back after a silence: the camera is on again. */
    fun cameraBackOn()

    /** The camera was switched on with its own button: connecting is wanted again. */
    fun clearSwitchedOff()
}

/** The camera didn't answer within the time allowed for this connection attempt. */
class CameraNotAnsweringException : Exception()

/** Android's disconnect status in words, for the event log. */
fun describeDisconnect(status: Int?): String = when (status) {
    null -> "closed by Kamerad"
    8 -> "status 8: link timed out, weak signal or out of range"
    19 -> "status 19: ended by the camera"
    22 -> "status 22: ended by the Karoo"
    62 -> "status 62: link could not be set up"
    133 -> "status 133: Bluetooth error"
    else -> "status $status"
}
