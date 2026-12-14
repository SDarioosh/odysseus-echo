package com.msp1974.vacompanion.odysseus.home.music

// Odysseus fork: the pure rules of the Now playing tab's speakers menu (docs/odysseus/music.md,
// "Speakers"): the players of the selected room's group with their own volume, the speakers that
// can be added to what plays, and which can be taken out. Unit-tested (SpeakersRulesTest).
//
// A Music Assistant group player lists its players in group_members; a sync group (rooms grouped
// on the Rooms tab) lists its leader first on every player of the group. Adding a speaker joins it
// to the group's leader (or the group player); taking one out ungroups it. A player of an MA group
// player is never taken out from here: for a player set up as part of that group, Music Assistant
// ends the whole group's session.

import com.msp1974.vacompanion.odysseus.music.Control
import com.msp1974.vacompanion.odysseus.music.PlayerState
import com.msp1974.vacompanion.odysseus.music.Room

/** The speakers menu of a room: its group's [players], who [lead]s it (joins go there), what can be added. */
data class Speakers(
    val players: List<Room>,
    /** The room new speakers join; null when nothing can be added. */
    val lead: String?,
    /** Players that can be taken out of the group. */
    val removable: Set<String>,
)

object SpeakersRules {
    /**
     * The players [room] plays on: an MA group player's members; a sync group's players (its
     * leader first) for the leader and for each member; [room] alone otherwise. Ids [rooms]
     * doesn't list are left out. Empty for a room that isn't Music Assistant's.
     */
    fun players(room: Room, rooms: List<Room>): List<Room> {
        if (!room.musicAssistant) return emptyList()
        val ids = when {
            room.isGroup -> room.groupMembers.filter { it != room.entityId }
            RoomsRules.groupedWith(room).isNotEmpty() -> room.groupMembers
            else -> listOf(room.entityId)
        }.distinct()
        val byId = rooms.associateBy { it.entityId }
        return ids.mapNotNull { byId[it] ?: if (it == room.entityId) room else null }
    }

    /**
     * The room speakers join for [room]: an MA group player itself, a sync group's leader, or
     * [room] (a lone player, which then leads). Null when it can't take more: the leader isn't
     * listed or doesn't take GROUP ([leadState]).
     */
    fun lead(room: Room, rooms: List<Room>, leadState: (String) -> PlayerState?): String? {
        if (!room.musicAssistant || !room.available) return null
        val id = when {
            room.isGroup -> room.entityId
            RoomsRules.isMember(room) -> room.groupMembers.firstOrNull() ?: return null
            else -> room.entityId
        }
        val lead = if (id == room.entityId) room else rooms.firstOrNull { it.entityId == id } ?: return null
        val state = leadState(id) ?: return null
        return id.takeIf { lead.available && Control.GROUP in state.can }
    }

    /**
     * The speakers of [room]'s menu: its [players], the room joins go to ([lead]) and the players
     * of a sync group that can be taken out (all but the leader; none for an MA group player).
     */
    fun speakers(room: Room, rooms: List<Room>, states: (String) -> PlayerState?): Speakers {
        val players = players(room, rooms)
        val sync = !room.isGroup && RoomsRules.groupedWith(room).isNotEmpty()
        val leader = room.groupMembers.firstOrNull()
        val removable = if (!sync) emptySet() else players.map { it.entityId }.filter { it != leader }.toSet()
        return Speakers(players, lead(room, rooms, states), removable)
    }

    /**
     * The rooms that can be added to [speakers]: those that can group (RoomsRules.canGroup with
     * their [states]) and aren't already playing here; none when nothing can be added.
     */
    fun addable(speakers: Speakers, rooms: List<Room>, states: (String) -> PlayerState?): List<Room> {
        val lead = speakers.lead ?: return emptyList()
        val here = speakers.players.map { it.entityId }.toSet() + lead
        return rooms.filter { it.entityId !in here && !it.isGroup && RoomsRules.canGroup(it, states(it.entityId)) }
    }

    /** True when the menu has anything to show: two players or more, or a speaker to add. */
    fun show(speakers: Speakers, addable: List<Room>): Boolean = speakers.players.size > 1 || addable.isNotEmpty()

    /** The rooms whose state the menu needs: the players, the leader and every grouping candidate. */
    fun watched(room: Room, rooms: List<Room>): List<String> =
        (players(room, rooms).map { it.entityId } + listOfNotNull(
            if (RoomsRules.isMember(room)) room.groupMembers.firstOrNull() else room.entityId,
        ) + rooms.filter { it.musicAssistant && it.available && !it.isGroup }.map { it.entityId }).distinct()
}
