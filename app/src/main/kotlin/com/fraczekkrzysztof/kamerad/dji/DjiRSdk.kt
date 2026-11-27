package com.fraczekkrzysztof.kamerad.dji

import java.io.ByteArrayOutputStream

/**
 * DJI R SDK protocol (frames starting with 0xAA), the protocol the Osmo Action GPS Bluetooth
 * Remote Controller uses. Unlike DUML (0x55), this is the one the camera accepts camera-control
 * commands on (record, photo, mode, sleep, status).
 *
 * Official reference: https://github.com/dji-sdk/Osmo-GPS-Controller-Demo
 *
 * Wire details (frame layout, CRCs, commands, status offsets): `docs/PROTOCOL.md`.
 * Before changing DJI behaviour read `docs/FINDINGS.md`: it lists what was already tried and
 * does not work (wake advertising, DUML control, `1D/04` for custom modes, tight QS loops).
 */
object DjiRSdk {
    const val SOF = 0xAA
    const val HEADER_LENGTH = 12
    const val CRC32_LENGTH = 4

    object CmdType {
        const val NO_RESPONSE = 0x00
        const val RESPONSE_OR_NOT = 0x01
        const val WAIT_RESULT = 0x02
        const val ACK_NO_RESPONSE = 0x20
        const val ACK_RESPONSE_OR_NOT = 0x21
        const val ACK_WAIT_RESULT = 0x22
    }

    object CmdSet {
        const val GENERAL = 0x00
        const val CAMERA = 0x1D
    }

    object CmdId {
        const val VERSION_QUERY = 0x00
        const val KEY_REPORT = 0x11
        const val POWER_MODE = 0x1A
        const val CONNECTION_REQUEST = 0x19
        const val RECORD_CONTROL = 0x03
        const val MODE_SWITCH = 0x04
        const val STATUS_SUBSCRIPTION = 0x05
        const val STATUS_PUSH = 0x02
        const val STATUS_PUSH_V2 = 0x06
    }

    object Key {
        /** Shutter / record button: photo in photo mode, start/stop recording in video modes. */
        const val RECORD = 0x01

        /** Quick-switch button: cycles the camera's shooting modes. */
        const val QUICK_SWITCH = 0x02

        /** SNAPSHOT: in sleep state, wake + capture and return to sleep. */
        const val SNAPSHOT = 0x03
    }

    object KeyReportMode {
        const val PRESS_RELEASE = 0x00
        const val EVENT = 0x01
    }

    object KeyEvent {
        const val SHORT_PRESS = 0x00
        const val LONG_PRESS = 0x01
        const val DOUBLE_CLICK = 0x02
    }

    object PowerMode {
        const val NORMAL = 0x00
        const val SLEEP = 0x03
    }

    /** `1D/05` push_mode: 0 off, 1 single, 2 periodic, 3 periodic + once after a change. */
    object PushMode {
        const val OFF = 0
        const val SINGLE = 1
        const val PERIODIC = 2
        const val PERIODIC_AND_CHANGE = 3
    }

    // ---- CRC -------------------------------------------------------------------------------

    /** CRC-16/ARC (reflected poly 0xA001) with DJI's init 0x3AA3, no final xor. */
    fun crc16(bytes: ByteArray, from: Int = 0, until: Int = bytes.size): Int {
        var crc = 0x3AA3
        for (i in from until until) {
            crc = crc xor (bytes[i].toInt() and 0xFF)
            repeat(8) {
                crc = if (crc and 1 != 0) (crc ushr 1) xor 0xA001 else crc ushr 1
            }
        }
        return crc and 0xFFFF
    }

    /** CRC-32 (reflected poly 0xEDB88320) with DJI's init 0x3AA3, no final xor. */
    fun crc32(bytes: ByteArray, from: Int = 0, until: Int = bytes.size): Int {
        var crc = 0x3AA3
        for (i in from until until) {
            crc = crc xor (bytes[i].toInt() and 0xFF)
            repeat(8) {
                crc = if (crc and 1 != 0) (crc ushr 1) xor CRC32_POLY else crc ushr 1
            }
        }
        return crc
    }

    private val CRC32_POLY: Int = 0xEDB88320.toInt()

    // ---- Frame -----------------------------------------------------------------------------

