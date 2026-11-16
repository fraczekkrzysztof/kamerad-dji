package at.tellioglu.kamerad.gopro

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GoProProtocolTest {

    @Test
    fun parsesTheModelNameFromHardwareInfo() {
        val payload = byteArrayOf(2, '1'.code.toByte(), '1'.code.toByte(), 12) +
            "HERO11 Black".toByteArray()
        assertEquals("HERO11 Black", parseModelName(payload))
    }

    @Test
    fun rejectsMalformedModelNamePayloads() {
        assertNull(parseModelName(byteArrayOf(2)))
        assertNull(parseModelName(byteArrayOf(2, 1, 1, 10, 'H'.code.toByte())))
    }

    @Test
    fun onlyHero9AndNewerWakeUpWhenConnected() {
        assertFalse(canWakeOverBle("HERO8 Black"))
        assertTrue(canWakeOverBle("HERO9 Black"))
        assertTrue(canWakeOverBle("HERO11 Black"))
        assertTrue(canWakeOverBle(null))
        assertTrue(canWakeOverBle("Something else"))
    }

    @Test
    fun parsesTlvResponsesAndTheirValues() {
        val response = TlvResponse.parse(byteArrayOf(0x13, 0, 70, 1, 85))
        assertEquals(0x13, response?.id)
        assertEquals(0, response?.status)
        assertEquals(85L, response?.values()?.get(70)?.toUnsignedInt())
    }

    @Test
    fun ignoresTruncatedTlvResponses() {
        assertNull(TlvResponse.parse(byteArrayOf(1)))
    }

    @Test
    fun reassemblesContinuationPackets() {
        val accumulator = PacketAccumulator()
        assertNull(accumulator.accept(byteArrayOf(0x05, 1, 2)))
        val message = accumulator.accept(byteArrayOf(0x80.toByte(), 3, 4, 5))
        assertEquals(listOf<Byte>(1, 2, 3, 4, 5), message?.toList())
    }

    @Test
    fun reassemblesExtendedHeaderPackets() {
        val accumulator = PacketAccumulator()
        assertNull(accumulator.accept(byteArrayOf(0x20, 3, 1, 2)))
        val message = accumulator.accept(byteArrayOf(0x80.toByte(), 3))
        assertEquals(listOf<Byte>(1, 2, 3), message?.toList())
    }

    @Test
    fun readsBigEndianStatusValues() {
        assertEquals(0x0102L, byteArrayOf(1, 2).toUnsignedInt())
        assertEquals(0L, ByteArray(0).toUnsignedInt())
    }
}
