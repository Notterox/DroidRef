package xyz.ruin.droidref

import timber.log.Timber
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Downloads the full-size image behind a link. Blocking: call from a background thread.
 *
 * For each URL it tries the original-size variant of known image CDNs first (see
 * [LinkUrls.candidates]), then the URL itself. If the URL is a web page rather than an
 * image, it follows the page's declared preview image (og:image), which on most art and
 * social sites is the full-size picture.
 *
 * @param isImage decides whether downloaded bytes are a usable image
 */
class ImageFetcher(private val isImage: (ByteArray) -> Boolean) {
    class FetchException(message: String) : IOException(message)

    /** The image bytes and the URL they finally came from. */
    class Fetched(val bytes: ByteArray, val url: String)

    fun fetch(url: String): Fetched = fetch(url, followPage = true)

    private fun fetch(url: String, followPage: Boolean): Fetched {
        var lastError: IOException? = null
        for (candidate in LinkUrls.candidates(url)) {
            try {
                val response = get(candidate)
                if (isImage(response.body)) return Fetched(response.body, response.url)

                if (followPage && response.isHtml) {
                    val pageImage = LinkUrls.findPageImage(response.body.toString(Charsets.UTF_8), response.url)
                    if (pageImage != null) {
                        Timber.d("Page %s declares image %s", response.url, pageImage)
                        return fetch(pageImage, followPage = false)
                    }
                    throw FetchException("No image found on that page")
                }
                throw FetchException("Link is not an image")
            } catch (e: IOException) {
                Timber.w("Fetching %s failed: %s", candidate, e.message)
                lastError = e
            }
        }
        throw lastError ?: FetchException("Couldn't download image")
    }

    private class Response(val body: ByteArray, val url: String, val isHtml: Boolean)

    private fun get(url: String): Response {
        var current = URL(url)
        repeat(MAX_REDIRECTS) {
            val conn = current.openConnection() as HttpURLConnection
            try {
                conn.instanceFollowRedirects = false // Follow ourselves, so http->https redirects work too.
                conn.connectTimeout = CONNECT_TIMEOUT_MS
                conn.readTimeout = READ_TIMEOUT_MS
                conn.setRequestProperty("User-Agent", USER_AGENT)
                conn.setRequestProperty("Accept", "image/avif,image/webp,image/*,text/html;q=0.9,*/*;q=0.8")

                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location") ?: throw FetchException("Redirect without a target")
                    current = URL(current, location)
                    return@repeat
                }
                if (code !in 200..299) throw FetchException("Server answered $code")

                val type = conn.contentType.orEmpty().lowercase()
                val isHtml = "html" in type
                val limit = if (isHtml) MAX_PAGE_BYTES else MAX_IMAGE_BYTES
                val length = conn.contentLengthLong
                if (!isHtml && length > MAX_IMAGE_BYTES) throw FetchException("Image is too large (${length / (1024 * 1024)} MB)")

                val body = conn.inputStream.use { readUpTo(it, limit, truncate = isHtml) }
                return Response(body, current.toString(), isHtml)
            } finally {
                conn.disconnect()
            }
        }
        throw FetchException("Too many redirects")
    }

    companion object {
        const val MAX_IMAGE_BYTES = 64L * 1024 * 1024
        const val MAX_PAGE_BYTES = 1L * 1024 * 1024 // Meta tags sit in the page head.
        private const val MAX_REDIRECTS = 6
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"

        /** Reads [input] fully, failing past [limit] bytes, or just stopping there if [truncate]. */
        fun readUpTo(input: InputStream, limit: Long, truncate: Boolean = false): ByteArray {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (total + n > limit) {
                    if (truncate) { out.write(buffer, 0, (limit - total).toInt()); break }
                    throw FetchException("Image is too large (over ${limit / (1024 * 1024)} MB)")
                }
                out.write(buffer, 0, n)
                total += n
            }
            return out.toByteArray()
        }
    }
}
