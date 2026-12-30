package com.nihil.music.feature.downloader

import android.annotation.SuppressLint
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nihil.music.core.theme.ArcaneAmethyst
import com.nihil.music.core.theme.ArcaneSurface
import com.nihil.music.core.theme.AstralCyan
import com.nihil.music.core.theme.CelestialGold
import com.nihil.music.core.theme.EmeraldRune
import com.nihil.music.core.theme.MidnightIndigo
import com.nihil.music.core.theme.MistLavender
import com.nihil.music.core.theme.StarlightWhite
import com.nihil.music.shared.SongKey

private val VK_COOKIE_DOMAINS = listOf(
    "https://vk.com",
    "https://m.vk.com",
    "https://vk.ru",
    "https://m.vk.ru",
    "https://id.vk.com",
    "https://id.vk.ru",
)

private fun collectAllVkCookies(): String {
    val cm = CookieManager.getInstance()
    val map = linkedMapOf<String, String>()
    VK_COOKIE_DOMAINS.forEach { domain ->
        cm.getCookie(domain)
            ?.split(";")
            ?.map { it.trim() }
            ?.filter { it.contains("=") }
            ?.forEach { pair ->
                val idx = pair.indexOf('=')
                val name = pair.substring(0, idx).trim()
                val value = pair.substring(idx + 1).trim()
                if (name.isNotEmpty() && value.isNotEmpty()) {
                    map[name] = value
                }
            }
    }
    return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun VkLoginDialog(
    onDismiss: () -> Unit,
    onCookiesCaptured: (cookieHeader: String) -> Unit,
) {
    var sessionDetected by remember { mutableStateOf(SongKey.hasVkAuthCookie(collectAllVkCookies())) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var activeMode by remember { mutableStateOf("mobile") } // "mobile" | "id"
    var showManualDialog by remember { mutableStateOf(false) }
    var statusText by remember {
        mutableStateOf(
            if (sessionDetected) "Активная сессия найдена — нажми «Сохранить вход»"
            else "Войди в аккаунт VK, затем нажми «Сохранить»",
        )
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                webViewRef?.stopLoading()
                webViewRef?.webViewClient = WebViewClient()
                webViewRef?.destroy()
            }
            webViewRef = null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
            shape = RoundedCornerShape(0.dp),
            color = MidnightIndigo,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = {
                        if (webViewRef?.canGoBack() == true) webViewRef?.goBack()
                    }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Назад", tint = MistLavender)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Вход в VK",
                            style = MaterialTheme.typography.titleLarge,
                            color = StarlightWhite,
                        )
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (sessionDetected) EmeraldRune else MistLavender,
                            maxLines = 2,
                        )
                    }
                    IconButton(onClick = { showManualDialog = true }) {
                        Icon(Icons.Rounded.Key, contentDescription = "Вставить cookies вручную", tint = CelestialGold)
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "Закрыть", tint = StarlightWhite)
                    }
                }

                // Mode switcher + action buttons
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterChip(
                        selected = activeMode == "mobile",
                        onClick = {
                            activeMode = "mobile"
                            webViewRef?.loadUrl("https://m.vk.com/login")
                        },
                        label = { Text("VK Вход") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ArcaneAmethyst,
                            selectedLabelColor = StarlightWhite,
                            containerColor = ArcaneSurface,
                        ),
                    )
                    FilterChip(
                        selected = activeMode == "id",
                        onClick = {
                            activeMode = "id"
                            webViewRef?.loadUrl("https://id.vk.com/")
                        },
                        label = { Text("VK ID") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ArcaneAmethyst,
                            selectedLabelColor = StarlightWhite,
                            containerColor = ArcaneSurface,
                        ),
                    )
                    Spacer(Modifier.weight(1f))
                    OutlinedButton(
                        onClick = {
                            val cm = CookieManager.getInstance()
                            cm.removeAllCookies {
                                cm.flush()
                                WebStorage.getInstance().deleteAllData()
                                sessionDetected = false
                                statusText = "Cookies очищены — войди заново"
                                webViewRef?.post {
                                    webViewRef?.clearCache(true)
                                    webViewRef?.loadUrl(
                                        if (activeMode == "id") "https://id.vk.com/" else "https://m.vk.com/login",
                                    )
                                }
                            }
                        },
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, tint = CelestialGold, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Сменить", color = AstralCyan)
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Button(
                        onClick = {
                            CookieManager.getInstance().flush()
                            val cookies = collectAllVkCookies()
                            if (cookies.isNotBlank()) {
                                onCookiesCaptured(cookies)
                            } else {
                                statusText = "Сначала войди в аккаунт VK ниже"
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (sessionDetected) EmeraldRune else ArcaneAmethyst,
                        ),
                    ) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (sessionDetected) "Сохранить вход" else "Сохранить сессию")
                    }
                }

                if (loadProgress in 1..99) {
                    LinearProgressIndicator(
                        progress = { loadProgress / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp),
                        color = AstralCyan,
                        trackColor = Color.Transparent,
                    )
                }

                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            webViewRef = this
                            // White background avoids broken black-on-black VK ID pages
                            setBackgroundColor(android.graphics.Color.WHITE)
                            isFocusable = true
                            isFocusableInTouchMode = true
                            requestFocus(View.FOCUS_DOWN)

                            val cm = CookieManager.getInstance()
                            cm.setAcceptCookie(true)
                            cm.setAcceptThirdPartyCookies(this, true)

                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                databaseEnabled = true
                                useWideViewPort = true
                                loadWithOverviewMode = true
                                setSupportZoom(true)
                                builtInZoomControls = true
                                displayZoomControls = false
                                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                userAgentString =
                                    "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"
                            }

                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    loadProgress = newProgress
                                }
                            }

                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): Boolean {
                                    val scheme = request?.url?.scheme?.lowercase().orEmpty()
                                    // Keep all HTTP/HTTPS flows inside WebView, ignore vk:// deep-links
                                    return scheme != "http" && scheme != "https"
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    cm.flush()
                                    val all = collectAllVkCookies()
                                    if (SongKey.hasVkAuthCookie(all)) {
                                        sessionDetected = true
                                        statusText = "Вход выполнен — нажми «Сохранить вход»"
                                    }
                                }
                            }

                            loadUrl("https://m.vk.com/login")
                        }
                    },
                )
            }
        }
    }

    if (showManualDialog) {
        var rawCookies by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showManualDialog = false },
            containerColor = MidnightIndigo,
            title = { Text("Cookies вручную", style = MaterialTheme.typography.titleLarge) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Если WebView VK ID не пускает, можно вставить строку Cookie из браузера (где есть remixsid=...).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MistLavender,
                    )
                    OutlinedTextField(
                        value = rawCookies,
                        onValueChange = { rawCookies = it },
                        label = { Text("Заголовок Cookie") },
                        minLines = 3,
                        maxLines = 6,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val cleaned = SongKey.sanitizeCookieHeader(rawCookies)
                        if (cleaned.isNotBlank()) {
                            showManualDialog = false
                            onCookiesCaptured(cleaned)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst),
                ) { Text("Сохранить") }
            },
            dismissButton = {
                TextButton(onClick = { showManualDialog = false }) { Text("Отмена") }
            },
        )
    }
}
