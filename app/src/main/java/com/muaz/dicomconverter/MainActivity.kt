package com.muaz.dicomconverter

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    AppRoot()
                }
            }
        }
    }
}

private enum class AppTab { CONVERT, GALLERY }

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

    var tab by remember { mutableStateOf(AppTab.CONVERT) }
    var showUpdate by remember { mutableStateOf(false) }
    var galleryRefresh by remember { mutableIntStateOf(0) }
    var images by remember { mutableStateOf<List<SavedImage>>(emptyList()) }
    var viewerIndex by remember { mutableStateOf<Int?>(null) }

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

    // Galeri sekmesi açıldığında, izin değiştiğinde veya yeni dosya kaydedildiğinde listeyi yenile
    LaunchedEffect(tab, hasPermission, galleryRefresh) {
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

    val openIndex = viewerIndex
    if (openIndex != null) {
        ImageViewer(
            images = images,
            startIndex = openIndex,
            onClose = { viewerIndex = null }
        )
    } else {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("DICOM Dönüştürücü", fontWeight = FontWeight.Bold) },
                    actions = {
                        IconButton(onClick = { showUpdate = true }) {
                            Icon(Icons.Default.SystemUpdate, contentDescription = "Güncelle")
                        }
                    }
                )
            },
            bottomBar = {
                NavigationBar {
                    NavigationBarItem(
                        selected = tab == AppTab.CONVERT,
                        onClick = { tab = AppTab.CONVERT },
                        icon = { Icon(Icons.Default.Transform, contentDescription = null) },
                        label = { Text("Dönüştür") }
                    )
                    NavigationBarItem(
                        selected = tab == AppTab.GALLERY,
                        onClick = { tab = AppTab.GALLERY },
                        icon = { Icon(Icons.Default.PhotoLibrary, contentDescription = null) },
                        label = { Text("Galeri") }
                    )
                }
            }
        ) { padding ->
            Box(modifier = Modifier.padding(padding).fillMaxSize()) {
                DicomConverterScreen(
                    modifier = Modifier.keepAlive(tab == AppTab.CONVERT),
                    onImagesSaved = { galleryRefresh++ }
                )
                if (tab == AppTab.GALLERY) {
                    GalleryScreen(
                        images = images,
                        hasPermission = hasPermission,
                        onRequestPermission = { permissionLauncher.launch(mediaPermission) },
                        onOpen = { viewerIndex = it }
                    )
                }
            }
        }
    }

    if (showUpdate) {
        UpdateDialog(onDismiss = { showUpdate = false })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DicomConverterScreen(
    modifier: Modifier = Modifier,
    onImagesSaved: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var dicomData by remember { mutableStateOf<DicomData?>(null) }
    var fileBaseName by remember { mutableStateOf("dicom") }
    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var frameStats by remember { mutableStateOf<FrameStats?>(null) }

    var currentFrame by remember { mutableIntStateOf(0) }
    var windowCenter by remember { mutableFloatStateOf(0f) }
    var windowWidth by remember { mutableFloatStateOf(100f) }
    var invertColors by remember { mutableStateOf(false) }

    var outputFormat by remember { mutableStateOf(OutputFormat.JPG) }
    var jpgQuality by remember { mutableIntStateOf(95) }

    var isLoading by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var lastSavedUri by remember { mutableStateOf<Uri?>(null) }

    fun rerender(
        data: DicomData,
        frame: Int,
        wc: Float?,
        ww: Float?,
        invert: Boolean
    ) {
        scope.launch {
            try {
                val bmp = withContext(Dispatchers.Default) {
                    DicomParser.renderFrame(
                        dicom = data,
                        frameIndex = frame,
                        windowCenter = wc?.toDouble(),
                        windowWidth = ww?.toDouble(),
                        invert = invert
                    )
                }
                previewBitmap = bmp
                errorMessage = null
            } catch (e: Exception) {
                errorMessage = e.message ?: "Görüntü işleme hatası."
            }
        }
    }

    val singlePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            isLoading = true
            errorMessage = null
            statusMessage = null
            lastSavedUri = null
            try {
                val name = ImageSaver.getFileNameWithoutExtension(context, uri)
                val parsed = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { DicomParser.parse(it) }
                        ?: throw IllegalStateException("Dosya okunamadı.")
                }
                val stats = withContext(Dispatchers.Default) {
                    DicomParser.computeFrameStats(parsed, 0)
                }
                val bmp = withContext(Dispatchers.Default) {
                    DicomParser.renderFrame(
                        dicom = parsed,
                        frameIndex = 0,
                        windowCenter = stats.suggestedCenter,
                        windowWidth = stats.suggestedWidth,
                        invert = false
                    )
                }
                fileBaseName = name
                dicomData = parsed
                frameStats = stats
                currentFrame = 0
                windowCenter = stats.suggestedCenter.toFloat()
                windowWidth = stats.suggestedWidth.toFloat()
                invertColors = false
                previewBitmap = bmp
            } catch (e: Exception) {
                dicomData = null
                previewBitmap = null
                errorMessage = e.message ?: "DICOM dosyası açılamadı."
            } finally {
                isLoading = false
            }
        }
    }

    val batchPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            isLoading = true
            errorMessage = null
            var successCount = 0
            var failCount = 0
            var lastErr = ""

            withContext(Dispatchers.IO) {
                uris.forEachIndexed { index, uri ->
                    withContext(Dispatchers.Main) {
                        statusMessage = "Toplu dönüştürülüyor: ${index + 1} / ${uris.size}"
                    }
                    try {
                        val name = ImageSaver.getFileNameWithoutExtension(context, uri)
                        val parsed = context.contentResolver.openInputStream(uri)?.use {
                            DicomParser.parse(it)
                        } ?: throw IllegalStateException("Okuma hatası")
                        val bmp = DicomParser.renderFrame(parsed, 0)
                        ImageSaver.saveBitmap(context, bmp, name, outputFormat, jpgQuality)
                        bmp.recycle()
                        successCount++
                    } catch (e: Exception) {
                        failCount++
                        lastErr = e.message ?: "Bilinmeyen hata"
                    }
                }
            }

            isLoading = false
            statusMessage = "Tamamlandı: $successCount dosya Pictures/DicomConverter klasörüne kaydedildi." +
                    if (failCount > 0) " ($failCount başarısız)" else ""
            if (failCount > 0) {
                errorMessage = "Bazı dosyalar dönüştürülemedi: $lastErr"
            }
            if (successCount > 0) onImagesSaved()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Dosya Seçim Butonları
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = { singlePicker.launch(arrayOf("*/*")) },
                modifier = Modifier.weight(1f),
                enabled = !isLoading
            ) {
                Icon(Icons.Default.FileOpen, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Tek Dosya")
            }

            FilledTonalButton(
                onClick = { batchPicker.launch(arrayOf("*/*")) },
                modifier = Modifier.weight(1f),
                enabled = !isLoading
            ) {
                Icon(Icons.Default.FolderCopy, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Toplu Seç")
            }
        }

        // Çıktı Biçimi & Kalite
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Çıktı Formatı", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutputFormat.entries.forEach { fmt ->
                        FilterChip(
                            selected = outputFormat == fmt,
                            onClick = { outputFormat = fmt },
                            label = { Text(fmt.label) }
                        )
                    }
                }
                if (outputFormat == OutputFormat.JPG) {
                    Text(
                        "JPG Kalitesi: %$jpgQuality",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Slider(
                        value = jpgQuality.toFloat(),
                        onValueChange = { jpgQuality = it.roundToInt() },
                        valueRange = 50f..100f
                    )
                }
            }
        }

        if (isLoading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        statusMessage?.let { msg ->
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer
                )
            ) {
                Text(
                    text = msg,
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }

        errorMessage?.let { err ->
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                )
            ) {
                Text(
                    text = err,
                    modifier = Modifier.padding(12.dp),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }

        // Önizleme ve Ayarlar
        val activeDicom = dicomData
        val activeBitmap = previewBitmap

        if (activeDicom != null && activeBitmap != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 240.dp, max = 380.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    bitmap = activeBitmap.asImageBitmap(),
                    contentDescription = "DICOM Önizleme",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit
                )
            }

            // Meta Bilgi Kartı
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        "$fileBaseName.dcm",
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        "Modalite: ${activeDicom.modality}  •  ${activeBitmap.width}×${activeBitmap.height}  •  ${activeDicom.bitsAllocated}-bit",
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (activeDicom.patientName != "-") {
                        Text(
                            "Hasta: ${activeDicom.patientName}",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Text(
                        "Syntax: ${activeDicom.transferSyntaxUid}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Çok Kareli (Multi-frame) Seçici
            if (activeDicom.numberOfFrames > 1) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            "Kare (Slice): ${currentFrame + 1} / ${activeDicom.numberOfFrames}",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Slider(
                            value = currentFrame.toFloat(),
                            onValueChange = {
                                val next = it.roundToInt().coerceIn(0, activeDicom.numberOfFrames - 1)
                                if (next != currentFrame) {
                                    currentFrame = next
                                    rerender(activeDicom, next, windowCenter, windowWidth, invertColors)
                                }
                            },
                            valueRange = 0f..(activeDicom.numberOfFrames - 1).toFloat()
                        )
                    }
                }
            }

            // Parlaklık / Kontrast (Window Level & Width)
            val stats = frameStats
            if (activeDicom.isGrayscaleAdjustable && stats != null) {
                val minBound = minOf(stats.minValue.toFloat(), stats.suggestedCenter.toFloat())
                val maxBound = maxOf(stats.maxValue.toFloat(), stats.suggestedCenter.toFloat(), minBound + 10f)
                val maxWidth = maxOf((maxBound - minBound) * 1.5f, stats.suggestedWidth.toFloat(), 10f)

                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Görüntü Ayarları", style = MaterialTheme.typography.titleSmall)
                            TextButton(onClick = {
                                windowCenter = stats.suggestedCenter.toFloat()
                                windowWidth = stats.suggestedWidth.toFloat()
                                invertColors = false
                                rerender(activeDicom, currentFrame, windowCenter, windowWidth, false)
                            }) {
                                Text("Sıfırla")
                            }
                        }

                        Text("Parlaklık (WC): ${windowCenter.roundToInt()}", style = MaterialTheme.typography.bodySmall)
                        Slider(
                            value = windowCenter.coerceIn(minBound, maxBound),
                            onValueChange = {
                                windowCenter = it
                                rerender(activeDicom, currentFrame, windowCenter, windowWidth, invertColors)
                            },
                            valueRange = minBound..maxBound
                        )

                        Text("Kontrast (WW): ${windowWidth.roundToInt()}", style = MaterialTheme.typography.bodySmall)
                        Slider(
                            value = windowWidth.coerceIn(1f, maxWidth),
                            onValueChange = {
                                windowWidth = it
                                rerender(activeDicom, currentFrame, windowCenter, windowWidth, invertColors)
                            },
                            valueRange = 1f..maxWidth
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Negatif (Ters Çevir)", style = MaterialTheme.typography.bodyMedium)
                            Switch(
                                checked = invertColors,
                                onCheckedChange = {
                                    invertColors = it
                                    rerender(activeDicom, currentFrame, windowCenter, windowWidth, it)
                                }
                            )
                        }
                    }
                }
            }

            // Kaydet ve Paylaş
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = {
                        scope.launch {
                            isLoading = true
                            try {
                                val suffix = if (activeDicom.numberOfFrames > 1) "_f${currentFrame + 1}" else ""
                                val savedUri = withContext(Dispatchers.IO) {
                                    ImageSaver.saveBitmap(
                                        context = context,
                                        bitmap = activeBitmap,
                                        baseFileName = "$fileBaseName$suffix",
                                        format = outputFormat,
                                        jpgQuality = jpgQuality
                                    )
                                }
                                lastSavedUri = savedUri
                                onImagesSaved()
                                statusMessage = "Kaydedildi: Pictures/DicomConverter (Galeri sekmesinde görebilirsin)"
                                Toast.makeText(context, "Kaydedildi!", Toast.LENGTH_SHORT).show()
                            } catch (e: Exception) {
                                errorMessage = e.message ?: "Kaydetme hatası."
                            } finally {
                                isLoading = false
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = !isLoading
                ) {
                    Icon(Icons.Default.Save, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("${outputFormat.label} Kaydet")
                }

                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val uriToShare = lastSavedUri ?: withContext(Dispatchers.IO) {
                                ImageSaver.saveBitmap(
                                    context = context,
                                    bitmap = activeBitmap,
                                    baseFileName = fileBaseName,
                                    format = outputFormat,
                                    jpgQuality = jpgQuality
                                )
                            }.also {
                                lastSavedUri = it
                                onImagesSaved()
                            }

                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = outputFormat.mimeType
                                putExtra(Intent.EXTRA_STREAM, uriToShare)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(shareIntent, "Görüntüyü Paylaş"))
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = !isLoading
                ) {
                    Icon(Icons.Default.Share, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Paylaş")
                }
            }
        } else if (!isLoading && errorMessage == null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 48.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "Başlamak için bir veya birden fazla .dcm dosyası seç.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
