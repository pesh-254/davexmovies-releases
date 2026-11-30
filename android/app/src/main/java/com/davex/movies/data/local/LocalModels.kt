package com.davex.movies.data.local

import kotlinx.serialization.Serializable

/** A partially watched video, shown on Home as Continue Watching. */
@Serializable
data class ContinueWatchingEntry(
    val subjectId: String,
    val title: String,
    val posterUrl: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val updatedAt: Long = 0,
) {
    val progress: Float
        get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
}

/** A saved title on the user's My List (the website's watchlist is the
 *  same idea: a client-side list, no account sync). */
@Serializable
data class WatchlistEntry(
    val subjectId: String,
    val title: String,
    val posterUrl: String? = null,
    val addedAt: Long = 0,
)

enum class DownloadKind { MOVIE, EPISODE, MUSIC_AUDIO, MUSIC_VIDEO, ADULT }
enum class DownloadStatus { QUEUED, RUNNING, DONE, FAILED }

@Serializable
data class DownloadRecord(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val posterUrl: String? = null,
    val kind: DownloadKind = DownloadKind.MOVIE,
    val sourceUrl: String = "",
    val fileName: String = "",
    /** Subject coordinates for on-device engine resolution (movies/episodes). */
    val subjectId: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val quality: Int? = null,
    /** content:// URI once MediaStore has the file; null while downloading. */
    val localUri: String? = null,
    val totalBytes: Long = 0,
    val downloadedBytes: Long = 0,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val createdAt: Long = 0,
) {
    val progress: Float
        get() = if (totalBytes > 0) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
}
