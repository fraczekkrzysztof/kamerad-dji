package at.tellioglu.kamerad.extension

import android.content.Context
import androidx.glance.action.Action
import at.tellioglu.kamerad.dji.DjiRSdk
import at.tellioglu.kamerad.camera.CameraBrand
import at.tellioglu.kamerad.camera.CameraState
import at.tellioglu.kamerad.camera.CameraController

/** Shows the camera's capture mode; tap switches to the next one (video, photo, slow-mo). */
class ModeDataType(extension: String) : ButtonTileDataType(extension, TYPE_ID) {
    override fun clickAction(context: Context): Action = TileTapReceiver.tapAction(context, TileTapReceiver.ACTION_CYCLE_MODE)

    // Fits a typical mode name at full size; longer custom names shrink
    override val titleWidthEm = 8f

    override val flashesOnQs = true

    override fun model(state: CameraState, pending: TapConfirmation.Pending?, compact: Boolean): TileModel =
        // Only DJI cameras have a mode the R SDK can switch
        if (CameraController.pairedCamera.value?.brand != CameraBrand.DJI) {
            TileModel("Mode", "DJI only", TileModel.UNAVAILABLE)
        } else {
            TileModel.unavailable(state) ?: when (state) {
                is CameraState.Off -> TileModel("Mode", "Camera off", TileModel.UNAVAILABLE)
                is CameraState.Connected -> TileModel(
                    state.captureModeName
                        ?: state.userMode?.takeIf { it in 1..5 }?.let { "C$it" }
                        ?: state.captureMode?.let { DjiRSdk.Status.modeName(it) }
                        ?: "Mode",
                    state.captureModeParams
                        ?: state.captureSettings
                        ?: if (state.recording) "Recording" else "Tap to switch",
                    TileModel.READY_BLUE,
                )
                else -> error("unreachable")
            }
        }

    override fun previewModel(compact: Boolean) = TileModel(
        DjiRSdk.Status.modeName(DjiRSdk.Status.MODE_VIDEO),
        "Tap to switch",
        TileModel.READY_BLUE,
    )

    companion object {
        const val TYPE_ID = "mode"
    }
}
