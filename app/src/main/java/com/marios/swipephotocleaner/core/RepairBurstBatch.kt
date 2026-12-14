package com.marios.swipephotocleaner.core

import java.util.Locale

/** Exact selected-frame plan and its initial independently reviewed snapshot. */
internal data class RepairBurstStep(val plan: RepairRecoveryPlan, val reviewed: RepairSnapshot)

/** Expected state derived ONLY from the original approved set and a contiguous
 * prefix of actual verified return snapshots. Not proof of a live provider,
 * native consent, a durable terminal journal, or external Gallery grouping. */
internal data class RepairBurstBatchState(
    val next: RepairBurstStep?,
    val trackedFiles: Map<String, RepairFileEvidence>,
    val diskNames: Set<String>,
    val indexedNames: Map<String, String>
)

/** Same-directory Samsung-style JPEG batch planning. Keep prior verified
 * renamed siblings protected and allow the last original frame only when
 * anchored to the original independently observed multi-frame group.
 * Never infer a new group from a _saved name or add an unselected item. */
internal class RepairBurstBatch private constructor(
    val steps: List<RepairBurstStep>,
    private val initialFiles: Map<String, RepairFileEvidence>,
    private val initialDiskNames: Set<String>,
    private val initialIndexedNames: Map<String, String>
) {
    private fun expectedStep(step: RepairBurstStep, files: Map<String, RepairFileEvidence>,
        disk: Set<String>, indexed: Map<String, String>): RepairBurstStep? {
        val source = step.plan.before
        if (files[source.uri] != source) return null
        val peers = linkedMapOf<String, RepairFileEvidence>()
        for ((uri, name) in indexed) {
            if (uri == source.uri || !BurstNames.protectedPeerName(source.name, name)) continue
            val evidence = files[uri] ?: return null
            if (evidence.name != name) return null
            peers[uri] = evidence
        }
        val inventory = RepairInventory(disk.toSet(), indexed.toMap(), peers.toMap())
        if (inventory.expectedAfter(step.plan) == null) return null
        return RepairBurstStep(step.plan, RepairSnapshot(source, inventory))
    }

    /** Caller must verify every tracked file and the next exact snapshot on
     * the live provider before dispatch. Completed snapshots must come from
     * this attempt's VERIFIED port/journal, never from an inferred rename. */
    fun stateAfter(completed: List<RepairSnapshot>): RepairBurstBatchState? {
        if (completed.size > steps.size) return null
        val files = initialFiles.toMutableMap()
        var disk = initialDiskNames
        var indexed = initialIndexedNames
        for ((index, returned) in completed.withIndex()) {
            val step = expectedStep(steps[index], files, disk, indexed) ?: return null
            val after = step.reviewed.inventory.expectedAfter(step.plan) ?: return null
            if (returned.inventory != after ||
                observeRepair(step.plan, returned.file, scannerMayBeOutstanding = false) !=
                    RepairObservation.INTENDED_STATE_OBSERVED) return null
            files[returned.file.uri] = returned.file
            disk = after.diskNames
            indexed = after.indexedNames
        }
        val next = if (completed.size == steps.size) null else {
            expectedStep(steps[completed.size], files, disk, indexed) ?: return null
        }
        return RepairBurstBatchState(next, files.toMap(), disk.toSet(), indexed.toMap())
    }

    companion object {
        // Same per-frame peer bound as the repair reader. Bound the total
        // tracked evidence too so multiple distinct collision sets cannot
        // expand a batch into an unbounded hashing workload.
        const val MAX_SELECTED = 64
        private const val MAX_TRACKED = 128

        fun create(selected: List<RepairBurstStep>): RepairBurstBatch? {
            if (selected.size !in 1..MAX_SELECTED) return null
            val first = selected.first()
            val source = first.plan.before
            val sequence = BurstNames.parse(source.name)?.sequence
                ?.takeIf { it.startsWith("samsung:") } ?: return null
            val disk = first.reviewed.inventory.diskNames.toSet()
            val indexed = first.reviewed.inventory.indexedNames.toMap()
            val selectedUris = hashSetOf<String>()
            val targets = hashSetOf<String>()
            val evidence = linkedMapOf<String, RepairFileEvidence>()
            var initialGroup: Map<String, RepairFileEvidence>? = null
            val steps = ArrayList<RepairBurstStep>(selected.size)
            for (step in selected) {
                val plan = step.plan
                val photo = plan.before
                val target = plan.targetName ?: return null
                val snapshot = step.reviewed
                val inventory = snapshot.inventory
                if (photo != snapshot.file || !plan.valid() ||
                    photo.folder != source.folder || photo.volume != source.volume ||
                    photo.version != source.version ||
                    photo.absolutePath.substringBeforeLast('/') != source.absolutePath.substringBeforeLast('/') ||
                    BurstNames.parse(photo.name)?.sequence != sequence ||
                    !selectedUris.add(photo.uri) || !targets.add(target.lowercase(Locale.ROOT)) ||
                    inventory.diskNames != disk || inventory.indexedNames != indexed ||
                    inventory.expectedAfter(plan) == null ||
                    RepairMutationPolicy.ungroupName(photo.name, disk + indexed.values) != target) return null
                val observed = inventory.protectedPeers + (photo.uri to photo)
                val group = observed.filterValues { BurstNames.parse(it.name)?.sequence == sequence }
                val ordinals = group.values.mapNotNull { BurstNames.parse(it.name)?.ordinal }
                if (group.size < 2 || ordinals.size != group.size ||
                    ordinals.toSet().size != group.size) return null
                if (initialGroup == null) initialGroup = group else if (initialGroup != group) return null
                for ((uri, file) in observed) {
                    if (file.absolutePath.substringBeforeLast('/') != source.absolutePath.substringBeforeLast('/') ||
                        file.version != source.version) return null
                    val previous = evidence.put(uri, file)
                    if ((previous != null && previous != file) || evidence.size > MAX_TRACKED) return null
                }
                steps += RepairBurstStep(plan, snapshot.copy(inventory = inventory.copy(
                    diskNames = disk, indexedNames = indexed, protectedPeers = inventory.protectedPeers.toMap())))
            }
            if (initialGroup?.keys?.containsAll(selectedUris) != true ||
                !distinctRepairFileIdentities(evidence.values)) return null
            val batch = RepairBurstBatch(steps.toList(), evidence.toMap(), disk, indexed)
            // Ensure every initially approved step is reconstructible exactly
            // from the common evidence, not merely the first selected item.
            if (steps.any { batch.expectedStep(it, evidence, disk, indexed) != it }) return null
            return batch
        }
    }
}
