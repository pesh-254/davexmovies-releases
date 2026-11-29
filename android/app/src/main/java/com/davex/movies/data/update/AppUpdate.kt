package com.davex.movies.data.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.davex.movies.data.remote.NetworkGraph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * In-app updates. The API's /app/version endpoint names the newest build;
 * when it is newer than the installed one, the UI offers it, downloads the
 * APK into the cache, and hands it to the system installer. Every release
 * carries the same signing key, so the update installs over the top —
 * accounts, downloads and settings survive.
 *
 * Failure is silent by design: any network or parse problem just means
 * "no update shown", never a blocked or crashed startup.
 */
object AppUpdate {

    data class UpdateInfo(
        val versionName: String,
        val versionCode: Long,
        val apkUrl: String,
        val notes: String,
    )

    private val _available = MutableStateFlow<UpdateInfo?>(null)

    /** The update the UI should currently offer, or null. */
    val available: StateFlow<UpdateInfo?> = _available.asStateFlow()

    /** "Later" (or the unknown-sources detour) silences the automatic
     *  prompt for the rest of this process; a manual check still shows it. */
    @Volatile
    private var dismissedThisSession = false

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    fun installedVersionCode(context: Context): Long {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
    }

    /** Fetch /app/version; an [UpdateInfo] only when it beats the install. */
    suspend fun check(context: Context): UpdateInfo? = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(NetworkGraph.BASE_URL + "app/version")
                .build()
            val response = http.newCall(request).execute()
            try {
                if (!response.isSuccessful) return@withContext null
                val body = response.body?.string() ?: return@withContext null
                val json = JSONObject(body)
                val code = json.optLong("version_code", -1L)
                val url = json.optString("apk_url")
                if (code <= installedVersionCode(context) || url.isBlank()) {
                    return@withContext null
                }
                UpdateInfo(
                    versionName = json.optString("version_name"),
                    versionCode = code,
                    apkUrl = url,
                    notes = json.optString("notes"),
                )
            } finally {
                response.close()
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Run a check and publish the result for the UI. Returns what was
     * found (null = up to date or check failed). A dismissed prompt stays
     * dismissed unless [force] (the manual Profile check).
     */
    suspend fun refresh(context: Context, force: Boolean = false): UpdateInfo? {
        val info = check(context)
        if (info != null && (force || !dismissedThisSession)) {
            _available.value = info
        }
        return info
    }

    fun dismiss() {
        dismissedThisSession = true
        _available.value = null
    }

    fun clear() {
        _available.value = null
    }

    /**
     * Download the APK to cacheDir/updates, reporting 0–100 progress.
     * Returns the file only when it looks like a real APK (> 1 MB).
     */
    suspend fun download(
        context: Context,
        info: UpdateInfo,
        onProgress: (Int) -> Unit,
    ): File? = withContext(Dispatchers.IO) {
        try {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val file = File(dir, "davexmovies-update.apk")
            val request = Request.Builder().url(info.apkUrl).build()
            val response = http.newCall(request).execute()
            try {
                if (!response.isSuccessful) return@withContext null
                val body = response.body ?: return@withContext null
                val total = body.contentLength()
                body.byteStream().use { input ->
                    file.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var read = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            read += count
                            if (total > 0) onProgress((read * 100 / total).toInt())
                        }
                    }
                }
            } finally {
                response.close()
            }
            if (file.length() > 1_000_000) file else null
        } catch (e: Exception) {
            null
        }
    }

    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.packageManager.canRequestPackageInstalls()

    /** Send the user to the per-app "install unknown apps" toggle. */
    fun openInstallPermissionSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    fun launchInstaller(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
