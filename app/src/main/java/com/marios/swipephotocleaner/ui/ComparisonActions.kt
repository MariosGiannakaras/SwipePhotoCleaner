package com.marios.swipephotocleaner.ui

import com.marios.swipephotocleaner.data.operationLocked
import com.marios.swipephotocleaner.data.hasQueueIdentity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.marios.swipephotocleaner.core.FolderRules
import com.marios.swipephotocleaner.data.DecisionEvent
import com.marios.swipephotocleaner.data.GalleryPhoto
import com.marios.swipephotocleaner.data.KeepReview
import com.marios.swipephotocleaner.data.PendingDecision
import com.marios.swipephotocleaner.data.matches
import com.marios.swipephotocleaner.data.matchesSource

/** Shared read/confirm/queue bridge for A/B and similarity groups.
 * No provider operation or consent is requested by this UI. */
internal data class ComparisonActions(
    val pending: Map<String, PendingDecision>,
    val reviews: Map<String, DecisionEvent>,
    val kept: Map<String, KeepReview>,
    val exclusions: Map<String, Boolean>,
    val paths: List<String>,
    val allPhotos: List<GalleryPhoto>,
    val aliases: Map<String, String>,
    val isCurrent: (GalleryPhoto) -> Boolean,
    val apply: (List<GalleryPhoto>, String, String?, Map<String, PendingDecision>, Map<String, DecisionEvent>, (Boolean) -> Unit) -> Unit,
    val openReview: (String?, Boolean) -> Unit
) {
    fun status(photo: GalleryPhoto): String {
        if (!isCurrent(photo)) return "Unavailable"
        if (FolderRules.isExcluded(photo.path, exclusions)) return "Excluded source"
        val uri = photo.uri.toString()
        pending[uri]?.let {
            return if (uri in kept) "Unavailable · conflicting local decisions"
            else if (it.operationLocked || !it.matchesSource(photo)) "Unavailable pending · ${it.operationState}"
            else if (it.target == "trash") "Pending trash · ${it.operationState}"
            else "Pending ${it.destinationPath} · ${it.operationState}"
        }
        val review = reviews[uri]?.takeIf { it.matches(photo) }
        if (uri in kept && (review?.action != "keep" || kept[uri]?.reviewedAt != review?.createdAt))
            return "Unavailable · old Keep; re-review in Sort"
        review?.let {
            if (it.action == "keep" && kept[uri]?.reviewedAt != it.createdAt)
                return "Unavailable · Keep changed; refresh"
            return if (it.action == "keep") "Kept" else "Deferred"
        }
        return "Not classified"
    }
    fun eligible(photo: GalleryPhoto) = status(photo).let {
        !it.startsWith("Unavailable") && it != "Excluded source"
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun ComparisonActionDialog(
    photos: List<GalleryPhoto>, actions: ComparisonActions,
    initialSelection: Set<String>, onClose: () -> Unit
) {
    var selected by remember(photos) { mutableStateOf(initialSelection) }
    var action by remember { mutableStateOf("keep") }
    var folder by remember { mutableStateOf<String?>(null) }
    var pickingFolder by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var success by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val originalPending = remember(photos) { actions.pending }
    val originalReviews = remember(photos) { actions.reviews }
    fun unchanged(photo: GalleryPhoto): Boolean {
        val uri = photo.uri.toString()
        return actions.eligible(photo) && actions.pending[uri] == originalPending[uri] &&
            actions.reviews[uri] == originalReviews[uri]
    }
    val eligible = photos.filter(::unchanged)
    val chosen = photos.filter { it.uri.toString() in selected }
    val valid = chosen.isNotEmpty() && chosen.all(::unchanged) &&
        (action !in listOf("folder", "trash") || chosen.all { it.hasQueueIdentity() }) &&
        (action != "folder" || folder != null && chosen.none { FolderRules.sameDirectory(it.path, folder!!) })
    if (pickingFolder) {
        FolderPicker(actions.paths, actions.allPhotos,
            onChoose = { folder = it; pickingFolder = false },
            onClose = { pickingFolder = false }, aliases = actions.aliases)
        return
    }
    AlertDialog(onDismissRequest = { if (!busy) onClose() },
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        title = { Text(if (success) "Local decision saved" else "Choose photo decisions") },
        text = {
            if (success) Text("${chosen.size} photos updated locally. No files have been changed.")
            else Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${chosen.size} selected", Modifier.weight(1f))
                    TextButton(enabled = !busy && eligible.isNotEmpty(), onClick = {
                        selected = if (eligible.all { it.uri.toString() in selected }) emptySet()
                            else eligible.map { it.uri.toString() }.toSet()
                    }) { Text("Select eligible") }
                }
                LazyColumn(Modifier.heightIn(max = 200.dp)) {
                    items(photos.size, key = { photos[it].uri.toString() }) { index ->
                        val photo = photos[index]
                        val uri = photo.uri.toString()
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = uri in selected, enabled = !busy && unchanged(photo),
                                onCheckedChange = { value -> selected = if (value) selected + uri else selected - uri })
                            GalleryImage(photo.uri, Modifier.size(44.dp), 128, ContentScale.Crop, photo)
                            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                                Text(photo.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(actions.status(photo), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
                val choices = listOf("keep" to "Keep", "trash" to "Queue trash",
                    "folder" to "Queue folder", "defer" to "Defer")
                Column {
                    choices.forEach { (key, label) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = action == key, enabled = !busy,
                                onClick = { action = key; failed = false })
                            Text(label)
                        }
                    }
                }
                if (action == "folder") TextButton(enabled = !busy, onClick = { pickingFolder = true }) {
                    Text(folder?.let { folderDisplayName(it, actions.aliases) } ?: "Choose destination")
                }
                if (failed || chosen.any { !unchanged(it) }) Text(
                    "Selection or access changed. No decision was saved; refresh your selection.",
                    color = MaterialTheme.colorScheme.error)
                if (chosen.any { originalPending.containsKey(it.uri.toString()) || originalReviews[it.uri.toString()]?.matches(it) == true })
                    Text("Confirming replaces the selected existing local decisions. It does not change files.")
                Text("No media changes until you review a queue and approve the system operation.",
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            if (success) TextButton(onClick = onClose) { Text("Done") }
            else TextButton(enabled = valid && !busy, modifier = Modifier.testTag("confirmComparisonDecision"),
                onClick = {
                    busy = true; failed = false
                    val uris = chosen.map { it.uri.toString() }.toSet()
                    actions.apply(chosen, action, folder,
                        originalPending.filterKeys { it in uris },
                        originalReviews.filter { (uri, event) -> chosen.any { it.uri.toString() == uri && event.matches(it) } }) { saved ->
                        busy = false; success = saved; failed = !saved
                    }
                }) { Text(if (busy) "Saving…" else "Confirm ${chosen.size}") }
        },
        dismissButton = {
            if (success && action in listOf("folder", "trash")) TextButton(onClick = {
                onClose(); actions.openReview(if (action == "folder") folder else null, action == "trash")
            }) { Text("Review pending") }
            else if (!success) TextButton(onClick = onClose, enabled = !busy) { Text("Cancel") }
        })
}
