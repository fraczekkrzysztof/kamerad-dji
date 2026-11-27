package com.fraczekkrzysztof.kamerad.dji

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DjiRSdkTest {

    private fun hex(value: String): ByteArray =
        value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    // Official frames from dji-sdk/Osmo-GPS-Controller-Demo
    private val modeSwitchFrame = "AA1B000100000000050057EE1D04000033FF0A01473936F4FAE1D0"
    private val connectionFrame =
        "AA330002000000000100982F00197856341206383456789ABC00000000000000000000000000000000FE1F00000000796C667C"

    @Test
    fun crc16MatchesOfficialFrames() {
        val mode = hex(modeSwitchFrame)
        assertEquals(0xEE57, DjiRSdk.crc16(mode, 0, 10))

        val connection = hex(connectionFrame)
        assertEquals(0x2F98, DjiRSdk.crc16(connection, 0, 10))
    }

    @Test
    fun crc32MatchesOfficialFrames() {
        val mode = hex(modeSwitchFrame)
        assertEquals(0xD0E1FAF4.toInt(), DjiRSdk.crc32(mode, 0, mode.size - 4))

        val connection = hex(connectionFrame)
        assertEquals(0x7C666C79, DjiRSdk.crc32(connection, 0, connection.size - 4))
    }

    @Test
    fun buildsOfficialModeSwitchFrame() {
        val payload = hex("000033FF0A01473936")
        val frame = DjiRSdk.buildFrame(
            cmdSet = DjiRSdk.CmdSet.CAMERA,
            cmdId = DjiRSdk.CmdId.MODE_SWITCH,
            payload = payload,
            seq = 5,
            cmdType = DjiRSdk.CmdType.RESPONSE_OR_NOT,
        )
        assertArrayEquals(hex(modeSwitchFrame), frame)
    }

    @Test
    fun parsesOfficialModeSwitchFrame() {
        val frame = parseRSdkFrame(hex(modeSwitchFrame))
        assertNotNull(frame)
        frame!!
        assertEquals(DjiRSdk.CmdSet.CAMERA, frame.cmdSet)
        assertEquals(DjiRSdk.CmdId.MODE_SWITCH, frame.cmdId)
        assertEquals(5, frame.seq)
        assertEquals(DjiRSdk.CmdType.RESPONSE_OR_NOT, frame.cmdType)
        assertTrue(!frame.isResponse)
        assertArrayEquals(hex("000033FF0A01473936"), frame.payload)
    }

    @Test
    fun parsesOfficialConnectionFrame() {
        val frame = parseRSdkFrame(hex(connectionFrame))
        assertNotNull(frame)
        frame!!
        assertEquals(DjiRSdk.CmdSet.GENERAL, frame.cmdSet)
        assertEquals(DjiRSdk.CmdId.CONNECTION_REQUEST, frame.cmdId)
        assertEquals(1, frame.seq)
        assertEquals(DjiRSdk.CmdType.WAIT_RESULT, frame.cmdType)
        assertEquals(33, frame.payload.size)
        assertEquals(0x12345678, DjiRSdk.readIntLE(frame.payload, 0))
        assertEquals(6, frame.payload[4].toInt())
        assertEquals(0, frame.payload[26].toInt())
        assertEquals(0x1FFE, (frame.payload[27].toInt() and 0xFF) or ((frame.payload[28].toInt() and 0xFF) shl 8))
    }

    @Test
    fun rejectsCorruptedFrame() {
        val frame = hex(modeSwitchFrame).also { it[it.size - 1] = (it[it.size - 1].toInt() xor 0xFF).toByte() }
        assertNull(parseRSdkFrame(frame))
    }

    @Test
    fun reassemblesFrameSplitAcrossNotifications() {
        val frame = hex(modeSwitchFrame)
        val accumulator = RSdkFrameAccumulator()
        assertTrue(accumulator.accept(frame.copyOfRange(0, 7)).isEmpty())
        val parsed = accumulator.accept(frame.copyOfRange(7, frame.size))
        assertEquals(1, parsed.size)
        assertEquals(DjiRSdk.CmdId.MODE_SWITCH, parsed[0].cmdId)
    }

    @Test
    fun ignoresDumlFrames() {
        val accumulator = RSdkFrameAccumulator()
        val duml = hex("550e046602010204400202014e61")
        assertTrue(accumulator.accept(duml).isEmpty())
        val parsed = accumulator.accept(hex(modeSwitchFrame))
        assertEquals(1, parsed.size)
    }

    @Test
    fun parsesStatusPush() {
        val payload = ByteArray(38)
        payload[0] = DjiRSdk.Status.MODE_VIDEO.toByte()
        payload[1] = DjiRSdk.Status.STATUS_PHOTO_OR_RECORDING.toByte()
        payload[5] = 42
        payload[6] = 1
        payload[28] = DjiRSdk.PowerMode.NORMAL.toByte()
        payload[37] = 87.toByte()
        val status = DjiRSdk.Status.parse(payload)
        assertNotNull(status)
        status!!
        assertEquals(DjiRSdk.Status.MODE_VIDEO, status.mode)
        assertEquals(298, status.recordSeconds)
        assertEquals(87, status.battery)
        assertTrue(status.recording)
    }

    @Test
    fun photoModeIsNotRecording() {
        val payload = ByteArray(38)
        payload[0] = DjiRSdk.Status.MODE_PHOTO.toByte()
        payload[1] = DjiRSdk.Status.STATUS_PHOTO_OR_RECORDING.toByte()
        payload[37] = 60.toByte()
        val status = DjiRSdk.Status.parse(payload)!!
        assertTrue(!status.recording)
    }

    @Test
    fun buildsKeyReportPayload() {
        assertArrayEquals(
            byteArrayOf(0x01, 0x01, 0x00, 0x00),
            DjiRSdk.keyReport(DjiRSdk.Key.RECORD),
        )
    }

    @Test
    fun buildsStatusSubscriptionOffAndOn() {
        assertArrayEquals(
            byteArrayOf(0x00, 0x14, 0x00, 0x00, 0x00, 0x00),
            DjiRSdk.statusSubscription(DjiRSdk.PushMode.OFF),
        )
        assertArrayEquals(
            byteArrayOf(0x03, 0x14, 0x00, 0x00, 0x00, 0x00),
            DjiRSdk.statusSubscription(),
        )
    }
}
