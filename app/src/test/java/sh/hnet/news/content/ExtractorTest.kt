package sh.hnet.news.content

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtractorTest {
    private val url = "https://site.example/news/article-1"
    private val sentence = "The committee met on Tuesday, reviewed the draft, and agreed, after a long discussion, to publish it next month. "

    private fun page(article: String, head: String = "") = """
        <!DOCTYPE html><html><head><title>Article – Site</title>$head</head><body>
        <header class="masthead"><a href="/">Site</a><nav><ul><li><a href="/a">World</a></li><li><a href="/b">Business</a></li></ul></nav></header>
        <div class="layout">
          <div class="main-column">$article</div>
          <aside class="sidebar"><h3>Most read</h3><ul><li><a href="/1">One long headline about something that happened today</a></li><li><a href="/2">Another long headline about something else entirely</a></li></ul></aside>
        </div>
        <div class="comments"><p>${sentence.repeat(3)}</p><p>${sentence.repeat(3)}</p></div>
        <footer><p>Copyright, terms, privacy, and a long legal sentence that goes on, and on, and on.</p></footer>
        <script>var tracking = "${sentence}";</script>
        </body></html>
    """.trimIndent()

    @Test
    fun `the article is found among the page's furniture`() {
        val extracted = Extractor.extract(
            page(
                """
                <article class="post">
                  <h1>Article</h1>
                  <div class="share-buttons"><a href="#">Share</a> <a href="#">Tweet</a></div>
                  <div class="article-body">
                    <p>First. ${sentence.repeat(2)}</p>
                    <figure><img src="/img/lead.jpg"><figcaption>The committee</figcaption></figure>
                    <p>Second. ${sentence.repeat(2)}</p>
                    <h2>Background</h2>
                    <p>Third. ${sentence.repeat(2)}</p>
                    <div class="related-articles"><ul><li><a href="/r1">Related story one, with a long title</a></li><li><a href="/r2">Related story two, with a long title</a></li></ul></div>
                    <p>Last. ${sentence}</p>
                  </div>
                </article>
                """,
                head = """<meta property="og:image" content="https://cdn.example/og.jpg">""",
            ),
            url,
        )
        assertNotNull(extracted)
        val text = Blocks.text(extracted!!.blocks)
        assertTrue(text.startsWith("First."))
        assertTrue("Last." in text)
        assertTrue("Background" in text)
        assertFalse("Most read" in text)
        assertFalse("Related story" in text)
        assertFalse("Share" in text)
        assertFalse("Copyright" in text)
        assertEquals(listOf("https://site.example/img/lead.jpg"), Blocks.images(extracted.blocks).map { it.url })
        assertEquals("https://cdn.example/og.jpg", extracted.leadImage)
        assertTrue(extracted.blocks.any { it is Block.Heading })
    }

    @Test
    fun `an advertisement inside the article goes with its images`() {
        val extracted = Extractor.extract(
            page(
                """
                <article class="post">
                  <div class="article-body">
                    <p>First. ${sentence.repeat(3)}</p>
                    <div id="commercialBreakFallback" class="fallback"><a href="https://ads.example/offer" rel="nofollow"><picture><img data-src="https://cdn.example/offer.png" width="320" height="370"></picture></a></div>
                    <p>Last. ${sentence.repeat(3)}</p>
                  </div>
                </article>
                """,
            ),
            url,
        )
        assertNotNull(extracted)
        assertTrue(Blocks.images(extracted!!.blocks).isEmpty())
    }

    @Test
    fun `teasers of other pages, advertising labels and the line of dates go, the article's own picture stays`() {
        val extracted = Extractor.extract(
            page(
                """
                <article class="post">
                  <div class="article-body">
                    <p class="article--meta">Updated: 13.11.2026 19:48</p>
                    <p>First. ${sentence.repeat(3)}</p>
                    <div class="contentBodySectionAdvert"><div class="label" style="opacity: 0">Advertisement</div><div class="slot"></div></div>
                    <div class="content--excerpt">
                      <p class="subtitle">Read more</p>
                      <a href="/other-story"><picture><img src="/img/teaser.jpg" width="384" height="240"></picture></a>
                      <a href="/other-story">Another story with a headline of its own</a>
                    </div>
                    <figure><a href="/img/full.jpg"><img src="/img/own.jpg"></a><figcaption>The committee, by <a href="/people/someone">a photographer of ours</a></figcaption></figure>
                    <p>Last. ${sentence.repeat(3)}</p>
                  </div>
                </article>
                """,
            ),
            url,
        )
        assertNotNull(extracted)
        val text = Blocks.text(extracted!!.blocks)
        assertFalse("Updated" in text)
        assertFalse("Advertisement" in text)
        assertFalse("Read more" in text)
        assertFalse("Another story" in text)
        assertEquals(listOf("https://site.example/img/own.jpg"), Blocks.images(extracted.blocks).map { it.url })
    }

    @Test
    fun `an article set as lines between breaks wins over the author's note in a paragraph`() {
        val extracted = Extractor.extract(
            """
            <html><body>
            <article class="full">
              <h1>Article</h1>
              <div class="author">Written by Someone on 14 November 2026.</div>
              <div class="content">First. ${sentence.repeat(2)}<br /> <br />Second. ${sentence.repeat(2)}<br /> <br />Last. ${sentence}<br /></div>
            </article>
            <div id="about-author"><div class="text"><p>Someone is the principal author of this site, and founded it, and has written, tested, measured and published more than twenty thousand articles since. ${sentence}</p></div></div>
            </body></html>
            """.trimIndent(),
            url,
        )
        assertNotNull(extracted)
        val text = Blocks.text(extracted!!.blocks)
        assertTrue(text.startsWith("First."))
        assertTrue("Last." in text)
        assertFalse("principal author" in text)
        assertEquals(3, extracted.blocks.count { it is Block.Paragraph })
    }

    @Test
    fun `headings of an article set as lines stay, the section's name before the first paragraph goes`() {
        val lines = Extractor.extract(
            """
            <html><body>
            <article class="full">
              <h1>Article</h1>
              <div class="content"><h1>Part one</h1>First. ${sentence.repeat(2)}<br /> <br />Second. ${sentence.repeat(2)}<br /> <br />Last. ${sentence}<br /></div>
            </article>
            </body></html>
            """.trimIndent(),
            url,
        )
        assertNotNull(lines)
        assertTrue("Part one" in Blocks.text(lines!!.blocks))
        val paragraphs = Extractor.extract(
            """
            <html><body>
            <article class="post">
              <h1>Opinions</h1>
              <h1>The article's own title</h1>
              <p>First. ${sentence.repeat(3)}</p>
              <h1>Part two</h1>
              <p>Last. ${sentence.repeat(3)}</p>
            </article>
            </body></html>
            """.trimIndent(),
            url,
        )
        assertNotNull(paragraphs)
        val text = Blocks.text(paragraphs!!.blocks)
        assertFalse("Opinions" in text)
        assertFalse("own title" in text)
        assertTrue("Part two" in text)
    }

    @Test
    fun `the page's picture set above the text comes with its caption, once`() {
        fun page(body: String) = """
            <html><head><meta property="og:image" content="https://www.site.example/i/h/22/123.jpg"></head><body>
            <h1>Article</h1>
            <div class="mb10"><figure class="hot"><picture><source srcset="https://cdn.site.example/i/h/27/123.jpg, https://cdn.site.example/i/h/26/123.jpg 2x"><img src="https://cdn.site.example/i/h/22/123.jpg" width="1280" height="720"></picture><figcaption>What it shows <em>Source: Someone</em>.</figcaption></figure></div>
            <div class="size-full"><div class="p-word">$body</div></div>
            </body></html>
        """.trimIndent()
        val above = Extractor.extract(page("<p>First. ${sentence.repeat(3)}</p><p>Last. ${sentence.repeat(3)}</p>"), url)
        assertNotNull(above)
        val first = above!!.blocks.first() as Block.Image
        assertEquals("https://cdn.site.example/i/h/22/123.jpg", first.url)
        assertEquals("What it shows Source: Someone.", first.caption?.text)
        // The text holds that picture itself: nothing is added
        val inside = Extractor.extract(page("""<p>First. ${sentence.repeat(3)}</p><img src="https://cdn.site.example/i/h/22/123.jpg"><p>Last. ${sentence.repeat(3)}</p>"""), url)
        assertEquals(1, Blocks.images(inside!!.blocks).size)
        assertTrue(inside.blocks.first() is Block.Paragraph)
    }

    @Test
    fun `the opening picture is not the site's logo, a lazy copy in the text, another picture of the figure, or one with a generic name`() {
        fun page(head: String, above: String, body: String) = """
            <html><head><meta property="og:image" content="$head"></head><body>
            $above
            <h1>Article</h1>
            <div class="size-full"><div class="p-word"><p>First. ${sentence.repeat(3)}</p>$body<p>Last. ${sentence.repeat(3)}</p></div></div>
            </body></html>
        """.trimIndent()
        // The site's default share image, standing in its header
        val logo = Extractor.extract(page("https://site.example/static/share.png", """<header><a href="/"><img src="/static/share.png" width="600"></a></header>""", ""), url)
        assertTrue(Blocks.images(logo!!.blocks).isEmpty())
        // The text holds the picture, loaded lazily
        val lazy = Extractor.extract(page("https://site.example/p/photo.jpg", """<figure><img src="/p/photo.jpg"></figure>""", """<img src="https://site.example/lazy.gif" data-src="/p/photo.jpg">"""), url)
        assertTrue(lazy!!.blocks.first() is Block.Paragraph)
        // A figure with a badge before the picture: the picture that matched comes, with the caption
        val badge = Extractor.extract(page("https://site.example/p/123.jpg", """<figure><img src="/i/badge.png" width="300"><img src="/p/123.jpg"><figcaption>Caption</figcaption></figure>""", ""), url)
        assertEquals("https://site.example/p/123.jpg", (badge!!.blocks.first() as Block.Image).url)
        // Pictures named alike in different directories are different pictures
        val generic = Extractor.extract(page("https://img.example/media/AAA/master/1000.jpg", """<div class="related"><img src="https://img.example/media/BBB/master/1000.jpg"></div>""", ""), url)
        assertTrue(Blocks.images(generic!!.blocks).isEmpty())
    }

    @Test
    fun `utility class names are not read as what an element is, and what is hidden in print goes`() {
        val extracted = Extractor.extract(
            """
            <html><body>
            <div class="mx-auto flex print:pt-0 top-[104px]">
              <main class="w-full lg:pr-7">
                <div class="md:hidden"><p>First. ${sentence.repeat(3)}</p></div>
                <div class="pb-5 print:hidden"><p>Related. ${sentence.repeat(3)}</p></div>
                <div class="hidden md:block"><p>Wide screens only. ${sentence.repeat(3)}</p></div>
                <p>Last. ${sentence.repeat(3)}</p>
              </main>
            </div>
            </body></html>
            """.trimIndent(),
            url,
        )
        assertNotNull(extracted)
        val text = Blocks.text(extracted!!.blocks)
        assertTrue(text.startsWith("First."))
        assertTrue("Last." in text)
        assertFalse("Related." in text)
        assertFalse("Wide screens only." in text)
    }

    @Test
    fun `the article's title goes also when it is not the page's first heading`() {
        val extracted = Extractor.extract(
            """
            <html><body>
            <h1>The Section</h1>
            <article class="post">
              <h1>Someone: A column with a title</h1>
              <div class="article-body">
                <p>First. ${sentence.repeat(3)}</p>
                <h2>Inside</h2>
                <p>Last. ${sentence.repeat(3)}</p>
              </div>
            </article>
            </body></html>
            """.trimIndent(),
            url,
            title = "Someone: A column with a title",
        )
        assertNotNull(extracted)
        val headings = extracted!!.blocks.filterIsInstance<Block.Heading>().map { it.text.text }
        assertEquals(listOf("Inside"), headings)
    }

    @Test
    fun `a short article is not widened past its own element, and its standfirst comes along`() {
        val standfirst = "What the committee decided, and why it took so long – a short summary of the whole story."
        fun page(description: String) = """
            <html><head><meta property="og:description" content="$description"></head><body>
            <div class="top"><div class="search">Search</div><div class="login">Log in</div><p>${sentence.repeat(2)}</p></div>
            <main><article>
              <div class="head"><h1>Article</h1><p class="lead">$standfirst</p></div>
              <div class="columns"><div class="col"><p>First. ${sentence.repeat(2)}</p><p>Second. ${sentence.repeat(3)}</p></div></div>
            </article></main>
            <div class="about"><p>${sentence.repeat(3)}</p></div>
            </body></html>
        """
        fun texts(description: String) = Extractor.extract(page(description), url)!!.blocks.map { Blocks.text(listOf(it)) }
        for (description in listOf(standfirst, standfirst.take(60) + "…")) {
            val texts = texts(description)
            assertEquals(3, texts.size)
            assertEquals(standfirst, texts[0])
            assertTrue(texts[1].startsWith("First."))
        }
        // A description that says something else, or what the text says itself, adds nothing
        assertEquals(2, texts("A site about committees, their meetings and everything they decide.").size)
        assertEquals(2, texts("First. $sentence").size)
    }

    @Test
    fun `a live report of several article elements is kept whole`() {
        val entries = (1..4).joinToString("") { "<article><p>Entry $it. ${sentence.repeat(3)}</p></article>" }
        for (body in listOf("<div>$entries</div>", "<main>$entries</main>", "<article>$entries</article>")) {
            val text = Blocks.text(Extractor.extract("<html><body>$body</body></html>", url)!!.blocks)
            for (entry in 1..4) assertTrue(body.take(9) + entry, "Entry $entry." in text)
        }
    }

    @Test
    fun `comments set as article elements stay out`() {
        val comments = (1..4).joinToString("") { "<li><article class=\"comment-body\"><p>Comment $it. ${sentence.repeat(2)}</p></article></li>" }
        val text = Blocks.text(Extractor.extract("<html><body><div><article><div><p>First. ${sentence.repeat(4)}</p></div></article><ol>$comments</ol></div></body></html>", url)!!.blocks)
        assertTrue("First." in text)
        assertFalse("Comment" in text)
    }

    @Test
    fun `a standfirst does not make a teaser an article`() {
        val standfirst = "What the committee decided, and why it took so long – a short summary of the whole story, from the start."
        assertNull(
            Extractor.extract(
                """<html><head><meta name="description" content="$standfirst"></head><body><div><p>$standfirst</p></div><article><div><p>${sentence.repeat(2).take(200)}</p></div></article></body></html>""",
                url,
            ),
        )
    }

    @Test
    fun `the author's note, the neighboring articles, the tags and a poll go`() {
        val extracted = Extractor.extract(
            page(
                """
                <div class="col">
                  <p>First. ${sentence.repeat(2)}</p><p>Second. ${sentence.repeat(2)}</p>
                  <div class="poll-box ankieta"><h3>What do you think?</h3><p>Tap an answer to see the results.</p></div>
                  <ul class="tagi"><li><span>committees</span></li><li><span>politics</span></li></ul>
                  <div class="auth-bio-c"><p>The author has written about committees for ten years, and about much else.</p></div>
                  <div class="S1-next-prev"><p>Next: another article, with quite a long title</p></div>
                </div>
                """,
            ),
            url,
        )
        assertEquals(2, extracted!!.blocks.size)
    }

    @Test
    fun `the opening picture may stand in the article's own header`() {
        val extracted = Extractor.extract(
            """
            <html><head><meta property="og:image" content="https://site.example/img/opening.jpg"></head><body>
            <article><header class="entry-header"><h1>Article</h1><div><img src="/img/opening.jpg?w=800"></div></header>
            <div class="entry-content"><p>First. ${sentence.repeat(2)}</p><p>Second. ${sentence.repeat(2)}</p></div></article>
            </body></html>
            """,
            url,
        )
        assertEquals(listOf("https://site.example/img/opening.jpg?w=800"), Blocks.images(extracted!!.blocks).map { it.url })
    }

    @Test
    fun `a page without article markup is cut by its paragraphs`() {
        val extracted = Extractor.extract(page("""<div id="tresc"><p>Pierwszy. ${sentence.repeat(2)}</p><p>Drugi. ${sentence.repeat(2)}</p><p>Trzeci. ${sentence.repeat(2)}</p></div>"""), url)
        val text = Blocks.text(extracted!!.blocks)
        assertTrue(text.startsWith("Pierwszy."))
        assertFalse("Most read" in text)
    }

    @Test
    fun `a page built by scripts gives its structured data`() {
        val body = "Opening paragraph. ${sentence.repeat(2)}\n\nClosing paragraph. ${sentence.repeat(2)}".replace("\n", "\\n")
        val extracted = Extractor.extract(
            """<html><head><script type="application/ld+json">{"@context":"https://schema.org","@graph":[{"@type":"NewsArticle","headline":"H","articleBody":"$body"}]}</script></head><body><div id="root"></div></body></html>""",
            url,
        )
        assertEquals(2, extracted!!.blocks.size)
        assertTrue((extracted.blocks[0] as Block.Paragraph).text.text.startsWith("Opening paragraph."))
    }

    @Test
    fun `too little text is a failure`() {
        assertNull(Extractor.extract(page("""<article><h1>Article</h1><p>Subscribe to read the rest of this story.</p></article>"""), url))
        assertNull(Extractor.extract("<html><body><div id=\"app\"></div></body></html>", url))
        assertNull(Extractor.extract("", url))
    }
}
