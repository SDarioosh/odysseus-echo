package com.msp1974.vacompanion.odysseus.home.music

import com.msp1974.vacompanion.odysseus.music.MediaItem
import com.msp1974.vacompanion.odysseus.music.MediaKind
import com.msp1974.vacompanion.odysseus.music.PlayerState
import com.msp1974.vacompanion.odysseus.music.QueueEntry
import com.msp1974.vacompanion.odysseus.music.QueuePage
import com.msp1974.vacompanion.odysseus.music.QueueSummary
import com.msp1974.vacompanion.odysseus.music.Repeat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueRulesTest {
    private fun track(n: Int, name: String = "Song $n") = MediaItem("library://track/$n", MediaKind.TRACK, name, "Ann Example", null)

    private fun playing(title: String?, contentId: String? = null, repeat: Repeat = Repeat.OFF) = PlayerState(
        title, "Ann Example", null, null, null, true, 200.0, 1.0, 0L, false, repeat, 0.4f, false, emptySet(),
        contentId = contentId,
    )

    @Test
    fun matchesWhatPlays() {
        assertTrue(QueueRules.isPlaying(track(2), playing("Song 2", "library://track/2")))
        // The uri decides when both have one: the same title on another track isn't it.
        assertFalse(QueueRules.isPlaying(track(3, "Song 2"), playing("Song 2", "library://track/2")))
        // Without a content id (or a stream address), the title; an MA name may add its version.
        assertTrue(QueueRules.isPlaying(track(2), playing(" song  2 ")))
        assertTrue(QueueRules.isPlaying(track(2, "Song 2 (Live)"), playing("Song 2", "http://stream/x.flac")))
        assertFalse(QueueRules.isPlaying(track(2), playing("Song 22")))
        assertFalse(QueueRules.isPlaying(track(2), playing(null)))
        assertFalse(QueueRules.isPlaying(null, playing("Song 2")))
    }

    /** The reported bug: next was pressed, the player plays Song 2, MA's queue still has Song 1 current. */
    @Test
    fun aQueueBehindThePlayerDoesntNameTheSongPlayingAsNext() {
        val behind = QueueSummary(track(1), track(2), 10, currentIndex = 0)
        val state = playing("Song 2", "library://track/2")
        assertTrue(QueueRules.behind(behind, state))
        val shown = QueueRules.shown(behind, state)
        assertNull(NowPlayingRules.nextLine(shown))
        assertEquals("10 in the queue", NowPlayingRules.countLine(shown))

        // Caught up: Song 3 is next.
        val caughtUp = QueueSummary(track(2), track(3), 10, currentIndex = 1)
        assertFalse(QueueRules.behind(caughtUp, state))
        assertSame(caughtUp, QueueRules.shown(caughtUp, state))
        assertEquals("Next: Song 3 — Ann Example", NowPlayingRules.nextLine(QueueRules.shown(caughtUp, state)))
    }

    @Test
    fun theSameSongAgainIsntBehind() {
        // Repeat one, or the same song twice in a row: current and next are both the song playing.
        assertFalse(QueueRules.behind(QueueSummary(track(2), track(2), 3), playing("Song 2", "library://track/2", Repeat.ONE)))
        assertFalse(QueueRules.behind(QueueSummary(track(2), track(2), 3), playing("Song 2", "library://track/2")))
        assertFalse(QueueRules.behind(null, playing("Song 2")))
        assertFalse(QueueRules.behind(QueueSummary(track(1), track(2), 3), null))
    }

    private fun page(offset: Int, vararg n: Int, total: Int = 10, current: Int? = offset) =
        QueuePage(n.map { QueueEntry("q$it", track(it)) }, offset, total, current)

    @Test
    fun upcomingItems() {
        assertEquals(3, QueueRules.firstOffset(QueueSummary(track(4), track(5), 10, currentIndex = 3)))
        assertEquals(0, QueueRules.firstOffset(QueueSummary(null, null, 0)))
        assertEquals(0, QueueRules.firstOffset(null))
        // From the current index: what follows the song playing.
        assertEquals(listOf("q5", "q6"), QueueRules.upcoming(page(3, 4, 5, 6), playing("Song 4", "library://track/4")).map { it.id })
        // The queue's index one behind: the song playing is the page's second item.
        assertEquals(listOf("q6"), QueueRules.upcoming(page(3, 4, 5, 6), playing("Song 5", "library://track/5")).map { it.id })
        // The song playing isn't on the page (a stream, unknown): after the current item.
        assertEquals(listOf("q5", "q6"), QueueRules.upcoming(page(3, 4, 5, 6), playing("Something else")).map { it.id })
        // Repeat one: after the current item, even where the song comes again.
        assertEquals(listOf("q4", "q5"), QueueRules.upcoming(page(3, 4, 4, 5), playing("Song 4", "library://track/4", Repeat.ONE)).map { it.id })
        assertEquals(emptyList<QueueEntry>(), QueueRules.upcoming(page(0), playing("Song 1")))
    }

    @Test
    fun pagesAndCounts() {
        assertEquals(5, QueueRules.nextOffset(page(3, 4, 5), asked = 2))
        assertNull(QueueRules.nextOffset(page(3, 4, 5), asked = 50))
        assertNull(QueueRules.nextOffset(page(8, 9, 10, total = 10), asked = 2))
        assertEquals("6 songs up next", QueueRules.upNextCount(QueueSummary(track(4), track(5), 10, currentIndex = 3), 2))
        assertEquals("1 song up next", QueueRules.upNextCount(QueueSummary(track(9), track(10), 10, currentIndex = 8), 1))
        assertNull(QueueRules.upNextCount(QueueSummary(track(10), null, 10, currentIndex = 9), 0))
        assertEquals("2 songs up next", QueueRules.upNextCount(null, 2))
    }
}
