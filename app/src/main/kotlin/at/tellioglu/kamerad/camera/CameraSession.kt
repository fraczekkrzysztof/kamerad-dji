package at.tellioglu.kamerad.camera

import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Duration

/**
 * One camera protocol behind a BLE link: handshake, status parsing and commands for a brand
 * (GoPro TLV, DJI R SDK). A session runs one connection attempt; the connection policy
 * (leases, retries, backoff, linger) lives in [at.tellioglu.kamerad.gopro.GoProController].
 */
interface CameraSession {
    /**
     * Connects, performs the handshake and keeps the session until the link drops.
     * Status changes go through [CameraSessionHost].
     * @throws CameraNotAnsweringException when the camera did not answer within [linkTimeout]
     */
    suspend fun run(ble: GoProBle, linkTimeout: Duration)

    /** Shutter: start/stop recording, or take a photo when the camera is in photo mode. */
    suspend fun shutter()

    /** Puts the camera to sleep (off); may retry while the camera is still saving a recording. */
    suspend fun sleep()

    /** Cycles the camera's own capture modes. Unsupported by cameras without a mode command. */
    suspend fun cycleMode()
}

/** What a session reports to the controller that owns the UI state and the preferences. */
interface CameraSessionHost {
    val state: StateFlow<CameraState>

    fun setState(state: CameraState)

    fun updateState(update: (CameraState) -> CameraState)

    /** Logs to logcat and to the event history that can be read later. */
    fun event(message: String)

    /** Remembers a battery reading for the next session and the "probably empty" guess. */
    fun rememberBattery(percent: Int)

    /** Remembers the model name reported by the camera. */
    fun rememberModel(model: String)

    /** The session is ready for commands: reset the unreachable guess and the linger clock. */
    fun markReady()

    /** The preset the camera was last in (e.g. a GoPro photo preset), or null when it was never seen. */
    fun lastPreset(): Int?

    /** Remembers the camera's active preset, so a wake can restore it. */
    fun rememberPreset(preset: Int)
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
