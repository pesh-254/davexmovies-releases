package com.davex.movies

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import com.davex.movies.data.AppGraph
import com.davex.movies.music.MusicController
import com.davex.movies.ui.navigation.AppNavHost
import com.davex.movies.ui.theme.DavexTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        AppGraph.init(applicationContext)
        MusicController.connect(applicationContext)
        lifecycleScope.launch { runCatching { AppGraph.auth.restore() } }
        setContent {
            DavexTheme {
                AppNavHost()
            }
        }
    }
}
