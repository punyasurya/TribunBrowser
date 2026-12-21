package com.surya.videodownloader

import java.io.IOException
import java.net.CookieHandler
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.HttpURLConnection
import java.net.URL

/**
 * Turns a serverhoss.com share link into the direct MP4 URL.
 *
 * Chain observed on the site:
 *   /d/<id>            -> page with `var SRC = '/ip129jk?...'`
 *   /ip129jk?...       -> page with `const playerPath = "https://serverhoss.com/stream.php?..."`
 *   /stream.php?...    -> page with `<source src="https://...mp4 cdn...">`
 * The CDN answers 403 without a Referer, so the download must send one.
 */
object Resolver {

    const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    data class Video(val url: String, val fileName: String, val referer: String)

    private class Page(val url: String, val body: String)

    init {
        if (CookieHandler.getDefault() == null) {
            CookieHandler.setDefault(CookieManager(null, CookiePolicy.ACCEPT_ALL))
        }
    }

    private val URL_RE = Regex("""https?://[^\s"'<>]+""")

    fun extractUrl(text: String): String? = URL_RE.find(text)?.value

    fun resolve(input: String, nameHint: String? = null): Video {
        var page = get(input, referer = null)
        var title = nameHint ?: titleOf(page.body)

        // Step 1: share page -> intermediate page
        Regex("""var\s+SRC\s*=\s*['"]([^'"]+)['"]""").find(page.body)?.let {
            val next = absolute(page.url, unescape(it.groupValues[1]))
            page = get(next, referer = page.url)
            title = title ?: titleOf(page.body)
        }

        // Step 2: intermediate page -> stream page
        Regex("""playerPath\s*=\s*['"]([^'"]+)['"]""").find(page.body)?.let {
            val next = absolute(page.url, unescape(it.groupValues[1]))
            page = get(next, referer = page.url)
            title = title ?: titleOf(page.body)
        }

        // Step 3: find the video source on whatever page we ended on
        val src = findVideo(page.body)
            ?: throw IOException("Link video tidak ditemukan di halaman ini")
        val videoUrl = absolute(page.url, unescape(src))
        return Video(videoUrl, fileNameFor(title), referer = originOf(page.url) + "/")
    }

    data class Item(val name: String, val url: String, val isFolder: Boolean)
    data class Folder(val title: String, val url: String, val items: List<Item>)

    fun isFolderUrl(url: String) = Regex("""/f/[A-Za-z0-9]+""").containsMatchIn(url)

    /** Lists the videos (and sub-folders) of a /f/<id> page, following ?page=N links if any. */
    fun listFolder(url: String): Folder {
        val first = get(url, referer = null)
        val title = Regex("""<h1[^>]*class="drive-title"[^>]*>([^<]*)</h1>""").find(first.body)
            ?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
            ?: titleOf(first.body)?.removePrefix("📂")?.trim()
            ?: "folder"

        val items = LinkedHashMap<String, Item>()
        val pagesSeen = mutableSetOf(first.url)
        val queue = ArrayDeque<Page>().apply { add(first) }
        while (queue.isNotEmpty()) {
            val page = queue.removeFirst()
            parseItems(page).forEach { items.putIfAbsent(it.url, it) }
            Regex("""href\s*=\s*["']([^"']*[?&]page=\d+[^"']*)["']""").findAll(page.body).forEach {
                val next = absolute(page.url, unescape(it.groupValues[1]))
                if (pagesSeen.size < 100 && pagesSeen.add(next)) queue.add(get(next, referer = page.url))
            }
        }
        val self = Regex("""/f/([A-Za-z0-9]+)""").find(url)?.groupValues?.get(1)
        val list = items.values.filterNot { it.isFolder && self != null && it.url.contains("/f/$self") }
        return Folder(title, first.url, list)
    }

