package at.tellioglu.kamerad.camera

import android.os.SystemClock

enum class CameraBrand {
    GOPRO,
    DJI,
}

data class FoundCamera(
    val address: String,
    val name: String,
    val brand: CameraBrand = CameraBrand.GOPRO,
)

/** A camera paired in the Kamerad app. */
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
        /** DJI capture mode (the mode constants in the DJI status parser), null when unknown. */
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
