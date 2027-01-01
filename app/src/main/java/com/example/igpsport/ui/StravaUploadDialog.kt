package com.example.igpsport.ui

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import java.io.File

private const val UPLOAD_URL = "https://www.strava.com/upload/select"

/** The upload page accepts at most this many files at once. */
private const val MAX_FILES = 25

private fun isStravaUploadPage(url: String?): Boolean {
    val uri = Uri.parse(url ?: return false)
    return uri.scheme == "https" && uri.host == "www.strava.com" && uri.path.orEmpty().startsWith("/upload")
}

/**
 * Strava's web import page. When it asks for a file, the queued FIT files are supplied directly;
 * the user signs in and presses the buttons.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun StravaUploadDialog(files: List<File>, onSupplied: (List<File>) -> Unit, onDismiss: () -> Unit) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    fun back() {
        val w = webView
        if (w != null && w.canGoBack()) w.goBack() else onDismiss()
    }

    Dialog(onDismissRequest = ::back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    LinkButton(onDismiss) { Text("Fermer") }
                    LinkButton({ webView?.loadUrl(UPLOAD_URL) }) { Text("Page d'import") }
                }
                Text(
                    "Connectez-vous par e-mail, touchez « Choisir un fichier », puis enregistrez l'activité.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink,
                )
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            CookieManager.getInstance().setAcceptCookie(true)
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            // Desktop version, in case the mobile page hides the import.
                            settings.userAgentString = "Mozilla/5.0 (X11; Linux x86_64) " +
                                "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"
                            webViewClient = WebViewClient()
                            webChromeClient = object : WebChromeClient() {
                                override fun onShowFileChooser(
                                    view: WebView,
                                    callback: ValueCallback<Array<Uri>>,
                                    params: FileChooserParams,
                                ): Boolean {
                                    // Never hand activity files to any other page.
                                    if (!isStravaUploadPage(view.url)) return false
                                    val multiple = params.mode == FileChooserParams.MODE_OPEN_MULTIPLE
                                    val chosen = files.take(if (multiple) MAX_FILES else 1)
                                    val uris = chosen.map {
                                        FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", it)
                                    }
                                    callback.onReceiveValue(uris.toTypedArray())
                                    onSupplied(chosen)
                                    return true
                                }
                            }
                            loadUrl(UPLOAD_URL)
                            webView = this
                        }
                    },
                    onRelease = {
                        CookieManager.getInstance().flush()
                        it.destroy()
                        webView = null
                    },
                    modifier = Modifier.fillMaxSize().weight(1f),
                )
            }
        }
    }
}
