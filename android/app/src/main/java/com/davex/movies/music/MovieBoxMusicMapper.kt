package com.davex.movies.music

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** MovieBox category/search entries presented in the Music section. */
data class MovieBoxMusicShelf(
    val title: String,
    val tracks: List<MusicTrack>,
)

/**
 * Tolerant mapper for the official MovieBox response models seen in the APK:
 * HomeListData has list/items/sections, CategorySection has title/items, and
 * MovieSubject has id/name/poster/duration/genres. SearchData has list/items.
 */
object MovieBoxMusicMapper {

    fun home(root: JsonObject): List<MovieBoxMusicShelf> {
        val data = root.objectAt("data") ?: root
        val sections = data.arrayAt("sections")
        if (sections != null) {
            val shelves = sections.mapNotNull { element ->
                val section = element as? JsonObject ?: return@mapNotNull null
                val title = section.textAt("title", "name")?.takeIf(String::isNotBlank)
                    ?: "MovieBox Music"
                val tracks = (section.arrayAt("items", "list") ?: JsonArray(emptyList()))
                    .mapNotNull(::track)
                tracks.takeIf { it.isNotEmpty() }?.let { MovieBoxMusicShelf(title, it) }
            }
            if (shelves.isNotEmpty()) return shelves
        }

        val flat = data.arrayAt("list", "items", "subjects") ?: return emptyList()
        val tracks = flat.mapNotNull(::track)
        return tracks.takeIf { it.isNotEmpty() }
            ?.let { listOf(MovieBoxMusicShelf("MovieBox Music", it)) }
            .orEmpty()
    }

    fun search(root: JsonObject): List<MusicTrack> {
        val data = root.objectAt("data") ?: root
        val results = data.arrayAt("items", "list", "subjects") ?: return emptyList()
        return results.mapNotNull(::track)
    }

    private fun track(element: JsonElement): MusicTrack? {
        val obj = element as? JsonObject ?: return null
        val id = obj.textAt("subjectId", "subject_id", "id")?.takeIf(String::isNotBlank)
            ?: return null
        val title = obj.textAt("title", "name")?.takeIf(String::isNotBlank)
            ?: return null
        val genres = obj.arrayAt("genres", "genre")
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }
            .orEmpty()
        val artist = obj.textAt("artist", "author")
            ?: genres.firstOrNull()
            ?: "MovieBox Music"
        val duration = obj.textAt("duration", "durationSeconds", "duration_seconds")
            ?.let(::parseDuration)
        val poster = obj.textAt("poster", "posterUrl", "poster_url", "cover", "thumbnail")
        return MusicTrack(
            id = id,
            title = title,
            artist = artist,
            durationSeconds = duration,
            thumbnail = poster,
            source = MusicSource.NATIVE,
        )
    }

    private fun JsonObject.objectAt(key: String): JsonObject? = this[key] as? JsonObject

    private fun JsonObject.arrayAt(vararg keys: String): JsonArray? {
        var empty: JsonArray? = null
        for (key in keys) {
            val array = this[key] as? JsonArray ?: continue
            if (array.isNotEmpty()) return array
            empty = array
        }
        return empty
    }

    private fun JsonObject.textAt(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
        val value = this[key] ?: return@firstNotNullOfOrNull null
        (value as? JsonPrimitive)?.contentOrNull
    }
}

/** Parses MovieBox durations such as `3:42`, `1:02:03`, or seconds. */
fun parseDuration(raw: String?): Int? {
    val value = raw?.trim()?.takeIf { it.isNotBlank() } ?: return null
    if (!value.contains(':')) return value.toIntOrNull()
    return value.split(':').fold(0) { total, part ->
        val number = part.trim().toIntOrNull() ?: return null
        total * 60 + number
    }
}
