package com.davex.movies.data.engine

import java.security.MessageDigest
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

/** Fixed signing vectors and byte-level canonicalization regression tests. */
class TrSignerTest {

    private val testKeyB64 = "dGVzdC1vbmx5LW5vdC1wcm9kdWN0aW9uLWtleQ=="

    @Test
    fun playInfoSignatureMatchesVector() {
        assertEquals(
            "1700000000000|2|WS+HHrj9+/oMWfIro9SLZw==",
            TrSigner.trSignature(
                "GET",
                "https://apig.inmoviebox.com/wefeed-mobile-bff/subject-api/play-info/v2?host=apig.inmoviebox.com&subjectId=8906247916759695608",
                null,
                1700000000000L,
                testKeyB64,
            ),
        )
    }

    @Test
    fun visitorLoginSignatureMatchesVector() {
        assertEquals(
            "1700000000000|2|Xyv+BrMZ4P2Wzk6peWXmwg==",
            TrSigner.trSignature(
                "POST",
                "https://apig.inmoviebox.com/wefeed-mobile-bff/user-api/visitor-login?host=apig.inmoviebox.com",
                "{}",
                1700000000000L,
                testKeyB64,
            ),
        )
    }

    @Test
    fun clientTokenMatchesVector() {
        assertEquals(
            "1700000000000,e41bb805cc23fdc5541917da93d608d5",
            TrSigner.clientToken(1700000000000L),
        )
    }

    @Test
    fun canonicalInputUsesUtf8BodyByteLengthAndSortedUniqueDecodedQueryNames() {
        val body = "é🙂"
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val bodyMd5 = md5Hex(bodyBytes)
        val canonical = TrSigner.canonicalInput(
            "post",
            "https://example.com/watch?z=last&q=first&q=second&f%6Fo=a%2Bb#not-signed",
            body,
            1_700_000_000_123L,
        )

        assertEquals(
            listOf(
                "POST",
                "application/json",
                "application/json;charset=UTF-8",
                bodyBytes.size.toString(),
                "1700000000123",
                bodyMd5,
                "/watch?foo=a+b&q=first&z=last",
            ).joinToString("\n"),
            canonical,
        )
    }

    @Test
    fun bodyDigestIsLimitedToFirst102400Utf8BytesButLengthUsesWholeBody() {
        val body = "a".repeat(102_400) + "é"
        val lines = TrSigner.canonicalInput(
            "POST",
            "https://example.com/upload",
            body,
            1_700_000_000_123L,
        ).split('\n')

        assertEquals(7, lines.size)
        assertEquals(body.toByteArray(Charsets.UTF_8).size.toString(), lines[3])
        assertEquals(md5Hex(ByteArray(102_400) { 'a'.code.toByte() }), lines[5])
    }

    @Test
    fun epochTimestampTokenDoesNotDependOnDefaultTimezone() {
        val original = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Honolulu"))
            val first = TrSigner.clientToken(1_700_000_000_123L)
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
            val second = TrSigner.clientToken(1_700_000_000_123L)
            assertEquals(first, second)
        } finally {
            TimeZone.setDefault(original)
        }
    }

    private fun md5Hex(bytes: ByteArray): String = MessageDigest.getInstance("MD5")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }
}
