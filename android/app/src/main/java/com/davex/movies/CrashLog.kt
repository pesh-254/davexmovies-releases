package com.davex.movies

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Last-resort crash capture: an uncaught exception is written to a file
 * before the process dies, and MainActivity shows it on the next launch
 * so a startup crash can be screenshotted and reported instead of the
 * app silently "keeping stopping".
 */
object CrashLog {

    private const val FILE_NAME = "last_crash.txt"
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val sw = StringWriter()
                error.printStackTrace(PrintWriter(sw))
                file(appContext).writeText(
                    "DavexMovies crash\nThread: ${thread.name}\n\n$sw"
                )
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** The stored crash report, or null when the last run did not crash. */
    fun pending(context: Context): String? = runCatching {
        val f = file(context.applicationContext)
        if (f.exists()) f.readText().takeIf { it.isNotBlank() } else null
    }.getOrNull()

    fun clear(context: Context) {
        runCatching { file(context.applicationContext).delete() }
    }

    private fun file(context: Context): File = File(context.filesDir, FILE_NAME)
}
