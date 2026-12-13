package com.fraczekkrzysztof.kamerad.screens

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.fraczekkrzysztof.kamerad.BuildConfig
import com.fraczekkrzysztof.kamerad.dji.DjiRSdk
import com.fraczekkrzysztof.kamerad.camera.CameraState
import com.fraczekkrzysztof.kamerad.camera.EventLog
import com.fraczekkrzysztof.kamerad.camera.FoundCamera
import com.fraczekkrzysztof.kamerad.camera.CameraController
import com.fraczekkrzysztof.kamerad.camera.PairedCamera
import com.fraczekkrzysztof.kamerad.camera.bluetoothStateChanges
import com.fraczekkrzysztof.kamerad.camera.scanForCameras
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

@Composable
fun MainScreen(hasPermission: Boolean, onRequestPermission: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val paired by CameraController.pairedCamera.collectAsState()
    val state by CameraController.state.collectAsState()

    val found = remember { mutableStateListOf<FoundCamera>() }
    var scanJob by remember { mutableStateOf<Job?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var showPairing by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(false) }
    var showHelp by remember { mutableStateOf(false) }

    // Back from the About page returns to the main screen instead of leaving the app
    BackHandler(enabled = showAbout) { showAbout = false }
    BackHandler(enabled = showHelp) { showHelp = false }
    // Registered last, so it comes first: back from the event log returns to the About page
    BackHandler(enabled = showLog) { showLog = false }

    // Messages belong to the pairing in progress; drop them when the paired camera changes (e.g. "Forget camera")
    LaunchedEffect(paired) { message = null }

    // A failed scan from when Bluetooth was off must not stay on screen after the radio comes on
    LaunchedEffect(Unit) {
        bluetoothStateChanges(context).collect { state ->
            if (state == BluetoothAdapter.STATE_ON && message == "Bluetooth is off") message = null
        }
    }

    // Refresh the recording timer, and only then: a running clock is the only thing that changes by itself
    var now by remember { mutableStateOf(SystemClock.elapsedRealtime()) }
    val recording = (state as? CameraState.Connected)?.recording == true
    LaunchedEffect(recording) {
        while (recording) {
            now = SystemClock.elapsedRealtime()
            delay(1000)
        }
    }

    fun startScan() {
        found.clear()
        message = "Searching…"
        scanJob = scope.launch {
            try {
                waitForBluetoothOn(context)
                withTimeoutOrNull(20.seconds) {
                    scanForCameras(context).collect { camera ->
                        if (found.none { it.address == camera.address }) found.add(camera)
                    }
                }
                message = if (found.isEmpty()) "No camera found. Is it in pairing mode?" else null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message
            } finally {
                scanJob = null
            }
        }
    }

    fun pair(camera: FoundCamera) {
        scanJob?.cancel()
        message = "Pairing with ${camera.name}…"
        scope.launch {
            try {
                CameraController.setPairedCamera(PairedCamera(camera.address, camera.name))
                found.clear()
                showPairing = false
                // The screen now shows the camera and its status; no extra confirmation needed
                message = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Pairing failed: ${e.message}"
            }
        }
    }

    if (showLog) {
        EventLogScreen(onClose = { showLog = false })
        return
    }
    if (showAbout) {
        AboutScreen(onClose = { showAbout = false }, onShowLog = { showLog = true })
        return
    }
    if (showHelp) {
        HelpScreen(onClose = { showHelp = false })
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = BACK_BUTTON_SPACE),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Kamerad DJI", style = MaterialTheme.typography.headlineMedium)

        if (!hasPermission) {
            Text("Kamerad needs Bluetooth permission to talk to your camera.")
            Button(onClick = onRequestPermission, modifier = Modifier.fillMaxWidth()) {
                Text("Grant permission")
            }
            HelpButton { showHelp = true }
            AboutButton { showAbout = true }
            return@Column
        }

        val camera = paired
        if (camera != null) {
            Text("Camera: ${camera.name}", style = MaterialTheme.typography.titleMedium)
            Text(statusText(state, now))
            val connected = state as? CameraState.Connected
            Button(
                onClick = { CameraController.toggleRecording(announce = false) },
                // The camera reports itself busy while recording, so stopping must stay possible
                enabled = connected != null && (connected.recording || !connected.busy),
                colors = if (connected?.recording == true) {
                    ButtonDefaults.buttonColors(containerColor = Color(0xFFD7261E))
                } else {
                    ButtonDefaults.buttonColors()
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (connected?.recording == true) "Stop recording" else "Start recording")
            }
            OutlinedButton(onClick = { CameraController.togglePower(announce = false) }, modifier = Modifier.fillMaxWidth()) {
                Text(
                    when {
                        connected != null -> "Switch camera off"
                        state is CameraState.Off -> "Reconnect"
                        else -> "Switch camera on"
                    },
                )
            }
            OutlinedButton(
                onClick = { CameraController.cycleCaptureMode() },
                // The camera refuses a mode change while recording
                enabled = connected != null && !connected.recording,
                modifier = Modifier.fillMaxWidth(),
            ) {
                val name = connected?.captureModeName
                    ?: connected?.userMode?.takeIf { it in 1..5 }?.let { "C$it" }
                    ?: connected?.captureMode?.let { DjiRSdk.Status.modeName(it) }
                    ?: "—"
                val params = (connected?.captureModeParams ?: connected?.captureSettings)?.let { " · $it" } ?: ""
                Text("Mode: $name$params · tap to switch")
            }
            // Keep the rarely used camera management away from the everyday buttons
            Spacer(Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(Modifier.height(8.dp))
            IdleOffButton()
            ForgetCameraButton()
        }

        // With a camera paired, pairing another one is rare: keep it folded away
        if (camera != null && !showPairing) {
            OutlinedButton(onClick = { showPairing = true }, modifier = Modifier.fillMaxWidth()) {
                Text("Pair a different camera")
            }
            HelpButton { showHelp = true }
            AboutButton { showAbout = true }
            return@Column
        }

        Text(if (camera == null) "Pair a camera" else "Pair a different camera", style = MaterialTheme.typography.titleMedium)
        Text(
            "On the camera: Settings → Wireless Connection → Bluetooth Remote Controller.\n" +
                "Then search here and tap your camera.",
            style = MaterialTheme.typography.bodySmall,
        )
        if (scanJob == null) {
            Button(onClick = ::startScan, modifier = Modifier.fillMaxWidth()) { Text("Search for cameras") }
        } else {
            OutlinedButton(onClick = { scanJob?.cancel() }, modifier = Modifier.fillMaxWidth()) { Text("Stop searching") }
        }
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        found.forEach { found ->
            key(found.address) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { pair(found) }
                        .padding(vertical = 12.dp),
                ) {
                    Text(found.name, style = MaterialTheme.typography.bodyLarge)
                    Text(found.address, style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider()
            }
        }
        HelpButton { showHelp = true }
        AboutButton { showAbout = true }
        Spacer(Modifier.height(8.dp))
    }
}

