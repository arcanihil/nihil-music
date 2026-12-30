package com.nihil.music.feature.downloader

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nihil.music.core.settings.AppSettings
import com.nihil.music.core.settings.UserPreferences
import com.nihil.music.core.theme.AstralCyan
import com.nihil.music.core.theme.CelestialGold
import com.nihil.music.core.theme.MidnightIndigo
import com.nihil.music.core.theme.MistLavender
import com.nihil.music.core.theme.NihilMusicTheme
import com.nihil.music.core.theme.StarlightWhite
import com.nihil.music.core.theme.VoidObsidian
import com.nihil.music.shared.VkAudioCodec
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import javax.inject.Inject

/**
 * Visible mini-browser for VK Music that lets the user open any single VK track URL
 * (or "Моя музыка"), tap Play once, and automatically captures the real `.m3u8`/`.mp3`
 * audio stream URL plus track metadata to download directly in Nihil Music.
 */
@AndroidEntryPoint
class VkTrackCaptureActivity : ComponentActivity() {

    @Inject
    lateinit var appSettings: AppSettings

    @Inject
    lateinit var json: Json

    private var webViewRef: WebView? = null
    @Volatile
    private var finished = false
    @Volatile
    private var pendingFinish = false
    @Volatile
    private var capTitle: String = ""
    @Volatile
    private var capArtist: String = ""
    @Volatile
    private var capCover: String = ""
    @Volatile
    private var fallbackTitleFromBrokenPage: String = ""

