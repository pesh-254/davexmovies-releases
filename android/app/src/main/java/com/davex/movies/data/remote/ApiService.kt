package com.davex.movies.data.remote

import kotlinx.serialization.json.JsonObject
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * Davex's movie API — https://davexobitomovieapi.devs.surf
 * Paths verified against the FastAPI source (main.py).
 */
interface ApiService {

    /** Homepage shelves: { sections: [{ section_title, section_type, items }] } */
    @GET("homepage")
    suspend fun getHomepage(
        @Query("tab") tab: Int = 0,
        @Query("page") page: Int = 1,
    ): HomepageResponse

    /** Trending rail sections. tab: 0=All, 1=Movie, 2=TV Series. */
    @GET("trending")
    suspend fun getTrending(
        @Query("tab") tab: Int = 0,
        @Query("page") page: Int = 1,
    ): TrendingResponse

    @GET("search")
    suspend fun search(
        @Query("q") query: String,
        @Query("page") page: Int = 1,
        @Query("per_page") perPage: Int = 20,
    ): SearchResponse

    /** Real tracked search terms powering the Popular Searches chips. */
    @GET("search/popular")
    suspend fun getPopularSearches(
        @Query("limit") limit: Int = 12,
    ): PopularSearchesResponse

    @GET("suggest")
    suspend fun getSuggestions(
        @Query("q") query: String,
        @Query("limit") limit: Int = 8,
    ): SuggestResponse

    @GET("item/{id}")
    suspend fun getItemDetails(@Path("id") subjectId: String): ItemDetailsDto

    @GET("item/{id}/seasons")
    suspend fun getSeasons(@Path("id") subjectId: String): SeasonsResponse

    /** Similar titles — the API exposes these per content family. */
    @GET("movie/recommend/{id}")
    suspend fun getMovieRecommendations(
        @Path("id") subjectId: String,
        @Query("limit") limit: Int = 12,
    ): RecommendResponse

    @GET("tv/recommend/{id}")
    suspend fun getTvRecommendations(
        @Path("id") subjectId: String,
        @Query("limit") limit: Int = 12,
    ): RecommendResponse

    // ── Playback ──────────────────────────────────────────────────────
    /**
     * Canonical playback metadata. kind: auto/movie/tv/anime/live.
     * Returns { url (a /bff/stream URL), playback_url, available_qualities,
     * download_url, title, resolution }.
     */
    @GET("play/{id}")
    suspend fun play(
        @Path("id") subjectId: String,
        @Query("kind") kind: String = "auto",
        @Query("resolution") resolution: Int? = null,
        @Query("season") season: Int? = null,
        @Query("episode") episode: Int? = null,
    ): PlayResponseDto

    /** Subtitle tracks for a title/episode: { captions: [...], by_language }. */
    @GET("captions/{id}")
    suspend fun captions(
        @Path("id") subjectId: String,
        @Query("resolution") resolution: Int = 720,
        @Query("season") season: Int? = null,
        @Query("episode") episode: Int? = null,
    ): JsonObject

    /** WWE / live event stream metadata. */
    @GET("live/stream/{id}")
    suspend fun liveStream(@Path("id") subjectId: String): PlayResponseDto

    /** WWE live catalogue: { results: [subject-shaped cards] }. */
    @GET("live")
    suspend fun liveList(): JsonObject

    @GET("live/search")
    suspend fun liveSearch(@Query("q") query: String): JsonObject

    // ── Section families (kids / adults / dramabox / short-tv) ───────
    // Home/search payloads vary per family, so they are parsed tolerantly
    // from JsonObject in the repository; info/seasons share the main
    // details/seasons shapes.
    @GET("{family}/home")
    suspend fun familyHome(@Path("family") family: String): JsonObject

    @GET("{family}/search")
    suspend fun familySearch(
        @Path("family") family: String,
        @Query("q") query: String,
    ): JsonObject

    @GET("{family}/info/{id}")
    suspend fun familyInfo(
        @Path("family") family: String,
        @Path("id") subjectId: String,
    ): ItemDetailsDto

    @GET("{family}/seasons/{id}")
    suspend fun familySeasons(
        @Path("family") family: String,
        @Path("id") subjectId: String,
    ): SeasonsResponse

