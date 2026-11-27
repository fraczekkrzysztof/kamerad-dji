package com.fraczekkrzysztof.kamerad.dji

import com.fraczekkrzysztof.kamerad.camera.CameraState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DjiStatusMappingTest {

    private fun status(
        mode: Int = DjiRSdk.Status.MODE_VIDEO,
        status: Int = DjiRSdk.Status.STATUS_PHOTO_OR_RECORDING,
        recordSeconds: Int = 0,
        battery: Int = 80,
        userMode: Int = 0,
    ) = DjiRSdk.Status(
        mode = mode,
        status = status,
        recordSeconds = recordSeconds,
        resolution = 16,
        fps = 6,
        eis = 3,
        powerMode = DjiRSdk.PowerMode.NORMAL,
        nextMode = mode,
        battery = battery,
        userMode = userMode,
    )

    @Test
    fun recordingUsesTheCameraDuration() {
        val now = 1_000_000L
        val mapped = status(recordSeconds = 298).toCameraState(CameraState.Connected(), now)
        assertTrue(mapped.recording)
        assertEquals(now - 298_000, mapped.recordingSince)
        assertEquals(80, mapped.batteryPercent)
        assertEquals("4K60/RS+", mapped.captureSettings)
    }

    @Test
    fun photoModeIsNotRecording() {
        val mapped = status(mode = DjiRSdk.Status.MODE_PHOTO).toCameraState(CameraState.Connected(), 1_000L)
        assertFalse(mapped.recording)
        assertNull(mapped.recordingSince)
    }

    @Test
    fun preRecordingIsBusyButNotRecording() {
        val mapped = status(status = DjiRSdk.Status.PRE_RECORDING).toCameraState(CameraState.Connected(), 1_000L)
        assertTrue(mapped.busy)
        assertFalse(mapped.recording)
    }

    @Test
    fun modeChangeDropsThePreviousModesNameAndSettings() {
        val current = CameraState.Connected(
            captureMode = DjiRSdk.Status.MODE_VIDEO,
            userMode = 0,
            captureModeName = "My video",
            captureModeParams = "4K60/RS+",
        )
        val mapped = status(mode = DjiRSdk.Status.MODE_PHOTO).toCameraState(current, 1_000L)
        assertNull(mapped.captureModeName)
        assertNull(mapped.captureModeParams)
    }

    @Test
    fun sameModeKeepsTheNameAndSettingsFromModeInfo() {
        val current = CameraState.Connected(
            captureMode = DjiRSdk.Status.MODE_VIDEO,
            userMode = 2,
            captureModeName = "My video",
            captureModeParams = "4K60/RS+",
        )
        val mapped = status(userMode = 2).toCameraState(current, 1_000L)
        assertEquals("My video", mapped.captureModeName)
        assertEquals("4K60/RS+", mapped.captureModeParams)
    }

    @Test
    fun implausibleBatteryReadingKeepsTheLastLevel() {
        val mapped = status(battery = 200).toCameraState(CameraState.Connected(batteryPercent = 55), 1_000L)
        assertEquals(55, mapped.batteryPercent)
    }

    @Test
    fun recordingWithoutAUsableDurationKeepsTheKnownStart() {
        val known = status(recordSeconds = 0).toCameraState(
            CameraState.Connected(recordingSince = 500L),
            1_000L,
        )
        assertEquals(500L, known.recordingSince)

        val unknown = status(recordSeconds = 0).toCameraState(CameraState.Connected(), 1_000L)
        assertEquals(1_000L, unknown.recordingSince)
    }
}
