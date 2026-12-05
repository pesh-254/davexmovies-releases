package com.davex.movies.data.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Bingr fallback client — used when the on-device MovieBox engine
 * returns no streams (or throws, e.g. gateway HTTP 400 on
 * /wefeed-mobile-bff/subject-api/resource/v2).
 *
 * Ported from the Rocker source code's BingrApi.kt (app.moviebox.data),
 * adapted to this app's engine types: [streams] returns a
 * [MovieBoxEngine.EngineResult] so PlayerActivity's quality-selection,
 * subtitle and resume code is reused unchanged.
 *
 * Metadata endpoints (all on https://api.bingr.one/api, NOT
 * Cloudflare-blocked):
 *   GET  /search?q=&page=            -> { page, total_pages, results: [...] }
 *   GET  /details/{movie|tv}/{id}     -> full TMDB-backed metadata
 *
 * Stream resolution: the POST /api/stream endpoint is fronted by
 * Cloudflare and hard-blocks non-browser clients (HTTP 403, TLS
 * fingerprint based — header spoofing does NOT bypass it). Instead,
 * fetch the public watch-page HTML (GET, returns 200) which embeds
 * the playable stream URL, then extract it:
 *
 *   Movie : GET https://bingr.one/watch/movie/{id}
 *   TV    : GET https://bingr.one/watch/tv/{id}/{season}/{episode}
 *
 * The embedded URL is a Cloudflare-Workers HLS bridge wrapping a
 * signed m3u8:
 *   https://dash-hls-bridge.<...>.workers.dev/?url=<encoded master.m3u8>&Policy=...&Signature=...&Key-Pair-Id=...
 * It is directly playable in ExoPlayer (HLS). The URL appears in the
 * page both HTML-escaped (&amp;) and JS-escaped (\u0026); both are
 * normalised to a clean URL. Playback needs the browser User-Agent +
 * Referer: https://bingr.one/ — see [EnginePlayback.setBingrHeaders].
 *
 * No signing, no tokens — plain HTTP with a browser-like User-Agent.
 * Bingr ids are NOT MovieBox subjectIds: callers must resolve the
 * Bingr id at runtime by title/year search ([resolveStreamsForTitle]).
 */
class BingrApi {

    data class BingrHit(
        val id: String,
        val title: String,
        val isSeries: Boolean,
        val year: String?,
    )

    private val apiBase = "https://api.bingr.one/api"
    private val site = "https://bingr.one"

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private fun baseHeaders(): Map<String, String> = mapOf(
        "User-Agent" to USER_AGENT,
        "Origin" to site,
        "Referer" to "$site/",
    )

    private fun Map<String, String>.toHeaders() = okhttp3.Headers.Builder().apply {
        this@toHeaders.forEach { (k, v) -> add(k, v) }
    }.build()

    // ---------------- low-level HTTP ----------------

