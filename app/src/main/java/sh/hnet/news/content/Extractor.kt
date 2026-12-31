package sh.hnet.news.content

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.io.ByteArrayInputStream

/** What was cut out of an article's page. */
class Extracted(val blocks: List<Block>, val leadImage: String?)

/**
 * Finds the article in its web page ("Full page", SPEC §5 of the brief). Our own take on the
 * well-known approach of scoring containers by the text of their paragraphs: what is clearly not
 * the article goes first (navigation, forms, comment and sharing boxes), then every paragraph gives
 * points to its parent and grandparent, link-heavy containers lose theirs, and the best container
 * is the article. Pages built by scripts often carry the text as structured data instead, which is
 * the fallback. Failure is null: the feed's own content is always there to show.
 */
object Extractor {
    /** Less text than this is a teaser, a paywall notice or an error page, not an article. */
    private const val MIN_TEXT = 250
    /** A shorter description names a site or a section rather than tells what an article is about. */
    private const val MIN_STANDFIRST = 40
    /** A link's text from which it reads as a teaser's headline, not a photo's credit. */
    private const val TEASER_HEADLINE = 20

    private val negative = Regex("""comment|disqus|share|sharing|social|related|sidebar|promo|advert|commercial|adsense|ad-slot|adslot|banner|badge|newsletter|subscri|cookie|consent|popup|modal|breadcrumb|pagination|pager|widget|recommend|outbrain|taboola|sponsor|paywall|toolbar|masthead|menu|navbar|footer|byline|author-box|about-author|about-the-author|auth(or)?-bio|next-prev|prev-next|\btagi\b|powio|frame-pow|ankieta|\bpoll\b|author-info|author-card|tags|print|hidden|skip-link""", RegexOption.IGNORE_CASE)
    /** Names that say "not the article" even next to a word of [keep]: advertising ("contentBodyAdvert") and the line of dates and bylines ("article-meta"). */
    private val always = Regex("""advert|adsense|ad-?slot|ad-?wrapper|\bad--|commercial|outbrain|taboola|[-_]meta\b""", RegexOption.IGNORE_CASE)
    /** Inline styles of what the page itself does not show. */
    private val unseen = Regex("""display\s*:\s*none|visibility\s*:\s*hidden|opacity\s*:\s*0(\.0+)?\s*(;|$)""", RegexOption.IGNORE_CASE)
    private val keep = Regex("""article|body|content|entry|main|post|story|text|column""", RegexOption.IGNORE_CASE)
    private val positive = Regex("""article|body|content|entry|hentry|main|page|post|text|blog|story|lead""", RegexOption.IGNORE_CASE)
    private val protectedTags = setOf("html", "body", "article", "main")

    /** @param title The article's title as its feed gives it: the reader shows it itself, so the page's copy of it is left out */
    fun extract(body: ByteArray, charset: String?, url: String, title: String? = null): Extracted? =
        extract(Jsoup.parse(ByteArrayInputStream(body), charset?.takeIf { supported(it) }, url), title)

    fun extract(html: String, url: String, title: String? = null): Extracted? = extract(Jsoup.parse(html, url), title)

    private fun extract(document: Document, known: String?): Extracted? {
        val lead = (document.selectFirst("meta[property=og:image]") ?: document.selectFirst("meta[name=twitter:image]"))?.absUrl("content")?.takeIf { it.startsWith("http", ignoreCase = true) }
        val description = (document.selectFirst("meta[property=og:description]") ?: document.selectFirst("meta[name=description]"))?.attr("content").orEmpty()
        val structured = structuredBody(document)
        // What the page may call the article: its first heading, the title it gives for sharing, and the feed's
        val titles = listOfNotNull(
            document.selectFirst("h1")?.text(),
            document.selectFirst("meta[property=og:title]")?.attr("content"),
            known,
        ).map { plain(it) }.filter { it.isNotEmpty() }.toSet()
        document.select("script, style, noscript, template, nav, aside, footer, form, button, input, select, textarea, svg, dialog, [hidden], [aria-hidden=true]").remove()
        document.body().select("[style]").filter { unseen.containsMatchIn(it.attr("style")) }.forEach { it.remove() }
        document.body().allElements.filter { it.parent() != null && unlikely(it) }.forEach { it.remove() }

        val candidate = best(document)
        var blocks = candidate?.let { clean(it, titles); HtmlBlocks.convert(it) }.orEmpty()
        if (candidate != null) blocks = opening(document, candidate, lead, blocks) + blocks
        if (candidate != null && Blocks.text(blocks).length >= MIN_TEXT) {
            // Only now: a teaser with its standfirst is still a teaser
            blocks = standfirst(document, candidate, description, blocks) + blocks
        } else {
            // Structured data: plain text, one paragraph a line
            blocks = structured?.split(Regex("""\n+"""))?.map { it.trim() }?.filter { it.isNotEmpty() }?.map { Block.Paragraph(RichText(it)) }.orEmpty()
        }
        if (Blocks.text(blocks).length < MIN_TEXT) return null
        return Extracted(blocks, lead)
    }

