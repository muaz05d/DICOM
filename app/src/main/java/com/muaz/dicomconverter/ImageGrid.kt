package com.muaz.dicomconverter

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp

/**
 * Galeri ve çöp kutusunun ortak ızgarası. Kısa dokunma [onClick], basılı tutma [onLongClick] çağırır;
 * seçim anahtarı görüntünün uri metnidir.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ImageGridScreen(
    images: List<SavedImage>,
    selected: Set<String>,
    onClick: (Int) -> Unit,
    onLongClick: (Int) -> Unit,
    emptyText: String,
    headerText: String,
    modifier: Modifier = Modifier,
    showPermissionBanner: Boolean = false,
    onRequestPermission: () -> Unit = {}
) {
    val selectionActive = selected.isNotEmpty()

    Column(modifier = modifier.fillMaxSize()) {
        if (showPermissionBanner) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer
                )
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        "Eski dönüştürmelerin de görünmesi için fotoğraflara erişim izni ver.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    TextButton(onClick = onRequestPermission) { Text("İzin Ver") }
                }
            }
        }

        if (images.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(emptyText, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            Text(
                headerText,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                itemsIndexed(images, key = { _, img -> img.uri.toString() }) { index, img ->
                    val isSelected = img.uri.toString() in selected
                    val thumb = rememberThumbnail(img.uri, 320)
                    Box(
                        modifier = Modifier
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.Black)
                            .combinedClickable(
                                onClick = { onClick(index) },
                                onLongClick = { onLongClick(index) }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (thumb != null) {
                            Image(
                                bitmap = thumb,
                                contentDescription = img.name,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .then(
                                        if (isSelected) Modifier
                                            .padding(10.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                        else Modifier
                                    ),
                                contentScale = ContentScale.Crop
                            )
                        }
                        if (selectionActive) {
                            Icon(
                                imageVector = if (isSelected) Icons.Default.CheckCircle
                                else Icons.Default.RadioButtonUnchecked,
                                contentDescription = if (isSelected) "Seçili" else "Seçili değil",
                                tint = if (isSelected) MaterialTheme.colorScheme.primary else Color.White,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(6.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
