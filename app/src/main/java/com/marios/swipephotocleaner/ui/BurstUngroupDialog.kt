package com.marios.swipephotocleaner.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import com.marios.swipephotocleaner.core.RepairBurstBatch
import com.marios.swipephotocleaner.core.RepairExecutionResult
import com.marios.swipephotocleaner.data.GalleryPhoto
import com.marios.swipephotocleaner.data.RepairBurstBatchResult
import com.marios.swipephotocleaner.data.RepairBurstBatchReview
import com.marios.swipephotocleaner.data.SimilarityGroup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Activity-bound bridge for a verified comparison and selected-only native rename. */
internal data class BurstUngroupActions(
    val canReview: (SimilarityGroup) -> Boolean,
    val canSelect: (GalleryPhoto) -> Boolean,
    val preview: suspend (List<GalleryPhoto>) -> RepairBurstBatchReview?,
    val apply: (RepairBurstBatchReview) -> Unit,
    val physicalRepairBlocked: Boolean = false,
    val reviewGroup: (SimilarityGroup) -> SimilarityGroup? = { it }
)

internal data class BurstUngroupUiItem(val name: String, val proposedName: String,
    val result: RepairExecutionResult?)

internal data class BurstUngroupUiOutcome(val items: List<BurstUngroupUiItem>, val summary: String) {
    companion object {
        fun from(review: RepairBurstBatchReview, result: RepairBurstBatchResult): BurstUngroupUiOutcome {
            val exact = result.receipts.map { it.photoUri } == review.photos.map { it.uri.toString() }
            val items = review.batch.steps.mapIndexed { index, step ->
                BurstUngroupUiItem(step.plan.before.name, requireNotNull(step.plan.targetName),
                    if (exact) result.receipts[index].result else RepairExecutionResult.UNRESOLVED)
            }
            return BurstUngroupUiOutcome(items, if (exact) result.completionMessage()
                else "Burst repair result could not be matched to the reviewed selection.")
        }
    }
}

/** No saved selection or native grant here. Select exact frames, then
 * independently resolve collision-safe names before explicit confirmation. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun BurstUngroupDialog(group: SimilarityGroup, actions: BurstUngroupActions, onClose: () -> Unit) {
    val latest by rememberUpdatedState(actions)
    val jobs = rememberCoroutineScope()
    var selected by remember(group) { mutableStateOf(emptySet<GalleryPhoto>()) }
    var review by remember(group) { mutableStateOf<RepairBurstBatchReview?>(null) }
    var checking by remember(group) { mutableStateOf(false) }
    var failed by remember(group) { mutableStateOf(false) }
    val chosen = group.photos.filter { it in selected }
    val eligible = group.photos.filter(actions.canSelect)
    val current = actions.canReview(group) && chosen.size == selected.size &&
        chosen.all(actions.canSelect)
    val prepared = review?.takeIf { current && it.photos == chosen && it.valid() }
    AlertDialog(
        onDismissRequest = onClose,
        modifier = Modifier.semantics { testTagsAsResourceId = true }.testTag("burstUngroupDialog"),
        title = { Text(if (prepared == null) "Select frames to ungroup" else "Review filename changes") },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp).testTag("burstUngroupList"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    Text("Only selected frames will be renamed in their current folder. Original bytes and dates must stay unchanged. No photos will be deleted.",
                        style = MaterialTheme.typography.bodySmall)
                    Text("${chosen.size} selected · ${group.photos.size - chosen.size} left unchanged",
                        style = MaterialTheme.typography.bodyMedium)
                    if (!current) Text("Group or access changed. Close and review again.")
                    if (checking) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (failed) Text("Selected frames could not all be verified. No changes were requested.")
                    if (prepared == null && eligible.size in 1..RepairBurstBatch.MAX_SELECTED)
                        TextButton(onClick = { selected = eligible.toSet(); failed = false },
                            enabled = !checking && current) { Text("Select all eligible") }
                    if (chosen.size > RepairBurstBatch.MAX_SELECTED)
                        Text("Select at most ${RepairBurstBatch.MAX_SELECTED} frames.")
                }
                items(group.photos, key = { it.uri.toString() }) { photo ->
                    val target = prepared?.batch?.steps?.singleOrNull { it.plan.before.uri == photo.uri.toString() }
                        ?.plan?.targetName
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GalleryImage(photo.uri, Modifier.size(48.dp), 128, ContentScale.Crop, photo)
                        Column(Modifier.weight(1f)) {
                            Text(photo.name, style = MaterialTheme.typography.bodySmall)
                            if (target != null) Text("New name: $target", style = MaterialTheme.typography.bodySmall)
                            else if (!actions.canSelect(photo)) Text("Protected or unavailable · unchanged",
                                style = MaterialTheme.typography.labelSmall)
                            else if (prepared != null) Text("Unchanged", style = MaterialTheme.typography.labelSmall)
                        }
                        if (prepared == null) Checkbox(checked = photo in selected,
                            enabled = !checking && actions.canReview(group) && actions.canSelect(photo),
                            onCheckedChange = { checked ->
                                selected = if (checked) selected + photo else selected - photo
                                review = null; failed = false
                            }, modifier = Modifier.testTag("burstUngroupSelect:${photo.uri}")
                                .semantics { contentDescription = "Ungroup ${photo.name}" })
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
        confirmButton = {
            if (prepared != null) TextButton(onClick = {
                if (latest.canReview(group) && prepared.photos == group.photos.filter { it in selected } &&
                    prepared.photos.all(latest.canSelect)) latest.apply(prepared)
            }, enabled = current, modifier = Modifier.testTag("burstUngroupConfirm")) {
                Text("Ungroup (${prepared.photos.size})")
            } else TextButton(enabled = !checking && current && chosen.size in 1..RepairBurstBatch.MAX_SELECTED,
                onClick = {
                    val frozen = chosen.toList()
                    checking = true; failed = false
                    jobs.launch {
                        try {
                            val observed = latest.preview(frozen)
                            if (observed != null && observed.photos == frozen && observed.valid() &&
                                latest.canReview(group) && frozen == group.photos.filter { it in selected } &&
                                frozen.all(latest.canSelect)) review = observed
                            else failed = true
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { failed = true }
                        finally { checking = false }
                    }
                }, modifier = Modifier.testTag("burstUngroupReview")) { Text("Review names") }
        }
    )
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun BurstUngroupResultDialog(outcome: BurstUngroupUiOutcome, onClose: () -> Unit) {
    AlertDialog(onDismissRequest = onClose,
        modifier = Modifier.semantics { testTagsAsResourceId = true }.testTag("burstUngroupResult"),
        title = { Text("Burst rename result") },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    Text(outcome.summary)
                    Text("Verified means the selected filename change and original-file checks passed in Android MediaStore.",
                        style = MaterialTheme.typography.bodySmall)
                }
                items(outcome.items) { item ->
                    Column {
                        Text(item.name, style = MaterialTheme.typography.bodyMedium)
                        Text(when (item.result) {
                            RepairExecutionResult.VERIFIED -> "Verified name: ${item.proposedName}"
                            RepairExecutionResult.UNRESOLVED -> "Outcome unresolved · review current gallery"
                            RepairExecutionResult.REFUSED -> "Rename refused · review again"
                            RepairExecutionResult.UNCHANGED -> "Unchanged · no rename performed"
                            null -> "Not attempted"
                        }, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = onClose,
            modifier = Modifier.testTag("burstUngroupDone")) { Text("Done") } })
}
