package com.davex.movies.data.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateUrlTest {

    @Test
    fun acceptsReleaseApkFromConfiguredDownloadsRepository() {
        assertTrue(
            AppUpdate.isAllowedReleaseApkUrl(
                "https://github.com/pesh-254/davexmovies/releases/download/v2.1.4/app-arm64-v8a.apk",
            ),
        )
    }

    @Test
    fun rejectsNonHttpsAndOtherHostsOrRepositories() {
        assertFalse(
            AppUpdate.isAllowedReleaseApkUrl(
                "http://github.com/pesh-254/davexmovies/releases/download/v2.1.3/app.apk",
            ),
        )
        assertFalse(
            AppUpdate.isAllowedReleaseApkUrl(
                "https://github.com/attacker/davexmovies/releases/download/v2.1.3/app.apk",
            ),
        )
        assertFalse(
            AppUpdate.isAllowedReleaseApkUrl(
                "https://github.com.evil.example/pesh-254/davexmovies/releases/download/v2.1.3/app.apk",
            ),
        )
        assertFalse(
            AppUpdate.isAllowedReleaseApkUrl("https://example.com/app.apk"),
        )
    }
}
