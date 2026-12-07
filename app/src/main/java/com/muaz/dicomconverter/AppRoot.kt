package com.muaz.dicomconverter

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.RestoreFromTrash
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Transform
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class AppTab { CONVERT, GALLERY, TRASH }

private enum class ConfirmAction { MOVE_TO_TRASH, DELETE_FOREVER, EMPTY_TRASH }

private data class ViewerState(val list: List<SavedImage>, val index: Int)

/** Sistemin silme onayı beklenirken, reddedilirse geri alınacak çöp kayıtları. */
private data class PendingConsent(val uris: List<Uri>, val trashIds: List<String>)

private fun toggle(set: Set<String>, key: String): Set<String> =
    if (key in set) set - key else set + key

/** Çocuğu ölçer ama görünmezken yerleştirmez; böylece sekme değişince durumu (açık DICOM vb.) kaybolmaz. */
private fun Modifier.keepAlive(visible: Boolean): Modifier = this.layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    if (visible) {
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    } else {
        layout(0, 0) {}
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var tab by remember { mutableStateOf(AppTab.CONVERT) }
    var showUpdate by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var images by remember { mutableStateOf<List<SavedImage>>(emptyList()) }
    var trashItems by remember { mutableStateOf<List<TrashItem>>(emptyList()) }
    var viewer by remember { mutableStateOf<ViewerState?>(null) }

    var selectedGallery by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedTrash by remember { mutableStateOf<Set<String>>(emptySet()) }
    var confirm by remember { mutableStateOf<ConfirmAction?>(null) }
    var pendingConsent by remember { mutableStateOf<PendingConsent?>(null) }

    val trashImages = remember(trashItems) { trashItems.map { SavedImage(it.uri, it.name) } }

    val mediaPermission = if (Build.VERSION.SDK_INT >= 33) {
        Manifest.permission.READ_MEDIA_IMAGES
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, mediaPermission) == PackageManager.PERMISSION_GRANTED
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted -> hasPermission = granted }

    // Android'in "bu fotoğrafları silmek için izin ver" penceresinin sonucu
    val consentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val pending = pendingConsent
        pendingConsent = null
        scope.launch {
            if (pending != null) {
                if (result.resultCode == Activity.RESULT_OK) {
                    Toast.makeText(
                        context, "${pending.uris.size} görüntü çöp kutusuna taşındı", Toast.LENGTH_SHORT
                    ).show()
                } else {
                    withContext(Dispatchers.IO) {
                        pending.trashIds.forEach { TrashManager.discard(context, it) }
                    }
                    Toast.makeText(context, "Silme iptal edildi", Toast.LENGTH_SHORT).show()
                }
            }
            refresh++
        }
    }

    // Sekme açıldığında, izin değiştiğinde veya bir şey değiştiğinde listeleri yenile
    LaunchedEffect(tab, hasPermission, refresh) {
        trashItems = withContext(Dispatchers.IO) { TrashManager.list(context) }
        if (tab == AppTab.GALLERY) {
            images = loadSavedImages(context)
        }
    }
    // İlk kez galeriye girildiğinde izin iste
    LaunchedEffect(tab) {
        if (tab == AppTab.GALLERY && !hasPermission) {
            permissionLauncher.launch(mediaPermission)
        }
    }

    fun switchTab(next: AppTab) {
        tab = next
        selectedGallery = emptySet()
        selectedTrash = emptySet()
    }

    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()

    fun moveSelectedToTrash() {
        val uris = images.filter { it.uri.toString() in selectedGallery }.map { it.uri }
        selectedGallery = emptySet()
        if (uris.isEmpty()) return
        scope.launch {
            val r = withContext(Dispatchers.IO) { TrashManager.moveToTrash(context, uris) }
            if (r.needsConsent.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                pendingConsent = PendingConsent(r.needsConsent, r.consentTrashIds)
                val sender = MediaStore.createDeleteRequest(context.contentResolver, r.needsConsent).intentSender
                consentLauncher.launch(IntentSenderRequest.Builder(sender).build())
            }
            if (r.trashed > 0) {
                toast("${r.trashed} görüntü çöp kutusuna taşındı")
            }
            if (r.failed > 0) {
                toast("${r.failed} görüntü silinemedi")
            }
            refresh++
        }
    }

    fun restoreSelected() {
        val items = trashItems.filter { it.uri.toString() in selectedTrash }
        selectedTrash = emptySet()
        if (items.isEmpty()) return
        scope.launch {
            val ok = withContext(Dispatchers.IO) { TrashManager.restore(context, items) }
            toast("$ok görüntü geri yüklendi (Galeri sekmesinde)")
            refresh++
        }
    }

    fun deleteForever(items: List<TrashItem>) {
        selectedTrash = emptySet()
        if (items.isEmpty()) return
        scope.launch {
            withContext(Dispatchers.IO) { TrashManager.deletePermanently(context, items) }
            toast("${items.size} görüntü kalıcı olarak silindi")
            refresh++
        }
    }

    val selectionCount = when (tab) {
        AppTab.GALLERY -> selectedGallery.size
        AppTab.TRASH -> selectedTrash.size
        AppTab.CONVERT -> 0
    }

    // Seçim açıkken geri tuşu önce seçimi kapatır
    BackHandler(enabled = selectionCount > 0) {
        selectedGallery = emptySet()
        selectedTrash = emptySet()
    }

    val openViewer = viewer
    if (openViewer != null) {
        ImageViewer(
            images = openViewer.list,
            startIndex = openViewer.index,
            onClose = { viewer = null }
        )
    } else {
        Scaffold(
            topBar = {
                if (selectionCount > 0) {
                    TopAppBar(
                        navigationIcon = {
                            IconButton(onClick = {
                                selectedGallery = emptySet()
                                selectedTrash = emptySet()
                            }) {
                                Icon(Icons.Default.Close, contentDescription = "Seçimi kapat")
                            }
                        },
                        title = { Text("$selectionCount seçili", fontWeight = FontWeight.Bold) },
                        actions = {
                            IconButton(onClick = {
                                if (tab == AppTab.GALLERY) {
                                    selectedGallery = images.map { it.uri.toString() }.toSet()
                                } else {
                                    selectedTrash = trashItems.map { it.uri.toString() }.toSet()
                                }
                            }) {
                                Icon(Icons.Default.SelectAll, contentDescription = "Tümünü seç")
                            }
                            if (tab == AppTab.GALLERY) {
                                IconButton(onClick = { confirm = ConfirmAction.MOVE_TO_TRASH }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Çöp kutusuna taşı")
                                }
                            } else {
                                IconButton(onClick = { restoreSelected() }) {
                                    Icon(Icons.Default.RestoreFromTrash, contentDescription = "Geri yükle")
                                }
                                IconButton(onClick = { confirm = ConfirmAction.DELETE_FOREVER }) {
                                    Icon(Icons.Default.DeleteForever, contentDescription = "Kalıcı sil")
                                }
                            }
                        }
                    )
                } else {
                    TopAppBar(
                        title = {
                            Text(
                                when (tab) {
                                    AppTab.CONVERT -> "DICOM Dönüştürücü"
                                    AppTab.GALLERY -> "Galeri"
                                    AppTab.TRASH -> "Çöp Kutusu"
                                },
                                fontWeight = FontWeight.Bold
                            )
                        },
                        actions = {
                            if (tab == AppTab.TRASH && trashItems.isNotEmpty()) {
                                TextButton(onClick = { confirm = ConfirmAction.EMPTY_TRASH }) {
                                    Text("Boşalt")
                                }
                            }
                            IconButton(onClick = { showUpdate = true }) {
                                Icon(Icons.Default.SystemUpdate, contentDescription = "Güncelle")
                            }
                        }
                    )
                }
            },
            bottomBar = {
                NavigationBar {
                    NavigationBarItem(
                        selected = tab == AppTab.CONVERT,
                        onClick = { switchTab(AppTab.CONVERT) },
                        icon = { Icon(Icons.Default.Transform, contentDescription = null) },
                        label = { Text("Dönüştür") }
                    )
                    NavigationBarItem(
                        selected = tab == AppTab.GALLERY,
                        onClick = { switchTab(AppTab.GALLERY) },
                        icon = { Icon(Icons.Default.PhotoLibrary, contentDescription = null) },
                        label = { Text("Galeri") }
                    )
                    NavigationBarItem(
                        selected = tab == AppTab.TRASH,
                        onClick = { switchTab(AppTab.TRASH) },
                        icon = {
                            if (trashItems.isNotEmpty()) {
                                BadgedBox(badge = { Badge { Text("${trashItems.size}") } }) {
                                    Icon(Icons.Default.Delete, contentDescription = null)
                                }
                            } else {
                                Icon(Icons.Default.Delete, contentDescription = null)
                            }
                        },
                        label = { Text("Çöp Kutusu") }
                    )
                }
            }
        ) { padding ->
            Box(modifier = Modifier.padding(padding).fillMaxSize()) {
                DicomConverterScreen(
                    modifier = Modifier.keepAlive(tab == AppTab.CONVERT),
                    onImagesSaved = { refresh++ }
                )
                when (tab) {
                    AppTab.GALLERY -> ImageGridScreen(
                        images = images,
                        selected = selectedGallery,
                        onClick = { i ->
                            if (selectedGallery.isNotEmpty()) {
                                selectedGallery = toggle(selectedGallery, images[i].uri.toString())
                            } else {
                                viewer = ViewerState(images, i)
                            }
                        },
                        onLongClick = { i ->
                            selectedGallery = toggle(selectedGallery, images[i].uri.toString())
                        },
                        emptyText = "Henüz dönüştürülmüş görüntü yok.",
                        headerText = "${images.size} görüntü  •  silmek için basılı tutup seç",
                        showPermissionBanner = !hasPermission,
                        onRequestPermission = { permissionLauncher.launch(mediaPermission) }
                    )
                    AppTab.TRASH -> ImageGridScreen(
                        images = trashImages,
                        selected = selectedTrash,
                        onClick = { i ->
                            if (selectedTrash.isNotEmpty()) {
                                selectedTrash = toggle(selectedTrash, trashImages[i].uri.toString())
                            } else {
                                viewer = ViewerState(trashImages, i)
                            }
                        },
                        onLongClick = { i ->
                            selectedTrash = toggle(selectedTrash, trashImages[i].uri.toString())
                        },
                        emptyText = "Çöp kutusu boş.",
                        headerText = "${trashImages.size} öğe  •  ${TrashManager.RETENTION_DAYS} gün sonra otomatik olarak kalıcı silinir"
                    )
                    AppTab.CONVERT -> {}
                }
            }
        }
    }

    confirm?.let { action ->
        val (title, message, confirmLabel) = when (action) {
            ConfirmAction.MOVE_TO_TRASH -> Triple(
                "Çöp kutusuna taşı",
                "${selectedGallery.size} görüntü galeriden kalkıp çöp kutusuna taşınacak. " +
                    "${TrashManager.RETENTION_DAYS} gün içinde geri yükleyebilirsin.",
                "Taşı"
            )
            ConfirmAction.DELETE_FOREVER -> Triple(
                "Kalıcı olarak sil",
                "${selectedTrash.size} görüntü kalıcı olarak silinecek. Bu işlem geri alınamaz.",
                "Kalıcı Sil"
            )
            ConfirmAction.EMPTY_TRASH -> Triple(
                "Çöp kutusunu boşalt",
                "Çöp kutusundaki ${trashItems.size} görüntünün hepsi kalıcı olarak silinecek. " +
                    "Bu işlem geri alınamaz.",
                "Boşalt"
            )
        }
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(title) },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    when (action) {
                        ConfirmAction.MOVE_TO_TRASH -> moveSelectedToTrash()
                        ConfirmAction.DELETE_FOREVER ->
                            deleteForever(trashItems.filter { it.uri.toString() in selectedTrash })
                        ConfirmAction.EMPTY_TRASH -> deleteForever(trashItems)
                    }
                }) { Text(confirmLabel) }
            },
            dismissButton = {
                TextButton(onClick = { confirm = null }) { Text("Vazgeç") }
            }
        )
    }

    if (showUpdate) {
        UpdateDialog(onDismiss = { showUpdate = false })
    }
}
