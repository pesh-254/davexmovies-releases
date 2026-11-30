package com.davex.movies.data.remote

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * DTOs modelled on the actual responses of https://davexobitomovieapi.devs.surf
 * (verified against the FastAPI source, main.py). Everything is nullable /
 * defaulted and the Json parser ignores unknown keys: upstream is not
 * contract-stable, so the app must degrade, not crash.
 *
 * Subject types: 1 = movie, 2 = series, 5 = education, 6 = music,
 * 7 = short-form/anime, 9 = live event.
 */

@Serializable
data class SubjectDto(
    @SerialName("subject_id") val subjectId: String = "",
    @SerialName("subject_type") val subjectType: Int? = null,
    val title: String = "",
    @SerialName("poster_url") val posterUrl: String? = null,
    val year: String? = null,
    @Serializable(with = StringListSerializer::class)
    val genre: List<String> = emptyList(),
    @Serializable(with = TolerantStringSerializer::class)
    @SerialName("imdb_rating") val imdbRating: String? = null,
    @Serializable(with = TolerantStringSerializer::class)
    val duration: String? = null,
    @Serializable(with = TolerantStringSerializer::class)
    @SerialName("duration_label") val durationLabel: String? = null,
    val description: String? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("content_rating") val contentRating: String? = null,
    @SerialName("country_name") val countryName: String? = null,
    val dubbed: Boolean = false,
)

@Serializable
data class SectionDto(
    @SerialName("section_title") val title: String = "",
    @SerialName("section_type") val type: String? = null,
    val items: List<SubjectDto> = emptyList(),
)

@Serializable
data class HomepageResponse(
    @SerialName("section_count") val sectionCount: Int = 0,
    val sections: List<SectionDto> = emptyList(),
)

@Serializable
data class TrendingResponse(
    val sections: List<SectionDto> = emptyList(),
    val total: Int = 0,
    @SerialName("has_more") val hasMore: Boolean = false,
)

@Serializable
data class SearchResponse(
    val query: String = "",
    val total: Int = 0,
    @SerialName("has_more") val hasMore: Boolean = false,
    @SerialName("next_page") val nextPage: Int? = null,
    val results: List<SubjectDto> = emptyList(),
)

@Serializable
data class PopularTermDto(
    val term: String = "",
    val count: Int = 0,
)

@Serializable
data class PopularSearchesResponse(
    val terms: List<PopularTermDto> = emptyList(),
    val total: Int = 0,
)

@Serializable
data class SuggestionDto(
    @SerialName("subject_id") val subjectId: String? = null,
    val title: String? = null,
    val year: String? = null,
    @SerialName("subject_type") val subjectType: Int? = null,
    @SerialName("poster_url") val posterUrl: String? = null,
)

@Serializable
data class SuggestResponse(
    val query: String = "",
    val suggestions: List<SuggestionDto> = emptyList(),
)

@Serializable
data class CoverDto(
    val url: String? = null,
)

@Serializable
data class ItemDetailsDto(
    @SerialName("subject_id") val subjectId: String = "",
    @SerialName("subject_type") val subjectType: Int? = null,
    val title: String = "",
    @SerialName("original_title") val originalTitle: String? = null,
    val description: String? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    val year: String? = null,
    @Serializable(with = TolerantStringSerializer::class)
    val duration: String? = null,
    @Serializable(with = StringListSerializer::class)
    val genre: List<String> = emptyList(),
    @SerialName("poster_url") val posterUrl: String? = null,
    val cover: CoverDto? = null,
    @SerialName("country_name") val countryName: String? = null,
    val country: String? = null,
    @Serializable(with = TolerantStringSerializer::class)
    @SerialName("imdb_rating") val imdbRating: String? = null,
    @SerialName("content_rating") val contentRating: String? = null,
    val dubbed: Boolean = false,
)

@Serializable
data class EpisodeDto(
    @Serializable(with = TolerantIntSerializer::class)
    @SerialName("episode_number") val episodeNumber: Int? = null,
    val title: String? = null,
    val thumbnail: String? = null,
)

@Serializable
data class SeasonDto(
    @Serializable(with = TolerantIntSerializer::class)
    @SerialName("season_number") val seasonNumber: Int? = null,
    @Serializable(with = TolerantIntSerializer::class)
    @SerialName("max_episodes") val maxEpisodes: Int? = null,
    @Serializable(with = TolerantStringSerializer::class)
    @SerialName("available_episodes") val availableEpisodes: String? = null,
    val episodes: List<EpisodeDto> = emptyList(),
)

@Serializable
data class SeasonsResponse(
    @SerialName("subject_id") val subjectId: String = "",
    @SerialName("subject_type") val subjectType: Int? = null,
    @SerialName("season_count") val seasonCount: Int = 0,
    val seasons: List<SeasonDto> = emptyList(),
)

@Serializable
data class RecommendResponse(
    @SerialName("subject_id") val subjectId: String = "",
    val total: Int = 0,
    val results: List<SubjectDto> = emptyList(),
)

// ── Playback ──────────────────────────────────────────────────────────
// GET /play/{id} — and the /stream/{id}, family stream and /live/stream
// endpoints — all return this family of shapes: a canonical MP4 URL plus
// the list of available quality heights.
@Serializable
data class PlayResponseDto(
    @SerialName("subject_id") val subjectId: String? = null,
    val title: String? = null,
    @Serializable(with = TolerantStringSerializer::class)
    val url: String? = null,
    @SerialName("playback_url")
    @Serializable(with = TolerantStringSerializer::class)
    val playbackUrl: String? = null,
    @SerialName("available_qualities") val availableQualities: List<Int> = emptyList(),
    @SerialName("download_url")
    @Serializable(with = TolerantStringSerializer::class)
    val downloadUrl: String? = null,
    @Serializable(with = TolerantIntSerializer::class)
    val resolution: Int? = null,
)

// ── Music ─────────────────────────────────────────────────────────────
// GET /music/home — native catalogue in the same section envelope as
// /homepage; its cards are subject-shaped (subject_type 6).
@Serializable
data class MusicHomeResponse(
    val sections: List<SectionDto> = emptyList(),
)

// GET /music/ytm-home — YouTube Music catalogue shelves.
@Serializable
data class YtmHomeResponse(
    val shelves: List<YtmShelfDto> = emptyList(),
)

@Serializable
data class YtmShelfDto(
    @Serializable(with = TolerantStringSerializer::class)
    val title: String? = null,
    @Serializable(with = TolerantStringSerializer::class)
    val kind: String? = null,
    val items: List<YtmItemDto> = emptyList(),
)

@Serializable
data class YtmItemDto(
    @Serializable(with = TolerantStringSerializer::class)
    val kind: String? = null,
    @Serializable(with = TolerantStringSerializer::class)
    val id: String? = null,
    @Serializable(with = TolerantStringSerializer::class)
    val title: String? = null,
    @Serializable(with = TolerantStringSerializer::class)
    val subtitle: String? = null,
    @Serializable(with = TolerantStringSerializer::class)
    val artist: String? = null,
    @Serializable(with = TolerantStringSerializer::class)
    val thumbnail: String? = null,
    @Serializable(with = TolerantStringSerializer::class)
    val duration: String? = null,
)
