package com.nodownload.app.comic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class GalleryHtmlParserTest {

    @Test
    fun parsesEHentaiGalleryIndexAndPagination() {
        val html = """
            <html>
              <body>
                <table class="ptt">
                  <tr>
                    <td><a href="https://e-hentai.org/g/12345/abcdef/?p=0">1</a></td>
                    <td><a href="https://e-hentai.org/g/12345/abcdef/?p=1">2</a></td>
                    <td><a href="https://e-hentai.org/g/12345/abcdef/?p=2">3</a></td>
                  </tr>
                </table>
                <div id="gdt">
                  <div class="gdtm"><a href="https://e-hentai.org/s/aa11bb22/12345-1"><img src="t1.jpg"></a></div>
                  <div class="gdtm"><a href="https://e-hentai.org/s/cc33dd44/12345-2"><img src="t2.jpg"></a></div>
                  <div class="gdtm"><a href="https://e-hentai.org/s/ee55ff66/12345-3"><img src="t3.jpg"></a></div>
                </div>
              </body>
            </html>
        """.trimIndent()

        val parsed = GalleryHtmlParser.parseGalleryIndexPage(html, "https://e-hentai.org/g/12345/abcdef/")
        assertEquals(
            listOf(
                "https://e-hentai.org/s/aa11bb22/12345-1",
                "https://e-hentai.org/s/cc33dd44/12345-2",
                "https://e-hentai.org/s/ee55ff66/12345-3"
            ),
            parsed.viewerUrls
        )
        assertEquals(
            listOf(
                "https://e-hentai.org/g/12345/abcdef/?p=0",
                "https://e-hentai.org/g/12345/abcdef/?p=1",
                "https://e-hentai.org/g/12345/abcdef/?p=2"
            ),
            parsed.paginationUrls
        )
    }

    @Test
    fun parsesEHentaiViewerPageImageNextAndReloadToken() {
        val html = """
            <html>
              <body>
                <a id="next" href="https://e-hentai.org/s/cc33dd44/12345-2">
                  <img id="img" src="https://img.example.net/h/abc123/keystamp=1234/page1.jpg" style="width:1280px;height:1800px" />
                </a>
                <div id="i7">
                  <a href="https://e-hentai.org/fullimg.php?gid=12345&amp;page=1&amp;key=origkey">Download original 2400 x 3400 3.1 MB source</a>
                </div>
                <a id="loadfail" href="#" onclick="return nl('54321-98765')">Click here if the image fails loading</a>
              </body>
            </html>
        """.trimIndent()

        val parsed = GalleryHtmlParser.parseViewerPage(html, "https://e-hentai.org/s/aa11bb22/12345-1")
        assertEquals("https://img.example.net/h/abc123/keystamp=1234/page1.jpg", parsed.imageUrl)
        assertEquals("https://e-hentai.org/fullimg.php?gid=12345&page=1&key=origkey", parsed.originalImageUrl)
        assertEquals("https://e-hentai.org/s/cc33dd44/12345-2", parsed.nextPageUrl)
        assertEquals("54321-98765", parsed.reloadToken)
        assertEquals(
            "https://e-hentai.org/s/aa11bb22/12345-1?nl=54321-98765",
            GalleryHtmlParser.appendQueryParam("https://e-hentai.org/s/aa11bb22/12345-1", "nl", "54321-98765")
        )
    }

    @Test
    fun parsesGenericThumbnailGalleryAndSingleViewer() {
        val indexHtml = """
            <html><body>
              <div class="thumb-container"><a href="/g/999/1/"><img src="/t/1.jpg"></a></div>
              <div class="thumb-container"><a href="/g/999/2/"><img src="/t/2.jpg"></a></div>
              <div class="thumb-container"><a href="/g/999/3/"><img src="/t/3.jpg"></a></div>
              <a rel="next" href="/g/999/?page=2">Next</a>
            </body></html>
        """.trimIndent()
        val parsedIndex = GalleryHtmlParser.parseGalleryIndexPage(indexHtml, "https://comics.test/g/999/")
        assertEquals(
            listOf(
                "https://comics.test/g/999/1/",
                "https://comics.test/g/999/2/",
                "https://comics.test/g/999/3/"
            ),
            parsedIndex.viewerUrls
        )
        assertEquals(listOf("https://comics.test/g/999/?page=2"), parsedIndex.paginationUrls)

        val viewerHtml = """
            <html><body>
              <img class="site-logo" src="/static/logo.png" width="120" height="40">
              <a href="/g/999/2/"><img class="comic-page" data-original="https://cdn.comics.test/999/001.webp" width="1080" height="1520"></a>
            </body></html>
        """.trimIndent()
        val parsedViewer = GalleryHtmlParser.parseViewerPage(viewerHtml, "https://comics.test/g/999/1/")
        assertEquals("https://cdn.comics.test/999/001.webp", parsedViewer.imageUrl)
        assertEquals("https://comics.test/g/999/2/", parsedViewer.nextPageUrl)
        assertNull(parsedViewer.reloadToken)
    }

    @Test
    fun unescapesHtmlEntitiesAndIgnoresSelfLoopNext() {
        val html = """
            <html><body>
              <a id="next" href="https://site.test/view/5"><img id="img" src="https://cdn.site.test/img?a=1&amp;b=2"></a>
            </body></html>
        """.trimIndent()
        val parsed = GalleryHtmlParser.parseViewerPage(html, "https://site.test/view/5")
        assertNotNull(parsed.imageUrl)
        assertEquals("https://cdn.site.test/img?a=1&b=2", parsed.imageUrl)
        assertNull(parsed.nextPageUrl)
    }
}
