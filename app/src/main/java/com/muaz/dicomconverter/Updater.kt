package com.muaz.dicomconverter

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

const val GITHUB_OWNER = "muaz05d"
const val GITHUB_REPO = "DICOM"

data class UpdateInfo(
    val versionCode: Long,
    val tag: String,
    val notes: String,
    val apkUrl: String,
    val sizeBytes: Long
)

sealed interface UpdateCheckResult {
    data object UpToDate : UpdateCheckResult
    data class Available(val info: UpdateInfo) : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}

object Updater {

    fun installedVersionCode(context: Context): Long =
        context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode

    fun installedVersionName(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"

    /** Ağ çağrısı yapar; IO iş parçacığından çağır. */
    fun checkForUpdate(context: Context): UpdateCheckResult {
        val api = "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
        val conn = (URL(api).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "DicomConverter-Updater")
        }
        return try {
            when (val code = conn.responseCode) {
                200 -> parseRelease(context, conn.inputStream.bufferedReader().use { it.readText() })
                404 -> UpdateCheckResult.Error(
                    "Yayınlanmış sürüm bulunamadı (404). Depo özel (private) ise güncelleme kontrolü çalışmaz; " +
                        "depo herkese açık olmalı ve en az bir sürüm yayınlanmış olmalı."
                )
                403, 429 -> UpdateCheckResult.Error("GitHub istek sınırına takıldı. Biraz sonra tekrar dene.")
                else -> UpdateCheckResult.Error("Sunucu hatası ($code).")
            }
        } catch (e: IOException) {
            UpdateCheckResult.Error("İnternet bağlantısı yok veya GitHub'a ulaşılamadı.")
        } catch (e: Exception) {
            UpdateCheckResult.Error(e.message ?: "Güncelleme kontrolü başarısız.")
        } finally {
            conn.disconnect()
        }
    }

    private fun parseRelease(context: Context, body: String): UpdateCheckResult {
        val json = JSONObject(body)
        val tag = json.optString("tag_name")
        val remoteCode = Regex("(\\d+)$").find(tag)?.value?.toLongOrNull()
            ?: return UpdateCheckResult.Error("Sürüm numarası okunamadı (etiket: $tag).")

        var apkUrl: String? = null
        var size = 0L
        val assets = json.optJSONArray("assets")
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                if (asset.optString("name").endsWith(".apk", ignoreCase = true)) {
                    apkUrl = asset.optString("browser_download_url")
                    size = asset.optLong("size", 0L)
                    break
                }
            }
        }
        if (apkUrl.isNullOrBlank()) {
            return UpdateCheckResult.Error("Son sürümde APK dosyası bulunamadı.")
        }

        return if (remoteCode > installedVersionCode(context)) {
            UpdateCheckResult.Available(
                UpdateInfo(remoteCode, tag, json.optString("body").trim(), apkUrl, size)
            )
        } else {
            UpdateCheckResult.UpToDate
        }
    }

    /** APK'yı önbelleğe indirir. IO iş parçacığından çağır; ilerleme 0..1, bilinmiyorsa -1. */
    fun download(context: Context, info: UpdateInfo, onProgress: (Float) -> Unit): File {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "DicomConverter.apk")

        val conn = (URL(info.apkUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "DicomConverter-Updater")
        }
        try {
            if (conn.responseCode != 200) {
                throw IOException("İndirme başarısız (${conn.responseCode}).")
            }
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: info.sizeBytes
            var read = 0L
            var lastPercent = -1
            conn.inputStream.use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        read += n
                        if (total > 0) {
                            val percent = (read * 100 / total).toInt()
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(read.toFloat() / total)
                            }
                        } else {
                            onProgress(-1f)
                        }
                    }
                }
            }
            if (file.length() == 0L) throw IOException("İndirilen dosya boş.")
            return file
        } finally {
            conn.disconnect()
        }
    }

    fun canInstall(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun installPermissionIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun install(context: Context, apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
