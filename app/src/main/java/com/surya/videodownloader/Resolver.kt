package com.surya.videodownloader

import java.io.IOException
import java.net.CookieHandler
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.HttpURLConnection
import java.net.URL

/**
 * Turns a share link of the video site into the direct MP4 URL.
 *
 * Nothing here is tied to one domain: the site moves between mirror domains, so every
 * request is resolved against the URL the user gave (or the origin it redirects to).
 * The chain is followed by reading the HTML, not by fixed path names:
 *   video page   -> player iframe (its src, or the JS variable assigned to `.src`)
 *   player page  -> stream page (iframe src built from a JS variable, or a prefetch link)
 *   stream page  -> `<source src>` / `<video src>` on the CDN
 * Each request sends the page that loaded it as Referer; the CDN refuses requests without one.
 */
object Resolver {

    const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    data class Video(val url: String, val fileName: String, val referer: String, val thumb: String? = null)

    private class Page(val url: String, val body: String)

    init {
        if (CookieHandler.getDefault() == null) {
            CookieHandler.setDefault(CookieManager(null, CookiePolicy.ACCEPT_ALL))
        }
    }

    private val URL_RE = Regex("""https?://[^\s"'<>]+""", RegexOption.IGNORE_CASE)
    private val BARE_URL_RE =
        Regex("""(?<![\w@/.-])((?:[a-z0-9-]+\.)+[a-z]{2,}(?::\d+)?/[^\s"'<>]*)""", RegexOption.IGNORE_CASE)

    /** Finds a link in shared/pasted text; a link without http(s):// gets https:// added. */
    fun extractUrl(text: String): String? {
        URL_RE.find(text)?.let { return it.value }
        return BARE_URL_RE.find(text.trim())?.let { "https://" + it.groupValues[1] }
    }

    enum class Kind { VIDEO, FOLDER }

    /**
     * Decides by page structure whether [url] is a single video or a folder.
     * A folder lists links to video pages; a video page carries a player.
     * The /d/ and /f/ path is only used as a hint when the page itself is ambiguous.
     */
    fun detect(url: String): Kind {
        val page = get(url, referer = null)
        val hasPlayer = findVideo(page.body) != null || nextHop(page, emptySet()) != null
        val hasVideoLinks = parseItems(page).isNotEmpty()
        return when {
            hasVideoLinks && !hasPlayer -> Kind.FOLDER
            hasPlayer && !hasVideoLinks -> Kind.VIDEO
            isFolderUrl(page.url) -> Kind.FOLDER
            else -> Kind.VIDEO
        }
    }

    fun resolve(input: String, nameHint: String? = null): Video {
        var page = get(input, referer = null)
        var title = nameHint ?: titleOf(page.body)
        var thumb = findThumb(page)
        val seen = mutableSetOf(page.url)
        repeat(8) {
            findVideo(page.body)?.let { src ->
                val videoUrl = absolute(page.url, unescape(src))
                return Video(videoUrl, fileNameFor(title), referer = page.url, thumb = thumb ?: findThumb(page))
            }
            val next = nextHop(page, seen) ?: throw IOException("Link video tidak ditemukan di halaman ini")
            seen += next
            page = get(next, referer = page.url)
            seen += page.url
            title = title ?: titleOf(page.body)
            thumb = thumb ?: findThumb(page)
        }
        throw IOException("Link video tidak ditemukan (rantai halaman terlalu panjang)")
    }

    private val NOT_A_PAGE = Regex("""\.(?:js|css|png|jpe?g|gif|webp|svg|ico|woff2?|ttf|json)(?:[?#]|$)""", RegexOption.IGNORE_CASE)

