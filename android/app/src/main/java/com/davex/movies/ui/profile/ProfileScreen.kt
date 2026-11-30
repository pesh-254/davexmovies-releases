package com.davex.movies.ui.profile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.davex.movies.BuildConfig
import com.davex.movies.data.AppGraph
import com.davex.movies.data.auth.AuthState
import com.davex.movies.data.auth.SubscriptionInfo
import com.davex.movies.data.engine.EngineDiagnostics
import com.davex.movies.data.model.TitleItem
import com.davex.movies.data.update.AppUpdate
import com.davex.movies.ui.components.ContinueWatchingCard
import com.davex.movies.ui.components.PosterCard
import com.davex.movies.ui.language.LocalLanguageCode
import com.davex.movies.ui.language.Translations
import com.davex.movies.ui.player.PlayerActivity
import kotlinx.coroutines.launch

/**
 * Profile / dashboard, mirroring the website's Profile page with the
 * data that actually exists for this account and device:
 *
 *  - Account: Supabase session (same account as the website).
 *  - Plan: the website's own subscription read — Supabase
 *    user_subscriptions for the signed-in user (status / expiry).
 *  - My List: the client-side watchlist, same model as the website's
 *    (saved from a title's details page, stored on-device).
 *  - Continue Watching: the on-device resume registry (also on Home).
 *  - Downloads shortcut, language, updates, diagnostics.
 */
