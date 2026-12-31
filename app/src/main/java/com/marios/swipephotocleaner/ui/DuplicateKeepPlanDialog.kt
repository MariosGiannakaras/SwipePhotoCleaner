package com.marios.swipephotocleaner.ui

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.marios.swipephotocleaner.data.*

/** Keep the primary-volume label out of compact rows, retain exact paths. */
private fun duplicateAlbumLabel(album: DuplicateAlbum, count: Int): String =
    album.path.trimEnd('/').substringAfterLast('/') +
        (if (album.volume == "external_primary") "" else " · ${album.volume}") +
        " · $count " + if (count == 1) "copy" else "copies"

@Composable
internal fun DuplicateAlbumDetails(album: DuplicateAlbum, count: Int, prefix: String = "") {
    var expanded by remember(album) { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded },
        modifier = Modifier.heightIn(min = 48.dp).semantics {
            stateDescription = if (expanded) "Expanded" else "Collapsed"
        }, contentPadding = PaddingValues(horizontal = 4.dp)) {
        Text(prefix + duplicateAlbumLabel(album, count),
            modifier = Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodySmall)
        Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
            contentDescription = null, modifier = Modifier.size(18.dp))
    }
    if (expanded) Text("${album.path} · ${album.volume}", style = MaterialTheme.typography.labelSmall)
}

/** One shared disclosure exposes both exact identities without two nested actions. */
@Composable
internal fun DuplicatePairAlbums(pair: DuplicateFolderPair) {
    var expanded by remember(pair) { mutableStateOf(false) }
    val sameName = pair.first.path.trimEnd('/').substringAfterLast('/').equals(
        pair.second.path.trimEnd('/').substringAfterLast('/'), ignoreCase = true)
    fun label(album: DuplicateAlbum, count: Int): String =
        if (sameName || expanded) "${album.path} · ${album.volume} · $count " +
            if (count == 1) "copy" else "copies"
        else duplicateAlbumLabel(album, count)
    TextButton(onClick = { expanded = !expanded },
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .testTag("duplicatePairAlbums").semantics {
                stateDescription = if (expanded) "Expanded" else "Collapsed"
            }, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("First: " + label(pair.first, pair.firstCount),
                style = MaterialTheme.typography.bodySmall)
            Text("Second: " + label(pair.second, pair.secondCount),
                style = MaterialTheme.typography.bodySmall)
        }
        Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
            contentDescription = if (expanded) "Hide full folder paths" else "Show full folder paths",
            modifier = Modifier.size(18.dp))
    }
}

@Composable
internal fun DuplicateLocalSummary(copies: List<GalleryPhoto>, actions: ComparisonActions) {
    // Use the authoritative target, not a path-derived status prefix: a
    // folder whose name begins with "trash" is still a pending move.
    val counts = copies.groupingBy { photo ->
        val status = actions.status(photo)
        val pending = actions.pending[photo.uri.toString()]
        when {
            status.startsWith("Unavailable") || status == "Excluded source" -> "Unavailable"
            pending?.target == "trash" -> "Pending trash"
            pending != null -> "Pending move"
            status == "Kept" -> "Kept"
            status == "Deferred" -> "Deferred"
            status == "Not classified" -> "Unclassified"
            else -> "Other"
        }
    }.eachCount()
    val summary = listOf("Kept", "Pending trash", "Pending move", "Deferred",
        "Unclassified", "Unavailable", "Other").mapNotNull { label ->
        counts[label]?.let { "$it $label" }
    }.joinToString(" · ")
    if (summary.isNotEmpty()) Text(summary, style = MaterialTheme.typography.labelSmall)
}

