package com.davex.movies.data.engine

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * On-device MovieBox engine.
 *
 * Resolves playback (and, later, downloads) directly from the phone, the
 * way the official app does: TR-signed requests through the apig gateway,
 * a visitor-login session, and the current app identity. Because the
 * requests leave from the user's own connection, MovieBox serves them —
 * the server-side API is masked by MovieBox's anti-datacenter wall, a
 * phone is not.
 *
 * Ported from the same recipe the Davex API uses server-side (visitor
 * login + gateway + signing), which itself matches the public
 * moviebox-internal-api client. The API remains the source for catalogue,
 * search, details, accounts and music; this engine is only the
 * playback key-turner, with the API path kept as fallback by callers.
 */
class MovieBoxEngine(context: Context) {

    data class EngineStream(
        val url: String,
        val resolution: Int = 0,
        val format: String = "",
        val size: Long = 0,
        val durationSec: Int = 0,
    )

    data class EngineSubtitle(val url: String, val lang: String = "", val label: String = "")

    data class EngineResult(
        val streams: List<EngineStream>,
        val signCookie: String = "",
        val subtitles: List<EngineSubtitle> = emptyList(),
    )

    private val prefs = context.applicationContext
        .getSharedPreferences("mb_engine", Context.MODE_PRIVATE)

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(16, TimeUnit.SECONDS)
        .build()

    private var token: String?
        get() = prefs.getString("token", null)
        set(value) = prefs.edit().putString("token", value).apply()

    private var tokenExp: Long
        get() = prefs.getLong("token_exp", 0L)
        set(value) = prefs.edit().putLong("token_exp", value).apply()

    private val deviceId: String
        get() {
            var id = prefs.getString("device_id", null)
            if (id == null) {
                val digits = (1..7).map { (0..9).random() }.joinToString("")
                id = "86820305$digits"
                prefs.edit().putString("device_id", id).apply()
            }
            return id
        }

    private val clientInfo: String by lazy {
        JSONObject().apply {
            put("package_name", "com.community.oneroom")
            put("version_name", "4.0.02")
            put("version_code", 50020126)
            put("os", "android")
            put("os_version", "14")
            put("install_ch", "ps")
            put("device_id", deviceId)
            put("install_store", "ps")
            put("gaid", "")
            put("brand", "Google")
            put("model", "Pixel 6")
            put("system_language", "en")
            put("net", "wifi")
            put("region", "IN")
            put("timezone", "Asia/Kolkata")
            put("sp_code", "404")
        }.toString()
    }

    // ── Signing lives in TrSigner (pure JVM, unit-tested) ───────────────

    private fun signedHeaders(method: String, url: String, body: String?, auth: Boolean): Map<String, String> {
        val ts = System.currentTimeMillis()
        val headers = mutableMapOf(
            "User-Agent" to "MovieBox/4.0.02 (Android 14; Pixel 6)",
            "Accept" to "application/json",
            "Content-Type" to "application/json;charset=UTF-8",
            "X-Client-Token" to TrSigner.clientToken(ts),
            "x-tr-signature" to TrSigner.trSignature(method, url, body, ts),
            "X-Client-Info" to clientInfo,
            "X-Client-Status" to "0",
            "X-Timestamp" to ts.toString(),
            "X-Sign-Version" to "2.0",
            "X-M-Version" to "4.0.02",
            "X-Play-Mode" to "2",
            "appid" to APP_ID,
            "region" to "IN",
            "lang" to "en",
            "os" to "android",
            "Referer" to "$BASE_URL/",
        )
        val current = token
        if (auth && current != null && System.currentTimeMillis() < tokenExp) {
            headers["Authorization"] = "Bearer $current"
        }
        return headers
    }

    // ── Gateway call ────────────────────────────────────────────────────

    private suspend fun call(
        method: String,
        path: String,
        params: Map<String, String> = emptyMap(),
        payload: JSONObject? = null,
        auth: Boolean = true,
    ): JSONObject = withContext(Dispatchers.IO) {
        val query = (params + ("host" to "apig.inmoviebox.com")).toSortedMap()
        val queryString = query.entries.joinToString("&") { "${it.key}=${it.value}" }
        val url = "$BASE_URL$path?$queryString"
        val body = payload?.toString()
        val builder = Request.Builder()
            .url(url)
            .headers(okhttp3.Headers.headersOf(*signedHeaders(method, url, body, auth)
                .flatMap { listOf(it.key, it.value) }.toTypedArray()))
        when (method.uppercase()) {
            "POST" -> builder.post((body ?: "").toRequestBody(JSON_MEDIA))
            "PUT" -> builder.put((body ?: "").toRequestBody(JSON_MEDIA))
            else -> builder.get()
        }
        http.newCall(builder.build()).execute().use { resp ->
            // Absorb refreshed session tokens exactly like the app does.
            resp.header("x-user")?.let { raw ->
                try {
                    val fresh = JSONObject(raw).optString("token")
                    if (fresh.isNotEmpty()) {
                        token = fresh
                        tokenExp = System.currentTimeMillis() + 50 * 60 * 1000
                    }
                } catch (_: Exception) {
                }
            }
            val text = resp.body?.string() ?: ""
            if (!resp.isSuccessful) {
                throw EngineException("gateway HTTP ${resp.code} for $path")
            }
            val json = try {
                JSONObject(text)
            } catch (_: Exception) {
                throw EngineException("gateway returned non-JSON for $path")
            }
            val code = if (json.has("code")) json.optInt("code", -1) else 0
            if (code != 0) {
                throw EngineException("gateway code $code for $path")
            }
            json
        }
    }

