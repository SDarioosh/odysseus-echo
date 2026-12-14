package com.msp1974.vacompanion.odysseus.music

import com.msp1974.vacompanion.odysseus.ha.HaState
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/**
 * Music Assistant's players as Home Assistant shows them, behind a [FakeHaApi]: the media_player
 * services act on the states in [FakeHaApi.live] the way HA's Music Assistant integration and the
 * MA server do (music_assistant/media_player.py; MA's players controller, volume.py):
 *
 * - volume_mute on a group player (mass_player_type "group") mutes each member and leaves the
 *   group's own is_volume_muted as it was (HA shows the group player's own mute, MA's group mute
 *   lives on the members);
 * - volume_mute on any other player mutes that player only (a sync leader too);
 * - volume_set sets that player's own level;
 * - join adds players to the leader's group (leader first in group_members, every member lists
 *   the same members), unjoin takes a player out.
 */
class FakeMusicAssistant(private val ha: FakeHaApi) {
    init {
        ha.onCall = ::apply
    }

    /** Adds a player: [type] "player" or "group"; [members] its group_members. */
    fun player(
        entityId: String, name: String, type: String = "player", members: List<String> = emptyList(),
        volume: Double = 0.5, muted: Boolean = false, state: String = "playing", features: Long = ALL,
        title: String? = "Lantern Song", contentId: String? = "library://track/301",
    ) {
        val attributes = buildMap<String, JsonElement> {
            put("friendly_name", JsonPrimitive(name))
            put("mass_player_type", JsonPrimitive(type))
            put("group_members", JsonArray(members.map(::JsonPrimitive)))
            put("volume_level", JsonPrimitive(volume))
            put("is_volume_muted", JsonPrimitive(muted))
            put("supported_features", JsonPrimitive(features))
            title?.let { put("media_title", JsonPrimitive(it)) }
            contentId?.let { put("media_content_id", JsonPrimitive(it)) }
        }
        ha.live.value = ha.live.value + (entityId to HaState(entityId, state, JsonObject(attributes), 1_000L))
    }

    fun state(entityId: String): HaState = ha.live.value.getValue(entityId)
    fun muted(entityId: String): Boolean = state(entityId).attributes["is_volume_muted"]?.jsonPrimitive?.booleanOrNull == true
    fun volume(entityId: String): Double? = state(entityId).attributes["volume_level"]?.jsonPrimitive?.doubleOrNull
    fun members(entityId: String): List<String> =
        state(entityId).attributes["group_members"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()
    private fun type(entityId: String) = state(entityId).attributes["mass_player_type"]?.jsonPrimitive?.contentOrNull

    private fun set(entityId: String, key: String, value: JsonElement) {
        val s = ha.live.value[entityId] ?: return
        ha.live.value = ha.live.value + (entityId to s.copy(attributes = JsonObject(s.attributes + (key to value))))
    }

    private fun apply(call: FakeHaApi.Call) {
        if (call.domain != "media_player") return
        val id = call.data["entity_id"]?.jsonPrimitive?.contentOrNull ?: return
        when (call.service) {
            "volume_mute" -> {
                val mute = JsonPrimitive(call.data.getValue("is_volume_muted").jsonPrimitive.booleanOrNull!!)
                if (type(id) == "group") members(id).forEach { set(it, "is_volume_muted", mute) }
                else set(id, "is_volume_muted", mute)
            }
            "volume_set" -> set(id, "volume_level", call.data.getValue("volume_level"))
            "join" -> {
                val added = call.data.getValue("group_members").jsonArray.map { it.jsonPrimitive.content }
                val group = (listOf(id) + members(id).filter { it != id } + added).distinct()
                group.forEach { set(it, "group_members", JsonArray(group.map(::JsonPrimitive))) }
            }
            "unjoin" -> {
                val group = members(id)
                val rest = group.filter { it != id }
                set(id, "group_members", JsonArray(emptyList()))
                val left = if (rest.size < 2) emptyList() else rest
                rest.forEach { set(it, "group_members", JsonArray(left.map(::JsonPrimitive))) }
            }
        }
    }

    companion object {
        /** Every control (pause, seek, volume, mute, tracks, play, shuffle, repeat, grouping). */
        const val ALL = 1L or 2 or 4 or 8 or 16 or 32 or 16384 or 32768 or 262144 or 524288
    }
}
