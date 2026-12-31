package com.marios.swipephotocleaner.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import com.marios.swipephotocleaner.data.GalleryPhoto
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import com.marios.swipephotocleaner.data.DuplicateFolderPair
import com.marios.swipephotocleaner.data.hasQueueIdentity
import com.marios.swipephotocleaner.data.preservesOtherCopies

/** Four explicit choices; every affected exact copy is named by its source
 * pair. The mixed decisions are saved together, with no direct file mutation. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun DuplicateFolderDecisionDialog(pair: DuplicateFolderPair, actions: ComparisonActions, onClose: () -> Unit) {
    var choice by remember(pair) { mutableStateOf<Pair<Boolean, Boolean>?>(null) }
    var acknowledgeNeither by remember(pair) { mutableStateOf(false) }
    var opened by remember(pair) { mutableStateOf<GalleryPhoto?>(null) }
    var busy by remember(pair) { mutableStateOf(false) }
    var saved by remember(pair) { mutableStateOf(false) }
    var failed by remember(pair) { mutableStateOf(false) }
    val uris = remember(pair) { pair.photos.map { it.uri.toString() }.toSet() }
    val originalPending = remember(pair) { actions.pending.filterKeys { it in uris } }
    val originalReviews = remember(pair) { actions.reviews.filterKeys { it in uris } }
    val eligible = remember(pair, actions) {
        pair.photos.all { actions.eligible(it) } &&
            actions.pending.filterKeys { it in uris } == originalPending &&
            actions.reviews.filterKeys { it in uris } == originalReviews
    }
    val decisions = remember(pair, choice) { choice?.let { pair.decisions(it.first, it.second) }.orEmpty() }
    val trashCount = decisions.values.count { it == "trash" }
    val neither = choice == (false to false)
    val preservesCopies = choice == null || pair.preservesOtherCopies(decisions) {
        actions.eligible(it) && it.uri.toString() !in actions.pending
    }
    val canApply = eligible && preservesCopies && choice != null && (!neither || acknowledgeNeither) &&
        decisions.all { (photo, action) -> action != "trash" || photo.hasQueueIdentity() }
    val options = listOf(
        (true to false) to "Keep first folder",
        (false to true) to "Keep second folder",
        (true to true) to "Keep both folders",
        (false to false) to "Keep neither folder"
    )
    opened?.let { photo ->
        if (photo in pair.previewPhotos && actions.isCurrent(photo)) {
            GalleryPhotoPreview(pair.previewPhotos, photo, actions.isCurrent, onClose = { opened = null })
            return
        }
        LaunchedEffect(photo) { opened = null }
    }
    AlertDialog(
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        onDismissRequest = { if (!busy) onClose() },
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(if (saved) "Duplicate decisions saved" else "Choose folders to keep")
                if (!saved && choice != null) {
                    Text("${decisions.size - trashCount} Keep · $trashCount Queue trash",
                        modifier = Modifier.testTag("duplicatePairImpact"), style = MaterialTheme.typography.bodyMedium)
                    if (originalPending.isNotEmpty() || originalReviews.isNotEmpty())
                        Text("Replaces existing local decisions.",
                            modifier = Modifier.testTag("duplicatePairReplacement"), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        text = {
            if (saved) Text("${decisions.size - trashCount} kept · $trashCount queued for trash. No files have been changed.")
            else Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                DuplicatePairAlbums(pair)
                LazyRow(Modifier.fillMaxWidth().testTag("pairDecisionPreviews"),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(pair.previewPhotos, key = { it.uri.toString() }) { photo ->
                        Box(Modifier.size(84.dp).clip(RoundedCornerShape(8.dp))
                            .semantics { contentDescription = "Preview ${photo.name}" }
                            .clickable(enabled = !busy) { if (actions.isCurrent(photo)) opened = photo }) {
                            GalleryImage(photo.uri, Modifier.fillMaxSize(), 256, ContentScale.Crop, photo)
                        }
                    }
                }
                Text("${pair.exactSets.size} exact files. Only matching copies in these two folders are affected.",
                    style = MaterialTheme.typography.bodySmall)
                Column(Modifier.selectableGroup()) {
                    options.forEachIndexed { index, (value, label) ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("duplicateKeep:$index").semantics { testTagsAsResourceId = true }.selectable(selected = value == choice, enabled = !busy,
                            role = Role.RadioButton, onClick = { choice = value; failed = false; acknowledgeNeither = false }),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            RadioButton(selected = value == choice, enabled = !busy, onClick = null)
                            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                if (neither) Row(verticalAlignment = Alignment.CenterVertically) {
                    val warning = "No copy will be kept in either folder. I understand the last copy may be lost."
                    Checkbox(acknowledgeNeither, onCheckedChange = { acknowledgeNeither = it }, enabled = !busy,
                        modifier = Modifier.testTag("acknowledgeDuplicateNeither").semantics {
                            contentDescription = warning
                        })
                    Text(warning,
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (choice != null && trashCount > 0)
                    Text("Trash requires a separate Review and Android confirmation.",
                        style = MaterialTheme.typography.bodySmall)
                if (!preservesCopies) Text("This would leave no available copy in a larger duplicate group. Keep a copy or use By file.",
                    color = MaterialTheme.colorScheme.error)
                if (!eligible || failed) Text("Some copies or their decisions changed or are unavailable. Nothing was saved.",
                    color = MaterialTheme.colorScheme.error)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            if (saved) TextButton(onClick = { onClose(); if (trashCount > 0) actions.openReview(null, true) }) {
                Text(if (trashCount > 0) "Review trash" else "Done")
            } else TextButton(enabled = canApply && !busy, modifier = Modifier.testTag("applyDuplicateFolders").semantics { testTagsAsResourceId = true }, onClick = {
                val selected = choice ?: return@TextButton
                val apply = actions.applyDuplicateFolders ?: return@TextButton
                busy = true
                apply(pair, selected.first, selected.second, originalPending, originalReviews) { success ->
                    busy = false; saved = success; failed = !success
                }
            }) { Text("Save decisions") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text(if (saved) "Close" else "Cancel") } }
    )
}