    /**
     * What an element is called: its class names and its id. Utility classes say how a thing looks,
     * not what it is, and their words mislead: names with a variant or a bracket ("print:pt-0",
     * "md:hidden", "top-[104px]") are left out. A bare "hidden" stays: such an element is not shown
     * on a narrow screen, whatever a wider one does with it ("hidden md:block"), and a page that has
     * one usually carries the narrow screen's version beside it.
     */
    private fun label(element: Element): String = element.classNames().filter { ':' !in it && '[' !in it }.joinToString(" ") + " " + element.id()

    /** Containers that hold an article whatever their own name says (a "paywall wrapper" around the article's body). */
    private const val ARTICLE_INSIDE = "article, main, [itemprop=articleBody], [class*=articleBody], [class*=article-body], [class*=article--content], [class*=article__body], [class*=post-content], [class*=entry-content]"

    /** Class names by which the common style libraries hide an element in print. */
    private val PRINT_BOXES = setOf("div", "section", "aside", "ul", "ol", "nav", "footer", "header")
    private val PRINT_HIDDEN = setOf("print:hidden", "d-print-none", "hidden-print", "print-hidden", "no-print", "noprint")

    private fun unlikely(element: Element): Boolean {
        if (element.normalName() in protectedTags) return false
        val label = label(element)
        // What a page hides when it is printed is not the article: related stories, share buttons, advertising. A box,
        // that is – a picture or an embed left out of print to save ink is still the article's, and so is a container
        // whose name says it holds the text
        if (element.normalName() in PRINT_BOXES && element.classNames().any { it in PRINT_HIDDEN } && !keep.containsMatchIn(label)) {
            return element.selectFirst(ARTICLE_INSIDE) == null
        }
        if (label.isBlank()) return false
        if (!always.containsMatchIn(label) && (!negative.containsMatchIn(label) || keep.containsMatchIn(label))) return false
        return element.selectFirst(ARTICLE_INSIDE) == null
    }

    /** The length of the paragraphs' text inside: what an article is made of, as opposed to menus and captions. */
    private fun paragraphText(element: Element): Int =
        element.select("p, pre, blockquote").sumOf { p -> p.ownText().length + p.children().filter { it.normalName() !in setOf("p", "pre", "blockquote") }.sumOf { it.text().length } } +
            holders(element).sumOf { lines(it).sumOf { line -> line.length } }

    /** Containers that may hold their text as lines parted by line breaks instead of paragraphs. */
    private val HOLDERS = setOf("div", "section", "article", "td", "main")

    /** What a line of text does not run through: a break ends it, a block is not part of it. */
    private val BLOCKS = setOf("p", "div", "section", "article", "main", "aside", "header", "footer", "ul", "ol", "li", "dl", "table", "figure", "pre", "blockquote", "h1", "h2", "h3", "h4", "h5", "h6", "form", "nav", "iframe", "script", "style")

    /** The containers in [root] (itself among them) that hold line breaks, directly or inside inline elements (`<div><font>…<br>…</font></div>`). */
    private fun holders(root: Element): List<Element> = root.select("br").mapNotNull { br ->
        br.parents().firstOrNull { it.normalName() in HOLDERS || it.normalName() in BLOCKS }?.takeIf { it.normalName() in HOLDERS }
    }.distinct()

