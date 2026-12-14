package com.msp1974.vacompanion.odysseus.music

// Odysseus fork: the Music page's backend over Home Assistant's Music Assistant integration (plan
// contract I2, docs/odysseus/music.md "How it works: the backend"). Reaches HA only through HaApi
// (odysseus/ha/). The JSON in and out is in HaMusicJson (pure, tested); this class does the calls,
// keeps the rooms live and finds this device's own player (SelfPlayer.kt, contract I3).
//
// Every call that changes what plays (play, control, transfer, group, ungroup) throws MusicLocked
// while Lock mode is on. The rooms are every media player (RoomListing): Music Assistant's, and the
// others while they are on; play, transfer and grouping refuse a room known not to be MA's, and
// queue() is null for one.

import com.msp1974.vacompanion.odysseus.OdysseusLink
import com.msp1974.vacompanion.odysseus.ha.HaApi
import com.msp1974.vacompanion.odysseus.ha.HaException
import com.msp1974.vacompanion.odysseus.ha.HaState
import com.msp1974.vacompanion.odysseus.lock.LockMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.SharingCommand
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

class HaMusicBackend(
    private val ha: HaApi,
    private val selfClientId: () -> String?,
    private val area: () -> String?,
    // Odysseus fork additions beyond contract I2's constructor (all defaulted):
    private val uuid: () -> String = { "" },
    private val selfOverride: () -> String? = { null },
    private val isLocked: () -> Boolean = { LockMode.isLocked },
    private val imageUrl: (String) -> String? = {
        HaMusicJson.hubImageUrl(OdysseusLink.baseUrl, OdysseusLink.isConfigured, it)
    },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val clock: () -> Long = System::currentTimeMillis,
    private val roomsRefreshMs: Long = ROOMS_REFRESH_MS,
) : MusicBackend {

    companion object {
        /** The rooms template runs again this often while [rooms] is collected. */
        const val ROOMS_REFRESH_MS = 60_000L

        /** A player that appears or goes away runs the template again, at most this often. */
        const val RELOAD_MIN_GAP_MS = 10_000L

        /**
         * After Home Assistant refused the template (a token that isn't admin), rooms come from
         * /api/states and the template is tried again only after this long: each refusal is a
         * failed login at HA (its IP-ban counter).
         */
        const val TEMPLATE_RETRY_MS = 6 * 60 * 60_000L

        /** What library, search and detail say while the template is refused (no MA config entry). */
        const val NEEDS_ADMIN = "Library needs an admin Home Assistant sign-in"
    }

    private sealed interface Ev {
        data object Reload : Ev
        class States(val ids: Set<String>, val map: Map<String, HaState>) : Ev
        class WatchFailed(val ids: Set<String>) : Ev
    }

    private val loadLock = Mutex()
    @Volatile private var rows: List<RoomRow> = emptyList()
    @Volatile private var states: Map<String, HaState> = emptyMap()
    @Volatile private var entryId: String? = null
    /** When HA last refused the template (401/403), or null. */
    @Volatile private var templateRefusedAtMs: Long? = null

    private fun templateRefused(): Boolean =
        templateRefusedAtMs?.let { clock() - it < TEMPLATE_RETRY_MS } == true

    private val _self = MutableStateFlow<SelfMatch?>(null)
    /** This device's own player (I3), as of the last rooms update. */
    val self: StateFlow<SelfMatch?> = _self.asStateFlow()

    private val _reachable = MutableStateFlow(true)
    /** False after the last rooms update failed (Home Assistant offline); the rooms keep their last value. */
    val reachable: StateFlow<Boolean> = _reachable.asStateFlow()

    private val _rooms = MutableStateFlow<List<Room>>(emptyList())

    private val _live = MutableStateFlow<Map<String, LivePlayer>>(emptyMap())
    /**
     * The listed rooms' live states (HA state text, PlayerState, last update), as of the last
     * rooms update; live while [rooms] is collected. The clock's other speakers read it.
     */
    val live: StateFlow<Map<String, LivePlayer>> = _live.asStateFlow()

    /**
     * Live while collected (and 5 s after): the rooms template runs at once, then every
     * [roomsRefreshMs] and when a player appears or goes away; the states of every media player
     * the template returned (also those not listed now: a speaker turned on is listed at once) are
     * watched in between. Keeps its last value while nobody collects; [loadRooms] updates it too.
     */
    override val rooms: StateFlow<List<Room>> = _rooms.asStateFlow()

    init {
        scope.launch {
            SharingStarted.WhileSubscribed(5_000).command(_rooms.subscriptionCount)
                .distinctUntilChanged()
                .collectLatest { if (it == SharingCommand.START) liveRooms() }
        }
    }

    private suspend fun liveRooms() = coroutineScope {
        val events = Channel<Ev>(Channel.UNLIMITED)
        launch {
            while (isActive) {
                events.send(Ev.Reload)
                delay(roomsRefreshMs)
            }
        }
        var watchJob: Job? = null
        var watched: Set<String> = emptySet()
        var lastReloadMs = Long.MIN_VALUE / 2
        for (ev in events) {
            when (ev) {
                Ev.Reload -> {
                    lastReloadMs = clock()
                    val loaded = try {
                        loadRows()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Timber.w("Music: rooms failed: %s", e.message)
                        _reachable.value = false
                        null
                    } ?: continue
                    val ids = loaded.map { it.entityId }.toSet()
                    if (ids != watched) {
                        watchJob?.cancel()
                        watched = ids
                        states = states.filterKeys { it in ids }
                        watchJob = if (ids.isEmpty()) null else launch {
                            ha.watch(ids)
                                .catch { e ->
                                    Timber.w("Music: watch failed: %s", e.message)
                                    events.send(Ev.WatchFailed(ids))
                                }
                                .collect { events.send(Ev.States(ids, it)) }
                        }
                    }
                    publish()
                }
                is Ev.States -> if (ev.ids == watched) {
                    states = ev.map
                    publish()
                    if (membershipChanged(watched, ev.map) && clock() - lastReloadMs >= RELOAD_MIN_GAP_MS) {
                        events.trySend(Ev.Reload)
                    }
                }
                is Ev.WatchFailed -> if (ev.ids == watched) {
                    // Watched again at the next reload.
                    watched = emptySet()
                    watchJob = null
                }
            }
        }
    }

    /** A player the template didn't list showed up, or one it listed is gone. */
    private fun membershipChanged(watched: Set<String>, map: Map<String, HaState>): Boolean =
        map.keys.any { it !in watched } || (map.isNotEmpty() && watched.any { it !in map })

    /** Runs the rooms template once (also while [rooms] isn't collected); throws when HA can't be reached. */
    suspend fun loadRooms(): List<Room> {
        loadRows()
        return publish()
    }

    private suspend fun loadRows(): List<RoomRow> = loadLock.withLock {
        val loaded = if (templateRefused()) {
            statesRows()
        } else {
            try {
                HaMusicJson.parseRooms(ha.template(HaMusicJson.ROOMS_TEMPLATE)).also { templateRefusedAtMs = null }
            } catch (e: HaException) {
                if (e.code != 401 && e.code != 403) throw e
                // Not an admin token: no template (asked again after TEMPLATE_RETRY_MS). The
                // players are still in /api/states.
                Timber.w("Music: template refused (%d), reading states", e.code)
                templateRefusedAtMs = clock()
                statesRows()
            }
        }
        loaded.firstNotNullOfOrNull { it.entry }?.let { entryId = it }
        rows = loaded
        _reachable.value = true
        loaded
    }

    private suspend fun statesRows() = HaMusicJson.roomRowsFromStates(ha.states { it.entityId.startsWith("media_player.") })

    /** Recomputes this device's player and the rooms from the last rows and states. */
    private fun publish(): List<Room> {
        val r = rows
        val s = states
        // Only a Music Assistant player can be this device's (contract I3).
        val candidates = HaMusicJson.candidates(r, s)
        val match = matchSelf(selfClientId(), uuid(), area(), selfOverride(), candidates, HaMusicJson.echoAreas(r))
        if (match != _self.value) {
            Timber.i("Music: this device's player: %s (%s)", match?.entityId ?: "none", match?.how ?: "-")
            _self.value = match
        }
        val list = HaMusicJson.buildRooms(r, s, match)
        _live.value = HaMusicJson.livePlayers(list, s, clock())
        _rooms.value = list
        return list
    }

    /** False when [entityId] is a room known not to be Music Assistant's (unknown ids pass: HA decides). */
    private fun isMa(entityId: String): Boolean = rows.firstOrNull { it.entityId == entityId }?.musicAssistant ?: true

    private fun requireMa(entityId: String) {
        if (!isMa(entityId)) {
            val name = rows.firstOrNull { it.entityId == entityId }?.name ?: entityId
            throw IllegalArgumentException("$name isn't a Music Assistant player")
        }
    }

    /**
     * [entityId]'s state, live. For a group (an MA group player, or a sync group's leader) the
     * group's players are watched too, and it shows muted only while they all are
     * (HaMusicJson.groupPlayerState): the watch follows the group as players join and leave.
     */
    override fun player(entityId: String): Flow<PlayerState> = flow {
        var ids = setOf(entityId)
        while (true) {
            var regroup: Set<String>? = null
            ha.watch(ids).transformWhile { map ->
                val own = map[entityId] ?: return@transformWhile true
                val want = setOf(entityId) + HaMusicJson.groupOf(own)
                if (want != ids) {
                    regroup = want
                    false
                } else {
                    emit(HaMusicJson.groupPlayerState(own, map, clock()))
                    true
                }
            }.collect { emit(it) }
            ids = regroup ?: break
        }
    }.distinctUntilChanged()

    /** [entityId]'s own state, live (a group's mute as HA reports it for that one player). */
    override fun speaker(entityId: String): Flow<PlayerState> =
        ha.watch(setOf(entityId))
            .mapNotNull { it[entityId] }
            .map { HaMusicJson.playerState(it, clock()) }
            .distinctUntilChanged()

    override suspend fun queue(entityId: String): QueueSummary? {
        if (!isMa(entityId)) return null
        val c = HaMusicJson.queueCall(entityId)
        val response = try {
            ha.call(c.domain, c.service, c.data, returnResponse = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (HaMusicJson.isNoQueue(e)) return null
            throw e
        }
        return HaMusicJson.parseQueue(response, entityId, imageUrl)
    }

    /**
     * [limit] items of [entityId]'s queue from [offset]; null for a room without an MA queue, and
     * when this Home Assistant can't list queue items (get_queue without limit and offset).
     */
    override suspend fun queueItems(entityId: String, offset: Int, limit: Int): QueuePage? {
        if (!isMa(entityId)) return null
        val c = HaMusicJson.queueItemsCall(entityId, offset, limit)
        val response = try {
            ha.call(c.domain, c.service, c.data, returnResponse = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (HaMusicJson.isNoQueue(e) || HaMusicJson.isNoQueueItems(e)) return null
            throw e
        }
        return HaMusicJson.parseQueuePage(response, entityId, offset, imageUrl)
    }

    /** MA's config entry id, from the rooms template (run once if it hasn't run yet). */
    private suspend fun entry(): String {
        entryId?.let { return it }
        if (templateRefused()) throw HaException(NEEDS_ADMIN)
        loadRows()
        entryId?.let { return it }
        throw HaException(if (templateRefused()) NEEDS_ADMIN else "Music Assistant isn't set up in Home Assistant")
    }

    override suspend fun library(kind: MediaKind, order: LibraryOrder, favoritesOnly: Boolean,
                                 offset: Int, limit: Int): LibraryPage {
        val c = HaMusicJson.libraryCall(entry(), kind, order, favoritesOnly, offset, limit)
        val response = ha.call(c.domain, c.service, c.data, returnResponse = true)
        return HaMusicJson.parseLibrary(response, offset, limit, imageUrl)
    }

    override suspend fun search(text: String, kinds: Set<MediaKind>, limit: Int): Map<MediaKind, List<MediaItem>> {
        val q = text.trim()
        if (q.isEmpty() || kinds.isEmpty()) return emptyMap()
        val c = HaMusicJson.searchCall(entry(), q, kinds, limit)
        val response = ha.call(c.domain, c.service, c.data, returnResponse = true)
        return HaMusicJson.parseSearch(response, kinds, imageUrl)
    }

    /**
     * An artist's albums and tracks, or an album's tracks (HaMusicDetail): HA's MA actions have no
     * "tracks of" call, so this searches by name and keeps what belongs. Anything else: nothing.
     */
    override suspend fun detail(item: MediaItem): MediaDetail = when (item.kind) {
        MediaKind.ARTIST -> {
            val c = HaMusicDetail.artistCall(entry(), item)
            HaMusicDetail.parseArtist(ha.call(c.domain, c.service, c.data, returnResponse = true), item, imageUrl)
        }
        MediaKind.ALBUM -> {
            val entry = entry()
            val s = HaMusicDetail.albumSearchCall(entry, item)
            val found = ha.call(s.domain, s.service, s.data, returnResponse = true)
            val l = HaMusicDetail.albumLibraryCall(entry, item)
            // The library pass only adds tracks the search missed; its failure isn't the view's.
            val library = try {
                ha.call(l.domain, l.service, l.data, returnResponse = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.d("Music: album library search failed: %s", e.message)
                null
            }
            HaMusicDetail.parseAlbum(listOfNotNull(found, library), item, imageUrl)
        }
        else -> MediaDetail()
    }

    private fun guard() {
        if (isLocked()) throw MusicLocked()
    }

    private suspend fun run(c: HaCall) {
        ha.call(c.domain, c.service, c.data)
    }

    override suspend fun play(item: MediaItem, roomId: String, enqueue: Enqueue, radio: Boolean) {
        guard()
        requireMa(roomId)
        run(HaMusicJson.playCall(item, roomId, enqueue, radio))
    }

    override suspend fun control(roomId: String, control: Control, value: Any?) {
        guard()
        if (control == Control.MUTE) {
            mute(roomId, value as? Boolean ?: throw IllegalArgumentException("MUTE: bad value $value"))
            return
        }
        run(HaMusicJson.controlCall(roomId, control, value))
    }

    /**
     * Mutes or unmutes [roomId]; a group (HaMusicJson.groupOf) as a whole: each of its players
     * that is on and takes mute, one call each (Music Assistant mutes only the leader of a sync
     * group, and an MA group player's own mute isn't what HA shows). Every player is tried; the
     * first failure is thrown after.
     */
    private suspend fun mute(roomId: String, muted: Boolean) {
        val head = ha.statesOf(setOf(roomId))[roomId]
        val group = head?.let(HaMusicJson::groupOf).orEmpty()
        val calls = if (head == null) {
            listOf(HaMusicJson.controlCall(roomId, Control.MUTE, muted))
        } else {
            val members = if (group.isEmpty()) emptyMap() else ha.statesOf(group.toSet())
            HaMusicJson.muteCalls(head, members + (roomId to head), muted)
        }
        var failed: Exception? = null
        for (c in calls) {
            try {
                run(c)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w("Music: mute %s failed: %s", c.data["entity_id"], e.message)
                if (failed == null) failed = e
            }
        }
        failed?.let { throw it }
    }

    /** VOLUME or MUTE of [entityId] alone, never its group's other players. */
    override suspend fun speakerControl(entityId: String, control: Control, value: Any?) {
        guard()
        run(HaMusicJson.controlCall(entityId, control, value))
    }

    override suspend fun transfer(fromRoomId: String, toRoomId: String) {
        guard()
        if (fromRoomId == toRoomId) return
        requireMa(fromRoomId)
        requireMa(toRoomId)
        run(HaMusicJson.transferCall(fromRoomId, toRoomId))
    }

    override suspend fun group(leaderId: String, memberIds: List<String>) {
        guard()
        if (memberIds.none { it != leaderId }) return
        requireMa(leaderId)
        memberIds.forEach(::requireMa)
        run(HaMusicJson.joinCall(leaderId, memberIds))
    }

    override suspend fun ungroup(roomId: String) {
        guard()
        requireMa(roomId)
        run(HaMusicJson.unjoinCall(roomId))
    }
}
