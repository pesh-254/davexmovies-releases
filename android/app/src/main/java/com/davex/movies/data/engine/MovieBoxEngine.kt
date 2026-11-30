package com.davex.movies.data.engine

import android.content.Context
import android.util.Log
import com.davex.movies.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString.Companion.decodeBase64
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
        /** This stream's own CloudFront signCookie (play-info issues one per stream). */
        val signCookie: String = "",
    )

    data class EngineSubtitle(val url: String, val lang: String = "", val label: String = "")

    data class EngineResult(
        val streams: List<EngineStream>,
        val signCookie: String = "",
        val subtitles: List<EngineSubtitle> = emptyList(),
    )

    private val prefs = context.applicationContext
        .getSharedPreferences("mb_engine", Context.MODE_PRIVATE)

    init {
        EngineDiagnostics.init(context)
    }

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
            "x-tr-signature" to TrSigner.trSignature(
                method,
                url,
                body,
                ts,
                BuildConfig.MOVIEBOX_HMAC_KEY_B64,
            ),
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
        val query = (params + ("host" to API_HOST)).toSortedMap()
        val url = "$BASE_URL$path".toHttpUrl().newBuilder().apply {
            query.forEach { (name, value) -> addQueryParameter(name, value) }
        }.build().toString()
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
        val response = try {
            http.newCall(builder.build()).execute()
        } catch (error: Exception) {
            EngineDiagnostics.record(
                "http",
                "$method $path -> ${error.javaClass.simpleName}: ${error.message}",
            )
            throw error
        }
        response.use { resp ->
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
                EngineDiagnostics.record("http", "$method $path -> HTTP ${resp.code}")
                val detail = runCatching { JSONObject(text).optString("msg") }
                    .getOrNull()?.takeIf { it.isNotBlank() }?.take(160)
                throw EngineException(
                    "gateway HTTP ${resp.code} for $path" + (detail?.let { ": $it" } ?: "")
                )
            }
            val json = try {
                JSONObject(text)
            } catch (_: Exception) {
                EngineDiagnostics.record("http", "$method $path -> non-JSON response")
                throw EngineException("gateway returned non-JSON for $path")
            }
            val code = if (json.has("code")) json.optInt("code", -1) else 0
            if (code != 0 && code != 200) {
                EngineDiagnostics.record("http", "$method $path -> gateway code $code")
                throw EngineException("gateway code $code for $path")
            }
            if (path.contains("play-info") || path.contains("resource")) {
                EngineDiagnostics.record("http", "$method $path -> HTTP ${resp.code}")
            }
            json
        }
    }

    class EngineException(message: String, cause: Throwable? = null) : Exception(message, cause)

    // ── Session ─────────────────────────────────────────────────────────

    suspend fun ensureSession(): Boolean {
        val current = token
        if (current != null && System.currentTimeMillis() < tokenExp) return true
        EngineDiagnostics.record("session", "visitor login start")
        return try {
            val env = call(
                "POST",
                "/wefeed-mobile-bff/user-api/visitor-login",
                payload = JSONObject()
                    .put("device_id", deviceId)
                    .put("deviceId", deviceId),
                auth = false,
            )
            val data = env.optJSONObject("data") ?: run {
                Log.w(TAG, "MovieBox visitor login response contained no data object")
                EngineDiagnostics.record("session", "visitor login fail: no data object")
                return false
            }
            val fresh = data.optString("token")
            if (fresh.isEmpty()) {
                Log.w(TAG, "MovieBox visitor login response contained no token")
                EngineDiagnostics.record("session", "visitor login fail: no token in response")
                return false
            }
            token = fresh
            tokenExp = System.currentTimeMillis() + 50 * 60 * 1000
            EngineDiagnostics.record("session", "visitor login ok")
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "MovieBox visitor login failed: ${error.message}")
            EngineDiagnostics.record(
                "session",
                "visitor login fail: ${error.javaClass.simpleName}: ${error.message}",
            )
            false
        }
    }

    /**
     * Fetch the MovieBox Music category using the first-party APK contract:
     * POST home/v2/get-list with categoryId, page and pageSize.
     */
    suspend fun musicCategory(page: Int = 1): JSONObject {
        if (!ensureSession()) throw EngineException("could not establish MovieBox session")
        return call(
            "POST",
            "/home/v2/get-list",
            payload = JSONObject()
                .put("categoryId", 4)
                .put("page", page.coerceAtLeast(1))
                .put("pageSize", 24),
        )
    }

    /** Search MovieBox subjects using the authorized backend's current POST contract. */
    suspend fun searchMusicSubjects(query: String, page: Int = 1): JSONObject {
        if (!ensureSession()) throw EngineException("could not establish MovieBox session")
        val safePage = page.coerceAtLeast(1)
        val payload = JSONObject()
            .put("keyword", query)
            .put("page", safePage)
            .put("perPage", 20)
            .put("pageSize", 20)
            .put("subjectType", 0)
            .put("type", 0)
            .put("q", query)
        val v2 = runCatching {
            call("POST", "/wefeed-mobile-bff/subject-api/search/v2", payload = payload)
        }.getOrNull()
        if (v2 != null && (!v2.has("code") || v2.optInt("code", -1) == 0)) return v2
        return call("POST", "/wefeed-mobile-bff/subject-api/search", payload = payload)
    }

    // ── Playback resolution ─────────────────────────────────────────────

    /** Resolve playable streams for a subject; throws when nothing usable. */
    suspend fun resolveStreams(subjectId: String, season: Int = 0, episode: Int = 0): EngineResult {
        EngineDiagnostics.record("resolve", "start subject=$subjectId se=$season ep=$episode")
        if (!ensureSession()) {
            EngineDiagnostics.record("resolve", "fail: no session")
            throw EngineException("MovieBox guest login failed; see app log for gateway status")
        }
        val params = mutableMapOf("subjectId" to subjectId)
        if (season > 0) params["se"] = season.toString()
        if (episode > 0) params["ep"] = episode.toString()
        var lastFailure: Exception? = null
        for (path in listOf(
            "/wefeed-mobile-bff/subject-api/play-info/v2",
            "/wefeed-mobile-bff/subject-api/play-info",
        )) {
            val label = if (path.endsWith("/v2")) "v2" else "v1"
            try {
                val env = call("GET", path, params = params)
                val result = parsePlayInfo(env.optJSONObject("data") ?: env)
                val hasCookie = result.signCookie.isNotBlank() ||
                    result.streams.any { it.signCookie.isNotBlank() }
                EngineDiagnostics.record(
                    "play-info",
                    "$label streams=${result.streams.size} cookie=${if (hasCookie) "yes" else "no"} subs=${result.subtitles.size}",
                )
                if (result.streams.isNotEmpty()) {
                    EngineDiagnostics.record("resolve", "ok via play-info $label")
                    return result
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                lastFailure = error
                EngineDiagnostics.record("play-info", "$label fail: ${error.message}")
                Log.w(TAG, "MovieBox resolver failed at $path: ${error.message}")
            }
        }
        try {
            val fromResources = resolveFromResources(subjectId, season, episode)
            if (fromResources.streams.isNotEmpty()) {
                EngineDiagnostics.record("resolve", "ok via resource")
                return fromResources
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            lastFailure = error
            EngineDiagnostics.record("resource", "fail: ${error.message}")
            Log.w(TAG, "MovieBox resource resolver failed: ${error.message}")
        }
        EngineDiagnostics.record(
            "resolve",
            "fail: no streams" + (lastFailure?.let { " (last: ${it.message})" } ?: ""),
        )
        throw EngineException(
            lastFailure?.let { "MovieBox stream resolution failed: ${it.message}" }
                ?: "MovieBox returned no playable streams for $subjectId",
            lastFailure,
        )
    }

    private suspend fun resolveFromResources(subjectId: String, season: Int, episode: Int): EngineResult {
        EngineDiagnostics.record("resource", "attempt se=$season ep=$episode")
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
                // Resources name the file under resourceLink/downloadUrl
                // before the plain url key (same order as the server).
                val url = item.optString("resourceLink")
                    .ifEmpty { item.optString("downloadUrl") }
                    .ifEmpty { item.optString("url") }
                if (url.isEmpty()) continue
                // Resources are direct files (no manifest derivation),
                // but the notice clip is parked here too — drop it.
                if (EngineManifest.looksLikeNoticeUrl(url)) continue
                streams.add(
                    EngineStream(
                        url = url,
                        resolution = item.optInt("resolution", 0),
                        format = item.optString("format"),
                        size = item.optLong("size", 0),
                        signCookie = itemSignCookie(item),
                    )
                )
            }
        }
        val resultCookie = streams.firstOrNull()?.signCookie?.takeIf { it.isNotEmpty() }
            ?: data.optString("signCookie")
        EngineDiagnostics.record(
            "resource",
            "streams=${streams.size} cookie=${if (resultCookie.isNotBlank()) "yes" else "no"}",
        )
        return EngineResult(
            streams = streams,
            signCookie = resultCookie,
        )
    }

    /** A stream item's own signCookie (play-info/resource issue one per item). */
    private fun itemSignCookie(item: JSONObject): String =
        item.optString("signCookie")
            .ifEmpty { item.optString("sign_cookie") }
            .ifEmpty { item.optString("cookie") }

    private fun parsePlayInfo(data: JSONObject): EngineResult {
        val list = firstArray(data, "streamList", "streams", "stream_list")
        val streams = mutableListOf<EngineStream>()
        if (list != null) {
            for (i in 0 until list.length()) {
                val item = list.optJSONObject(i) ?: continue
                val url = item.optString("url")
                val itemCookie = itemSignCookie(item)
                val resolution = item.optInt("resolution", item.optInt("quality", 0))
                val size = item.optLong("size", 0)
                val durationSec = item.optInt("duration", 0)
                // The item url is often only the in-app notice clip; the
                // real content is the DASH manifest hidden in the item's
                // own signCookie (the server's _join_play_info_streams
                // applies this exact transform order):
                //   a. cookie-derived manifest wins,
                //   b. a bare .mpd/.m3u8 url plays as-is with the cookie,
                //   c. a notice-clip url with no manifest is dropped,
                //   d. anything else is a direct file + its cookie.
                val manifest = EngineManifest.dashManifestFromSignCookie(itemCookie)
                when {
                    manifest.isNotEmpty() -> streams.add(
                        EngineStream(
                            url = manifest,
                            resolution = resolution,
                            format = "dash",
                            size = size,
                            durationSec = durationSec,
                            signCookie = itemCookie,
                        )
                    )
                    url.isEmpty() -> Unit
                    EngineManifest.isManifestUrl(url) -> streams.add(
                        EngineStream(
                            url = url,
                            resolution = resolution,
                            format = item.optString("format"),
                            size = size,
                            durationSec = durationSec,
                            signCookie = itemCookie,
                        )
                    )
                    EngineManifest.looksLikeNoticeUrl(url) -> Unit
                    else -> streams.add(
                        EngineStream(
                            url = url,
                            resolution = resolution,
                            format = item.optString("format"),
                            size = size,
                            durationSec = durationSec,
                            signCookie = itemCookie,
                        )
                    )
                }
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
            // Legacy fallback only: callers should prefer the picked
            // stream's own signCookie.
            signCookie = streams.firstOrNull()?.signCookie?.takeIf { it.isNotEmpty() }
                ?: data.optString("signCookie"),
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
        private const val BASE_URL = "https://api6.aoneroom.com"
        private const val API_HOST = "api6.aoneroom.com"
        private const val APP_ID = "4U01pxRu278GqCZKY9"
        private const val TAG = "MovieBoxEngine"
        private val JSON_MEDIA = "application/json;charset=UTF-8".toMediaType()
    }
}

/**
 * Pure-JVM helpers for turning play-info items into playable streams,
 * mirroring the Davex API's `_dash_manifest_from_sign_cookie` and
 * `_looks_like_notice_url`. Kept free of Android APIs (okio Base64 and
 * kotlinx.serialization instead of android.util.Base64 / org.json) so
 * JVM unit tests pin them — see EngineManifestTest.
 */
object EngineManifest {

    /**
     * Derive the sacdn DASH manifest URL from a CloudFront signCookie.
     *
     * Play-info streams whose `url` is only the in-app notice clip still
     * carry a usable manifest: the `CloudFront-Policy` cookie is a
     * custom-base64 JSON policy whose `Statement[0].Resource` names the
     * DASH prefix (https://sacdn.hakunaymatata.com/dash/<id>/ plus a
     * trailing wildcard character).
     * Decoding it recovers `<prefix>/index.mpd`, which plays with the
     * same cookie. Returns "" when the cookie has no decodable policy.
     */
    fun dashManifestFromSignCookie(signCookie: String): String {
        if (signCookie.isBlank()) return ""
        for (part in signCookie.split(';')) {
            val trimmed = part.trim()
            val eq = trimmed.indexOf('=')
            if (eq < 0) continue
            if (trimmed.substring(0, eq) != "CloudFront-Policy") continue
            val value = trimmed.substring(eq + 1).trim()
            if (value.isEmpty()) continue
            // CloudFront custom base64: '+' -> '-', '=' -> '_', '/' -> '~'.
            val normalized = value.replace('-', '+').replace('_', '=').replace('~', '/')
            val padded = normalized + "=".repeat((4 - normalized.length % 4) % 4)
            val decoded = runCatching { padded.decodeBase64()?.utf8() }.getOrNull()
                ?: continue
            val resource = runCatching {
                Json.parseToJsonElement(decoded)
                    .jsonObject["Statement"]
                    ?.jsonArray?.getOrNull(0)
                    ?.jsonObject?.get("Resource")
                    ?.jsonPrimitive?.content
            }.getOrNull() ?: continue
            val base = resource.trimEnd('*').trimEnd('/')
            if (base.startsWith("http://") || base.startsWith("https://")) {
                return "$base/index.mpd"
            }
        }
        return ""
    }

    /** True for the host/path upstream parks its in-app notice clip on. */
    fun looksLikeNoticeUrl(url: String): Boolean {
        val uri = runCatching { java.net.URI(url.trim()) }.getOrNull() ?: return false
        val host = uri.host?.lowercase() ?: return false
        val path = (uri.path ?: "").lowercase()
        val hostHit = host == "macdn.aoneroom.com" || host.endsWith(".macdn.aoneroom.com")
        return hostHit && path.contains("/other/")
    }

    /** True when the URL path names a DASH/HLS manifest (.mpd / .m3u8). */
    fun isManifestUrl(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return path.endsWith(".mpd") || path.endsWith(".m3u8")
    }
}
