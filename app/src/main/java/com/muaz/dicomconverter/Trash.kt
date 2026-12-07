package com.muaz.dicomconverter

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class TrashItem(
    val id: String,
    val name: String,
    val mimeType: String,
    val deletedAt: Long,
    val file: File
) {
    val uri: Uri get() = Uri.fromFile(file)
}

data class TrashMoveResult(
    /** Çöp kutusuna alınıp galeriden silinenler */
    val trashed: Int,
    val failed: Int,
    /** Sistemin kullanıcıdan silme onayı istemesi gerekenler (başka bir kurulumdan kalan dosyalar) */
    val needsConsent: List<Uri>,
    /** Onay reddedilirse çöpten geri alınacak kayıtlar */
    val consentTrashIds: List<String>
)

/**
 * Çöp kutusu uygulamaya özel klasörde tutulur (filesDir/trash): her öğe için bir .bin (görüntü)
 * ve bir .json (ad, tür, silinme zamanı). Böylece galeriden gerçekten kalkar, ama geri yüklenebilir.
 */
object TrashManager {
    const val RETENTION_DAYS = 30
    private const val DAY_MS = 24L * 60 * 60 * 1000

    private fun dir(context: Context): File = File(context.filesDir, "trash").apply { mkdirs() }

    /** Çöp kutusundaki öğeleri (en yeni üstte) döndürür; süresi dolanları kalıcı olarak siler. */
    fun list(context: Context): List<TrashItem> {
        val d = dir(context)
        val now = System.currentTimeMillis()
        val out = mutableListOf<TrashItem>()
        d.listFiles { f -> f.extension == "json" }?.forEach { meta ->
            val id = meta.nameWithoutExtension
            val data = File(d, "$id.bin")
            try {
                val json = JSONObject(meta.readText())
                val deletedAt = json.optLong("deletedAt")
                if (!data.exists() || now - deletedAt > RETENTION_DAYS * DAY_MS) {
                    data.delete()
                    meta.delete()
                } else {
                    out += TrashItem(
                        id = id,
                        name = json.optString("name", id),
                        mimeType = json.optString("mime", "image/jpeg"),
                        deletedAt = deletedAt,
                        file = data
                    )
                }
            } catch (e: Exception) {
                data.delete()
                meta.delete()
            }
        }
        return out.sortedByDescending { it.deletedAt }
    }

    fun discard(context: Context, id: String) {
        val d = dir(context)
        File(d, "$id.bin").delete()
        File(d, "$id.json").delete()
    }

    private fun copyToTrash(context: Context, uri: Uri): String? {
        val resolver = context.contentResolver
        var name = "dicom_${System.currentTimeMillis()}.jpg"
        var mime = "image/jpeg"
        resolver.query(
            uri,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE),
            null, null, null
        )?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.takeIf { it.isNotBlank() }?.let { name = it }
                c.getString(1)?.takeIf { it.isNotBlank() }?.let { mime = it }
            }
        }

        val id = UUID.randomUUID().toString()
        val d = dir(context)
        val data = File(d, "$id.bin")
        val meta = File(d, "$id.json")
        return try {
            val input = resolver.openInputStream(uri) ?: return null
            input.use { i -> data.outputStream().use { o -> i.copyTo(o) } }
            meta.writeText(
                JSONObject()
                    .put("name", name)
                    .put("mime", mime)
                    .put("deletedAt", System.currentTimeMillis())
                    .toString()
            )
            id
        } catch (e: Exception) {
            data.delete()
            meta.delete()
            null
        }
    }

    /** Görüntüleri çöp kutusuna kopyalar, sonra galeriden (MediaStore) siler. */
    fun moveToTrash(context: Context, uris: List<Uri>): TrashMoveResult {
        val resolver = context.contentResolver
        var trashed = 0
        var failed = 0
        val consentUris = mutableListOf<Uri>()
        val consentIds = mutableListOf<String>()

        for (uri in uris) {
            val id = copyToTrash(context, uri)
            if (id == null) {
                failed++
                continue
            }
            try {
                val rows = resolver.delete(uri, null, null)
                if (rows > 0) {
                    trashed++
                } else {
                    discard(context, id)
                    failed++
                }
            } catch (e: SecurityException) {
                // Dosya bu kurulumun değil (ör. eski kurulumdan kalan): Android 11+ sistem onayı ister.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    consentUris += uri
                    consentIds += id
                } else {
                    discard(context, id)
                    failed++
                }
            } catch (e: Exception) {
                discard(context, id)
                failed++
            }
        }
        return TrashMoveResult(trashed, failed, consentUris, consentIds)
    }

    /** Öğeleri Pictures/DicomConverter klasörüne geri koyar; geri yüklenen sayıyı döndürür. */
    fun restore(context: Context, items: List<TrashItem>): Int {
        val resolver = context.contentResolver
        var ok = 0
        for (item in items) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, item.name)
                put(MediaStore.Images.Media.MIME_TYPE, item.mimeType)
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/DicomConverter")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: continue
            try {
                val out = resolver.openOutputStream(uri) ?: throw IllegalStateException("Çıktı akışı açılamadı.")
                out.use { o -> item.file.inputStream().use { it.copyTo(o) } }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                discard(context, item.id)
                ok++
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
            }
        }
        return ok
    }

    fun deletePermanently(context: Context, items: List<TrashItem>) {
        items.forEach { discard(context, it.id) }
    }
}