    /**
     * The lines of text a container holds between its line breaks, when it is written that way: some
     * sites set a whole article as one block with `<br>` between its paragraphs and no `<p>` at all.
     * A line is what stands between two breaks, inline elements included (a link in a line does not
     * make two of it). Each line counts as a paragraph does; one line with a break after it is a lead
     * or a caption, not a text set in lines.
     */
    private fun lines(holder: Element): List<String> {
        val lines = ArrayList<String>()
        val line = StringBuilder()
        fun end() {
            line.toString().trim().takeIf { it.length >= 25 }?.let { lines += it }
            line.clear()
        }
        fun walk(node: Node) {
            when {
                node is TextNode -> line.append(node.text())
                node !is Element -> Unit
                node.normalName() == "br" -> end()
                node.normalName() in BLOCKS -> end()
                else -> node.childNodes().forEach { walk(it) }
            }
        }
        holder.childNodes().forEach { walk(it) }
        end()
        return lines.takeIf { it.size >= 2 }.orEmpty()
    }

    /** What a paragraph, or a line of text set in lines, gives its container: more for length and for commas, which running text has and menus do not. */
    private fun points(text: String): Float = 1f + text.count { it == ',' } + minOf(text.length / 100, 3)

    private fun linkDensity(element: Element): Float {
        val length = element.text().length
        if (length == 0) return 0f
        return element.select("a").sumOf { it.text().length }.toFloat() / length
    }

    private fun best(document: Document): Element? {
        val scores = HashMap<Element, Float>()
        fun base(element: Element): Float {
            var score = when (element.normalName()) {
                "article" -> 10f
                "div", "section", "main" -> 5f
                "pre", "td", "blockquote" -> 3f
                "ul", "ol", "li", "dl", "dd", "dt", "address" -> -3f
                "h1", "h2", "h3", "h4", "h5", "h6", "th", "header" -> -5f
                else -> 0f
            }
            val label = label(element)
            if (label.isNotBlank()) {
                if (positive.containsMatchIn(label)) score += 25f
                if (negative.containsMatchIn(label)) score -= 25f
            }
            return score
        }
        for (paragraph in document.select("p, pre, td, blockquote")) {
            val text = paragraph.text()
            if (text.length < 25) continue
            val points = points(text)
            val parent = paragraph.parent() ?: continue
            scores[parent] = (scores[parent] ?: base(parent)) + points
            parent.parent()?.let { grand -> scores[grand] = (scores[grand] ?: base(grand)) + points / 2 }
        }
        // Text set as lines between line breaks gives its points to the element that holds it, as paragraphs do to their parent
        for (holder in holders(document.body())) {
            for (line in lines(holder)) {
                val points = points(line)
                scores[holder] = (scores[holder] ?: base(holder)) + points
                holder.parent()?.let { parent -> scores[parent] = (scores[parent] ?: base(parent)) + points / 2 }
            }
        }
        if (scores.isEmpty()) return document.selectFirst("article") ?: document.selectFirst("main") ?: document.body()
        var top = scores.maxByOrNull { (element, score) -> score * (1 - linkDensity(element)) }?.key ?: return null
        // An article split over several containers (pages cut it for an ad or a box in the middle): an ancestor
        // holding clearly more paragraph text than the best container is the better cut. Comments, sidebars and
        // footers are gone by now, so what an ancestor adds is mostly the rest of the article.
        var held = paragraphText(top)
        var parent = top.parent().takeIf { !bounds(top) }
        while (parent != null && parent.normalName() != "html") {
            val wider = paragraphText(parent)
            // Only text widens the cut: a container that holds none more than the best one is the page around it
            if (wider > held && wider >= held * 1.2f && linkDensity(parent) < 0.35f) {
                top = parent
                held = wider
            }
            // The page itself says where its article ends: around it stand the menus and the footer
            if (bounds(parent)) break
            parent = parent.parent()
        }
        return top
    }

