package com.msp1974.vacompanion.odysseus.home.music

import com.msp1974.vacompanion.odysseus.music.Control
import com.msp1974.vacompanion.odysseus.music.PlayerState
import com.msp1974.vacompanion.odysseus.music.Repeat
import com.msp1974.vacompanion.odysseus.music.Room
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakersRulesTest {
    private fun room(id: String, group: Boolean = false, members: List<String> = emptyList(), available: Boolean = true, ma: Boolean = true) =
        Room("media_player.$id", id.replaceFirstChar { it.uppercase() }, null, false, group, members.map { "media_player.$it" }, available, ma)

    private fun state(group: Boolean = true) = PlayerState(
        "Song", "Band", null, null, null, true, null, null, 0L, false, Repeat.OFF, 0.5f, false,
        if (group) setOf(Control.VOLUME, Control.MUTE, Control.GROUP) else setOf(Control.VOLUME, Control.MUTE),
    )

    private val downstairs = room("downstairs", group = true, members = listOf("kitchen", "lounge"))
    private val kitchen = room("kitchen")
    private val lounge = room("lounge")
    private val office = room("office")
    private val porch = room("porch", available = false)
    private val tv = room("tv", ma = false)
    private val all = listOf(downstairs, kitchen, lounge, office, porch, tv)
    private val everyone: (String) -> PlayerState? = { state() }

    private fun ids(rooms: List<Room>) = rooms.map { it.entityId.removePrefix("media_player.") }

    @Test
    fun aGroupPlayersSpeakers() {
        val s = SpeakersRules.speakers(downstairs, all, everyone)
        assertEquals(listOf("kitchen", "lounge"), ids(s.players))
        assertEquals("media_player.downstairs", s.lead)
        // A group player's players are never taken out here.
        assertTrue(s.removable.isEmpty())
        assertEquals(listOf("office"), ids(SpeakersRules.addable(s, all, everyone)))
        assertTrue(SpeakersRules.show(s, SpeakersRules.addable(s, all, everyone)))
        // A group player that takes no new players: nothing to add.
        val fixed = SpeakersRules.speakers(downstairs, all) { if (it == downstairs.entityId) state(group = false) else state() }
        assertNull(fixed.lead)
        assertEquals(emptyList<Room>(), SpeakersRules.addable(fixed, all, everyone))
    }

    @Test
    fun aSyncGroupsSpeakers() {
        val leader = room("kitchen", members = listOf("kitchen", "lounge"))
        val member = room("lounge", members = listOf("kitchen", "lounge"))
        val rooms = listOf(leader, member, office, tv)
        for (r in listOf(leader, member)) {
            val s = SpeakersRules.speakers(r, rooms, everyone)
            assertEquals(listOf("kitchen", "lounge"), ids(s.players))
            assertEquals("media_player.kitchen", s.lead)
            assertEquals(setOf("media_player.lounge"), s.removable)
            assertEquals(listOf("office"), ids(SpeakersRules.addable(s, rooms, everyone)))
        }
    }

    @Test
    fun aLonePlayer() {
        val s = SpeakersRules.speakers(office, all, everyone)
        assertEquals(listOf("office"), ids(s.players))
        assertEquals("media_player.office", s.lead)
        // Group players, unavailable rooms and players that aren't MA's can't be added.
        assertEquals(listOf("kitchen", "lounge"), ids(SpeakersRules.addable(s, all, everyone)))
        assertTrue(SpeakersRules.show(s, SpeakersRules.addable(s, all, everyone)))
        // Nothing else to group with: no menu.
        val alone = SpeakersRules.speakers(office, listOf(office, tv), everyone)
        assertFalse(SpeakersRules.show(alone, SpeakersRules.addable(alone, listOf(office, tv), everyone)))
        // Its state not known yet, or it takes no grouping: nothing to add.
        assertNull(SpeakersRules.speakers(office, all) { null }.lead)
        assertNull(SpeakersRules.speakers(office, all) { state(group = false) }.lead)
    }

    @Test
    fun notMusicAssistant() {
        val s = SpeakersRules.speakers(tv, all, everyone)
        assertTrue(s.players.isEmpty())
        assertNull(s.lead)
        assertFalse(SpeakersRules.show(s, SpeakersRules.addable(s, all, everyone)))
    }

    @Test
    fun watchesThePlayersAndCandidates() {
        val member = room("lounge", members = listOf("kitchen", "lounge"))
        val w = SpeakersRules.watched(member, listOf(room("kitchen", members = listOf("kitchen", "lounge")), member, office, porch, tv, downstairs))
        assertEquals(listOf("kitchen", "lounge", "office"), w.map { it.removePrefix("media_player.") })
    }
}
