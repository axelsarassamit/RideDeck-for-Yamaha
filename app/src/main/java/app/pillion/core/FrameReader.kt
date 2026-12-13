package app.pillion.core

import app.pillion.protocol.Crc32Mpeg2
import app.pillion.protocol.NaviLiteCodec

/** A frame parsed off the wire. */
data class NaviFrameView(val serviceType: Int, val payload: ByteArray, val frameType: Int = 0, val payloadDataType: Int = 0)

/** Reads bounded complete NaviLite frames using a reusable head/tail buffer. */
class FrameReader(private val channel: ByteChannel) {
    private var buffer = ByteArray(8192)
    private val readBuffer = ByteArray(8192)
    private var head = 0
    private var tail = 0
    private var zeroReads = 0

    fun next(): NaviFrameView {
        fill(NaviLiteCodec.HEADER_SIZE + NaviLiteCodec.CRC_SIZE)
        var skipped = 0
        while (!NaviLiteCodec.hasMagicAt(buffer, head)) {
            check(++skipped <= MAX_RESYNC_BYTES) { "Unrecognized Yamaha data" }
            dropOne()
        }
        fill(NaviLiteCodec.HEADER_SIZE + NaviLiteCodec.CRC_SIZE)
        val length = NaviLiteCodec.frameLengthAt(buffer, head)
        check(length in MIN_FRAME_SIZE..MAX_FRAME_SIZE) { "Invalid Yamaha frame length" }
        fill(length)
        val crc = (buffer[head + 12].toInt() and 255) or ((buffer[head + 13].toInt() and 255) shl 8) or
            ((buffer[head + 14].toInt() and 255) shl 16) or ((buffer[head + 15].toInt() and 255) shl 24)
        val expected = Crc32Mpeg2.compute(buffer.copyOfRange(head, head + 12) + buffer.copyOfRange(head + 16, head + length))
        check(expected == crc) { "Yamaha frame checksum failed" }
        val view = NaviFrameView(
            NaviLiteCodec.serviceTypeAt(buffer, head),
            NaviLiteCodec.payloadAt(buffer, head),
            buffer[head + 5].toInt() and 255,
            buffer[head + 11].toInt() and 255
        )
        head += length
        if (head == tail) { head = 0; tail = 0 }
        return view
    }

    private fun fill(required: Int) {
        require(required in 0..MAX_FRAME_SIZE) { "Yamaha frame exceeds limit" }
        while (tail - head < required) {
            makeWritable()
            val count = channel.read(readBuffer)
            if (count < 0) error("channel closed")
            if (count == 0) {
                check(++zeroReads <= MAX_ZERO_READS) { "Yamaha channel made no progress" }
                continue
            }
            zeroReads = 0
            check(count <= buffer.size - tail) { "Invalid Yamaha channel read count" }
            System.arraycopy(readBuffer, 0, buffer, tail, count)
            tail += count
        }
    }

    private fun makeWritable() {
        if (head > 0) {
            val available = tail - head
            if (available > 0) System.arraycopy(buffer, head, buffer, 0, available)
            head = 0
            tail = available
        }
        if (buffer.size - tail < readBuffer.size) {
            val nextSize = minOf(MAX_BUFFER_SIZE, maxOf(buffer.size * 2, tail + readBuffer.size))
            check(nextSize > buffer.size) { "Yamaha receive buffer exceeds limit" }
            buffer = buffer.copyOf(nextSize)
        }
    }

    private fun dropOne() {
        fill(4)
        head++
    }

    private companion object {
        const val MIN_FRAME_SIZE = 16
        const val MAX_FRAME_SIZE = 1_048_576
        const val MAX_BUFFER_SIZE = MAX_FRAME_SIZE + 8192
        const val MAX_RESYNC_BYTES = 8192
        const val MAX_ZERO_READS = 8
    }
}
