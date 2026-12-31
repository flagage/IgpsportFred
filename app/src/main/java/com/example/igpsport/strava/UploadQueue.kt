package com.example.igpsport.strava

import java.io.File

/** FIT files waiting to be imported into Strava, one `<timestamp>.fit` per activity. */
class UploadQueue(private val dir: File) {
    fun add(timestamp: Long, bytes: ByteArray) {
        dir.mkdirs()
        // Write then rename, so an interrupted write is never offered for upload.
        val tmp = File(dir, "$timestamp.tmp")
        tmp.writeBytes(bytes)
        check(tmp.renameTo(file(timestamp))) { "Impossible d'enregistrer $timestamp.fit" }
    }

    fun list(): List<Pair<Long, File>> =
        dir.listFiles { f -> f.extension == "fit" }.orEmpty()
            .mapNotNull { f -> f.nameWithoutExtension.toLongOrNull()?.let { it to f } }
            .sortedBy { it.first }

    fun remove(timestamp: Long) {
        file(timestamp).delete()
    }

    private fun file(timestamp: Long) = File(dir, "$timestamp.fit")
}
