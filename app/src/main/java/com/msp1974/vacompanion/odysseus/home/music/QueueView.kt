package com.msp1974.vacompanion.odysseus.home.music

// Odysseus fork: the Now playing tab's queue view (docs/odysseus/music.md, "Queue"), as Music
// Assistant's web app has it: the songs still to come in the room's queue, in a vertical list that
// loads more as it is scrolled (QueueRules.PAGE at a time). It only shows the queue: Home
// Assistant's released Music Assistant actions have no "play this queue item". The rules are in
// QueueRules (pure, tested).

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.msp1974.vacompanion.odysseus.music.PlayerState
import com.msp1974.vacompanion.odysseus.music.QueueEntry
import com.msp1974.vacompanion.odysseus.music.QueuePage
import com.msp1974.vacompanion.odysseus.music.QueueSummary
import kotlinx.coroutines.CancellationException

/** What the queue view says when Home Assistant can't list the queue's items. */
const val QUEUE_NEEDS_NEWER_HA = "Update Home Assistant to see the whole queue here."

/** The queue view of [roomId] ([roomName]), playing [state]; [queue] is the tab's summary. */
@Composable
fun QueueDialog(roomId: String, roomName: String, queue: QueueSummary?, state: PlayerState?, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val playing by rememberUpdatedState(state)
    val summary by rememberUpdatedState(queue)
    var items by remember(roomId) { mutableStateOf<List<QueueEntry>>(emptyList()) }
    var nextOffset by remember(roomId) { mutableStateOf<Int?>(null) }
    var loading by remember(roomId) { mutableStateOf(true) }
    var note by remember(roomId) { mutableStateOf<String?>(null) }
    var attempt by remember(roomId) { mutableIntStateOf(0) }

    // The first page, again when the song changes (or on Try again).
    LaunchedEffect(roomId, attempt, NowPlayingRules.queueKey(roomId, state)) {
        loading = true
        note = null
        try {
            var page: QueuePage? = MusicActions.queueItems(roomId, QueueRules.firstOffset(summary))
            // The summary's index may be older than the queue's: start again where it is now.
            val now = page?.currentIndex
            if (page != null && now != null && now != page.offset) page = MusicActions.queueItems(roomId, now)
            if (page == null) {
                items = emptyList()
                nextOffset = null
                note = QUEUE_NEEDS_NEWER_HA
            } else {
                items = QueueRules.upcoming(page, playing)
                nextOffset = QueueRules.nextOffset(page, QueueRules.PAGE)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            note = musicActionMessage("Queue", e)
        }
        loading = false
    }

    val list = rememberLazyListState()
    val nearEnd by remember {
        derivedStateOf {
            val info = list.layoutInfo
            (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= info.totalItemsCount - 10
        }
    }
    // The next page, as the list nears its end.
    LaunchedEffect(nearEnd, nextOffset, loading) {
        val at = nextOffset ?: return@LaunchedEffect
        if (!nearEnd || loading) return@LaunchedEffect
        loading = true
        try {
            val page = MusicActions.queueItems(roomId, at)
            items = (items + page?.items.orEmpty()).distinctBy { it.id }
            nextOffset = page?.let { QueueRules.nextOffset(it, QueueRules.PAGE) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            note = musicActionMessage("Queue", e)
            nextOffset = null
        }
        loading = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Up next in $roomName", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                QueueRules.upNextCount(queue, items.size)?.let {
                    Text(it, fontSize = 14.sp, color = colors.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
                }
                Box(Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
                    when {
                        items.isNotEmpty() -> LazyColumn(state = list) {
                            items(items, key = { it.id }) { QueueRow(it) }
                            if (loading || note != null) {
                                item(key = "footer") { ListNote(note, loading = loading) }
                            }
                        }
                        loading -> ListNote(null, loading = true)
                        note != null -> ListNote(note, onRetry = if (note == QUEUE_NEEDS_NEWER_HA) null else ({ attempt++ }))
                        else -> ListNote("Nothing else is in the queue.")
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun QueueRow(entry: QueueEntry) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        MediaThumb(entry.item, 44.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(entry.item.name, fontSize = 16.sp, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (entry.item.subtitle.isNotBlank()) {
                Text(entry.item.subtitle, fontSize = 13.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
