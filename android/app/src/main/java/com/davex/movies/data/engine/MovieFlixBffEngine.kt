package com.davex.movies.data.engine

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * MovieFlix v1.0.3-compatible resolver.
 *
 * This is deliberately limited to the verified web BFF subject flow. It does
 * not use the Davex /play endpoint, the mobile gateway signer, Bingr, or a
 * hardcoded per-title URL. Runtime URLs returned by the BFF are preserved
 * byte-for-byte, including their query strings.
 */
class MovieFlixBffEngine(context: Context) {
    init {
        context.applicationContext
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun resolveStreams(
        subjectId: String,
        season: Int = 0,
        episode: Int = 0,
        preferDownload: Boolean = false,
        detailPath: String? = null,
    ): MovieBoxEngine.EngineResult {
        require(subjectId.isNotBlank()) { "subjectId is required" }
        val resolvedDetailPath = detailPath?.trim().orEmpty().ifBlank {
            resolveDetailPath(subjectId)
        }
        require(resolvedDetailPath.isNotBlank()) { "MovieFlix returned no detailPath" }

        val paths = if (preferDownload) {
            listOf("/wefeed-h5api-bff/subject/download", "/wefeed-h5api-bff/subject/play")
        } else {
            listOf("/wefeed-h5api-bff/subject/play", "/wefeed-h5api-bff/subject/download")
        }
        var lastFailure: Throwable? = null

        for (host in PLAYBACK_HOSTS) {
            val referer = playbackReferer(host, subjectId, resolvedDetailPath, season, episode)
            for (path in paths) {
                ensureActive()
                try {
                    val root = requestJson(
                        buildPlaybackRequest(
                            host = host,
                            path = path,
                            subjectId = subjectId,
                            detailPath = resolvedDetailPath,
                            season = season,
                            episode = episode,
                            referer = referer,
                        )
                    )
                    val payload = unwrap(root, "Playback")
                    if (payload.optBoolean("hasResource", true).not()) {
                        throw BffException("No video resource is available for this title.", 404)
                    }
                    val streams = parseStreams(payload)
                    if (streams.isNotEmpty()) {
                        val subtitles = parseCaptions(payload)
                        return MovieBoxEngine.EngineResult(
                            streams = streams,
                            subtitles = subtitles,
                        )
                    }
                    lastFailure = BffException("No streams in playback response from $host.", 404)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    lastFailure = failure
                    if (failure is BffException && failure.status in 400..499 && failure.status != 408 && failure.status != 429) {
                        // A provider error for this host/path is not repaired by
                        // retrying the same request; progress to the next path.
                        continue
                    }
                }
            }
        }
        throw lastFailure ?: BffException("No playable stream is available.", 404)
    }

    private suspend fun resolveDetailPath(subjectId: String): String {
        val url = API_BASE.toHttpUrl().newBuilder()
            .addPathSegments("wefeed-h5-bff/web/subject/detail")
            .addQueryParameter("subjectId", subjectId)
            .build()
        val request = Request.Builder()
            .url(url)
            .headers(commonHeaders("https://moviebox.ph/"))
            .get()
            .build()
        val root = requestJson(request)
        val subject = root.optJSONObject("subject")
            ?: root.optJSONObject("data")?.optJSONObject("subject")
            ?: unwrap(root, "Subject").optJSONObject("subject")
        val detailPath = subject?.optString("detailPath", "")?.trim().orEmpty()
        if (detailPath.isBlank()) throw BffException("Couldn't find this title on MovieBox.", 404)
        return detailPath
    }

    private fun buildPlaybackRequest(
        host: String,
        path: String,
        subjectId: String,
        detailPath: String,
        season: Int,
        episode: Int,
        referer: String,
    ): Request {
        val url = host.toHttpUrl().newBuilder()
            .addPathSegments(path.removePrefix("/"))
            .addQueryParameter("subjectId", subjectId)
            .addQueryParameter("se", season.toString())
            .addQueryParameter("ep", episode.toString())
            .addQueryParameter("detailPath", detailPath)
            .build()
        return Request.Builder()
            .url(url)
            .headers(playbackHeaders(referer))
            .header("Cookie", "uuid=${UUID.randomUUID()}")
            .get()
            .build()
    }

    private suspend fun requestJson(request: Request): JSONObject {
        var lastFailure: Throwable? = null
        repeat(MAX_ATTEMPTS) { attempt ->
            ensureActive()
            try {
                cancellableCall(request).use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        val failure = BffException(errorMessage(body, response.code), response.code)
                        if (!retryable(response.code) || attempt == MAX_ATTEMPTS - 1) throw failure
                        lastFailure = failure
                    } else {
                        if (body.isBlank()) throw BffException("Empty MovieFlix response.", 502)
                        return parseJson(body)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                if (failure is BffException && !retryable(failure.status)) throw failure
                lastFailure = failure
                if (attempt == MAX_ATTEMPTS - 1) throw failure
            }
            delay(RETRY_DELAY_MS * (attempt + 1))
        }
        throw lastFailure ?: BffException("MovieFlix request failed.", 502)
    }

    private suspend fun cancellableCall(request: Request): Response =
        suspendCancellableCoroutine { continuation ->
            val call = http.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (continuation.isActive) continuation.resume(response)
                    else response.close()
                }
            })
        }

    private fun parseStreams(payload: JSONObject): List<MovieBoxEngine.EngineStream> {
        val arrays = listOf("streams", "downloads", "hls", "dash")
        val entries = arrays.flatMap { key -> collectObjects(payload, key) }
        return entries.mapNotNull { item ->
            val url = firstString(item, "url", "src", "file", "link") ?: return@mapNotNull null
            if (url.isBlank()) return@mapNotNull null
            val resolution = firstInt(item, "resolutions", "resolution", "quality")
            val format = firstString(item, "format", "type", "mime")?.lowercase().orEmpty()
            MovieBoxEngine.EngineStream(url = url, resolution = resolution, format = format)
        }.distinctBy { it.url }.sortedBy { it.resolution }
    }

    private fun parseCaptions(payload: JSONObject): List<MovieBoxEngine.EngineSubtitle> =
        collectObjects(payload, "captions").mapNotNull { item ->
            val url = firstString(item, "url") ?: return@mapNotNull null
            if (url.isBlank()) return@mapNotNull null
            MovieBoxEngine.EngineSubtitle(
                url = url,
                lang = firstString(item, "language", "lang", "code").orEmpty(),
                label = firstString(item, "label", "language", "name").orEmpty(),
            )
        }.distinctBy { it.url }

    private fun collectObjects(root: JSONObject, key: String): List<JSONObject> {
        val values = mutableListOf<JSONObject>()
        fun collect(value: Any?) {
            when (value) {
                is JSONObject -> {
                    value.optJSONArray(key)?.let { array ->
                        for (index in 0 until array.length()) array.optJSONObject(index)?.let(values::add)
                    }
                    value.optJSONObject("data")?.let(::collect)
                }
                is JSONArray -> for (index in 0 until value.length()) collect(value.opt(index))
            }
        }
        collect(root)
        return values
    }

    private fun unwrap(root: JSONObject, label: String): JSONObject {
        if (root.has("code") && root.optInt("code", 0) != 0) {
            throw BffException(root.optString("message", "$label provider error"), root.optInt("code", 502))
        }
        val data = root.optJSONObject("data")
        return data ?: root
    }

    private fun parseJson(body: String): JSONObject =
        try {
            JSONObject(body)
        } catch (error: Exception) {
            throw BffException("Malformed MovieFlix response.", 502, error)
        }

    private fun commonHeaders(referer: String) = okhttp3.Headers.Builder()
        .add("Accept", "application/json")
        .add("Accept-Language", "en-GB,en-US;q=0.9,en;q=0.8")
        .add("X-Client-Info", "{\"timezone\":\"Africa/Nairobi\"}")
        .add("X-Request-Lang", "en")
        .add("Referer", referer)
        .add("Origin", "https://moviebox.ph")
        .add("User-Agent", USER_AGENT)
        .build()

    private fun playbackHeaders(referer: String) = okhttp3.Headers.Builder()
        .add("Accept", "application/json")
        .add("Accept-Language", "en-GB,en-US;q=0.9,en;q=0.8")
        .add("Cache-Control", "no-cache")
        .add("Pragma", "no-cache")
        .add("Sec-CH-UA", "\"Chromium\";v=\"139\", \"Not;A=Brand\";v=\"99\"")
        .add("Sec-CH-UA-Mobile", "?0")
        .add("Sec-CH-UA-Platform", "\"Linux\"")
        .add("Sec-Fetch-Dest", "empty")
        .add("Sec-Fetch-Mode", "cors")
        .add("Sec-Fetch-Site", "same-origin")
        .add("X-Client-Info", "{\"timezone\":\"Africa/Nairobi\"}")
        .add("User-Agent", USER_AGENT)
        .add("Referer", referer)
        .build()

    private fun playbackReferer(host: String, subjectId: String, detailPath: String, season: Int, episode: Int): String {
        val base = host.toHttpUrl().newBuilder()
            .addPathSegments("spa/videoPlayPage/movies/${Uri.encode(detailPath)}")
            .addQueryParameter("id", subjectId)
            .addQueryParameter("detailSe", if (season > 0) season.toString() else "")
            .addQueryParameter("detailEp", if (episode > 0) episode.toString() else "")
            .addQueryParameter("lang", "en")
            .build()
        return base.toString()
    }

    private fun firstString(item: JSONObject, vararg keys: String): String? =
        keys.asSequence().mapNotNull { key -> item.optString(key, "").takeIf { it.isNotBlank() } }.firstOrNull()

    private fun firstInt(item: JSONObject, vararg keys: String): Int {
        for (key in keys) {
            val value = item.opt(key)
            when (value) {
                is Number -> if (value.toInt() > 0) return value.toInt()
                is String -> Regex("\\d+").find(value)?.value?.toIntOrNull()?.let { if (it > 0) return it }
                is JSONArray -> for (index in 0 until value.length()) {
                    value.optInt(index, 0).takeIf { it > 0 }?.let { return it }
                }
            }
        }
        return 0
    }

    private fun errorMessage(body: String, code: Int): String =
        runCatching { JSONObject(body).optString("message", "MovieFlix request failed ($code)") }
            .getOrDefault("MovieFlix request failed ($code)")

    private suspend fun ensureActive() {
        if (!kotlinx.coroutines.currentCoroutineContext().isActive) throw CancellationException("cancelled")
    }

    private fun retryable(status: Int): Boolean = status == 408 || status == 429 || status in 500..599

    private class BffException(message: String, val status: Int, cause: Throwable? = null) : IOException(message, cause)

    companion object {
        private const val API_BASE = "https://h5.aoneroom.com/"
        private const val USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/139.0.0.0 Safari/537.36"
        private const val MAX_ATTEMPTS = 2
        private const val RETRY_DELAY_MS = 250L
        private val PLAYBACK_HOSTS = listOf(
            "https://123movienow.cc",
            "https://moviebox.ph",
            "https://movie-box.co",
            "https://moviebox.net",
            "https://filmboom.top",
        )
    }
}
