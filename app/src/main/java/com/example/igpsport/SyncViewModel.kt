package com.example.igpsport

import android.app.Application
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.igpsport.ble.BleState
import com.example.igpsport.ble.IgpsportBleManager
import com.example.igpsport.ble.ScannedDevice
import com.example.igpsport.data.AppStore
import com.example.igpsport.data.HistoryEntry
import com.example.igpsport.data.StravaConfig
import com.example.igpsport.strava.StravaApiClient
import com.example.igpsport.strava.TokenManager
import com.example.igpsport.strava.UploadResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class SyncUiState(
    val scanning: Boolean = false,
    val showAllDevices: Boolean = false,
    val devices: List<ScannedDevice> = emptyList(),
    val selectedAddress: String? = null,
    val syncing: Boolean = false,
    val status: String = "Prêt",
    val progress: Float? = null,
    val authUrl: String? = null,
    val pendingCount: Int = 0,
    val logs: List<String> = emptyList(),
)

class SyncViewModel(app: Application) : AndroidViewModel(app) {
    private val store = AppStore(app)
    private val http = OkHttpClient.Builder().callTimeout(120, TimeUnit.SECONDS).build()
    private val tokens = TokenManager(store, http)
    private val strava = StravaApiClient(app, tokens, http)
    private val ble = IgpsportBleManager(app)

    private val _ui = MutableStateFlow(SyncUiState(pendingCount = strava.pending().size))
    val ui: StateFlow<SyncUiState> = _ui

    val config: StateFlow<StravaConfig> = store.stravaConfig.stateIn(viewModelScope, SharingStarted.Eagerly, StravaConfig())
    val history: StateFlow<List<HistoryEntry>> = store.history.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val bleState: StateFlow<BleState> = ble.state

    private var scanJob: Job? = null
    private var syncJob: Job? = null

    init {
        viewModelScope.launch { store.deviceAddress.first()?.let { a -> _ui.update { it.copy(selectedAddress = a) } } }
        viewModelScope.launch {
            ble.downloadProgress.collect { p -> if (_ui.value.syncing && p in 0.001f..0.999f) _ui.update { it.copy(progress = p) } }
        }
    }

