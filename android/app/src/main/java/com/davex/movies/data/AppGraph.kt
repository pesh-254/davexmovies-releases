package com.davex.movies.data

import android.content.Context
import com.davex.movies.data.auth.AuthRepository
import com.davex.movies.data.downloads.DavexDownloadManager
import com.davex.movies.data.local.SettingsStore
import com.davex.movies.data.remote.NetworkGraph
import com.davex.movies.music.MusicRepository

/** Context-bound singletons, initialised once from MainActivity. */
object AppGraph {
    lateinit var settings: SettingsStore
        private set
    lateinit var auth: AuthRepository
        private set
    lateinit var downloads: DavexDownloadManager
        private set
    lateinit var music: MusicRepository
        private set

    fun init(context: Context) {
        if (::settings.isInitialized) return
        val appContext = context.applicationContext
        settings = SettingsStore(appContext)
        auth = AuthRepository(settings)
        downloads = DavexDownloadManager(appContext, settings)
        music = MusicRepository(NetworkGraph.api, NetworkGraph.ytmProvider, NetworkGraph.obito)
    }
}
