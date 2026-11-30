package com.davex.movies.music

import com.davex.movies.data.remote.ApiService
import com.davex.movies.data.remote.NetworkGraph
import com.davex.movies.data.remote.ObitoApi
import com.davex.movies.data.remote.YtmProviderApi
import com.davex.movies.data.remote.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Music data built on Davex's own APIs, Obito first:
 *
 *  - Home shelves: the movie API's /music/ytm-home (its aggregation of
 *    Obito's /youtube/music home, explore, charts, new-releases and
 *    moods feeds). Album/playlist/artist shelf entries open as
 *    collections instead of playing.
 *  - Playback + downloads: the movie API's /music/ytm-stream gateway
 *    (which itself resolves through Obito's download/stream endpoints).
 *  - Search, lyrics, Up Next radio and artist pages: Obito Tech APIs
 *    called directly — the movie API has no wraps for these yet. The
 *    site's YTM provider stays as the search/lyrics fallback.
 *  - Album/playlist contents: the movie API's /music/album and
 *    /music/playlist wraps.
 *
 * The on-device MovieBox engine is no longer part of the Music tab.
 */
class MusicRepository(
    private val api: ApiService,
    private val provider: YtmProviderApi,
    private val obito: ObitoApi,
) {

    /** Home shelves from GET /music/ytm-home (Obito YouTube aggregation). */
    suspend fun ytmShelves(): List<MovieBoxMusicShelf> {
        val response = api.ytmHome()
        return response.shelves.mapNotNull { shelf ->
            val tracks = shelf.items.mapNotNull { item ->
                val kind = item.kind?.lowercase()
                val id = item.id?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val title = item.title?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                // Subtitles look like "Artist • 6.5M views"; the DTO's
                // artist field is not reliably shaped, so prefer it.
                val subtitle = item.subtitle?.substringBefore("•")?.trim()
                    ?.takeIf { it.isNotBlank() }
                when (kind) {
                    "album", "playlist", "artist" -> MusicTrack(
                        id = id,
                        title = title,
                        artist = subtitle ?: kind.replaceFirstChar { it.uppercase() },
                        thumbnail = item.thumbnail?.takeIf { it.isNotBlank() },
                        source = MusicSource.YTM,
                        collection = kind,
                    )

                    "song", "video", null -> MusicTrack(
                        id = id,
                        title = title,
                        artist = subtitle ?: "YouTube Music",
                        durationSeconds = parseDuration(item.duration),
                        thumbnail = item.thumbnail?.takeIf { it.isNotBlank() },
                        source = MusicSource.YTM,
                    )

                    // Mood entries are dropped: Obito's moods endpoint
                    // rejects the browse ids the home feed carries
                    // (verified live), so they cannot be opened.
                    else -> null
                }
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

    /**
     * Song search: Obito's /youtube/music/search first (Davex's own
     * API), the site's YTM provider as fallback.
     */
    suspend fun ytmSearch(query: String): List<MusicTrack> {
        val normalized = query.trim()
        if (normalized.isEmpty()) return emptyList()
        val obitoResults = runCatching {
            val root = obito.ytmSearch(normalized)
            val result = root["result"] as? JsonObject ?: root
            parseSongs(result["results"] as? JsonArray)
        }.getOrDefault(emptyList())
        if (obitoResults.isNotEmpty()) return obitoResults
        val root = provider.search(normalized, "songs")
        return parseSongs(root["results"] as? JsonArray)
    }

    /** Up Next radio queue for a track (Obito /youtube/music/next). */
    suspend fun ytmNext(videoId: String): List<MusicTrack> {
        val root = obito.ytmNext(videoId)
        val result = root["result"] as? JsonObject ?: root
        return parseSongs(result["items"] as? JsonArray)
    }

    /** Tracks of an album / playlist / artist shelf entry. */
    suspend fun collectionTracks(kind: String, id: String): List<MusicTrack> {
        return when (kind) {
            "album" -> {
                val root = api.ytmAlbum(id)
                parseSongs(root["tracks"] as? JsonArray, fallbackArtist = root.str("title"))
            }

            "playlist" -> {
                val root = api.ytmPlaylist(id)
                parseSongs(root["tracks"] as? JsonArray, fallbackArtist = root.str("title"))
            }

            "artist" -> {
                val root = obito.ytmArtist(id)
                val result = root["result"] as? JsonObject ?: root
                parseSongs(result["top_tracks"] as? JsonArray)
            }

            else -> emptyList()
        }
    }

    /** Lyrics: Obito first (line array), the site's provider as fallback. */
    suspend fun lyrics(videoId: String): String? {
        val obitoLyrics = runCatching {
            val root = obito.ytmLyrics(videoId)
            val result = root["result"] as? JsonObject ?: root
            val lines = (result["lyrics"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                .orEmpty()
            lines.joinToString("\n").takeIf { it.isNotBlank() }
        }.getOrNull()
        if (obitoLyrics != null) return obitoLyrics
        val root = runCatching { provider.lyrics(videoId) }.getOrNull() ?: return null
        return root.str("lyrics")?.takeIf { it.isNotBlank() }
    }

    /**
     * One tolerant parser for the song objects every source returns
     * (Obito search/next/artist, the provider search, and the movie
     * API's album/playlist wraps): id under video_id/videoId/id, artist
     * as an object or a list, seconds or "m:ss" durations.
     */
    private fun parseSongs(array: JsonArray?, fallbackArtist: String? = null): List<MusicTrack> {
        if (array == null) return emptyList()
        return array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val type = obj.str("type")
            if (type != null && type != "song" && type != "video") return@mapNotNull null
            val id = obj.str("video_id", "videoId", "id") ?: return@mapNotNull null
            val title = obj.str("title", "name") ?: return@mapNotNull null
            val artistObject = obj["artist"] as? JsonObject
            val artistList = (obj["artists"] as? JsonArray)
                ?.mapNotNull { (it as? JsonObject)?.str("name") }
                .orEmpty()
            val durationSeconds = (obj["duration_seconds"] as? JsonPrimitive)
                ?.intOrNull?.takeIf { it > 0 }
                ?: parseDuration(obj.str("duration"))
            MusicTrack(
                id = id,
                title = title,
                artist = artistObject?.str("name")
                    ?: artistList.firstOrNull()
                    ?: obj.str("artist", "author")
                    ?: fallbackArtist
                    ?: "YouTube Music",
                durationSeconds = durationSeconds,
                thumbnail = obj.str("thumbnail"),
                source = MusicSource.YTM,
            )
        }
    }

    companion object {
        /**
         * Playback URL on Davex's API gateway (range-capable). The
         * gateway's contract is format=mp4 for video and mp3 (the
         * default) for audio — it maps ANY other format value to mp3,
         * so the v2.1.6 "?format=video" silently received the MP3 in
         * video mode and the player showed a black "video".
         */
        fun streamUrl(videoId: String, video: Boolean = false): String =
            NetworkGraph.BASE_URL + "music/ytm-stream/" + videoId +
                if (video) "?format=mp4" else ""

        /** Download URL on the same gateway (attachment disposition). */
        fun downloadUrl(videoId: String): String =
            NetworkGraph.BASE_URL + "music/ytm-stream/" + videoId + "?dl=1"
    }
}