/**
 * The app holds a Karoo Bluetooth lease while it is open, but the radio takes a moment to come on.
 * Scanning before that fails with "Bluetooth is off", so wait briefly for the adapter.
 */
private suspend fun waitForBluetoothOn(context: Context) {
    val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return
    if (adapter.state == BluetoothAdapter.STATE_ON) return
    withTimeoutOrNull(5.seconds) {
        bluetoothStateChanges(context).first { it == BluetoothAdapter.STATE_ON }
    }
}

@Composable
private fun HelpButton(onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Text("Help")
    }
}

/** Answers to the common questions, so they can be looked up on the Karoo during a ride (same as "Good to know" on the website). */
@Composable
private fun HelpScreen(onClose: () -> Unit) {
    val idleMinutes by CameraController.idleMinutes.collectAsState()
    val idleOff = if (idleMinutes > 0) "after $idleMinutes minutes without recording" else "never (set on the main screen)"
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = BACK_BUTTON_SPACE),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Help", style = MaterialTheme.typography.headlineMedium)
        HelpItem(
            "The tiles keep saying “Waiting…”",
            "The camera is off, asleep or out of range. Switch it on with its own button: Kamerad reconnects by itself. " +
                "If it still does not connect, check that the camera is in Bluetooth remote-control mode and not connected to another device.",
        )
        HelpItem(
            "How do I change or remove a Kamerad tile?",
            "Use Profiles → Data pages on the Karoo. During a ride, tapping a Kamerad tile records or switches the camera, so the Karoo’s own editing doesn’t open there.",
        )
        HelpItem(
            "Does the recording stop when I go to another page?",
            "No. Karoo keeps the page views alive when you switch pages, so the camera stays connected. When the ride ends, Kamerad lets go after two minutes " +
                "(30 seconds if the camera is unreachable), and the camera’s own Auto Power Off takes over. A running recording continues, and the tile shows it again when you come back.",
        )
        HelpItem(
            "Why does the camera mode not change on the first tap?",
            "The camera opens its quick-switch carousel on the first tap. Tap again while the carousel is visible to move to the next mode. " +
                "Taps are queued, so a quick series cycles through the modes. A brief alert shows each new mode and the tile flashes when the series ends.",
        )
        HelpItem(
            "Why did the camera switch off?",
            "While a tile is on screen, Kamerad switches the camera off $idleOff, to save its battery. You can change this on the main screen. " +
                "It never stops a recording. Switch the camera on with its own button, then tap Reconnect.",
        )
        HelpItem(
            "Does the camera keep its mode, e.g. photo?",
            "Yes. The camera keeps its own mode and Kamerad reads it from the status the camera sends, including the mode's settings.",
        )
        HelpItem(
            "Which cameras work?",
            "Tested with a DJI Osmo Action 4 on a Karoo 3. Other DJI Osmo Action models are untested.",
        )
        Button(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text("Close") }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun HelpItem(question: String, answer: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(question, style = MaterialTheme.typography.titleMedium)
        Text(answer, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun AboutButton(onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Text("About")
    }
}

@Composable
private fun AboutScreen(onClose: () -> Unit, onShowLog: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = BACK_BUTTON_SPACE),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("About Kamerad DJI", style = MaterialTheme.typography.headlineSmall)
        Text("Version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", style = MaterialTheme.typography.titleMedium)
        Text("Control a DJI Osmo Action camera from your Karoo: start and stop recording, switch it on and off, change the mode, and see its battery.")
        Text(
            "Kamerad DJI is a DJI-only fork of Horst Tellioglu's Kamerad. DJI and Osmo are trademarks of SZ DJI Technology Co., Ltd. " +
                "This fork is not affiliated with or endorsed by DJI or Hammerhead.",
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            "Kamerad DJI is free software and comes without any warranty. You use it at your own risk. To the extent permitted by law, the author is not liable for any damage to your camera, your Karoo or any other device, for lost or missing recordings, or for any other loss caused by using Kamerad DJI.",
            style = MaterialTheme.typography.bodySmall,
        )
        Text("© 2026 Horst Tellioglu. MIT License. DJI-only fork maintained by Krzysztof Fraczek.", style = MaterialTheme.typography.bodySmall)
        Text(
            "Built on the Karoo extension library karoo-ext by Hammerhead (Apache License 2.0).",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedButton(onClick = onShowLog, modifier = Modifier.fillMaxWidth()) { Text("Event log") }
        Button(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text("Close") }
        Spacer(Modifier.height(8.dp))
    }
}