    class EngineException(message: String) : Exception(message)

    // ── Session ─────────────────────────────────────────────────────────

    suspend fun ensureSession(): Boolean {
        val current = token
        if (current != null && System.currentTimeMillis() < tokenExp) return true
        return try {
            val env = call(
                "POST",
                "/wefeed-mobile-bff/user-api/visitor-login",
                payload = JSONObject(),
                auth = false,
            )
            val data = env.optJSONObject("data") ?: return false
            val fresh = data.optString("token")
            if (fresh.isEmpty()) return false
            token = fresh
            tokenExp = System.currentTimeMillis() + 50 * 60 * 1000
            true
        } catch (_: Exception) {
            false
        }
    }

    // ── Playback resolution ─────────────────────────────────────────────

    /** Resolve playable streams for a subject; throws when nothing usable. */
    suspend fun resolveStreams(subjectId: String, season: Int = 0, episode: Int = 0): EngineResult {
        ensureSession()
        val params = mutableMapOf("subjectId" to subjectId)
        if (season > 0) params["se"] = season.toString()
        if (episode > 0) params["ep"] = episode.toString()
        for (path in listOf(
            "/wefeed-mobile-bff/subject-api/play-info/v2",
            "/wefeed-mobile-bff/subject-api/play-info",
        )) {
            try {
                val env = call("GET", path, params = params)
                val result = parsePlayInfo(env.optJSONObject("data") ?: env)
                if (result.streams.isNotEmpty()) return result
            } catch (_: Exception) {
                // Try the next play-info variant, then resources.
            }
        }
        val fromResources = resolveFromResources(subjectId, season, episode)
        if (fromResources.streams.isNotEmpty()) return fromResources
        throw EngineException("no streams resolved for $subjectId")
    }

    private suspend fun resolveFromResources(subjectId: String, season: Int, episode: Int): EngineResult {
        val params = mutableMapOf(
            "subjectId" to subjectId,
            "page" to "1",
            "perPage" to "20",
            "all" to "0",
            "startPosition" to "1",
            "endPosition" to "1",
            "pagerMode" to "2",
            "resolution" to "0",
            "isVip" to "true",
        )
        if (season > 0 || episode > 0) {
            params["se"] = season.toString()
            params["epFrom"] = episode.toString()
            params["epTo"] = episode.toString()
        }
        val env = call("GET", "/wefeed-mobile-bff/subject-api/resource/v2", params = params)
        val data = env.optJSONObject("data") ?: env
        val list = firstArray(data, "list", "resources", "items", "resourceList")
        val streams = mutableListOf<EngineStream>()
        if (list != null) {
            for (i in 0 until list.length()) {
                val item = list.optJSONObject(i) ?: continue
                val url = item.optString("url")
                if (url.isEmpty()) continue
                streams.add(
                    EngineStream(
                        url = url,
                        resolution = item.optInt("resolution", 0),
                        format = item.optString("format"),
                        size = item.optLong("size", 0),
                    )
                )
            }
        }
        return EngineResult(streams = streams, signCookie = data.optString("signCookie"))
    }

    private fun parsePlayInfo(data: JSONObject): EngineResult {
        val list = firstArray(data, "streamList", "streams", "stream_list")
        val streams = mutableListOf<EngineStream>()
        if (list != null) {
            for (i in 0 until list.length()) {
                val item = list.optJSONObject(i) ?: continue
                val url = item.optString("url")
                if (url.isEmpty()) continue
                streams.add(
                    EngineStream(
                        url = url,
                        resolution = item.optInt("resolution", item.optInt("quality", 0)),
                        format = item.optString("format"),
                        size = item.optLong("size", 0),
                        durationSec = item.optInt("duration", 0),
                    )
                )
            }
        }
        val subtitles = mutableListOf<EngineSubtitle>()
        val subs = firstArray(data, "subTitleList", "subtitleList", "subtitles")
        if (subs != null) {
            for (i in 0 until subs.length()) {
                val item = subs.optJSONObject(i) ?: continue
                val url = item.optString("url")
                if (url.isEmpty()) continue
                subtitles.add(
                    EngineSubtitle(
                        url = url,
                        lang = item.optString("language", item.optString("lang")),
                        label = item.optString("label", item.optString("language")),
                    )
                )
            }
        }
        return EngineResult(
            streams = streams,
            signCookie = data.optString("signCookie"),
            subtitles = subtitles,
        )
    }

    private fun firstArray(obj: JSONObject, vararg keys: String): JSONArray? {
        for (key in keys) {
            val value = obj.opt(key)
            if (value is JSONArray) return value
        }
        return null
    }

    companion object {
        private const val BASE_URL = "https://apig.inmoviebox.com"
        private const val APP_ID = "4U01pxRu278GqCZKY9"
        private val JSON_MEDIA = "application/json;charset=UTF-8".toMediaType()
    }
}
