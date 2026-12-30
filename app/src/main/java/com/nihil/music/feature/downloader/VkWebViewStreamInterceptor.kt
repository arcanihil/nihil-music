package com.nihil.music.feature.downloader

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

data class VkWebViewResult(
    val streamUrl: String?,
    val diag: String,
    val dataAudioJson: String? = null,
)

/**
 * Shared filter rejecting VK UI/call sound effects (e.g. `call_end.mp3`)
 * so only genuine VK music streams (HLS `.m3u8` or `vkuseraudio` `.mp3`) are captured.
 */
internal fun isRealVkMusicStreamUrl(reqUrl: String): Boolean {
    val lower = reqUrl.lowercase()
    if (lower.isBlank()) return false
    if (lower.contains("audio_api_unavailable")) return false
    val blocked = listOf(
        "call_end",
        "call_start",
        "call_",
        "ringtone",
        "beep",
        "notif",
        "alert",
        "chime",
        "silent",
        "/sounds/",
        "/sound/",
        "/mp3/bb",
        "/mp3/call",
        "/mp3/msg",
        "/audio_msg/",
        "vk.ru/mp3/",
        "vk.com/mp3/",
    )
    if (blocked.any { lower.contains(it) }) return false
    if (lower.contains(".m3u8")) {
        return lower.contains("vkuseraudio") ||
            lower.contains("vkuser.net") ||
            lower.contains("cdn-vk") ||
            lower.contains("vk-cdn") ||
            lower.contains("userapi") ||
            lower.contains("vkcdn") ||
            lower.contains("mycdn") ||
            lower.contains("okcdn") ||
            !lower.contains("video")
    }
    if (lower.contains(".mp3")) {
        return lower.contains("vkuseraudio") ||
            lower.contains("vkuser.net") ||
            lower.contains("cdn-vk") ||
            lower.contains("vk-cdn")
    }
    return false
}

/**
 * Fallback WebView interceptor restored to the exact proven v1.0.7 (`Nihil_music.zip`) flow,
 * with strict filtering so UI sound effects like `call_end.mp3` can never be mistaken for music.
 */
@Singleton
class VkWebViewStreamInterceptor @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun extractStreamUrlDetailed(trackUrl: String, cookieHeader: String): VkWebViewResult {
        var lastUrl = ""
        var lastError = ""
        var lastUnavailableUrl: String? = null
        val intercepted = withTimeoutOrNull(16_000L) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont ->
                    val wv = WebView(context)
                    var finished = false
                    fun done(url: String?) {
                        if (!finished) {
                            finished = true
                            runCatching {
                                wv.stopLoading()
                                wv.webViewClient = WebViewClient()
                                wv.destroy()
                            }
                            if (cont.isActive) cont.resume(url)
                        }
                    }

                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    cm.setAcceptThirdPartyCookies(wv, true)
                    // Ensure cookies are active inside this WebView for vk.ru / vk.com / id.vk
                    cookieHeader.split(";").map { it.trim() }.filter { it.contains("=") }.forEach { pair ->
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
                    }

                    wv.webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest?,
                        ): WebResourceResponse? {
                            val reqUrl = request?.url?.toString().orEmpty()
                            val lower = reqUrl.lowercase()
                            if (lower.contains("audio_api_unavailable.mp3?extra=")) {
                                lastUnavailableUrl = reqUrl
                            } else if (isRealVkMusicStreamUrl(reqUrl)) {
                                wv.post { done(reqUrl) }
                            }
                            return super.shouldInterceptRequest(view, request)
                        }

                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: WebResourceError?,
                        ) {
                            if (request?.isForMainFrame == true) {
                                lastError = error?.description?.toString().orEmpty().take(36)
                            }
                            super.onReceivedError(view, request, error)
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            lastUrl = url.orEmpty()
                            view?.evaluateJavascript(
                                """
                                (function(){
                                  function tryPlay(){
                                    var selectors = [
                                      '.ai_play',
                                      '[data-testid="audio-play"]',
                                      '.audio_row__play_btn',
                                      '.AudioPlayerMini__playBtn',
                                      '.audio_page_player_play',
                                      'button[aria-label*="Слушать"]',
                                      'button[aria-label*="Воспроизвести"]',
                                      'button[aria-label*="Play"]',
                                      '[data-audio] button'
                                    ];
                                    for (var i = 0; i < selectors.length; i++) {
                                      var btn = document.querySelector(selectors[i]);
                                      if (btn) { btn.click(); return; }
                                    }
                                    var a = document.querySelector('audio');
                                    if (a && a.play) { a.play().catch(function(){}); }
                                  }
                                  tryPlay();
                                  setTimeout(tryPlay, 1200);
                                  setTimeout(tryPlay, 2600);
                                })();
                                """.trimIndent(),
                                null,
                            )
                        }
                    }

                    cont.invokeOnCancellation {
                        wv.post { done(null) }
                    }
                    wv.loadUrl(trackUrl)
                }
            }
        }

        if (!intercepted.isNullOrBlank()) {
            return VkWebViewResult(intercepted, "ok")
        }
        if (!lastUnavailableUrl.isNullOrBlank()) {
            return VkWebViewResult(lastUnavailableUrl, "unavail")
        }
        val shortUrl = lastUrl.substringAfter("://", lastUrl).take(38)
        val diag = buildString {
            append("wv=")
            if (lastError.isNotBlank()) append("err:$lastError") else append("timeout")
            if (shortUrl.isNotBlank()) append(" @$shortUrl")
        }
        return VkWebViewResult(null, diag)
    }

    suspend fun extractStreamUrl(trackUrl: String, cookieHeader: String): String? =
        extractStreamUrlDetailed(trackUrl, cookieHeader).streamUrl
}
