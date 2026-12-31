package com.mangavault.app.network

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

/** Downloads ordinary image pages into a user-authorized SAF tree. */
class ChapterDownloader(private val context: Context) {
    private val client = OkHttpClient.Builder().callTimeout(90, TimeUnit.SECONDS).build()

    fun downloadImages(chapterUrl: String, destination: Uri, chapterName: String, imageSelector: String? = null, onProgress: (Int, Int) -> Unit = { _, _ -> }): Uri {
        val request = Request.Builder().url(chapterUrl).header("User-Agent", USER_AGENT).build()
        client.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "Ошибка загрузки главы: HTTP ${response.code}" }
            val html = response.body?.string() ?: throw IOException("Пустая страница главы")
            val doc = Jsoup.parse(html, chapterUrl)
            val selector = imageSelector?.trim().orEmpty()
            val imageElements = if (selector.isBlank()) doc.select("img, picture source") else
                runCatching { doc.select(selector) }.getOrElse { error("Некорректный CSS-селектор изображений: ${it.message}") }
            val images = imageElements
                .mapNotNull { imageCandidate(it, chapterUrl) }
                .filter { it.startsWith("https://") || it.startsWith("http://") }
                .distinct()
            require(images.isNotEmpty()) { "На странице не найдены изображения. Сайту может требоваться отдельный адаптер." }
            val root = DocumentFile.fromTreeUri(context, destination) ?: error("Нет доступа к выбранной папке")
            val safeName = chapterName.replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").ifBlank { "chapter" }
            val folder = root.findFile(safeName) ?: root.createDirectory(safeName) ?: error("Не удалось создать папку главы")
            var saved = 0
            onProgress(0, images.size)
            images.forEachIndexed { index, imageUrl ->
                val imgRequest = Request.Builder().url(imageUrl).header("Referer", chapterUrl).header("User-Agent", USER_AGENT).build()
                client.newCall(imgRequest).execute().use { imgResponse ->
                    if (imgResponse.isSuccessful) {
                        val mime = imgResponse.header("Content-Type").orEmpty().substringBefore(';').lowercase()
                        if (mime.startsWith("image/")) {
                            val ext = when (mime) {
                                "image/png" -> "png"
                                "image/webp" -> "webp"
                                "image/gif" -> "gif"
                                "image/avif" -> "avif"
                                "image/jpeg" -> "jpg"
                                else -> mime.substringAfter('/', "jpg").takeIf { it.matches(Regex("[a-z0-9]{2,5}")) } ?: "jpg"
                            }
                            val fileName = "%04d.%s".format(index + 1, ext)
                            val file = folder.findFile(fileName) ?: folder.createFile(mime, fileName)
                            if (file != null) context.contentResolver.openOutputStream(file.uri, "wt")?.use { out ->
                                imgResponse.body?.byteStream()?.use { it.copyTo(out) }
                                saved++
                            }
                        }
                    }
                }
                onProgress(index + 1, images.size)
            }
            check(saved > 0) { "Не удалось сохранить изображения главы" }
            return folder.uri
        }
    }

    private fun imageCandidate(element: Element, baseUrl: String): String? {
        val attributes = listOf("data-src", "data-lazy-src", "data-original", "data-url", "src", "srcset", "data-srcset")
        for (attribute in attributes) {
            val raw = element.attr(attribute).trim()
            if (raw.isBlank()) continue
            val candidate = if (attribute.contains("srcset")) raw.substringBefore(',').trim().substringBefore(' ') else raw
            if (candidate.isBlank() || candidate.startsWith("data:", true)) continue
            val resolved = runCatching { URI(baseUrl).resolve(candidate).toString() }.getOrNull()
            if (resolved != null) return resolved
        }
        return null
    }

    companion object { private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36 MangaVault/1.2" }
}
