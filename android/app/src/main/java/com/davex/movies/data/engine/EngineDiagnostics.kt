package com.davex.movies.data.engine

import android.content.Context
import android.content.SharedPreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Playback-engine diagnostics: a tiny, thread-safe ring of the last
 * [MAX_ENTRIES] step entries from the on-device engine (session login,
 * play-info attempts, resource fallback, music/download resolution),
 * persisted to SharedPreferences so the trail survives process death
 * and can be read back on the Profile screen or under a player error.
 *
 * Entries carry stage names, HTTP codes, counts and exception
 * class/message only — never tokens, cookie values, or signed URLs.
 */
object EngineDiagnostics {

    private const val MAX_ENTRIES = 50
    private const val PREFS_NAME = "engine_diag"
    private const val KEY_ENTRIES = "entries"

    private val lock = Any()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private var prefs: SharedPreferences? = null

    private val _entries = MutableStateFlow<List<String>>(emptyList())
    val entries: StateFlow<List<String>> = _entries.asStateFlow()

    /** Load persisted entries; safe to call repeatedly. */
    fun init(context: Context) {
        synchronized(lock) {
            if (prefs != null) return
            val p = context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs = p
            if (_entries.value.isEmpty()) {
                val stored = p.getString(KEY_ENTRIES, null)
                if (!stored.isNullOrEmpty()) {
                    _entries.value = stored.split("\n")
                        .filter { it.isNotEmpty() }
                        .takeLast(MAX_ENTRIES)
                }
            }
        }
    }

    /**
     * Append one step entry ("HH:mm:ss stage: message"). Messages are
     * flattened to a single line and truncated so the log stays
     * screenshot-friendly.
     */
    fun record(stage: String, message: String) {
        val cleanStage = stage.replace(Regex("\\s+"), " ").take(24)
        val cleanMessage = message.replace(Regex("\\s+"), " ").take(200)
        synchronized(lock) {
            val line = "${timeFormat.format(Date())} $cleanStage: $cleanMessage"
            val next = (_entries.value + line).takeLast(MAX_ENTRIES)
            _entries.value = next
            prefs?.edit()?.putString(KEY_ENTRIES, next.joinToString("\n"))?.apply()
        }
    }

    /** The most recent [count] entries, oldest first. */
    fun recent(count: Int): List<String> = _entries.value.takeLast(count)

    /** The most recent [count] entries joined for display/copy. */
    fun summary(count: Int = 6): String = recent(count).joinToString("\n")

    fun clear() {
        synchronized(lock) {
            _entries.value = emptyList()
            prefs?.edit()?.remove(KEY_ENTRIES)?.apply()
        }
    }
}
