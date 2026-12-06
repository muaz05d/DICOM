package com.muaz.dicomconverter

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns

enum class OutputFormat(val label: String, val extension: String, val mimeType: String) {
    JPG("JPG", "jpg", "image/jpeg"),
    PNG("PNG", "png", "image/png")
}

object ImageSaver {

    fun getFileNameWithoutExtension(context: Context, uri: Uri): String {
        var name = "dicom_${System.currentTimeMillis()}"
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    val raw = cursor.getString(idx)
                    if (!raw.isNullOrBlank()) {
                        name = raw.substringBeforeLast('.')
                    }
                }
            }
        }
        return name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
    }

    fun saveBitmap(
        context: Context,
        bitmap: Bitmap,
        baseFileName: String,
        format: OutputFormat,
        jpgQuality: Int = 95
    ): Uri {
        val fileName = "${baseFileName}_${System.currentTimeMillis() % 10000}.${format.extension}"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, format.mimeType)
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/DicomConverter")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Galeriye dosya oluşturulamadı.")

        try {
            resolver.openOutputStream(uri)?.use { out ->
                val compressFormat = when (format) {
                    OutputFormat.JPG -> Bitmap.CompressFormat.JPEG
                    OutputFormat.PNG -> Bitmap.CompressFormat.PNG
                }
                val ok = bitmap.compress(compressFormat, jpgQuality.coerceIn(50, 100), out)
                if (!ok) throw IllegalStateException("Görüntü sıkıştırılamadı.")
            } ?: throw IllegalStateException("Çıktı akışı açılamadı.")

            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }
}