    // ── Adults (Obito-backed) ─────────────────────────────────────────
    // Adults items play and download through these endpoints only —
    // never through the on-device MovieBox engine. Obito items carry
    // "obito:"-prefixed subject ids; the endpoints return the standard
    // play envelope ({ url, playback_url, available_qualities, ... })
    // for stream and a { by_quality: { "360": { url } } } map for
    // downloads.
    @GET("adults/stream/{id}")
    suspend fun adultsStream(
        @Path("id") subjectId: String,
        @Query("season") season: Int? = null,
        @Query("episode") episode: Int? = null,
        @Query("resolution") resolution: Int? = null,
    ): PlayResponseDto

    @GET("adults/download/{id}")
    suspend fun adultsDownload(
        @Path("id") subjectId: String,
        @Query("resolution") resolution: Int? = null,
    ): JsonObject

    // ── Music ─────────────────────────────────────────────────────────
    /** Native (Davex) music catalogue — leads the Music page, like the site. */
    @GET("music/home")
    suspend fun nativeMusicHome(@Query("page_size") pageSize: Int = 12): MusicHomeResponse

    @GET("music/search")
    suspend fun nativeMusicSearch(
        @Query("q") query: String,
        @Query("page") page: Int = 1,
        @Query("per_page") perPage: Int = 20,
    ): SearchResponse

    /** YouTube Music catalogue shelves (Obito-first aggregation). */
    @GET("music/ytm-home")
    suspend fun ytmHome(): YtmHomeResponse

    /** Album tracks via Davex's API proxy of the YTM provider. */
    @GET("music/album/{id}")
    suspend fun ytmAlbum(@Path("id") albumId: String): JsonObject

    @GET("music/playlist/{id}")
    suspend fun ytmPlaylist(@Path("id") playlistId: String): JsonObject
}

/**
 * The website's own API layer on https://freemovieboxhd.com — the site
 * serves Sports/WWE from here (Davex API first, FrameX fallback), so the
 * app calls the exact same endpoints the site does.
 */
interface SiteApiService {

    @GET("api/sports")
    suspend fun sports(@Query("sport") sport: String): JsonObject

    @GET("api/wwe")
    suspend fun wwe(@Query("page") page: Int = 1): JsonObject
}

/**
 * Obito Tech APIs (https://obitotechapis.devs.surf) — Davex's own API
 * service, called directly only for the working YouTube Music endpoints
 * the movie API does not wrap yet: music search, lyrics, up-next queue
 * and artist pages. Everything else Obito-backed (music home, streams,
 * downloads, the whole NSFW set) is fronted by the movie API above.
 */
interface ObitoApi {

    /** { result: { results: [song objects with video_id] } } */
    @GET("youtube/music/search")
    suspend fun ytmSearch(
        @Query("q") query: String,
        @Query("type") type: String = "songs",
        @Query("limit") limit: Int = 25,
    ): JsonObject

    /** { result: { lyrics: [line, ...] } } */
    @GET("youtube/music/lyrics/{id}")
    suspend fun ytmLyrics(@Path("id") videoId: String): JsonObject

    /** { result: { items: [song objects] } } — the Up Next radio queue. */
    @GET("youtube/music/next/{id}")
    suspend fun ytmNext(@Path("id") videoId: String): JsonObject

    /** { result: { top_tracks: [song objects] } } */
    @GET("youtube/music/artist/{id}")
    suspend fun ytmArtist(@Path("id") artistId: String): JsonObject
}

/**
 * The YTM provider the site uses directly for radio (Up Next) and lyrics:
 * https://ytm.xcasper.space/api
 */
interface YtmProviderApi {

    @GET("search")
    suspend fun search(
        @Query("q") query: String,
        @Query("filter") filter: String = "songs",
    ): JsonObject

    /** Radio mix for Up Next: playlistId = RDAMVM<videoId>. */
    @GET("next")
    suspend fun next(
        @Query("videoId") videoId: String,
        @Query("playlistId") playlistId: String,
    ): JsonObject

    @GET("lyrics/{id}")
    suspend fun lyrics(@Path("id") videoId: String): JsonObject
}
