package com.example.igpsport.ble

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IgpTest {
    private fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun crc8MatchesMaximCheckValue() {
        assertEquals(0xA1, Igp.crc8("123456789".toByteArray()))
    }

    @Test
    fun headersMatchCapturedFrames() {
        // LIST_NUM_GET and FILE_GET frames captured in liGPSPORT docs/PROTOCOL.md §7.5.
        val listNum = Igp.request(8, hex("08 06 10 08"))
        assertArrayEquals(hex("01 06 ff ff 08 ff ff 00 04 e3 01 ff ff ff ff ff ff ff ff 0b 08 06 10 08"), listNum)

        val fileGet = Igp.fileRequest(1147795610L)
        assertArrayEquals(
            hex("01 06 ff 55 03 ff ff 00 0c 6b 01 ff ff ff ff ff ff ff ff 29 08 06 10 03 1a 06 08 9a f1 a7 a3 04"),
            fileGet.copyOf(32).also { assertEquals(32, fileGet.size) },
        )
    }

    @Test
    fun listRequestBody() {
        assertArrayEquals(hex("08 06 10 01 32 02 20 64"), Igp.listRequest().copyOfRange(20, 28))
    }

    @Test
    fun decodesListAndSkipsPadding() {
        val e1 = Proto.bytesField(3, Proto.varintField(1, 1147795610L) + Proto.varintField(2, 15572L))
        val pad = Proto.bytesField(3, ByteArray(0))
        val body = Proto.varintField(1, 6) + Proto.varintField(2, 2) + e1 + pad
        assertEquals(listOf(ActivityEntry(1147795610L, 15572L)), Proto.decodeList(body))
    }

    private fun fitFile(): ByteArray {
        val data = ByteArray(40) { it.toByte() }
        val head = ByteArray(12)
        head[0] = 12
        head[4] = data.size.toByte()
        ".FIT".toByteArray().copyInto(head, 8)
        val body = head + data
        val crc = Fit.crc16(body, 0, body.size)
        return body + byteArrayOf(crc.toByte(), (crc ushr 8).toByte())
    }

    @Test
    fun fitValidation() {
        val f = fitFile()
        assertTrue(Fit.isValid(f))
        f[20] = (f[20] + 1).toByte()
        assertFalse(Fit.isValid(f))
    }

    @Test
    fun reassemblesChunkedDownloadWithBogusHeaderSize() {
        val fit = fitFile()
        val pb = Proto.varintField(1, fit.size.toLong())
        val head = Igp.buildHead(ByteArray(0), 6, Igp.OP_FILE_SEND, Igp.TAG_TRANSMIT_COMPLETE)
        head[7] = 0x07; head[8] = 0xA7.toByte(); head[9] = 0
        head[19] = Igp.crc8(head, 0, 19).toByte()
        val stream = head + byteArrayOf(0, 0, 0, pb.size.toByte()) + pb + fit

        val r = FrameReassembler()
        val frames = stream.toList().chunked(20).flatMap { r.feed(it.toByteArray()) }
        assertEquals(1, frames.size)
        assertEquals(Igp.OP_FILE_SEND, frames[0].operation)
        assertArrayEquals(fit, Proto.extractFile(frames[0].payload))
    }

    @Test
    fun interleavedStreamsDoNotMix() {
        val body = Proto.varintField(1, 6) + Proto.varintField(2, 2)
        val frame = Igp.request(Igp.OP_LIST_SEND, body)
        val r = FrameReassembler()
        assertEquals(0, r.feed(frame.copyOf(10)).size)
        assertEquals(1, r.feed(frame.copyOfRange(10, frame.size)).size)
    }
}
