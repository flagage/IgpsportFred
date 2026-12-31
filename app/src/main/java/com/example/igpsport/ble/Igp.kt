package com.example.igpsport.ble

/** iGPSPORT framing: 20-byte header (CRC-8/MAXIM) followed by a protobuf body. */
object Igp {
    const val HEADER_SIZE = 20
    const val TYPE_PB = 0x01
    const val TYPE_CONFIRM = 0x02
    const val TYPE_REQUEST = 0x03

    const val SERVICE_CYCLING_DATA = 6

    const val OP_LIST_GET = 1
    const val OP_LIST_SEND = 2
    const val OP_FILE_GET = 3
    const val OP_FILE_SEND = 4

    const val TAG_DEFAULT = 0xFF
    const val TAG_TRANSMIT_COMPLETE = 0x55

    fun crc8(data: ByteArray, from: Int = 0, to: Int = data.size): Int {
        var crc = 0
        for (i in from until to) {
            crc = crc xor (data[i].toInt() and 0xFF)
            repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor 0x8C else crc ushr 1 }
        }
        return crc and 0xFF
    }

    fun buildHead(body: ByteArray, service: Int, operation: Int, fileTag: Int): ByteArray {
        val h = ByteArray(HEADER_SIZE) { 0xFF.toByte() }
        h[0] = TYPE_PB.toByte()
        h[1] = service.toByte()
        h[3] = fileTag.toByte()
        h[4] = operation.toByte()
        h[7] = (body.size ushr 8).toByte()
        h[8] = body.size.toByte()
        h[9] = crc8(body).toByte()
        h[10] = TYPE_PB.toByte()
        h[19] = crc8(h, 0, 19).toByte()
        return h
    }

    fun request(op: Int, body: ByteArray, fileTag: Int = TAG_DEFAULT): ByteArray =
        buildHead(body, SERVICE_CYCLING_DATA, op, fileTag) + body

    /** Request the activity list; index range is inclusive (proto3: zero start omitted). */
    fun listRequest(end: Int = 100): ByteArray {
        val range = Proto.varintField(4, end.toLong())
        val body = Proto.varintField(1, SERVICE_CYCLING_DATA.toLong()) +
            Proto.varintField(2, OP_LIST_GET.toLong()) +
            Proto.bytesField(6, range)
        return request(OP_LIST_GET, body)
    }

    /** FILE_GET must carry file_tag 0x55 or the device silently ignores it. */
    fun fileRequest(timestamp: Long): ByteArray {
        val flag = Proto.varintField(1, timestamp)
        val body = Proto.varintField(1, SERVICE_CYCLING_DATA.toLong()) +
            Proto.varintField(2, OP_FILE_GET.toLong()) +
            Proto.bytesField(3, flag)
        return request(OP_FILE_GET, body, TAG_TRANSMIT_COMPLETE)
    }
}

class Frame(
    val type: Int,
    val service: Int,
    val fileTag: Int,
    val operation: Int,
    val payload: ByteArray,
)

class FrameException(message: String) : Exception(message)

/** Rebuilds whole frames from BLE notification chunks. One instance per characteristic. */
class FrameReassembler(private val onProgress: (received: Int, expected: Int) -> Unit = { _, _ -> }) {
    private var buf = ByteArray(0)
    private var len = 0

    fun feed(data: ByteArray): List<Frame> {
        append(data)
        val out = mutableListOf<Frame>()
        while (len >= Igp.HEADER_SIZE) {
            val expected = try {
                expectedSize()
            } catch (e: FrameException) {
                reset()
                return out
            } ?: return out
            onProgress(minOf(len, expected), expected)
            if (len < expected) return out
            val frame = try {
                parse(buf.copyOf(expected))
            } catch (e: FrameException) {
                reset()
                return out
            }
            System.arraycopy(buf, expected, buf, 0, len - expected)
            len -= expected
            out += frame
        }
        return out
    }

    private fun append(data: ByteArray) {
        if (len + data.size > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, len + data.size))
        System.arraycopy(data, 0, buf, len, data.size)
        len += data.size
    }

    private fun reset() {
        buf = ByteArray(0)
        len = 0
    }

    private fun u8(i: Int) = buf[i].toInt() and 0xFF

    /** Returns null when more bytes are needed to learn the frame size. */
    private fun expectedSize(): Int? {
        return when (u8(0)) {
            Igp.TYPE_CONFIRM, Igp.TYPE_REQUEST -> Igp.HEADER_SIZE
            Igp.TYPE_PB -> {
                if (u8(3) != Igp.TAG_TRANSMIT_COMPLETE) return Igp.HEADER_SIZE + ((u8(7) shl 8) or u8(8))
                // Download stream: payload_size is bogus; real length = 4 + pb_size + file_size.
                if (len < Igp.HEADER_SIZE + 4) return null
                val pbSize = Proto.u32be(buf, Igp.HEADER_SIZE).toInt()
                val pbEnd = Igp.HEADER_SIZE + 4 + pbSize
                if (pbSize < 0 || pbSize > 1024) throw FrameException("bad pb_size $pbSize")
                if (len < pbEnd) return null
                pbEnd + Proto.fileSize(buf.copyOfRange(Igp.HEADER_SIZE + 4, pbEnd)).toInt()
            }
            else -> throw FrameException("unknown frame type")
        }
    }

    private fun parse(f: ByteArray): Frame {
        if (Igp.crc8(f, 0, 19) != (f[19].toInt() and 0xFF)) throw FrameException("header CRC mismatch")
        val type = f[0].toInt() and 0xFF
        val tag = f[3].toInt() and 0xFF
        val payload = f.copyOfRange(Igp.HEADER_SIZE, f.size)
        if (type == Igp.TYPE_PB && tag != Igp.TAG_TRANSMIT_COMPLETE &&
            Igp.crc8(payload) != (f[9].toInt() and 0xFF)
        ) {
            throw FrameException("payload CRC mismatch")
        }
        return Frame(type, f[1].toInt() and 0xFF, tag, f[4].toInt() and 0xFF, payload)
    }
}
