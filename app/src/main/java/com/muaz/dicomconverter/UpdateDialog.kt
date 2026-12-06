package com.muaz.dicomconverter

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private sealed interface UpdateUiState {
    data object Checking : UpdateUiState
    data object UpToDate : UpdateUiState
    data class Available(val info: UpdateInfo) : UpdateUiState
    data class Downloading(val info: UpdateInfo, val progress: Float) : UpdateUiState
    data class NeedPermission(val apk: File) : UpdateUiState
    data class Failed(val message: String) : UpdateUiState
}

@Composable
fun UpdateDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<UpdateUiState>(UpdateUiState.Checking) }

    suspend fun runCheck() {
        state = UpdateUiState.Checking
        state = when (val result = withContext(Dispatchers.IO) { Updater.checkForUpdate(context) }) {
            UpdateCheckResult.UpToDate -> UpdateUiState.UpToDate
            is UpdateCheckResult.Available -> UpdateUiState.Available(result.info)
            is UpdateCheckResult.Error -> UpdateUiState.Failed(result.message)
        }
    }

    fun installOrAskPermission(apk: File) {
        if (Updater.canInstall(context)) {
            Updater.install(context, apk)
            onDismiss()
        } else {
            state = UpdateUiState.NeedPermission(apk)
            context.startActivity(Updater.installPermissionIntent(context))
        }
    }

    fun startDownload(info: UpdateInfo) {
        scope.launch {
            state = UpdateUiState.Downloading(info, 0f)
            try {
                val apk = withContext(Dispatchers.IO) {
                    Updater.download(context, info) { p -> state = UpdateUiState.Downloading(info, p) }
                }
                installOrAskPermission(apk)
            } catch (e: Exception) {
                state = UpdateUiState.Failed(e.message ?: "İndirme başarısız.")
            }
        }
    }

    LaunchedEffect(Unit) { runCheck() }

    val currentVersion = Updater.installedVersionName(context)
    val busy = state is UpdateUiState.Checking || state is UpdateUiState.Downloading

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Uygulama Güncelleme") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "Yüklü sürüm: $currentVersion",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                when (val s = state) {
                    UpdateUiState.Checking -> {
                        Text("Güncelleme aranıyor…")
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    UpdateUiState.UpToDate -> Text("Uygulama güncel. 👍")
                    is UpdateUiState.Available -> {
                        Text("Yeni sürüm var: 1.${s.info.versionCode}")
                        if (s.info.notes.isNotBlank()) {
                            Text(s.info.notes, style = MaterialTheme.typography.bodySmall)
                        }
                        if (s.info.sizeBytes > 0) {
                            Text(
                                "Boyut: %.1f MB".format(s.info.sizeBytes / 1_048_576.0),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    is UpdateUiState.Downloading -> {
                        Text("İndiriliyor…")
                        if (s.progress >= 0f) {
                            LinearProgressIndicator(
                                progress = { s.progress },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                    is UpdateUiState.NeedPermission -> Text(
                        "Güncellemeyi kurabilmek için bu uygulamaya \"Bu kaynaktan izin ver\" seçeneğini aç, " +
                            "sonra buraya dönüp \"Yüklemeyi Başlat\"a bas."
                    )
                    is UpdateUiState.Failed -> Text(
                        s.message,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            when (val s = state) {
                is UpdateUiState.Available ->
                    TextButton(onClick = { startDownload(s.info) }) { Text("İndir ve Yükle") }
                is UpdateUiState.NeedPermission ->
                    TextButton(onClick = { installOrAskPermission(s.apk) }) { Text("Yüklemeyi Başlat") }
                is UpdateUiState.Failed ->
                    TextButton(onClick = { scope.launch { runCheck() } }) { Text("Tekrar Dene") }
                else -> {}
            }
        },
        dismissButton = {
            if (!busy) {
                TextButton(onClick = onDismiss) { Text("Kapat") }
            }
        }
    )
}
