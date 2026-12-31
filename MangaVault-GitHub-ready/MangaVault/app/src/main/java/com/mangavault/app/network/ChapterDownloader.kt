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
                val imgRequest = Request.Builder()
                    .url(imageUrl)
                    .header("Referer", chapterUrl)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8")
                    .build()
                client.newCall(imgRequest).execute().use { imgResponse ->
                    if (imgResponse.isSuccessful) {
                        val bytes = imgResponse.body?.bytes()
                        if (!bytes.isNullOrEmpty() && !looksLikeHtml(bytes)) {
                            val mime = imgResponse.header("Content-Type").orEmpty().substringBefore(';').lowercase()
                            val extFromUrl = runCatching {
                                URI(imageUrl).path.substringAfterLast('.', "").lowercase()
                            }.getOrDefault("")
                            val ext = when {
                                mime == "image/png" || extFromUrl == "png" -> "png"
                                mime == "image/webp" || extFromUrl == "webp" -> "webp"
                                mime == "image/gif" || extFromUrl == "gif" -> "gif"
                                mime == "image/avif" || extFromUrl == "avif" -> "avif"
                                mime == "image/svg+xml" || extFromUrl == "svg" -> "svg"
                                mime == "image/jpeg" || extFromUrl in setOf("jpg", "jpeg") -> "jpg"
                                bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "jpg"
                                bytes.size >= 8 && bytes.copyOfRange(0, 8).contentEquals(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) -> "png"
                                else -> "jpg"
                            }
                            val fileName = "%04d.%s".format(index + 1, ext)
                            val file = folder.findFile(fileName) ?: folder.createFile(mime.takeIf { it.startsWith("image/") } ?: "image/jpeg", fileName)
                            if (file != null) {
                                context.contentResolver.openOutputStream(file.uri, "wt")?.use { out ->
                                    out.write(bytes)
                                    saved++
                                }
                            }
                        }
                    } else {
                        throw IOException("Ошибка загрузки страницы изображения: HTTP ${imgResponse.code}")
                    }
                }
                onProgress(index + 1, images.size)
            }
            check(saved > 0) { "Не удалось сохранить изображения главы" }
            return folder.uri
        }
    }

    private fun looksLikeHtml(bytes: ByteArray): Boolean {
        val prefix = bytes.take(256).toByteArray().toString(Charsets.UTF_8).trimStart().lowercase()
        return prefix.startsWith("<!doctype html") || prefix.startsWith("<html") || prefix.startsWith("<head")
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
