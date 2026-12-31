package com.example.igpsport.strava

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class UploadQueueTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun listsCompleteFitFilesInOrderAndRemovesThem() {
        val dir = File(tmp.root, "pending")
        val queue = UploadQueue(dir)
        queue.add(20, byteArrayOf(2))
        queue.add(3, byteArrayOf(1))
        File(dir, "7.tmp").writeBytes(byteArrayOf(0))

        assertEquals(listOf(3L, 20L), queue.list().map { it.first })
        assertArrayEquals(byteArrayOf(1), queue.list().first().second.readBytes())

        queue.remove(3)
        assertEquals(listOf(20L), queue.list().map { it.first })
    }
}
