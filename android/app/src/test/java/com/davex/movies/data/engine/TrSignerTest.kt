package com.davex.movies.data.engine

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Fixed signing vectors computed from the proven Python implementation
 * (the public internal-api client, whose calls authenticate live).
 * If the Kotlin signing ever drifts, these fail the build.
 */
class TrSignerTest {

    @Test
    fun playInfoSignatureMatchesVector() {
        assertEquals(
            "1700000000000|2|UzxYQGu5aHQARWibiBcIGA==",
            TrSigner.trSignature(
                "GET",
                "https://apig.inmoviebox.com/wefeed-mobile-bff/subject-api/play-info/v2?host=apig.inmoviebox.com&subjectId=8906247916759695608",
                null,
                1700000000000L,
            ),
        )
    }

    @Test
    fun visitorLoginSignatureMatchesVector() {
        assertEquals(
            "1700000000000|2|pM+djT0rHeLp9PFWTQy4PQ==",
            TrSigner.trSignature(
                "POST",
                "https://apig.inmoviebox.com/wefeed-mobile-bff/user-api/visitor-login?host=apig.inmoviebox.com",
                "{}",
                1700000000000L,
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
}