    private fun parseItems(page: Page): List<Item> {
        val out = mutableListOf<Item>()
        // Video cards: <a href="/d/xxx" class="file-name" title="name">name</a>
        Regex("""<a[^>]+href\s*=\s*["'](/d/[A-Za-z0-9]+)["'][^>]*>([^<]*)</a>""").findAll(page.body).forEach {
            val tag = it.value
            val name = Regex("""title\s*=\s*["']([^"']+)["']""").find(tag)?.groupValues?.get(1)
                ?: it.groupValues[2].trim()
            if (name.isNotBlank()) out += Item(htmlDecode(name), absolute(page.url, it.groupValues[1]), false)
        }
        // Fallback: any /d/ link (e.g. thumbnail links with aria-label)
        Regex("""<a[^>]+href\s*=\s*["'](/d/[A-Za-z0-9]+)["'][^>]*>""").findAll(page.body).forEach {
            val u = absolute(page.url, it.groupValues[1])
            if (out.none { o -> o.url == u }) {
                val name = Regex("""aria-label\s*=\s*["']([^"']+)["']""").find(it.value)?.groupValues?.get(1)
                    ?: u.substringAfterLast('/')
                out += Item(htmlDecode(name), u, false)
            }
        }
        // Sub-folders
        Regex("""<a[^>]+href\s*=\s*["'](/f/[A-Za-z0-9]+)["'][^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(page.body).forEach {
                val text = it.groupValues[2].replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
                val name = text.ifEmpty { it.groupValues[1].substringAfterLast('/') }
                out += Item(htmlDecode(name), absolute(page.url, it.groupValues[1]), true)
            }
        return out
    }

    private fun htmlDecode(s: String) = s
        .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
        .replace("&lt;", "<").replace("&gt;", ">")

    fun safeName(s: String) = s.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_").trim().take(80)
        .ifEmpty { "folder" }

    private fun findVideo(html: String): String? {
        val patterns = listOf(
            Regex("""<source[^>]+src\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""<video[^>]+src\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""file\s*:\s*["']([^"']+\.(?:mp4|m3u8)[^"']*)["']""", RegexOption.IGNORE_CASE),
            Regex("""["'](https?://[^"']+\.mp4[^"']*)["']""", RegexOption.IGNORE_CASE),
        )
        for (p in patterns) {
            val m = p.find(html) ?: continue
            val v = m.groupValues[1]
            if (v.isNotBlank() && !v.startsWith("data:") && !v.startsWith("blob:")) return v
        }
        return null
    }

    private fun get(url: String, referer: String?): Page {
        var current = url
        repeat(8) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20000
                readTimeout = 30000
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
                setRequestProperty("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")
                if (referer != null) setRequestProperty("Referer", referer)
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: throw IOException("Redirect tanpa tujuan")
                    current = absolute(current, loc)
                    return@repeat
                }
                if (code !in 200..299) throw IOException("Server membalas HTTP $code")
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                return Page(current, body)
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("Terlalu banyak redirect")
    }

    private fun titleOf(html: String): String? =
        Regex("""<title>([^<]*)</title>""", RegexOption.IGNORE_CASE).find(html)
            ?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }

    private fun fileNameFor(title: String?): String {
        var name = (title ?: "video_${System.currentTimeMillis()}")
            .replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_")
            .trim().take(120)
        if (name.isEmpty()) name = "video_${System.currentTimeMillis()}"
        if (!name.lowercase().endsWith(".mp4")) name += ".mp4"
        return name
    }

    private fun unescape(s: String) = s
        .replace("\\u0026", "&")
        .replace("&amp;", "&")
        .replace("\\/", "/")

    private fun absolute(base: String, ref: String): String = when {
        ref.startsWith("//") -> URL(base).protocol + ":" + ref
        else -> URL(URL(base), ref).toString()
    }

    private fun originOf(url: String): String {
        val u = URL(url)
        return u.protocol + "://" + u.host + (if (u.port != -1) ":${u.port}" else "")
    }
}
