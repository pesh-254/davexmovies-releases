package com.davex.movies.data.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for the Bingr fallback ([BingrApi]) — pure string/JSON
 * logic only, no network: bridge-URL extraction, &amp;/\u0026
 * normalisation, quality parsing, and title/year matching.
 */
class BingrApiTest {

    private val api = BingrApi()

    // ── Watch-page URL extraction ────────────────────────────────

    @Test
    fun extractBridgeUrlFromWatchPage() {
        val html = """
            <html><body>
            <script>var src="https://dash-hls-bridge.abc123.workers.dev/?url=https%3A%2F%2Fexample.com%2Fmaster.m3u8&Policy=x&Signature=y";</script>
            <a href="https://example.com/poster.jpg">poster</a>
            </body></html>
        """.trimIndent()
        val urls = BingrApi.extractStreamUrls(html)
        assertEquals(1, urls.size)
        assertTrue(urls[0].startsWith("https://dash-hls-bridge.abc123.workers.dev/"))
    }

    @Test
    fun extractIgnoresNonBridgeUrlsAndDedupes() {
        val bridge = "https://dash-hls-bridge.abc.workers.dev/?url=x"
        val html = """<a href="$bridge"></a><a href="$bridge"></a><a href="https://bingr.one/watch/movie/1"></a>"""
        assertEquals(listOf(bridge), BingrApi.extractStreamUrls(html))
    }

    @Test
    fun extractEmptyPageYieldsEmpty() {
        assertTrue(BingrApi.extractStreamUrls("").isEmpty())
        assertTrue(BingrApi.extractStreamUrls("<html>no streams here</html>").isEmpty())
    }

    // ── URL normalisation ────────────────────────────────────────

    @Test
    fun normalizeHtmlEscapedSeparators() {
        val raw = "https://dash-hls-bridge.abc.workers.dev/?url=x&amp;Policy=p&amp;Signature=s"
        assertEquals(
            "https://dash-hls-bridge.abc.workers.dev/?url=x&Policy=p&Signature=s",
            BingrApi.normalizeStreamUrl(raw),
        )
    }

    @Test
    fun normalizeJsEscapedSeparators() {
        // The page embeds "\u0026" (backslash + u0026) as the separator.
        val raw = "https://dash-hls-bridge.abc.workers.dev/?url=x\\u0026Policy=p\\u0026Signature=s"
        assertEquals(
            "https://dash-hls-bridge.abc.workers.dev/?url=x&Policy=p&Signature=s",
            BingrApi.normalizeStreamUrl(raw),
        )
    }

    @Test
    fun normalizeStripsTrailingEscapeArtifacts() {
        assertEquals(
            "https://dash-hls-bridge.abc.workers.dev/?url=x",
            BingrApi.normalizeStreamUrl("https://dash-hls-bridge.abc.workers.dev/?url=x\\\""),
        )
    }

    // ── Quality parsing ──────────────────────────────────────────

    @Test
    fun resolutionFromDashSegment() {
        assertEquals(
            1080,
            BingrApi.resolutionFromUrl("https://dash-hls-bridge.abc.workers.dev/?url=https://cdn.example.com/dash/1594516_0_0_1080_h264_4500/master.m3u8"),
        )
        assertEquals(
            720,
            BingrApi.resolutionFromUrl("https://x/dash/12_1_1_720_h264_2000/index.m3u8"),
        )
    }

    @Test
    fun resolutionUnknownYieldsZero() {
        assertEquals(0, BingrApi.resolutionFromUrl("https://dash-hls-bridge.abc.workers.dev/?url=x"))
        assertEquals(0, BingrApi.resolutionFromUrl(""))
    }

    // ── Title / year matching ────────────────────────────────────

    private fun hit(id: String, title: String, isSeries: Boolean, year: String?) =
        BingrApi.BingrHit(id = id, title = title, isSeries = isSeries, year = year)

    @Test
    fun pickHitPrefersYearMatch() {
        val hits = listOf(
            hit("1", "Holiday Ever After: A Disney World Wish Come True", false, "2024"),
            hit("1594516", "Holiday Ever After: A Disney World Wish Come True", false, "2026"),
        )
        val picked = api.pickHit(hits, "Holiday Ever After: A Disney World Wish Come True", "2026", false)
        assertEquals("1594516", picked?.id)
    }

    @Test
    fun pickHitMatchesDespitePunctuationAndCase() {
        val hits = listOf(
            hit("1594516", "Holiday Ever After: A Disney World Wish Come True", false, "2026"),
        )
        val picked = api.pickHit(hits, "holiday ever after - a disney world wish come true", "2026", false)
        assertEquals("1594516", picked?.id)
    }

    @Test
    fun pickHitPrefersMovieOverSeries() {
        val hits = listOf(
            hit("tv-1", "Holiday Ever After", true, "2026"),
            hit("1594516", "Holiday Ever After", false, "2026"),
        )
        assertEquals("1594516", api.pickHit(hits, "Holiday Ever After", "2026", false)?.id)
        assertEquals("tv-1", api.pickHit(hits, "Holiday Ever After", "2026", true)?.id)
    }

    @Test
    fun pickHitReturnsNullWithoutExactTitle() {
        val hits = listOf(hit("1", "A Different Movie", false, "2026"))
        assertNull(api.pickHit(hits, "Holiday Ever After", "2026", false))
        assertNull(api.pickHit(emptyList(), "Holiday Ever After", "2026", false))
        assertNull(api.pickHit(hits, "", "2026", false))
    }

    @Test
    fun pickHitFallsBackToExactTitleWhenYearUnknown() {
        val hits = listOf(hit("1594516", "Holiday Ever After", false, "2026"))
        assertEquals("1594516", api.pickHit(hits, "Holiday Ever After", null, false)?.id)
    }
}
