package com.msp1974.vacompanion.odysseus.home.music

// Odysseus fork: the Now playing tab's speakers menu (docs/odysseus/music.md, "Speakers"), as
// Music Assistant's web app has it: a button beside the volume opens a vertical list of the
// group's players, each with its own mute and volume (MusicActions.speakerControl: that player
// alone), a remove button for the players of a sync group, then the speakers that can be added to
// what plays. The rules are in SpeakersRules (pure, tested). Each player's state is followed only
// while the menu is open.

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.SpeakerGroup
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.msp1974.vacompanion.odysseus.music.Control
import com.msp1974.vacompanion.odysseus.music.MusicRepository
import com.msp1974.vacompanion.odysseus.music.PlayerState
import com.msp1974.vacompanion.odysseus.music.Room
import com.msp1974.vacompanion.odysseus.player.VolumeBar

/** The menu's width: room for a name and a volume bar, phone and tablet alike. */
private val MENU_WIDTH = 320.dp

/**
 * The speakers button of [roomId] (playing [state]): shown for a Music Assistant room that plays
 * on two players or more, or that can take another speaker.
 */
@Composable
fun SpeakersButton(roomId: String?, state: PlayerState, iconSize: Dp) {
    val rooms = MusicRepository.rooms
    val room = rooms.firstOrNull { it.entityId == roomId } ?: return
    if (!room.musicAssistant) return
    val players = SpeakersRules.players(room, rooms)
    val others = rooms.any { it.entityId != room.entityId && it.musicAssistant && it.available && !it.isGroup }
    if (players.size < 2 && !(others && Control.GROUP in state.can)) return
    var open by remember(room.entityId) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Rounded.SpeakerGroup, contentDescription = "Speakers", tint = colors.onBackground, modifier = Modifier.size(iconSize))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            SpeakersList(room, rooms)
        }
    }
}

@Composable
private fun ColumnScope.SpeakersList(room: Room, rooms: List<Room>) {
    val colors = MaterialTheme.colorScheme
    // Each player's own state (not its group's), while the menu is open.
    val states = HashMap<String, PlayerState?>()
    for (id in SpeakersRules.watched(room, rooms)) {
        key(id) { states[id] = rememberSpeakerState(id) }
    }
    val speakers = SpeakersRules.speakers(room, rooms) { states[it] }
    val addable = SpeakersRules.addable(speakers, rooms) { states[it] }
    Text(
        "Speakers", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
    )
    for (player in speakers.players) {
        key(player.entityId) {
            SpeakerRow(player, states[player.entityId], removable = player.entityId in speakers.removable)
        }
    }
    val lead = speakers.lead
    if (lead != null && addable.isNotEmpty()) {
        HorizontalDivider(Modifier.width(MENU_WIDTH).padding(vertical = 4.dp))
        Text(
            "Add a speaker", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )
        for (r in addable) {
            DropdownMenuItem(
                text = { Text(r.name, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                onClick = { MusicActions.addSpeaker(lead, r.entityId) },
                modifier = Modifier.width(MENU_WIDTH),
            )
        }
    }
}

/** One player: its name, a remove button when it can be taken out, its own mute and volume. */
@Composable
private fun SpeakerRow(room: Room, state: PlayerState?, removable: Boolean) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.width(MENU_WIDTH).padding(start = 16.dp, end = 4.dp, bottom = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                room.name, fontSize = 16.sp, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (removable) {
                IconButton(onClick = { MusicActions.removeSpeaker(room.entityId) }) {
                    Icon(Icons.Rounded.Close, contentDescription = "Remove ${room.name}", tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
                }
            }
        }
        when {
            !room.available -> Note(RoomsRules.UNAVAILABLE)
            state?.volume != null -> VolumeBar(
                state, { control, value -> MusicActions.speakerControl(room.entityId, control, value) },
                Modifier.fillMaxWidth(), iconSize = 20.dp, tint = colors.onSurface,
            )
            state != null -> Note("No volume control")
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 6.dp))
}