/** What happened with the camera recently (newest first), kept on the Karoo. Helps to find out why something failed. */
@Composable
private fun EventLogScreen(onClose: () -> Unit) {
    val entries by EventLog.entries.collectAsState()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = BACK_BUTTON_SPACE),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("Event log", style = MaterialTheme.typography.headlineMedium)
        Text(
            "The last ${entries.size} events with the camera, newest first. Saved on this Karoo" +
                (EventLog.path?.let { " as $it" } ?: "") + ".",
            style = MaterialTheme.typography.bodySmall,
        )
        if (entries.isEmpty()) Text("Nothing yet.")
        entries.asReversed().take(150).forEach { line ->
            Text(line, style = MaterialTheme.typography.bodySmall)
        }
        OutlinedButton(onClick = { EventLog.clear() }, modifier = Modifier.fillMaxWidth()) { Text("Clear the log") }
        Button(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text("Close") }
    }
}

/** Cycles how long the camera may sit idle after a recording before it is switched off. */
@Composable
private fun IdleOffButton() {
    val minutes by CameraController.idleMinutes.collectAsState()
    val options = listOf(2, 5, 10, 15, 0)
    OutlinedButton(
        onClick = { CameraController.setIdleMinutes(options[(options.indexOf(minutes) + 1) % options.size]) },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(if (minutes == 0) "Switch off when idle: never" else "Switch off after $minutes min without recording")
    }
}

@Composable
private fun ForgetCameraButton() {
    OutlinedButton(onClick = { CameraController.setPairedCamera(null) }, modifier = Modifier.fillMaxWidth()) {
        Text("Forget camera")
    }
}

private fun statusText(state: CameraState, now: Long): String = when (state) {
    CameraState.NotPaired -> "Not paired"
    CameraState.NoPermission -> "Bluetooth permission missing"
    CameraState.Standby, CameraState.Searching -> "Waiting for camera…"
    CameraState.Starting -> "Camera responding, starting up…"
    CameraState.Off -> "Switched off – switch it on with its button, then tap Reconnect"
    is CameraState.Connected -> buildString {
        append(
            if (state.recording) {
                val seconds = ((now - (state.recordingSince ?: now)) / 1000).coerceAtLeast(0)
                "Recording %02d:%02d".format(seconds / 60, seconds % 60)
            } else {
                "Connected"
            },
        )
        state.batteryPercent?.let { append(" · Battery $it%") }
        if (state.busy) append(" · Busy")
    }
}

/** Space at the bottom of the scrolling screens, so the last items don't hide behind the back button. */
private val BACK_BUTTON_SPACE = 72.dp
