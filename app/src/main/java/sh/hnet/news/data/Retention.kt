package sh.hnet.news.data

/**
 * Which of a feed's articles stay (SPEC §13.1): those younger than its period and, whatever their
 * age, its [ALWAYS_KEPT] newest – a feed that posts rarely is never empty for that alone.
 */
object Retention {
    const val ALWAYS_KEPT = 10
    private const val DAY_MS = 24 * 60 * 60 * 1000L

    /** An article by what its feed knows it by, and its date. */
    class Dated(val guid: String, val published: Long)

    /**
     * The guids of the articles kept for [days] days (0: no limit). [articles] are all of the feed's,
     * the removed ones too: clearing them by hand must not make older ones the newest. Of articles
     * with one date (a feed that gives none) the first in the list are the newer, as in a feed.
     */
    fun kept(now: Long, days: Int, articles: List<Dated>): Set<String> {
        if (days <= 0) return articles.mapTo(HashSet()) { it.guid }
        val oldest = now - days * DAY_MS
        val kept = articles.filter { it.published >= oldest }.mapTo(HashSet()) { it.guid }
        articles.sortedByDescending { it.published }.take(ALWAYS_KEPT).mapTo(kept) { it.guid }
        return kept
    }
}