    /** Finds the next page of the player chain (iframe, JS-assigned iframe src, prefetch link). */
    private fun nextHop(page: Page, seen: Set<String>): String? {
        val html = page.body
        val candidates = mutableListOf<String>()

        // 1. <iframe src="..."> written directly in the HTML
        Regex("""<iframe\b[^>]*?\ssrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE).findAll(html)
            .forEach { candidates += it.groupValues[1] }

        // 2. iframe src taken from a JS string variable:
        //    `iframe.src = NAME;`  or  `'<iframe src="' + NAME + '"'`
        val varNames = mutableListOf<String>()
        Regex("""\.src\s*=\s*([A-Za-z_$][\w$]*)\s*[;\n]""").findAll(html).forEach { varNames += it.groupValues[1] }
        Regex("""<iframe[^'"]*?src\s*=\s*["']\s*['"]\s*\+\s*([A-Za-z_$][\w$]*)""", RegexOption.IGNORE_CASE)
            .findAll(html).forEach { varNames += it.groupValues[1] }
        for (name in varNames.distinct()) {
            Regex("""(?:var|let|const)\s+${Regex.escape(name)}\s*=\s*(['"])(.+?)\1""").find(html)
                ?.let { candidates += it.groupValues[2] }
        }

        // 3. <link rel="prefetch" href="..."> pointing at the next page
        Regex("""<link\b[^>]*>""", RegexOption.IGNORE_CASE).findAll(html).forEach { tag ->
            if (Regex("""rel\s*=\s*["']?(?:prefetch|preload)""", RegexOption.IGNORE_CASE).containsMatchIn(tag.value)) {
                Regex("""href\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(tag.value)
                    ?.let { candidates += it.groupValues[1] }
            }
        }

        return candidates.asSequence()
            .map { unescape(it.trim()) }
            .filter { it.isNotEmpty() && !it.startsWith("about:") && !it.startsWith("javascript:") && !it.startsWith("data:") }
            .mapNotNull { runCatching { absolute(page.url, it) }.getOrNull() }
            .filter { it.startsWith("http") && !NOT_A_PAGE.containsMatchIn(it) && it !in seen }
            .firstOrNull()
    }

    data class Item(val name: String, val url: String, val isFolder: Boolean, val thumb: String? = null)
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
        val self = Regex("""/f/([A-Za-z0-9]+)""").find(first.url)?.groupValues?.get(1)
        val list = items.values.filterNot { it.isFolder && self != null && it.url.contains("/f/$self") }
        return Folder(title, first.url, list)
    }

    private fun parseItems(page: Page): List<Item> {
        val out = mutableListOf<Item>()
        // Thumbnail per video: the <img> inside an <a href="/d/xxx"> (thumbnail link of the card).
        val thumbs = HashMap<String, String>()
        Regex("""<a[^>]+href\s*=\s*["']((?:https?://[^"'/]+)?/d/[A-Za-z0-9]+)["'][^>]*>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).findAll(page.body).forEach {
            val img = Regex("""<img\b[^>]*?\ssrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(it.groupValues[2])?.groupValues?.get(1)
            if (img != null && !img.startsWith("data:")) {
                runCatching { absolute(page.url, unescape(img)) }.getOrNull()
                    ?.let { t -> thumbs.putIfAbsent(absolute(page.url, it.groupValues[1]), t) }
            }
        }
        // Video cards: <a href="/d/xxx" class="file-name" title="name">name</a>
        Regex("""<a[^>]+href\s*=\s*["']((?:https?://[^"'/]+)?/d/[A-Za-z0-9]+)["'][^>]*>([^<]*)</a>""").findAll(page.body).forEach {
            val tag = it.value
            val name = Regex("""title\s*=\s*["']([^"']+)["']""").find(tag)?.groupValues?.get(1)
                ?: it.groupValues[2].trim()
            val u = absolute(page.url, it.groupValues[1])
            if (name.isNotBlank() && out.none { o -> o.url == u }) out += Item(htmlDecode(name), u, false, thumbs[u])
        }
        // Fallback: any /d/ link (e.g. thumbnail links with aria-label)
        Regex("""<a[^>]+href\s*=\s*["']((?:https?://[^"'/]+)?/d/[A-Za-z0-9]+)["'][^>]*>""").findAll(page.body).forEach {
            val u = absolute(page.url, it.groupValues[1])
            if (out.none { o -> o.url == u }) {
                val name = Regex("""aria-label\s*=\s*["']([^"']+)["']""").find(it.value)?.groupValues?.get(1)
                    ?: u.substringAfterLast('/')
                out += Item(htmlDecode(name), u, false, thumbs[u])
            }
        }
        // Sub-folders
        Regex("""<a[^>]+href\s*=\s*["']((?:https?://[^"'/]+)?/f/[A-Za-z0-9]+)["'][^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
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

    /** Thumbnail of a video page: <img class="thumbnail">, og:image, or the video poster. */
    private fun findThumb(page: Page): String? {
        val html = page.body
        var src: String? = null
        Regex("""<img\b[^>]*>""", RegexOption.IGNORE_CASE).findAll(html).forEach { tag ->
            if (src == null && Regex("""class\s*=\s*["'][^"']*thumb""", RegexOption.IGNORE_CASE).containsMatchIn(tag.value)) {
                src = Regex("""\ssrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(tag.value)?.groupValues?.get(1)
            }
        }
        if (src == null) {
            src = Regex("""<meta[^>]+property\s*=\s*["']og:image["'][^>]*content\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.get(1)
        }
        if (src == null) {
            src = Regex("""<video[^>]+poster\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(html)?.groupValues?.get(1)
        }
        val s = src?.takeIf { it.isNotBlank() && !it.startsWith("data:") } ?: return null
        return runCatching { absolute(page.url, unescape(s)) }.getOrNull()
    }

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
        .replace("\\u002F", "/").replace("\\u002f", "/")

    private fun absolute(base: String, ref: String): String = when {
        ref.startsWith("//") -> URL(base).protocol + ":" + ref
        else -> URL(URL(base), ref).toString()
    }
}
