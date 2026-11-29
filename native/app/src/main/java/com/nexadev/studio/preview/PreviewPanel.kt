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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.easyide.app.ui.kit.Kit
import dev.easyide.app.ui.kit.KitButton
import dev.easyide.app.ui.kit.KitButtonStyle
import dev.easyide.app.ui.kit.KitField

internal fun previewUrlForPort(portText: String): String? {
    val port = portText.trim().toIntOrNull() ?: return null
    return if (port in 1024..65535) "http://localhost:$port" else null
}

internal fun desktopPreviewUserAgent(defaultUserAgent: String): String {
    val chromeVersion = Regex("Chrome/([0-9.]+)").find(defaultUserAgent)?.groupValues?.get(1)
        ?: return defaultUserAgent
    return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$chromeVersion Safari/537.36"
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PreviewPanel(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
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

    val defaultUserAgent = remember(webView) { webView.settings.userAgentString }

    DisposableEffect(lifecycleOwner, webView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    webView.onResume()
                    webView.resumeTimers()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    webView.onPause()
                    webView.pauseTimers()
                }
                Lifecycle.Event.ON_DESTROY -> webView.stopLoading()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(webView) {
        onDispose {
            webView.stopLoading()
            webView.loadUrl("about:blank")
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
        }
    }

    val shape = RoundedCornerShape(Kit.radius.l)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(8.dp)
                .clip(shape)
                .background(Kit.colors.background)
                .border(Kit.hairline, Kit.colors.panelBorder, shape)
                .padding(Kit.space.m),
            verticalArrangement = Arrangement.spacedBy(Kit.space.s),
        ) {
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                BasicText("Локальный предпросмотр", style = Kit.text.heading.copy(color = Kit.colors.plainText))
                KitButton("Закрыть", onDismiss, style = KitButtonStyle.Ghost)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Kit.space.s), modifier = Modifier.fillMaxWidth()) {
                KitField(
                    value = port,
                    onValueChange = { port = it.filter(Char::isDigit).take(5) },
                    label = "Порт dev-сервера",
                    keyboard = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                KitButton("Обновить", onClick = {
                    val target = previewUrlForPort(port)
                    if (target == null) {
                        pageError = "Укажи порт от 1024 до 65535"
                    } else {
                        pageError = ""
                        currentUrl = target
                        reloadVersion++
                    }
                })
            }
            BasicText(
                "Открывается только localhost. Сначала запусти dev-сервер через NexaDev Preview.",
                style = Kit.text.caption.copy(color = Kit.colors.textMuted),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(Kit.space.xs), modifier = Modifier.fillMaxWidth()) {
                KitButton("Мобильный вид", onClick = {
                    desktopViewport = false
                    reloadVersion++
                }, style = KitButtonStyle.Secondary, enabled = desktopViewport)
                KitButton("Компьютерный вид", onClick = {
                    desktopViewport = true
                    reloadVersion++
                }, style = KitButtonStyle.Secondary, enabled = !desktopViewport)
                Spacer(modifier = Modifier.weight(1f))
                KitButton("Очистить консоль", onClick = { consoleMessages = emptyList() },
                    style = KitButtonStyle.Ghost, enabled = consoleMessages.isNotEmpty())
            }
            if (pageError.isNotBlank()) {
                BasicText(pageError, style = Kit.text.caption.copy(color = Kit.colors.error))
            }
            consoleMessages.takeLast(4).forEach { message ->
                BasicText(message, style = Kit.text.caption.copy(color = Kit.colors.error), maxLines = 2)
            }
            AndroidView(
                factory = { webView },
                modifier = Modifier.weight(1f).fillMaxWidth(),
                update = { view ->
                    view.settings.userAgentString = if (desktopViewport) desktopPreviewUserAgent(defaultUserAgent) else defaultUserAgent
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
