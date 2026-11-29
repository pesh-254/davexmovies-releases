package com.davex.movies.music

import android.content.Context
import com.davex.movies.data.engine.MovieBoxEngine
import com.davex.movies.data.remote.YtmProviderApi
import com.davex.movies.data.remote.str
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * Music category data comes directly from the signed MovieBox client. The
 * source APK establishes category 4 and the official home-list request, but
 * its returned rows are MovieBox subject/video items, not a standalone audio
 * service. Lyrics remain an optional provider lookup for compatible IDs.
 */
class MusicRepository(
    context: Context,
    private val provider: YtmProviderApi,
) {
    private val engine = MovieBoxEngine(context.applicationContext)

    suspend fun nativeShelves(): List<MovieBoxMusicShelf> {
        val response = engine.musicCategory(page = 1)
        return MovieBoxMusicMapper.home(Json.parseToJsonElement(response.toString()).jsonObject)
    }

    suspend fun nativeSearch(query: String, page: Int = 1): List<MusicTrack> {
        val normalized = query.trim()
        if (normalized.isEmpty()) return emptyList()
        val response = engine.searchMusicSubjects(normalized, page)
        return MovieBoxMusicMapper.search(Json.parseToJsonElement(response.toString()).jsonObject)
    }

    suspend fun lyrics(videoId: String): String? {
        val root = runCatching { provider.lyrics(videoId) }.getOrNull() ?: return null
        return root.str("lyrics")?.takeIf { it.isNotBlank() }
    }
}
