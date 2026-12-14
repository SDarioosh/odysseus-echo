package com.msp1974.vacompanion.odysseus.home.music

// Odysseus fork: the pure rules of the Now playing tab's queue (docs/odysseus/music.md, "Now
// playing" and "Queue"): whether Music Assistant's queue summary has caught up with the player,
// and which items of a queue page are still to come. Unit-tested (QueueRulesTest).
//
// Music Assistant moves its queue's current item a moment after the player starts the next song.
// Asked in between, get_queue still names the song that just ended as current, so its "next" is
// the song now playing. The tab asks again a few times (RETRY_MS) and leaves the next line out
// while the queue is still behind.

import com.msp1974.vacompanion.odysseus.music.MediaItem
import com.msp1974.vacompanion.odysseus.music.PlayerState
import com.msp1974.vacompanion.odysseus.music.QueueEntry
import com.msp1974.vacompanion.odysseus.music.QueuePage
import com.msp1974.vacompanion.odysseus.music.QueueSummary
import com.msp1974.vacompanion.odysseus.music.Repeat

object QueueRules {
    /** Waits before each new ask while the queue is behind the player. */
    val RETRY_MS = listOf(500L, 1_000L, 2_000L, 4_000L)

    /** Items the queue view loads at a time. */
    const val PAGE = 50

    /** How many items from the queue's current index are looked at for the song playing now. */
    private const val LOOK_AHEAD = 3

    private fun norm(text: String?): String = text?.trim()?.lowercase()?.replace(Regex("\\s+"), " ").orEmpty()

    /**
     * True when [item] is what [state] plays: the same Music Assistant uri as its content id;
     * without one (or with a web address, e.g. a stream's), the same name as
     * its title (an MA name may add " (version)").
     */
    fun isPlaying(item: MediaItem?, state: PlayerState?): Boolean {
        if (item == null || state == null) return false
        val id = state.contentId?.trim().orEmpty()
        val maUri = id.contains("://") && !id.startsWith("http://") && !id.startsWith("https://")
        if (maUri && item.uri.contains("://")) return id == item.uri
        val title = norm(state.title)
        if (title.isEmpty()) return false
        val name = norm(item.name)
        return name == title || name.startsWith("$title (")
    }

    /**
     * True when [queue] lags the player: its next item is what [state] plays now and its current
     * item isn't (with repeat one the same song is rightly both). Then the next line would name
     * the song playing.
     */
    fun behind(queue: QueueSummary?, state: PlayerState?): Boolean =
        queue != null && state != null && state.repeat != Repeat.ONE &&
            isPlaying(queue.next, state) && !isPlaying(queue.current, state)

    /**
     * [queue] as the tab shows it: without its next item while it is [behind] (rather than name
     * the song playing as next).
     */
    fun shown(queue: QueueSummary?, state: PlayerState?): QueueSummary? =
        if (behind(queue, state)) queue?.copy(next = null) else queue

    /** Where the queue view's first page starts: the current item's place (0 when unknown). */
    fun firstOffset(queue: QueueSummary?): Int = queue?.currentIndex?.coerceAtLeast(0) ?: 0

    /**
     * The items of the queue view's first [page] still to come: those after the song [state]
     * plays, looked for among the first few items (the queue's current index may lag by one);
     * when it isn't there, those after the page's first item (the current one). Repeat one: the
     * page as it is after the first item.
     */
    fun upcoming(page: QueuePage, state: PlayerState?): List<QueueEntry> {
        if (page.items.isEmpty()) return emptyList()
        val at = if (state?.repeat == Repeat.ONE) -1
        else page.items.take(LOOK_AHEAD).indexOfFirst { isPlaying(it.item, state) }
        return page.items.drop(if (at >= 0) at + 1 else 1)
    }

    /** The offset of the page after [page], or null when [page] reached the queue's end. */
    fun nextOffset(page: QueuePage, asked: Int): Int? {
        val next = page.offset + page.items.size
        return if (page.items.size < asked || next >= page.total) null else next
    }

    /** "N songs up next" for the queue view's title line; null when none. */
    fun upNextCount(queue: QueueSummary?, shown: Int): String? {
        val left = queue?.let { q -> q.currentIndex?.let { q.count - it - 1 } } ?: shown
        return left.takeIf { it > 0 }?.let { if (it == 1) "1 song up next" else "$it songs up next" }
    }
}
