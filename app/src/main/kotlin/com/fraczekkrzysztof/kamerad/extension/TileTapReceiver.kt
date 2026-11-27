package com.fraczekkrzysztof.kamerad.extension

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.glance.action.Action
import androidx.glance.appwidget.action.actionSendBroadcast
import com.fraczekkrzysztof.kamerad.camera.CameraState
import com.fraczekkrzysztof.kamerad.camera.CameraController

/**
 * Receives taps on the tiles.
 *
 * Each tile gets its own intent action: with Glance's `actionRunCallback` the tiles' pending
 * intents were equal apart from their extras, so a tap on one tile could run the other's action.
 */
class TileTapReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val connected = CameraController.state.value as? CameraState.Connected
        when (intent.action) {
            ACTION_TOGGLE_RECORDING ->
                // Stopping needs a second tap; starting doesn't
                if (connected?.recording == true) {
                    if (TapConfirmation.confirm(TapConfirmation.Kind.STOP_RECORDING)) CameraController.toggleRecording(announce = false)
                } else {
                    TapConfirmation.clear()
                    CameraController.toggleRecording(announce = false)
                }
            ACTION_CYCLE_MODE ->
                if (connected != null) CameraController.cycleCaptureMode()
            ACTION_TOGGLE_POWER ->
                // Switching off needs a second tap; switching on doesn't
                if (connected != null) {
                    if (TapConfirmation.confirm(TapConfirmation.Kind.SWITCH_OFF)) CameraController.togglePower(announce = false)
                } else {
                    TapConfirmation.clear()
                    CameraController.togglePower(announce = false)
                }
        }
    }

    companion object {
        const val ACTION_TOGGLE_RECORDING = "com.fraczekkrzysztof.kamerad.TOGGLE_RECORDING"
        const val ACTION_TOGGLE_POWER = "com.fraczekkrzysztof.kamerad.TOGGLE_POWER"
        const val ACTION_CYCLE_MODE = "com.fraczekkrzysztof.kamerad.CYCLE_MODE"

        fun tapAction(context: Context, action: String): Action =
            actionSendBroadcast(Intent(context, TileTapReceiver::class.java).setAction(action))
    }
}
