package xyz.ruin.droidref

import java.net.URI

/**
 * Pure URL helpers for loading images from links. Kept free of Android APIs so they can be
 * unit-tested on the JVM.
 */
object LinkUrls {
    private val URL_REGEX = Regex("""https?://[^\s<>"'`]+""", RegexOption.IGNORE_CASE)

    /** Characters that often end a sentence or wrap a link but are rarely its last character. */
    private const val TRAILING_JUNK = ".,;:!?)]}>'\"”’»"

    /**
     * The http(s) URLs in [text], in order, e.g. from a share like "Look at this https://…".
     * Trailing punctuation is trimmed, except a ')' that closes a '(' inside the URL.
     */
    fun extractUrls(text: String): List<String> =
        URL_REGEX.findAll(text).map { trimTrailing(it.value) }.filter { it.length > "https://".length }.distinct().toList()

    private fun trimTrailing(url: String): String {
        var end = url.length
        while (end > 0 && url[end - 1] in TRAILING_JUNK) {
            if (url[end - 1] == ')' && url.take(end).count { it == '(' } >= url.take(end).count { it == ')' }) break
            end--
        }
        return url.substring(0, end)
    }

    /**
     * URLs to try for [url], best first. Known image CDNs serve resized copies at URLs that can
     * be rewritten to the original upload; if that guess fails, the caller falls back to [url],
     * which is always last.
     */
    fun candidates(url: String): List<String> = (listOfNotNull(originalOf(url)) + url).distinct()

    /** The full-size original for a known thumbnail URL, or null if [url] isn't one. */
    fun originalOf(url: String): String? {
        val uri = try { URI(url) } catch (e: Exception) { return null }
        val host = uri.host?.lowercase() ?: return null
        val path = uri.rawPath ?: return null
        return when {
            // https://pbs.twimg.com/media/ID?format=jpg&name=small  or  /media/ID.jpg:large
            host == "pbs.twimg.com" && path.startsWith("/media/") -> {
                val base = path.substringBefore(':')
                val params = queryParams(uri.rawQuery).filterKeys { it != "name" }.toMutableMap()
                val dot = base.lastIndexOf('.')
                val id = if (dot > "/media/".length) base.substring(0, dot) else base
                if (dot > "/media/".length && "format" !in params) params["format"] = base.substring(dot + 1)
                params["name"] = "orig"
                "https://pbs.twimg.com$id?" + params.entries.joinToString("&") { "${it.key}=${it.value}" }
            }
            // https://i.pinimg.com/236x/ab/cd/ef/hash.jpg -> /originals/ab/cd/ef/hash.jpg
            host == "i.pinimg.com" -> {
                val m = Regex("""^/(\d+x\d*|\d+x)/(.+)$""").find(path) ?: return null
                "https://i.pinimg.com/originals/${m.groupValues[2]}"
            }
            // https://preview.redd.it/name.jpg?width=640&... -> https://i.redd.it/name.jpg
            host == "preview.redd.it" -> "https://i.redd.it$path"
            // https://upload.wikimedia.org/wikipedia/commons/thumb/a/ab/File.jpg/800px-File.jpg
            // (Wikipedia pages now point og:image at the same path on thumb.wikimedia.org.)
            (host == "upload.wikimedia.org" || host == "thumb.wikimedia.org") && "/thumb/" in path -> {
                val m = Regex("""^(/[^/]+/[^/]+)/thumb/(.+)/[^/]+$""").find(path) ?: return null
                "https://upload.wikimedia.org${m.groupValues[1]}/${m.groupValues[2]}"
            }
            // https://cdna.artstation.com/p/assets/images/images/…/large/x.jpg?123 -> /4k/
            host.endsWith(".artstation.com") && "/assets/images/images/" in path -> {
                val m = Regex("""/(small|smaller_square|medium|large|micro_square)/""").find(path) ?: return null
                "${uri.scheme}://$host${path.replaceRange(m.range, "/4k/")}" + (uri.rawQuery?.let { "?$it" } ?: "")
            }
            // https://media.discordapp.net/attachments/…?ex=…&width=400&height=300
            host == "media.discordapp.net" || host == "cdn.discordapp.com" -> {
                val params = queryParams(uri.rawQuery)
                if ("width" !in params && "height" !in params) return null
                val kept = params.filterKeys { it != "width" && it != "height" && it != "format" && it != "quality" }
                "https://$host$path" + if (kept.isEmpty()) "" else "?" + kept.entries.joinToString("&") { "${it.key}=${it.value}" }
            }
            else -> null
        }
    }

    private fun queryParams(rawQuery: String?): Map<String, String> =
        rawQuery?.split('&')?.filter { it.isNotEmpty() }?.associate {
            it.substringBefore('=') to it.substringAfter('=', "")
        }?.let { LinkedHashMap(it) } ?: LinkedHashMap()

    private val META_TAG = Regex("""<meta\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val LINK_TAG = Regex("""<link\b[^>]*>""", RegexOption.IGNORE_CASE)
    private fun attr(tag: String, name: String): String? =
        Regex("""\b$name\s*=\s*(["'])(.*?)\1""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(tag)?.groupValues?.get(2)

    /**
     * The preview image a web page declares (og:image, then twitter:image, then
     * `<link rel="image_src">`), resolved against [pageUrl]. Null if the page declares none.
     */
    fun findPageImage(html: String, pageUrl: String): String? {
        val metas = META_TAG.findAll(html).map { it.value }.toList()
        fun meta(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
            metas.firstOrNull {
                (attr(it, "property") ?: attr(it, "name")).equals(key, ignoreCase = true)
            }?.let { attr(it, "content") }?.takeIf { it.isNotBlank() }
        }
        val found = meta("og:image:secure_url", "og:image:url", "og:image", "twitter:image", "twitter:image:src")
            ?: LINK_TAG.findAll(html).map { it.value }
                .firstOrNull { attr(it, "rel").equals("image_src", ignoreCase = true) }
                ?.let { attr(it, "href") }
            ?: return null
        val unescaped = found.replace("&amp;", "&").replace("&#x2F;", "/").replace("&#47;", "/").trim()
        return try { URI(pageUrl).resolve(unescaped.replace(" ", "%20")).toString() } catch (e: Exception) { null }
    }
}
