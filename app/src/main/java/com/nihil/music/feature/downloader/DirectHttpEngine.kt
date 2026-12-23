package com.nihil.music.feature.downloader

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton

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
    ): DownloadedAudioResult = withContext(Dispatchers.IO) {
        outputDir.mkdirs()

        val initialReq = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .apply { if (!cookiesHeader.isNullOrBlank()) header("Cookie", cookiesHeader) }
            .build()

        okHttpClient.newCall(initialReq).execute().use { response ->
            if (!response.isSuccessful) {
                error("HTTP ${response.code}: сервер отклонил запрос")
            }

            val contentType = response.header("Content-Type").orEmpty().lowercase()
            val body = response.body ?: error("Пустой ответ от сервера")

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

            // Parse simple HTML pages for embedded audio URL & metadata
            if (contentType.contains("text/html")) {
                val html = body.string()
                val audioUrl = findAudioUrlInHtml(html, url)
                    ?: error("На странице не найден прямой аудиопоток")
                val ogTitle = findMetaContent(html, "og:title")
                    ?: Regex("<title>(.*?)</title>", RegexOption.IGNORE_CASE)
                        .find(html)?.groupValues?.getOrNull(1)?.trim()
                val ogImage = findMetaContent(html, "og:image")

                val res = download(audioUrl, outputDir, cookiesHeader, onProgress)
                return@withContext res.copy(
                    title = ogTitle?.takeIf { it.isNotBlank() } ?: res.title,
                    coverUrl = ogImage ?: res.coverUrl,
                )
            }

            error("Неподдерживаемый тип контента: $contentType")
        }
    }

    private fun streamToFile(
        body: okhttp3.ResponseBody,
        destFile: File,
        onProgress: (Float, String) -> Unit,
    ) {
        val total = body.contentLength()
        var downloaded = 0L
        val buffer = ByteArray(8 * 1024)
        body.byteStream().use { input ->
            FileOutputStream(destFile).use { output ->
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    output.write(buffer, 0, read)
                    downloaded += read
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
        val regex = Regex(
            """<meta[^>]+(?:property|name)=["']${Regex.escape(property)}["'][^>]+content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE,
        )
        return regex.find(html)?.groupValues?.getOrNull(1)?.trim()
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
                return sanitize(match.substringBeforeLast(".$ext", match))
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
