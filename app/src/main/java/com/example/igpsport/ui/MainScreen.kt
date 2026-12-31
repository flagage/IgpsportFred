package com.example.igpsport.ui

import android.Manifest
import android.annotation.SuppressLint
import android.os.Build
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.ui.Alignment
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
    val config by vm.config.collectAsState()
    val history by vm.history.collectAsState()
    val bleState by vm.bleState.collectAsState()

    var clientId by remember(config.clientId) { mutableStateOf(config.clientId) }
    var secret by remember(config.clientSecret) { mutableStateOf(config.clientSecret) }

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

    ui.authUrl?.let { url -> StravaAuthDialog(url, onNavigate = vm::onAuthNavigation, onDismiss = vm::cancelAuth) }

    LazyColumn(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Text("BSC100 → Strava", style = MaterialTheme.typography.headlineSmall) }

        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Strava", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(clientId, { clientId = it }, label = { Text("Client ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(secret, { secret = it }, label = { Text("Client Secret") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Text(if (config.tokens != null) "Connecté" else "Non connecté")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton({ vm.saveCredentials(clientId, secret) }) { Text("Enregistrer") }
                        Button({ vm.saveCredentials(clientId, secret); vm.startStravaAuth() }) { Text("Autoriser") }
                        if (config.tokens != null) TextButton(vm::disconnectStrava) { Text("Déconnecter") }
                    }
                }
            }
        }

        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Compteur", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Bluetooth : " + when (bleState) {
                            BleState.DISCONNECTED -> "déconnecté"
                            BleState.CONNECTING -> "connexion…"
                            BleState.READY -> "connecté"
                        } + (ui.selectedAddress?.let { "  ·  $it" } ?: ""),
                    )
                    if (ui.selectedAddress != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button({ withBlePermission(vm::connect) }, enabled = !ui.syncing && bleState != BleState.CONNECTING) { Text("Connecter") }
                            if (bleState == BleState.READY) TextButton(vm::disconnectDevice) { Text("Déconnecter") }
                        }
                    }
                    OutlinedButton({ withBlePermission(vm::toggleScan) }, enabled = !ui.syncing) {
                        Text(if (ui.scanning) "Arrêter le scan" else "Rechercher un compteur")
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(ui.showAllDevices, vm::setShowAll)
                        Text("Afficher tous les appareils Bluetooth")
                    }
                    if (ui.scanning && ui.devices.isEmpty()) Text("Recherche… (compteur allumé, non connecté à l'app iGPSPORT)")
                    ui.devices.forEach { d ->
                        TextButton({ vm.selectDevice(d) }, Modifier.fillMaxWidth()) { Text("${d.name}  (${d.address})  ${d.rssi} dBm") }
                    }
                }
            }
        }

        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ withBlePermission(vm::sync) }, enabled = !ui.syncing, modifier = Modifier.fillMaxWidth()) {
                        Text("Synchroniser")
                    }
                    Text(ui.status)
                    if (ui.syncing) {
                        val p = ui.progress
                        if (p == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                        else LinearProgressIndicator({ p }, Modifier.fillMaxWidth())
                    }
                    if (ui.pendingCount > 0) Text("${ui.pendingCount} fichier(s) en attente d'envoi (hors ligne)")
                }
            }
        }

        item { Text("Historique", style = MaterialTheme.typography.titleMedium) }
        if (history.isEmpty()) item { Text("Aucun fichier transféré") }
        items(history) { h ->
            Text("${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(h.atMillis))}  ${h.name}  —  ${h.status}")
        }

        item { Text("Journal", style = MaterialTheme.typography.titleMedium) }
        items(ui.logs.asReversed()) { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun StravaAuthDialog(url: String, onNavigate: (String) -> Boolean, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize()) {
            TextButton(onDismiss) { Text("Fermer") }
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                                onNavigate(request.url.toString())
                        }
                        loadUrl(url)
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
