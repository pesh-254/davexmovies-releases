package com.davex.movies.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * MovieFlix v1.0.3 catalogue transport. It mirrors the decompiled APK's
 * session/bootstrap, legacy web requests, and BFF token acquisition instead
 * of calling the removed Davex catalogue API.
 */
class MovieFlixCatalogClient {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }
    private val cookies = ConcurrentHashMap<String, String>()
    private val lock = Any()
    @Volatile private var sessionStartedAt = 0L
    @Volatile private var sessionCount = 0
    @Volatile private var bffToken = ""
    @Volatile private var bffTokenExpiry = 0L

    private val http = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun home(): JsonObject = legacyGet("/wefeed-h5-bff/web/home")

    suspend fun trending(page: Int, perPage: Int): JsonObject =
        legacyGet(
            "/wefeed-h5-bff/web/subject/trending",
            mapOf("page" to page.toString(), "perPage" to perPage.toString()),
        )

    suspend fun search(keyword: String, page: Int, perPage: Int): JsonObject {
        val body = """
            {"keyword":${JSONObject.quote(keyword.trim())},"page":${page.coerceAtLeast(1)},"perPage":${perPage.coerceIn(20, 50)},"subjectType":0}
        """.trimIndent()
        var token = ensureToken(force = false)
        repeat(2) { attempt ->
            val response = request(
                url(BFF_BASE, "/wefeed-h5api-bff/subject/search"),
                bffHeaders().newBuilder().add("Authorization", "Bearer $token").build(),
                "POST", body,
            )
            if (response.code == 401 || response.code == 403) {
                if (attempt == 0) {
                    token = ensureToken(force = true)
                    return@repeat
                }
                throw CatalogException("MovieFlix search authorization failed.", response.code)
            }
            val root = parse(response)
            return unwrap(root, "Search")
        }
        throw CatalogException("Search failed after token refresh.", 502)
    }

    private suspend fun legacyGet(path: String, query: Map<String, String> = emptyMap()): JsonObject {
        ensureSession(false)
        val response = request(url(API_BASE, path, query), legacyHeaders(), "GET")
        if ((response.code == 401 || response.code == 403) && sessionCount > 0) {
            ensureSession(true)
            return parseAndUnwrap(request(url(API_BASE, path, query), legacyHeaders(), "GET"), "MovieFlix")
        }
        return parseAndUnwrap(response, "MovieFlix")
    }

    private suspend fun ensureSession(force: Boolean) {
        synchronized(lock) {
            val expired = System.currentTimeMillis() - sessionStartedAt >= SESSION_TTL_MS || sessionCount >= SESSION_MAX_CALLS
            if (!force && sessionStartedAt != 0L && !expired) return
            cookies.clear()
            sessionStartedAt = System.currentTimeMillis()
            sessionCount = 0
        }
        val response = request(
            url(API_BASE, "/wefeed-h5-bff/app/get-latest-app-pkgs", mapOf("app_name" to "moviebox")),
            legacyHeaders(),
            "GET",
        )
        mergeCookies(response)
    }

    private suspend fun ensureToken(force: Boolean): String {
        if (!force && bffToken.isNotBlank() && System.currentTimeMillis() < bffTokenExpiry - TOKEN_SKEW_MS) return bffToken
        val body = "{\"keyword\":\"avatar\",\"perPage\":0}"
        val response = request(
            url(BFF_BASE, "/wefeed-h5api-bff/subject/search-suggest"),
            bffHeaders(),
            "POST", body,
        )
        val fromHeader = response.header("x-user")?.let { raw ->
            runCatching { JSONObject(raw).optString("token", "") }.getOrDefault("")
        }.orEmpty()
        val fromCookie = response.headers.values("set-cookie").asSequence()
            .map { it.substringBefore(';') }
            .map { it.substringBefore('=') to it.substringAfter('=', "") }
            .firstOrNull { it.first.trim() == "token" }
            ?.second.orEmpty()
        val token = fromHeader.ifBlank { fromCookie }
        if (token.isBlank()) throw CatalogException("MovieFlix did not return a catalogue token.", 502)
        bffToken = token
        bffTokenExpiry = System.currentTimeMillis() + TOKEN_DEFAULT_TTL_MS
        return token
    }

    private suspend fun request(
        url: String,
        headers: okhttp3.Headers,
        method: String,
        body: String? = null,
    ): okhttp3.Response = withContext(Dispatchers.IO) {
        var last: Throwable? = null
        repeat(MAX_ATTEMPTS) { attempt ->
            try {
                val builder = Request.Builder().url(url).headers(headers)
                if (method == "POST") builder.post(body.orEmpty().toRequestBody(JSON)) else builder.get()
                val response = http.newCall(builder.build()).execute()
                sessionCount++
                if (response.code == 408 || response.code == 429 || response.code in 500..599) {
                    last = CatalogException("MovieFlix HTTP ${response.code}", response.code)
                    response.close()
                    if (attempt < MAX_ATTEMPTS - 1) return@repeat
                } else {
                    return@withContext response
                }
            } catch (failure: Throwable) {
                last = failure
                if (attempt == MAX_ATTEMPTS - 1) throw failure
            }
        }
        throw last ?: IOException("MovieFlix request failed")
    }

    private fun parseAndUnwrap(response: okhttp3.Response, label: String): JsonObject {
        response.use {
            val root = parse(it)
            return unwrap(root, label)
        }
    }

    private fun parse(response: okhttp3.Response): JsonObject {
        val body = response.body?.string().orEmpty()
        if (!response.isSuccessful) throw CatalogException("MovieFlix HTTP ${response.code}", response.code)
        if (body.isBlank()) throw CatalogException("MovieFlix returned an empty response.", 502)
        return runCatching { json.parseToJsonElement(body).jsonObject }
            .getOrElse { throw CatalogException("MovieFlix returned malformed JSON.", 502, it) }
    }

    private fun unwrap(root: JsonObject, label: String): JsonObject {
        val code = root.str("code")?.toIntOrNull() ?: 0
        if (code != 0) throw CatalogException(root.str("message") ?: "$label provider error", code)
        return (root["data"] as? JsonObject) ?: root
    }

    private fun mergeCookies(response: okhttp3.Response) {
        response.headers.values("set-cookie").forEach { raw ->
            val pair = raw.substringBefore(';')
            val name = pair.substringBefore('=', "").trim()
            val value = pair.substringAfter('=', "").trim()
            if (name.isNotBlank()) cookies[name] = value
        }
        response.close()
    }

    private fun url(base: String, path: String, query: Map<String, String> = emptyMap()): String =
        base.toHttpUrl().newBuilder().addPathSegments(path.removePrefix("/")).apply {
            query.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build().toString()

    private fun cookieHeader(): String = cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }

    private fun legacyHeaders() = okhttp3.Headers.Builder()
        .add("Accept", "application/json, text/plain, */*")
        .add("Accept-Language", "en-GB,en-US;q=0.9,en;q=0.8")
        .add("Cache-Control", "no-cache")
        .add("Pragma", "no-cache")
        .add("User-Agent", USER_AGENT)
        .add("Referer", API_BASE)
        .add("Origin", API_BASE)
        .add("Sec-Fetch-Dest", "empty")
        .add("Sec-Fetch-Mode", "cors")
        .add("Sec-Fetch-Site", "same-origin")
        .add("Sec-CH-UA", "\"Chromium\";v=\"139\", \"Not;A=Brand\";v=\"99\"")
        .add("Sec-CH-UA-Mobile", "?0")
        .add("Sec-CH-UA-Platform", "\"Linux\"")
        .add("X-Client-Info", "{\"timezone\":\"Africa/Nairobi\"}")
        .add("DNT", "1")
        .apply { cookieHeader().takeIf { it.isNotBlank() }?.let { add("Cookie", it) } }
        .build()

    private fun bffHeaders() = okhttp3.Headers.Builder()
        .add("Accept", "application/json")
        .add("Accept-Language", "en-GB,en-US;q=0.9,en;q=0.8")
        .add("X-Client-Info", "{\"timezone\":\"Africa/Nairobi\"}")
        .add("X-Request-Lang", "en")
        .add("Referer", "https://moviebox.ph/")
        .add("Origin", "https://moviebox.ph")
        .add("User-Agent", USER_AGENT)
        .apply { cookieHeader().takeIf { it.isNotBlank() }?.let { add("Cookie", it) } }
        .build()

    class CatalogException(message: String, val status: Int, cause: Throwable? = null) : IOException(message, cause)

    companion object {
        private const val API_BASE = "https://h5.aoneroom.com/"
        private const val BFF_BASE = "https://h5-api.aoneroom.com/"
        private const val USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/139.0.0.0 Safari/537.36"
        private const val SESSION_TTL_MS = 1_500_000L
        private const val SESSION_MAX_CALLS = 200
        private const val TOKEN_SKEW_MS = 300_000L
        private const val TOKEN_DEFAULT_TTL_MS = 3_600_000L
        private const val MAX_ATTEMPTS = 2
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
