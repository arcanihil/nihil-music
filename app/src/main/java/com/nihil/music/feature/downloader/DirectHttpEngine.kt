package com.nihil.music.feature.downloader

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Fallback downloader for direct audio URLs (.mp3/.m4a/.flac/.wav/.ogg/.opus)
 * and simple web pages containing <audio> or OpenGraph audio meta tags.
 */
@Singleton
class DirectHttpEngine @Inject constructor(
    private val okHttpClient: OkHttpClient,
) {
    fun isLikelyDirectAudioUrl(url: String): Boolean {
        val path = runCatching { URI(url).path?.lowercase().orEmpty() }.getOrDefault("")
        return DIRECT_EXTS.any { path.endsWith(".$it") }
    }

    suspend fun download(
        url: String,
        outputDir: File,
        cookiesHeader: String? = null,
        onProgress: (Float, String) -> Unit,
    ): DownloadedAudioResult = downloadInternal(url, outputDir, cookiesHeader, depth = 0, onProgress = onProgress)

    private suspend fun downloadInternal(
        url: String,
        outputDir: File,
        cookiesHeader: String?,
        depth: Int,
        onProgress: (Float, String) -> Unit,
    ): DownloadedAudioResult = withContext(Dispatchers.IO) {
        outputDir.mkdirs()

        val initialReq = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .apply {
                if (!cookiesHeader.isNullOrBlank()) {
                    header("Cookie", cookiesHeader.replace(Regex("[\\r\\n]+"), " ").trim())
                }
            }
            .build()

        awaitResponse(initialReq).use { response ->
            if (!response.isSuccessful) {
                error("HTTP ${response.code}: сервер отклонил запрос")
            }

            val contentType = response.header("Content-Type").orEmpty().lowercase()
            val body = response.body

            if (contentType.startsWith("audio/") || isLikelyDirectAudioUrl(url)) {
                val ext = resolveExtension(url, contentType)
                val filename = extractFileName(url, response.header("Content-Disposition"), ext)
                val destFile = uniqueFile(outputDir, filename, ext)
                streamToFile(body, destFile, onProgress)
                return@withContext DownloadedAudioResult(
                    file = destFile,
                    title = destFile.nameWithoutExtension,
                    artist = "",
                    coverUrl = null,
                )
            }

            // Parse simple HTML pages for embedded audio URL & metadata (bounded size & recursion depth)
            if (contentType.contains("text/html")) {
                if (depth >= 2) error("Превышена глубина переадресации HTML")
                val html = readBoundedText(body, maxBytes = 1_500_000)
                val audioUrl = findAudioUrlInHtml(html, url)
                    ?: error("На странице не найден прямой аудиопоток")
                val ogTitle = findMetaContent(html, "og:title")
                    ?: Regex("<title>(.*?)</title>", RegexOption.IGNORE_CASE)
                        .find(html)?.groupValues?.getOrNull(1)?.trim()
                val ogImage = findMetaContent(html, "og:image")

                // Never forward auth cookies to a different third-party domain
                val forwardCookies = if (isSameDomainOrSubdomain(url, audioUrl)) cookiesHeader else null
                val res = downloadInternal(audioUrl, outputDir, forwardCookies, depth + 1, onProgress)
                return@withContext res.copy(
                    title = ogTitle?.takeIf { it.isNotBlank() } ?: res.title,
                    coverUrl = ogImage ?: res.coverUrl,
                )
            }

            error("Неподдерживаемый тип контента: $contentType")
        }
    }

    private suspend fun awaitResponse(request: Request): Response =
        suspendCancellableCoroutine { cont ->
            val call = okHttpClient.newCall(request)
            cont.invokeOnCancellation { runCatching { call.cancel() } }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) {
                        cont.resume(response)
                    } else {
                        runCatching { response.close() }
                    }
                }
            })
        }

    private fun readBoundedText(body: okhttp3.ResponseBody, maxBytes: Int): String {
        val buf = ByteArray(8 * 1024)
        val out = java.io.ByteArrayOutputStream()
        body.byteStream().use { inp ->
            var remaining = maxBytes
            while (remaining > 0) {
                val read = inp.read(buf, 0, minOf(buf.size, remaining))
                if (read <= 0) break
                out.write(buf, 0, read)
                remaining -= read
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun isSameDomainOrSubdomain(baseUrl: String, targetUrl: String): Boolean {
        val h1 = runCatching { URI(baseUrl).host?.lowercase() }.getOrNull() ?: return false
        val h2 = runCatching { URI(targetUrl).host?.lowercase() }.getOrNull() ?: return false
        return h1 == h2 || h2.endsWith(".$h1") || h1.endsWith(".$h2")
    }

    private suspend fun streamToFile(
        body: okhttp3.ResponseBody,
        destFile: File,
        onProgress: (Float, String) -> Unit,
    ) {
        val total = body.contentLength()
        var downloaded = 0L
        val buffer = ByteArray(8 * 1024)
        var lastEmitMs = 0L
        try {
            body.byteStream().use { input ->
                FileOutputStream(destFile).use { output ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastEmitMs >= 250L || (total > 0L && downloaded >= total)) {
                            lastEmitMs = now
                            if (total > 0L) {
                                val frac = (downloaded.toFloat() / total).coerceIn(0f, 0.99f)
                                onProgress(frac, "${(frac * 100).toInt()}% • ${formatMb(downloaded)} / ${formatMb(total)}")
                            } else {
                                onProgress(0.3f, "Загружено ${formatMb(downloaded)}")
                            }
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            runCatching { destFile.delete() }
            throw t
        }
    }

    private fun findAudioUrlInHtml(html: String, baseUrl: String): String? {
        val candidates = listOfNotNull(
            findMetaContent(html, "og:audio"),
            findMetaContent(html, "og:audio:secure_url"),
            Regex("""<audio[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1),
            Regex("""<source[^>]+src=["']([^"']+\.(?:mp3|m4a|ogg|opus|wav|flac)[^"']*)["']""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1),
        )
        val found = candidates.firstOrNull { it.isNotBlank() } ?: return null
        return if (found.startsWith("http")) {
            found
        } else {
            runCatching { URI(baseUrl).resolve(found).toString() }.getOrNull()
        }
    }

    private fun findMetaContent(html: String, property: String): String? {
        val esc = Regex.escape(property)
        val r1 = Regex("""<meta[^>]+(?:property|name)=["']$esc["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        val r2 = Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["']$esc["']""", RegexOption.IGNORE_CASE)
        return (r1.find(html) ?: r2.find(html))?.groupValues?.getOrNull(1)?.trim()
    }

    private fun resolveExtension(url: String, contentType: String): String {
        val path = runCatching { URI(url).path?.lowercase().orEmpty() }.getOrDefault("")
        DIRECT_EXTS.firstOrNull { path.endsWith(".$it") }?.let { return it }
        return when {
            contentType.contains("mpeg") || contentType.contains("mp3") -> "mp3"
            contentType.contains("mp4") || contentType.contains("m4a") || contentType.contains("aac") -> "m4a"
            contentType.contains("ogg") -> "ogg"
            contentType.contains("opus") -> "opus"
            contentType.contains("flac") -> "flac"
            contentType.contains("wav") -> "wav"
            else -> "mp3"
        }
    }

    private fun extractFileName(url: String, contentDisposition: String?, ext: String): String {
        if (!contentDisposition.isNullOrBlank()) {
            val match = Regex("""filename\*?=(?:UTF-8'')?["']?([^"';]+)["']?""", RegexOption.IGNORE_CASE)
                .find(contentDisposition)?.groupValues?.getOrNull(1)
            if (!match.isNullOrBlank()) {
                val decoded = runCatching { URLDecoder.decode(match, "UTF-8") }.getOrDefault(match)
                return sanitize(decoded.substringBeforeLast(".$ext", decoded))
            }
        }
        val segment = runCatching { URI(url).path?.substringAfterLast("/") }.getOrNull().orEmpty()
        return sanitize(segment.substringBeforeLast(".$ext", segment).ifBlank { "audio_${System.currentTimeMillis()}" })
    }

    private fun uniqueFile(dir: File, baseName: String, ext: String): File {
        var file = File(dir, "$baseName.$ext")
        var idx = 1
        while (file.exists()) {
            file = File(dir, "${baseName}_$idx.$ext")
            idx++
        }
        return file
    }

    private fun sanitize(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .trim()
            .take(90)
            .ifBlank { "track_${System.currentTimeMillis()}" }

    private fun formatMb(bytes: Long): String =
        String.format(java.util.Locale.US, "%.1f МБ", bytes / (1024f * 1024f))

    companion object {
        private val DIRECT_EXTS = listOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus")
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    }
}
