package com.mangavault.app.network

import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.URI
import java.util.concurrent.TimeUnit

data class FoundChapter(val title: String, val url: String, val order: Int)
data class ScanResult(val title: String, val chapters: List<FoundChapter>)

/**
 * Generic HTML scanner. Sites with unusual markup should get a dedicated SiteAdapter.
 * It intentionally does not bypass login, paywalls, CAPTCHA, anti-bot controls or DRM.
 */
class SiteScanner {
    private val client = OkHttpClient.Builder()
        .callTimeout(35, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun scan(pageUrl: String, chapterSelector: String? = null, chapterNameSelector: String? = null): ScanResult {
        val uri = URI(pageUrl)
        require(uri.scheme == "https" || uri.scheme == "http") { "Поддерживаются только http/https ссылки" }
        val request = Request.Builder().url(pageUrl).header("User-Agent", "MangaVault/1.0 (personal library)").build()
        client.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "Сайт вернул HTTP ${response.code}" }
            val html = response.body?.string() ?: error("Пустой ответ сайта")
            val doc = Jsoup.parse(html, pageUrl)
            val title = doc.selectFirst("h1")?.text()?.trim()
                ?: doc.title().ifBlank { uri.host ?: "Без названия" }

            // Broad but conservative heuristics: anchors whose text/href resembles a chapter.
            val selector = chapterSelector?.trim().orEmpty()
            val anchors = if (selector.isNotBlank()) {
                runCatching { doc.select(selector) }.getOrElse { error("Некорректный CSS-селектор глав: ${it.message}") }
            } else doc.select("a[href]")
            val candidates = anchors.mapNotNull { element ->
                val a = if (element.tagName() == "a") element else element.selectFirst("a[href]") ?: return@mapNotNull null
                val href = a.absUrl("href")
                val nameSelector = chapterNameSelector?.trim().orEmpty()
                val selectedName = if (nameSelector.isNotBlank()) runCatching { element.selectFirst(nameSelector)?.text() }.getOrNull() else null
                val label = selectedName?.trim()?.takeIf { it.isNotBlank() }
                    ?: a.text().trim().ifBlank { a.attr("title").trim() }
                val haystack = (href + " " + label).lowercase()
                val chapterLike = selector.isNotBlank() || Regex("(chapter|chap|глава|том|episode|ep[-_/ ]?\\d|/\\d+(?:[.-]\\d+)?/?$)").containsMatchIn(haystack)
                if (href.isNotBlank() && label.isNotBlank() && chapterLike && runCatching { URI(href).host == uri.host }.getOrDefault(false)) FoundChapter(label, href, extractNumber(haystack)) else null
            }.distinctBy { it.url }.sortedBy { it.order }

            require(candidates.isNotEmpty()) {
                "Не удалось автоматически распознать главы. Для этого сайта нужен отдельный адаптер или ручная настройка селекторов."
            }
            return ScanResult(title, candidates)
        }
    }

    private fun extractNumber(value: String): Int = Regex("(?:chapter|chap|глава|episode|ep)[-_/ #]*(\\d+)", RegexOption.IGNORE_CASE)
        .find(value)?.groupValues?.getOrNull(1)?.toIntOrNull()
        ?: Regex("/(\\d+)(?:[.-]\\d+)?/?(?:\\?|$)").find(value)?.groupValues?.getOrNull(1)?.toIntOrNull()
        ?: 0
}
