package com.davex.movies.data.remote

import com.davex.movies.data.repository.DavexRepository
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit

/**
 * Manual dependency graph (no DI framework — keeps the APK small and the
 * wiring obvious). Everything is built lazily on first use.
 */
object NetworkGraph {

    const val BASE_URL = "https://davexobitomovieapi.devs.surf/"

    val json: Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    private val okHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    val api: ApiService by lazy {
        Retrofit.Builder()
            .baseUrl(BASE_URL)
            .client(okHttp)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(ApiService::class.java)
    }

    /** The website's own /api layer (Sports/WWE), exactly as the site calls it. */
    val siteApi: SiteApiService by lazy {
        Retrofit.Builder()
            .baseUrl("https://freemovieboxhd.com/")
            .client(okHttp)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(SiteApiService::class.java)
    }

    /** YTM provider for radio (Up Next) + lyrics, as used by the site. */
    val ytmProvider: YtmProviderApi by lazy {
        Retrofit.Builder()
            .baseUrl("https://ytm.xcasper.space/api/")
            .client(okHttp)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(YtmProviderApi::class.java)
    }

    val repository: DavexRepository by lazy { DavexRepository(api, siteApi) }
}
