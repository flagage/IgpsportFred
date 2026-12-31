package com.example.igpsport.strava

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException

sealed interface UploadResult {
    /** Accepted by Strava (HTTP 201). */
    data object Created : UploadResult
    /** Already on Strava (HTTP 409 or duplicate reported by upload processing). */
    data object Duplicate : UploadResult
    /** No network: the file should be kept for a later retry. */
    data class Offline(val reason: String) : UploadResult
    /** Strava refused the file; retrying will not help. */
    data class Rejected(val reason: String) : UploadResult
}

@Serializable
private data class UploadStatus(
    val id: Long = 0,
    val error: String? = null,
    val status: String? = null,
    val activity_id: Long? = null,
)

class StravaApiClient(
    context: Context,
    private val tokens: TokenManager,
    private val http: OkHttpClient,
) {
    private companion object {
        const val UPLOADS = "https://www.strava.com/api/v3/uploads"
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val pendingDir = File(context.filesDir, "pending").apply { mkdirs() }

    /** Uploads one FIT file; never throws for network problems (returns [UploadResult.Offline]). */
    suspend fun upload(bytes: ByteArray, fileName: String, activityName: String): UploadResult =
        try {
            doUpload(bytes, fileName, activityName, retryAuth = true)
        } catch (e: IOException) {
            UploadResult.Offline(e.message ?: "réseau indisponible")
        }

    private suspend fun doUpload(bytes: ByteArray, fileName: String, name: String, retryAuth: Boolean): UploadResult {
        val token = tokens.validAccessToken()
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", fileName, bytes.toRequestBody("application/octet-stream".toMediaType()))
            .addFormDataPart("data_type", "fit")
            .addFormDataPart("name", name)
            .build()
        val req = Request.Builder().url(UPLOADS).header("Authorization", "Bearer $token").post(body).build()
        val (code, text) = withContext(Dispatchers.IO) {
            http.newCall(req).execute().use { it.code to it.body?.string().orEmpty() }
        }
        return when {
            code == 201 -> confirm(runCatching { json.decodeFromString<UploadStatus>(text) }.getOrNull(), token)
            code == 409 -> UploadResult.Duplicate
            code == 401 && retryAuth -> {
                tokens.validAccessToken(forceRefresh = true)
                doUpload(bytes, fileName, name, retryAuth = false)
            }
            code == 429 || code >= 500 -> UploadResult.Offline("Strava indisponible (HTTP $code)")
            else -> UploadResult.Rejected("HTTP $code")
        }
    }

    /** Strava processes uploads asynchronously; a duplicate shows up as an error on the upload status. */
    private suspend fun confirm(initial: UploadStatus?, token: String): UploadResult {
        var s = initial ?: return UploadResult.Created
        repeat(10) {
            s.error?.let { return if (it.contains("duplicate", true)) UploadResult.Duplicate else UploadResult.Rejected(it) }
            if (s.activity_id != null) return UploadResult.Created
            delay(2_000)
            val req = Request.Builder().url("$UPLOADS/${s.id}").header("Authorization", "Bearer $token").build()
            val text = withContext(Dispatchers.IO) {
                http.newCall(req).execute().use { if (it.isSuccessful) it.body?.string() else null }
            } ?: return UploadResult.Created
            s = runCatching { json.decodeFromString<UploadStatus>(text) }.getOrNull() ?: return UploadResult.Created
        }
        return UploadResult.Created
    }

    // Offline queue: FIT files kept in filesDir/pending until Strava is reachable.

    fun savePending(timestamp: Long, bytes: ByteArray) {
        File(pendingDir, "$timestamp.fit").writeBytes(bytes)
    }

    fun pending(): List<Pair<Long, File>> =
        pendingDir.listFiles { f -> f.extension == "fit" }.orEmpty()
            .mapNotNull { f -> f.nameWithoutExtension.toLongOrNull()?.let { it to f } }
            .sortedBy { it.first }

    fun removePending(timestamp: Long) {
        File(pendingDir, "$timestamp.fit").delete()
    }
}