    private fun log(msg: String) {
        val line = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date()) + "  " + msg
        _ui.update { it.copy(logs = (it.logs + line).takeLast(300)) }
    }

    fun saveCredentials(clientId: String, secret: String) = viewModelScope.launch {
        store.saveCredentials(clientId, secret)
        log("Identifiants Strava enregistrés")
    }

    fun startStravaAuth() = viewModelScope.launch {
        runCatching { tokens.authorizationUrl() }
            .onSuccess { url -> _ui.update { it.copy(authUrl = url) } }
            .onFailure { log("Strava : ${it.message}") }
    }

    fun cancelAuth() = _ui.update { it.copy(authUrl = null) }

    /** Called by the WebView for each navigation; returns true when the URL was the redirect. */
    fun onAuthNavigation(url: String): Boolean {
        val code = try {
            if (!url.startsWith(TokenManager.REDIRECT_URI)) return false
            tokens.extractCode(url)
        } catch (e: Exception) {
            log(e.message ?: "Autorisation refusée")
            null
        }
        _ui.update { it.copy(authUrl = null) }
        if (code != null) viewModelScope.launch {
            runCatching { tokens.exchangeCode(code) }
                .onSuccess { log("Strava connecté") }
                .onFailure { log("Échange du code échoué : ${it.message}") }
        }
        return true
    }

    fun disconnectStrava() = viewModelScope.launch { store.clearTokens(); log("Strava déconnecté") }

    fun setShowAll(v: Boolean) = _ui.update { it.copy(showAllDevices = v) }

    fun toggleScan() {
        if (scanJob?.isActive == true) {
            scanJob?.cancel()
            _ui.update { it.copy(scanning = false) }
            return
        }
        _ui.update { it.copy(scanning = true, devices = emptyList()) }
        scanJob = viewModelScope.launch {
            log("Scan BLE démarré" + if (_ui.value.showAllDevices) " (tous les appareils)" else "")
            ble.scan(_ui.value.showAllDevices)
                .catch { log("Scan : ${it.message}") }
                .collect { d ->
                    _ui.update { s -> s.copy(devices = (s.devices.filter { it.address != d.address } + d).sortedByDescending { it.rssi }) }
                }
            _ui.update { it.copy(scanning = false) }
        }
    }

    fun selectDevice(d: ScannedDevice) {
        scanJob?.cancel()
        _ui.update { it.copy(selectedAddress = d.address, scanning = false) }
        viewModelScope.launch { store.saveDevice(d.address) }
        log("Compteur sélectionné : ${d.name}")
        connect()
    }

    /** Opens the GATT link (services, MTU, notifications) so the user can check it works. */
    fun connect() {
        val address = _ui.value.selectedAddress ?: return
        if (_ui.value.syncing) return
        viewModelScope.launch {
            setStatus("Connexion au compteur…")
            log("Connexion BLE à $address")
            try {
                ble.connect(address)
                setStatus("Compteur connecté")
                log("Compteur connecté (services et notifications activés)")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                setStatus("Connexion impossible : ${e.message}")
                log("Connexion échouée : ${e.message}")
            }
        }
    }

    fun disconnectDevice() {
        if (_ui.value.syncing) return
        ble.disconnect()
        log("Compteur déconnecté")
    }

    fun sync() {
        if (syncJob?.isActive == true) return
        syncJob = viewModelScope.launch {
            val app = getApplication<Application>()
            val serviceIntent = Intent(app, SyncService::class.java)
            runCatching { ContextCompat.startForegroundService(app, serviceIntent) }
                .onFailure { log("Service de premier plan indisponible : ${it.message}") }
            _ui.update { it.copy(syncing = true, progress = null) }
            try {
                runSync()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Erreur : ${e.message}")
                setStatus("Échec : ${e.message}")
            } finally {
                ble.disconnect()
                app.stopService(serviceIntent)
                _ui.update { it.copy(syncing = false, progress = null, pendingCount = strava.pending().size) }
            }
        }
    }

    private fun setStatus(s: String) = _ui.update { it.copy(status = s) }

    private suspend fun runSync() {
        if (config.value.tokens == null) {
            setStatus("Connectez d'abord Strava")
            return
        }
        flushPending()
        val address = _ui.value.selectedAddress ?: run { setStatus("Sélectionnez un compteur"); return }
        scanJob?.cancel()

        setStatus("Connexion au compteur…")
        log("Connexion BLE à $address")
        ble.connect(address)

        setStatus("Lecture de la liste des activités…")
        val synced = store.syncedFiles.first()
        val queued = strava.pending().map { it.first.toString() }.toSet()
        val all = ble.listActivities()
        val fresh = all.filter { it.timestamp.toString() !in synced && it.timestamp.toString() !in queued }
        log("${all.size} activité(s) sur le compteur, ${fresh.size} nouvelle(s)")

        fresh.forEachIndexed { i, entry ->
            setStatus("Téléchargement ${i + 1}/${fresh.size}")
            log("Téléchargement de ${entry.timestamp} (${entry.fileSize} octets)")
            val bytes = ble.downloadActivity(entry.timestamp)
            handleUpload(entry.timestamp, bytes, "${i + 1}/${fresh.size}")
        }
        setStatus(if (fresh.isEmpty()) "Rien de nouveau" else "Synchronisation terminée")
    }

    private suspend fun flushPending() {
        for ((ts, file) in strava.pending()) {
            setStatus("Renvoi d'une activité en attente…")
            val result = strava.upload(file.readBytes(), "$ts.fit", activityName(ts))
            if (result is UploadResult.Offline) {
                log("Toujours hors ligne : ${result.reason}")
                return
            }
            finish(ts, result)
            strava.removePending(ts)
        }
    }

    private suspend fun handleUpload(ts: Long, bytes: ByteArray, label: String) {
        setStatus("Envoi vers Strava $label")
        val result = try {
            strava.upload(bytes, "$ts.fit", activityName(ts))
        } catch (e: com.example.igpsport.strava.StravaAuthException) {
            UploadResult.Offline(e.message ?: "authentification")
        }
        if (result is UploadResult.Offline) {
            strava.savePending(ts, bytes)
            log("Hors ligne, $ts mis en file d'attente (${result.reason})")
            store.addHistory(HistoryEntry(ts, activityName(ts), "En attente", System.currentTimeMillis()))
        } else {
            finish(ts, result)
        }
    }

    private suspend fun finish(ts: Long, result: UploadResult) {
        val (label, done) = when (result) {
            UploadResult.Created -> "Envoyé" to true
            UploadResult.Duplicate -> "Déjà sur Strava" to true
            is UploadResult.Rejected -> "Refusé (${result.reason})" to false
            is UploadResult.Offline -> "En attente" to false
        }
        if (done) store.markSynced(ts)
        log("$ts : $label")
        store.addHistory(HistoryEntry(ts, activityName(ts), label, System.currentTimeMillis()))
    }

    override fun onCleared() {
        ble.disconnect()
    }

    companion object {
        private const val FIT_EPOCH_OFFSET = 631_065_600L

        /** Device timestamps are in FIT epoch (since 1989-12-31) on observed firmware. */
        fun activityName(ts: Long): String {
            val unix = if (ts < 1_500_000_000L) ts + FIT_EPOCH_OFFSET else ts
            return "Sortie vélo - " + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(unix * 1000))
        }
    }
}
