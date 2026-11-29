package com.davex.movies.ui.language

import androidx.compose.runtime.compositionLocalOf

/** Current UI language code ("en", "sw", "fr", "de", "hi", "es", "pt", "ar"). */
val LocalLanguageCode = compositionLocalOf { "en" }

/** Translate with the site's convention: the English string is the key. */
fun t(language: String, key: String): String = Translations.t(language, key)