    /**
     * Builds a complete R SDK frame:
     * `AA | ver/len:2 LE | cmdType | enc | res:3 | seq:2 LE | crc16:2 LE | cmdSet | cmdId | payload | crc32:4 LE`
     */
    fun buildFrame(
        cmdSet: Int,
        cmdId: Int,
        payload: ByteArray,
        seq: Int,
        cmdType: Int = CmdType.WAIT_RESULT,
    ): ByteArray {
        val total = HEADER_LENGTH + 2 + payload.size + CRC32_LENGTH
        require(total <= 0x3FF) { "R SDK frame too long: $total" }
        val frame = ByteArray(total)
        frame[0] = SOF.toByte()
        frame[1] = (total and 0xFF).toByte()
        frame[2] = ((total shr 8) and 0x03).toByte()
        frame[3] = cmdType.toByte()
        frame[4] = 0x00
        frame[5] = 0x00
        frame[6] = 0x00
        frame[7] = 0x00
        frame[8] = (seq and 0xFF).toByte()
        frame[9] = ((seq shr 8) and 0xFF).toByte()
        val crc16 = crc16(frame, 0, 10)
        frame[10] = (crc16 and 0xFF).toByte()
        frame[11] = ((crc16 shr 8) and 0xFF).toByte()
        frame[12] = cmdSet.toByte()
        frame[13] = cmdId.toByte()
        payload.copyInto(frame, 14)
        val crc32 = crc32(frame, 0, total - CRC32_LENGTH)
        frame[total - 4] = (crc32 and 0xFF).toByte()
        frame[total - 3] = ((crc32 ushr 8) and 0xFF).toByte()
        frame[total - 2] = ((crc32 ushr 16) and 0xFF).toByte()
        frame[total - 1] = ((crc32 ushr 24) and 0xFF).toByte()
        return frame
    }

    // ---- Payloads --------------------------------------------------------------------------

    fun connectionRequest(
        deviceId: Int,
        mac: ByteArray,
        verifyMode: Int,
        verifyData: Int,
    ): ByteArray {
        // device_id:4, mac_addr_len:1, mac_addr:16, fw_version:4, conidx:1, verify_mode:1, verify_data:2, reserved:4
        val out = ByteArray(33)
        putIntLE(out, 0, deviceId)
        out[4] = mac.size.toByte()
        mac.copyInto(out, 5, 0, minOf(mac.size, 16))
        putIntLE(out, 21, 0) // firmware version 0: no update prompts
        out[25] = 0x00
        out[26] = verifyMode.toByte()
        putShortLE(out, 27, verifyData)
        return out
    }

    fun connectionResponse(deviceId: Int, retCode: Int, cameraNumber: Int = 0): ByteArray {
        val out = ByteArray(9)
        putIntLE(out, 0, deviceId)
        out[4] = retCode.toByte()
        putIntLE(out, 5, cameraNumber)
        return out
    }

    fun keyReport(keyCode: Int, mode: Int = KeyReportMode.EVENT, value: Int = KeyEvent.SHORT_PRESS): ByteArray =
        byteArrayOf(keyCode.toByte(), mode.toByte(), (value and 0xFF).toByte(), ((value shr 8) and 0xFF).toByte())

    fun recordControl(deviceId: Int, start: Boolean): ByteArray {
        val out = ByteArray(9)
        putIntLE(out, 0, deviceId)
        out[4] = if (start) 0x00 else 0x01
        return out
    }

    fun modeSwitch(deviceId: Int, mode: Int): ByteArray {
        val out = ByteArray(9)
        putIntLE(out, 0, deviceId)
        out[4] = mode.toByte()
        return out
    }

    /** `push_mode` 3 = periodic + on change, `push_freq` 20 = 2 Hz (the camera accepts only 20). */
    fun statusSubscription(pushMode: Int = PushMode.PERIODIC_AND_CHANGE, pushFrequency: Int = 20): ByteArray =
        byteArrayOf(pushMode.toByte(), pushFrequency.toByte(), 0x00, 0x00, 0x00, 0x00)

    fun powerMode(mode: Int): ByteArray = byteArrayOf(mode.toByte())

    // ---- Status push (1D/02) ---------------------------------------------------------------

