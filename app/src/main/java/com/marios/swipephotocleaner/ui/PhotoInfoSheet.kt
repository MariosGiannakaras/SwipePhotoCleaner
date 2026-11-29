package com.marios.swipephotocleaner.ui

import android.graphics.BitmapFactory
import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.marios.swipephotocleaner.data.GalleryPhoto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

private data class PhotoProbe(
    val loading: Boolean = true,
    val dimensions: IntSize? = null,
    val mimeType: String? = null
)

/** Read-only details for the exact visible media record; no write access. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PhotoInfoSheet(photo: GalleryPhoto, onClose: () -> Unit) {
    val context = LocalContext.current
    val probe by key(photo) {
        produceState(initialValue = PhotoProbe()) {
            value = withContext(Dispatchers.IO) {
                val size = runCatching {
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    context.contentResolver.openInputStream(photo.uri)?.use {
                        BitmapFactory.decodeStream(it, null, options)
                    }
                    if (options.outWidth > 0 && options.outHeight > 0)
                        IntSize(options.outWidth, options.outHeight) else null
                }.getOrNull()
                val mime = runCatching {
                    context.contentResolver.getType(photo.uri)?.takeIf { it.isNotBlank() }
                }.getOrNull()
                PhotoProbe(loading = false, dimensions = size, mimeType = mime)
            }
        }
    }
    val format = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    fun date(ms: Long?): String = ms?.takeIf { it > 0L }?.let { format.format(Date(it)) } ?: "Unknown"
    val fields = listOf(
        "Name" to photo.name,
        "Folder" to photo.path,
        "Storage volume" to photo.volume,
        "File size" to (if (photo.size > 0) Formatter.formatFileSize(context, photo.size) else "Unknown"),
        "Image resolution" to (if (probe.loading) "Loading…" else
            probe.dimensions?.let { "${it.width} × ${it.height} px" } ?: "Unavailable"),
        "Format" to (if (probe.loading) "Loading…" else probe.mimeType ?: "Unknown"),
        "Captured" to date(photo.captureMs),
        "Modified" to date(photo.modifiedMs)
    )
    // Start expanded and keep the dismiss action outside the scroll area.
    // A tall metadata list or large fonts must never hide Done.
    // Reserve the status-bar region above the sheet. Its own window uses
    // contrast appropriate to the dimmed theme chrome behind it.
    ModalBottomSheet(onDismissRequest = onClose,
        modifier = Modifier.statusBarsPadding(),
        scrimColor = OrganizerPhotoSheetScrim,
        properties = ModalBottomSheetProperties(
            isAppearanceLightStatusBars = !LocalOrganizerDark.current,
            isAppearanceLightNavigationBars = !LocalOrganizerDark.current),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Photo information", Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = onClose) { Text("Done") }
            }
            Column(Modifier.weight(1f, fill = false).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val compact = maxWidth >= 310.dp && LocalDensity.current.fontScale <= 1.25f
                    @Composable fun Field(value: Pair<String, String>, modifier: Modifier = Modifier) {
                        Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(value.first, style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(value.second, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        listOf(fields.take(1), fields.subList(1, 3), fields.subList(3, 6),
                            fields.subList(6, 8)).forEachIndexed { index, group ->
                            if (compact && group.size > 1) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    group.forEach { Field(it, Modifier.weight(1f)) }
                                }
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    group.forEach { Field(it, Modifier.fillMaxWidth()) }
                                }
                            }
                            if (index < 3) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
            }
        }
    }
}
