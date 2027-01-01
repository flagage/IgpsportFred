package com.example.igpsport.data

import android.content.Context
import androidx.datastore.preferences.core.edit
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

@Serializable
data class HistoryEntry(
    val timestamp: Long,
    val name: String,
    val status: String,
    val atMillis: Long,
)

class AppStore(private val context: Context) {
    private object K {
        val synced = stringSetPreferencesKey("synced_files")
        val history = stringPreferencesKey("history")
        val device = stringPreferencesKey("device_address")
    }

    private val json = Json { ignoreUnknownKeys = true }

    val syncedFiles: Flow<Set<String>> = context.dataStore.data.map { it[K.synced].orEmpty() }
    val deviceAddress: Flow<String?> = context.dataStore.data.map { it[K.device] }
    val history: Flow<List<HistoryEntry>> = context.dataStore.data.map { p ->
        p[K.history]?.let { runCatching { json.decodeFromString<List<HistoryEntry>>(it) }.getOrNull() }.orEmpty()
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
