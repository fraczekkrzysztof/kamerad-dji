package at.tellioglu.kamerad.dji

import java.util.UUID

object DjiUuids {
    /** 16-bit service UUID: 0xFFF0 */
    val SERVICE: UUID = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")

    /** 16-bit characteristic for pairing trigger & incoming telemetry/responses: 0xFFF4 */
    val PAIRING_AND_TELEMETRY: UUID = UUID.fromString("0000fff4-0000-1000-8000-00805f9b34fb")

    /** 16-bit characteristic for command writes (DUML): 0xFFF5 */
    val COMMAND_WRITE: UUID = UUID.fromString("0000fff5-0000-1000-8000-00805f9b34fb")
}

object DjiCommands {
    /** Writing [0x01, 0x00] to 0xFFF4 initiates the pairing / remote handshake */
    val PAIR_TRIGGER: ByteArray = byteArrayOf(0x01, 0x00)
}
