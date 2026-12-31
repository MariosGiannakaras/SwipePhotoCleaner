package com.marios.swipephotocleaner.ui

import com.marios.swipephotocleaner.data.operationLocked
import com.marios.swipephotocleaner.data.hasQueueIdentity
import com.marios.swipephotocleaner.data.hasDecisionIdentity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.marios.swipephotocleaner.core.FolderRules
import com.marios.swipephotocleaner.data.DecisionEvent
import com.marios.swipephotocleaner.data.DuplicateFolderPair
import com.marios.swipephotocleaner.data.DuplicateKeepPlan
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
    val openReview: (String?, Boolean) -> Unit,
    val applyDuplicateFolders: ((DuplicateFolderPair, Boolean, Boolean, Map<String, PendingDecision>,
        Map<String, DecisionEvent>, (Boolean) -> Unit) -> Unit)? = null,
    val applyExactDuplicates: ((DuplicateKeepPlan, Map<String, PendingDecision>,
        Map<String, DecisionEvent>, (Boolean) -> Unit) -> Unit)? = null
) {
    fun status(photo: GalleryPhoto): String {
        if (!isCurrent(photo) || !photo.hasDecisionIdentity()) return "Unavailable"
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

@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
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
    val photosByUri = remember(photos) { photos.associateBy { it.uri.toString() } }
    val originalPending = remember(photos) { actions.pending.filterKeys { it in photosByUri } }
    val originalReviews = remember(photos) { actions.reviews.filterKeys { it in photosByUri } }
    // Reuse exact eligibility for selection changes, LazyColumn rows, and
    // validation. The ViewModel still revalidates every provider identity.
    val statuses = remember(photos, actions) { photosByUri.mapValues { (_, photo) -> actions.status(photo) } }
    val eligibleUris = remember(statuses, actions, originalPending, originalReviews) {
        statuses.keys.filterTo(HashSet()) { uri ->
            val status = statuses.getValue(uri)
            !status.startsWith("Unavailable") && status != "Excluded source" &&
                actions.pending[uri] == originalPending[uri] && actions.reviews[uri] == originalReviews[uri]
        }
    }
    val chosen = remember(photos, selected) { photos.filter { it.uri.toString() in selected } }
    val allChosenEligible = remember(chosen, eligibleUris) { chosen.all { it.uri.toString() in eligibleUris } }
    val replacesExisting = chosen.any {
        originalPending.containsKey(it.uri.toString()) || originalReviews[it.uri.toString()]?.matches(it) == true
    }
    val valid = chosen.isNotEmpty() && allChosenEligible &&
        (action !in listOf("folder", "trash") || chosen.all { it.hasQueueIdentity() }) &&
        (action != "folder" || folder != null && chosen.none { FolderRules.sameDirectory(it.path, folder!!) })
    if (pickingFolder) {
        FolderPicker(actions.paths, actions.allPhotos,
            onChoose = { folder = it; pickingFolder = false },
            onClose = { pickingFolder = false }, aliases = actions.aliases)
        return
    }
    if (success) {
        AlertDialog(onDismissRequest = onClose,
            title = { Text("Local decision saved") },
            text = { Text("${chosen.size} photos updated locally. No files have been changed.") },
            confirmButton = { TextButton(onClick = onClose) { Text("Done") } },
            dismissButton = {
                if (action in listOf("folder", "trash")) TextButton(onClick = {
                    onClose(); actions.openReview(if (action == "folder") folder else null, action == "trash")
                }) { Text("Review pending") }
            })
        return
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true,
        confirmValueChange = { !busy || it != SheetValue.Hidden })
    ModalBottomSheet(onDismissRequest = { if (!busy) onClose() },
        modifier = Modifier.statusBarsPadding(),
        scrimColor = OrganizerPhotoSheetScrim,
        properties = ModalBottomSheetProperties(
            shouldDismissOnBackPress = !busy,
            isAppearanceLightStatusBars = !LocalOrganizerDark.current,
            isAppearanceLightNavigationBars = !LocalOrganizerDark.current),
        sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics { testTagsAsResourceId = true },
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Choose photo decisions", style = MaterialTheme.typography.titleLarge)
            Text(if (replacesExisting) "Replaces existing local decisions. Files are not changed."
                else "Updates local decisions only. Files are not changed.",
                modifier = if (replacesExisting) Modifier.testTag("comparisonReplacement") else Modifier,
                style = MaterialTheme.typography.bodySmall)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                itemVerticalAlignment = Alignment.CenterVertically) {
                Text("${chosen.size} selected", style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.testTag("comparisonSelectedCount"))
                TextButton(enabled = !busy && eligibleUris.isNotEmpty(),
                    modifier = Modifier.testTag("comparisonSelectEligible"), onClick = {
                    selected = if (selected.containsAll(eligibleUris)) emptySet() else eligibleUris
                }) { Text(if (eligibleUris.isNotEmpty() && selected.containsAll(eligibleUris))
                    "Deselect all" else "Select eligible") }
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).testTag("comparisonDecisionList"),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(photos.size, key = { photos[it].uri.toString() }) { index ->
                    val photo = photos[index]
                    val uri = photo.uri.toString()
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = uri in selected, enabled = !busy && uri in eligibleUris,
                            onCheckedChange = { value -> selected = if (value) selected + uri else selected - uri },
                            modifier = Modifier.testTag("comparisonDecision:$uri").semantics {
                                contentDescription = "Select ${photo.name} · ${photo.path} · ${photo.volume}"
                            })
                        GalleryImage(photo.uri, Modifier.size(44.dp), 128, ContentScale.Crop, photo)
                        Column(Modifier.weight(1f).padding(start = 8.dp)) {
                            Text(photo.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(statuses.getValue(uri), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                item(key = "action") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        HorizontalDivider()
                        Text("Decision for selected", style = MaterialTheme.typography.labelMedium)
                        val choices = listOf("keep" to "Keep", "trash" to "Queue trash",
                            "folder" to "Queue folder", "defer" to "Defer")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            choices.forEach { (key, label) ->
                                FilterChip(selected = action == key, enabled = !busy,
                                    onClick = { action = key; failed = false },
                                    label = { Text(label) })
                            }
                        }
                        if (action == "folder") TextButton(enabled = !busy, onClick = { pickingFolder = true }) {
                            Text(folder?.let { folderDisplayName(it, actions.aliases) } ?: "Choose destination")
                        }
                        if (failed || !allChosenEligible) Text(
                            "Selection or access changed. No decision was saved; refresh your selection.",
                            color = MaterialTheme.colorScheme.error)
                        Text("No media changes until you review a queue and approve the system operation.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End,
                itemVerticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onClose, enabled = !busy,
                    modifier = Modifier.testTag("comparisonCancelDecision")) { Text("Cancel") }
                Button(enabled = valid && !busy, modifier = Modifier.testTag("confirmComparisonDecision"),
                    onClick = {
                        // Reject a second delivered input even before the
                        // disabled state reaches the native button.
                        if (busy || !valid) return@Button
                        busy = true; failed = false
                        val uris = chosen.map { it.uri.toString() }.toSet()
                        actions.apply(chosen, action, folder,
                            originalPending.filterKeys { it in uris },
                            originalReviews.filter { (uri, event) -> uri in uris && photosByUri[uri]?.let(event::matches) == true }) { saved ->
                            busy = false; success = saved; failed = !saved
                        }
                    }) { Text(if (busy) "Saving…" else "Confirm ${chosen.size}") }
            }
        }
    }
}