@Composable
fun ProfileScreen(
    onSignInClick: () -> Unit,
    onDownloadsClick: () -> Unit,
    onItemClick: (TitleItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val authState by AppGraph.auth.state.collectAsState()
    val language = LocalLanguageCode.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var languageMenu by remember { mutableStateOf(false) }
    var showDiagnostics by remember { mutableStateOf(false) }
    val diagEntries by EngineDiagnostics.entries.collectAsState()
    remember { EngineDiagnostics.init(context) }

    val watchlist by AppGraph.settings.watchlist.collectAsState(initial = emptyList())
    val continueWatching by AppGraph.settings.continueWatching.collectAsState(initial = emptyList())
    val downloads by AppGraph.settings.downloads.collectAsState(initial = emptyList())

    // Plan status: re-read whenever the account changes (the website's
    // hook refetches on auth changes too). Guests have no row to read.
    var subscription by remember { mutableStateOf<SubscriptionInfo?>(null) }
    var subscriptionLoaded by remember { mutableStateOf(false) }
    LaunchedEffect(authState) {
        subscriptionLoaded = false
        subscription = if (authState is AuthState.SignedIn) {
            AppGraph.auth.subscription()
        } else {
            null
        }
        subscriptionLoaded = true
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 8.dp),
    ) {
        // ── Account ──────────────────────────────────────────────────
        when (val current = authState) {
            is AuthState.SignedIn -> {
                ListItem(
                    headlineContent = { Text(current.email) },
                    supportingContent = { Text("Signed in") },
                    leadingContent = { Icon(Icons.Filled.Person, contentDescription = null) },
                )
                ListItem(
                    headlineContent = {
                        Text(if (subscription?.isActive == true) "Premium" else "Plan")
                    },
                    supportingContent = {
                        Text(
                            when {
                                !subscriptionLoaded -> "Checking subscription…"
                                subscription?.isActive == true -> {
                                    val date = subscription?.nextPaymentDate
                                        ?: subscription?.expiresAt
                                    if (date != null) {
                                        "Active · renews ${date.take(10)}"
                                    } else {
                                        "Active subscription"
                                    }
                                }

                                subscription != null ->
                                    "Subscription ${subscription?.status ?: "inactive"}"

                                else -> "Free plan · no active subscription"
                            }
                        )
                    },
                    leadingContent = {
                        Icon(Icons.Filled.WorkspacePremium, contentDescription = null)
                    },
                )
                Column(Modifier.padding(horizontal = 16.dp)) {
                    OutlinedButton(
                        onClick = { scope.launch { AppGraph.auth.signOut() } },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Sign Out") }
                }
            }

            else -> {
                ListItem(
                    headlineContent = { Text("Guest") },
                    supportingContent = { Text("Sign in to download and sync your account") },
                    leadingContent = { Icon(Icons.Filled.Person, contentDescription = null) },
                )
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Button(
                        onClick = onSignInClick,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Sign In") }
                }
            }
        }

        // ── Library ──────────────────────────────────────────────────
        Spacer(Modifier.height(24.dp))
        Text(
            text = "Library",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        ListItem(
            headlineContent = { Text("My List") },
            supportingContent = {
                Text(
                    if (watchlist.isEmpty()) {
                        "Save titles from any details page"
                    } else {
                        "${watchlist.size} saved title${if (watchlist.size == 1) "" else "s"}"
                    }
                )
            },
            leadingContent = { Icon(Icons.Filled.Bookmark, contentDescription = null) },
        )
        if (watchlist.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(watchlist, key = { it.subjectId }) { entry ->
                    PosterCard(
                        item = TitleItem(
                            id = entry.subjectId,
                            title = entry.title,
                            posterUrl = entry.posterUrl,
                            year = null,
                            subjectType = null,
                            rating = null,
                        ),
                        onClick = onItemClick,
                    )
                }
            }
        }
        ListItem(
            headlineContent = { Text("Continue Watching") },
            supportingContent = {
                Text(
                    if (continueWatching.isEmpty()) {
                        "What you start watching shows up here"
                    } else {
                        "${continueWatching.size} in progress"
                    }
                )
            },
            leadingContent = { Icon(Icons.Filled.History, contentDescription = null) },
            trailingContent = if (continueWatching.isNotEmpty()) {
                {
                    TextButton(
                        onClick = { scope.launch { AppGraph.settings.clearContinueWatching() } },
                    ) { Text("Clear all") }
                }
            } else {
                null
            },
        )
        if (continueWatching.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(
                    continueWatching,
                    key = { "${it.subjectId}-${it.season}-${it.episode}" },
                ) { entry ->
                    ContinueWatchingCard(
                        entry = entry,
                        onClick = {
                            context.startActivity(
                                PlayerActivity.forSubject(
                                    context = context,
                                    subjectId = entry.subjectId,
                                    title = entry.title,
                                    posterUrl = entry.posterUrl,
                                    season = entry.season,
                                    episode = entry.episode,
                                )
                            )
                        },
                        onRemove = {
                            scope.launch {
                                AppGraph.settings.removeContinueWatching(
                                    entry.subjectId,
                                    entry.season,
                                    entry.episode,
                                )
                            }
                        },
                    )
                }
            }
        }
        ListItem(
            headlineContent = { Text("Downloads") },
            supportingContent = {
                Text(
                    if (downloads.isEmpty()) {
                        "Nothing downloaded yet"
                    } else {
                        "${downloads.size} download${if (downloads.size == 1) "" else "s"}"
                    }
                )
            },
            leadingContent = { Icon(Icons.Filled.Download, contentDescription = null) },
            modifier = Modifier.clickable { onDownloadsClick() },
        )

        // ── Language ─────────────────────────────────────────────────
        Spacer(Modifier.height(24.dp))
        Text(
            text = "Language",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { languageMenu = true }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row {
                Icon(Icons.Filled.Language, contentDescription = null)
                Spacer(Modifier.padding(horizontal = 12.dp))
                Text(
                    text = Translations.LANGUAGE_OPTIONS.firstOrNull { it.code == language }?.nativeName
                        ?: "English",
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            DropdownMenu(expanded = languageMenu, onDismissRequest = { languageMenu = false }) {
                Translations.LANGUAGE_OPTIONS.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option.nativeName) },
                        trailingIcon = {
                            if (option.code == language) {
                                Icon(Icons.Filled.Check, contentDescription = null)
                            }
                        },
                        onClick = {
                            languageMenu = false
                            scope.launch { AppGraph.settings.setLanguage(option.code) }
                        },
                    )
                }
            }
        }

        // ── About ────────────────────────────────────────────────────
        Spacer(Modifier.height(24.dp))
        Text(
            text = "About",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        ListItem(
            headlineContent = { Text("DavexMovies for Android") },
            supportingContent = { Text("Version ${BuildConfig.VERSION_NAME} · Native app") },
        )
        ListItem(
            headlineContent = { Text("Check for updates") },
            supportingContent = { Text("See if a newer DavexMovies is available") },
            modifier = Modifier.clickable {
                scope.launch {
                    val found = AppUpdate.refresh(context)
                    if (found == null) {
                        android.widget.Toast.makeText(
                            context,
                            "You're on the latest version",
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            },
        )
        ListItem(
            headlineContent = { Text("Playback diagnostics") },
            supportingContent = { Text("The engine's recent steps — open this after a failed stream") },
            modifier = Modifier.clickable { showDiagnostics = true },
        )
        ListItem(
            headlineContent = { Text("Guest downloads") },
            supportingContent = { Text("Downloads need a free account — same rule as the website.") },
        )
    }

    if (showDiagnostics) {
        val clipboard = LocalClipboardManager.current
        AlertDialog(
            onDismissRequest = { showDiagnostics = false },
            title = { Text("Playback diagnostics") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    SelectionContainer {
                        Text(
                            text = diagEntries.joinToString("\n")
                                .ifBlank { "No diagnostics recorded yet." },
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(diagEntries.joinToString("\n")))
                    },
                ) { Text("Copy") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { EngineDiagnostics.clear() }) { Text("Clear") }
                    TextButton(onClick = { showDiagnostics = false }) { Text("Close") }
                }
            },
        )
    }
}
