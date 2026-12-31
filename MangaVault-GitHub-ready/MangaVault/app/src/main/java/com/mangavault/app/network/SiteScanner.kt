package com.mangavault.app.network

import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URI
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit

data class FoundChapter(val title: String, val url: String, val order: Int)
data class ScanResult(val title: String, val chapters: List<FoundChapter>)

/**
 * Generic HTML scanner. Follows ordinary catalogue pagination; unusual sites may need
 * dedicated selectors/adapters. It does not bypass login, CAPTCHA, paywalls or anti-bot controls.
 */
class SiteScanner {
    private val client = OkHttpClient.Builder()
        .callTimeout(35, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun scan(pageUrl: String, chapterSelector: String? = null, chapterNameSelector: String? = null): ScanResult {
        val start = URI(pageUrl)
        require(start.scheme == "https" || start.scheme == "http") { "Поддерживаются только http/https ссылки" }
        val host = start.host?.lowercase() ?: error("Некорректный адрес сайта")
        val selector = chapterSelector?.trim().orEmpty()
        val nameSelector = chapterNameSelector?.trim().orEmpty()
        val pending = ArrayDeque<String>()
        val visited = linkedSetOf<String>()
        val found = linkedMapOf<String, FoundChapter>()
        pending.add(pageUrl)
        var title = host
        var pagesRead = 0

        while (pending.isNotEmpty() && pagesRead < MAX_PAGES) {
            val currentUrl = pending.removeFirst()
            val normalized = currentUrl.substringBefore('#')
            if (!visited.add(normalized)) continue
            val doc = fetch(normalized)
            pagesRead++
            if (pagesRead == 1) {
                title = doc.selectFirst("h1")?.text()?.trim()
                    ?: doc.title().ifBlank { host }
            }

            val anchors = if (selector.isNotBlank()) {
                runCatching { doc.select(selector) }.getOrElse { error("Некорректный CSS-селектор глав: ${it.message}") }
            } else doc.select("a[href]")
            anchors.forEach { element ->
                val a = if (element.tagName() == "a") element else element.selectFirst("a[href]") ?: return@forEach
                val href = a.absUrl("href").substringBefore('#')
                val selectedName = if (nameSelector.isNotBlank()) {
                    runCatching { element.selectFirst(nameSelector)?.text() }.getOrNull()
                } else null
                val label = selectedName?.trim()?.takeIf { it.isNotBlank() }
                    ?: a.text().trim().ifBlank { a.attr("title").trim() }
                val haystack = (href + " " + label).lowercase()
                val chapterLike = selector.isNotBlank() ||
                    Regex("(chapter|chapters|chap|глава|главы|том|episode|episodes|ep[-_/ ]?\\d|/chapter[-_/]?\\d|/chapters/|/\\d+(?:[.-]\\d+)?/?$)")
                        .containsMatchIn(haystack) ||
                    Regex("(глава|chapter|эпизод|episode)\\s*#?\\d+", RegexOption.IGNORE_CASE).containsMatchIn(label)
                if (href.isNotBlank() && label.isNotBlank() && chapterLike &&
                    runCatching { URI(href).host?.equals(host, true) == true }.getOrDefault(false)
                ) {
                    found.putIfAbsent(href, FoundChapter(label, href, extractNumber(haystack)))
                }
            }

            // Follow "all chapters" controls as well as conventional pagination.
            // Some sites expose the target only through data-href/data-url on a button.
            doc.select("a[href], [data-href], [data-url]").forEach { control ->
                val hrefRaw = when {
                    control.hasAttr("href") -> control.absUrl("href")
                    control.hasAttr("data-href") -> URI(normalized).resolve(control.attr("data-href")).toString()
                    else -> URI(normalized).resolve(control.attr("data-url")).toString()
                }
                val href = hrefRaw.substringBefore('#')
                val controlText = (control.text() + " " + control.attr("aria-label") + " " +
                    control.attr("title") + " " + control.className()).lowercase()
                val allChapters = Regex("все главы|смотреть все|показать все|все эпизоды|all chapters|view all|show all|full list|chapter list")
                    .containsMatchIn(controlText)
                if (href.isNotBlank() &&
                    runCatching { URI(href).host?.equals(host, true) == true }.getOrDefault(false) &&
                    href !in visited && href !in pending &&
                    (allChapters || isPaginationLink(control, href))
                ) pending.addLast(href)
            }
        }

        val chapters = found.values.sortedWith(
            compareByDescending<FoundChapter> { it.order }.thenBy { it.url }
        )
        require(chapters.isNotEmpty()) {
            "Не удалось распознать главы. Проверьте CSS-селектор или доступность каталога без авторизации/CAPTCHA."
        }
        return ScanResult(title, chapters)
    }

    private fun fetch(url: String): Document {
        val request = Request.Builder().url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .build()
        client.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "Сайт вернул HTTP ${response.code} при открытии каталога" }
            val html = response.body?.string() ?: error("Пустой ответ сайта")
            return Jsoup.parse(html, response.request.url.toString())
        }
    }

    private fun isPaginationLink(a: org.jsoup.nodes.Element, href: String): Boolean {
        val text = (a.text() + " " + a.attr("aria-label") + " " + a.attr("rel") + " " + a.className()).lowercase()
        return a.attr("rel").contains("next", true) ||
            Regex("next|след|далее|впер[её]д|›|»|→|\\bmore\\b").containsMatchIn(text) ||
            Regex("([?&](page|p)=\\d+|/page/\\d+/?|/\\d+/?$)", RegexOption.IGNORE_CASE).containsMatchIn(href)
    }

    private fun extractNumber(value: String): Int =
        Regex("(?:chapter|chap|глава|episode|ep)[-_/ #]*(\\d+)", RegexOption.IGNORE_CASE)
            .find(value)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: Regex("/(\\d+)(?:[.-]\\d+)?/?(?:\\?|$)").find(value)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: 0

    companion object {
        private const val MAX_PAGES = 300
        private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36 MangaVault/1.2"
    }
}
