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

    /**
     * One upstream gateway. The Davex API's own mobile client tries the
     * apig gateway FIRST and falls back to its api6-based client; the
     * engine mirrors that order — same signing, same identity, only the
     * host changes. Sessions are per-gateway (a token issued by one is
     * not presented to the other).
     */
    private data class Gateway(val base: String, val host: String, val tag: String)

    private val gateways = listOf(
        Gateway("https://apig.inmoviebox.com", "apig.inmoviebox.com", "apig"),
        Gateway("https://api6.aoneroom.com", "api6.aoneroom.com", "api6"),
    )

    private fun tokenOf(gateway: Gateway): String? {
        prefs.getString("token_${gateway.tag}", null)?.let { return it }
        // Pre-2.1.7 builds kept a single (api6) token under "token".
        return if (gateway.tag == "api6") prefs.getString("token", null) else null
    }

    private fun tokenExpOf(gateway: Gateway): Long {
        val fresh = prefs.getLong("token_exp_${gateway.tag}", 0L)
        if (fresh > 0L) return fresh
        return if (gateway.tag == "api6") prefs.getLong("token_exp", 0L) else 0L
    }

    private fun saveToken(gateway: Gateway, value: String, exp: Long) {
        prefs.edit()
            .putString("token_${gateway.tag}", value)
            .putLong("token_exp_${gateway.tag}", exp)
            .apply()
    }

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

    private fun signedHeaders(
        gateway: Gateway,
        method: String,
        url: String,
        body: String?,
        auth: Boolean,
    ): Map<String, String> {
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
            "Referer" to "${gateway.base}/",
        )
        val current = tokenOf(gateway)
        if (auth && current != null && System.currentTimeMillis() < tokenExpOf(gateway)) {
            headers["Authorization"] = "Bearer $current"
        }
        return headers
    }

    // ── Gateway call ────────────────────────────────────────────────────

    private suspend fun call(
        gateway: Gateway,
        method: String,
        path: String,
        params: Map<String, String> = emptyMap(),
        payload: JSONObject? = null,
        auth: Boolean = true,
    ): JSONObject = withContext(Dispatchers.IO) {
        // The ?host= routing parameter is an APIG convention — the
        // server's apig client sends it, its api6 client never does.
        // Sending host=api6.aoneroom.com to api6 made resource/v2
        // answer HTTP 400 (an outright param rejection) while other
        // calls tolerated it, so only apig calls carry it now.
        val query = (
            if (gateway.tag == "apig") params + ("host" to gateway.host) else params
            ).toSortedMap()
        val url = "${gateway.base}$path".toHttpUrl().newBuilder().apply {
            query.forEach { (name, value) -> addQueryParameter(name, value) }
        }.build().toString()
        val body = payload?.toString()
        val builder = Request.Builder()
            .url(url)
            .headers(okhttp3.Headers.headersOf(*signedHeaders(gateway, method, url, body, auth)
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
                        saveToken(
                            gateway,
                            fresh,
                            System.currentTimeMillis() + 50 * 60 * 1000,
                        )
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
            // Response SHAPE for the playback calls: which keys and
            // list fields the gateway actually returned (names/counts
            // only — never values, tokens, cookies or signed URLs), so
            // an "empty" answer can be told apart from a parse miss.
            when {
                path.contains("play-info") -> logShape("play-info", gateway, json)
                path.contains("resource") -> logShape("resource", gateway, json)
                path.endsWith("subject-api/get") -> logShape("detail", gateway, json)
            }
            json
        }
    }

    /** Compact shape line for one gateway response (see call()). */
    private fun logShape(stage: String, gateway: Gateway, env: JSONObject) {
        val listKeys = when (stage) {
            "play-info" -> listOf("streams", "streamList", "stream_list", "dash", "subTitleList")
            "detail" -> listOf("resourceDetectors", "resource_detectors")
            else -> listOf("list", "items", "resources", "resourceList")
        }
        val data = env.optJSONObject("data")
        fun keysOf(obj: JSONObject?, cap: Int = 8): String {
            if (obj == null) return "-"
            val names = mutableListOf<String>()
            val iterator = obj.keys()
            while (iterator.hasNext() && names.size < cap) names.add(iterator.next())
            return names.joinToString(",")
        }
        fun countIn(obj: JSONObject?, key: String): String {
            if (obj == null) return "-"
            return when (val value = obj.opt(key)) {
                is JSONArray -> value.length().toString()
                else -> "-"
            }
        }
        val counts = listKeys.joinToString(" ") { key ->
            "$key=${countIn(data, key)}/${countIn(env, key)}"
        }
        val cookie = if (deepHasCookie(env)) "yes" else "no"
        // For the detail call, also name the KEYS inside the first
        // resource detector and its first resolution entry (names
        // only, never values): a detector that parses as zero streams
        // can then be told apart from a field-name miss in one shot.
        var detectorKeys = ""
        if (stage == "detail") {
            val detectors = data?.optJSONArray("resourceDetectors")
                ?: data?.optJSONArray("resource_detectors")
                ?: env.optJSONArray("resourceDetectors")
                ?: env.optJSONArray("resource_detectors")
            val detector = detectors?.optJSONObject(0)
            if (detector != null) {
                detectorKeys = " det0[${keysOf(detector, 14)}]"
                val entries = detector.optJSONArray("resolutionList")
                    ?: detector.optJSONArray("resolution_list")
                    ?: detector.optJSONArray("resourceList")
                    ?: detector.optJSONArray("resources")
                    ?: detector.optJSONArray("list")
                val first = entries?.optJSONObject(0)
                if (first != null) detectorKeys += " res0[${keysOf(first, 14)}]"
            }
        }
        EngineDiagnostics.record(
            "shape",
            "$stage@${gateway.tag} $counts cookieAny=$cookie env[${keysOf(env)}] data[${keysOf(data)}]$detectorKeys",
        )
    }

    /** True when any signCookie-shaped field anywhere in the payload
     *  carries a non-empty value (values themselves are never read
     *  into the log). Bounded walk: depth 5, ~400 nodes. */
    private fun deepHasCookie(root: Any?, depth: Int = 0, budget: IntArray = intArrayOf(400)): Boolean {
        if (depth > 5 || budget[0] <= 0) return false
        when (root) {
            is JSONObject -> {
                val iterator = root.keys()
                while (iterator.hasNext()) {
                    if (--budget[0] < 0) return false
                    val key = iterator.next()
                    val value = root.opt(key)
                    if ((key == "signCookie" || key == "sign_cookie" || key == "cookie") &&
                        value is String && value.isNotEmpty()
                    ) {
                        return true
                    }
                    if (deepHasCookie(value, depth + 1, budget)) return true
                }
            }

            is JSONArray -> {
                for (i in 0 until root.length()) {
                    if (--budget[0] < 0) return false
                    if (deepHasCookie(root.opt(i), depth + 1, budget)) return true
                }
            }
        }
        return false
    }

    class EngineException(message: String, cause: Throwable? = null) : Exception(message, cause)

    // ── Session ─────────────────────────────────────────────────────────

    private suspend fun ensureSession(gateway: Gateway): Boolean {
        val current = tokenOf(gateway)
        if (current != null && System.currentTimeMillis() < tokenExpOf(gateway)) return true
        EngineDiagnostics.record("session", "visitor login start via ${gateway.tag}")
        return try {
            val env = call(
                gateway,
                "POST",
                "/wefeed-mobile-bff/user-api/visitor-login",
                // The API's apig client logs in with an empty body; the
                // api6 profile keeps the device-id body it has always
                // used. Both gateways issue the session the same way.
                payload = if (gateway.tag == "apig") {
                    JSONObject()
                } else {
                    JSONObject()
                        .put("device_id", deviceId)
                        .put("deviceId", deviceId)
                },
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
            saveToken(gateway, fresh, System.currentTimeMillis() + 50 * 60 * 1000)
            EngineDiagnostics.record("session", "visitor login ok via ${gateway.tag}")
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

    /** One call through the gateways in order (apig first, api6 as
     *  fallback — the API server's own client order), with a session
     *  established per gateway. Used by the non-playback engine calls. */
    private suspend fun callWithGatewayFallback(
        method: String,
        path: String,
        params: Map<String, String> = emptyMap(),
        payload: JSONObject? = null,
    ): JSONObject {
        var lastFailure: Exception? = null
        for (gateway in gateways) {
            if (!ensureSession(gateway)) continue
            try {
                return call(gateway, method, path, params = params, payload = payload)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                lastFailure = error
            }
        }
        throw lastFailure ?: EngineException("could not establish MovieBox session")
    }

    /**
     * Fetch the MovieBox Music category using the first-party APK contract:
     * POST home/v2/get-list with categoryId, page and pageSize.
     */
    suspend fun musicCategory(page: Int = 1): JSONObject {
        return callWithGatewayFallback(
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
            callWithGatewayFallback("POST", "/wefeed-mobile-bff/subject-api/search/v2", payload = payload)
        }.getOrNull()
        if (v2 != null && (!v2.has("code") || v2.optInt("code", -1) == 0)) return v2
        return callWithGatewayFallback("POST", "/wefeed-mobile-bff/subject-api/search", payload = payload)
    }

    // ── Playback resolution ─────────────────────────────────────────────

    /** Resolve playable streams for a subject; throws when nothing usable. */
    suspend fun resolveStreams(subjectId: String, season: Int = 0, episode: Int = 0): EngineResult {
        // A series must never resolve with ep=0: callers that have a
        // season but no chosen episode mean episode 1. Movies carry
        // season=0 and legitimately keep ep=0.
        val effectiveEpisode = if (season > 0 && episode == 0) 1 else episode
        if (effectiveEpisode != episode) {
            EngineDiagnostics.record("resolve", "ep coerced 0->1 for series subject=$subjectId")
        }
        EngineDiagnostics.record(
            "resolve",
            "start subject=$subjectId se=$season ep=$effectiveEpisode",
        )
        val params = mutableMapOf("subjectId" to subjectId)
        if (season > 0) params["se"] = season.toString()
        if (effectiveEpisode > 0) params["ep"] = effectiveEpisode.toString()
        var lastFailure: Exception? = null
        val attemptedGateways = mutableListOf<String>()
        // Play-info gateway order mirrors the API server's
        // _mobile_play_info: the apig gateway first, then the api6
        // client. Inside a gateway the order stays v2 -> v1.
        for (gateway in gateways) {
            if (!ensureSession(gateway)) {
                EngineDiagnostics.record("resolve", "no session via ${gateway.tag}")
                continue
            }
            if (gateway.tag !in attemptedGateways) attemptedGateways += gateway.tag
            for (path in listOf(
                "/wefeed-mobile-bff/subject-api/play-info/v2",
                "/wefeed-mobile-bff/subject-api/play-info",
            )) {
                val label = if (path.endsWith("/v2")) "v2" else "v1"
                try {
                    val env = call(gateway, "GET", path, params = params)
                    val result = parsePlayInfo(env)
                    val hasCookie = result.signCookie.isNotBlank() ||
                        result.streams.any { it.signCookie.isNotBlank() }
                    EngineDiagnostics.record(
                        "play-info",
                        "$label@${gateway.tag} streams=${result.streams.size} cookie=${if (hasCookie) "yes" else "no"} subs=${result.subtitles.size}",
                    )
                    if (result.streams.isNotEmpty()) {
                        EngineDiagnostics.record("resolve", "ok via play-info $label@${gateway.tag}")
                        return result
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    lastFailure = error
                    EngineDiagnostics.record("play-info", "$label@${gateway.tag} fail: ${error.message}")
                    Log.w(TAG, "MovieBox resolver failed at $path: ${error.message}")
                }
            }
        }
        // The resource chain (detail detectors + resource/v2) runs on
        // the server client's host pool — api6 FIRST; the apig gateway
        // is only the fallback here, the reverse of play-info's order.
        val resourceOrder = gateways.sortedBy { if (it.tag == "api6") 0 else 1 }
        for (gateway in resourceOrder) {
            if (!ensureSession(gateway)) {
                EngineDiagnostics.record("resolve", "no session via ${gateway.tag}")
                continue
            }
            if (gateway.tag !in attemptedGateways) attemptedGateways += gateway.tag
            try {
                val fromResources = resolveFromResources(gateway, subjectId, season, effectiveEpisode)
                if (fromResources.streams.isNotEmpty()) {
                    EngineDiagnostics.record("resolve", "ok via resource@${gateway.tag}")
                    return fromResources
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                lastFailure = error
                EngineDiagnostics.record("resource", "fail@${gateway.tag}: ${error.message}")
                Log.w(TAG, "MovieBox resource resolver failed: ${error.message}")
            }
        }
        EngineDiagnostics.record(
            "resolve",
            "fail: no streams gateways=${attemptedGateways.joinToString(",")}" +
                (lastFailure?.let { " (last: ${it.message})" } ?: ""),
        )
        throw EngineException(
            lastFailure?.let { "MovieBox stream resolution failed: ${it.message}" }
                ?: "MovieBox returned no playable streams for $subjectId",
            lastFailure,
        )
    }

    /**
     * The resource fallback, aligned with the API server's pipeline:
     * subject-detail resource detectors FIRST (they carry the current
     * signed downloadUrl even when resource/v2 has rotated to the
     * notice placeholder), then resource/v2 itself, with the
     * resource-position/v2 recovery for items whose only URL is the
     * anti-piracy notice clip. The old engine dropped notice items on
     * the floor — exactly the Percy Jackson shape (HTTP 200, zero
     * usable streams).
     */
    private suspend fun resolveFromResources(
        gateway: Gateway,
        subjectId: String,
        season: Int,
        episode: Int,
    ): EngineResult {
        EngineDiagnostics.record("resource", "attempt@${gateway.tag} se=$season ep=$episode")
        val streams = mutableListOf<EngineStream>()
        val seen = mutableSetOf<String>()
        fun addStream(stream: EngineStream) {
            if (stream.url.isNotEmpty() && seen.add(stream.url)) streams.add(stream)
        }

        // 1) Detail detectors: GET subject-api/get ->
        //    resourceDetectors[].resolutionList[] (server:
        //    _detail_detector_files — downloadUrl before resourceLink,
        //    entries filtered to the requested season/episode).
        try {
            val env = call(
                gateway,
                "GET",
                "/wefeed-mobile-bff/subject-api/get",
                params = mapOf("subjectId" to subjectId),
            )
            val data = env.optJSONObject("data") ?: env
            // The server client reads the detectors from the extracted
            // data object; keep the envelope itself as a second source
            // in case a mirror nests them one level up.
            var detectors = firstArray(data, "resourceDetectors", "resource_detectors")
            if (detectors == null && data !== env) {
                detectors = firstArray(env, "resourceDetectors", "resource_detectors")
            }
            var detectorStreams = 0
            if (detectors != null) {
                for (i in 0 until detectors.length()) {
                    val detector = detectors.optJSONObject(i) ?: continue
                    val entries = firstArray(
                        detector,
                        "resolutionList", "resolution_list",
                        "resourceList", "resources", "list",
                    )
                    // Server parity: an EMPTY resolution list also
                    // falls back to the detector itself as the entry —
                    // the old code only fell back when the field was
                    // absent, so a present-but-empty list silently
                    // parsed as zero streams.
                    val items: List<JSONObject> = if (entries != null && entries.length() > 0) {
                        (0 until entries.length()).mapNotNull { entries.optJSONObject(it) }
                    } else {
                        listOf(detector)
                    }
                    for (item in items) {
                        val itemSe = item.optIntOrNull("se") ?: item.optIntOrNull("season")
                        val itemEp = item.optIntOrNull("ep") ?: item.optIntOrNull("episode")
                        if (season > 0 && itemSe != null && itemSe != season) continue
                        if (episode > 0 && itemEp != null && itemEp != episode) continue
                        val url = item.optString("downloadUrl")
                            .ifEmpty { item.optString("download_url") }
                            .ifEmpty { item.optString("resourceLink") }
                            .ifEmpty { item.optString("resource_link") }
                            .ifEmpty { detector.optString("downloadUrl") }
                            .ifEmpty { detector.optString("download_url") }
                            .ifEmpty { detector.optString("resourceLink") }
                            .ifEmpty { detector.optString("resource_link") }
                            .ifEmpty { item.optString("url") }
                            .ifEmpty { detector.optString("url") }
                        if (url.isEmpty() || EngineManifest.looksLikeNoticeUrl(url)) continue
                        detectorStreams++
                        addStream(
                            EngineStream(
                                url = url,
                                resolution = item.optInt(
                                    "resolution",
                                    detector.optInt("resolution", 0),
                                ),
                                format = item.optString("format", detector.optString("format")),
                                size = item.optLong(
                                    "size",
                                    detector.optLong("totalSize", detector.optLong("total_size", 0)),
                                ),
                                signCookie = itemSignCookie(item)
                                    .ifEmpty { itemSignCookie(detector) },
                            )
                        )
                    }
                }
            }
            EngineDiagnostics.record(
                "resource",
                "detail@${gateway.tag} streams=$detectorStreams",
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            EngineDiagnostics.record("resource", "detail@${gateway.tag} fail: ${error.message}")
        }

        // 2) resource/v2 (server: _mobile_resource_v2 — perPage 40,
        //    se/ep coerced to >= 1 when either coordinate is set, list
        //    read from data or the envelope), with notice recovery.
        val params = mutableMapOf(
            "subjectId" to subjectId,
            "page" to "1",
            "perPage" to "40",
            "all" to "0",
            "startPosition" to "1",
            "endPosition" to "1",
            "pagerMode" to "2",
            "resolution" to "0",
            "isVip" to "true",
        )
        if (season > 0 || episode > 0) {
            params["se"] = (if (season > 0) season else 1).toString()
            params["epFrom"] = (if (episode > 0) episode else 1).toString()
            params["epTo"] = (if (episode > 0) episode else 1).toString()
        }
        val env = call(gateway, "GET", "/wefeed-mobile-bff/subject-api/resource/v2", params = params)
        val data = env.optJSONObject("data") ?: env
        val list = firstArray(data, "list", "items", "resources", "resourceList")
            ?: firstArray(env, "list", "items")
        var resourceStreams = 0
        if (list != null) {
            for (i in 0 until list.length()) {
                val item = list.optJSONObject(i) ?: continue
                // Resources name the file under resourceLink/downloadUrl
                // before the plain url key (same order as the server).
                var url = item.optString("resourceLink")
                    .ifEmpty { item.optString("downloadUrl") }
                    .ifEmpty { item.optString("url") }
                if (url.isEmpty()) continue
                // The notice clip is a trap, not a dead end: the server
                // recovers the real source through resource-position/v2
                // keyed by the item's resourceId.
                if (EngineManifest.looksLikeNoticeUrl(url)) {
                    val resourceId = item.optString("resourceId")
                        .ifEmpty { item.optString("id") }
                    val recovered = recoverResourceUrl(gateway, subjectId, resourceId, url)
                    if (recovered == null) continue
                    url = recovered
                }
                resourceStreams++
                addStream(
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
            "v2@${gateway.tag} streams=$resourceStreams total=${streams.size} cookie=${if (resultCookie.isNotBlank()) "yes" else "no"}",
        )
        return EngineResult(
            streams = streams,
            signCookie = resultCookie,
        )
    }

    /**
     * resource-position/v2 recovery (server: _recover_mobile_resource):
     * when resource/v2 parks the anti-piracy notice URL on an item,
     * reporting that failure returns a replacement mirror for the same
     * resourceId.
     */
    private suspend fun recoverResourceUrl(
        gateway: Gateway,
        subjectId: String,
        resourceId: String,
        failUrl: String,
    ): String? {
        if (resourceId.isEmpty() || failUrl.isEmpty()) return null
        return try {
            val env = call(
                gateway,
                "GET",
                "/wefeed-mobile-bff/subject-api/resource-position/v2",
                params = mapOf(
                    "subjectId" to subjectId,
                    "resourceId" to resourceId,
                    "failUrl" to failUrl,
                    "failCode" to "404",
                    "resourceNum" to "0",
                    "isVip" to "true",
                ),
            )
            val data = env.optJSONObject("data") ?: env
            val list = firstArray(data, "list", "items") ?: return null
            var found: String? = null
            for (i in 0 until list.length()) {
                val item = list.optJSONObject(i) ?: continue
                val url = item.optString("resourceLink")
                    .ifEmpty { item.optString("url") }
                    .ifEmpty { item.optString("downloadUrl") }
                if (url.isNotEmpty() && !EngineManifest.looksLikeNoticeUrl(url)) {
                    found = url
                    break
                }
            }
            EngineDiagnostics.record(
                "resource",
                "recover@${gateway.tag} ${if (found != null) "ok" else "empty"}",
            )
            found
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            EngineDiagnostics.record("resource", "recover@${gateway.tag} fail: ${error.message}")
            null
        }
    }

    /** optInt that distinguishes "absent" (null) from a real 0. */
    private fun JSONObject.optIntOrNull(key: String): Int? =
        if (has(key) && !isNull(key)) optInt(key) else null

    /** First plausible resolution in a "720" / "360,480,720" / "1080p" string. */
    private fun parseResolutionText(raw: String?): Int {
        if (raw.isNullOrBlank()) return 0
        return Regex("\\d{3,4}").findAll(raw)
            .mapNotNull { it.value.toIntOrNull() }
            .maxOrNull() ?: 0
    }

    /** A stream item's own signCookie (play-info/resource issue one per item). */
    private fun itemSignCookie(item: JSONObject): String =
        item.optString("signCookie")
            .ifEmpty { item.optString("sign_cookie") }
            .ifEmpty { item.optString("cookie") }

    /**
     * Parse a play-info envelope. The API server's client reads the
     * stream lists from BOTH the envelope and its nested data object
     * (whichever carries them) and treats a "dash" list as a stream
     * source in its own right; the old engine read only data and only
     * streamList/streams, so an envelope-shaped answer parsed as zero
     * streams. First candidate carrying either list wins.
     */
    private fun parsePlayInfo(env: JSONObject): EngineResult {
        val nested = env.optJSONObject("data")
        val candidates = listOfNotNull(nested, env).distinct()
        for (candidate in candidates) {
            val dash = firstArray(candidate, "dash")
            val list = firstArray(candidate, "streamList", "streams", "stream_list")
            if (dash == null && list == null) continue
            return parsePlayInfoCandidate(candidate, dash, list)
        }
        return EngineResult(
            streams = emptyList(),
            signCookie = nested?.optString("signCookie") ?: env.optString("signCookie"),
        )
    }

    private fun parsePlayInfoCandidate(
        data: JSONObject,
        dash: JSONArray?,
        list: JSONArray?,
    ): EngineResult {
        val streams = mutableListOf<EngineStream>()
        if (dash != null) {
            for (i in 0 until dash.length()) {
                val item = dash.optJSONObject(i) ?: continue
                val url = item.optString("url")
                if (url.isEmpty() || EngineManifest.looksLikeNoticeUrl(url)) continue
                streams.add(
                    EngineStream(
                        url = url,
                        resolution = parseResolutionText(
                            item.optString("resolutions", item.optString("resolution"))
                        ),
                        format = "dash",
                        signCookie = itemSignCookie(item),
                    )
                )
            }
        }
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
