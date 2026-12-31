@file:Suppress("DEPRECATION")
@file:SuppressLint("MissingPermission")

package com.example.igpsport.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

data class ScannedDevice(val name: String, val address: String, val rssi: Int)

enum class BleState { DISCONNECTED, CONNECTING, READY }

class BleException(message: String) : Exception(message)

class IgpsportBleManager(private val context: Context) {

    private companion object {
        // Channel suffixes: 8e control, 9e data, 7e activities (list/download), 6e uploads.
        val SUFFIXES = listOf("8e", "9e", "7e", "6e")
        const val ACTIVITY_SUFFIX = "7e"
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        val NAME_KEYWORDS = listOf("BSC", "IGS", "IGPSPORT", "100MAX")

        fun service(s: String) = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca$s")
        fun rx(s: String) = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca$s")
        fun tx(s: String) = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca$s")

        // The first LIST_GET after connecting is often never answered; retry with a short first probe.
        val LIST_TIMEOUTS_MS = listOf(5_000L, 15_000L, 25_000L)
        const val DOWNLOAD_TIMEOUT_MS = 180_000L
    }

    private val adapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    private val _state = MutableStateFlow(BleState.DISCONNECTED)
    val state: StateFlow<BleState> = _state

    /** Progress of the file currently being downloaded, 0..1. */
    val downloadProgress = MutableStateFlow(0f)

    private var gatt: BluetoothGatt? = null
    private var mtu = 23
    private val opLock = Mutex()
    private val frames = Channel<Frame>(Channel.UNLIMITED)
    private val reassemblers = HashMap<UUID, FrameReassembler>()

    private var connectWaiter: CompletableDeferred<Unit>? = null
    private var servicesWaiter: CompletableDeferred<Unit>? = null
    private var mtuWaiter: CompletableDeferred<Unit>? = null
    private var descriptorWaiter: CompletableDeferred<Unit>? = null
    private var writeWaiter: CompletableDeferred<Unit>? = null

    /** With [showAll], every BLE device is reported (useful when the meter's name is unexpected). */
    fun scan(showAll: Boolean = false): Flow<ScannedDevice> = callbackFlow {
        val scanner = adapter?.bluetoothLeScanner ?: throw BleException("Bluetooth indisponible ou désactivé")
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName ?: result.device.name
                val normalized = name?.uppercase()?.replace(" ", "").orEmpty()
                val hasUart = result.scanRecord?.serviceUuids.orEmpty().any { u ->
                    u.uuid.toString().startsWith("6e400001-b5a3-f393-e0a9-e50e24dcca")
                }
                val matches = NAME_KEYWORDS.any { normalized.contains(it) } || hasUart
                if (showAll || matches) {
                    trySend(ScannedDevice(name ?: "(sans nom)", result.device.address, result.rssi))
                }
            }

