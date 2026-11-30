package com.davex.movies.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "davex_settings")

/**
 * All on-device persistence: language, the one-time Adults gate, resume
 * positions / Continue Watching, and the downloads registry. One DataStore,
 * JSON blobs for the list-shaped values.
 */
class SettingsStore(context: Context) {

    private val store = context.applicationContext.dataStore
    private val json = Json { ignoreUnknownKeys = true }

    // ── Language ──────────────────────────────────────────────────────
    val language: Flow<String> = store.data.map { it[KEY_LANGUAGE] ?: "en" }

    suspend fun setLanguage(code: String) {
        store.edit { it[KEY_LANGUAGE] = code }
    }

    // ── Notification permission (asked exactly once, first launch) ────
    val notificationsAsked: Flow<Boolean> = store.data.map { it[KEY_NOTIF_ASKED] ?: false }

    suspend fun setNotificationsAsked() {
        store.edit { it[KEY_NOTIF_ASKED] = true }
    }

    // ── My List / watchlist (client-side, like the website's) ─────────
    val watchlist: Flow<List<WatchlistEntry>> = store.data.map { prefs ->
        decodeList(prefs[KEY_WATCHLIST], WatchlistEntry.serializer())
    }

    /** Add or remove a title; returns true when it is now on the list. */
    suspend fun toggleWatchlist(entry: WatchlistEntry): Boolean {
        val current = watchlist.first()
        val exists = current.any { it.subjectId == entry.subjectId }
        val next = if (exists) {
            current.filterNot { it.subjectId == entry.subjectId }
        } else {
            (listOf(entry) + current).take(100)
        }
        store.edit {
            it[KEY_WATCHLIST] = json.encodeToString(ListSerializer(WatchlistEntry.serializer()), next)
        }
        return !exists
    }

    suspend fun removeFromWatchlist(subjectId: String) {
        val next = watchlist.first().filterNot { it.subjectId == subjectId }
        store.edit {
            it[KEY_WATCHLIST] = json.encodeToString(ListSerializer(WatchlistEntry.serializer()), next)
        }
    }

    // ── Adults 18+ gate (asked once, like the site) ───────────────────
    val adultsUnlocked: Flow<Boolean> = store.data.map { it[KEY_ADULTS] ?: false }

    suspend fun setAdultsUnlocked() {
        store.edit { it[KEY_ADULTS] = true }
    }

    // ── Continue Watching / resume ────────────────────────────────────
    val continueWatching: Flow<List<ContinueWatchingEntry>> = store.data.map { prefs ->
        decodeList(prefs[KEY_CONTINUE], ContinueWatchingEntry.serializer())
    }

    suspend fun saveProgress(entry: ContinueWatchingEntry) {
        val current = continueWatching.first().toMutableList()
        current.removeAll { it.subjectId == entry.subjectId && it.season == entry.season && it.episode == entry.episode }
        if (entry.durationMs > 0 && entry.positionMs.toDouble() / entry.durationMs < 0.95 && entry.positionMs > 5_000) {
            current.add(0, entry)
        }
        val trimmed = current.take(20)
        store.edit {
            it[KEY_CONTINUE] = json.encodeToString(ListSerializer(ContinueWatchingEntry.serializer()), trimmed)
        }
    }

    suspend fun savedPosition(subjectId: String, season: Int?, episode: Int?): Long =
        continueWatching.first()
            .firstOrNull { it.subjectId == subjectId && it.season == season && it.episode == episode }
            ?.positionMs ?: 0L

    /** Remove one Continue Watching entry (the × on its card). */
    suspend fun removeContinueWatching(subjectId: String, season: Int?, episode: Int?) {
        val next = continueWatching.first().filterNot {
            it.subjectId == subjectId && it.season == season && it.episode == episode
        }
        store.edit {
            it[KEY_CONTINUE] = json.encodeToString(ListSerializer(ContinueWatchingEntry.serializer()), next)
        }
    }

    /** Empty the whole Continue Watching registry ("Clear all"). */
    suspend fun clearContinueWatching() {
        store.edit { it.remove(KEY_CONTINUE) }
    }

    // ── Downloads registry ────────────────────────────────────────────
    val downloads: Flow<List<DownloadRecord>> = store.data.map { prefs ->
        decodeList(prefs[KEY_DOWNLOADS], DownloadRecord.serializer())
    }

    suspend fun upsertDownload(record: DownloadRecord) {
        val current = downloads.first().toMutableList()
        val index = current.indexOfFirst { it.id == record.id }
        if (index >= 0) current[index] = record else current.add(0, record)
        persistDownloads(current)
    }

    suspend fun removeDownload(id: String) {
        persistDownloads(downloads.first().filterNot { it.id == id })
    }

    private suspend fun persistDownloads(list: List<DownloadRecord>) {
        store.edit {
            it[KEY_DOWNLOADS] = json.encodeToString(ListSerializer(DownloadRecord.serializer()), list)
        }
    }

    // ── Supabase session (raw JSON, owned by AuthRepository) ──────────
    val sessionJson: Flow<String?> = store.data.map { it[KEY_SESSION] }

    suspend fun setSessionJson(value: String?) {
        store.edit { prefs ->
            if (value == null) prefs.remove(KEY_SESSION) else prefs[KEY_SESSION] = value
        }
    }

    private fun <T> decodeList(raw: String?, serializer: kotlinx.serialization.KSerializer<T>): List<T> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString(ListSerializer(serializer), raw) }.getOrDefault(emptyList())
    }

    private companion object {
        val KEY_LANGUAGE = stringPreferencesKey("language")
        val KEY_ADULTS = booleanPreferencesKey("adults_unlocked")
        val KEY_CONTINUE = stringPreferencesKey("continue_watching")
        val KEY_DOWNLOADS = stringPreferencesKey("downloads")
        val KEY_SESSION = stringPreferencesKey("supabase_session")
        val KEY_NOTIF_ASKED = booleanPreferencesKey("notifications_asked")
        val KEY_WATCHLIST = stringPreferencesKey("watchlist")
    }
}