    data class Status(
        val mode: Int,
        val status: Int,
        val recordSeconds: Int,
        val resolution: Int,
        val fps: Int,
        val eis: Int,
        val powerMode: Int,
        val nextMode: Int,
        val battery: Int,
        /** 0 = general mode, 1..5 = the camera's own custom modes. */
        val userMode: Int,
    ) {
        /** Photo or recording (the camera cannot tell the two apart in this byte). */
        val inCapture: Boolean get() = status == STATUS_PHOTO_OR_RECORDING

        val recording: Boolean get() = inCapture && mode != MODE_PHOTO

        val slot: Int get() = mode // convenience for logging

        companion object {
            const val SCREEN_OFF = 0x00
            const val LIVE_STREAMING = 0x01
            const val PLAYBACK = 0x02
            const val STATUS_PHOTO_OR_RECORDING = 0x03
            const val PRE_RECORDING = 0x05

            const val MODE_SLOW_MOTION = 0x00
            const val MODE_VIDEO = 0x01
            const val MODE_TIMELAPSE = 0x02
            const val MODE_PHOTO = 0x05
            const val MODE_HYPERLAPSE = 0x0A
            const val MODE_LIVE = 0x1A
            const val MODE_UVC = 0x23
            const val MODE_SUPER_NIGHT = 0x28
            const val MODE_SUBJECT_TRACKING = 0x34

            fun modeName(mode: Int): String = when (mode) {
                MODE_SLOW_MOTION -> "Slow-mo"
                MODE_VIDEO -> "Video"
                MODE_TIMELAPSE -> "Timelapse"
                MODE_PHOTO -> "Photo"
                MODE_HYPERLAPSE -> "Hyperlapse"
                MODE_LIVE -> "Live"
                MODE_UVC -> "UVC"
                MODE_SUPER_NIGHT -> "Super Night"
                MODE_SUBJECT_TRACKING -> "Subject tracking"
                else -> "mode 0x%02X".format(mode)
            }

            /**
             * The current settings in short, e.g. "4K60/RS+" (video) or "L/16:9" (photo).
             * Null when the camera reports values that aren't in the table (new firmware).
             */
            fun settingsText(mode: Int, resolution: Int, fps: Int, eis: Int): String? {
                if (mode == MODE_PHOTO) {
                    val size = when (resolution) {
                        4 -> "L"
                        3 -> "M"
                        else -> null
                    } ?: return null
                    val burst = if (fps > 1) "×$fps" else ""
                    return size + burst
                }
                val res = when (resolution) {
                    10 -> "1080"
                    16 -> "4K"
                    45 -> "2.7K"
                    66 -> "1080"
                    67 -> "2.7K"
                    95 -> "2.7K"
                    103 -> "4K"
                    109 -> "4K"
                    else -> return null
                }
                val rate = when (fps) {
                    1 -> 24
                    2 -> 25
                    3 -> 30
                    4 -> 48
                    5 -> 50
                    6 -> 60
                    7 -> 120
                    8 -> 240
                    10 -> 100
                    19 -> 200
                    else -> return null
                }
                val stabilization = when (eis) {
                    1 -> "RS"
                    2 -> "HS"
                    3 -> "RS+"
                    4 -> "HB"
                    else -> null
                }
                return res + rate + (stabilization?.let { "/$it" } ?: "")
            }

            fun parse(payload: ByteArray): Status? {
                if (payload.size < 38) return null
                return Status(
                    mode = payload[0].toInt() and 0xFF,
                    status = payload[1].toInt() and 0xFF,
                    recordSeconds = u16(payload, 5),
                    resolution = payload[2].toInt() and 0xFF,
                    fps = payload[3].toInt() and 0xFF,
                    eis = payload[4].toInt() and 0xFF,
                    powerMode = payload[28].toInt() and 0xFF,
                    nextMode = payload[29].toInt() and 0xFF,
                    battery = payload[37].toInt() and 0xFF,
                    userMode = payload[27].toInt() and 0xFF,
                )
            }

            private fun u16(bytes: ByteArray, at: Int): Int =
                (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)
        }
    }

    // ---- Mode info (1D/06) -----------------------------------------------------------------

