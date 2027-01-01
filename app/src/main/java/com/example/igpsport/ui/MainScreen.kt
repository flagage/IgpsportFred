package com.example.igpsport.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.ui.Alignment
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.igpsport.SyncViewModel
import com.example.igpsport.ble.BleState
import java.text.DateFormat
import java.util.Date

private fun blePermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= 31) {
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

@Composable
fun MainScreen(vm: SyncViewModel) {
    val ui by vm.ui.collectAsState()
    val history by vm.history.collectAsState()
    val bleState by vm.bleState.collectAsState()

    var afterPermission by remember { mutableStateOf<(() -> Unit)?>(null) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        // The notification permission is optional: the foreground service runs without it.
        if (blePermissions().all { r[it] == true }) afterPermission?.invoke()
        afterPermission = null
    }
    fun withBlePermission(action: () -> Unit) {
        afterPermission = action
        val all = if (Build.VERSION.SDK_INT >= 33) blePermissions() + Manifest.permission.POST_NOTIFICATIONS else blePermissions()
        permissionLauncher.launch(all)
    }

    ui.uploading?.let { StravaUploadDialog(it, onSupplied = vm::onFilesSupplied, onDismiss = vm::closeUpload) }

    if (ui.confirmUpload) {
        AlertDialog(
            onDismissRequest = { vm.confirmUpload(false) },
            title = { Text("Import terminé ?") },
            text = { Text("Strava a-t-il bien enregistré ${ui.supplied.size} activité(s) ? Sinon, les fichiers restent en attente.") },
            confirmButton = { LinkButton({ vm.confirmUpload(true) }) { Text("Oui", fontWeight = FontWeight.Bold) } },
            dismissButton = { LinkButton({ vm.confirmUpload(false) }) { Text("Non") } },
        )
    }

    LazyColumn(
        Modifier.fillMaxSize().background(Page).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Text("BSC100 → Strava", style = MaterialTheme.typography.headlineSmall, color = Ink) }

        item {
            Card(Modifier.fillMaxWidth(), colors = cardColors()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle("Compteur")
                    Text(
                        "Bluetooth : " + when (bleState) {
                            BleState.DISCONNECTED -> "déconnecté"
                            BleState.CONNECTING -> "connexion…"
                            BleState.READY -> "connecté"
                        } + (ui.selectedAddress?.let { "  ·  $it" } ?: ""),
                    )
                    if (ui.selectedAddress != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SecondaryButton({ withBlePermission(vm::connect) }, enabled = !ui.syncing && bleState != BleState.CONNECTING) { Text("Connecter") }
                            if (bleState == BleState.READY) DangerTextButton(vm::disconnectDevice) { Text("Déconnecter") }
                        }
                    }
                    OutlineAction({ withBlePermission(vm::toggleScan) }, enabled = !ui.syncing, modifier = Modifier.fillMaxWidth()) {
                        Text(if (ui.scanning) "Arrêter le scan" else "Rechercher un compteur")
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(ui.showAllDevices, vm::setShowAll, colors = CheckboxDefaults.colors(checkedColor = Blue, uncheckedColor = InkSoft))
                        Text("Afficher tous les appareils Bluetooth")
                    }
                    if (ui.scanning && ui.devices.isEmpty()) Text("Recherche… (compteur allumé, non connecté à l'app iGPSPORT)")
                    ui.devices.forEach { d ->
                        LinkButton({ vm.selectDevice(d) }, Modifier.fillMaxWidth()) { Text("${d.name}  (${d.address})  ${d.rssi} dBm") }
                    }
                }
            }
        }

        item {
            Card(Modifier.fillMaxWidth(), colors = cardColors()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton({ withBlePermission(vm::sync) }, enabled = !ui.syncing, modifier = Modifier.fillMaxWidth()) {
                        Text("Synchroniser")
                    }
                    Text(ui.status, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = Ink)
                    if (ui.syncing) {
                        val p = ui.progress
                        if (p == null) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Orange, trackColor = Color(0xFF4A4F58))
                        else LinearProgressIndicator({ p }, Modifier.fillMaxWidth(), color = Orange, trackColor = Color(0xFF4A4F58))
                    }
                    if (ui.pendingCount > 0) {
                        Text("${ui.pendingCount} fichier(s) à envoyer")
                        PrimaryButton(vm::openUpload, enabled = !ui.syncing, modifier = Modifier.fillMaxWidth()) {
                            Text("Envoyer vers Strava")
                        }
                    }
                }
            }
        }

        item { SectionTitle("Historique") }
        if (history.isEmpty()) item { Text("Aucun fichier transféré") }
        items(history) { h ->
            Text(color = Ink, text = "${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(h.atMillis))}  ${h.name}  —  ${h.status}")
        }

        item { SectionTitle("Journal") }
        items(ui.logs.asReversed()) { Text(it, style = MaterialTheme.typography.bodySmall, color = InkSoft) }
    }
}
