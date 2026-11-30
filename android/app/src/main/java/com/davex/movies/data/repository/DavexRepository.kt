package com.davex.movies.data.repository

import com.davex.movies.data.model.HomeSection
import com.davex.movies.data.model.Season
import com.davex.movies.data.model.SubjectTypes
import com.davex.movies.data.model.TitleDetails
import com.davex.movies.data.model.TitleItem
import com.davex.movies.data.model.toSeason
import com.davex.movies.data.model.toTitleDetails
import com.davex.movies.data.model.toTitleItem
import com.davex.movies.data.model.CaptionTrack
import com.davex.movies.data.model.LiveItem
import com.davex.movies.data.model.PlayInfo
import com.davex.movies.data.remote.ApiService
import com.davex.movies.data.remote.SearchResponse
import com.davex.movies.data.remote.SiteApiService
import com.davex.movies.data.remote.arrayAt
import com.davex.movies.data.remote.str
import com.davex.movies.data.remote.toTitleItem
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * Single source of catalogue data for the UI. All calls are suspending;
 * ViewModels wrap them in runCatching and expose loading/error states.
 */
class DavexRepository(
    private val api: ApiService,
    private val siteApi: SiteApiService,
) {

    companion object {
        const val API_BASE = "https://davexobitomovieapi.devs.surf/"

        /** Canonical file download URL (GET /file/{id} redirects to the file). */
        fun fileDownloadUrl(subjectId: String, resolution: Int?, season: Int?, episode: Int?): String {
            val params = StringBuilder()
            if (resolution != null) params.append("resolution=$resolution&")
            if (season != null) params.append("season=$season&")
            if (episode != null) params.append("episode=$episode&")
            val query = params.toString().trimEnd('&')
            return API_BASE + "file/$subjectId" + if (query.isNotEmpty()) "?$query" else ""
        }
    }

    /**
     * Home rails: trending sections first, then the homepage shelves.
     * tab mirrors the site's category tabs: 0=All, 1=Movies, 2=Series,
     * 7=Anime (homepage only — /trending has no anime tab).
     */
    suspend fun homeSections(tab: Int = 0): List<HomeSection> = coroutineScope {
        val trendingDeferred = async {
            if (tab in 0..2) runCatching { api.getTrending(tab = tab, page = 1) } else null
        }
        val homepageDeferred = async { api.getHomepage(tab = tab, page = 1) }

        val homepage = homepageDeferred.await()
        val trending = trendingDeferred.await()?.getOrNull()

        val sections = mutableListOf<HomeSection>()
        val seenTitles = mutableSetOf<String>()

        fun addAll(raw: List<com.davex.movies.data.remote.SectionDto>) {
            for (section in raw) {
                val items = section.items.mapNotNull { it.toTitleItem() }
                if (items.isEmpty()) continue
                val title = section.title.ifBlank { "More to watch" }
                if (!seenTitles.add(title.lowercase())) continue
                sections += HomeSection(title = title, items = items)
            }
        }

        trending?.sections?.let { addAll(it) }
        addAll(homepage.sections)
        sections
    }

    /** Flat grid for Browse: tab 1 = movies, 2 = series on /trending. */
    suspend fun browse(tab: Int): List<TitleItem> {
        val response = api.getTrending(tab = tab, page = 1)
        return response.sections
            .flatMap { section -> section.items.mapNotNull { it.toTitleItem() } }
            .distinctBy { it.id }
    }

    suspend fun search(query: String, page: Int = 1): SearchPage {
        val response = api.search(query = query, page = page)
        return SearchPage(
            items = response.results.mapNotNull { it.toTitleItem() },
            hasMore = response.hasMore,
            nextPage = response.nextPage,
        )
    }

    suspend fun popularSearches(): List<String> =
        api.getPopularSearches().terms.map { it.term }.filter { it.isNotBlank() }

    suspend fun suggestions(query: String): List<TitleItem> =
        api.getSuggestions(query).suggestions.mapNotNull { it.toTitleItem() }

    suspend fun details(subjectId: String): TitleDetails =
        api.getItemDetails(subjectId).toTitleDetails(fallbackId = subjectId)

    suspend fun seasons(subjectId: String): List<Season> =
        api.getSeasons(subjectId).seasons
            .map { it.toSeason() }
            .sortedBy { it.number }

    /** Related titles: the API splits recommendations by content family. */
    suspend fun related(details: TitleDetails): List<TitleItem> {
        val response = if (details.subjectType == SubjectTypes.SERIES) {
            api.getTvRecommendations(details.id)
        } else {
            api.getMovieRecommendations(details.id)
        }
        return response.results
            .mapNotNull { it.toTitleItem() }
            .filter { it.id != details.id }
    }

    // ── Playback ──────────────────────────────────────────────────────

    /** Resolve the canonical stream for a title/episode (GET /play/{id}). */
    suspend fun playInfo(
        subjectId: String,
        resolution: Int? = null,
        season: Int? = null,
        episode: Int? = null,
        kind: String = "auto",
    ): PlayInfo {
        val response = api.play(subjectId, kind, resolution, season, episode)
        val url = response.url?.takeIf { it.isNotBlank() }
            ?: response.playbackUrl?.takeIf { it.isNotBlank() }
            ?: error("No playable stream returned")
        return PlayInfo(
            url = url,
            title = response.title,
            availableQualities = response.availableQualities.filter { it > 0 }.distinct().sorted(),
            downloadUrl = response.downloadUrl,
            resolution = response.resolution,
        )
    }

    /** Live event stream (GET /live/stream/{id}). */
    suspend fun livePlayInfo(subjectId: String): PlayInfo {
        val response = api.liveStream(subjectId)
        val url = response.url?.takeIf { it.isNotBlank() }
            ?: response.playbackUrl?.takeIf { it.isNotBlank() }
            ?: error("No live stream returned")
        return PlayInfo(url, response.title, response.availableQualities, response.downloadUrl, response.resolution)
    }

    /** Subtitle tracks (GET /captions/{id}) — parsed tolerantly. */
    suspend fun captions(subjectId: String, season: Int?, episode: Int?, resolution: Int = 720): List<CaptionTrack> {
        val root = runCatching { api.captions(subjectId, resolution, season, episode) }.getOrNull() ?: return emptyList()
        val entries = root.arrayAt("captions", "list")
            .ifEmpty { (root["data"] as? JsonObject)?.arrayAt("captions").orEmpty() }
        return entries.mapNotNull { entry ->
            val url = entry.str("url", "file", "link", "src") ?: return@mapNotNull null
            CaptionTrack(
                label = entry.str("language_name", "label", "language", "lang", "name") ?: "Subtitle",
                language = entry.str("language", "lang", "code"),
                url = url,
            )
        }.distinctBy { it.url }
    }

    // ── Section families ──────────────────────────────────────────────

    /** Family home shelves (kids/adults/dramabox/short-tv). */
    suspend fun familyHome(family: String): List<HomeSection> {
        val root = api.familyHome(family)
        val sections = mutableListOf<HomeSection>()
        val rawSections = root["sections"]
        if (rawSections is kotlinx.serialization.json.JsonArray) {
            for (element in rawSections) {
                val section = element as? JsonObject ?: continue
                val items = section.arrayAt("items", "results").mapNotNull { it.toTitleItem() }
                if (items.isEmpty()) continue
                sections += HomeSection(
                    title = section.str("section_title", "title") ?: "Featured",
                    items = items,
                )
            }
        }
        if (sections.isEmpty()) {
            val items = root.arrayAt("results", "items").mapNotNull { it.toTitleItem() }
            if (items.isNotEmpty()) sections += HomeSection(title = "Featured", items = items)
        }
        return sections
    }

    suspend fun familySearch(family: String, query: String): List<TitleItem> {
        val root = api.familySearch(family, query)
        return root.arrayAt("results", "items").mapNotNull { it.toTitleItem() }
    }

    suspend fun familyDetails(family: String, subjectId: String): TitleDetails =
        runCatching { api.familyInfo(family, subjectId).toTitleDetails(fallbackId = subjectId) }
            .getOrElse { details(subjectId) }

    suspend fun familySeasons(family: String, subjectId: String): List<Season> =
        runCatching {
            api.familySeasons(family, subjectId).seasons.map { it.toSeason() }.sortedBy { it.number }
        }.getOrElse { seasons(subjectId) }

    // ── Adults (Obito-backed endpoints) ───────────────────────────────

    /**
     * Playback for Adults items (GET /adults/stream/{id}). Adults items
     * resolve through Davex's API only — the on-device MovieBox engine
     * cannot resolve Obito items and must never be tried for them.
     */
    suspend fun adultsPlayInfo(
        subjectId: String,
        season: Int? = null,
        episode: Int? = null,
        resolution: Int? = null,
    ): PlayInfo {
        val response = api.adultsStream(subjectId, season, episode, resolution)
        val url = response.url?.takeIf { it.isNotBlank() }
            ?: response.playbackUrl?.takeIf { it.isNotBlank() }
            ?: error("No playable stream returned")
        return PlayInfo(
            url = url,
            title = response.title,
            availableQualities = response.availableQualities.filter { it > 0 }.distinct().sorted(),
            downloadUrl = response.downloadUrl,
            resolution = response.resolution,
        )
    }

    /** Downloadable qualities for an Adults item (GET /adults/download/{id}). */
    suspend fun adultsQualities(subjectId: String): List<Int> {
        val root = runCatching { api.adultsDownload(subjectId) }.getOrNull() ?: return emptyList()
        val qualities = root["available_qualities"] as? JsonArray ?: return emptyList()
        return qualities.mapNotNull { (it as? JsonPrimitive)?.intOrNull }
            .filter { it > 0 }.distinct().sorted()
    }

    /**
     * Direct file URL for an Adults download at [quality] (the closest
     * available at or below it, else the best available). Resolved fresh
     * at download time because the URLs are signed and expire.
     */
    suspend fun adultsDownloadUrl(subjectId: String, quality: Int?): String? {
        val root = api.adultsDownload(subjectId, quality)
        val byQuality = root["by_quality"] as? JsonObject
        if (byQuality != null) {
            val urls = byQuality.entries.mapNotNull { (key, value) ->
                val entry = value as? JsonObject ?: return@mapNotNull null
                val url = entry.str("url", "download_url", "downloadUrl") ?: return@mapNotNull null
                (key.toIntOrNull() ?: 0) to url
            }
            if (urls.isNotEmpty()) {
                val wanted = quality ?: 0
                return urls.firstOrNull { it.first == wanted }?.second
                    ?: urls.filter { it.first <= wanted }.maxByOrNull { it.first }?.second
                    ?: urls.maxByOrNull { it.first }?.second
            }
        }
        return root.str("url", "download_url", "downloadUrl")
    }

    // ── Live / Sports / WWE ───────────────────────────────────────────

    /** WWE events from Davex's API (GET /live). */
    suspend fun wweEvents(): List<LiveItem> {
        val root = api.liveList()
        return root.arrayAt("results", "items").mapNotNull { obj ->
            val item = obj.toTitleItem() ?: return@mapNotNull null
            LiveItem(
                id = item.id,
                title = item.title,
                imageUrl = item.posterUrl,
                subjectId = item.id,
                badge = "WWE",
            )
        }
    }

    /**
     * Sports catalogue via the website's own API layer, exactly like the
     * site: Davex items carry subject ids and play through the standard
     * pipeline; FrameX items carry direct stream URLs.
     */
    suspend fun sportsCatalogue(sport: String): List<LiveItem> {
        val root = siteApi.sports(sport)
        return parseSiteLivePayload(root, fallbackBadge = sport.replaceFirstChar { it.uppercase() })
    }

    suspend fun wweCatalogue(): List<LiveItem> {
        val root = siteApi.wwe(page = 1)
        return parseSiteLivePayload(root, fallbackBadge = "WWE")
    }

    private fun parseSiteLivePayload(root: JsonObject, fallbackBadge: String): List<LiveItem> {
        val provider = root.str("provider")
        val items = root.arrayAt("items", "results", "data")
        return items.mapNotNull { obj ->
            if (provider == "davex") {
                val item = obj.toTitleItem() ?: return@mapNotNull null
                LiveItem(item.id, item.title, item.posterUrl, subjectId = item.id, badge = fallbackBadge)
            } else {
                val title = obj.str("title", "name", "eventName", "match") ?: return@mapNotNull null
                val stream = extractStreamUrl(obj) ?: return@mapNotNull null
                LiveItem(
                    id = obj.str("id", "eventId") ?: stream.hashCode().toString(),
                    title = title,
                    imageUrl = obj.str("poster", "image", "thumbnail", "poster_url", "backdrop"),
                    streamUrl = stream,
                    badge = fallbackBadge,
                )
            }
        }
    }

    /** Port of the site's FrameX stream extraction (most common shapes). */
    private fun extractStreamUrl(obj: JsonObject): String? {
        obj.str("proxyUrl", "streamUrl", "url", "playUrl", "hls", "m3u8")?.let {
            if (it.contains(".m3u8") || it.contains(".mp4")) return it
        }
        (obj["stream"] as? JsonObject)?.str("url", "proxyUrl")?.let { return it }
        val parts = obj["parts"]
        if (parts is kotlinx.serialization.json.JsonArray) {
            for (part in parts) {
                val partObj = part as? JsonObject ?: continue
                (partObj["stream"] as? JsonObject)?.str("url", "proxyUrl")?.let { return it }
                partObj.str("proxyUrl", "streamUrl", "url")?.let { return it }
            }
        }
        return null
    }
}

data class SearchPage(
    val items: List<TitleItem>,
    val hasMore: Boolean,
    val nextPage: Int?,
)