    /**
     * The camera's own name for the current mode and its shooting settings (e.g. "My mode",
     * "4K60/RS+"), pushed after a status change. Custom modes have no readable name otherwise.
     */
    data class ModeInfo(val name: String?, val params: String?) {
        companion object {
            private const val FIELD_SIZE = 21

            fun parse(payload: ByteArray): ModeInfo? {
                var name: String? = null
                var params: String? = null
                var i = 0
                while (i + 1 < payload.size) {
                    val type = payload[i].toInt() and 0xFF
                    val length = payload[i + 1].toInt() and 0xFF
                    val start = i + 2
                    val text = if (start + length <= payload.size) {
                        String(payload, start, minOf(length, FIELD_SIZE), Charsets.US_ASCII)
                            .trim()
                            .trimEnd('\u0000')
                            .ifEmpty { null }
                    } else {
                        null
                    }
                    when (type) {
                        0x01 -> name = text
                        0x02 -> params = text
                        else -> return ModeInfo(name, params)
                    }
                    i += 2 + FIELD_SIZE
                }
                return if (name != null || params != null) ModeInfo(name, params) else null
            }
        }
    }

    // ---- Parse -----------------------------------------------------------------------------

    fun readIntLE(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xFF) or
            ((bytes[at + 1].toInt() and 0xFF) shl 8) or
            ((bytes[at + 2].toInt() and 0xFF) shl 16) or
            ((bytes[at + 3].toInt() and 0xFF) shl 24)

    internal fun putIntLE(bytes: ByteArray, at: Int, value: Int) {
        bytes[at] = (value and 0xFF).toByte()
        bytes[at + 1] = ((value ushr 8) and 0xFF).toByte()
        bytes[at + 2] = ((value ushr 16) and 0xFF).toByte()
        bytes[at + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    internal fun putShortLE(bytes: ByteArray, at: Int, value: Int) {
        bytes[at] = (value and 0xFF).toByte()
        bytes[at + 1] = ((value ushr 8) and 0xFF).toByte()
    }
}

/** A parsed DJI R SDK frame. */
data class RSdkFrame(
    val cmdType: Int,
    val seq: Int,
    val cmdSet: Int,
    val cmdId: Int,
    val payload: ByteArray,
) {
    val isResponse: Boolean get() = cmdType and 0x20 != 0
}

/** Parses one complete R SDK frame, or null if truncated or a checksum is wrong. */
fun parseRSdkFrame(bytes: ByteArray): RSdkFrame? {
    if (bytes.size < 18 || bytes[0] != DjiRSdk.SOF.toByte()) return null
    val total = ((bytes[2].toInt() and 0x03) shl 8) or (bytes[1].toInt() and 0xFF)
    if (total < 18 || bytes.size < total) return null
    val expected16 = (bytes[10].toInt() and 0xFF) or ((bytes[11].toInt() and 0xFF) shl 8)
    if (DjiRSdk.crc16(bytes, 0, 10) != expected16) return null
    val expected32 = (bytes[total - 4].toInt() and 0xFF) or
        ((bytes[total - 3].toInt() and 0xFF) shl 8) or
        ((bytes[total - 2].toInt() and 0xFF) shl 16) or
        ((bytes[total - 1].toInt() and 0xFF) shl 24)
    if (DjiRSdk.crc32(bytes, 0, total - 4) != expected32) return null
    val payloadLength = total - 18
    return RSdkFrame(
        cmdType = bytes[3].toInt() and 0xFF,
        seq = (bytes[8].toInt() and 0xFF) or ((bytes[9].toInt() and 0xFF) shl 8),
        cmdSet = bytes[12].toInt() and 0xFF,
        cmdId = bytes[13].toInt() and 0xFF,
        payload = bytes.copyOfRange(14, 14 + payloadLength),
    )
}

/** Reassembles R SDK frames from BLE notifications. One instance per characteristic. */
class RSdkFrameAccumulator {
    private val buffer = ByteArrayOutputStream()

    @Synchronized
    fun accept(chunk: ByteArray): List<RSdkFrame> {
        if (chunk.isEmpty()) return emptyList()
        buffer.write(chunk)
        val data = buffer.toByteArray()
        var offset = 0
        val frames = mutableListOf<RSdkFrame>()
        while (offset + 3 <= data.size) {
            if (data[offset] != DjiRSdk.SOF.toByte()) {
                offset++
                continue
            }
            val total = ((data[offset + 2].toInt() and 0x03) shl 8) or (data[offset + 1].toInt() and 0xFF)
            if (total < 18) {
                offset++
                continue
            }
            if (offset + total > data.size) break
            val frame = parseRSdkFrame(data.copyOfRange(offset, offset + total))
            if (frame != null) {
                frames.add(frame)
                offset += total
            } else {
                offset++
            }
        }
        buffer.reset()
        if (offset < data.size) buffer.write(data, offset, data.size - offset)
        return frames
    }
}
