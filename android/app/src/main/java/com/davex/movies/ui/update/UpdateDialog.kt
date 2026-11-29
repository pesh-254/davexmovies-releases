package com.davex.movies.ui.update

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.davex.movies.data.update.AppUpdate
import kotlinx.coroutines.launch

/**
 * The automatic update prompt: checks once when first composed (cold
 * start), and shows the offer whenever [AppUpdate.available] is set —
 * including by the manual "Check for updates" row in Profile.
 */
@Composable
fun UpdateDialog() {
    val context = LocalContext.current
    val info by AppUpdate.available.collectAsState()
    val scope = rememberCoroutineScope()
    var progress by remember { mutableStateOf<Int?>(null) }
    var failed by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { AppUpdate.refresh(context) }

    val current = info ?: return
    AlertDialog(
        onDismissRequest = { if (progress == null) AppUpdate.dismiss() },
        title = { Text("Update available — v${current.versionName}") },
        text = {
            Column {
                if (current.notes.isNotBlank()) {
                    Text(current.notes)
                }
                val currentProgress = progress
                if (currentProgress != null) {
                    Spacer(Modifier.height(16.dp))
                    LinearProgressIndicator(
                        progress = { currentProgress / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text("Downloading… $currentProgress%")
                } else if (failed) {
                    Spacer(Modifier.height(12.dp))
                    Text("Download failed — check your connection and try again.")
                }
            }
        },
        confirmButton = {
            Button(
                enabled = progress == null,
                onClick = {
                    if (!AppUpdate.canInstall(context)) {
                        // Android needs a one-time per-app grant before we
                        // may install; after it, tapping Update again works.
                        AppUpdate.openInstallPermissionSettings(context)
                        AppUpdate.dismiss()
                    } else {
                        failed = false
                        progress = 0
                        scope.launch {
                            val file = AppUpdate.download(context, current) { progress = it }
                            progress = null
                            if (file != null) {
                                AppUpdate.launchInstaller(context, file)
                                AppUpdate.clear()
                            } else {
                                failed = true
                            }
                        }
                    }
                },
            ) { Text(if (failed) "Retry" else "Update") }
        },
        dismissButton = {
            TextButton(
                enabled = progress == null,
                onClick = { AppUpdate.dismiss() },
            ) { Text("Later") }
        },
    )
}
