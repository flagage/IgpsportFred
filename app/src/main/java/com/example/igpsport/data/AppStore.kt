package com.example.igpsport.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.dataStore by preferencesDataStore("igpsport")

data class StravaTokens(val accessToken: String, val refreshToken: String, val expiresAt: Long)

data class StravaConfig(
    val clientId: String = "",
    val clientSecret: String = "",
    val tokens: StravaTokens? = null,
)

@Serializable
data class HistoryEntry(
    val timestamp: Long,
    val name: String,
    val status: String,
    val atMillis: Long,
)

class AppStore(private val context: Context) {
    private object K {
        val clientId = stringPreferencesKey("client_id")
        val clientSecret = stringPreferencesKey("client_secret_enc")
        val access = stringPreferencesKey("access_token_enc")
        val refresh = stringPreferencesKey("refresh_token_enc")
        val expiresAt = longPreferencesKey("expires_at")
        val synced = stringSetPreferencesKey("synced_files")
        val history = stringPreferencesKey("history")
        val device = stringPreferencesKey("device_address")
    }

    private val json = Json { ignoreUnknownKeys = true }

    private fun Preferences.toConfig() = StravaConfig(
        clientId = this[K.clientId].orEmpty(),
        clientSecret = this[K.clientSecret]?.let(SecretBox::decrypt).orEmpty(),
        tokens = run {
            val a = this[K.access]?.let(SecretBox::decrypt)
            val r = this[K.refresh]?.let(SecretBox::decrypt)
            if (a != null && r != null) StravaTokens(a, r, this[K.expiresAt] ?: 0) else null
        },
    )

    val stravaConfig: Flow<StravaConfig> = context.dataStore.data.map { it.toConfig() }
    val syncedFiles: Flow<Set<String>> = context.dataStore.data.map { it[K.synced].orEmpty() }
    val deviceAddress: Flow<String?> = context.dataStore.data.map { it[K.device] }
    val history: Flow<List<HistoryEntry>> = context.dataStore.data.map { p ->
        p[K.history]?.let { runCatching { json.decodeFromString<List<HistoryEntry>>(it) }.getOrNull() }.orEmpty()
    }

    suspend fun config(): StravaConfig = stravaConfig.first()

    suspend fun saveCredentials(clientId: String, clientSecret: String) {
        context.dataStore.edit {
            it[K.clientId] = clientId.trim()
            it[K.clientSecret] = SecretBox.encrypt(clientSecret.trim())
        }
    }

    suspend fun saveTokens(t: StravaTokens) {
        context.dataStore.edit {
            it[K.access] = SecretBox.encrypt(t.accessToken)
            it[K.refresh] = SecretBox.encrypt(t.refreshToken)
            it[K.expiresAt] = t.expiresAt
        }
    }

    suspend fun clearTokens() {
        context.dataStore.edit { it.remove(K.access); it.remove(K.refresh); it.remove(K.expiresAt) }
    }

    suspend fun saveDevice(address: String) {
        context.dataStore.edit { it[K.device] = address }
    }

    suspend fun markSynced(timestamp: Long) {
        context.dataStore.edit { it[K.synced] = it[K.synced].orEmpty() + timestamp.toString() }
    }

    suspend fun addHistory(entry: HistoryEntry) {
        context.dataStore.edit { p ->
            val cur = p[K.history]?.let { runCatching { json.decodeFromString<List<HistoryEntry>>(it) }.getOrNull() }
                .orEmpty()
            p[K.history] = json.encodeToString((listOf(entry) + cur).take(200))
        }
    }
}
