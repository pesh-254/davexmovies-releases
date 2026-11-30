package com.davex.movies

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.davex.movies.data.AppGraph
import com.davex.movies.data.update.AppUpdate
import com.davex.movies.music.MusicController
import com.davex.movies.ui.navigation.AppNavHost
import com.davex.movies.ui.theme.DavexTheme
import com.davex.movies.ui.update.UpdateDialog
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    /** True once the normal startup path ran (not the crash screen). */
    private var graphReady = false
    private var notificationCheckDone = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        val crash = CrashLog.pending(this)
        if (crash != null) {
            showCrash(crash)
            return
        }
        enableEdgeToEdge()
        AppGraph.init(applicationContext)
        graphReady = true
        MusicController.connect(applicationContext)
        lifecycleScope.launch { runCatching { AppGraph.auth.restore() } }
        setContent {
            DavexTheme {
                val startupCheckComplete by AppUpdate.startupCheckComplete.collectAsState()
                if (startupCheckComplete) AppNavHost() else UpdateCheckScreen()
                UpdateDialog()
            }
        }
    }

    /**
     * Ask for notifications exactly once, on the first launch (Android
     * 13+); download and playback notifications need it. The ask is made
     * from onResume — a permission request fired synchronously from
     * onCreate, before the activity is resumed, is silently dropped on
     * some builds, which is why earlier versions never showed it. The
     * "asked" flag is persisted before launching, so a denial (or a
     * process death mid-dialog) never re-asks on later cold starts.
     */
    override fun onResume() {
        super.onResume()
        if (!graphReady || notificationCheckDone) return
        notificationCheckDone = true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) return
        lifecycleScope.launch {
            if (runCatching { AppGraph.settings.notificationsAsked.first() }.getOrDefault(true)) {
                return@launch
            }
            runCatching { AppGraph.settings.setNotificationsAsked() }
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    /** Plain framework-view crash screen (no Compose, so it renders even
     *  when the crash lives in the Compose/startup path itself). */
    private fun showCrash(text: String) {
        val padding = (24 * resources.displayMetrics.density).toInt()
        val message = android.widget.TextView(this).apply {
            this.text = text
            setTextIsSelectable(true)
            setPadding(padding, padding, padding, padding)
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 12f
        }
        val retry = android.widget.Button(this).apply {
            this.text = "Clear and try again"
            setOnClickListener {
                CrashLog.clear(this@MainActivity)
                recreate()
            }
        }
        val column = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(retry)
            addView(android.widget.ScrollView(this@MainActivity).apply { addView(message) })
        }
        setContentView(column)
    }
}

@Composable
private fun UpdateCheckScreen() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            CircularProgressIndicator()
            Text("Checking for updates…")
        }
    }
}
