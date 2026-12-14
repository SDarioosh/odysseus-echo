package com.msp1974.vacompanion.odysseus.music

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Group mute, per-speaker volume and adding speakers, end to end through HaMusicBackend against
 * [FakeMusicAssistant] (Home Assistant's Music Assistant integration as it behaves). The mute
 * button sends !state.muted (VolumeBar): the first test is the reported bug (the icon stayed
 * unmuted and a second press muted again).
 */
class GroupSpeakersTest {
    private val ha = FakeHaApi()
    private val ma = FakeMusicAssistant(ha)
    @Volatile private var locked = false
    private val backend = HaMusicBackend(ha, { null }, { null }, isLocked = { locked })

    private val group = "media_player.downstairs"
    private val kitchen = "media_player.kitchen"
    private val lounge = "media_player.lounge"
    private val office = "media_player.office"

    private fun groupPlayer() {
        ma.player(group, "Downstairs", type = "group", members = listOf(kitchen, lounge))
        ma.player(kitchen, "Kitchen")
        ma.player(lounge, "Lounge")
    }

    private suspend fun shown(id: String) = withTimeout(5_000) { backend.player(id).first() }

    private suspend fun pressMute(id: String) = backend.control(id, Control.MUTE, !shown(id).muted)

    @Test
    fun aGroupPlayersMuteShowsAndUnmutes() = runBlocking {
        ma.player(group, "Downstairs", type = "group", members = listOf(kitchen, lounge))
        ma.player(kitchen, "Kitchen")
        ma.player(lounge, "Lounge")
        assertFalse(shown(group).muted)

        pressMute(group)
        assertTrue(ma.muted(kitchen) && ma.muted(lounge))
        assertFalse("HA keeps the group player's own mute", ma.muted(group))
        assertTrue("the icon shows muted", shown(group).muted)

        pressMute(group)
        assertFalse(ma.muted(kitchen) || ma.muted(lounge))
        assertFalse(shown(group).muted)
    }

    @Test
    fun theIconFollowsTheMembersLive() = runBlocking {
        groupPlayer()
        val seen = launch {
            val states = withTimeout(5_000) { backend.player(group).take(2).toList() }
            assertEquals(listOf(false, true), states.map { it.muted })
        }
        kotlinx.coroutines.delay(200)
        backend.control(group, Control.MUTE, true)
        seen.join()
    }

    @Test
    fun aSyncGroupMutesAsAWhole() = runBlocking {
        // Rooms grouped on the Rooms tab: the leader is first in every player's group_members.
        ma.player(kitchen, "Kitchen", members = listOf(kitchen, lounge))
        ma.player(lounge, "Lounge", members = listOf(kitchen, lounge))
        pressMute(kitchen)
        assertTrue(ma.muted(kitchen) && ma.muted(lounge))
        assertTrue(shown(kitchen).muted)
        // A member of the group mutes only itself.
        pressMute(lounge)
        assertFalse(ma.muted(lounge))
        assertTrue(ma.muted(kitchen))
        assertFalse("not all of the group is muted", shown(kitchen).muted)
        pressMute(kitchen)
        assertTrue(ma.muted(kitchen) && ma.muted(lounge))
    }

    @Test
    fun offAndMuteLessPlayersDontCount() = runBlocking {
        ma.player(group, "Downstairs", type = "group", members = listOf(kitchen, lounge, office))
        ma.player(kitchen, "Kitchen")
        ma.player(lounge, "Lounge", state = "off")
        ma.player(office, "Office", features = FakeMusicAssistant.ALL and 8L.inv())
        pressMute(group)
        assertTrue(ma.muted(kitchen))
        assertFalse(ma.muted(lounge))
        assertFalse(ma.muted(office))
        assertTrue(shown(group).muted)
        assertEquals(
            listOf(kitchen),
            ha.calls.filter { it.service == "volume_mute" }.map { it.data["entity_id"].toString().trim('"') },
        )
    }

    @Test
    fun aLonePlayerMutesItself() = runBlocking {
        ma.player(office, "Office")
        pressMute(office)
        assertTrue(ma.muted(office))
        assertTrue(shown(office).muted)
        pressMute(office)
        assertFalse(ma.muted(office))
    }

    @Test
    fun aSpeakerIsSetOnItsOwn() = runBlocking {
        groupPlayer()
        backend.speakerControl(lounge, Control.VOLUME, 0.2)
        assertEquals(0.2, ma.volume(lounge)!!, 1e-9)
        assertEquals(0.5, ma.volume(kitchen)!!, 1e-9)
        // One player of the group muted on its own; the group isn't muted.
        backend.speakerControl(kitchen, Control.MUTE, true)
        assertTrue(ma.muted(kitchen))
        assertFalse(ma.muted(lounge))
        assertTrue(withTimeout(5_000) { backend.speaker(kitchen).first() }.muted)
        assertFalse(shown(group).muted)
    }

    @Test
    fun addingASpeakerJoinsTheGroupAndTheMuteFollows() = runBlocking {
        ma.player(kitchen, "Kitchen")
        ma.player(office, "Office")
        val states = mutableListOf<PlayerState>()
        val watching = launch { backend.player(kitchen).collect { states += it } }
        kotlinx.coroutines.delay(200)
        backend.group(kitchen, listOf(office))
        assertEquals(listOf(kitchen, office), ma.members(kitchen))
        kotlinx.coroutines.delay(200)
        // The leader's watch now takes in the office: muting the office alone isn't the group muted.
        backend.speakerControl(office, Control.MUTE, true)
        kotlinx.coroutines.delay(200)
        assertFalse(states.last().muted)
        backend.speakerControl(kitchen, Control.MUTE, true)
        withTimeout(5_000) { while (!states.last().muted) kotlinx.coroutines.delay(10) }
        assertTrue(ha.watched.any { it == setOf(kitchen, office) })
        watching.cancel()

        backend.ungroup(office)
        assertEquals(emptyList<String>(), ma.members(kitchen))
    }

    @Test
    fun speakerControlsRespectLockMode() = runBlocking {
        groupPlayer()
        locked = true
        for (call in listOf<suspend () -> Unit>(
            { backend.speakerControl(kitchen, Control.VOLUME, 0.1) },
            { backend.control(group, Control.MUTE, true) },
            { backend.group(kitchen, listOf(office)) },
        )) {
            try {
                call()
                fail("expected MusicLocked")
            } catch (_: MusicLocked) {
            }
        }
        assertTrue(ha.calls.isEmpty())
    }

    @Test
    fun oneSpeakerFailingStillMutesTheRest() = runBlocking {
        groupPlayer()
        val inner = ha.onCall
        ha.onCall = { c ->
            if (c.data["entity_id"].toString().trim('"') == kitchen) throw IllegalStateException("Kitchen offline")
            inner(c)
        }
        try {
            backend.control(group, Control.MUTE, true)
            fail("expected the kitchen's failure")
        } catch (e: IllegalStateException) {
            assertEquals("Kitchen offline", e.message)
        }
        assertTrue(ma.muted(lounge))
    }
}
