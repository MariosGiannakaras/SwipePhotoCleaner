package com.marios.swipephotocleaner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.marios.swipephotocleaner.core.FolderRules
import com.marios.swipephotocleaner.data.GalleryPhoto

internal data class FolderTreeSummary(val count: Int, val cover: GalleryPhoto?)

/** Only accessible gallery rows, newest-first; prefer a direct photo over a descendant.
 * Count the subtree (including direct photos) without scanning the gallery for each row. */
internal fun folderTreeSummaries(photos: List<GalleryPhoto>): Map<String, FolderTreeSummary> {
    val counts = mutableMapOf<String, Int>()
    val direct = mutableMapOf<String, GalleryPhoto>()
    val descendant = mutableMapOf<String, GalleryPhoto>()
    photos.forEach { photo ->
        direct.putIfAbsent(FolderRules.directoryKey(photo.path), photo)
        FolderRules.ancestors(photo.path).forEach { path ->
            val key = FolderRules.directoryKey(path)
            counts[key] = (counts[key] ?: 0) + 1
            descendant.putIfAbsent(key, photo)
        }
    }
    return counts.mapValues { (key, count) -> FolderTreeSummary(count, direct[key] ?: descendant[key]) }
}

@Composable
internal fun FolderTreeIndent(depth: Int) {
    if (depth > 0) {
        Spacer(Modifier.width((12 * (depth - 1).coerceAtMost(5)).dp))
        Box(Modifier.width(10.dp).height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
        Spacer(Modifier.width(4.dp))
    }
}

@Composable
internal fun FolderTreeThumbnail(cover: GalleryPhoto?, size: Dp) {
    Box(Modifier.size(size).clip(RoundedCornerShape(8.dp))
        .background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        if (cover != null) GalleryImage(cover.uri, Modifier.fillMaxSize(), 192, ContentScale.Crop, cover)
        else Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(20.dp))
    }
}