/** Compact overview: one actual thumbnail per exact content set. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DuplicateFileResult(set: ExactDuplicateSet, onPreview: (GalleryPhoto) -> Unit,
    canManage: Boolean, onManage: () -> Unit,
    decisions: Map<GalleryPhoto, String>? = null, actions: ComparisonActions? = null) {
    val context = LocalContext.current
    var expanded by remember(set) { mutableStateOf(false) }
    val albums = remember(set) { set.albums.entries.sortedBy { it.key } }
    Column(Modifier.fillMaxWidth().testTag("duplicateFile:${set.cover.uri}")) {
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(84.dp).clip(RoundedCornerShape(8.dp))
                    .testTag("duplicateFilePreview:${set.cover.uri}")
                    .semantics { contentDescription = "Preview ${set.cover.name}" }
                    .clickable { onPreview(set.cover) }) {
                    GalleryImage(set.cover.uri, Modifier.fillMaxSize(), 256, ContentScale.Crop, set.cover)
                }
                Column(Modifier.weight(1f)) {
                    Text(set.cover.name, style = MaterialTheme.typography.titleSmall, maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(Formatter.formatShortFileSize(context, set.cover.size) +
                            " · ${set.copies.size} exact copies", style = MaterialTheme.typography.bodySmall)
                        Text("${set.albums.size} folders", style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.align(Alignment.CenterVertically))
                    }
                }
                if (canManage) TextButton(onClick = onManage,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("manageDuplicateFile:${set.cover.uri}"),
                    contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Choose") }
            }
            // The real #240 result still spent a 48 dp button on each
            // collapsed folder plus a second disclosure for all copies.
            // Keep compact, non-actionable folder summaries and one explicit
            // 48 dp disclosure. Full exact paths/volume and per-copy state
            // appear together, without nested clicks.
            if (!expanded && actions != null) DuplicateLocalSummary(set.copies, actions)
            @Composable fun proposedEffects(copies: List<GalleryPhoto>) {
                if (decisions != null) {
                    val kept = copies.count { decisions[it] == "keep" }
                    if (kept > 0) Text("$kept Keep", color = MaterialTheme.colorScheme.tertiary,
                        style = MaterialTheme.typography.labelSmall)
                    if (copies.size > kept) Text("${copies.size - kept} Queue trash", color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.labelSmall)
                }
            }
            if (!expanded) {
                if (decisions == null) FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    albums.take(3).forEach { (album, copies) ->
                        Text(duplicateAlbumLabel(album, copies.size), style = MaterialTheme.typography.bodySmall)
                    }
                } else albums.take(3).forEach { (album, copies) ->
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(duplicateAlbumLabel(album, copies.size), style = MaterialTheme.typography.bodySmall)
                        proposedEffects(copies)
                    }
                }
                if (albums.size > 3) Text("+${albums.size - 3} more folders", style = MaterialTheme.typography.labelSmall)
            }
            TextButton(
                onClick = { expanded = !expanded }, modifier = Modifier.heightIn(min = 48.dp)
                    .testTag("duplicateFileDetails:${set.cover.uri}").semantics {
                        stateDescription = if (expanded) "Expanded" else "Collapsed"
                    }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                Text(if (expanded) "Show less" else "Show all copies")
                Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = null, modifier = Modifier.size(18.dp))
            }
            if (expanded) albums.forEach { (album, copies) ->
                key(album) {
                    Text("${album.path} · ${album.volume}",
                        Modifier.testTag("duplicateFileAlbum:${set.cover.uri}:${album.volume}:${album.path}"),
                        style = MaterialTheme.typography.bodySmall)
                    if (actions != null) DuplicateLocalSummary(copies, actions)
                    if (decisions != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        proposedEffects(copies)
                    }
                    copies.forEach { photo ->
                        val state = if (decisions != null) {
                            if (decisions[photo] == "keep") "Keep" else "Queue trash"
                        } else actions?.status(photo)
                        Text(photo.name + (state?.let { " · $it" } ?: ""),
                            Modifier.testTag("duplicateFileCopy:${set.cover.uri}:${photo.uri}"),
                            style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

/** Explicit proposal editor. No media or Room write until the checked plan is
 * confirmed through the common transaction. At least one copy per set stays. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun DuplicateKeepPlanDialog(sets: List<ExactDuplicateSet>, priorityMode: Boolean,
    actions: ComparisonActions, onClose: () -> Unit) {
    val context = LocalContext.current
    val copies = remember(sets) { sets.flatMap { it.copies } }
    val allUris = remember(copies) { copies.map { it.uri.toString() }.toSet() }
    val priorityAlbumCounts = remember(sets, priorityMode) {
        if (priorityMode) duplicatePriorityAlbumCounts(sets) else emptyMap()
    }
    val albums = remember(priorityAlbumCounts) { priorityAlbumCounts.keys.sorted() }
    var keepUris by remember(sets) { mutableStateOf(allUris) }
    var priority by remember(sets) { mutableStateOf(emptyList<DuplicateAlbum>()) }
    var busy by remember(sets) { mutableStateOf(false) }
    var failed by remember(sets) { mutableStateOf(false) }
    var savedPlan by remember(sets) { mutableStateOf<DuplicateKeepPlan?>(null) }
    var opened by remember(sets) { mutableStateOf<GalleryPhoto?>(null) }
    var showAffected by remember(sets) { mutableStateOf(false) }
    val originalPending = remember(sets) { actions.pending.filterKeys { it in allUris } }
    val originalReviews = remember(sets) { actions.reviews.filterKeys { it in allUris } }
    val plan = remember(sets, priorityMode, priority, keepUris) {
        if (priorityMode) duplicatePriorityPlan(sets, priority)
        else if (sets.all { set -> set.copies.any { it.uri.toString() in keepUris } })
            DuplicateKeepPlan(sets, keepUris)
        else null
    }
    val eligible = remember(plan, actions, originalPending, originalReviews) {
        plan != null && plan.decisions.all { (photo, action) ->
            val uri = photo.uri.toString()
            actions.eligible(photo) && actions.pending[uri] == originalPending[uri] &&
                actions.reviews[uri] == originalReviews[uri] &&
                (action != "trash" || photo.hasQueueIdentity())
        }
    }
    val replacesExisting = plan?.decisions?.keys?.any {
        it.uri.toString() in originalPending || it.uri.toString() in originalReviews
    } == true
    val covers = remember(plan, priorityMode, sets) {
        (if (priorityMode) plan?.sets.orEmpty() else sets).map { it.cover }
    }
    opened?.let { photo ->
        if (photo in covers && actions.isCurrent(photo)) {
            GalleryPhotoPreview(covers, photo, actions.isCurrent, onClose = { opened = null })
            return
        }
        LaunchedEffect(photo) { opened = null }
    }
    fun shift(album: DuplicateAlbum, delta: Int) {
        val index = priority.indexOf(album)
        val next = index + delta
        if (index >= 0 && next in priority.indices) {
            priority = priority.toMutableList().apply { add(next, removeAt(index)) }.toList()
            failed = false
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        modifier = Modifier.semantics { testTagsAsResourceId = true }.testTag("exactDuplicatePlan"),
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(if (savedPlan != null) "Duplicate decisions saved"
                    else if (priorityMode) "Folder priority" else "Choose copies to keep")
                if (savedPlan == null && plan != null) {
                    Text("${plan.sets.size} ${if (plan.sets.size == 1) "file" else "files"} · ${plan.decisions.size - plan.trashCount} Keep · ${plan.trashCount} Queue trash",
                        modifier = Modifier.testTag("exactPlanImpact"), style = MaterialTheme.typography.bodyMedium)
                    if (replacesExisting) Text("Replaces existing local decisions.",
                        modifier = Modifier.testTag("exactPlanReplacement"), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        text = {
            val saved = savedPlan
            if (saved != null) Text("${saved.decisions.size - saved.trashCount} kept · ${saved.trashCount} queued for trash. No files changed.")
            else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp).testTag("exactPlanList"),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (priorityMode) item(key = "priorityHelp") {
                    Text("Rank folders to keep. Each matching file keeps its copies in the first ranked folder where it exists.",
                        style = MaterialTheme.typography.bodySmall)
                }
                if (!priorityMode && covers.isNotEmpty()) item(key = "previews") {
                    LazyRow(Modifier.fillMaxWidth().testTag("exactPlanPreviews"),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(covers, key = { it.uri.toString() }) { photo ->
                        Box(Modifier.size(84.dp).clip(RoundedCornerShape(8.dp))
                            .semantics { contentDescription = "Preview ${photo.name}" }
                            .clickable(enabled = !busy) { if (actions.isCurrent(photo)) opened = photo }) {
                            GalleryImage(photo.uri, Modifier.fillMaxSize(), 256, ContentScale.Crop, photo)
                        }
                    }
                    }
                }
                    if (priorityMode) {
                        items(priority + albums.filter { it !in priority }, key = { it.volume + ":" + it.path }) { album ->
                            val index = priority.indexOf(album)
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(index >= 0, enabled = !busy, onCheckedChange = { checked ->
                                    priority = if (checked) priority + album else priority - album
                                    failed = false
                                }, modifier = Modifier.testTag("duplicatePriority:${album.volume}:${album.path}").semantics {
                                    contentDescription = "Include ${duplicateAlbumLabel(album, priorityAlbumCounts.getValue(album))} in folder priority · ${album.path} · ${album.volume}"
                                })
                                Column(Modifier.weight(1f)) {
                                    DuplicateAlbumDetails(album, priorityAlbumCounts.getValue(album),
                                        if (index >= 0) "${index + 1}. " else "")
                                }
                                if (index >= 0) {
                                    IconButton(onClick = { shift(album, -1) }, enabled = !busy && index > 0) {
                                        Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Raise folder priority")
                                    }
                                    IconButton(onClick = { shift(album, 1) }, enabled = !busy && index < priority.lastIndex) {
                                        Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Lower folder priority")
                                    }
                                }
                            }
                            HorizontalDivider()
                        }
                        if (plan != null) {
                            item(key = "affectedFiles") {
                                TextButton(onClick = { showAffected = !showAffected },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                        .testTag("duplicateAffectedFiles").semantics {
                                            stateDescription = if (showAffected) "Expanded" else "Collapsed"
                                        }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                                    Text("Affected files", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                    Text("${plan.sets.size}", style = MaterialTheme.typography.labelMedium)
                                    Icon(if (showAffected) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                        contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                            }
                            if (showAffected) items(plan.sets, key = { "affected:${it.cover.uri}" }) { set ->
                                DuplicateFileResult(set, onPreview = { photo ->
                                    if (!busy && actions.isCurrent(photo)) opened = photo
                                }, canManage = false, onManage = {}, decisions = plan.decisions)
                            }
                        }
                    } else {
                        // By-file opens exactly one content set. Group paths but
                        // list names separately so same-folder copies are distinct.
                        sets.single().albums.toSortedMap().forEach { (album, members) ->
                            item(key = "folder:${album.volume}:${album.path}") {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        DuplicateAlbumDetails(album, members.size)
                                    }
                                    TextButton(enabled = !busy, onClick = {
                                        keepUris = members.map { it.uri.toString() }.toSet()
                                        failed = false
                                    }, modifier = Modifier.testTag("keepDuplicateAlbum:${album.volume}:${album.path}")) { Text("Keep folder") }
                                }
                            }
                            items(members, key = { it.uri.toString() }) { photo ->
                                val uri = photo.uri.toString()
                                val kept = uri in keepUris
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(kept, enabled = !busy, onCheckedChange = { checked ->
                                        keepUris = if (checked) keepUris + uri else keepUris - uri
                                        failed = false
                                    }, modifier = Modifier.testTag("keepExactCopy:$uri").semantics {
                                        contentDescription = "Keep ${photo.name} · ${photo.path} · ${photo.volume}"
                                    })
                                    Column(Modifier.weight(1f)) {
                                        Text(photo.name, style = MaterialTheme.typography.bodySmall)
                                        Text(actions.status(photo), style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Text(if (kept) "Keep" else "Queue trash", style = MaterialTheme.typography.labelMedium,
                                        color = if (kept) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error)
                                }
                            }
                            item(key = "divider:${album.volume}:${album.path}") { HorizontalDivider() }
                        }
                    }
                item(key = "planSummary") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (plan == null) Text(if (priorityMode) "Choose a folder with matches in other folders."
                    else "Keep at least one copy.", color = if (priorityMode) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                else {
                    Text("Potential reclaimable: " + Formatter.formatShortFileSize(context, plan.reclaimableBytes),
                        style = MaterialTheme.typography.bodySmall)
                    if (!eligible || failed) Text("Files, access or decisions changed. Nothing was saved.", color = MaterialTheme.colorScheme.error)
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("Trash requires separate Review and Android confirmation.", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        },
        confirmButton = {
            val saved = savedPlan
            if (saved != null) TextButton(onClick = { onClose(); if (saved.trashCount > 0) actions.openReview(null, true) }) {
                Text(if (saved.trashCount > 0) "Review trash" else "Done")
            } else TextButton(enabled = !busy && eligible && actions.applyExactDuplicates != null,
                modifier = Modifier.testTag("applyExactDuplicatePlan"), onClick = {
                    val chosen = plan ?: return@TextButton
                    val apply = actions.applyExactDuplicates ?: return@TextButton
                    val uris = chosen.decisions.keys.map { it.uri.toString() }.toSet()
                    busy = true; failed = false
                    apply(chosen, originalPending.filterKeys { it in uris }, originalReviews.filterKeys { it in uris }) { success ->
                        busy = false; failed = !success
                        if (success) savedPlan = chosen
                    }
                }) { Text(if (busy) "Saving…" else "Save decisions") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text(if (savedPlan != null) "Close" else "Cancel") } }
    )
}
