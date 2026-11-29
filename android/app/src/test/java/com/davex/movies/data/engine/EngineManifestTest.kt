package com.davex.movies.data.engine

import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Vectors for the play-info stream transform, mirroring the Davex API's
 * proven Python implementation (`_dash_manifest_from_sign_cookie` /
 * `_looks_like_notice_url`). The policy JSON below is encoded with the
 * CloudFront custom base64 alphabet ('+' -> '-', '=' -> '_', '/' -> '~')
 * exactly as a real signCookie carries it.
 */
class EngineManifestTest {

    /** Standard base64 of [json], re-alphabetised the CloudFront way. */
    private fun cloudFrontB64(json: String): String =
        json.toByteArray(Charsets.UTF_8).toByteString().base64()
            .replace('+', '-')
            .replace('=', '_')
            .replace('/', '~')

    @Test
    fun manifestDerivedFromPolicyCookie() {
        val policy = """{"Statement":[{"Resource":"https://sacdn.hakunaymatata.com/dash/abc123/*"}]}"""
        val cookie = "CloudFront-Policy=${cloudFrontB64(policy)}; " +
            "CloudFront-Signature=x; CloudFront-Key-Pair-Id=y"
        assertEquals(
            "https://sacdn.hakunaymatata.com/dash/abc123/index.mpd",
            EngineManifest.dashManifestFromSignCookie(cookie),
        )
    }

    @Test
    fun manifestGarbageCookiesYieldEmpty() {
        assertEquals("", EngineManifest.dashManifestFromSignCookie(""))
        assertEquals("", EngineManifest.dashManifestFromSignCookie("session=abc; theme=dark"))
        assertEquals("", EngineManifest.dashManifestFromSignCookie("CloudFront-Policy=!!!not-base64!!!"))
        assertEquals("", EngineManifest.dashManifestFromSignCookie("CloudFront-Signature=x"))
    }

    @Test
    fun manifestPolicyWithoutHttpResourceYieldsEmpty() {
        val noResource = """{"Statement":[{"Condition":{"DateLessThan":{"AWS:EpochTime":1700000000}}}]}"""
        assertEquals(
            "",
            EngineManifest.dashManifestFromSignCookie(
                "CloudFront-Policy=${cloudFrontB64(noResource)}",
            ),
        )
        val relativeResource = """{"Statement":[{"Resource":"dash/abc123/*"}]}"""
        assertEquals(
            "",
            EngineManifest.dashManifestFromSignCookie(
                "CloudFront-Policy=${cloudFrontB64(relativeResource)}",
            ),
        )
    }

    @Test
    fun noticeUrlDetection() {
        assertTrue(EngineManifest.looksLikeNoticeUrl("https://macdn.aoneroom.com/other/notice.mp4"))
        assertTrue(EngineManifest.looksLikeNoticeUrl("https://cdn.macdn.aoneroom.com/other/clip.mp4"))
        assertFalse(EngineManifest.looksLikeNoticeUrl("https://macdn.aoneroom.com/movie/file.mp4"))
        assertFalse(EngineManifest.looksLikeNoticeUrl("https://sacdn.hakunaymatata.com/other/file.mp4"))
        assertFalse(EngineManifest.looksLikeNoticeUrl("not a url"))
        assertFalse(EngineManifest.looksLikeNoticeUrl(""))
    }

    @Test
    fun manifestUrlDetection() {
        assertTrue(EngineManifest.isManifestUrl("https://sacdn.hakunaymatata.com/dash/abc/index.mpd"))
        assertTrue(EngineManifest.isManifestUrl("https://example.com/live/stream.m3u8?token=1"))
        assertFalse(EngineManifest.isManifestUrl("https://example.com/movie/file.mp4"))
    }
}
