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
    // Reserve the status-bar region above the light sheet, even when
    // expanded; the modal's independent system bars cover a dark photo.
    ModalBottomSheet(onDismissRequest = onClose,
        modifier = Modifier.statusBarsPadding(),
        properties = ModalBottomSheetProperties(
            isAppearanceLightStatusBars = false,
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
                fields.forEach { (label, value) ->
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(label, style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(value, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}
