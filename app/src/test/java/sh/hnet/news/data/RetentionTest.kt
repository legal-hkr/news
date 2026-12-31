package sh.hnet.news.data

import org.junit.Assert.assertEquals
import org.junit.Test

class RetentionTest {
    private val day = 24 * 60 * 60 * 1000L
    private val now = 20_000 * day

    private fun kept(days: Int, ages: List<Int>): List<Int> {
        val kept = Retention.kept(now, days, ages.mapIndexed { k, age -> Retention.Dated("$k", now - age * day) })
        return ages.filterIndexed { k, _ -> "$k" in kept }
    }

    @Test
    fun `a feed that posts rarely keeps its newest whatever their age`() {
        assertEquals((1..10).map { it * 60 }, kept(30, (1..25).map { it * 60 }))
        assertEquals(listOf(400, 800), kept(30, listOf(400, 800)))
    }

    @Test
    fun `a feed that posts often keeps its whole period`() {
        assertEquals((0..30).toList(), kept(30, (0..100).toList()))
        assertEquals((0..9).toList(), kept(7, (0..100).toList()))
    }

    @Test
    fun `no limit keeps everything`() {
        assertEquals((0..2000).toList(), kept(0, (0..2000).toList()))
    }

    @Test
    fun `of articles with one date the first ten are the newest`() {
        val kept = Retention.kept(now, 30, List(200) { Retention.Dated("$it", now - 40 * day) })
        assertEquals((0..9).map { "$it" }.toSet(), kept)
    }

    @Test
    fun `the order of the dates does not matter`() {
        assertEquals((1..10).map { it * 60 }.toSet(), kept(30, (1..25).map { it * 60 }.reversed()).toSet())
    }
}