    /**
     * Inside the article: boxes of links (related stories, tags), leftovers by name, and the title
     * the reader shows itself. A box with pictures goes too when it is a teaser of another page: the
     * pictures are links themselves and nearly all of its text is a headline's worth of links.
     */
    private fun clean(candidate: Element, titles: Set<String>) {
        candidate.select("div, section, ul, ol, table, p").filter { element ->
            val text = element.text()
            if (element.parent() == null || text.isEmpty() || element.selectFirst("pre, blockquote") != null) return@filter false
            val links = element.select("a")
            val pictures = element.select("img, picture, figure")
            if (pictures.isNotEmpty()) {
                // The teaser's signature: its picture and its headline lead to the same page
                val headlines = links.filter { it.selectFirst("img, picture") == null && it.text().length >= TEASER_HEADLINE }.map { it.absUrl("href") }.toSet()
                return@filter linkDensity(element) > 0.6f && pictures.all { picture ->
                    picture.parents().firstOrNull { it.normalName() == "a" }?.absUrl("href")?.takeIf { it.isNotEmpty() } in headlines
                }
            }
            (linkDensity(element) > 0.6f && links.size > 1) || (element.normalName() != "p" && text.length < 25 && links.size == 1 && linkDensity(element) > 0.9f)
        }.forEach { it.remove() }
        // The title the reader shows itself: any heading that repeats it, and a top-level heading standing before the
        // article's first paragraph, which is the page's title whatever it says (a page may have another <h1> first:
        // its section's name, so the article's own is not "the first heading")
        candidate.select("h1, h2").filter { plain(it.text()) in titles }.forEach { it.remove() }
        // Only where there is such a paragraph: in text set as lines, without <p>, every <h1> would otherwise go
        val headed = candidate.select("h1, p")
        val first = headed.indexOfFirst { it.normalName() == "p" && it.text().length >= 25 }
        if (first > 0) headed.take(first).filter { it.normalName() == "h1" }.forEach { it.remove() }
        candidate.select("header").filter { it.selectFirst("p, img, figure") == null }.forEach { it.remove() }
    }

    /**
     * The article's opening picture when the page sets it above the text, outside the container cut
     * out (gry-online.pl: a figure with its caption between the title and the text). It is the picture
     * the page gives for sharing ([lead]), told by [pictureKey] (the same picture may come from another
     * host or in another size), standing before the cut in the page – not in the site's header or
     * logo, and not declared small – and only when the cut holds no copy of it, by any of the
     * addresses its images may load from. Its own caption comes with it.
     */
    private fun opening(document: Document, candidate: Element, lead: String?, blocks: List<Block>): List<Block> {
        val key = lead?.let { pictureKey(it) } ?: return emptyList()
        if (Blocks.images(blocks).any { pictureKey(it.url) == key }) return emptyList()
        if (candidate.select("img").any { image -> imageAddresses(image).any { pictureKey(it) == key } }) return emptyList()
        val order = document.body().allElements
        val start = order.indexOf(candidate)
        val image = order.subList(0, maxOf(start, 0)).firstOrNull { element ->
            element.normalName() == "img" && imageAddresses(element).any { pictureKey(it) == key } && !small(element) &&
                element.parents().none { siteHeader(it) || masthead.containsMatchIn(label(it)) }
        } ?: return emptyList()
        // The figure around it, or the picture element, or the image alone; never a box that holds the article as well
        val box = image.parents().firstOrNull { it.normalName() == "figure" }?.takeIf { it.selectFirst("p") == null && it !in candidate.parents() }
            ?: image.parent()?.takeIf { it.normalName() == "picture" }
            ?: image
        // Walked as a fragment of its own (the converter reads an element's children, and the box may be the image itself);
        // the image taken is the one that matched, not whatever else the figure holds
        val keys = imageAddresses(image).mapNotNull { pictureKey(it) }.toSet()
        return HtmlBlocks.convert(box.outerHtml(), document.location()).filterIsInstance<Block.Image>().filter { pictureKey(it.url) in keys }.take(1)
    }

    /**
     * Whether [element] is where the page says its article ends: its main part, or an article element – unless
     * other article elements hold a good part of the text too, as the entries of a live report do (readers' comments are at times article elements as well).
     */
    private fun bounds(element: Element): Boolean = when (element.normalName()) {
        "main" -> true
        "article" -> {
            val others = element.ownerDocument()!!.select("article").filter { it != element && element !in it.parents() && it !in element.parents() && "comment" !in label(it).lowercase() }
            element.parents().none { it.normalName() == "article" } && others.sumOf { paragraphText(it) } < paragraphText(element) * 0.2
        }
        else -> false
    }

