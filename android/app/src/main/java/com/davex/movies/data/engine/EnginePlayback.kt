package com.davex.movies.data.engine

import android.content.Context
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource

/**
 * Shared HTTP plumbing for engine-resolved playback.
 *
 * MovieBox's media edge demands the per-resolution signCookie as a
 * Cookie header; Media3 takes headers from the data source factory, so
 * the video player (PlayerActivity) and the music service
 * (PlaybackService) share this one factory and callers set/clear the
 * cookie as engine vs API media is loaded. API/gateway URLs simply
 * ignore the header when it is absent, and [setCookie] is cleared
 * whenever non-engine media takes over.
 *
 * Bingr fallback streams are the exception: the HLS bridge wants a
 * browser User-Agent + `Referer: https://bingr.one/` and no Cookie —
 * see [setBingrHeaders], called by PlayerActivity when the winning
 * stream came from Bingr.
 */
object EnginePlayback {

    val httpDataSourceFactory: DefaultHttpDataSource.Factory =
        DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(30_000)

    fun setCookie(cookie: String?) {
        httpDataSourceFactory.setDefaultRequestProperties(
            if (cookie.isNullOrBlank()) emptyMap() else mapOf("Cookie" to cookie),
        )
    }

    /**
     * Bingr fallback header mode: browser User-Agent + Bingr Referer,
     * no Cookie. Replaces whatever [setCookie] set — callers must
     * call this AFTER setCookie when the stream came from Bingr.
     * Kept in sync with [BingrApi.USER_AGENT].
     */
    fun setBingrHeaders() {
        httpDataSourceFactory.setDefaultRequestProperties(
            mapOf(
                "User-Agent" to BingrApi.USER_AGENT,
                "Referer" to "https://bingr.one/",
            ),
        )
    }

    fun mediaSourceFactory(context: Context): MediaSource.Factory =
        DefaultMediaSourceFactory(
            DefaultDataSource.Factory(context.applicationContext, httpDataSourceFactory),
        )
}