            override fun onScanFailed(errorCode: Int) {
                close(BleException("Scan BLE échoué (code $errorCode)"))
            }
        }
        scanner.startScan(cb)
        awaitClose { scanner.stopScan(cb) }
    }

    suspend fun connect(address: String) = opLock.withLock {
        disconnectInternal()
        val device = adapter?.getRemoteDevice(address) ?: throw BleException("Bluetooth indisponible")
        _state.value = BleState.CONNECTING
        try {
            val connected = CompletableDeferred<Unit>().also { connectWaiter = it }
            gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            withTimeout(20_000) { connected.await() }

            val discovered = CompletableDeferred<Unit>().also { servicesWaiter = it }
            if (gatt?.discoverServices() != true) throw BleException("discoverServices refusé")
            withTimeout(15_000) { discovered.await() }

            val mtuDone = CompletableDeferred<Unit>().also { mtuWaiter = it }
            if (gatt?.requestMtu(512) == true) withTimeoutOrNull(5_000) { mtuDone.await() }

            enableNotifications()
            _state.value = BleState.READY
        } catch (e: Throwable) {
            disconnectInternal()
            throw if (e is BleException) e else BleException(e.message ?: "Connexion échouée")
        }
    }

    fun disconnect() = disconnectInternal()

    private fun disconnectInternal() {
        gatt?.let { runCatching { it.disconnect() }; runCatching { it.close() } }
        gatt = null
        reassemblers.clear()
        while (frames.tryReceive().isSuccess) { /* drop stale frames */ }
        _state.value = BleState.DISCONNECTED
    }

    private suspend fun enableNotifications() {
        val g = gatt ?: throw BleException("Non connecté")
        var activityChannelOk = false
        for (s in SUFFIXES) {
            val ch = g.getService(service(s))?.getCharacteristic(tx(s)) ?: continue
            val uuid = tx(s)
            reassemblers[uuid] = FrameReassembler { got, total ->
                if (s == ACTIVITY_SUFFIX && total > 1024) downloadProgress.value = got.toFloat() / total
            }
            g.setCharacteristicNotification(ch, true)
            val cccd = ch.getDescriptor(CCCD) ?: continue
            val done = CompletableDeferred<Unit>().also { descriptorWaiter = it }
            val ok = if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == 0
            } else {
                cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                g.writeDescriptor(cccd)
            }
            if (!ok) throw BleException("Activation des notifications refusée ($s)")
            withTimeout(5_000) { done.await() }
            if (s == ACTIVITY_SUFFIX) activityChannelOk = true
        }
        if (!activityChannelOk) throw BleException("Service d'activités iGPSPORT introuvable (…dcca7e)")
    }

    private suspend fun write(frame: ByteArray) {
        val g = gatt ?: throw BleException("Non connecté")
        val ch = g.getService(service(ACTIVITY_SUFFIX))?.getCharacteristic(rx(ACTIVITY_SUFFIX))
            ?: throw BleException("Caractéristique d'écriture introuvable")
        val chunk = (mtu - 3).coerceAtLeast(20)
        var off = 0
        while (off < frame.size) {
            val part = frame.copyOfRange(off, minOf(off + chunk, frame.size))
            val done = CompletableDeferred<Unit>().also { writeWaiter = it }
            val ok = if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(ch, part, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == 0
            } else {
                ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                ch.value = part
                g.writeCharacteristic(ch)
            }
            if (!ok) throw BleException("Écriture BLE refusée")
            withTimeout(5_000) { done.await() }
            off += chunk
        }
    }

    /** Sends [request] and waits for the first reply frame matching [operation]. */
    private suspend fun exchange(request: ByteArray, operation: Int, timeoutMs: Long): Frame {
        while (frames.tryReceive().isSuccess) { /* drop stale frames */ }
        write(request)
        return withTimeout(timeoutMs) {
            var match: Frame? = null
            while (match == null) {
                val f = frames.receive()
                if (f.type == Igp.TYPE_PB && f.service == Igp.SERVICE_CYCLING_DATA && f.operation == operation) match = f
            }
            match
        }
    }

    suspend fun listActivities(): List<ActivityEntry> = opLock.withLock {
        for (timeout in LIST_TIMEOUTS_MS) {
            try {
                val f = exchange(Igp.listRequest(), Igp.OP_LIST_SEND, timeout)
                return@withLock Proto.decodeList(f.payload)
            } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                delay(300)
            }
        }
        throw BleException("Le compteur ne répond pas à la demande de liste")
    }

    suspend fun downloadActivity(timestamp: Long): ByteArray = opLock.withLock {
        downloadProgress.value = 0f
        val f = try {
            exchange(Igp.fileRequest(timestamp), Igp.OP_FILE_SEND, DOWNLOAD_TIMEOUT_MS)
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            throw BleException("Téléchargement expiré")
        }
        downloadProgress.value = 1f
        val bytes = try {
            Proto.extractFile(f.payload)
        } catch (e: FrameException) {
            throw BleException("Réponse invalide : ${e.message}")
        }
        if (!Fit.isValid(bytes)) throw BleException("Fichier FIT corrompu (CRC invalide)")
        bytes
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connectWaiter?.complete(Unit)
            } else {
                val err = BleException("Connexion perdue (status $status)")
                connectWaiter?.completeExceptionally(err)
                servicesWaiter?.completeExceptionally(err)
                descriptorWaiter?.completeExceptionally(err)
                writeWaiter?.completeExceptionally(err)
                if (newState == BluetoothProfile.STATE_DISCONNECTED) _state.value = BleState.DISCONNECTED
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) servicesWaiter?.complete(Unit)
            else servicesWaiter?.completeExceptionally(BleException("Découverte des services échouée"))
        }

        override fun onMtuChanged(g: BluetoothGatt, newMtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) mtu = newMtu
            mtuWaiter?.complete(Unit)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) descriptorWaiter?.complete(Unit)
            else descriptorWaiter?.completeExceptionally(BleException("Écriture du descripteur échouée ($status)"))
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) writeWaiter?.complete(Unit)
            else writeWaiter?.completeExceptionally(BleException("Écriture échouée ($status)"))
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            handle(c.uuid, value)
        }

        @Deprecated("Used below API 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) handle(c.uuid, c.value ?: return)
        }

        private fun handle(uuid: UUID, value: ByteArray) {
            val r = reassemblers[uuid] ?: return
            r.feed(value.copyOf()).forEach { frames.trySend(it) }
        }
    }
}
