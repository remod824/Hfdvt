package com.nexadev.studio.preview

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

internal fun previewUrlForPort(portText: String): String? {
    val port = portText.trim().toIntOrNull() ?: return null
    return if (port in 1024..65535) "http://localhost:$port" else null
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PreviewPanel(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var port by remember { mutableStateOf("5173") }
    var pageError by remember { mutableStateOf("") }
    var currentUrl by remember { mutableStateOf(previewUrlForPort("5173")!!) }
    var reloadVersion by remember { mutableStateOf(0) }
    var desktopViewport by remember { mutableStateOf(false) }
    var consoleMessages by remember { mutableStateOf(emptyList<String>()) }
    val reportError by rememberUpdatedState<(String) -> Unit>({ pageError = it })
    val reportConsole by rememberUpdatedState<(String) -> Unit>({ message ->
        consoleMessages = (consoleMessages + message).takeLast(50)
    })

    val webView = remember(context) {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.setSupportMultipleWindows(false)
            settings.safeBrowsingEnabled = true
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                    if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR ||
                        message.messageLevel() == ConsoleMessage.MessageLevel.WARNING) {
                        reportConsole("${message.messageLevel()}: ${message.message().take(300)}")
                    }
                    return true
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val uri = request?.url ?: return true
                    return uri.scheme != "http" || uri.host != "localhost" || uri.port !in 1024..65535
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    reportError("")
                }

                override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                    if (request?.isForMainFrame == true) {
                        reportError(error?.description?.toString() ?: "Не удалось открыть локальный сервер")
                    }
                }
            }
        }
    }

    DisposableEffect(webView) {
        onDispose {
            webView.stopLoading()
            webView.loadUrl("about:blank")
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize().padding(8.dp),
            shape = MaterialTheme.shapes.extraLarge,
            tonalElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text("Локальный предпросмотр", style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onDismiss) { Text("Закрыть") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = port,
                        onValueChange = { port = it.filter(Char::isDigit).take(5) },
                        label = { Text("Порт dev-сервера") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(onClick = {
                        val target = previewUrlForPort(port)
                        if (target == null) {
                            pageError = "Укажи порт от 1024 до 65535"
                        } else {
                            pageError = ""
                            currentUrl = target
                            reloadVersion++
                        }
                    }) { Text("Обновить") }
                }
                Text(
                    "Открывается только localhost. Сначала запусти dev-сервер через NexaDev Preview.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = {
                        desktopViewport = false
                        reloadVersion++
                    }, enabled = desktopViewport) { Text("Мобильный вид") }
                    OutlinedButton(onClick = {
                        desktopViewport = true
                        reloadVersion++
                    }, enabled = !desktopViewport) { Text("Компьютерный вид") }
                    Spacer(modifier = Modifier.weight(1f))
                    TextButton(onClick = { consoleMessages = emptyList() }, enabled = consoleMessages.isNotEmpty()) {
                        Text("Очистить консоль")
                    }
                }
                if (pageError.isNotBlank()) {
                    Text(pageError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                consoleMessages.takeLast(4).forEach { message ->
                    Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                }
                AndroidView(
                    factory = { webView },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    update = { view ->
                        view.settings.useWideViewPort = desktopViewport
                        view.settings.loadWithOverviewMode = desktopViewport
                        view.settings.textZoom = if (desktopViewport) 85 else 100
                        val key = "$currentUrl#$reloadVersion"
                        if (view.tag != key) {
                            view.tag = key
                            view.loadUrl(currentUrl)
                        }
                    },
                )
            }
        }
    }
}
