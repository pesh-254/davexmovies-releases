package com.davex.movies.music

import com.davex.movies.data.remote.ApiService
import com.davex.movies.data.remote.NetworkGraph
import com.davex.movies.data.remote.YtmProviderApi
import com.davex.movies.data.remote.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * Music data from Davex's own API: the YouTube Music catalogue his API
 * aggregates from Obito Tech (/music/ytm-home), played and downloaded
 * through the API's /music/ytm-stream gateway. Davex's API has no YTM
 * search route, so search uses the YTM provider the website itself
 * calls directly; its results are YouTube video ids, so they play and
 * download through the same gateway. Lyrics remain an optional
 * provider lookup. The on-device MovieBox engine is no longer part of
 * the Music tab.
 */
class MusicRepository(
    private val api: ApiService,
    private val provider: YtmProviderApi,
) {

    /** Home shelves from GET /music/ytm-home (Obito YouTube aggregation). */
    suspend fun ytmShelves(): List<MovieBoxMusicShelf> {
        val response = api.ytmHome()
        return response.shelves.mapNotNull { shelf ->
            val tracks = shelf.items.mapNotNull { item ->
                val kind = item.kind?.lowercase()
                if (kind != null && kind != "song" && kind != "video") {
                    return@mapNotNull null
                }
                val id = item.id?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val title = item.title?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                // Subtitles look like "Artist • 6.5M views"; the DTO's
                // artist field is not reliably shaped, so prefer it.
                val artist = item.subtitle?.substringBefore("•")?.trim()
                    ?.takeIf { it.isNotBlank() } ?: "YouTube Music"
                MusicTrack(
                    id = id,
                    title = title,
                    artist = artist,
                    durationSeconds = parseDuration(item.duration),
                    thumbnail = item.thumbnail?.takeIf { it.isNotBlank() },
                    source = MusicSource.YTM,
                )
            }
            if (tracks.isEmpty()) {
                null
            } else {
                MovieBoxMusicShelf(
                    title = shelf.title?.takeIf { it.isNotBlank() } ?: "YouTube Music",
                    tracks = tracks,
                )
            }
        }
    }

    /** Song search via the site's YTM provider; results are gateway-playable. */
    suspend fun ytmSearch(query: String): List<MusicTrack> {
        val normalized = query.trim()
        if (normalized.isEmpty()) return emptyList()
        val root = provider.search(normalized, "songs")
        val results = root["results"] as? JsonArray ?: return emptyList()
        return results.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val type = obj.str("type")
            if (type != null && type != "song" && type != "video") return@mapNotNull null
            val id = obj.str("videoId", "id") ?: return@mapNotNull null
            val title = obj.str("title", "name") ?: return@mapNotNull null
            val artists = (obj["artists"] as? JsonArray)
                ?.mapNotNull { (it as? JsonObject)?.str("name") }
                .orEmpty()
            val durationSeconds = (obj["duration_seconds"] as? JsonPrimitive)
                ?.intOrNull?.takeIf { it > 0 }
                ?: parseDuration(obj.str("duration"))
            MusicTrack(
                id = id,
                title = title,
                artist = artists.firstOrNull() ?: obj.str("artist", "author") ?: "YouTube Music",
                durationSeconds = durationSeconds,
                thumbnail = obj.str("thumbnail"),
                source = MusicSource.YTM,
            )
        }
    }

    suspend fun lyrics(videoId: String): String? {
        val root = runCatching { provider.lyrics(videoId) }.getOrNull() ?: return null
        return root.str("lyrics")?.takeIf { it.isNotBlank() }
    }

    companion object {
        /** Playback URL on Davex's API gateway (range-capable). */
        fun streamUrl(videoId: String, video: Boolean = false): String =
            NetworkGraph.BASE_URL + "music/ytm-stream/" + videoId +
                if (video) "?format=video" else ""

        /** Download URL on the same gateway (attachment disposition). */
        fun downloadUrl(videoId: String): String =
            NetworkGraph.BASE_URL + "music/ytm-stream/" + videoId + "?dl=1"
    }
}
