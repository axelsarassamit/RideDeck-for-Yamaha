package app.pillion.core

import org.junit.Assert.assertEquals
import org.junit.Test

class CcuTelemetryTest {
    private fun messageField(number: Int, body: ByteArray): ByteArray = byteArrayOf(((number shl 3) or 2).toByte(), body.size.toByte()) + body

    @Test fun ignoresMalformedFaultEntriesFromOtherServersBeforeValidatingThem() {
        val unrelated = CcuProtocol.integer(1, 7) + CcuProtocol.integer(2, 999_999) + CcuProtocol.integer(3, 99)
        val target = CcuProtocol.integer(1, 1248) + CcuProtocol.integer(2, 42) + CcuProtocol.integer(3, 1)
        val payload = messageField(3, unrelated) + messageField(3, target)
        assertEquals(listOf(CcuTelemetry.Fault(1248, 42, 1)), CcuTelemetry.faults(CcuProtocol.Message(0x106, payload)))
    }
}
