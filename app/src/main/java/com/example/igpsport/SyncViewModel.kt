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
import com.example.igpsport.strava.UploadQueue
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class SyncUiState(
    val scanning: Boolean = false,
    val showAllDevices: Boolean = false,
    val devices: List<ScannedDevice> = emptyList(),
    val selectedAddress: String? = null,
    val syncing: Boolean = false,
    val status: String = "Prêt",
    val progress: Float? = null,
    val pendingCount: Int = 0,
    /** Files offered to the Strava import page; non-null while it is open. */
    val uploading: List<File>? = null,
    val supplied: List<File> = emptyList(),
    val confirmUpload: Boolean = false,
    val logs: List<String> = emptyList(),
)

class SyncViewModel(app: Application) : AndroidViewModel(app) {
    private val store = AppStore(app)
    private val queue = UploadQueue(File(app.filesDir, "pending"))
    private val ble = IgpsportBleManager(app)

    private val _ui = MutableStateFlow(SyncUiState(pendingCount = queue.list().size))
    val ui: StateFlow<SyncUiState> = _ui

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

    fun openUpload() {
        val files = queue.list().map { it.second }
        if (files.isNotEmpty()) _ui.update { it.copy(uploading = files, supplied = emptyList()) }
    }

    fun onFilesSupplied(files: List<File>) = _ui.update { it.copy(supplied = files) }

    /** The page gives no reliable success signal, so ask the user when files were handed over. */
    fun closeUpload() = _ui.update { it.copy(uploading = null, confirmUpload = it.supplied.isNotEmpty()) }

    fun confirmUpload(sent: Boolean) {
        val files = _ui.value.supplied
        _ui.update { it.copy(confirmUpload = false, supplied = emptyList()) }
        if (!sent) return
        viewModelScope.launch {
            for (file in files) {
                val ts = file.nameWithoutExtension.toLong()
                store.markSynced(ts)
                queue.remove(ts)
                log("$ts : Envoyé")
                store.addHistory(HistoryEntry(ts, activityName(ts), "Envoyé", System.currentTimeMillis()))
            }
            _ui.update { it.copy(pendingCount = queue.list().size) }
        }
    }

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
                _ui.update { it.copy(syncing = false, progress = null, pendingCount = queue.list().size) }
            }
        }
    }

    private fun setStatus(s: String) = _ui.update { it.copy(status = s) }

    private suspend fun runSync() {
        val address = _ui.value.selectedAddress ?: run { setStatus("Sélectionnez un compteur"); return }
        scanJob?.cancel()

        setStatus("Connexion au compteur…")
        log("Connexion BLE à $address")
        ble.connect(address)

        setStatus("Lecture de la liste des activités…")
        val synced = store.syncedFiles.first()
        val queued = queue.list().map { it.first.toString() }.toSet()
        val all = ble.listActivities()
        val fresh = all.filter { it.timestamp.toString() !in synced && it.timestamp.toString() !in queued }
        log("${all.size} activité(s) sur le compteur, ${fresh.size} nouvelle(s)")

        fresh.forEachIndexed { i, entry ->
            setStatus("Téléchargement ${i + 1}/${fresh.size}")
            log("Téléchargement de ${entry.timestamp} (${entry.fileSize} octets)")
            val bytes = ble.downloadActivity(entry.timestamp)
            queue.add(entry.timestamp, bytes)
            store.addHistory(HistoryEntry(entry.timestamp, activityName(entry.timestamp), "À envoyer", System.currentTimeMillis()))
            _ui.update { it.copy(pendingCount = queue.list().size) }
        }
        setStatus(if (fresh.isEmpty()) "Rien de nouveau" else "Synchronisation terminée")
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