    private fun isGenericVkTitle(raw: String): Boolean {
        val l = raw.trim().lowercase()
        return l.isBlank() || l in setOf(
            "vk", "вконтакте", "аудиозаписи", "музыка", "поиск", "моя музыка",
            "vk музыка", "vk.com", "vk.ru", "replace me", "vk.com | vk",
        ) || l.startsWith("поиск ") || l.contains("вконтакте")
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val rawUrl = intent.getStringExtra(EXTRA_TRACK_URL).orEmpty().ifBlank { "https://m.vk.ru/audio" }
        val jobId = intent.getLongExtra(EXTRA_JOB_ID, -1L)
        val initialMobileUrl = VkAudioCodec.toMobileVkUrl(rawUrl)
        val initialDesktopUrl = rawUrl.replace("://m.vk.", "://vk.")
        val fallbackOwnerId = Regex("""audio(-?\d+)_""").find(rawUrl)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L

        setContent {
            val prefs by appSettings.preferences.collectAsStateWithLifecycle(initialValue = UserPreferences())
            var cookieHeader by remember { mutableStateOf<String?>(null) }
            var cookiesLoaded by remember { mutableStateOf(false) }
            var isLoading by remember { mutableStateOf(true) }
            var useDesktop by remember { mutableStateOf(false) }
            var statusHint by remember { mutableStateOf("Нажмите Play на треке — поток перехватится автоматически") }
            var viewerUserId by remember { mutableStateOf(0L) }

            var capturedTitle by remember { mutableStateOf("") }
            var capturedArtist by remember { mutableStateOf("") }
            var capturedCover by remember { mutableStateOf("") }
            var brokenRedirectDone by remember { mutableStateOf(false) }
            var confirmStreamUrl by remember { mutableStateOf<String?>(null) }
            var confirmTitle by remember { mutableStateOf("") }
            var confirmArtist by remember { mutableStateOf("") }

            LaunchedEffect(Unit) {
                cookieHeader = withContext(Dispatchers.IO) { appSettings.getVkCookies() }.orEmpty()
                cookiesLoaded = true
            }

            fun commitFinish(streamUrl: String?, reloadUrl: String?, overrideTitle: String? = null, overrideArtist: String? = null) {
                if (finished) return
                finished = true
                // Extract ?q=... from current URL as last-resort title so search captures never become "VK Трек"!
                val urlQueryTitle = runCatching {
                    webViewRef?.url?.let { android.net.Uri.parse(it).getQueryParameter("q") }
                }.getOrNull()?.trim().orEmpty()
                val finalTitle = overrideTitle?.trim()?.takeIf { it.isNotBlank() }
                    ?: capTitle.takeIf { !isGenericVkTitle(it) }
                    ?: fallbackTitleFromBrokenPage.takeIf { !isGenericVkTitle(it) }
                    ?: urlQueryTitle.takeIf { !isGenericVkTitle(it) }.orEmpty()
                val finalArtist = overrideArtist?.trim()?.takeIf { it.isNotBlank() }
                    ?: capArtist.takeIf { !isGenericVkTitle(it) }.orEmpty()
                val finalCover = capCover.takeIf { it.startsWith("http") }.orEmpty()
                val data = Intent().apply {
                    putExtra(EXTRA_JOB_ID, jobId)
                    putExtra(EXTRA_SOURCE_URL, reloadUrl ?: rawUrl)
                    if (!streamUrl.isNullOrBlank()) putExtra(EXTRA_STREAM_URL, streamUrl)
                    if (!reloadUrl.isNullOrBlank()) putExtra(EXTRA_RELOAD_TRACK_URL, reloadUrl)
                    putExtra(EXTRA_TITLE, finalTitle)
                    putExtra(EXTRA_ARTIST, finalArtist)
                    putExtra(EXTRA_COVER_URL, finalCover)
                }
                setResult(Activity.RESULT_OK, data)
                finish()
            }

            fun finishWithStream(streamUrl: String) {
                if (finished || pendingFinish) return
                pendingFinish = true
                statusHint = "Поток перехвачен — получаю название..."
                // Give a brief snapshot pass to capture real title/artist/cover from the DOM/player
                // before closing (otherwise fast .m3u8 interception closes before metadata arrives!).
                val wv = webViewRef
                if (wv == null) {
                    commitFinish(streamUrl = streamUrl, reloadUrl = null)
                    return
                }
                    fun maybeConfirmOrFinish() {
                        val urlQueryTitle = runCatching {
                            webViewRef?.url?.let { android.net.Uri.parse(it).getQueryParameter("q") }
                        }.getOrNull()?.trim().orEmpty()
                        val bestTitle = capTitle.takeIf { !isGenericVkTitle(it) }
                            ?: fallbackTitleFromBrokenPage.takeIf { !isGenericVkTitle(it) }
                            ?: urlQueryTitle.takeIf { !isGenericVkTitle(it) }.orEmpty()
                        val bestArtist = capArtist.takeIf { !isGenericVkTitle(it) }.orEmpty()
                        val hasAll = bestTitle.isNotBlank() && bestArtist.isNotBlank() && capCover.startsWith("http")
                        if (hasAll) {
                            commitFinish(streamUrl = streamUrl, reloadUrl = null)
                        } else {
                            // Pause once for user confirmation/edit so track title & search-based cover lookup are 100% accurate!
                            runCatching { wv.stopLoading() }
                            confirmTitle = bestTitle
                            confirmArtist = bestArtist
                            confirmStreamUrl = streamUrl
                        }
                    }

                    val timeoutRunnable = Runnable { maybeConfirmOrFinish() }
                    wv.postDelayed(timeoutRunnable, 650L)
                    wv.evaluateJavascript(
                        """
                        (function(){
                          function pick(sels){
                            for (var i = 0; i < sels.length; i++) {
                              var el = document.querySelector(sels[i]);
                              if (el && el.textContent && el.textContent.trim()) return el.textContent.trim();
                            }
                            return '';
                          }
                          var t = pick(['.audio_page_player_title_song', '.AudioPlayerMini__title', '[data-testid="audio-player-title"]', '.ai_title', '.audio_row.in_progress .ai_title', '.audio_row.current .ai_title']);
                          var a = pick(['.audio_page_player_title_performer', '.AudioPlayerMini__subtitle', '[data-testid="audio-player-subtitle"]', '.ai_artist', '.audio_row.in_progress .ai_artist', '.audio_row.current .ai_artist']);
                          var imgEl = document.querySelector('.audio_page_player_cover img, .AudioPlayerMini img, .audio_row.current img, .ai_cover img');
                          var c = (imgEl && imgEl.src && imgEl.src.indexOf('http') === 0) ? imgEl.src : '';
                          if (!c) {
                            var bg = document.querySelector('.audio_page_player_cover, .ai_play_cover, .audio_row.current .ai_cover');
                            if (bg) {
                              var bgs = (bg.style && bg.style.backgroundImage) || getComputedStyle(bg).backgroundImage || '';
                              var m = bgs.match(/url\(["']?(https?[^"')]+)["']?\)/);
                              if (m && m[1]) c = m[1];
                            }
                          }
                          return JSON.stringify({t: t, a: a, c: c});
                        })();
                        """.trimIndent(),
                    ) { rawJson ->
                        wv.removeCallbacks(timeoutRunnable)
                        runCatching {
                            val cleaned = rawJson.trim()
                            val unquoted = if (cleaned.startsWith("\"") && cleaned.endsWith("\"")) {
                                (json.parseToJsonElement(cleaned) as? kotlinx.serialization.json.JsonPrimitive)?.content ?: cleaned
                            } else cleaned
                            val obj = json.parseToJsonElement(unquoted) as? kotlinx.serialization.json.JsonObject
                            val dt = (obj?.get("t") as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty().trim()
                            val da = (obj?.get("a") as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty().trim()
                            val dc = (obj?.get("c") as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty().trim()
                            if (!isGenericVkTitle(dt) && capTitle.isBlank()) capTitle = dt
                            if (!isGenericVkTitle(da) && capArtist.isBlank()) capArtist = da
                            if (dc.startsWith("http") && capCover.isBlank()) capCover = dc
                        }
                        maybeConfirmOrFinish()
                    }
            }

            fun finishWithReloadUrl(trackUrlWithHashes: String) {
                if (finished || pendingFinish) return
                pendingFinish = true
                statusHint = "Ключи трека получены — запускаю загрузку..."
                commitFinish(streamUrl = null, reloadUrl = trackUrlWithHashes)
            }

            fun handleCandidate(reqUrl: String, forceDecode: Boolean = false) {
                if (finished || reqUrl.isBlank()) return
                val lower = reqUrl.lowercase()
                if (lower.contains("audio_api_unavailable.mp3?extra=")) {
                    if (forceDecode) {
                        val decoded = VkAudioCodec.decodeVkAudioUrl(reqUrl, viewerUserId)
                            ?: if (fallbackOwnerId != 0L && fallbackOwnerId != viewerUserId) {
                                VkAudioCodec.decodeVkAudioUrl(reqUrl, fallbackOwnerId)
                            } else null
                        if (!decoded.isNullOrBlank() && isRealVkMusicStreamUrl(decoded)) {
                            runOnUiThread { finishWithStream(decoded) }
                        }
                    }
                    return
                }
                if (isRealVkMusicStreamUrl(reqUrl)) {
                    runOnUiThread { finishWithStream(reqUrl) }
                }
            }

            fun handleDataAudio(rawJson: String) {
                if (finished || !rawJson.startsWith("[")) return
                val arr = runCatching { json.parseToJsonElement(rawJson) as? JsonArray }.getOrNull() ?: return
                val meta = VkAudioCodec.parseAudioTuple(arr) { it } ?: return
                if (!isGenericVkTitle(meta.title)) {
                    capTitle = meta.title
                    capturedTitle = meta.title
                }
                if (!isGenericVkTitle(meta.artist)) {
                    capArtist = meta.artist
                    capturedArtist = meta.artist
                }
                meta.coverUrl?.takeIf { it.startsWith("http") }?.let {
                    capCover = it
                    capturedCover = it
                }
                val rawStream = meta.streamUrl
                if (!rawStream.isNullOrBlank()) {
                    if (rawStream.contains("audio_api_unavailable.mp3?extra=")) {
                        handleCandidate(rawStream, forceDecode = true)
                        return
                    } else if (rawStream.startsWith("http") && isRealVkMusicStreamUrl(rawStream)) {
                        runOnUiThread { finishWithStream(rawStream) }
                        return
                    }
                }
                // Even when streamUrl is empty inside search/my-music rows, data-audio holds BOTH
                // actionHash + urlHash (`reloadId` with 4 `_`-separated parts) which downloads reliably!
                if (meta.reloadId.split("_").size >= 4) {
                    runOnUiThread { finishWithReloadUrl(meta.trackUrl) }
                }
            }

            fun handleReloadJson(rawText: String) {
                if (finished || rawText.isBlank()) return
                val cleaned = rawText.removePrefix("<!--").trim()
                val root = runCatching { json.parseToJsonElement(cleaned) }.getOrNull()
                val tuple = root?.let(VkAudioCodec::findAudioTupleRecursive)
                if (tuple != null) {
                    val meta = VkAudioCodec.parseAudioTuple(tuple) { it }
                    if (meta != null) {
                        if (!isGenericVkTitle(meta.title)) {
                            capTitle = meta.title
                            capturedTitle = meta.title
                        }
                        if (!isGenericVkTitle(meta.artist)) {
                            capArtist = meta.artist
                            capturedArtist = meta.artist
                        }
                        meta.coverUrl?.takeIf { it.startsWith("http") }?.let {
                            capCover = it
                            capturedCover = it
                        }
                        val s = meta.streamUrl
                        if (!s.isNullOrBlank()) {
                            if (s.contains("audio_api_unavailable.mp3?extra=")) {
                                handleCandidate(s, forceDecode = true)
                                return
                            } else if (isRealVkMusicStreamUrl(s)) {
                                runOnUiThread { finishWithStream(s) }
                                return
                            }
                        }
                        if (meta.reloadId.split("_").size >= 4) {
                            runOnUiThread { finishWithReloadUrl(meta.trackUrl) }
                            return
                        }
                    }
                }
                val unavail = VkAudioCodec.extractUnavailableUrl(cleaned)
                if (!unavail.isNullOrBlank()) {
                    handleCandidate(unavail, forceDecode = true)
                    return
                }
                val direct = VkAudioCodec.extractStreamUrl(cleaned)
                if (!direct.isNullOrBlank() && isRealVkMusicStreamUrl(direct)) {
                    runOnUiThread { finishWithStream(direct) }
                }
            }

            NihilMusicTheme(appTheme = prefs.appTheme) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(VoidObsidian)
                        .statusBarsPadding()
                        .navigationBarsPadding(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MidnightIndigo)
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = {
                            val wv = webViewRef
                            if (wv != null && wv.canGoBack()) wv.goBack() else finish()
                        }) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Назад", tint = StarlightWhite)
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Перехват трека VK",
                                style = MaterialTheme.typography.titleMedium,
                                color = StarlightWhite,
                                maxLines = 1,
                            )
                            Text(
                                text = statusHint,
                                style = MaterialTheme.typography.labelSmall,
                                color = AstralCyan,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = {
                            val q = capturedTitle.ifBlank { "" }
                            val target = if (q.isNotBlank()) {
                                "https://m.vk.ru/audio?q=" + android.net.Uri.encode(q)
                            } else {
                                "https://m.vk.ru/audio?q="
                            }
                            useDesktop = false
                            webViewRef?.settings?.userAgentString = MOBILE_CHROME_UA
                            webViewRef?.loadUrl(target)
                        }) {
                            Icon(Icons.Rounded.Search, "Поиск в VK", tint = AstralCyan)
                        }
                        IconButton(onClick = {
                            useDesktop = false
                            webViewRef?.settings?.userAgentString = MOBILE_CHROME_UA
                            webViewRef?.loadUrl("https://m.vk.ru/audio")
                        }) {
                            Icon(Icons.Rounded.LibraryMusic, "Моя музыка", tint = CelestialGold)
                        }
                        TextButton(onClick = {
                            useDesktop = !useDesktop
                            val wv = webViewRef ?: return@TextButton
                            wv.settings.userAgentString = if (useDesktop) DESKTOP_CHROME_UA else MOBILE_CHROME_UA
                            wv.loadUrl(if (useDesktop) initialDesktopUrl else initialMobileUrl)
                        }) {
                            Text(
                                text = if (useDesktop) "m.vk" else "vk.ru",
                                color = MistLavender,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                        IconButton(onClick = { finish() }) {
                            Icon(Icons.Rounded.Close, "Закрыть", tint = MistLavender)
                        }
                    }

                    if (isLoading) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(2.dp),
                            color = AstralCyan,
                            trackColor = VoidObsidian,
                        )
                    }

                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        if (!cookiesLoaded) {
                            CircularProgressIndicator(
                                modifier = Modifier.align(Alignment.Center).size(32.dp),
                                color = AstralCyan,
                            )
                        } else {
                            AndroidView(
                                modifier = Modifier.fillMaxSize(),
                                factory = { ctx ->
                                    WebView(ctx).also { wv ->
                                        webViewRef = wv
                                        val cm = CookieManager.getInstance()
                                        cm.setAcceptCookie(true)
                                        cm.setAcceptThirdPartyCookies(wv, true)
                                        cookieHeader.orEmpty()
                                            .split(";")
                                            .map { it.trim() }
                                            .filter { it.contains("=") }
                                            .forEach { pair ->
                                                cm.setCookie("https://vk.ru", pair)
                                                cm.setCookie("https://m.vk.ru", pair)
                                                cm.setCookie("https://vk.com", pair)
                                                cm.setCookie("https://m.vk.com", pair)
                                                cm.setCookie("https://id.vk.ru", pair)
                                                cm.setCookie("https://id.vk.com", pair)
                                            }
                                        cm.flush()

                                        wv.settings.apply {
                                            javaScriptEnabled = true
                                            domStorageEnabled = true
                                            mediaPlaybackRequiresUserGesture = false
                                            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                            userAgentString = MOBILE_CHROME_UA
                                        }

                                        wv.addJavascriptInterface(
                                            object {
                                                @JavascriptInterface
                                                fun onStream(url: String) {
                                                    handleCandidate(url, forceDecode = false)
                                                }

                                                @JavascriptInterface
                                                fun onDataAudio(rawJson: String) {
                                                    handleDataAudio(rawJson)
                                                }

                                                @JavascriptInterface
                                                fun onMeta(title: String, artist: String, cover: String) {
                                                    val cleanT = title.trim()
                                                    val cleanA = artist.trim()
                                                    val cleanC = cover.trim()
                                                    if (!isGenericVkTitle(cleanT)) {
                                                        capTitle = cleanT
                                                        runOnUiThread { capturedTitle = cleanT }
                                                    }
                                                    if (!isGenericVkTitle(cleanA)) {
                                                        capArtist = cleanA
                                                        runOnUiThread { capturedArtist = cleanA }
                                                    }
                                                    if (cleanC.startsWith("http")) {
                                                        capCover = cleanC
                                                        runOnUiThread { capturedCover = cleanC }
                                                    }
                                                }

                                                @JavascriptInterface
                                                fun onViewerId(uid: String) {
                                                    uid.toLongOrNull()?.takeIf { it > 0L }?.let { viewerUserId = it }
                                                }

                                                @JavascriptInterface
                                                fun onReloadJson(rawText: String) {
                                                    handleReloadJson(rawText)
                                                }

                                                @JavascriptInterface
                                                fun onAudioSeen(info: String) {
                                                    val short = info.take(42)
                                                    runOnUiThread {
                                                        if (!finished) statusHint = "Вижу аудио: $short"
                                                    }
                                                }

                                                @JavascriptInterface
                                                fun onBrokenTrackPage(extractedTitle: String) {
                                                    if (finished || brokenRedirectDone) return
                                                    val clean = extractedTitle.trim()
                                                    if (isGenericVkTitle(clean)) return
                                                    brokenRedirectDone = true
                                                    fallbackTitleFromBrokenPage = clean
                                                    capTitle = clean
                                                    runOnUiThread {
                                                        capturedTitle = clean
                                                        statusHint = "Поиск в VK: $clean — нажмите Play"
                                                        val searchUrl = "https://m.vk.ru/audio?q=" + android.net.Uri.encode(clean)
                                                        webViewRef?.loadUrl(searchUrl)
                                                    }
                                                }
                                            },
                                            "NihilVkBridge",
                                        )

                                        val hookJs = """
                                            (function(){
                                              if (window.__nihilCapHooked) return;
                                              window.__nihilCapHooked = true;
                                              function report(u) {
                                                try {
                                                  if (typeof u !== 'string') return;
                                                  var l = u.toLowerCase();
                                                  if (l.indexOf('call_') !== -1 || l.indexOf('ringtone') !== -1 || l.indexOf('/sounds/') !== -1 || l.indexOf('/mp3/bb') !== -1) return;
                                                  if (l.indexOf('.m3u8') !== -1 || l.indexOf('vkuseraudio') !== -1 || l.indexOf('vkuser.net') !== -1 || l.indexOf('cdn-vk') !== -1 || l.indexOf('audio_api_unavailable') !== -1) {
                                                    NihilVkBridge.onAudioSeen(u.replace(/^https?:\/\//,'').slice(0, 38));
                                                    NihilVkBridge.onStream(u);
                                                  }
                                                } catch(e){}
                                              }
                                              function reportReloadText(url, text) {
                                                try {
                                                  if (!text) return;
                                                  var lu = String(url || '').toLowerCase();
                                                  if (lu.indexOf('al_audio') !== -1 || text.indexOf('audio_api_unavailable') !== -1 || text.indexOf('.m3u8') !== -1) {
                                                    NihilVkBridge.onReloadJson(text);
                                                  }
                                                } catch(e){}
                                              }
                                              function reportMeta(){
                                                try {
                                                  var ogT = document.querySelector('meta[property="og:title"]');
                                                  var ogI = document.querySelector('meta[property="og:image"]');
                                                  var t = (ogT && ogT.content) || '';
                                                  var img = (ogI && ogI.content) || '';
                                                  var a = '';
                                                  var parts = t.split(' — ');
                                                  if (parts.length === 2) { a = parts[0]; t = parts[1]; }
                                                  if (t || a || img) NihilVkBridge.onMeta(t, a, img);
                                                  if (window.vk && window.vk.id) NihilVkBridge.onViewerId(String(window.vk.id));
                                                } catch(e){}
                                              }
                                              var origFetch = window.fetch;
                                              if (origFetch) {
                                                window.fetch = function(input) {
                                                  var reqUrl = (typeof input === 'string' ? input : (input && input.url)) || '';
                                                  try { report(reqUrl); } catch(e){}
                                                  var p = origFetch.apply(this, arguments);
                                                  try {
                                                    var lr = String(reqUrl).toLowerCase();
                                                    if (lr.indexOf('al_audio') !== -1 || lr.indexOf('reload_audio') !== -1 || lr.indexOf('audio.') !== -1) {
                                                      p.then(function(resp){
                                                        try { resp.clone().text().then(function(t){ reportReloadText(reqUrl, t); }).catch(function(){}); } catch(e){}
                                                      }).catch(function(){});
                                                    }
                                                  } catch(e){}
                                                  return p;
                                                };
                                              }
                                              var origOpen = XMLHttpRequest.prototype.open;
                                              XMLHttpRequest.prototype.open = function(m, u) {
                                                this.__nihilUrl = u;
                                                try { report(u); } catch(e){}
                                                return origOpen.apply(this, arguments);
                                              };
                                              var origSend = XMLHttpRequest.prototype.send;
                                              XMLHttpRequest.prototype.send = function() {
                                                var xhr = this;
                                                try {
                                                  var lr = String(xhr.__nihilUrl || '').toLowerCase();
                                                  if (lr.indexOf('al_audio') !== -1 || lr.indexOf('reload_audio') !== -1 || lr.indexOf('audio.') !== -1) {
                                                    xhr.addEventListener('load', function(){
                                                      try { reportReloadText(xhr.__nihilUrl, xhr.responseText); } catch(e){}
                                                    });
                                                  }
                                                } catch(e){}
                                                return origSend.apply(this, arguments);
                                              };
                                              var origPlay = HTMLMediaElement.prototype.play;
                                              HTMLMediaElement.prototype.play = function() {
                                                try {
                                                  var s = this.currentSrc || this.src || '';
                                                  if (s) report(s);
                                                } catch(e){}
                                                return origPlay.apply(this, arguments);
                                              };
                                              document.addEventListener('click', function(ev) {
                                                try {
                                                  var row = ev.target && ev.target.closest && ev.target.closest('[data-audio]');
                                                  if (row) {
                                                    var da = row.getAttribute('data-audio');
                                                    if (da) NihilVkBridge.onDataAudio(da);
                                                  }
                                                  // Capture clicked row title/artist/cover even for modern VKUI rows without data-audio!
                                                  function pickCover(root){
                                                    if (!root) return '';
                                                    var imgs = root.querySelectorAll('img');
                                                    for (var i = 0; i < imgs.length; i++) {
                                                      var s = imgs[i].src || '';
                                                      if (s.indexOf('http') === 0 && s.indexOf('emoji') === -1 && s.indexOf('camera') === -1) return s;
                                                    }
                                                    var nodes = root.querySelectorAll('div, span, a');
                                                    for (var j = 0; j < Math.min(nodes.length, 40); j++) {
                                                      try {
                                                        var bg = (nodes[j].style && nodes[j].style.backgroundImage) || getComputedStyle(nodes[j]).backgroundImage || '';
                                                        if (bg && bg !== 'none') {
                                                          var m = bg.match(/url\(["']?(https?[^"')]+)["']?\)/);
                                                          if (m && m[1] && m[1].indexOf('emoji') === -1) return m[1];
                                                        }
                                                      } catch(e){}
                                                    }
                                                    return '';
                                                  }
                                                  var card = ev.target;
                                                  for (var step = 0; step < 6 && card; step++) {
                                                    if (card.matches && card.matches('.audio_item, .audio_row, [data-testid*="audio" i], [role="listitem"], li')) break;
                                                    card = card.parentElement;
                                                  }
                                                  if (card) {
                                                    var tEl = card.querySelector('.ai_title, .audio_row__title_inner, [data-testid*="title" i]');
                                                    var aEl = card.querySelector('.ai_artist, .audio_row__performers, [data-testid*="subtitle" i], [data-testid*="artist" i]');
                                                    var t = tEl ? (tEl.textContent || '').trim() : '';
                                                    var a = aEl ? (aEl.textContent || '').trim() : '';
                                                    if (!t || !a) {
                                                      var lines = (card.innerText || '').split('\n').map(function(s){ return s.trim(); }).filter(function(s){ return s.length > 1 && !/^\d+:\d+$/.test(s); });
                                                      if (!t && lines.length >= 1) t = lines[0];
                                                      if (!a && lines.length >= 2) a = lines[1];
                                                    }
                                                    var c = pickCover(card);
                                                    if (t || a || c) NihilVkBridge.onMeta(t, a, c);
                                                  }
                                                } catch(e){}
                                              }, true);
                                              function grabPlayerTitle(){
                                                try {
                                                  var tEl = document.querySelector('.audio_page_player_title_song, .AudioPlayerMini__title, [data-testid="audio-player-title"], .ai_title');
                                                  var aEl = document.querySelector('.audio_page_player_title_performer, .AudioPlayerMini__subtitle, [data-testid="audio-player-subtitle"], .ai_artist');
                                                  var t = tEl ? (tEl.textContent || '').trim() : '';
                                                  var a = aEl ? (aEl.textContent || '').trim() : '';
                                                  if (t || a) NihilVkBridge.onMeta(t, a, '');
                                                } catch(e){}
                                              }
                                              reportMeta();
                                              setInterval(function(){ reportMeta(); grabPlayerTitle(); }, 2000);
                                            })();
                                        """.trimIndent()

                                        wv.webViewClient = object : WebViewClient() {
                                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                                isLoading = true
                                                view?.evaluateJavascript(hookJs, null)
                                            }

                                            override fun shouldInterceptRequest(
                                                view: WebView?,
                                                request: WebResourceRequest?,
                                            ): WebResourceResponse? {
                                                handleCandidate(request?.url?.toString().orEmpty(), forceDecode = false)
                                                return super.shouldInterceptRequest(view, request)
                                            }

                                            override fun onPageFinished(view: WebView?, url: String?) {
                                                isLoading = false
                                                view?.evaluateJavascript(hookJs, null)
                                                // Detect VK's broken mobile single-track placeholder ("REPLACE ME" + track name)
                                                // and automatically redirect to playable VK audio search for that title!
                                                val curUrl = url.orEmpty()
                                                if (!curUrl.contains("?q=") && !curUrl.contains("act=search") &&
                                                    Regex("""/audio-?\d+_\d+""").containsMatchIn(curUrl)
                                                ) {
                                                    view?.evaluateJavascript(
                                                        """
                                                        (function(){
                                                          function checkBroken(){
                                                            try {
                                                              var txt = (document.body && document.body.innerText) || '';
                                                              if (txt.indexOf('REPLACE ME') !== -1 && !document.querySelector('[data-audio]')) {
                                                                var lines = txt.split('\n').map(function(s){ return s.trim(); }).filter(function(s){ return s.length > 1; });
                                                                var idx = -1;
                                                                for (var i = 0; i < lines.length; i++) {
                                                                  if (lines[i].indexOf('REPLACE ME') !== -1) { idx = i; break; }
                                                                }
                                                                var candidate = (idx >= 0 && lines[idx + 1]) ? lines[idx + 1] : '';
                                                                var skip = ['Главная','Поиск','Мессенджер','Клипы','Ещё','VK'];
                                                                if (candidate && skip.indexOf(candidate) === -1) {
                                                                  NihilVkBridge.onBrokenTrackPage(candidate);
                                                                  return true;
                                                                }
                                                              }
                                                            } catch(e){}
                                                            return false;
                                                          }
                                                          var selectors = ['.ai_play', '[data-testid="audio-play"]', '.audio_page_player_play'];
                                                          for (var i = 0; i < selectors.length; i++) {
                                                            var el = document.querySelector(selectors[i]);
                                                            if (el) { el.click(); return; }
                                                          }
                                                          if (!checkBroken()) {
                                                            setTimeout(checkBroken, 900);
                                                            setTimeout(checkBroken, 2200);
                                                          }
                                                        })();
                                                        """.trimIndent(),
                                                        null,
                                                    )
                                                }
                                            }
                                        }

                                        wv.loadUrl(initialMobileUrl)
                                    }
                                },
                            )
                        }
                    }
                }

                val pendingStream = confirmStreamUrl
                if (pendingStream != null) {
                    AlertDialog(
                        onDismissRequest = {
                            confirmStreamUrl = null
                            pendingFinish = false
                        },
                        containerColor = MidnightIndigo,
                        title = { Text("Подпись трека", color = StarlightWhite) },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    "Поток перехвачен! Проверьте название — по нему приложение автоматически подтянет исполнителя и обложку из VK.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MistLavender,
                                )
                                OutlinedTextField(
                                    value = confirmTitle,
                                    onValueChange = { confirmTitle = it },
                                    label = { Text("Название") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    value = confirmArtist,
                                    onValueChange = { confirmArtist = it },
                                    label = { Text("Исполнитель (необязательно)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        },
                        confirmButton = {
                            Button(
                                onClick = {
                                    confirmStreamUrl = null
                                    commitFinish(
                                        streamUrl = pendingStream,
                                        reloadUrl = null,
                                        overrideTitle = confirmTitle,
                                        overrideArtist = confirmArtist,
                                    )
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = com.nihil.music.core.theme.ArcaneAmethyst),
                            ) {
                                Text("Скачать", color = StarlightWhite)
                            }
                        },
                        dismissButton = {
                            TextButton(
                                onClick = {
                                    confirmStreamUrl = null
                                    pendingFinish = false
                                },
                            ) {
                                Text("Отмена", color = MistLavender)
                            }
                        },
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        webViewRef?.let { wv ->
            runCatching {
                wv.stopLoading()
                wv.removeJavascriptInterface("NihilVkBridge")
                wv.webViewClient = WebViewClient()
                (wv.parent as? android.view.ViewGroup)?.removeView(wv)
                wv.destroy()
            }
        }
        webViewRef = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_TRACK_URL = "extra_track_url"
        const val EXTRA_JOB_ID = "extra_job_id"
        const val EXTRA_SOURCE_URL = "extra_source_url"
        const val EXTRA_STREAM_URL = "extra_stream_url"
        const val EXTRA_RELOAD_TRACK_URL = "extra_reload_track_url"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_ARTIST = "extra_artist"
        const val EXTRA_COVER_URL = "extra_cover_url"

        private const val MOBILE_CHROME_UA =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"
        private const val DESKTOP_CHROME_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
    }
}
