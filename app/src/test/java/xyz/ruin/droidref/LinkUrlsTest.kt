package xyz.ruin.droidref

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinkUrlsTest {
    @Test
    fun extractsUrlFromSharedText() {
        assertEquals(
            listOf("https://example.com/a.jpg"),
            LinkUrls.extractUrls("Look at this https://example.com/a.jpg!")
        )
        assertEquals(listOf("http://x.org/p?q=1"), LinkUrls.extractUrls("(see http://x.org/p?q=1)"))
        assertEquals(
            listOf("https://en.wikipedia.org/wiki/Foo_(bar)"),
            LinkUrls.extractUrls("https://en.wikipedia.org/wiki/Foo_(bar).")
        )
        assertEquals(emptyList<String>(), LinkUrls.extractUrls("check out this cat"))
        assertEquals(emptyList<String>(), LinkUrls.extractUrls("example.com/a.jpg"))
    }

    @Test
    fun twitterThumbnailsUpgradeToOriginal() {
        assertEquals(
            "https://pbs.twimg.com/media/ABC123?format=jpg&name=orig",
            LinkUrls.originalOf("https://pbs.twimg.com/media/ABC123?format=jpg&name=small")
        )
        assertEquals(
            "https://pbs.twimg.com/media/ABC123?format=png&name=orig",
            LinkUrls.originalOf("https://pbs.twimg.com/media/ABC123.png:large")
        )
    }

    @Test
    fun otherCdnThumbnailsUpgradeToOriginal() {
        assertEquals(
            "https://i.pinimg.com/originals/ab/cd/ef/hash.jpg",
            LinkUrls.originalOf("https://i.pinimg.com/236x/ab/cd/ef/hash.jpg")
        )
        assertEquals(
            "https://i.redd.it/abc123.jpeg",
            LinkUrls.originalOf("https://preview.redd.it/abc123.jpeg?width=640&crop=smart&auto=webp&s=x")
        )
        assertEquals(
            "https://upload.wikimedia.org/wikipedia/commons/a/ab/Some_File.jpg",
            LinkUrls.originalOf("https://upload.wikimedia.org/wikipedia/commons/thumb/a/ab/Some_File.jpg/800px-Some_File.jpg")
        )
        assertEquals(
            "https://upload.wikimedia.org/wikipedia/commons/e/ec/Mona_Lisa.jpg",
            LinkUrls.originalOf("https://thumb.wikimedia.org/wikipedia/commons/thumb/e/ec/Mona_Lisa.jpg/960px-Mona_Lisa.jpg?utm_source=x")
        )
        assertEquals(
            "https://cdna.artstation.com/p/assets/images/images/012/345/678/4k/name.jpg?1500000000",
            LinkUrls.originalOf("https://cdna.artstation.com/p/assets/images/images/012/345/678/large/name.jpg?1500000000")
        )
        assertEquals(
            "https://cdn.discordapp.com/attachments/1/2/a.png?ex=1&is=2&hm=3",
            LinkUrls.originalOf("https://media.discordapp.net/attachments/1/2/a.png?ex=1&is=2&hm=3&width=400&height=300")
                ?.replace("media.discordapp.net", "cdn.discordapp.com")
        )
    }

    @Test
    fun unknownUrlsAreTriedAsIs() {
        assertNull(LinkUrls.originalOf("https://example.com/a.jpg"))
        assertNull(LinkUrls.originalOf("https://upload.wikimedia.org/wikipedia/commons/a/ab/Some_File.jpg"))
        assertEquals(listOf("https://example.com/a.jpg"), LinkUrls.candidates("https://example.com/a.jpg"))
        val pin = "https://i.pinimg.com/736x/aa/bb/cc/h.jpg"
        assertEquals(listOf("https://i.pinimg.com/originals/aa/bb/cc/h.jpg", pin), LinkUrls.candidates(pin))
    }

    @Test
    fun findsPagePreviewImage() {
        val html = """
            <html><head>
            <meta name="twitter:image" content="https://cdn.example.com/tw.jpg">
            <meta content="/img/full.jpg?a=1&amp;b=2" property="og:image" />
            </head></html>
        """.trimIndent()
        assertEquals("https://example.com/img/full.jpg?a=1&b=2", LinkUrls.findPageImage(html, "https://example.com/post/1"))

        val linkOnly = """<link rel="image_src" href="https://example.com/i.png">"""
        assertEquals("https://example.com/i.png", LinkUrls.findPageImage(linkOnly, "https://example.com/"))

        assertNull(LinkUrls.findPageImage("<html><title>none</title></html>", "https://example.com/"))
    }
}
