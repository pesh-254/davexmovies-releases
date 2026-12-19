package com.davex.movies.data.model

import com.davex.movies.data.remote.ItemDetailsDto
import com.davex.movies.data.remote.SeasonDto
import com.davex.movies.data.remote.SubjectDto
import com.davex.movies.data.remote.SuggestionDto

/** Subject type constants from the upstream catalogue. */
object SubjectTypes {
    const val MOVIE = 1
    const val SERIES = 2
    const val EDUCATION = 5
    const val MUSIC = 6
    const val SHORT_FORM = 7
    const val LIVE = 9
}

/** One catalogue title as the UI consumes it (poster card, grid cell, row). */
data class TitleItem(
    val id: String,
    val title: String,
    val posterUrl: String?,
    val year: String?,
    val subjectType: Int?,
    val rating: String?,
    val durationLabel: String? = null,
    val genres: List<String> = emptyList(),
) {
    val isSeries: Boolean get() = subjectType == SubjectTypes.SERIES
}

/** A titled horizontal rail on Home / Browse. */
data class HomeSection(
    val title: String,
    val items: List<TitleItem>,
)

data class TitleDetails(
    val id: String,
    val title: String,
    val posterUrl: String?,
    val backdropUrl: String?,
    val overview: String?,
    val year: String?,
    val rating: String?,
    val duration: String?,
    val contentRating: String?,
    val country: String?,
    val genres: List<String>,
    val subjectType: Int?,
) {
    val isSeries: Boolean get() = subjectType == SubjectTypes.SERIES
}

/** Resolved playback for the video player. */
data class PlayInfo(
    val url: String,
    val title: String?,
    val availableQualities: List<Int>,
    val downloadUrl: String?,
    val resolution: Int?,
)

/** One subtitle track returned in the MovieFlix BFF playback envelope. */
data class CaptionTrack(
    val label: String,
    val language: String?,
    val url: String,
)

/**
 * A live/sports/WWE card. Davex-catalogue items carry a subjectId and play
 * through the standard pipeline; FrameX fallback items carry a direct
 * streamUrl instead (same split the website makes).
 */
data class LiveItem(
    val id: String,
    val title: String,
    val imageUrl: String?,
    val subjectId: String? = null,
    val streamUrl: String? = null,
    val badge: String? = null,
)

data class Episode(
    val number: Int,
    val title: String,
    val thumbnail: String?,
)

data class Season(
    val number: Int,
    val episodes: List<Episode>,
)

// ── DTO → domain mapping ──────────────────────────────────────────────

fun SubjectDto.toTitleItem(): TitleItem? {
    if (subjectId.isBlank() || title.isBlank()) return null
    return TitleItem(
        id = subjectId,
        title = title,
        posterUrl = posterUrl?.takeIf { it.isNotBlank() },
        year = year?.takeIf { it.isNotBlank() },
        subjectType = subjectType,
        rating = imdbRating?.takeIf { it.isNotBlank() },
        durationLabel = durationLabel?.takeIf { it.isNotBlank() }
            ?: duration?.let(::formatDurationLabel),
        genres = genre,
    )
}

/**
 * Card-ready duration text: the API's own duration_label wins (handled
 * by the caller); here a bare seconds count becomes "6:12" and an
 * already-human label ("12 min", "1:24:03") passes through. Zero or
 * digit-less values yield null — the card just omits the detail.
 */
fun formatDurationLabel(raw: String): String? {
    val value = raw.trim()
    if (value.isBlank()) return null
    val seconds = value.toLongOrNull()
    if (seconds != null) {
        if (seconds <= 0) return null
        return "%d:%02d".format(seconds / 60, seconds % 60)
    }
    return value.takeIf { it.any { ch -> ch.isDigit() } }
}

fun SuggestionDto.toTitleItem(): TitleItem? {
    val id = subjectId?.takeIf { it.isNotBlank() } ?: return null
    val name = title?.takeIf { it.isNotBlank() } ?: return null
    return TitleItem(
        id = id,
        title = name,
        posterUrl = posterUrl?.takeIf { it.isNotBlank() },
        year = year?.takeIf { it.isNotBlank() },
        subjectType = subjectType,
        rating = null,
    )
}

fun ItemDetailsDto.toTitleDetails(fallbackId: String): TitleDetails {
    val poster = posterUrl?.takeIf { it.isNotBlank() }
    val backdrop = cover?.url?.takeIf { it.isNotBlank() } ?: poster
    return TitleDetails(
        id = subjectId.ifBlank { fallbackId },
        title = title,
        posterUrl = poster,
        backdropUrl = backdrop,
        overview = description?.takeIf { it.isNotBlank() },
        year = (year?.takeIf { it.isNotBlank() })
            ?: releaseDate?.takeIf { it.length >= 4 }?.substring(0, 4),
        rating = imdbRating?.takeIf { it.isNotBlank() },
        duration = duration?.takeIf { it.isNotBlank() },
        contentRating = contentRating?.takeIf { it.isNotBlank() },
        country = (countryName ?: country)?.takeIf { it.isNotBlank() },
        genres = genre,
        subjectType = subjectType,
    )
}

fun SeasonDto.toSeason(): Season {
    val number = seasonNumber ?: 1
    val titled = episodes
        .map { ep ->
            Episode(
                number = ep.episodeNumber ?: 0,
                title = ep.title?.takeIf { it.isNotBlank() } ?: "Episode ${ep.episodeNumber ?: ""}".trim(),
                thumbnail = ep.thumbnail?.takeIf { it.isNotBlank() },
            )
        }
        .filter { it.number > 0 }
        .sortedBy { it.number }
    if (titled.isNotEmpty()) return Season(number = number, episodes = titled)

    // Upstream season info often carries counts only — synthesise the rows.
    val count = maxEpisodes
        ?: availableEpisodes?.filter { it.isDigit() }?.toIntOrNull()
        ?: 0
    val generated = (1..count).map { n -> Episode(number = n, title = "Episode $n", thumbnail = null) }
    return Season(number = number, episodes = generated)
}
