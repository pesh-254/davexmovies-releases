package com.davex.movies.ui.update

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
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

/** Checks on startup and holds the app behind a required-update prompt. */
@Composable
fun UpdateDialog() {
    val context = LocalContext.current
    val info by AppUpdate.available.collectAsState()
    val scope = rememberCoroutineScope()
    var progress by remember { mutableStateOf<Int?>(null) }
    var downloading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { AppUpdate.refresh(context) }

    val current = info ?: return
    AlertDialog(
        // A newer release is mandatory: outside tap and Back cannot dismiss it.
        onDismissRequest = {},
        title = { Text("Update available") },
        text = {
            Column {
                if (downloading) {
                    Spacer(Modifier.height(8.dp))
                    val currentProgress = progress
                    if (currentProgress == null) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(
                            progress = { currentProgress / 100f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(currentProgress?.let { "Downloading… $it%" } ?: "Downloading…")
                } else if (failed) {
                    Text("Download failed. Check your connection and try again.")
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !downloading,
                onClick = {
                    if (!AppUpdate.canInstall(context)) {
                        // Keep the mandatory prompt active while the user grants
                        // the one-time Android permission, then returns here.
                        AppUpdate.openInstallPermissionSettings(context)
                    } else {
                        failed = false
                        progress = null
                        downloading = true
                        scope.launch {
                            val file = AppUpdate.download(context, current) { progress = it }
                            if (file == null) {
                                downloading = false
                                failed = true
                                return@launch
                            }
                            val installerStarted = runCatching {
                                AppUpdate.launchInstaller(context, file)
                            }.isSuccess
                            downloading = false
                            if (!installerStarted) failed = true
                        }
                    }
                },
            ) {
                Text(
                    when {
                        downloading -> "Downloading…"
                        failed -> "Retry"
                        else -> "Update"
                    },
                )
            }
        },
    )
}
