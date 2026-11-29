package com.davex.movies

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.davex.movies.data.AppGraph
import com.davex.movies.music.MusicController
import com.davex.movies.ui.navigation.AppNavHost
import com.davex.movies.ui.theme.DavexTheme
import com.davex.movies.ui.update.UpdateDialog
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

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
        MusicController.connect(applicationContext)
        lifecycleScope.launch { runCatching { AppGraph.auth.restore() } }
        askNotificationsOnce()
        setContent {
            DavexTheme {
                AppNavHost()
                UpdateDialog()
            }
        }
    }

    /** Ask for notifications on first launch (Android 13+); download and
     *  playback notifications need it. Denial is fine — nothing blocks. */
    private fun askNotificationsOnce() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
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