    private suspend fun getJson(url: String): JSONObject = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).headers(baseHeaders().toHeaders()).get().build()
        client.newCall(request).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw RuntimeException("Bingr HTTP ${resp.code}: $text")
            JSONObject(text)
        }
    }

    /** Fetches a raw HTML page (the watch page). Returns the body text, or throws on HTTP error. */
    private suspend fun getHtml(url: String): String = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Referer", "$site/")
            .get()
            .build()
        client.newCall(request).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw RuntimeException("Bingr HTTP ${resp.code}")
            text
        }
    }

    // ---------------- public endpoints ----------------

    /** Bingr search by title. Returns raw hits; use [pickHit] to match one. */
    suspend fun search(query: String, page: Int = 1): List<BingrHit> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val json = getJson("$apiBase/search?q=$encoded&page=$page")
        val results = json.optJSONArray("results")
            ?: json.optJSONObject("data")?.optJSONArray("results")
            ?: return emptyList()
        return (0 until results.length()).mapNotNull { i ->
            val obj = results.optJSONObject(i) ?: return@mapNotNull null
            val id = when (val raw = obj.opt("id")) {
                null, JSONObject.NULL -> return@mapNotNull null
                else -> raw.toString()
            }.ifBlank { return@mapNotNull null }
            val year = when (val raw = obj.opt("year")) {
                null, JSONObject.NULL -> null
                else -> raw.toString().take(4)
            }?.ifBlank { null }
            BingrHit(
                id = id,
                title = obj.optString("title").ifBlank { "Unknown" },
                isSeries = obj.optString("type") == "tv",
                year = year,
            )
        }
    }

    /**
     * Picks the Bingr hit for a title: exact title match first (after
     * normalising case/punctuation), preferring a year match when a
     * year is known, and preferring the requested movie/series type.
     * Returns null when nothing matches exactly — never guesses a
     * different title, so the player cannot play the wrong film.
     */
    fun pickHit(hits: List<BingrHit>, title: String, year: String?, isSeries: Boolean): BingrHit? {
        if (hits.isEmpty() || title.isBlank()) return null
        val wanted = normalizeTitle(title)
        val typed = hits.filter { it.isSeries == isSeries }.ifEmpty { hits }
        val exact = typed.filter { normalizeTitle(it.title) == wanted }
        if (exact.isEmpty()) return null
        val wantedYear = year?.take(4)?.takeIf { it.all { c -> c.isDigit() } }
        if (wantedYear != null) {
            exact.firstOrNull { it.year?.take(4) == wantedYear }?.let { return it }
        }
        return exact.first()
    }

    /**
     * Full fallback path for one title: search Bingr by title/year,
     * then resolve its watch-page stream. Returns null when Bingr
     * has no exact match or no playable stream — the caller then
     * shows the combined MovieBox+Bingr failure.
     */
    suspend fun resolveStreamsForTitle(
        title: String,
        year: String?,
        isSeries: Boolean,
        season: Int = 0,
        episode: Int = 0,
    ): MovieBoxEngine.EngineResult? {
        val hits = try {
            search(title)
        } catch (_: Exception) {
            return null
        }
        val hit = pickHit(hits, title, year, isSeries) ?: return null
        val result = streams(hit.id, isSeries, season, episode)
        return result.takeIf { it.streams.isNotEmpty() }
    }

    /**
     * Resolves playable streams by fetching the Bingr watch page for
     * the title (or the specific TV episode) and extracting the
     * embedded HLS bridge URL. Never throws — an empty result means
     * Bingr has nothing playable for this title/episode.
     */
    suspend fun streams(
        bingrId: String,
        isSeries: Boolean,
        season: Int = 0,
        episode: Int = 0,
    ): MovieBoxEngine.EngineResult {
        val watchUrl = if (isSeries) {
            val s = if (season > 0) season else 1
            val e = if (episode > 0) episode else 1
            "$site/watch/tv/$bingrId/$s/$e"
        } else {
            "$site/watch/movie/$bingrId"
        }
        val html = try {
            getHtml(watchUrl)
        } catch (_: Exception) {
            return MovieBoxEngine.EngineResult(streams = emptyList())
        }
        val streams = extractStreamUrls(html).map { raw ->
            val url = normalizeStreamUrl(raw)
            MovieBoxEngine.EngineStream(
                url = url,
                resolution = resolutionFromUrl(url),
                format = "hls",
            )
        }.sortedByDescending { it.resolution }
        return MovieBoxEngine.EngineResult(streams = streams)
    }

    companion object {
        /** Browser User-Agent used for Bingr API + watch-page requests and for HLS playback. */
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120.0.0.0 Safari/537.36"

        /** Finds every Cloudflare-Workers HLS bridge URL embedded in watch-page HTML. */
        fun extractStreamUrls(html: String): List<String> =
            Regex("""https://dash-hls-bridge[^"'<>\s]+""")
                .findAll(html)
                .map { it.value }
                .distinct()
                .toList()

        /**
         * Cleans a raw extracted URL: strips trailing escape/quote
         * artifacts and decodes the param separator, which appears
         * HTML-escaped (&amp;) or JS-escaped (\u0026).
         */
        fun normalizeStreamUrl(raw: String): String {
            var u = raw.trimEnd('\\', '"', '\'', '<', '>')
            // JS-escaped separator: one or more backslashes followed by u0026 -> &
            u = u.replace(Regex("""\\+u0026"""), "&")
            // HTML-escaped separator: &amp; -> &
            u = u.replace("&amp;", "&")
            return u
        }

        /**
         * Derives the resolution from the inner m3u8 segment:
         * dash/{id}_{s}_{e}_{quality}_{codec}_{bitrate}. Falls back to
         * a bare quality marker (e.g. _1080p_) in the URL, else 0
         * (unknown — the player then plays the first stream).
         */
        fun resolutionFromUrl(url: String): Int {
            val dash = Regex("""dash[%2F/][0-9]+_[0-9]+_[0-9]+_(\d{3,4})_""").find(url)
            dash?.groupValues?.get(1)?.toIntOrNull()?.let { return it }
            val bare = Regex("""[_-](2160|1440|1080|720|540|480|360)[pP]?[_-]""").find(url)
            return bare?.groupValues?.get(1)?.toIntOrNull() ?: 0
        }

        /** Lowercase, punctuation-free title for exact matching. */
        fun normalizeTitle(title: String): String =
            title.lowercase()
                .replace(Regex("[^a-z0-9]+"), " ")
                .trim()
                .replace(Regex("\\s+"), " ")
    }
}
