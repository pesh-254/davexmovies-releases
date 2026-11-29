package com.davex.movies.music

import com.davex.movies.data.remote.ApiService
import com.davex.movies.data.remote.NetworkGraph
import com.davex.movies.data.remote.YtmProviderApi
import com.davex.movies.data.remote.arrayAt
import com.davex.movies.data.remote.intOrNull
import com.davex.movies.data.remote.str
import kotlinx.serialization.json.JsonObject

/**
 * Music data, mirroring the website's musicApi.ts contract:
 *  - Davex's native catalogue (subject_type 6) leads, badged DAVEX.
 *  - The YTM catalogue comes from /music/ytm-home shelves; playback goes
 *    through the API's /music/ytm-stream gateway (finite duration, seek).
 *  - Radio (Up Next) and lyrics come from the YTM provider, like the site.
 */
class MusicRepository(
    private val api: ApiService,
    private val provider: YtmProviderApi,
) {

    companion object {
        private val BASE = NetworkGraph.BASE_URL

        fun nativeAudioUrl(subjectId: String): String = "${BASE}music/audio/$subjectId"
        fun nativeVideoUrl(subjectId: String): String = "${BASE}bff/stream/$subjectId?resolution=1080&fast=1"
        fun nativeAudioDownloadUrl(subjectId: String): String = "${BASE}music/audio/download/$subjectId"

        fun ytmStreamUrl(videoId: String, video: Boolean): String =
            "${BASE}music/ytm-stream/$videoId?format=${if (video) "mp4" else "mp3"}"

        fun ytmDownloadUrl(videoId: String, video: Boolean): String =
            ytmStreamUrl(videoId, video) + "&dl=1"

        fun audioUrl(track: MusicTrack): String = when (track.source) {
            MusicSource.NATIVE -> nativeAudioUrl(track.id)
            MusicSource.YTM -> ytmStreamUrl(track.id, video = false)
        }

        fun videoUrl(track: MusicTrack): String = when (track.source) {
            MusicSource.NATIVE -> nativeVideoUrl(track.id)
            MusicSource.YTM -> ytmStreamUrl(track.id, video = true)
        }

        fun downloadUrl(track: MusicTrack, video: Boolean): String = when (track.source) {
            MusicSource.NATIVE -> if (video) nativeVideoUrl(track.id) else nativeAudioDownloadUrl(track.id)
            MusicSource.YTM -> ytmDownloadUrl(track.id, video)
        }
    }

    /** Native shelves first on the Music page, exactly like the site. */
    suspend fun nativeShelves(): List<Pair<String, List<MusicTrack>>> {
        val response = api.nativeMusicHome()
        return response.sections.mapNotNull { section ->
            val tracks = section.items.mapNotNull { dto ->
                if (dto.subjectId.isBlank() || dto.title.isBlank()) return@mapNotNull null
                MusicTrack(
                    id = dto.subjectId,
                    title = dto.title,
                    artist = dto.genre.firstOrNull() ?: "DavexMovies",
                    durationSeconds = parseDuration(dto.duration),
                    thumbnail = dto.posterUrl,
                    source = MusicSource.NATIVE,
                )
            }
            if (tracks.isEmpty()) null else (section.title.ifBlank { "DavexMusic" } to tracks)
        }
    }

    suspend fun nativeSearch(query: String): List<MusicTrack> {
        val response = api.nativeMusicSearch(query)
        return response.results.mapNotNull { dto ->
            if (dto.subjectId.isBlank() || dto.title.isBlank()) return@mapNotNull null
            MusicTrack(
                id = dto.subjectId,
                title = dto.title,
                artist = dto.genre.firstOrNull() ?: "DavexMovies",
                durationSeconds = parseDuration(dto.duration),
                thumbnail = dto.posterUrl,
                source = MusicSource.NATIVE,
            )
        }
    }

    suspend fun ytmShelves(): List<YtmShelf> {
        val response = api.ytmHome()
        return response.shelves.mapNotNull { shelf ->
            val items = shelf.items.mapNotNull { item ->
                val id = item.id?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val title = item.title?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                YtmShelfItem(
                    kind = item.kind ?: "song",
                    id = id,
                    title = title,
                    subtitle = item.subtitle ?: item.artist,
                    thumbnail = item.thumbnail,
                    durationSeconds = parseDuration(item.duration),
                )
            }
            if (items.isEmpty()) null
            else YtmShelf(title = shelf.title ?: "YouTube Music", kind = shelf.kind, items = items)
        }
    }

    /** Album / playlist tracks through Davex's API proxies. */
    suspend fun ytmCollection(kind: String, id: String): List<MusicTrack> {
        val root = if (kind == "album") api.ytmAlbum(id) else api.ytmPlaylist(id)
        return parseProviderTracks(root)
    }

    suspend fun ytmSearch(query: String): List<MusicTrack> {
        val root = provider.search(query, filter = "songs")
        return parseProviderTracks(root)
    }

    /** Radio mix behind Up Next (provider /next with the RDAMVM playlist). */
    suspend fun radio(videoId: String): List<MusicTrack> {
        val root = runCatching { provider.next(videoId, "RDAMVM$videoId") }.getOrNull() ?: return emptyList()
        return parseProviderTracks(root).filter { it.id != videoId }
    }

    suspend fun lyrics(videoId: String): String? {
        val root = runCatching { provider.lyrics(videoId) }.getOrNull() ?: return null
        return root.str("lyrics")?.takeIf { it.isNotBlank() }
    }

    /** The provider's item shapes vary; this is the tolerant reader. */
    private fun parseProviderTracks(root: JsonObject): List<MusicTrack> {
        val entries = root.arrayAt("items", "results", "tracks", "contents", "queue", "songs")
        return entries.mapNotNull { obj ->
            val id = obj.str("videoId", "video_id", "id") ?: return@mapNotNull null
            val title = obj.str("title", "name") ?: return@mapNotNull null
            val artist = obj.str("artist", "channel")
                ?: obj.arrayAt("artists").firstOrNull()?.str("name")
                ?: "YouTube Music"
            MusicTrack(
                id = id,
                title = title,
                artist = artist,
                durationSeconds = obj.intOrNull("duration_seconds", "durationSeconds")
                    ?: parseDuration(obj.str("duration")),
                thumbnail = obj.str("thumbnail", "thumbnail_url", "image"),
                source = MusicSource.YTM,
            )
        }
    }
}

/** "3:45" / "1:02:03" / plain seconds → seconds. */
fun parseDuration(raw: String?): Int? {
    val value = raw?.trim()?.takeIf { it.isNotBlank() } ?: return null
    if (!value.contains(":")) return value.toIntOrNull()
    return value.split(":").fold(0) { acc, part ->
        val n = part.trim().toIntOrNull() ?: return null
        acc * 60 + n
    }
}
