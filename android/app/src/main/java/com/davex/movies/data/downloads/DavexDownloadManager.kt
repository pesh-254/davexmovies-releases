package com.davex.movies.data.downloads

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.davex.movies.data.engine.EngineDiagnostics
import com.davex.movies.data.engine.MovieBoxEngine
import com.davex.movies.data.local.DownloadKind
import com.davex.movies.data.remote.NetworkGraph
import com.davex.movies.data.local.DownloadRecord
import com.davex.movies.data.local.DownloadStatus
import com.davex.movies.data.local.SettingsStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Downloads media into the device's Downloads folder via MediaStore
 * (Download/DavexMovies), like the website's downloads but native:
 * records live in [SettingsStore], bytes stream through OkHttp with
 * progress, and finished files play offline through the same players.
 */
class DavexDownloadManager(
    context: Context,
    private val settings: SettingsStore,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = OkHttpClient()

    fun enqueue(record: DownloadRecord) {
        scope.launch {
            settings.upsertDownload(record.copy(status = DownloadStatus.RUNNING, createdAt = System.currentTimeMillis()))
            runCatching { download(record) }
                .onFailure {
                    EngineDiagnostics.record(
                        "download",
                        "failed: ${it.javaClass.simpleName}: ${it.message}",
                    )
                    settings.upsertDownload(record.copy(status = DownloadStatus.FAILED))
                }
        }
    }

    private suspend fun download(record: DownloadRecord) {
        var url = record.sourceUrl
        var cookie: String? = null
        // Adults (Obito) downloads resolve through Davex's API
        // (/adults/download) — the on-device engine cannot resolve
        // Obito items. The URL is fetched fresh because it is signed.
        val isAdultsDownload = record.kind == DownloadKind.ADULT ||
            record.subjectId?.startsWith("obito:") == true
        if (isAdultsDownload) {
            val subjectId = record.subjectId
            if (subjectId.isNullOrBlank()) error("Missing subject for Adults download")
            url = runCatching {
                NetworkGraph.repository.adultsDownloadUrl(subjectId, record.quality)
            }.getOrNull() ?: run {
                EngineDiagnostics.record(
                    "download-resolve",
                    "adults download resolve returned no URL",
                )
                error("Could not resolve a download stream")
            }
        }
        // Movie/episode downloads resolve through the on-device engine
        // only (the phone's connection is served by MovieBox, the
        // server's is walled); a failed resolution fails the download.
        if (!isAdultsDownload &&
            (record.kind == DownloadKind.MOVIE || record.kind == DownloadKind.EPISODE) &&
            !record.subjectId.isNullOrBlank()
        ) {
            val result = runCatching {
                MovieBoxEngine(appContext).resolveStreams(
                    record.subjectId,
                    record.season ?: 0,
                    record.episode ?: 0,
                )
            }.getOrNull()
            if (result != null && result.streams.isNotEmpty()) {
                val wanted = record.quality ?: 0
                // Downloads need a direct file: prefer non-DASH streams
                // and fetch with that stream's own signCookie. When only
                // DASH streams exist, keep the old behaviour (resolution
                // pick across all streams, result-level cookie).
                val direct = result.streams.filter { stream ->
                    stream.format != "dash" &&
                        !stream.url.substringBefore('?').endsWith(".mpd", ignoreCase = true)
                }
                if (direct.isNotEmpty()) {
                    val stream = direct.firstOrNull { it.resolution == wanted }
                        ?: direct.filter { it.resolution <= wanted }
                            .maxByOrNull { it.resolution }
                        ?: direct.maxByOrNull { it.resolution }
                        ?: direct.first()
                    url = stream.url
                    cookie = stream.signCookie.ifBlank { result.signCookie }.ifBlank { null }
                } else {
                    val stream = result.streams.firstOrNull { it.resolution == wanted }
                        ?: result.streams.filter { it.resolution <= wanted }
                            .maxByOrNull { it.resolution }
                        ?: result.streams.maxByOrNull { it.resolution }
                        ?: result.streams.first()
                    url = stream.url
                    cookie = result.signCookie.ifBlank { null }
                }
            }
        }
        // Engine-only for movies/episodes: if the engine produced no
        // stream, fail instead of falling back to the (walled) API URL.
        if (!isAdultsDownload &&
            (record.kind == DownloadKind.MOVIE || record.kind == DownloadKind.EPISODE) &&
            !record.subjectId.isNullOrBlank() && url == record.sourceUrl
        ) {
            EngineDiagnostics.record(
                "download-resolve",
                "engine returned no streams for subject ${record.subjectId}",
            )
            error("Could not resolve a download stream on-device")
        }
        val requestBuilder = Request.Builder().url(url)
        if (cookie != null) requestBuilder.header("Cookie", cookie)
        val request = requestBuilder.build()
        client.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "Download failed (${response.code})" }
            val body = response.body ?: error("Empty response")
            val total = body.contentLength()
            val mime = when {
                record.fileName.endsWith(".mp3", true) -> "audio/mpeg"
                record.fileName.endsWith(".m4a", true) -> "audio/mp4"
                else -> "video/mp4"
            }
            val uri = insertMediaStore(record.fileName, mime)
                ?: error("Could not create file in Downloads")
            var written = 0L
            var lastPersist = 0L
            appContext.contentResolver.openOutputStream(uri, "w")?.use { out ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        written += read
                        if (written - lastPersist > 512 * 1024) {
                            lastPersist = written
                            settings.upsertDownload(
                                record.copy(
                                    status = DownloadStatus.RUNNING,
                                    totalBytes = if (total > 0) total else written,
                                    downloadedBytes = written,
                                    localUri = uri.toString(),
                                )
                            )
                        }
                    }
                }
            } ?: error("Could not open Downloads file")
            markComplete(uri)
            settings.upsertDownload(
                record.copy(
                    status = DownloadStatus.DONE,
                    totalBytes = if (total > 0) total else written,
                    downloadedBytes = written,
                    localUri = uri.toString(),
                )
            )
        }
    }

    private fun insertMediaStore(fileName: String, mime: String): Uri? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, "Download/DavexMovies")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            appContext.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "DavexMovies"
            )
            dir.mkdirs()
            Uri.fromFile(File(dir, fileName))
        }
    }

    private fun markComplete(uri: Uri) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && uri.scheme == "content") {
            val values = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            runCatching { appContext.contentResolver.update(uri, values, null, null) }
        }
    }

    suspend fun delete(record: DownloadRecord) {
        withContext(Dispatchers.IO) {
            record.localUri?.let { uriString ->
                val uri = Uri.parse(uriString)
                runCatching {
                    if (uri.scheme == "content") {
                        appContext.contentResolver.delete(uri, null, null)
                    } else {
                        uri.path?.let { File(it).delete() }
                    }
                }
            }
            settings.removeDownload(record.id)
        }
    }
}