    /**
     * The article's standfirst when the page sets it above the text, outside the container cut out: a
     * paragraph standing before the cut that says what the page describes itself with ([description],
     * at times cut short there) – only when the cut does not say it too.
     */
    private fun standfirst(document: Document, candidate: Element, description: String, blocks: List<Block>): List<Block> {
        val wanted = plain(description).removeSuffix("…").removeSuffix("...").trim()
        if (wanted.length < MIN_STANDFIRST || wanted in plain(Blocks.text(blocks))) return emptyList()
        val order = document.body().allElements
        val paragraph = order.subList(0, maxOf(order.indexOf(candidate), 0)).firstOrNull { element ->
            element.normalName() == "p" && plain(element.text()).startsWith(wanted) && element.parents().none { siteHeader(it) }
        } ?: return emptyList()
        return HtmlBlocks.convert(paragraph.outerHtml(), document.location()).filterIsInstance<Block.Paragraph>().take(1)
    }

    /** The site's own header; an article may have one of its own, with its opening picture. */
    private fun siteHeader(element: Element): Boolean = element.normalName() == "header" && element.closest("article") == null

    /** Names of a site's header and logo, where the picture given for sharing may stand as the site's own (a default share image). */
    private val masthead = Regex("""(^|[-_\s])(logo|brand|masthead|site-?header|navbar)""", RegexOption.IGNORE_CASE)

    /** Declared at most 200 px on a side: an icon or a badge, not an article's picture. */
    private fun small(image: Element): Boolean =
        listOf("width", "height").mapNotNull { image.attr(it).toIntOrNull() }.any { it in 1..200 }

    /** The addresses an image element may load its picture from. */
    private fun imageAddresses(image: Element): List<String> =
        listOf("src", "data-src", "data-lazy-src", "data-original").map { image.absUrl(it) }.filter { it.isNotEmpty() } +
            (listOf(image.attr("srcset"), image.attr("data-srcset")) + (image.parent()?.takeIf { it.normalName() == "picture" }?.select("source")?.map { it.attr("srcset") }.orEmpty()))
                .flatMap { set -> set.split(Regex(""",\s+""")).map { it.trim().substringBefore(' ') } }.filter { it.isNotEmpty() }

    /**
     * What makes two addresses the same picture: the path without the host and the query (a picture
     * served from another host, or resized by the query), or the picture an image service is asked
     * for in its query ("/_next/image?url=…"). The whole path, not only the file's name: services
     * that name every picture "1000.jpg" or "original.jpg" tell them apart by the directories.
     */
    private fun pictureKey(address: String): String? {
        val bare = address.substringBefore('#')
        val query = bare.substringAfter('?', "")
        query.split('&').firstOrNull { it.startsWith("url=") }?.let { inner ->
            return pictureKey(java.net.URLDecoder.decode(inner.removePrefix("url="), Charsets.UTF_8))
        }
        val path = bare.substringBefore('?').substringAfter("://").substringAfter('/', "").lowercase()
        return path.takeIf { it.isNotEmpty() && !it.endsWith('/') }
    }

    /** A title as it is compared: case and the kind of spaces aside. */
    private fun plain(text: String): String = text.replace(Regex("""[\s\u00A0]+"""), " ").trim().lowercase()

    /** `articleBody` of a schema.org article in the page's JSON-LD, if it carries one. */
    private fun structuredBody(document: Document): String? {
        for (script in document.select("script[type=application/ld+json]")) {
            val root = try {
                Json.parseToJsonElement(script.data())
            } catch (_: Exception) {
                continue
            }
            find(root)?.let { return it }
        }
        return null
    }

    private fun find(element: JsonElement): String? = when (element) {
        is JsonObject -> (element["articleBody"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.length >= MIN_TEXT }
            ?: element.values.firstNotNullOfOrNull { find(it) }
        is JsonArray -> element.firstNotNullOfOrNull { find(it) }
        else -> null
    }

    private fun supported(charset: String): Boolean = try {
        java.nio.charset.Charset.isSupported(charset)
    } catch (_: IllegalArgumentException) {
        false
    }
}
