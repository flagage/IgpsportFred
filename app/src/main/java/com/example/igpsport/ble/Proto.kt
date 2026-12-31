package com.example.igpsport.ble

import java.io.ByteArrayOutputStream

data class ActivityEntry(val timestamp: Long, val fileSize: Long)

/** Minimal protobuf codec: only the few CYCLING_DATA fields this app needs. */
object Proto {
    private fun varint(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    fun varintField(field: Int, value: Long): ByteArray {
        if (value == 0L) return ByteArray(0)
        val out = ByteArrayOutputStream()
        varint(out, (field shl 3).toLong())
        varint(out, value)
        return out.toByteArray()
    }

    fun bytesField(field: Int, value: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        varint(out, ((field shl 3) or 2).toLong())
        varint(out, value.size.toLong())
        out.write(value)
        return out.toByteArray()
    }

    fun u32be(b: ByteArray, off: Int): Long =
        ((b[off].toLong() and 0xFF) shl 24) or ((b[off + 1].toLong() and 0xFF) shl 16) or
            ((b[off + 2].toLong() and 0xFF) shl 8) or (b[off + 3].toLong() and 0xFF)

    private class Reader(val b: ByteArray) {
        var pos = 0
        fun hasMore() = pos < b.size
        fun varint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                if (pos >= b.size || shift > 63) throw FrameException("truncated varint")
                val x = b[pos++].toInt() and 0xFF
                result = result or ((x and 0x7F).toLong() shl shift)
                if (x and 0x80 == 0) return result
                shift += 7
            }
        }
        fun bytes(): ByteArray {
            val n = varint().toInt()
            if (n < 0 || pos + n > b.size) throw FrameException("truncated field")
            return b.copyOfRange(pos, pos + n).also { pos += n }
        }
        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> pos += 8
                2 -> bytes()
                5 -> pos += 4
                else -> throw FrameException("unsupported wire type $wire")
            }
        }
    }

    /** `file_download.file_size` (field 1). */
    fun fileSize(pb: ByteArray): Long {
        val r = Reader(pb)
        while (r.hasMore()) {
            val tag = r.varint()
            if (tag == (1L shl 3)) return r.varint() else r.skip((tag and 7).toInt())
        }
        return 0
    }

    /** Entries of a LIST_SEND reply (`cycling_data_file_flag_msg`, field 3); zero padders dropped. */
    fun decodeList(payload: ByteArray): List<ActivityEntry> {
        val out = mutableListOf<ActivityEntry>()
        val r = Reader(payload)
        while (r.hasMore()) {
            val tag = r.varint()
            if (tag == ((3L shl 3) or 2)) {
                val e = Reader(r.bytes())
                var ts = 0L
                var size = 0L
                while (e.hasMore()) {
                    when (val t = e.varint()) {
                        (1L shl 3) -> ts = e.varint()
                        (2L shl 3) -> size = e.varint()
                        else -> e.skip((t and 7).toInt())
                    }
                }
                if (ts != 0L || size != 0L) out += ActivityEntry(ts, size)
            } else {
                r.skip((tag and 7).toInt())
            }
        }
        return out
    }

    /** Splits a FILE_SEND payload `[u32 pb_size][file_download][file bytes]` into the file bytes. */
    fun extractFile(payload: ByteArray): ByteArray {
        if (payload.size < 4) throw FrameException("download payload too short")
        val pbSize = u32be(payload, 0).toInt()
        val start = 4 + pbSize
        val size = fileSize(payload.copyOfRange(4, start)).toInt()
        if (payload.size < start + size) throw FrameException("download truncated")
        return payload.copyOfRange(start, start + size)
    }
}

object Fit {
    private val table = intArrayOf(
        0x0000, 0xCC01, 0xD801, 0x1400, 0xF001, 0x3C00, 0x2800, 0xE401,
        0xA001, 0x6C00, 0x7800, 0xB401, 0x5000, 0x9C01, 0x8801, 0x4400,
    )

    fun crc16(data: ByteArray, from: Int, to: Int): Int {
        var crc = 0
        for (i in from until to) {
            val b = data[i].toInt() and 0xFF
            crc = (crc ushr 4 and 0x0FFF) xor table[crc and 0xF] xor table[b and 0xF]
            crc = (crc ushr 4 and 0x0FFF) xor table[crc and 0xF] xor table[b ushr 4]
        }
        return crc
    }

    /** True if the file has a `.FIT` header, a consistent length and a valid trailing CRC-16. */
    fun isValid(f: ByteArray): Boolean {
        if (f.size < 16) return false
        val headerSize = f[0].toInt() and 0xFF
        if (headerSize < 12 || f.size < headerSize + 2) return false
        if (String(f, 8, 4, Charsets.ISO_8859_1) != ".FIT") return false
        val dataSize = (f[4].toLong() and 0xFF) or ((f[5].toLong() and 0xFF) shl 8) or
            ((f[6].toLong() and 0xFF) shl 16) or ((f[7].toLong() and 0xFF) shl 24)
        if (f.size.toLong() != headerSize + dataSize + 2) return false
        val stored = (f[f.size - 2].toInt() and 0xFF) or ((f[f.size - 1].toInt() and 0xFF) shl 8)
        return crc16(f, 0, f.size - 2) == stored
    }
}
