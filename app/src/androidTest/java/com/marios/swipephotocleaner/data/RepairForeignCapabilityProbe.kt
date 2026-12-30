package com.marios.swipephotocleaner.data

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.ContentValues
import android.content.IntentSender
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.MediaStore
import android.util.Log
import androidx.room.Room
import androidx.room.withTransaction
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.ViewModelProvider
import com.marios.swipephotocleaner.MainActivity
import com.marios.swipephotocleaner.ui.OrganizerViewModel
import com.marios.swipephotocleaner.ui.repairUiCapability
import com.marios.swipephotocleaner.core.SortScope
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.marios.swipephotocleaner.core.BurstNames
import com.marios.swipephotocleaner.core.DateRepairScope
import com.marios.swipephotocleaner.ui.matchesCurrentDateScope
import com.marios.swipephotocleaner.ui.ScanInput
import com.marios.swipephotocleaner.core.RepairExecutionResult
import com.marios.swipephotocleaner.core.RepairExecutionPort
import com.marios.swipephotocleaner.core.executeRepairPlan
import com.marios.swipephotocleaner.core.RepairObservation
import com.marios.swipephotocleaner.core.observeRepair
import com.marios.swipephotocleaner.testsupport.ConsentProbeActivity
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

/** Actual separate-UID consent and exact executor diagnostic. No production
 * feature enablement; fixture owner alone creates and cleans synthetic media. */
internal class RepairForeignCapabilityProbe(private val context: Context) {
    private val resolver = context.contentResolver
    private val fixture = Uri.parse("content://com.marios.swipephotocleaner.m06fixture")

    /** Hold the actual queue lock so the completion/cancel coroutine must
     * suspend before consuming its request. Join only after releasing it. */
    private suspend fun cancelWhileWaiting(action: suspend () -> Unit) = coroutineScope {
        val job = MediaBatchRuntime.queueLock.withLock {
            launch(start = CoroutineStart.UNDISPATCHED) { action() }.also { it.cancel() }
        }
        job.join()
        assertTrue(job.isCancelled)
    }

    suspend fun run(mode: String) {
        require(mode in setOf("burst", "date"))
        val provider = requireNotNull(context.packageManager.resolveContentProvider(requireNotNull(fixture.authority), 0))
        assertNotEquals(Process.myUid(), provider.applicationInfo.uid)
        assertFalse("Do not inherit special media access", MediaStore.canManageMedia(context))
        val created = requireNotNull(resolver.call(fixture, "createRepairFixtures", mode, null))
        val uris = requireNotNull(created.getStringArrayList("uris")).map(Uri::parse)
        val folder = requireNotNull(created.getString("folder"))
        assertTrue(folder.startsWith("Pictures/SPCD24Foreign_"))
        assertEquals(if (mode == "burst") 3 else 1, uris.size)
        assertEquals(uris.size, uris.toSet().size)
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = db.dao()
            val catalog = MediaCatalog(context)
            val photos = catalog.loadPhotos().filter { it.uri in uris }
            assertEquals(uris.toSet(), photos.map { it.uri }.toSet())
            for (photo in photos) {
                val owner = requireNotNull(resolver.query(photo.uri,
                    arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME, MediaStore.MediaColumns.RELATIVE_PATH),
                    null, null, null)).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(folder, cursor.getString(1))
                    val value = cursor.getString(0)
                    assertFalse(cursor.moveToNext())
                    value
                }
                assertEquals(fixture.authority, owner)
                assertFalse("Unexpected preexisting write grant", granted(photo.uri))
            }
            val selected = photos.single { it.name == if (mode == "burst") "20200701_223000_001.jpg" else "date_probe.jpg" }
            val writer = RepairDescriptorTimestampWriter(context) { stage, kind, errno ->
                Log.i(TAG, "FOREIGN_TIMESTAMP_FAILURE stage=$stage kind=$kind errno=" + (errno ?: "NONE"))
            }
            val attempts = arrayListOf<TimestampAttempt>()
            val coordinator = RepairConsentCoordinator(context, dao) { expected, millis ->
                val result = writer.attempt(expected, millis)
                attempts += result
                Log.i(TAG, "FOREIGN_TIMESTAMP_ATTEMPT stage=" + attempts.size + " result=" + result.name)
                result == TimestampAttempt.VERIFIED
            }
            val review = if (mode == "burst") requireNotNull(coordinator.previewBurst(selected))
            else {
                val zone = ZoneId.systemDefault()
                assertEquals(Instant.parse("2021-07-01T22:30:00.125Z").toEpochMilli(), selected.captureMs)
                val row = DateRepairReader(context).scan(listOf(selected), DateRepairScope(), zone,
                    includeHistory = false) { _, _ -> }.rows.single()
                requireNotNull(coordinator.previewDate(row, zone)).also {
                    assertEquals(Instant.parse("2020-07-01T22:30:00.125Z").toEpochMilli(), it.plan.targetCaptureMs)
                    assertEquals(TimestampAttempt.REFUSED, writer.attempt(it.plan.before, requireNotNull(it.plan.temporaryMtimeMs)))
                }
            }
            if (mode == "burst") {
                assertEquals("20200701_223000_001_saved_2.jpg", review.plan.targetName)
                assertEquals(2, review.snapshot.inventory.protectedPeers.size)
            }
            val reader = RepairInventoryReader(context)
            val abandoned = requireNotNull(coordinator.request(review) { true })
            cancelWhileWaiting { coordinator.complete(abandoned, Activity.RESULT_OK) { true } }
            assertFalse(MediaBatchRuntime.busy.value)
            assertFalse(dao.hasUnresolvedRepairJournal())
            assertFalse(granted(selected.uri))
            assertEquals(review.snapshot, reader.snapshot(selected.uri, review.plan.before, mode == "burst"))
            val replacement = requireNotNull(coordinator.request(review) { true })
            cancelWhileWaiting { coordinator.complete(abandoned, Activity.RESULT_OK) { true } }
            assertTrue(MediaBatchRuntime.ownsIndexReservation(replacement.owner))
            cancelWhileWaiting { coordinator.cancel(replacement) }
            assertFalse(MediaBatchRuntime.busy.value)
            assertEquals(RepairExecutionResult.REFUSED, coordinator.complete(replacement, Activity.RESULT_OK) { true })
            assertFalse(dao.hasUnresolvedRepairJournal())
            assertFalse(granted(selected.uri))
            assertEquals(review.snapshot, reader.snapshot(selected.uri, review.plan.before, mode == "burst"))
            val denied = requireNotNull(coordinator.request(review) { true })
            assertNull("Only one live consent request", coordinator.request(review) { true })
            withActualConsent(denied.intent.intentSender, approve = false) { result ->
                assertEquals(Activity.RESULT_CANCELED, result)
                assertEquals(RepairExecutionResult.REFUSED, coordinator.complete(denied, result) { true })
            }
            assertFalse(dao.hasUnresolvedRepairJournal())
            assertFalse(granted(selected.uri))
            assertEquals(review.snapshot, reader.snapshot(selected.uri, review.plan.before, mode == "burst"))
            assertEquals(RepairExecutionResult.REFUSED, coordinator.complete(denied, Activity.RESULT_OK) { true })
            Log.i(TAG, "FOREIGN_REPAIR_DENIAL no_journal=true bytes_unchanged=true replay_rejected=true mode=$mode")
            val approved = requireNotNull(coordinator.request(review) { true })
            withActualConsent(approved.intent.intentSender, approve = true) { result ->
                assertEquals(Activity.RESULT_OK, result)
                assertTrue("Android did not grant the reviewed URI", granted(selected.uri))
                for (other in uris.filter { it != selected.uri }) assertFalse("Unselected frame gained write grant", granted(other))
                if (mode == "date") {
                    Log.i(TAG, "FOREIGN_TIMESTAMP_GRANTS exact=" + granted(selected.uri) +
                        " require_original=" + granted(MediaStore.setRequireOriginal(selected.uri)))
                }
                val executed = coordinator.complete(approved, result) { true }
                Log.i(TAG, "FOREIGN_REPAIR_EXECUTOR mode=$mode result=" + executed.name)
                if (executed != RepairExecutionResult.VERIFIED) {
                    val observed = reader.snapshot(selected.uri, review.plan.before, mode == "burst")
                    Log.i(TAG, "FOREIGN_REPAIR_FAILED_READBACK mode=$mode exact_original=" +
                        (observed == review.snapshot) + " unresolved_journal=" + dao.hasUnresolvedRepairJournal())
                }
                assertEquals(RepairExecutionResult.VERIFIED, executed)
                assertEquals(RepairExecutionResult.REFUSED, coordinator.complete(approved, result) { true })
            }
            assertFalse(dao.hasUnresolvedRepairJournal())
            val after = requireNotNull(reader.snapshot(selected.uri, review.plan.before, mode == "burst"))
            assertEquals(review.snapshot.inventory.expectedAfter(review.plan), after.inventory)
            assertEquals(RepairObservation.INTENDED_STATE_OBSERVED, observeRepair(review.plan, after.file, false))
            assertEquals(review.plan.before.sha256, after.file.sha256)
            assertEquals(review.plan.before.mtimeMs, after.file.mtimeMs)
            db.openHelper.readableDatabase.query("SELECT stage FROM repair_journal").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("VERIFIED", cursor.getString(0))
                assertFalse(cursor.moveToNext())
            }
            if (mode == "date") assertEquals(listOf(TimestampAttempt.VERIFIED, TimestampAttempt.VERIFIED), attempts)
            else assertTrue(attempts.isEmpty())
            Log.i(TAG, "FOREIGN_REPAIR_PROBE mode=$mode verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true external_samsung=NOT_RUN")
        } finally {
            // If an intent or scanner remains unresolved, do not interfere with
            // it; the whole disposable emulator is discarded by CI.
            try {
                if (!MediaBatchRuntime.busy.value && !db.dao().hasUnresolvedRepairJournal()) {
                    uris.forEach { uri ->
                        val cleaned = requireNotNull(resolver.call(fixture, "cleanup", uri.toString(), null))
                        assertEquals(1, cleaned.getInt("deleted"))
                    }
                }
            } finally { db.close() }
        }
    }

    /** Separate-UID selected subset, whole-group last frame and cancellation
     * after the first actual terminal item. Fresh fixture per scenario.
     * No inference of external Samsung grouping. */
    /** Actual two-date selected-only consent on independent synthetic
     * directories. Stop after the first terminal if the review changes. */
    suspend fun runDateBatch() {
        verifyRepairActivityConsentLifecycle(context)
        Log.i(TAG, "FOREIGN_REPAIR_ACTIVITY_LIFECYCLE stopped_wait=true destruction_cancel=true late_result_isolated=true recreation_isolated=true")
        val provider = requireNotNull(context.packageManager.resolveContentProvider(requireNotNull(fixture.authority), 0))
        assertNotEquals(Process.myUid(), provider.applicationInfo.uid)
        assertFalse(MediaStore.canManageMedia(context))
        val target = Instant.parse("2020-07-01T22:30:00.125Z").toEpochMilli()
        val stale = Instant.parse("2021-07-01T22:30:00.125Z").toEpochMilli()
        for (scenario in listOf("all", "stop", "user-stop")) {
            val reader = RepairInventoryReader(context)
            val pairs = List(2) {
                val created = requireNotNull(resolver.call(fixture, "createRepairFixtures", "reindex", null))
                requireNotNull(created.getStringArrayList("uris")).map(Uri::parse).also { assertEquals(2, it.size) }
            }
            val uris = pairs.flatten()
            assertEquals(4, uris.toSet().size)
            val rejected = mutableListOf<String>()
            assertNull(reader.snapshot(Uri.EMPTY, onRefusal = { rejected.add(it) }))
            assertEquals(listOf("file:access"), rejected)
            val snapshots = uris.associateWith { uri ->
                val stages = mutableListOf<String>()
                val snapshot = requireNotNull(reader.snapshot(uri, onRefusal = { stages.add(it) })) {
                    "Date fixture snapshot refused scenario=$scenario item=${uris.indexOf(uri)} stage=${stages.joinToString(",")}"
                }
                assertTrue(stages.isEmpty())
                snapshot
            }
            val selected = pairs.map { pair -> pair.single { snapshots.getValue(it).file.name == "date_probe.jpg" } }
            val peers = uris - selected.toSet()
            assertEquals(2, peers.size)
            assertEquals(2, selected.map { snapshots.getValue(it).file.folder }.toSet().size)
            val metadata = uris.associateWith { reindexMetadata(it) }
            for (uri in uris) {
                assertFalse(granted(uri))
                assertEquals(fixture.authority, metadata.getValue(uri)[MediaStore.MediaColumns.OWNER_PACKAGE_NAME])
                assertEquals(if (uri in selected) stale else target, snapshots.getValue(uri).file.captureMs)
            }
            val databaseName = "d24-date-batch-" + java.util.UUID.randomUUID().toString() + ".db"
            val db = Room.databaseBuilder(context, AppDatabase::class.java, databaseName).build()
            var terminals: List<RepairJournalEntry> = emptyList()
            try {
                val dao = db.dao()
                val catalog = MediaCatalog(context).loadPhotos()
                val photos = selected.map { uri -> catalog.single { it.uri == uri } }
                val zone = ZoneId.systemDefault()
                val rows = DateRepairReader(context).scan(photos, DateRepairScope(), zone,
                    includeHistory = false) { _, _ -> }.rows
                assertEquals(selected, rows.map { it.photo.uri })
                assertTrue(rows.all { it.hasIndexRefreshEvidence() })
                val coordinator = RepairConsentCoordinator(context, dao, providerReindexEnabled = true)
                val review = requireNotNull(coordinator.previewDateBatch(rows, zone))
                assertEquals(selected, review.reviews.map { it.photo.uri })
                assertEquals(selected.map { snapshots.getValue(it) }, review.reviews.map { it.snapshot })
                assertNull(coordinator.previewDateBatch(emptyList(), zone))
                assertNull(coordinator.previewDateBatch(listOf(rows.first(), rows.first()), zone))
                assertNull(RepairConsentCoordinator(context, dao).previewDateBatch(rows, zone))
                assertNull(RepairConsentCoordinator(context, dao).requestDateBatch(review) { true })
                assertNull(coordinator.requestDateBatch(review) { false })
                assertFalse(RepairDateBatchReview(listOf(review.reviews.first(), review.reviews.first()), zone).valid())
                suspend fun journalIds(): List<String> =
                    db.openHelper.readableDatabase.query("SELECT operationId FROM repair_journal ORDER BY createdAtMs, operationId").use {
                        buildList { while (it.moveToNext()) add(it.getString(0)) }
                    }
                suspend fun untouched() {
                    assertFalse(dao.hasUnresolvedRepairJournal())
                    assertTrue(journalIds().isEmpty())
                    for (uri in uris) {
                        assertEquals(snapshots.getValue(uri), reader.snapshot(uri))
                        assertEquals(metadata.getValue(uri), reindexMetadata(uri))
                        assertFalse(granted(uri))
                    }
                }
                untouched()
                if (scenario == "all") {
                    // A mixed proposal is rejected in its entirety, even if
                    // the spoofed UI MIME belongs to a genuinely readable JPEG.
                    val unsupported = rows.last().copy(providerMime = "image/heic")
                    assertNull(coordinator.previewDateBatch(listOf(rows.first(), unsupported), zone))
                    assertNull(coordinator.previewDateBatch(listOf(rows.first(), rows.last().copy(indexProtected = true)), zone))
                    var checks = 0
                    assertNull(coordinator.previewDateBatch(rows, zone) { ++checks < 2 })
                    assertEquals(2, checks)
                    // Request preparation becomes stale after reserving the
                    // operation; the unconsumed reservation must be released.
                    checks = 0
                    assertNull(coordinator.requestDateBatch(review) { ++checks < 2 })
                    assertEquals(2, checks)
                    assertFalse(MediaBatchRuntime.busy.value)
                    untouched()
                    Log.i(TAG, "D26_DATE_PREPARATION_REFUSED mixed=true protected=true cancelled_preview=true cancelled_reservation=true unchanged=true")
                }
                Log.i(TAG, "FOREIGN_DATE_BATCH_PREFLIGHT scenario=$scenario selected=2 tracked=4 exact=true")
                if (scenario == "all") {
                    val abandoned = requireNotNull(coordinator.requestDateBatch(review) { true })
                    assertNull(coordinator.request(review.reviews.first()) { true })
                    cancelWhileWaiting { coordinator.completeDateBatch(abandoned, Activity.RESULT_OK, stillReviewed = { true }) }
                    assertFalse(MediaBatchRuntime.busy.value)
                    untouched()
                    val denied = requireNotNull(coordinator.requestDateBatch(review) { true })
                    assertNull(coordinator.requestDateBatch(review) { true })
                    withActualConsent(denied.intent.intentSender, approve = false, bridgeIntent = denied.intent) { result ->
                        assertEquals(Activity.RESULT_CANCELED, result)
                        val outcome = coordinator.completeDateBatch(denied, result, stillReviewed = { true })
                        assertEquals(RepairDateBatchStop.CONSENT_DENIED_OR_CANCELLED, outcome.stop)
                        assertTrue(outcome.receipts.all { it.result == null })
                        untouched()
                    }
                    assertEquals(RepairDateBatchStop.REFUSED,
                        coordinator.completeDateBatch(denied, Activity.RESULT_OK, stillReviewed = { true }).stop)
                    Log.i(TAG, "FOREIGN_DATE_BATCH_DENIAL scenario=all unchanged=true no_journal=true replay_refused=true")
                }
                var current = true
                val stopRequested = java.util.concurrent.atomic.AtomicBoolean(false)
                val reported = mutableListOf<RepairDateReceipt>()
                val approved = requireNotNull(coordinator.requestDateBatch(review) { current })
                withActualConsent(approved.intent.intentSender, approve = true, bridgeIntent = approved.intent) { result ->
                    assertEquals(Activity.RESULT_OK, result)
                    assertTrue(selected.all(::granted))
                    assertTrue(peers.none(::granted))
                    val outcome = coordinator.completeDateBatch(approved, result, stillReviewed = { current },
                        onVerified = { receipt ->
                            reported += receipt
                            if (scenario == "stop") current = false
                            if (scenario == "user-stop") stopRequested.set(true)
                        }, stopBeforeNext = { stopRequested.get() })
                    val count = if (scenario == "all") 2 else 1
                    val expectedReceipts = selected.mapIndexed { index, uri ->
                        RepairDateReceipt(uri.toString(), RepairExecutionResult.VERIFIED.takeIf { index < count })
                    }
                    assertEquals(expectedReceipts, outcome.receipts)
                    assertEquals(expectedReceipts.take(count), reported)
                    assertEquals(when (scenario) {
                        "all" -> RepairDateBatchStop.COMPLETE
                        "user-stop" -> RepairDateBatchStop.USER_STOPPED
                        else -> RepairDateBatchStop.REVIEW_CHANGED
                    }, outcome.stop)
                    assertEquals(scenario == "all", outcome.allVerified)
                    assertTrue(selected.all(::granted))
                    assertTrue(peers.none(::granted))
                    assertFalse(dao.hasUnresolvedRepairJournal())
                    val verified = selected.take(count)
                    val after = uris.associateWith { requireNotNull(reader.snapshot(it, snapshots.getValue(it).file)) }
                    for (uri in uris) {
                        val original = snapshots.getValue(uri)
                        val actual = after.getValue(uri)
                        if (uri in verified) {
                            assertEquals(target, actual.file.captureMs)
                            assertTrue(actual.file.generation >= original.file.generation)
                            assertEquals(original, actual.copy(file = actual.file.copy(
                                captureMs = original.file.captureMs, generation = original.file.generation)))
                        } else assertEquals(original, actual)
                        assertEquals(metadata.getValue(uri), reindexMetadata(uri))
                    }
                    assertEquals(RepairDateBatchStop.REFUSED,
                        coordinator.completeDateBatch(approved, result, stillReviewed = { true }).stop)
                    assertNull(coordinator.requestDateBatch(review) { true })
                    terminals = journalIds().map { requireNotNull(dao.repairJournalFor(it)) }
                    assertEquals(count, terminals.size)
                    assertEquals(verified.map(Uri::toString).toSet(), terminals.map { it.photoUri }.toSet())
                    for (entry in terminals) {
                        val item = review.reviews.single { it.photo.uri.toString() == entry.photoUri }
                        assertEquals("VERIFIED", entry.stage)
                        assertEquals(item.plan, entry.plan())
                        assertEquals(after.getValue(item.photo.uri).file.generation, entry.reindexReturnedGeneration)
                        assertEquals(com.marios.swipephotocleaner.core.reindexEvidenceFingerprint(item.plan,
                            item.snapshot.inventory, requireNotNull(item.reindexMetadata).values), entry.reindexEvidenceFingerprint)
                    }
                    Log.i(TAG, "FOREIGN_DATE_BATCH_RESULT scenario=$scenario selected=2 verified=$count not_run=" +
                        (2 - count) + " stop=" + outcome.stop.name +
                        " exact=true selected_grants_only=true replay_refused=true")
                }
            } finally { db.close() }
            val reopened = Room.databaseBuilder(context, AppDatabase::class.java, databaseName).build()
            try {
                assertFalse(reopened.dao().hasUnresolvedRepairJournal())
                for (entry in terminals) {
                    assertEquals(entry, reopened.dao().repairJournalFor(entry.operationId))
                    assertFalse(reopened.dao().advanceRepairJournal(entry.operationId, "VERIFIED", "REINDEX_INTENT",
                        maxOf(entry.updatedAtMs, System.currentTimeMillis())))
                }
            } finally { reopened.close() }
            assertTrue(context.deleteDatabase(databaseName))
            Log.i(TAG, "FOREIGN_DATE_BATCH_REOPEN scenario=$scenario durable=" + terminals.size + " replay_refused=true")
            for (uri in uris) assertEquals(1,
                requireNotNull(resolver.call(fixture, "cleanup", uri.toString(), null)).getInt("deleted"))
            Log.i(TAG, "FOREIGN_DATE_BATCH_CLEANUP scenario=$scenario count=4")
        }
        verifyLargeDatePreparation()
        verifyRepairStopMainActivity(RepairBatchKind.DATE)
        verifyDateRepairMainActivity()
        Log.i(TAG, "FOREIGN_DATE_BATCH_PROBE all=true partial_stop=true real_consent=true bytes_dates_peers_preserved=true durable=true external_samsung=NOT_RUN")
    }

    /** Real separate-UID, maximum-count preparation using the fixed small
     * synthetic JPEG fixture. Measure read-only work, never send its intent.
     * This is count/metadata overhead evidence, not a high-resolution benchmark. */
    private suspend fun verifyLargeDatePreparation() {
        val uris = mutableListOf<Uri>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val coordinator = RepairConsentCoordinator(context, db.dao(), providerReindexEnabled = true)
        var request: RepairDateConsentRequest? = null
        fun create(): Uri {
            val result = requireNotNull(resolver.call(fixture, "createRepairFixtures", "date", null))
            val created = requireNotNull(result.getStringArrayList("uris")).map(Uri::parse)
            uris.addAll(created)
            return created.single()
        }
        try {
            repeat(MAX_DATE_REPAIR_BATCH) { create() }
            val chosen = uris.toList()
            assertEquals(MAX_DATE_REPAIR_BATCH, chosen.toSet().size)
            val catalog = MediaCatalog(context)
            val beforeCatalog = catalog.loadPhotos().filter { it.uri in chosen }
            assertEquals(chosen.toSet(), beforeCatalog.map { it.uri }.toSet())
            val zone = ZoneId.systemDefault()
            val key = ScanInput(beforeCatalog.toSet(), true, MediaAccess.FULL, MediaAccess.DENIED,
                DateRepairScope(), zone)
            val selectedAlbums = SortScope(folders = beforeCatalog.mapTo(HashSet()) {
                SortScope.folderKey(it.volume, it.path)
            })
            assertTrue(key.matchesCurrentDateScope(selectedAlbums, beforeCatalog))
            val extra = create()
            val afterCatalog = catalog.loadPhotos().filter { it.uri in uris }
            assertEquals(uris.toSet(), afterCatalog.map { it.uri }.toSet())
            assertFalse(key.matchesCurrentDateScope(SortScope(), afterCatalog))
            assertTrue(key.matchesCurrentDateScope(selectedAlbums, afterCatalog))
            val reader = RepairInventoryReader(context)
            val before = uris.associateWith { requireNotNull(reader.snapshot(it)) }
            val metadata = uris.associateWith { reindexMetadata(it) }
            assertTrue(uris.none(::granted))
            val scanStarted = android.os.SystemClock.elapsedRealtime()
            val rows = DateRepairReader(context).scan(beforeCatalog, DateRepairScope(), zone,
                includeHistory = false) { _, _ -> }.rows
            val scanMs = android.os.SystemClock.elapsedRealtime() - scanStarted
            assertEquals(chosen.toSet(), rows.map { it.photo.uri }.toSet())
            assertTrue(rows.all { it.hasIndexRefreshEvidence() && it.photo.uri != extra })
            val previewStarted = android.os.SystemClock.elapsedRealtime()
            val review = requireNotNull(coordinator.previewDateBatch(rows, zone))
            val previewMs = android.os.SystemClock.elapsedRealtime() - previewStarted
            assertEquals(rows.map { it.photo.uri }, review.reviews.map { it.photo.uri })
            val requestStarted = android.os.SystemClock.elapsedRealtime()
            request = requireNotNull(coordinator.requestDateBatch(review) { true })
            val requestMs = android.os.SystemClock.elapsedRealtime() - requestStarted
            // No Activity launch or write grant. Cancel the exact reservation.
            coordinator.cancelDateBatch(requireNotNull(request))
            request = null
            assertFalse(MediaBatchRuntime.busy.value)
            assertFalse(db.dao().hasUnresolvedRepairJournal())
            db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM repair_journal").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
            for (uri in uris) {
                assertFalse(granted(uri))
                assertEquals(before.getValue(uri), reader.snapshot(uri))
                assertEquals(metadata.getValue(uri), reindexMetadata(uri))
            }
            Log.i(TAG, "D26_DATE_PREPARATION_LARGE selected=${rows.size} extra=1 " +
                "bytes=${rows.sumOf { it.photo.size }} scan_ms=$scanMs preview_ms=$previewMs request_ms=$requestMs " +
                "native_dispatched=false unchanged=true scope_checked=true")
        } finally {
            try {
                request?.let { coordinator.cancelDateBatch(it) }
            } finally {
                db.close()
                for (uri in uris) assertEquals(1,
                    requireNotNull(resolver.call(fixture, "cleanup", uri.toString(), null)).getInt("deleted"))
            }
        }
    }

    suspend fun runBurstBatch() {
        // Exercise the same receipt boundary used after a real terminal
        // journal: absent/drifted or interrupted proof cannot claim VERIFIED.
        val uncertain = RepairBurstReceipt("test-receipt", RepairExecutionResult.UNRESOLVED)
        assertEquals(uncertain, uncertain.verifyTerminal { false })
        assertEquals(uncertain.copy(result = RepairExecutionResult.VERIFIED),
            uncertain.verifyTerminal { true })
        assertTrue(runCatching { uncertain.verifyTerminal { error("readback interrupted") } }.isFailure)
        assertEquals(RepairExecutionResult.UNRESOLVED, uncertain.result)
        val verifiedReceipt = uncertain.copy(photoUri = "verified", result = RepairExecutionResult.VERIFIED)
        val pendingReceipt = uncertain.copy(photoUri = "not-run", result = null)
        val partialOutcome = RepairBurstBatchResult(listOf(verifiedReceipt, uncertain, pendingReceipt),
            RepairBurstStop.EVIDENCE_CHANGED)
        assertFalse(partialOutcome.allVerified)
        assertEquals("Burst ungroup stopped. 1 verified · 1 not attempted · 1 unresolved.",
            partialOutcome.completionMessage())
        assertFalse(RepairBurstBatchResult(listOf(verifiedReceipt), RepairBurstStop.INTERRUPTED).allVerified)
        assertFalse(RepairBurstBatchResult(emptyList(), RepairBurstStop.COMPLETE).allVerified)
        val provider = requireNotNull(context.packageManager.resolveContentProvider(requireNotNull(fixture.authority), 0))
        assertNotEquals(Process.myUid(), provider.applicationInfo.uid)
        assertFalse(MediaStore.canManageMedia(context))
        for (scenario in listOf("subset", "all", "stop", "user-stop")) {
            val created = requireNotNull(resolver.call(fixture, "createRepairFixtures", "burst", null))
            val uris = requireNotNull(created.getStringArrayList("uris")).map(Uri::parse)
            val folder = requireNotNull(created.getString("folder"))
            assertTrue(folder.startsWith("Pictures/SPCD24Foreign_"))
            assertEquals(3, uris.size)
            assertEquals(3, uris.toSet().size)
            val databaseName = "d24-burst-batch-" + java.util.UUID.randomUUID().toString() + ".db"
            val db = Room.databaseBuilder(context, AppDatabase::class.java, databaseName).build()
            var verifiedScenario = false
            try {
                val dao = db.dao()
                val photos = MediaCatalog(context).loadPhotos().filter { it.uri in uris }
                assertEquals(uris.toSet(), photos.map { it.uri }.toSet())
                val first = photos.single { it.name == "20200701_223000_001.jpg" }
                val second = photos.single { it.name == "20200701_223000_002.jpg" }
                val collision = photos.single { it.name == "20200701_223000_001_saved.jpg" }
                val selected = if (scenario == "subset") listOf(first) else listOf(first, second)
                val selectedUris = selected.map { it.uri }.toSet()
                val evidenceReader = RepairEvidenceReader(context)
                val inventoryReader = RepairInventoryReader(context)
                val before = linkedMapOf<Uri, com.marios.swipephotocleaner.core.RepairFileEvidence>()
                val metadata = linkedMapOf<Uri, Map<String, String?>>()
                for (uri in uris) {
                    assertFalse("Unexpected preexisting write grant", granted(uri))
                    before[uri] = requireNotNull(evidenceReader.read(uri))
                    metadata[uri] = reindexMetadata(uri)
                    assertEquals(fixture.authority, metadata.getValue(uri)[MediaStore.MediaColumns.OWNER_PACKAGE_NAME])
                    assertEquals(folder, before.getValue(uri).folder)
                }
                val coordinator = RepairConsentCoordinator(context, dao)
                // Diagnose the exact pre-consent boundary without retrying a
                // provider operation or weakening any reviewed evidence.
                val refusalStages = mutableListOf<String>()
                val review = coordinator.previewBurstBatch(selected) { refusalStages.add(it) } ?: run {
                    val observed = selected.map { photo ->
                        val file = before.getValue(photo.uri)
                        val snapshot = inventoryReader.snapshot(photo.uri, protectBurstPeers = true)
                        val target = snapshot?.let {
                            com.marios.swipephotocleaner.core.RepairMutationPolicy.ungroupName(
                                photo.name, it.inventory.diskNames + it.inventory.indexedNames.values)
                        }
                        val plan = target?.let { com.marios.swipephotocleaner.core.RepairRecoveryPlan(file, targetName = it) }
                        val currentMetadata = RepairReindexMetadata.read(context, photo.uri)
                        val peerMetadata = snapshot?.let { RepairReindexMetadata.readFiles(context, it.inventory.protectedPeers) }
                        val individual = if (snapshot != null && plan != null && currentMetadata != null && peerMetadata != null)
                            RepairReview(photo, snapshot, plan, renameMetadata = currentMetadata, renamePeers = peerMetadata)
                        else null
                        "capture_present=${file.captureMs != null} inventory=${snapshot != null} " +
                            "file_exact=${snapshot?.file == file} peers=${snapshot?.inventory?.protectedPeers?.size ?: -1} " +
                            "target=${target != null} plan=${plan?.valid() == true} " +
                            "metadata=${currentMetadata?.matchesFile(file) == true} peer_metadata=${peerMetadata != null} " +
                            "individual_valid=${individual?.valid() == true}"
                    }
                    error("Burst batch preflight refused scenario=$scenario stage=" +
                        refusalStages.joinToString(",") + " reobserved=" + observed.joinToString(" | "))
                }
                assertTrue(refusalStages.isEmpty())
                val initial = requireNotNull(review.batch.stateAfter(emptyList()))
                assertEquals(before.values.associateBy { it.uri }, initial.trackedFiles)
                assertEquals("20200701_223000_001_saved_2.jpg", review.batch.steps.first().plan.targetName)
                suspend fun assertPreviewRefused(photos: List<GalleryPhoto>, stage: String) {
                    val reasons = mutableListOf<String>()
                    assertNull(coordinator.previewBurstBatch(photos) { reasons.add(it) })
                    assertEquals(listOf(stage), reasons)
                }
                assertPreviewRefused(emptyList(), "selection")
                assertPreviewRefused(listOf(first, first), "selection")
                assertPreviewRefused(listOf(collision), "item-0:name")
                assertNull(coordinator.requestBurstBatch(review) { false })
                val single = requireNotNull(coordinator.previewBurst(first))
                suspend fun untouched() {
                    assertFalse(dao.hasUnresolvedRepairJournal())
                    assertEquals(0, db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM repair_journal").use {
                        assertTrue(it.moveToFirst())
                        it.getInt(0)
                    })
                    for (uri in uris) {
                        assertEquals(before.getValue(uri), evidenceReader.read(uri))
                        assertEquals(metadata.getValue(uri), reindexMetadata(uri))
                    }
                }
                untouched()
                Log.i(TAG, "FOREIGN_BURST_BATCH_PREFLIGHT scenario=$scenario selected=" + selected.size + " tracked=3 exact=true")
                if (scenario == "all") {
                    val abandoned = requireNotNull(coordinator.requestBurstBatch(review) { true })
                    cancelWhileWaiting { coordinator.completeBurstBatch(abandoned, Activity.RESULT_OK, stillReviewed = { true }) }
                    assertFalse(MediaBatchRuntime.busy.value)
                    untouched()
                    val replacement = requireNotNull(coordinator.requestBurstBatch(review) { true })
                    cancelWhileWaiting { coordinator.completeBurstBatch(abandoned, Activity.RESULT_OK, stillReviewed = { true }) }
                    assertTrue(MediaBatchRuntime.ownsIndexReservation(replacement.owner))
                    cancelWhileWaiting { coordinator.cancelBurstBatch(replacement) }
                    assertFalse(MediaBatchRuntime.busy.value)
                    assertEquals(RepairBurstStop.REFUSED,
                        coordinator.completeBurstBatch(replacement, Activity.RESULT_OK, stillReviewed = { true }).stop)
                    untouched()
                    val denied = requireNotNull(coordinator.requestBurstBatch(review) { true })
                    withActualConsent(denied.intent.intentSender, approve = false, bridgeIntent = denied.intent) { result ->
                        assertEquals(Activity.RESULT_CANCELED, result)
                        val outcome = coordinator.completeBurstBatch(denied, result, stillReviewed = { true })
                        assertEquals(RepairBurstStop.CONSENT_DENIED_OR_CANCELLED, outcome.stop)
                        assertTrue(outcome.receipts.all { it.result == null })
                        for (uri in uris) assertFalse(granted(uri))
                        untouched()
                    }
                    val replay = coordinator.completeBurstBatch(denied, Activity.RESULT_OK, stillReviewed = { true })
                    assertEquals(RepairBurstStop.REFUSED, replay.stop)
                    assertTrue(replay.receipts.all { it.result == null })
                    untouched()
                    Log.i(TAG, "FOREIGN_BURST_BATCH_DENIAL scenario=all unchanged=true no_journal=true replay_refused=true")
                }
                val approved = requireNotNull(coordinator.requestBurstBatch(review) { true })
                assertNull(coordinator.requestBurstBatch(review) { true })
                assertNull(coordinator.request(single) { true })
                val live = java.util.concurrent.atomic.AtomicBoolean(true)
                val stopRequested = java.util.concurrent.atomic.AtomicBoolean(false)
                val callbacks = arrayListOf<RepairBurstReceipt>()
                val expectedCount = if (scenario == "all") 2 else 1
                val expectedStop = when (scenario) {
                    "stop" -> RepairBurstStop.REVIEW_CHANGED
                    "user-stop" -> RepairBurstStop.USER_STOPPED
                    else -> RepairBurstStop.COMPLETE
                }
                var terminal = emptyList<RepairJournalEntry>()
                withActualConsent(approved.intent.intentSender, approve = true, bridgeIntent = approved.intent) { result ->
                    assertEquals(Activity.RESULT_OK, result)
                    for (uri in uris) assertEquals(uri in selectedUris, granted(uri))
                    untouched()
                    val outcome = coordinator.completeBurstBatch(approved, result,
                        stillReviewed = { live.get() }, onVerified = { receipt ->
                            callbacks += receipt
                            if (scenario == "stop") live.set(false)
                            if (scenario == "user-stop") stopRequested.set(true)
                        }, stopBeforeNext = { stopRequested.get() })
                    assertEquals(expectedStop, outcome.stop)
                    assertEquals(scenario == "all" || scenario == "subset", outcome.allVerified)
                    val reported = requireNotNull(MediaBatchRuntime.result.value)
                    assertEquals(outcome.allVerified, reported.success)
                    assertEquals(outcome.completionMessage(), reported.message)
                    assertEquals(selected.map { it.uri.toString() }, outcome.receipts.map { it.photoUri })
                    assertEquals(List(expectedCount) { RepairExecutionResult.VERIFIED } +
                        List(selected.size - expectedCount) { null }, outcome.receipts.map { it.result })
                    assertEquals(outcome.receipts.take(expectedCount), callbacks)
                    val expectedNames = initial.indexedNames.toMutableMap()
                    val expectedDisk = initial.diskNames.toMutableSet()
                    for (step in review.batch.steps.take(expectedCount)) {
                        val target = requireNotNull(step.plan.targetName)
                        expectedNames[step.plan.before.uri] = target
                        assertTrue(expectedDisk.remove(step.plan.before.name))
                        assertTrue(expectedDisk.add(target))
                    }
                    for (uri in uris) {
                        val actual = requireNotNull(evidenceReader.read(uri))
                        val step = review.batch.steps.take(expectedCount).singleOrNull { it.plan.before.uri == uri.toString() }
                        val oldMetadata = metadata.getValue(uri)
                        val newMetadata = reindexMetadata(uri)
                        if (step == null) {
                            assertEquals(before.getValue(uri), actual)
                            assertEquals(oldMetadata, newMetadata)
                        } else {
                            assertEquals(RepairObservation.INTENDED_STATE_OBSERVED, observeRepair(step.plan, actual, false))
                            val newName = requireNotNull(step.plan.targetName)
                            assertEquals(newName, newMetadata[MediaStore.MediaColumns.DISPLAY_NAME])
                            val oldTitle = oldMetadata[MediaStore.MediaColumns.TITLE]
                            val newTitle = newMetadata[MediaStore.MediaColumns.TITLE]
                            // Some MediaProvider versions derive TITLE from
                            // DISPLAY_NAME. No unrelated/custom title rewrite.
                            assertTrue(newTitle == oldTitle ||
                                (oldTitle == step.plan.before.name.substringBeforeLast('.') &&
                                    newTitle == newName.substringBeforeLast('.')))
                            val mutable = setOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.TITLE)
                            assertEquals(oldMetadata - mutable, newMetadata - mutable)
                        }
                    }
                    val firstAfter = requireNotNull(inventoryReader.snapshot(first.uri, before.getValue(first.uri), true))
                    assertEquals(expectedNames, firstAfter.inventory.indexedNames)
                    assertEquals(expectedDisk, firstAfter.inventory.diskNames)
                    assertEquals(before.getValue(collision.uri), firstAfter.inventory.protectedPeers.getValue(collision.uri.toString()))
                    assertEquals(scenario != "all", expectedNames.values.any { BurstNames.parse(it) != null })
                    assertFalse(dao.hasUnresolvedRepairJournal())
                    val ids = db.openHelper.readableDatabase.query("SELECT operationId FROM repair_journal").use { cursor ->
                        buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
                    }
                    terminal = ids.map { requireNotNull(dao.repairJournalFor(it)) }
                    assertEquals(expectedCount, terminal.size)
                    assertTrue(terminal.all { it.stage == "VERIFIED" })
                    assertEquals(review.batch.steps.take(expectedCount).map { it.plan }.toSet(), terminal.map { it.plan() }.toSet())
                    for (entry in terminal) {
                        assertEquals(initial.trackedFiles.keys - entry.photoUri,
                            com.marios.swipephotocleaner.core.renameReceiptPeerUris(entry.plan(), entry.renameReturnedEvidence))
                    }
                    for (uri in uris) assertEquals(uri in selectedUris, granted(uri))
                    val replay = coordinator.completeBurstBatch(approved, result, stillReviewed = { true })
                    assertEquals(RepairBurstStop.REFUSED, replay.stop)
                    assertTrue(replay.receipts.all { it.result == null })
                    assertNull(coordinator.requestBurstBatch(review) { true })
                    assertFalse(dao.hasUnresolvedRepairJournal())
                    Log.i(TAG, "FOREIGN_BURST_BATCH_RESULT scenario=$scenario selected=" + selected.size +
                        " verified=$expectedCount not_run=" + (selected.size - expectedCount) +
                        " stop=" + outcome.stop.name + " exact=true selected_grants_only=true replay_refused=true")
                }
                db.close()
                val reopened = Room.databaseBuilder(context, AppDatabase::class.java, databaseName).build()
                try {
                    assertFalse(reopened.dao().hasUnresolvedRepairJournal())
                    for (entry in terminal) {
                        assertEquals(entry, reopened.dao().repairJournalFor(entry.operationId))
                        assertFalse(reopened.dao().advanceRepairJournal(entry.operationId, "VERIFIED", "RENAME_INTENT",
                            maxOf(entry.updatedAtMs, System.currentTimeMillis())))
                    }
                    assertEquals(expectedCount, reopened.openHelper.readableDatabase.query("SELECT COUNT(*) FROM repair_journal").use {
                        assertTrue(it.moveToFirst())
                        it.getInt(0)
                    })
                    Log.i(TAG, "FOREIGN_BURST_BATCH_REOPEN scenario=$scenario durable=$expectedCount replay_refused=true")
                } finally { reopened.close() }
                verifiedScenario = true
            } finally {
                db.close()
                if (verifiedScenario && !MediaBatchRuntime.busy.value) {
                    uris.forEach { uri ->
                        val cleaned = requireNotNull(resolver.call(fixture, "cleanup", uri.toString(), null))
                        assertEquals(1, cleaned.getInt("deleted"))
                    }
                    assertTrue(context.deleteDatabase(databaseName))
                    Log.i(TAG, "FOREIGN_BURST_BATCH_CLEANUP scenario=$scenario count=3")
                }
            }
        }
        verifyRepairStopMainActivity(RepairBatchKind.BURST)
        verifyBurstRepairMainActivity()
        Log.i(TAG, "FOREIGN_BURST_BATCH_PROBE subset=true all=true partial_stop=true real_consent=true bytes_dates_peers_preserved=true durable=true external_samsung=NOT_RUN")
    }

    /** Separate fresh synthetic UI fixture. Hold the existing queue lock
     * only after the real OS consent dialog is visible, to observe and click
     * Stop before the first item without racing the provider. The independent
     * user-stop batch case above covers an actual verified prefix. */
    private suspend fun verifyRepairStopMainActivity(kind: RepairBatchKind) {
        assertEquals(20, verifyRepairScreenCaptureContract())
        assertTrue(repairUiCapability(context))
        val date = kind == RepairBatchKind.DATE
        val created = requireNotNull(resolver.call(fixture, "createRepairFixtures",
            if (date) "reindex" else "burst", null))
        val uris = requireNotNull(created.getStringArrayList("uris")).map(Uri::parse)
        assertEquals(if (date) 2 else 3, uris.size)
        assertEquals(uris.size, uris.toSet().size)
        val reader = RepairInventoryReader(context)
        val before = uris.associateWith { requireNotNull(reader.snapshot(it)) }
        val metadata = uris.associateWith { reindexMetadata(it) }
        val photos = MediaCatalog(context).loadPhotos().filter { it.uri in uris }
        assertEquals(uris.toSet(), photos.map { it.uri }.toSet())
        val selected = photos.single { it.name == if (date) "date_probe.jpg" else "20200701_223000_001.jpg" }
        val db = AppDatabase.get(context)
        val dao = db.dao()
        val decisions = dao.decisionSnapshot()
        val journalBefore = uiJournalIds(db)
        assertFalse(dao.hasUnresolvedRepairJournal())
        assertTrue(uris.none(::granted))
        val scope = before.values.map { SortScope.folderKey(it.file.volume, it.file.folder) }.toSet()
        val pair = if (date) null else FolderPair(
            leftPath = "Pictures/SPCD24StopLeft_${System.nanoTime()}/",
            rightPath = "Pictures/SPCD24StopRight_${System.nanoTime()}/", name = "D24 Burst stop")
        val id = pair?.let { requireNotNull(dao.savePairWithOrder(it)) }
        val mode = id?.let { "pair:$it" }
        val prefs = context.getSharedPreferences("sort_scopes", Context.MODE_PRIVATE)
        if (mode != null) assertTrue(prefs.edit().putStringSet("$mode:folders", scope).commit())
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val stopTag = if (date) "dateRepairStop" else "burstRepairStop"
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                if (date) {
                    scenario.onActivity { activity ->
                        ViewModelProvider(activity)[OrganizerViewModel::class.java].dateRepairSession.changeAlbums(scope, false)
                    }
                    findVisibleListNode(device, "homeList", By.res("homeDateRepair"), "Date Repair").click()
                    uiTap(device, "dateRepairStart", "Scan dates")
                    findVisibleListNode(device, "dateRepairResults", By.res("dateRepairSelect:${selected.uri}").enabled(true),
                        "Select exact stale date for Stop").click()
                    findVisibleListNode(device, "dateRepairResults", By.res("dateRepairSelect:${selected.uri}").checked(true),
                        "Selected exact stale date for Stop")
                    uiTap(device, "dateRepairReview", "Review corrections")
                    uiTap(device, "dateRepairConfirmRefresh", "Refresh (1)")
                } else {
                    val group = burstGroups(photos).single()
                    openUnifiedCompareScope(device, scope)
                    startUnifiedCompare(device)
                    uiTap(device, "similarityCategory:BURST", "Burst shots (1)")
                    uiTap(device, "burstUngroupOpen:${group.id}", "Ungroup frames")
                    findVisibleListNode(device, "burstUngroupList", By.res("burstUngroupSelect:${selected.uri}").enabled(true),
                        "Select exact Burst frame for Stop").click()
                    findVisibleListNode(device, "burstUngroupList", By.res("burstUngroupSelect:${selected.uri}").checked(true),
                        "Selected exact Burst frame for Stop")
                    uiTap(device, "burstUngroupReview", "Review names")
                    uiTap(device, "burstUngroupConfirm", "Ungroup (1)")
                }
                // Do not take the lock before the coordinator has prepared
                // its request. That would block the actual native dialog.
                awaitUiWriteConsent(device, approve = true)
                MediaBatchRuntime.queueLock.withLock {
                    clickUiWriteConsent(device, approve = true)
                    awaitNativeAction(device, stopTag, "Stop after current", enabled = true, stableForMs = 300,
                        minTargetDp = 48)
                    scenario.onActivity { activity ->
                        val vm = ViewModelProvider(activity)[OrganizerViewModel::class.java]
                        val progress = requireNotNull(vm.repairProgress)
                        assertEquals(kind, progress.kind)
                        assertEquals(0, progress.verified)
                        assertEquals(1, progress.total)
                        vm.requestRepairStop("stale-attempt")
                        assertEquals(progress, vm.repairProgress)
                    }
                    // If the evidence transport fails, still perform the real
                    // Stop before releasing the queue lock. The capture failure
                    // remains fatal, never a successful native evidence marker.
                    val runningCapture = runCatching {
                        if (date) captureRepairScreen(device, "date-running")
                        else captureRepairScreen(device, "burst-running")
                    }
                    uiTap(device, stopTag, "Stop after current")
                    awaitNativeAction(device, stopTag, "Stopping after current", enabled = false, stableForMs = 300)
                    scenario.onActivity { activity ->
                        val progress = requireNotNull(ViewModelProvider(activity)[OrganizerViewModel::class.java].repairProgress)
                        assertTrue(progress.stopRequested)
                        assertEquals(0, progress.verified)
                    }
                    runningCapture.getOrThrow()
                    if (date) captureRepairScreen(device, "date-stop-requested")
                    else captureRepairScreen(device, "burst-stop-requested")
                }
                uiNode(device, if (date) "dateRepairRefreshOutcome" else "burstUngroupResult")
                scenario.onActivity { activity ->
                    val vm = ViewModelProvider(activity)[OrganizerViewModel::class.java]
                    assertNull(vm.repairProgress)
                    assertFalse(vm.repairUiBusy)
                    if (date) {
                        val outcome = requireNotNull(vm.dateRepairSession.refreshOutcome)
                        assertEquals(listOf(selected.uri), outcome.requested.map { it.uri })
                        assertTrue(outcome.results.isEmpty())
                        assertTrue(outcome.stoppedByUser)
                    } else {
                        val outcome = requireNotNull(vm.burstUngroupOutcome)
                        assertEquals(selected.name, outcome.items.single().name)
                        assertNull(outcome.items.single().result)
                        assertEquals("Burst ungroup stopped by request. 0 verified · 1 not attempted.",
                            outcome.summary)
                    }
                }
                assertTrue(granted(selected.uri))
                assertTrue((uris - selected.uri).none(::granted))
                assertFalse(MediaBatchRuntime.busy.value)
                assertFalse(dao.hasUnresolvedRepairJournal())
                assertEquals(journalBefore, uiJournalIds(db))
                assertEquals(decisions, dao.decisionSnapshot())
                for (uri in uris) {
                    assertEquals(before.getValue(uri), reader.snapshot(uri))
                    assertEquals(metadata.getValue(uri), reindexMetadata(uri))
                }
            }
            uris.forEach { uri -> assertEquals(1,
                requireNotNull(resolver.call(fixture, "cleanup", uri.toString(), null)).getInt("deleted")) }
        } finally {
            if (pair != null && id != null && mode != null) {
                dao.clearPairProgress(mode)
                dao.deletePair(pair.copy(id = id))
                prefs.edit().remove("$mode:folders").commit()
            }
        }
        Log.i(TAG, "FOREIGN_${kind.name}_STOP_UI actual_click=true stale_token_refused=true no_write=true no_journal=true exact=true")
    }

    /** Observe actual MainActivity navigation, exact UI decisions and native
     * consent. These run only on the disposable emulator with synthetic media.
     * The separate coordinator probes above still own partial-stop evidence. */
    private suspend fun verifyDateRepairMainActivity() {
        assertTrue("Date UI probe requires supported owner metadata", repairUiCapability(context))
        val pairs = List(2) {
            val result = requireNotNull(resolver.call(fixture, "createRepairFixtures", "reindex", null))
            requireNotNull(result.getStringArrayList("uris")).map(Uri::parse).also { assertEquals(2, it.size) }
        }
        val uris = pairs.flatten()
        assertEquals(4, uris.toSet().size)
        val reader = RepairInventoryReader(context)
        val before = uris.associateWith { requireNotNull(reader.snapshot(it)) }
        val metadata = uris.associateWith { reindexMetadata(it) }
        val selected = pairs.map { pair -> pair.single { before.getValue(it).file.name == "date_probe.jpg" } }.toSet()
        val peers = uris.toSet() - selected
        val target = Instant.parse("2020-07-01T22:30:00.125Z").toEpochMilli()
        val stale = Instant.parse("2021-07-01T22:30:00.125Z").toEpochMilli()
        assertEquals(2, selected.size)
        assertTrue(selected.all { before.getValue(it).file.captureMs == stale })
        assertTrue(peers.all { before.getValue(it).file.captureMs == target })
        val db = AppDatabase.get(context)
        val dao = db.dao()
        val decisions = dao.decisionSnapshot()
        val journalBefore = uiJournalIds(db)
        assertFalse(dao.hasUnresolvedRepairJournal())
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val scope = before.values.map { SortScope.folderKey(it.file.volume, it.file.folder) }.toSet()
        suspend fun unchanged() {
            assertEquals(journalBefore, uiJournalIds(db))
            assertEquals(decisions, dao.decisionSnapshot())
            for (uri in uris) {
                assertEquals(before.getValue(uri), reader.snapshot(uri))
                assertEquals(metadata.getValue(uri), reindexMetadata(uri))
                assertFalse(granted(uri))
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                ViewModelProvider(activity)[OrganizerViewModel::class.java].dateRepairSession.changeAlbums(scope, false)
            }
            // Exercise the real durable warning on the opt-in disposable
            // app DB, without a provider write or a new system grant. The
            // deliberately unresolved test record must not be closed by
            // explicit verification. Only the test fixture may remove it.
            findVisibleListNode(device, "homeList", By.res("homeDateRepair"), "Date Repair")
            val probeUri = selected.first()
            val photo = MediaCatalog(context).loadPhotos().single { it.uri == probeUri }
            val zone = ZoneId.systemDefault()
            val row = DateRepairReader(context).scan(listOf(photo), DateRepairScope(), zone,
                includeHistory = false) { _, _ -> }.rows.single()
            val probeReview = requireNotNull(RepairConsentCoordinator(context, dao,
                providerReindexEnabled = true).previewDate(row, zone))
            val fingerprint = requireNotNull(com.marios.swipephotocleaner.core.reindexEvidenceFingerprint(
                probeReview.plan, probeReview.snapshot.inventory, requireNotNull(probeReview.reindexMetadata).values))
            val probeEntry = RepairJournalEntry.prepared("ui-fence-" + java.util.UUID.randomUUID(),
                probeReview.plan, System.currentTimeMillis(), fingerprint).copy(stage = "UNRESOLVED")
            assertTrue(dao.insertRepairJournal(probeEntry) != -1L)
            try {
                scenario.onActivity { activity ->
                    ViewModelProvider(activity)[OrganizerViewModel::class.java].clearMessage()
                }
                // Startup may concurrently report the same durable fence;
                // dismiss only that transient message, not the persisted row.
                val deadline = android.os.SystemClock.uptimeMillis() + 30_000L
                while (!device.hasObject(By.res("repairRecoveryStatus")) &&
                    android.os.SystemClock.uptimeMillis() < deadline) {
                    scenario.onActivity { activity ->
                        ViewModelProvider(activity)[OrganizerViewModel::class.java].clearMessage()
                    }
                    delay(150)
                }
                uiNode(device, "repairRecoveryStatus")
                uiTap(device, "repairRecoveryVerify", "Verify repair")
                requireNotNull(device.wait(Until.findObject(By.text(
                    "Previous photo repair remains unresolved. No new file changes requested.")), 30_000))
                assertEquals(probeEntry, dao.repairJournalFor(probeEntry.operationId))
                assertEquals(decisions, dao.decisionSnapshot())
                assertEquals(journalBefore + probeEntry.operationId, uiJournalIds(db))
                for (uri in uris) {
                    assertEquals(before.getValue(uri), reader.snapshot(uri))
                    assertEquals(metadata.getValue(uri), reindexMetadata(uri))
                    assertFalse(granted(uri))
                }
                scenario.onActivity { activity ->
                    ViewModelProvider(activity)[OrganizerViewModel::class.java].clearMessage()
                }
                uiNode(device, "repairRecoveryStatus")

                // Date remains readable while an unrelated repair is fenced.
                findVisibleListNode(device, "homeList", By.res("homeDateRepair"), "Date Repair").click()
                uiTap(device, "dateRepairStart", "Scan dates")
                val otherDate = selected.single { it != probeUri }
                findVisibleListNode(device, "dateRepairResults", By.res("dateRepairSelect:$otherDate").enabled(true),
                    "Unrelated date proposal").click()
                findVisibleListNode(device, "dateRepairResults", By.res("dateRepairSelect:$otherDate").checked(true),
                    "Selected unrelated date proposal")
                uiTap(device, "dateRepairReview", "Review corrections")
                uiNode(device, "dateRepairRecoveryBlocked")
                assertFalse(device.hasObject(By.res("dateRepairConfirmRefresh")))
                captureRepairScreen(device, "date-recovery-blocked")
                uiTap(device, "dateRepairCloseReview", "Close")
                assertEquals(probeEntry, dao.repairJournalFor(probeEntry.operationId))
                assertEquals(journalBefore + probeEntry.operationId, uiJournalIds(db))
                assertEquals(decisions, dao.decisionSnapshot())
                device.pressBack()
                findVisibleListNode(device, "homeList", By.res("homeDateRepair"), "Date Repair")
                scenario.onActivity { activity ->
                    ViewModelProvider(activity)[OrganizerViewModel::class.java].dateRepairSession.resetScan()
                }

                // The global physical fence must be visible in actual Review,
                // but an unrelated exact local decision must remain editable.
                val otherUri = peers.first()
                val other = MediaCatalog(context).loadPhotos().single { it.uri == otherUri }
                assertTrue(other.hasQueueIdentity())
                val uri = otherUri.toString()
                assertNull(dao.pendingFor(uri))
                assertNull(dao.activeEventFor(uri))
                db.openHelper.readableDatabase.query(
                    "SELECT COUNT(*) FROM decision_events WHERE photoUri = ?", arrayOf(uri)).use {
                    assertTrue(it.moveToFirst())
                    assertEquals(0, it.getInt(0))
                }
                val item = PendingDecision(uri, null, "trash", other.path, other.volume,
                    other.name, other.captureMs, other.modifiedMs, other.size,
                    sourceGeneration = other.generation?.takeIf { it > 0L },
                    sourceVersion = other.databaseVersion, sourceAddedGeneration = other.addedGeneration)
                val event = DecisionEvent(photoUri = uri, identity = other.decisionIdentity(), action = "trash",
                    expectedQueue = item.decisionFingerprint(), modeKey = null,
                    previousCaptureMs = null, previousId = null, previousVolume = null,
                    expectedCaptureMs = null, expectedId = null, expectedVolume = null, createdAt = item.queuedAt)
                try {
                    assertTrue(dao.recordDecision(event, item))
                    val queuedEvent = requireNotNull(dao.activeEventFor(uri))
                    uiTap(device, "homeAllPending", "Review all pending")
                    uiNode(device, "repairRecoveryStatus")
                    uiTap(device, "reviewSelectionToggle", "Select")
                    findVisibleListNode(device, "reviewGrid", By.res("reviewTile:$uri"),
                        "Exact unrelated pending photo").click()
                    requireNotNull(device.wait(Until.findObject(By.text("1 selected")), 30_000))
                    awaitNativeAction(device, "reviewExecute:trash", "Move to trash (1)",
                        enabled = false, stableForMs = 300)
                    assertEquals(item, dao.pendingFor(uri))
                    assertEquals(probeEntry, dao.repairJournalFor(probeEntry.operationId))
                    uiTap(device, "reviewMoreActions", "More selection actions")
                    uiTap(device, "reviewUndoDecision", "Undo decision")
                    withTimeout(30_000) {
                        while (dao.pendingFor(uri) != null) delay(100)
                    }
                    val correction = requireNotNull(dao.activeEventFor(uri))
                    assertEquals("remove", correction.action)
                    assertEquals(other.decisionIdentity(), correction.identity)
                    val predecessor = requireNotNull(dao.predecessorFor(correction.id))
                    assertEquals(queuedEvent.id, predecessor.priorEventId)
                    assertEquals(item, predecessor.priorQueue)
                    assertEquals(probeEntry, dao.repairJournalFor(probeEntry.operationId))
                    assertEquals(journalBefore + probeEntry.operationId, uiJournalIds(db))
                    for (candidate in uris) {
                        assertEquals(before.getValue(candidate), reader.snapshot(candidate))
                        assertEquals(metadata.getValue(candidate), reindexMetadata(candidate))
                        assertFalse(granted(candidate))
                    }
                    device.pressBack()
                    findVisibleListNode(device, "homeList", By.res("homeDateRepair"), "Date Repair")
                } finally {
                    // Only the fresh synthetic peer, proven to have no prior
                    // decision history, may be cleaned up by this test.
                    db.withTransaction {
                        val sql = db.openHelper.writableDatabase
                        sql.execSQL("DELETE FROM decision_predecessors WHERE eventId IN " +
                            "(SELECT id FROM decision_events WHERE photoUri = ?)", arrayOf(uri))
                        sql.execSQL("DELETE FROM pending_decisions WHERE photoUri = ?", arrayOf(uri))
                        sql.execSQL("DELETE FROM decision_events WHERE photoUri = ?", arrayOf(uri))
                    }
                }
                assertEquals(decisions, dao.decisionSnapshot())
            } finally {
                // Raw test SQL must be enclosed in Room's transaction so the
                // live invalidation observer sees removal of the fixture.
                db.withTransaction {
                    db.openHelper.writableDatabase.execSQL("DELETE FROM repair_journal WHERE operationId = ?",
                        arrayOf(probeEntry.operationId))
                }
            }
            lateinit var recoveryVm: OrganizerViewModel
            scenario.onActivity { recoveryVm = ViewModelProvider(it)[OrganizerViewModel::class.java] }
            withTimeout(30_000) { recoveryVm.repairRecoveryPending.first { it == false } }
            assertTrue(device.wait(Until.gone(By.res("repairRecoveryStatus")), 30_000))
            unchanged()
            findVisibleListNode(device, "homeList", By.res("homeDateRepair"), "Date Repair").click()
            uiNode(device, "dateRepairScreen")
            fun selectAndReview(capture: Boolean = false) {
                uiTap(device, "dateRepairStart", "Scan dates")
                for (uri in selected) {
                    val choice = findVisibleListNode(device, "dateRepairResults",
                        By.res("dateRepairSelect:$uri").enabled(true), "Select exact stale date")
                    assertFalse(choice.isChecked)
                    choice.click()
                    findVisibleListNode(device, "dateRepairResults",
                        By.res("dateRepairSelect:$uri").checked(true), "Selected exact stale date")
                }
                scenario.onActivity { activity ->
                    val approval = requireNotNull(ViewModelProvider(activity)[OrganizerViewModel::class.java].dateRepairSession.approval())
                    assertEquals(selected, approval.rows.map { it.photo.uri }.toSet())
                    // Detached synthetic state only, no provider/grant/journal
                    // calls. Exercise actual session narrowing and receipt-
                    // filtered draft restore for a batch exceeding 50.
                    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate)
                    val draftSession = com.marios.swipephotocleaner.ui.DateRepairSession(context, scope)
                    try {
                        val template = approval.rows.first()
                        fun sample(i: Int, extension: String = "jpg", mime: String = "image/jpeg",
                            volume: String = template.photo.volume): DateRepairRow {
                            val id = 100_000L + i
                            return template.copy(photo = template.photo.copy(id = id,
                                uri = Uri.parse("content://media/$volume/images/media/$id"),
                                name = "draft_$i.$extension", volume = volume), providerMime = mime)
                        }
                        val refreshable = List(52) { sample(it) }
                        val previewOnly = listOf(sample(52, "heic", "image/heic"),
                            sample(53, "png", "image/png"), sample(54, "dng", "image/x-adobe-dng"),
                            sample(55, "jpg", "image/heic"), sample(56, volume = "synthetic_sd"))
                        val manual = sample(57).copy(evidence = emptyList(),
                            assessment = com.marios.swipephotocleaner.core.DateRepairAssessment(
                                com.marios.swipephotocleaner.core.DateRepairCategory.UNVERIFIED,
                                com.marios.swipephotocleaner.core.DateRepairReason.NO_RELIABLE_ORIGINAL))
                        val rows = refreshable + previewOnly + manual
                        val scan = DateRepairScan(rows, 0, 0, approval.scan.zone)
                        val key = approval.input.copy(photos = rows.mapTo(HashSet()) { it.photo },
                            dateScope = DateRepairScope())
                        // Exact scope comparison: a new selected-album row
                        // invalidates preparation, another album does not.
                        val sameAlbum = SortScope(folders = setOf(SortScope.folderKey(
                            template.photo.volume, template.photo.path)))
                        val scopedPhotos = key.photos.filter { sameAlbum.containsFolder(it.volume, it.path) }
                        val scopedKey = key.copy(photos = scopedPhotos.toSet())
                        assertTrue(scopedKey.matchesCurrentDateScope(sameAlbum, scopedPhotos))
                        val added = sample(58).photo
                        assertFalse(scopedKey.matchesCurrentDateScope(sameAlbum, scopedPhotos + added))
                        assertTrue(scopedKey.matchesCurrentDateScope(sameAlbum, scopedPhotos + added.copy(path = "Pictures/OutsideD26/")))
                        assertFalse(scopedKey.matchesCurrentDateScope(sameAlbum, scopedPhotos.drop(1)))
                        assertFalse(scopedKey.matchesCurrentDateScope(sameAlbum, scopedPhotos + scopedPhotos.first()))
                        val exactDay = java.time.Instant.ofEpochMilli(requireNotNull(template.effectiveMs))
                            .atZone(approval.scan.zone).toLocalDate()
                        val dayKey = scopedKey.copy(dateScope = DateRepairScope(exactDay, exactDay))
                        assertTrue(dayKey.matchesCurrentDateScope(sameAlbum, scopedPhotos + added.copy(
                            captureMs = exactDay.minusDays(1).atStartOfDay(approval.scan.zone).toInstant().toEpochMilli())))
                        draftSession.scan.start(scope, key, 0 to 0) { scan }
                        assertSame(scan, draftSession.scan.result)
                        draftSession.selectCorrections(rows, scan)
                        draftSession.toggleCorrection(manual, true, scan)
                        previewOnly.forEach { draftSession.toggleCorrection(it, true, scan) }
                        assertEquals(refreshable.map { it.photo }.toSet(), draftSession.selected)
                        assertNull(draftSession.approval())
                        assertTrue(draftSession.keepFirstRefreshBatch(scan, refreshable))
                        assertEquals(refreshable.takeLast(2).map { it.photo }.toSet(), draftSession.deferredSelection)
                        val narrowed = requireNotNull(draftSession.approval())
                        assertEquals(refreshable.take(50), narrowed.rows)
                        assertTrue(draftSession.beginRefresh(narrowed))
                        assertNull(draftSession.approval())
                        val partial = com.marios.swipephotocleaner.ui.DateRefreshOutcome(narrowed.rows.map { it.photo })
                            .withBatchResult(RepairDateBatchResult(narrowed.rows.mapIndexed { i, row ->
                                RepairDateReceipt(row.photo.uri.toString(), when (i) {
                                    0 -> RepairExecutionResult.VERIFIED
                                    1 -> RepairExecutionResult.REFUSED
                                    else -> null
                                })
                            }, RepairDateBatchStop.ITEM_STOPPED))
                        draftSession.finishRefresh(partial)
                        assertEquals(refreshable.size - 2, draftSession.remainingDraftCount)
                        assertTrue(draftSession.requestPostRefreshRescan(partial, 5))
                        assertNull(draftSession.approval())
                        val draft = requireNotNull(draftSession.rescanRequest)
                        assertFalse(draft.ready(key, 5))
                        assertTrue(draft.ready(key, 6))
                        val fresh = scan.copy(rows = rows.mapIndexed { i, row ->
                            if (i == 2) row.copy(indexProtected = true) else row
                        })
                        val restored = draft.restore(fresh)
                        assertEquals(refreshable.size - 3, restored.kept)
                        assertEquals(1, restored.dropped)
                        assertTrue(restored.selected.containsAll(refreshable.takeLast(2).map { it.photo }))
                        assertTrue(restored.selected.none { it in previewOnly.map { row -> row.photo } || it == manual.photo })
                        assertTrue(restored.selected.none { it in refreshable.take(3).map { row -> row.photo } })
                    } finally {
                        draftSession.resetScan()
                        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
                    }
                }
                if (capture) captureRepairScreen(device, "date-selected")
                uiTap(device, "dateRepairReview", "Review corrections")
                uiNode(device, "dateRepairReviewDialog")
                awaitNativeAction(device, "dateRepairConfirmRefresh", "Refresh (2)", enabled = true, stableForMs = 300)
                if (capture) captureRepairScreen(device, "date-review")
            }
            selectAndReview(capture = true)
            // Recreate with a visible but unsubmitted review. The read-only
            // selection may survive, never the confirmation or a native grant.
            scenario.recreate()
            uiNode(device, "dateRepairScreen")
            awaitNativeAction(device, "dateRepairReview", "Review corrections", enabled = true, stableForMs = 300)
            assertFalse(device.hasObject(By.res("dateRepairConfirmRefresh")))
            assertFalse(device.hasObject(By.res("dateRepairReviewDialog")))
            unchanged()
            uiTap(device, "dateRepairReview", "Review corrections")
            uiTap(device, "dateRepairConfirmRefresh", "Refresh (2)")
            clickUiWriteConsent(device, approve = false, captureLabel = "date-consent")
            uiNode(device, "dateRepairRefreshOutcome")
            scenario.onActivity { activity ->
                val vm = ViewModelProvider(activity)[OrganizerViewModel::class.java]
                val outcome = requireNotNull(vm.dateRepairSession.refreshOutcome)
                assertFalse(vm.repairUiBusy)
                assertEquals(selected, outcome.requested.map { it.uri }.toSet())
                assertEquals(0, outcome.checked)
                assertEquals(RepairDateBatchStop.CONSENT_DENIED_OR_CANCELLED, outcome.terminalStop)
                assertEquals("0 verified · 2 not attempted", outcome.summary)
                val staleReceipts = RepairDateBatchResult(outcome.requested.reversed().map {
                    RepairDateReceipt(it.uri.toString(), RepairExecutionResult.VERIFIED)
                }, RepairDateBatchStop.COMPLETE)
                val rejected = outcome.withBatchResult(staleReceipts)
                assertEquals(RepairDateBatchStop.RECEIPT_MISMATCH, rejected.terminalStop)
                assertEquals(0, rejected.verified)
                assertEquals("0 verified · 0 not attempted · 2 unverified", rejected.summary)
                assertNull(vm.dateRepairSession.approval())
            }
            unchanged()
            val deniedFeedback = "Date repair permission denied or cancelled. 0 verified · 2 not attempted."
            awaitRepairFeedback(scenario, deniedFeedback, present = true)
            captureRepairScreen(device, "date-denied")
            uiTap(device, "dateRepairReturnToScan", "Rescan remaining")
            uiNode(device, "dateRepairResults")
            scenario.onActivity { activity ->
                val session = ViewModelProvider(activity)[OrganizerViewModel::class.java].dateRepairSession
                assertEquals(selected, session.selected.map { it.uri }.toSet())
                assertEquals(2, session.rescanRestored?.kept)
                assertEquals(0, session.rescanRestored?.dropped)
                assertNull(session.refreshOutcome)
            }
            assertFalse(device.hasObject(By.res("dateRepairConfirmRefresh")))
            assertFalse(device.hasObject(By.res("dateRepairReviewDialog")))
            unchanged()
            uiTap(device, "dateRepairReview", "Review corrections")
            uiTap(device, "dateRepairConfirmRefresh", "Refresh (2)")
            clickUiWriteConsent(device, approve = true)
            uiNode(device, "dateRepairRefreshOutcome")
            scenario.onActivity { activity ->
                val vm = ViewModelProvider(activity)[OrganizerViewModel::class.java]
                val outcome = requireNotNull(vm.dateRepairSession.refreshOutcome)
                assertFalse(vm.repairUiBusy)
                assertEquals(selected, outcome.requested.map { it.uri }.toSet())
                val details = "Date repair stop=${outcome.terminalStop} results=" +
                    outcome.requested.joinToString(",") { outcome.results[it]?.name ?: "NOT_ATTEMPTED" } +
                    " summary=${outcome.summary}"
                assertEquals(details, 2, outcome.verified)
                assertNull(vm.dateRepairSession.approval())
            }
            assertTrue(selected.all(::granted))
            assertTrue(peers.none(::granted))
            awaitRepairFeedback(scenario, deniedFeedback, present = false)
            captureRepairScreen(device, "date-verified")

            // A successful repair consumes the old approval, not merely its
            // dialog. Re-scan through the real screen using fresh catalog
            // identities; repaired and already-correct peers must now agree.
            uiTap(device, "dateRepairReturnToScan", "Rescan dates")
            uiNode(device, "dateRepairResults")
            lateinit var rescanned: DateRepairScan
            scenario.onActivity { activity ->
                val session = ViewModelProvider(activity)[OrganizerViewModel::class.java].dateRepairSession
                rescanned = requireNotNull(session.scan.result)
                assertEquals(uris.toSet(), rescanned.rows.map { it.photo.uri }.toSet())
                assertEquals(uris.size, rescanned.rows.size)
                assertTrue(rescanned.rows.all {
                    it.photo.captureMs == target && it.status == DateMetadataStatus.READ &&
                        it.assessment?.category == com.marios.swipephotocleaner.core.DateRepairCategory.UNCHANGED
                })
                assertTrue(session.selected.isEmpty())
                assertNull(session.approval())
                assertNull(session.refreshOutcome)
            }
            requireNotNull(device.wait(Until.findObject(By.res("dateRepairEmpty").text("No date corrections needed.")), 30_000))
            assertTrue(uris.none { device.hasObject(By.res("dateRepairRow:$it")) })
            awaitNativeAction(device, "dateRepairReview", "Review corrections", enabled = false, stableForMs = 300)
            captureRepairScreen(device, "date-rescanned")
            // Independent Compare navigation must not resurrect a consumed
            // repair or discard the fresh read-only Date snapshot.
            device.pressBack()
            findVisibleListNode(device, "homeList", By.res("homeCompare"), "Home Compare photos").click()
            uiNode(device, "galleryCompare")
            device.pressBack()
            findVisibleListNode(device, "homeList", By.res("homeDateRepair"), "Date Repair").click()
            uiNode(device, "dateRepairResults")
            scenario.onActivity { activity ->
                val session = ViewModelProvider(activity)[OrganizerViewModel::class.java].dateRepairSession
                assertTrue(rescanned === session.scan.result)
                assertTrue(session.selected.isEmpty())
                assertNull(session.approval())
                assertNull(session.refreshOutcome)
            }
            assertFalse(device.hasObject(By.res("dateRepairConfirmRefresh")))
            assertEquals(decisions, dao.decisionSnapshot())
            assertEquals(2, (uiJournalIds(db) - journalBefore).size)
        }
        // A new Activity/ViewModel must reconstruct the actual dates from
        // fresh provider rows, not a retained successful repair preview.
        ActivityScenario.launch(MainActivity::class.java).use { relaunched ->
            relaunched.onActivity { activity ->
                val session = ViewModelProvider(activity)[OrganizerViewModel::class.java].dateRepairSession
                assertNull(session.scan.result)
                assertNull(session.refreshOutcome)
                session.changeAlbums(scope, false)
            }
            findVisibleListNode(device, "homeList", By.res("homeDateRepair"), "Relaunch Date Repair").click()
            uiTap(device, "dateRepairStart", "Scan dates")
            uiNode(device, "dateRepairResults")
            relaunched.onActivity { activity ->
                val session = ViewModelProvider(activity)[OrganizerViewModel::class.java].dateRepairSession
                val rows = requireNotNull(session.scan.result).rows
                assertEquals(uris.toSet(), rows.map { it.photo.uri }.toSet())
                assertEquals(uris.size, rows.size)
                assertTrue(rows.all { it.photo.captureMs == target && it.effectiveMs == target &&
                    it.status == DateMetadataStatus.READ &&
                    it.assessment?.category == com.marios.swipephotocleaner.core.DateRepairCategory.UNCHANGED })
                assertTrue(session.selected.isEmpty())
                assertNull(session.approval())
                assertNull(session.refreshOutcome)
            }
            requireNotNull(device.wait(Until.findObject(By.res("dateRepairEmpty").text("No date corrections needed.")), 30_000))
            assertTrue(uris.none { device.hasObject(By.res("dateRepairRow:$it")) })
            awaitNativeAction(device, "dateRepairReview", "Review corrections", enabled = false, stableForMs = 300)
            assertFalse(device.hasObject(By.res("dateRepairConfirmRefresh")))
        }
        for (uri in uris) {
            val actual = requireNotNull(reader.snapshot(uri))
            val old = before.getValue(uri)
            if (uri in selected) {
                assertEquals(target, actual.file.captureMs)
                assertTrue(actual.file.generation >= old.file.generation)
                assertEquals(old, actual.copy(file = actual.file.copy(
                    captureMs = old.file.captureMs, generation = old.file.generation)))
            } else assertEquals(old, actual)
            assertEquals(metadata.getValue(uri), reindexMetadata(uri))
        }
        assertEquals(decisions, dao.decisionSnapshot())
        assertFalse(dao.hasUnresolvedRepairJournal())
        val terminals = (uiJournalIds(db) - journalBefore).map { requireNotNull(dao.repairJournalFor(it)) }
        assertEquals(2, terminals.size)
        assertEquals(selected.map(Uri::toString).toSet(), terminals.map { it.photoUri }.toSet())
        assertTrue(terminals.all { it.stage == "VERIFIED" })
        verifyHistoryReceipts(dao, terminals, "DATE")
        assertFalse(MediaBatchRuntime.busy.value)
        uris.forEach { uri -> assertEquals(1, requireNotNull(resolver.call(fixture, "cleanup", uri.toString(), null)).getInt("deleted")) }
        Log.i(TAG, "FOREIGN_DATE_MAIN_UI recreate_review=true denial_unchanged=true explicit_rescan=true selected_verified=2 peers_unchanged=2 journal_verified=2 recovery_gate=true unrelated_review_undo=true post_repair_rescan=true cross_route_retained=true relaunch_actual_dates=true")
    }

    private suspend fun verifyBurstRepairMainActivity() {
        assertTrue("Burst UI probe requires supported owner metadata", repairUiCapability(context))
        val created = requireNotNull(resolver.call(fixture, "createRepairFixtures", "burst", null))
        val uris = requireNotNull(created.getStringArrayList("uris")).map(Uri::parse)
        assertEquals(3, uris.toSet().size)
        val photos = MediaCatalog(context).loadPhotos().filter { it.uri in uris }
        assertEquals(uris.toSet(), photos.map { it.uri }.toSet())
        val group = burstGroups(photos).single()
        val selected = group.photos.single { it.name == "20200701_223000_001.jpg" }
        assertEquals(2, group.photos.size)
        val reader = RepairEvidenceReader(context)
        val before = uris.associateWith { requireNotNull(reader.read(it)) }
        val metadata = uris.associateWith { reindexMetadata(it) }
        val db = AppDatabase.get(context)
        val dao = db.dao()
        val decisions = dao.decisionSnapshot()
        val journalBefore = uiJournalIds(db)
        assertFalse(dao.hasUnresolvedRepairJournal())
        val review = requireNotNull(RepairConsentCoordinator(context, dao).previewBurstBatch(listOf(selected)))
        val plan = review.batch.steps.single().plan
        val target = requireNotNull(plan.targetName)
        assertEquals("20200701_223000_001_saved_2.jpg", target)
        val pair = FolderPair(leftPath = "Pictures/SPCD24UiLeft_${System.nanoTime()}/",
            rightPath = "Pictures/SPCD24UiRight_${System.nanoTime()}/", name = "D24 Burst UI")
        val id = requireNotNull(dao.savePairWithOrder(pair))
        val prefs = context.getSharedPreferences("sort_scopes", Context.MODE_PRIVATE)
        val mode = "pair:$id"
        assertTrue(prefs.edit().putStringSet("$mode:folders",
            setOf(SortScope.folderKey(selected.volume, selected.path))).commit())
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        suspend fun unchanged() {
            assertEquals(journalBefore, uiJournalIds(db))
            assertEquals(decisions, dao.decisionSnapshot())
            for (uri in uris) {
                assertEquals(before.getValue(uri), reader.read(uri))
                assertEquals(metadata.getValue(uri), reindexMetadata(uri))
                assertFalse(granted(uri))
            }
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                openUnifiedCompareScope(device, setOf(SortScope.folderKey(selected.volume, selected.path)))
                startUnifiedCompare(device)
                fun revealBurstAction(tag: String) {
                    // Refresh the actual native tree before searching a possibly
                    // replaced category subtree. Do not retry the category click
                    // or rescan invalidated results to manufacture success.
                    freshNativeRoot(InstrumentationRegistry.getInstrumentation().uiAutomation)?.recycle()
                    findVisibleListNode(device, "similarityResultsList", By.res(tag), tag) {
                        val window = nativeWindowEvidence("galleryCompare", "similarity", "comparison",
                            "burstUngroup")
                        val scanState = runCatching {
                            var observed = "activity unavailable"
                            scenario.onActivity { activity ->
                                val session = ViewModelProvider(activity)[OrganizerViewModel::class.java].compareSession
                                val scan = session.combined
                                val result = scan.result
                                observed = "category=${session.category}, generation=${scan.attemptGeneration}, " +
                                    "input=${scan.input != null}, result=${result != null}, " +
                                    "progress=${scan.progress?.stage}, failed=${scan.failed}, cancelled=${scan.cancelled}, " +
                                    "burst=${result?.burst?.completion}, groups=${result?.burst?.groups?.size}, " +
                                    "expectedGroup=${result?.burst?.groups?.any { it.id == group.id }}"
                            }
                            observed
                        }.getOrElse { "state unavailable: ${it.javaClass.simpleName}" }
                        "$window; $scanState"
                    }
                }
                fun openReview(capture: Boolean = false) {
                    startUnifiedCompare(device)
                    uiTap(device, "similarityCategory:BURST", "Burst shots (1)")
                    revealBurstAction("burstUngroupOpen:${group.id}")
                    uiTap(device, "burstUngroupOpen:${group.id}", "Ungroup frames")
                    uiNode(device, "burstUngroupDialog")
                    val choice = findVisibleListNode(device, "burstUngroupList",
                        By.res("burstUngroupSelect:${selected.uri}").enabled(true), "Select exact Burst frame")
                    assertFalse(choice.isChecked)
                    choice.click()
                    findVisibleListNode(device, "burstUngroupList",
                        By.res("burstUngroupSelect:${selected.uri}").checked(true), "Selected exact Burst frame")
                    requireNotNull(device.wait(Until.findObject(By.text("1 selected · 1 left unchanged")), 30_000))
                    if (capture) captureRepairScreen(device, "burst-selected")
                    uiTap(device, "burstUngroupReview", "Review names")
                    awaitNativeAction(device, "burstUngroupConfirm", "Ungroup (1)", enabled = true, stableForMs = 300)
                    requireNotNull(device.wait(Until.findObject(By.text("New name: $target")), 30_000))
                    if (capture) captureRepairScreen(device, "burst-review")
                }
                openReview(capture = true)
                // Cancel the read-only filename review; never dispatch native
                // consent or retain a prepared selection after closing it.
                device.pressBack()
                uiNode(device, "similarityResults")
                assertFalse(device.hasObject(By.res("burstUngroupConfirm")))
                unchanged()
                val blockedEntry = RepairJournalEntry.prepared("burst-ui-fence-" + java.util.UUID.randomUUID(),
                    plan, System.currentTimeMillis()).copy(stage = "UNRESOLVED")
                assertTrue(dao.insertRepairJournal(blockedEntry) != -1L)
                lateinit var burstVm: OrganizerViewModel
                scenario.onActivity { burstVm = ViewModelProvider(it)[OrganizerViewModel::class.java] }
                try {
                    withTimeout(30_000) { burstVm.repairRecoveryPending.first { it == true } }
                    uiNode(device, "burstUngroupRecoveryBlocked")
                    revealBurstAction("burstUngroupOpen:${group.id}")
                    awaitNativeAction(device, "burstUngroupOpen:${group.id}", "Ungroup frames",
                        enabled = false, stableForMs = 300)
                    revealBurstAction("similarityCompare:${group.id}")
                    awaitNativeAction(device, "similarityCompare:${group.id}", "Compare A/B",
                        enabled = true, stableForMs = 300)
                    assertFalse(device.hasObject(By.res("burstUngroupConfirm")))
                    captureRepairScreen(device, "burst-recovery-blocked")
                    assertEquals(blockedEntry, dao.repairJournalFor(blockedEntry.operationId))
                    assertEquals(journalBefore + blockedEntry.operationId, uiJournalIds(db))
                    assertEquals(decisions, dao.decisionSnapshot())
                    for (uri in uris) {
                        assertEquals(before.getValue(uri), reader.read(uri))
                        assertEquals(metadata.getValue(uri), reindexMetadata(uri))
                        assertFalse(granted(uri))
                    }
                } finally {
                    db.withTransaction {
                        db.openHelper.writableDatabase.execSQL("DELETE FROM repair_journal WHERE operationId = ?",
                            arrayOf(blockedEntry.operationId))
                    }
                }
                withTimeout(30_000) { burstVm.repairRecoveryPending.first { it == false } }
                unchanged()
                revealBurstAction("burstUngroupOpen:${group.id}")
                uiTap(device, "burstUngroupOpen:${group.id}", "Ungroup frames")
                uiNode(device, "burstUngroupDialog")
                val fresh = findVisibleListNode(device, "burstUngroupList",
                    By.res("burstUngroupSelect:${selected.uri}").enabled(true), "Fresh Burst selection")
                assertFalse(fresh.isChecked)
                fresh.click()
                findVisibleListNode(device, "burstUngroupList",
                    By.res("burstUngroupSelect:${selected.uri}").checked(true), "Selected fresh Burst frame")
                uiTap(device, "burstUngroupReview", "Review names")
                uiTap(device, "burstUngroupConfirm", "Ungroup (1)")
                clickUiWriteConsent(device, approve = false, captureLabel = "burst-consent")
                uiNode(device, "burstUngroupResult")
                scenario.onActivity { activity ->
                    val vm = ViewModelProvider(activity)[OrganizerViewModel::class.java]
                    val outcome = requireNotNull(vm.burstUngroupOutcome)
                    assertFalse(vm.repairUiBusy)
                    assertEquals(selected.name, outcome.items.single().name)
                    assertNull(outcome.items.single().result)
                    assertEquals("Burst ungroup permission denied or cancelled. 0 verified · 1 not attempted.",
                        outcome.summary)
                }
                unchanged()
                val deniedFeedback = "Burst ungroup permission denied or cancelled. 0 verified · 1 not attempted."
                awaitRepairFeedback(scenario, deniedFeedback, present = true)
                captureRepairScreen(device, "burst-denied")
                uiTap(device, "burstUngroupDone", "Done")
                openReview()
                uiTap(device, "burstUngroupConfirm", "Ungroup (1)")
                clickUiWriteConsent(device, approve = true)
                uiNode(device, "burstUngroupResult")
                scenario.onActivity { activity ->
                    val vm = ViewModelProvider(activity)[OrganizerViewModel::class.java]
                    val outcome = requireNotNull(vm.burstUngroupOutcome)
                    assertFalse(vm.repairUiBusy)
                    assertEquals(selected.name, outcome.items.single().name)
                    assertEquals(target, outcome.items.single().proposedName)
                    assertEquals(RepairExecutionResult.VERIFIED, outcome.items.single().result)
                }
                assertTrue(granted(selected.uri))
                assertTrue((uris - selected.uri).none(::granted))
                awaitRepairFeedback(scenario, deniedFeedback, present = false)
                captureRepairScreen(device, "burst-verified")

                // Re-enter the actual Sort similarity workflow on a fresh
                // catalog. The selected frame is no longer a burst filename;
                // the one remaining ordinal must not form a phantom group.
                uiTap(device, "burstUngroupDone", "Done")
                startUnifiedCompare(device, requireExplicitStart = true)
                uiTap(device, "similarityCategory:BURST", "Burst shots (0)")
                requireNotNull(device.wait(Until.findObject(By.text(
                    "No recognized burst sequences found.")), 30_000))
                assertFalse(device.hasObject(By.res("similarityGroup:${group.id}")))
                assertFalse(device.hasObject(By.res("burstUngroupOpen:${group.id}")))
                captureRepairScreen(device, "burst-rescanned")
                assertEquals(decisions, dao.decisionSnapshot())
                assertEquals(1, (uiJournalIds(db) - journalBefore).size)
            }
            // Fresh Activity/ViewModel and saved source scope: the ordinary
            // deck must expose all three actual items as separate cards.
            ActivityScenario.launch(MainActivity::class.java).use { relaunched ->
                relaunched.onActivity { activity ->
                    assertNull(ViewModelProvider(activity)[OrganizerViewModel::class.java].burstUngroupOutcome)
                }
                findVisibleListNode(device, "homeList", By.res("pairSort:$id"), "Relaunch Burst sorting").click()
                requireNotNull(device.wait(Until.findObject(By.textStartsWith("3 remaining ·")), 30_000))
                requireNotNull(device.wait(Until.findObject(By.desc("Local decisions").enabled(true)), 30_000)).click()
                uiTap(device, "sortBrowseAlbum", "Browse album")
                uiNode(device, "sortBrowseGrid")
                requireNotNull(device.wait(Until.findObject(By.text("3 cards · Newest first")), 30_000))
                for (uri in uris) {
                    val name = if (uri == selected.uri) target else before.getValue(uri).name
                    awaitNativeAction(device, "sortBrowseTile:$uri", name, enabled = true, stableForMs = 300)
                }
                assertFalse(device.hasObject(By.text("2 photos")))
                uiTap(device, "sortBrowseTile:${selected.uri}", target)
                requireNotNull(device.wait(Until.findObject(By.res("sortPhoto:${selected.uri}").enabled(true)), 30_000))
                // Reopen the album at the newly saved cursor and check the
                // actual selected-card accessibility state, not just its URI.
                requireNotNull(device.wait(Until.findObject(By.desc("Local decisions").enabled(true)), 30_000)).click()
                uiTap(device, "sortBrowseAlbum", "Browse album")
                uiNode(device, "sortBrowseGrid")
                awaitNativeAction(device, "sortBrowseTile:${selected.uri}", target, enabled = true,
                    stableForMs = 300, expectedState = "Current card", minTargetDp = 48)
                device.pressBack()
                requireNotNull(device.wait(Until.findObject(By.res("sortPhoto:${selected.uri}").enabled(true)), 30_000))
                assertEquals(decisions, dao.decisionSnapshot())
                assertEquals(1, (uiJournalIds(db) - journalBefore).size)
            }
            for (uri in uris) {
                val actual = requireNotNull(reader.read(uri))
                val oldMetadata = metadata.getValue(uri)
                val newMetadata = reindexMetadata(uri)
                if (uri == selected.uri) {
                    assertEquals(RepairObservation.INTENDED_STATE_OBSERVED, observeRepair(plan, actual, false))
                    assertEquals(target, newMetadata[MediaStore.MediaColumns.DISPLAY_NAME])
                    val oldTitle = oldMetadata[MediaStore.MediaColumns.TITLE]
                    val newTitle = newMetadata[MediaStore.MediaColumns.TITLE]
                    assertTrue(newTitle == oldTitle || (oldTitle == selected.name.substringBeforeLast('.') &&
                        newTitle == target.substringBeforeLast('.')))
                    val mutable = setOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.TITLE)
                    assertEquals(oldMetadata - mutable, newMetadata - mutable)
                } else {
                    assertEquals(before.getValue(uri), actual)
                    assertEquals(oldMetadata, newMetadata)
                }
            }
            val after = requireNotNull(RepairInventoryReader(context).snapshot(selected.uri, before.getValue(selected.uri), true))
            val expectedNames = review.batch.stateAfter(emptyList())!!.trackedFiles.values
                .associate { it.uri to if (it.uri == selected.uri.toString()) target else it.name }
            assertEquals(expectedNames, after.inventory.indexedNames)
            assertEquals(expectedNames.values.toSet(), after.inventory.diskNames)
            assertEquals(decisions, dao.decisionSnapshot())
            assertFalse(dao.hasUnresolvedRepairJournal())
            val terminal = (uiJournalIds(db) - journalBefore).map { requireNotNull(dao.repairJournalFor(it)) }.single()
            assertEquals("VERIFIED", terminal.stage)
            assertEquals(plan, terminal.plan())
            verifyHistoryReceipts(dao, listOf(terminal), "BURST")
            assertFalse(MediaBatchRuntime.busy.value)
            uris.forEach { uri -> assertEquals(1, requireNotNull(resolver.call(fixture, "cleanup", uri.toString(), null)).getInt("deleted")) }
        } finally {
            dao.clearPairProgress(mode)
            dao.deletePair(pair.copy(id = id))
            prefs.edit().remove("$mode:folders").commit()
        }
        Log.i(TAG, "FOREIGN_BURST_MAIN_UI cancelled_review=true denial_unchanged=true explicit_reselection=true selected_verified=1 peers_unchanged=2 journal_verified=1 external_samsung=NOT_RUN recovery_gate=true compare_available=true post_rename_no_group=true relaunch_separate_cards=3")
    }

    private suspend fun verifyHistoryReceipts(dao: OrganizerDao, terminals: List<RepairJournalEntry>, kind: String) {
        val history = dao.repairHistorySnapshot()
        val rows = history.items.filter { item -> terminals.any { it.operationId == item.operationId } }
        assertEquals(terminals.size, rows.size)
        assertEquals(1, rows.map { it.batchId }.distinct().size)
        val batch = rows.first().batchId
        assertEquals(rows.toSet(), dao.repairHistoryFor(batch).toSet())
        rows.forEach { row ->
            val journal = terminals.single { it.operationId == row.operationId }
            assertEquals(kind, row.kind)
            assertEquals("FINAL", row.phase)
            assertEquals("VERIFIED", row.outcome)
            assertEquals(journal.photoUri, row.photoUri)
            assertEquals(journal.captureMs, row.beforeCaptureMs)
            assertEquals(journal.targetCaptureMs, row.targetCaptureMs)
            assertEquals(journal.targetName, row.targetName)
        }
        val card = com.marios.swipephotocleaner.ui.operationHistoryCards(emptyList(), history)
            .single { it.key == "repair:$batch" }
        assertEquals("${rows.size}/${rows.size} verified", card.summary)
        // Reopen the real Activity and inspect the same persisted repair
        // receipt through Settings, not only its presentation function.
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        ActivityScenario.launch(MainActivity::class.java).use {
            requireNotNull(device.wait(Until.findObject(By.res("homeList")), 30_000))
            uiTap(device, "homeSettings", "Settings")
            findVisibleListNode(device, "settingsList", By.text("Operation history"), "Operation history").click()
            uiNode(device, "operationHistoryDialog")
            val entry = findVisibleListNode(device, "operationHistoryList",
                By.res("operationHistory:${card.key}"), "Verified repair history entry")
            assertNotNull(entry.findObject(By.text(card.title)))
            assertNotNull(entry.findObject(By.text(card.summary)))
            val detailsTag = "operationHistoryDetails:${card.key}"
            findVisibleListNode(device, "operationHistoryList", By.res(detailsTag), "Verified repair detail action")
            uiTap(device, detailsTag, "Show details")
            for (detail in card.details.drop(1)) {
                findVisibleListNode(device, "operationHistoryList", By.text(detail), "Exact persisted repair detail")
            }
            uiTap(device, "operationHistoryDone", "Done")
        }
    }

    private fun uiJournalIds(db: AppDatabase): Set<String> =
        db.openHelper.readableDatabase.query("SELECT operationId FROM repair_journal").use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }

    private fun uiNode(device: UiDevice, tag: String) =
        requireNotNull(device.wait(Until.findObject(By.res(tag)), 30_000)) {
            "Missing actual repair UI: $tag; " + nativeWindowEvidence("dateRepair", "burstUngroup", "similarity", "sort")
        }

    private fun uiTap(device: UiDevice, tag: String, label: String) {
        val (x, y) = awaitNativeAction(device, tag, label, enabled = true, timeoutMs = 30_000, stableForMs = 300)
        assertTrue(device.click(x, y))
    }

    /** Actual full-window pixels for the disposable foreign-fixture probe only.
     * Keep the original in shell storage; never publish an APK or private media. */
    /** Confirm the old batch failure really existed, then require its retirement
     * after the subsequent verified batch. Observe the actual retained VM, not
     * a modal accessibility tree that can hide the global feedback region. */
    private suspend fun awaitRepairFeedback(scenario: ActivityScenario<MainActivity>,
        expected: String, present: Boolean) {
        lateinit var vm: OrganizerViewModel
        scenario.onActivity { vm = ViewModelProvider(it)[OrganizerViewModel::class.java] }
        withTimeout(10_000) { vm.message.first { (it == expected) == present } }
    }

    private fun captureRepairScreen(device: UiDevice, label: String) {
        device.waitForIdle()
        captureRepairScreenFile(label) { command -> device.executeShellCommand(command) }
    }

    private fun awaitUiWriteConsent(device: UiDevice, approve: Boolean): androidx.test.uiautomator.UiObject2 {
        val buttonId = if (approve) "button1" else "button2"
        val label = if (approve) "Allow" else "Cancel"
        val action = device.wait(Until.findObject(By.res("android", buttonId)), 12_000)
            ?: device.wait(Until.findObject(By.text(label)), 4_000)
            ?: if (!approve) device.wait(Until.findObject(By.text("Don't allow")), 4_000) else null
        assertNotNull("Expected actual Android write consent from MainActivity", action)
        assertNotEquals(context.packageName, device.currentPackageName)
        assertTrue(requireNotNull(action).isEnabled)
        return action
    }

    private fun clickUiWriteConsent(device: UiDevice, approve: Boolean, captureLabel: String? = null) {
        val action = awaitUiWriteConsent(device, approve)
        if (captureLabel != null) {
            captureRepairScreen(device, captureLabel)
            assertNotEquals(context.packageName, device.currentPackageName)
            assertTrue(action.isEnabled)
        }
        action.click()
    }

    /** Independent capability experiment on fresh, already-published
     * synthetic foreign media. No pending=1, payload/timestamp write,
     * fallback or retry. A failed dispatch leaves disposable fixtures alone. */
    /** Separate shell-seeded package is deliberately absent from the debug
     * manifest's queries. Do not contact its provider or acquire a URI grant.
     * A hidden owner must fail preview, not become an owner-less write path. */
    suspend fun characterizeUnqueriedOwner(selectedRaw: String, peerRaw: String, folder: String,
        exerciseWrite: Boolean = false) {
        val hiddenOwner = "com.marios.swipephotocleaner.d24hiddenowner"
        require(folder.matches(Regex("Pictures/SPCD24Foreign_[0-9]+/")))
        fun canonical(raw: String): Uri {
            require(raw.matches(Regex("content://media/external_primary/images/media/[1-9][0-9]*")))
            return Uri.parse(raw)
        }
        val selected = canonical(selectedRaw)
        val peer = canonical(peerRaw)
        assertNotEquals(selected, peer)
        assertFalse(MediaStore.canManageMedia(context))
        val packageVisible = try {
            context.packageManager.getApplicationInfo(hiddenOwner, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
        val providerVisible = context.packageManager.resolveContentProvider(hiddenOwner, 0) != null
        // Report package and provider visibility independently; neither is consent.
        val reader = RepairInventoryReader(context)
        val before = requireNotNull(reader.snapshot(selected))
        val peerBefore = requireNotNull(reader.snapshot(peer))
        val target = Instant.parse("2020-07-01T22:30:00.125Z").toEpochMilli()
        val stale = Instant.parse("2021-07-01T22:30:00.125Z").toEpochMilli()
        assertEquals(stale, before.file.captureMs)
        assertEquals(target, peerBefore.file.captureMs)
        assertEquals("date_probe.jpg", before.file.name)
        assertEquals("reindex_peer.jpg", peerBefore.file.name)
        assertEquals(folder, before.file.folder)
        assertEquals(folder, peerBefore.file.folder)
        assertEquals(before.inventory, peerBefore.inventory)
        assertEquals(setOf("date_probe.jpg", "reindex_peer.jpg"), before.inventory.diskNames)
        assertEquals(setOf(selectedRaw, peerRaw), before.inventory.indexedNames.keys)
        val metadata = listOf(selected, peer).associateWith { reindexMetadata(it) }
        val owners = metadata.values.map { it[MediaStore.MediaColumns.OWNER_PACKAGE_NAME] }.toSet()
        assertTrue("Unexpected or inconsistent owner visibility", owners == setOf(null) || owners == setOf(hiddenOwner))
        val visible = owners == setOf(hiddenOwner)
        for (uri in listOf(selected, peer)) {
            val row = metadata.getValue(uri)
            assertEquals("0", row[MediaStore.MediaColumns.IS_PENDING])
            assertEquals("0", row[MediaStore.MediaColumns.IS_TRASHED])
            assertNull(row[MediaStore.MediaColumns.DATE_EXPIRES])
            assertFalse(granted(uri))
            assertEquals(visible, RepairReindexMetadata.read(context, uri) != null)
        }
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = db.dao()
            val photo = MediaCatalog(context).loadPhotos().single { it.uri == selected }
            val zone = ZoneId.systemDefault()
            val row = DateRepairReader(context).scan(listOf(photo), DateRepairScope(), zone,
                includeHistory = false) { _, _ -> }.rows.single()
            assertTrue(row.hasIndexRefreshEvidence())
            val coordinator = RepairConsentCoordinator(context, dao, providerReindexEnabled = true)
            val review = coordinator.previewDate(row, zone)
            if (visible) {
                val exact = requireNotNull(review)
                assertEquals(target, exact.plan.targetCaptureMs)
                assertEquals(before, exact.snapshot)
                assertEquals(metadata.getValue(selected), requireNotNull(exact.reindexMetadata).values)
                // No consent or write in this characterization. A rejected
                // confirmation must never reserve or create a request.
                assertNull(coordinator.request(exact) { false })
            } else {
                assertNull("Hidden owner must refuse preview", review)
            }
            assertFalse(dao.hasUnresolvedRepairJournal())
            db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM repair_journal").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
                assertFalse(cursor.moveToNext())
            }
            assertFalse(MediaBatchRuntime.busy.value)
            assertEquals(before, reader.snapshot(selected))
            assertEquals(peerBefore, reader.snapshot(peer))
            assertTrue(metadata.all { (uri, values) -> reindexMetadata(uri) == values })
            assertFalse(granted(selected))
            assertFalse(granted(peer))
            if (exerciseWrite) {
                Log.i(TAG, "FOREIGN_HIDDEN_WRITE_PREFLIGHT package_visible=$packageVisible provider_visible=$providerVisible owner_visible=$visible production_preview=$visible")
                characterizeHiddenOwnerWrite(selected, peer, before, peerBefore, metadata, target, hiddenOwner)
            } else {
                Log.i(TAG, "FOREIGN_HIDDEN_OWNER_PROBE package_visible=$packageVisible provider_visible=$providerVisible owner_visible=$visible preview_eligible=$visible unchanged=true no_grants=true no_journal=true actual_write=NOT_RUN")
            }
        } finally { db.close() }
    }

    /** Official permission probe on shell-owned synthetic rows. The target
     * never contacts the hidden fixture provider or normalizes owner values. */
    suspend fun verifyOwnerPermission(selectedRaw: String, peerRaw: String, folder: String, burst: Boolean) {
        val hiddenOwner = "com.marios.swipephotocleaner.d24hiddenowner"
        val ownerPermission = "com.android.providers.media.permission.ACCESS_MEDIA_OWNER_PACKAGE_NAME"
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(ownerPermission))
        val info = context.packageManager.getPermissionInfo(ownerPermission, 0)
        assertEquals(android.content.pm.PermissionInfo.PROTECTION_NORMAL, info.protection)
        assertFalse(MediaStore.canManageMedia(context))
        assertTrue(runCatching { context.packageManager.getApplicationInfo(hiddenOwner, 0) }
            .exceptionOrNull() is PackageManager.NameNotFoundException)
        assertNull(context.packageManager.resolveContentProvider(hiddenOwner, 0))
        require(folder.matches(Regex("Pictures/SPCD24Foreign_[0-9]+/")))
        fun canonical(raw: String): Uri {
            require(raw.matches(Regex("content://media/external_primary/images/media/[1-9][0-9]*")))
            return Uri.parse(raw)
        }
        val selected = canonical(selectedRaw)
        val peer = canonical(peerRaw)
        assertNotEquals(selected, peer)
        val reader = RepairInventoryReader(context)
        val before = requireNotNull(reader.snapshot(selected, protectBurstPeers = burst))
        val peerBefore = requireNotNull(reader.snapshot(peer, protectBurstPeers = burst))
        val uris = listOf(selected, peer)
        val metadata = uris.associateWith { reindexMetadata(it) }
        assertEquals(folder, before.file.folder)
        assertEquals(folder, peerBefore.file.folder)
        assertEquals(uris.map(Uri::toString).toSet(), before.inventory.indexedNames.keys)
        assertEquals(before.inventory.indexedNames, peerBefore.inventory.indexedNames)
        assertEquals(before.inventory.diskNames, peerBefore.inventory.diskNames)
        for (uri in uris) {
            assertFalse(granted(uri))
            assertEquals(hiddenOwner, metadata.getValue(uri)[MediaStore.MediaColumns.OWNER_PACKAGE_NAME])
            assertEquals(metadata.getValue(uri), requireNotNull(RepairReindexMetadata.read(context, uri)).values)
        }
        Log.i(TAG, "FOREIGN_OWNER_PERMISSION_PREFLIGHT mode=" + (if (burst) "burst" else "date") +
            " protection=normal package_visible=false provider_visible=false owner_visible=true no_write_grants=true")
        if (!burst) {
            val target = Instant.parse("2020-07-01T22:30:00.125Z").toEpochMilli()
            assertEquals("date_probe.jpg", before.file.name)
            assertEquals("reindex_peer.jpg", peerBefore.file.name)
            assertEquals(Instant.parse("2021-07-01T22:30:00.125Z").toEpochMilli(), before.file.captureMs)
            assertEquals(target, peerBefore.file.captureMs)
            verifyJournaledReindex(selected, peer, before, peerBefore, metadata, target) {
                assertEquals(before, reader.snapshot(selected))
                assertEquals(peerBefore, reader.snapshot(peer))
                assertTrue(metadata.all { (uri, values) -> reindexMetadata(uri) == values })
            }
        } else {
            assertEquals("20200701_223000_001.jpg", before.file.name)
            assertEquals("20200701_223000_002.jpg", peerBefore.file.name)
            val databaseName = "d24-owner-burst-" + java.util.UUID.randomUUID().toString() + ".db"
            val db = Room.databaseBuilder(context, AppDatabase::class.java, databaseName).build()
            var terminal: RepairJournalEntry? = null
            try {
                val dao = db.dao()
                val photo = MediaCatalog(context).loadPhotos().single { it.uri == selected }
                val coordinator = RepairConsentCoordinator(context, dao)
                val review = requireNotNull(coordinator.previewBurstBatch(listOf(photo)))
                assertEquals(before, review.batch.steps.single().reviewed)
                assertEquals("20200701_223000_001_saved.jpg", review.batch.steps.single().plan.targetName)
                assertEquals(uris.map(Uri::toString).toSet(), review.metadata.keys)
                suspend fun untouched() {
                    assertEquals(before, reader.snapshot(selected, protectBurstPeers = true))
                    assertEquals(peerBefore, reader.snapshot(peer, protectBurstPeers = true))
                    assertTrue(metadata.all { (uri, values) -> reindexMetadata(uri) == values })
                    assertFalse(dao.hasUnresolvedRepairJournal())
                }
                val denied = requireNotNull(coordinator.requestBurstBatch(review) { true })
                withActualConsent(denied.intent.intentSender, approve = false) { result ->
                    assertEquals(Activity.RESULT_CANCELED, result)
                    assertEquals(RepairBurstStop.CONSENT_DENIED_OR_CANCELLED,
                        coordinator.completeBurstBatch(denied, result, stillReviewed = { true }).stop)
                    assertFalse(granted(selected))
                    assertFalse(granted(peer))
                    untouched()
                }
                val approved = requireNotNull(coordinator.requestBurstBatch(review) { true })
                withActualConsent(approved.intent.intentSender, approve = true) { result ->
                    assertEquals(Activity.RESULT_OK, result)
                    assertTrue(granted(selected))
                    assertFalse(granted(peer))
                    untouched()
                    val completed = coordinator.completeBurstBatch(approved, result, stillReviewed = { true })
                    assertTrue(completed.allVerified)
                    assertEquals(listOf(RepairBurstReceipt(selected.toString(), RepairExecutionResult.VERIFIED)),
                        completed.receipts)
                    val after = requireNotNull(reader.snapshot(selected, before.file, protectBurstPeers = true))
                    val plan = review.batch.steps.single().plan
                    assertEquals(RepairObservation.INTENDED_STATE_OBSERVED, observeRepair(plan, after.file, false))
                    assertEquals(before.inventory.expectedAfter(plan), after.inventory)
                    assertEquals(peerBefore.file, requireNotNull(RepairEvidenceReader(context).read(peer)))
                    assertEquals(metadata.getValue(peer), reindexMetadata(peer))
                    assertTrue(requireNotNull(review.metadata[selected.toString()]).matchesRename(
                        requireNotNull(RepairReindexMetadata.read(context, selected)), before.file.name, after.file.name))
                    assertTrue(granted(selected))
                    assertFalse(granted(peer))
                    assertFalse(dao.hasUnresolvedRepairJournal())
                    assertEquals(RepairBurstStop.REFUSED,
                        coordinator.completeBurstBatch(approved, result, stillReviewed = { true }).stop)
                    val id = db.openHelper.readableDatabase.query("SELECT operationId FROM repair_journal").use {
                        assertTrue(it.moveToFirst())
                        val id = it.getString(0)
                        assertFalse(it.moveToNext())
                        id
                    }
                    val entry = requireNotNull(dao.repairJournalFor(id))
                    assertEquals("VERIFIED", entry.stage)
                    assertEquals(plan, entry.plan())
                    terminal = entry
                }
            } finally { db.close() }
            val entry = requireNotNull(terminal)
            val reopened = Room.databaseBuilder(context, AppDatabase::class.java, databaseName).build()
            try {
                assertEquals(entry, reopened.dao().repairJournalFor(entry.operationId))
                assertFalse(reopened.dao().hasUnresolvedRepairJournal())
            } finally { reopened.close() }
            assertTrue(context.deleteDatabase(databaseName))
        }
        Log.i(TAG, "FOREIGN_OWNER_PERMISSION_RESULT mode=" + (if (burst) "burst" else "date") +
            " verified=true real_consent=true selected_only=true owner_observed=true durable=true external_samsung=NOT_RUN")
    }

    /** Test-only independent capability measurement. The shell harness
     * proves the actual synthetic owner immediately before and after.
     * Never supply inferred ownership to the production coordinator/port.
     * No extra permissions, no owner field write and no payload write.
     * The diagnostic journal stops at RETURNED; host proof is separate. */
    private suspend fun characterizeHiddenOwnerWrite(
        selected: Uri, peer: Uri,
        before: com.marios.swipephotocleaner.core.RepairSnapshot,
        peerBefore: com.marios.swipephotocleaner.core.RepairSnapshot,
        metadata: Map<Uri, Map<String, String?>>, target: Long, fixtureOwner: String
    ) {
        val reader = RepairInventoryReader(context)
        val ownerKey = MediaStore.MediaColumns.OWNER_PACKAGE_NAME
        // The independent host verifies fixtureOwner; this normalization is
        // test evidence only, not a way to discover private app ownership.
        fun normalized(values: Map<String, String?>): Map<String, String?> {
            assertTrue(values.containsKey(ownerKey))
            assertTrue(values[ownerKey] == null || values[ownerKey] == fixtureOwner)
            return values + (ownerKey to fixtureOwner)
        }
        val expectedMetadata = metadata.mapValues { normalized(it.value) }
        val plan = com.marios.swipephotocleaner.core.RepairRecoveryPlan(before.file, targetCaptureMs = target)
        assertTrue(plan.providerReindex)
        val fingerprint = requireNotNull(com.marios.swipephotocleaner.core.reindexEvidenceFingerprint(
            plan, before.inventory, expectedMetadata.getValue(selected)))
        val dbName = "d24-hidden-write-" + java.util.UUID.randomUUID().toString() + ".db"
        val db = Room.databaseBuilder(context, AppDatabase::class.java, dbName).build()
        try {
            val dao = db.dao()
            suspend fun unchangedBefore() {
                assertEquals(before, reader.snapshot(selected))
                assertEquals(peerBefore, reader.snapshot(peer))
                for (uri in listOf(selected, peer)) {
                    assertEquals(expectedMetadata.getValue(uri), normalized(reindexMetadata(uri)))
                }
                assertFalse(dao.hasUnresolvedRepairJournal())
            }
            val denied = MediaStore.createWriteRequest(resolver, listOf(selected))
            withActualConsent(denied.intentSender, approve = false) { result ->
                assertEquals(Activity.RESULT_CANCELED, result)
                assertFalse(granted(selected))
                assertFalse(granted(peer))
                unchangedBefore()
            }
            Log.i(TAG, "FOREIGN_HIDDEN_WRITE_DENIAL unchanged=true no_journal=true")
            val approved = MediaStore.createWriteRequest(resolver, listOf(selected))
            withActualConsent(approved.intentSender, approve = true) { result ->
                assertEquals(Activity.RESULT_OK, result)
                assertTrue(granted(selected))
                assertFalse(granted(peer))
                unchangedBefore()
                val visibleAfterGrant = reindexMetadata(selected)[ownerKey] == fixtureOwner
                // A write grant is not assumed to reveal the contributing
                // package. Measure production eligibility independently for
                // both rows; no test-only normalized owner enters that path.
                for (uri in listOf(selected, peer)) {
                    val raw = reindexMetadata(uri)
                    val visible = raw[ownerKey] == fixtureOwner
                    val production = RepairReindexMetadata.read(context, uri)
                    assertEquals(visible, production != null)
                    if (visible) assertEquals(raw, requireNotNull(production).values)
                }
                Log.i(TAG, "FOREIGN_HIDDEN_WRITE_GRANT selected_only=true owner_visible=$visibleAfterGrant")
                val id = java.util.UUID.randomUUID().toString()
                val entry = RepairJournalEntry.prepared(id, plan, System.currentTimeMillis(), fingerprint)
                assertTrue(dao.prepareRepairJournal(entry))
                assertTrue(dao.advanceRepairJournal(id, "PREPARED", "REINDEX_INTENT",
                    maxOf(entry.updatedAtMs, System.currentTimeMillis())))
                val intent = requireNotNull(dao.repairJournalFor(id))
                assertEquals("REINDEX_INTENT", intent.stage)
                assertEquals(plan, intent.plan())
                assertEquals(fingerprint, intent.reindexEvidenceFingerprint)
                assertEquals(before, reader.snapshot(selected))
                assertEquals(peerBefore, reader.snapshot(peer))
                assertTrue(granted(selected))
                assertFalse(granted(peer))
                // Same one-column public provider operation as #11; only
                // the test fixture has independent external owner evidence.
                assertEquals(1, resolver.update(selected, ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }, null, null))
                suspend fun readback(): com.marios.swipephotocleaner.core.RepairSnapshot {
                    val observed = requireNotNull(reader.snapshot(selected, before.file))
                    assertEquals(RepairObservation.INTENDED_STATE_OBSERVED, observeRepair(plan, observed.file, false))
                    assertEquals(before.inventory, observed.inventory)
                    assertEquals(peerBefore, reader.snapshot(peer))
                    for (uri in listOf(selected, peer)) {
                        assertEquals(expectedMetadata.getValue(uri), normalized(reindexMetadata(uri)))
                    }
                    assertTrue(com.marios.swipephotocleaner.core.matchesReturnedReindex(plan,
                        fingerprint, observed.file.generation, observed,
                        normalized(reindexMetadata(selected)), scannerMayBeOutstanding = false))
                    assertTrue(granted(selected))
                    assertFalse(granted(peer))
                    return observed
                }
                val immediate = readback()
                delay(1_500)
                assertEquals(immediate, readback())
                assertTrue(dao.advanceRepairJournal(id, "REINDEX_INTENT", "REINDEX_RETURNED",
                    maxOf(intent.updatedAtMs, System.currentTimeMillis()), immediate.file.generation))
                val returned = dao.unresolvedRepairJournals().single()
                assertEquals("REINDEX_RETURNED", returned.stage)
                assertEquals(immediate.file.generation, returned.reindexReturnedGeneration)
                assertEquals(fingerprint, returned.reindexEvidenceFingerprint)
                // No terminal production proof from test-only normalization.
                Log.i(TAG, "FOREIGN_HIDDEN_WRITE_RETURN stage=REINDEX_RETURNED exact=true owner_host_check=pending")
            }
        } finally { db.close() }
        Log.i(TAG, "FOREIGN_HIDDEN_WRITE_PROBE actual_write=true real_consent=true bytes_dates_peers_preserved=true production_owner_gate_unchanged=true external_samsung=NOT_RUN")
    }

    suspend fun runReindex(journaled: Boolean = false, recoverReturned: Boolean = false,
        killInFlight: Boolean = false) {
        require(!recoverReturned || journaled)
        require(!killInFlight || recoverReturned)
        val provider = requireNotNull(context.packageManager.resolveContentProvider(requireNotNull(fixture.authority), 0))
        assertNotEquals(Process.myUid(), provider.applicationInfo.uid)
        assertFalse(MediaStore.canManageMedia(context))
        val created = requireNotNull(resolver.call(fixture, "createRepairFixtures", "reindex", null))
        val uris = requireNotNull(created.getStringArrayList("uris")).map(Uri::parse)
        val folder = requireNotNull(created.getString("folder"))
        assertTrue(folder.startsWith("Pictures/SPCD24Foreign_"))
        assertEquals(2, uris.size)
        assertEquals(2, uris.toSet().size)
        var dispatched = false
        var completed = false
        try {
            val reader = RepairInventoryReader(context)
            val snapshots = uris.associateWith { requireNotNull(reader.snapshot(it)) }
            val selected = snapshots.entries.single { it.value.file.name == "date_probe.jpg" }.key
            val peer = snapshots.entries.single { it.value.file.name == "reindex_peer.jpg" }.key
            val before = snapshots.getValue(selected)
            val peerBefore = snapshots.getValue(peer)
            val stale = Instant.parse("2021-07-01T22:30:00.125Z").toEpochMilli()
            val target = Instant.parse("2020-07-01T22:30:00.125Z").toEpochMilli()
            assertEquals(stale, before.file.captureMs)
            assertEquals(target, peerBefore.file.captureMs)
            assertEquals(setOf("date_probe.jpg", "reindex_peer.jpg"), before.inventory.diskNames)
            assertEquals(uris.map(Uri::toString).toSet(), before.inventory.indexedNames.keys)
            assertEquals(before.inventory, peerBefore.inventory)
            for (snapshot in snapshots.values) assertEquals(folder, snapshot.file.folder)
            requireNotNull(resolver.openFileDescriptor(MediaStore.setRequireOriginal(selected), "r")).use {
                val exif = ExifInterface(it.fileDescriptor)
                assertEquals("2020:07:01 22:30:00", exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
                assertEquals("+00:00", exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL))
                assertEquals("125", exif.getAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL))
            }
            val metadata = uris.associateWith { reindexMetadata(it) }
            for (uri in uris) {
                val row = metadata.getValue(uri)
                assertEquals(fixture.authority, row[MediaStore.MediaColumns.OWNER_PACKAGE_NAME])
                assertEquals("0", row[MediaStore.MediaColumns.IS_PENDING])
                assertEquals("0", row[MediaStore.MediaColumns.IS_TRASHED])
                assertNull(row[MediaStore.MediaColumns.DATE_EXPIRES])
                assertFalse(granted(uri))
            }
            suspend fun unchangedBefore() {
                for (uri in uris) {
                    assertEquals(snapshots.getValue(uri), reader.snapshot(uri))
                    assertEquals(metadata.getValue(uri), reindexMetadata(uri))
                }
            }
            if (journaled) {
                // Any failure in the journaled experiment retains synthetic
                // fixtures on the disposable AVD, never retries a write.
                dispatched = true
                if (recoverReturned) {
                    verifyInterruptedReindex(selected, peer, before, peerBefore, metadata, target,
                        killInFlight = killInFlight) { unchangedBefore() }
                    check(!killInFlight) { "In-flight kill diagnostic returned normally" }
                    // Preserve only these disposable fixtures and the closed
                    // journal for the independent post-reboot invocation.
                    Log.i(TAG, "FOREIGN_RECOVERY_START durable_return=true fixtures_retained=true")
                } else {
                    verifyJournaledReindex(selected, peer, before, peerBefore, metadata, target) { unchangedBefore() }
                    completed = true
                    Log.i(TAG, "FOREIGN_JOURNALED_REINDEX_PROBE verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true publication_preserved=true external_samsung=NOT_RUN")
                }
                return
            }
            val denied = MediaStore.createWriteRequest(resolver, listOf(selected))
            withActualConsent(denied.intentSender, approve = false) { result ->
                assertEquals(Activity.RESULT_CANCELED, result)
                assertFalse(granted(selected))
                assertFalse(granted(peer))
                unchangedBefore()
            }
            Log.i(TAG, "FOREIGN_REINDEX_DENIAL unchanged=true selected_grant=false peer_grant=false")
            val approved = MediaStore.createWriteRequest(resolver, listOf(selected))
            withActualConsent(approved.intentSender, approve = true) { result ->
                assertEquals(Activity.RESULT_OK, result)
                unchangedBefore()
                assertFalse(granted(peer))
                assertTrue(granted(selected))
                Log.i(TAG, "FOREIGN_REINDEX_INTENT published_before=true selected_only=true")
                dispatched = true
                var updateFailure: Exception? = null
                val count = try {
                    resolver.update(selected, ContentValues().apply {
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }, null, null)
                } catch (failure: Exception) {
                    updateFailure = failure
                    Log.i(TAG, "FOREIGN_REINDEX_EXCEPTION kind=" + failure.javaClass.simpleName)
                    null
                }
                Log.i(TAG, "FOREIGN_REINDEX_RETURN count=" + (count ?: "NONE"))
                suspend fun readback(stage: String): Pair<com.marios.swipephotocleaner.core.RepairSnapshot?, Boolean> {
                    val after = reader.snapshot(selected, before.file)
                    val other = reader.snapshot(peer)
                    val observedMetadata = uris.associateWith {
                        runCatching { reindexMetadata(it) }.getOrNull()
                    }
                    val date = after?.file?.captureMs == target
                    val identity = after != null && after.file.generation >= before.file.generation &&
                        after.file.copy(captureMs = before.file.captureMs, generation = before.file.generation) == before.file
                    val inventory = after?.inventory == before.inventory
                    val peerExact = other == peerBefore
                    val selectedMetadata = observedMetadata[selected] == metadata[selected]
                    val peerMetadata = observedMetadata[peer] == metadata[peer]
                    val selectedGrant = granted(selected)
                    val peerGrant = granted(peer)
                    val exact = date && identity && inventory && peerExact && selectedMetadata &&
                        peerMetadata && selectedGrant && !peerGrant
                    if (!exact) {
                        val captureState = when (after?.file?.captureMs) {
                            target -> "TARGET"
                            stale -> "STALE"
                            null -> "MISSING"
                            else -> "OTHER"
                        }
                        Log.i(TAG, "FOREIGN_REINDEX_FAILURE stage=$stage capture=$captureState identity=$identity inventory=$inventory peer=$peerExact selected_metadata=$selectedMetadata peer_metadata=$peerMetadata selected_grant=$selectedGrant peer_grant=$peerGrant")
                    }
                    Log.i(TAG, "FOREIGN_REINDEX_READBACK stage=$stage exact=$exact")
                    return after to exact
                }
                // Independently observe both boundaries even if the update
                // throws, returns zero, or immediate evidence is incomplete.
                // This is a fixed observation, never a retry or success poll.
                val immediate = readback("immediate")
                delay(1_500)
                val settled = readback("settled")
                updateFailure?.let { throw it }
                assertEquals(1, count)
                assertTrue("Immediate and settled exact readbacks required", immediate.second && settled.second)
                assertEquals(immediate.first, settled.first)
            }
            completed = true
            Log.i(TAG, "FOREIGN_REINDEX_PROBE verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true publication_preserved=true external_samsung=NOT_RUN")
        } finally {
            if (!dispatched || completed) uris.forEach { uri ->
                val cleaned = requireNotNull(resolver.call(fixture, "cleanup", uri.toString(), null))
                assertEquals(1, cleaned.getInt("deleted"))
            }
        }
    }

    /** Native test of the actual opt-in coordinator, durable Room journal
     * and Android port. The independent direct #11 experiment remains available. */
    private suspend fun verifyJournaledReindex(
        selected: Uri, peer: Uri,
        before: com.marios.swipephotocleaner.core.RepairSnapshot,
        peerBefore: com.marios.swipephotocleaner.core.RepairSnapshot,
        metadata: Map<Uri, Map<String, String?>>, target: Long,
        unchangedBefore: suspend () -> Unit
    ) {
        val databaseName = "d24-reindex-" + java.util.UUID.randomUUID().toString() + ".db"
        var terminal: RepairJournalEntry? = null
        val db = Room.databaseBuilder(context, AppDatabase::class.java, databaseName).build()
        try {
            val dao = db.dao()
            val photo = MediaCatalog(context).loadPhotos().single { it.uri == selected }
            val zone = ZoneId.systemDefault()
            val row = DateRepairReader(context).scan(listOf(photo), DateRepairScope(), zone,
                includeHistory = false) { _, _ -> }.rows.single()
            val coordinator = RepairConsentCoordinator(context, dao, providerReindexEnabled = true)
            val review = requireNotNull(coordinator.previewDate(row, zone))
            assertTrue(review.plan.providerReindex)
            assertEquals(target, review.plan.targetCaptureMs)
            assertEquals(before, review.snapshot)
            assertEquals(metadata.getValue(selected), requireNotNull(review.reindexMetadata).values)
            assertTrue(requireNotNull(review.reindexMetadata).matchesFile(before.file))
            val differentZone = if (zone == ZoneId.of("UTC")) ZoneId.of("Europe/Athens") else ZoneId.of("UTC")
            assertNull(coordinator.request(review.copy(dateZone = differentZone)) { true })
            val inconsistentMetadata = requireNotNull(review.reindexMetadata).copy(
                values = review.reindexMetadata.values +
                    (MediaStore.MediaColumns.SIZE to (before.file.size + 1).toString()))
            assertFalse(review.copy(reindexMetadata = inconsistentMetadata).valid())
            assertNull(coordinator.request(review.copy(reindexMetadata = inconsistentMetadata)) { true })
            assertNull(RepairConsentCoordinator(context, dao).request(review) { true })
            assertNull(coordinator.request(review) { false })
            val invalidMetadata = requireNotNull(review.reindexMetadata).copy(
                values = review.reindexMetadata.values + (MediaStore.MediaColumns.IS_PENDING to "1"))
            assertNull(coordinator.request(review.copy(reindexMetadata = invalidMetadata)) { true })
            assertFalse(dao.hasUnresolvedRepairJournal())
            unchangedBefore()
            Log.i(TAG, "FOREIGN_JOURNALED_REINDEX_PREFLIGHT disabled_stale_invalid_refused=true")
            val abandoned = requireNotNull(coordinator.request(review) { true })
            cancelWhileWaiting { coordinator.complete(abandoned, Activity.RESULT_OK) { true } }
            assertFalse(MediaBatchRuntime.busy.value)
            unchangedBefore()
            val replacement = requireNotNull(coordinator.request(review) { true })
            cancelWhileWaiting { coordinator.complete(abandoned, Activity.RESULT_OK) { true } }
            assertTrue(MediaBatchRuntime.ownsIndexReservation(replacement.owner))
            cancelWhileWaiting { coordinator.cancel(replacement) }
            assertFalse(MediaBatchRuntime.busy.value)
            assertEquals(RepairExecutionResult.REFUSED, coordinator.complete(replacement, Activity.RESULT_OK) { true })
            unchangedBefore()
            val denied = requireNotNull(coordinator.request(review) { true })
            assertNull(coordinator.request(review) { true })
            withActualConsent(denied.intent.intentSender, approve = false) { result ->
                assertEquals(Activity.RESULT_CANCELED, result)
                assertEquals(RepairExecutionResult.REFUSED, coordinator.complete(denied, result) { true })
                assertFalse(granted(selected))
                assertFalse(granted(peer))
                assertFalse(dao.hasUnresolvedRepairJournal())
                unchangedBefore()
            }
            assertEquals(RepairExecutionResult.REFUSED, coordinator.complete(denied, Activity.RESULT_OK) { true })
            Log.i(TAG, "FOREIGN_JOURNALED_REINDEX_DENIAL unchanged=true no_journal=true replay_refused=true")
            val approved = requireNotNull(coordinator.request(review) { true })
            withActualConsent(approved.intent.intentSender, approve = true) { result ->
                assertEquals(Activity.RESULT_OK, result)
                assertTrue(granted(selected))
                assertFalse(granted(peer))
                unchangedBefore()
                val executed = coordinator.complete(approved, result) { true }
                val observed = RepairInventoryReader(context).snapshot(selected, before.file)
                val peerExact = RepairInventoryReader(context).snapshot(peer) == peerBefore
                val metadataExact = metadata.all { (uri, values) -> runCatching { reindexMetadata(uri) }.getOrNull() == values }
                val exact = observed != null &&
                    observed.file.copy(captureMs = before.file.captureMs, generation = before.file.generation) == before.file &&
                    observed.file.captureMs == target && observed.file.generation >= before.file.generation &&
                    observed.inventory == before.inventory && peerExact && metadataExact &&
                    granted(selected) && !granted(peer)
                Log.i(TAG, "FOREIGN_JOURNALED_REINDEX_RESULT result=" + executed.name +
                    " exact=" + exact + " unresolved=" + dao.hasUnresolvedRepairJournal())
                assertEquals(RepairExecutionResult.VERIFIED, executed)
                assertTrue(exact)
                assertFalse(dao.hasUnresolvedRepairJournal())
                assertEquals(RepairExecutionResult.REFUSED, coordinator.complete(approved, result) { true })
                assertNull(coordinator.request(review) { true })
                val entryId = db.openHelper.readableDatabase.query("SELECT operationId FROM repair_journal").use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    val id = cursor.getString(0)
                    assertFalse(cursor.moveToNext())
                    id
                }
                val entry = requireNotNull(dao.repairJournalFor(entryId))
                assertEquals(review.plan, entry.plan())
                assertEquals(com.marios.swipephotocleaner.core.reindexEvidenceFingerprint(review.plan,
                    review.snapshot.inventory, requireNotNull(review.reindexMetadata).values), entry.reindexEvidenceFingerprint)
                assertTrue(com.marios.swipephotocleaner.core.validReindexEvidenceFingerprint(entry.reindexEvidenceFingerprint))
                assertEquals(requireNotNull(observed).file.generation, entry.reindexReturnedGeneration)
                assertEquals("VERIFIED", entry.stage)
                assertFalse(dao.prepareRepairJournal(RepairJournalEntry.prepared(entryId, review.plan, System.currentTimeMillis())))
                terminal = entry
                Log.i(TAG, "FOREIGN_JOURNALED_REINDEX_JOURNAL terminal=VERIFIED exact_plan=true replay_refused=true")
            }
        } finally {
            db.close()
        }
        val entry = requireNotNull(terminal)
        val reopened = Room.databaseBuilder(context, AppDatabase::class.java, databaseName).build()
        try {
            assertEquals(entry, reopened.dao().repairJournalFor(entry.operationId))
            assertFalse(reopened.dao().hasUnresolvedRepairJournal())
            assertFalse(reopened.dao().advanceRepairJournal(entry.operationId, "VERIFIED", "REINDEX_INTENT",
                maxOf(entry.updatedAtMs, System.currentTimeMillis())))
            Log.i(TAG, "FOREIGN_JOURNALED_REINDEX_REOPEN durable_terminal=true replay_refused=true")
        } finally { reopened.close() }
        assertTrue(context.deleteDatabase(databaseName))
    }

    /** Inject a stop after durable RETURNED and before VERIFIED. Close Room,
     * retain only synthetic fixture evidence, then let the host reboot the AVD.
     * Activity destruction alone did not remove the grant in run #13. */
    private suspend fun verifyInterruptedReindex(
        selected: Uri, peer: Uri,
        before: com.marios.swipephotocleaner.core.RepairSnapshot,
        peerBefore: com.marios.swipephotocleaner.core.RepairSnapshot,
        metadata: Map<Uri, Map<String, String?>>, target: Long,
        killInFlight: Boolean = false,
        unchangedBefore: suspend () -> Unit
    ) {
        val databaseName = RECOVERY_DB
        val prefs = context.getSharedPreferences(RECOVERY_PREFS, Context.MODE_PRIVATE)
        assertTrue(prefs.all.isEmpty())
        assertFalse(context.getDatabasePath(databaseName).exists())
        val reader = RepairInventoryReader(context)
        var durable: RepairJournalEntry? = null
        var returned: com.marios.swipephotocleaner.core.RepairSnapshot? = null
        val db = Room.databaseBuilder(context, AppDatabase::class.java, databaseName).build()
        try {
            val dao = db.dao()
            val photo = MediaCatalog(context).loadPhotos().single { it.uri == selected }
            val zone = ZoneId.systemDefault()
            val row = DateRepairReader(context).scan(listOf(photo), DateRepairScope(), zone,
                includeHistory = false) { _, _ -> }.rows.single()
            val review = requireNotNull(RepairConsentCoordinator(context, dao,
                providerReindexEnabled = true).previewDate(row, zone))
            assertTrue(review.plan.providerReindex)
            assertEquals(target, review.plan.targetCaptureMs)
            assertEquals(before, review.snapshot)
            assertEquals(metadata.getValue(selected), requireNotNull(review.reindexMetadata).values)
            assertFalse(dao.hasUnresolvedRepairJournal())
            unchangedBefore()
            val denied = MediaStore.createWriteRequest(resolver, listOf(selected))
            withActualConsent(denied.intentSender, approve = false) { result ->
                assertEquals(Activity.RESULT_CANCELED, result)
                assertFalse(granted(selected))
                assertFalse(granted(peer))
                assertFalse(dao.hasUnresolvedRepairJournal())
                unchangedBefore()
            }
            Log.i(TAG, "FOREIGN_RECOVERY_DENIAL unchanged=true no_journal=true")
            val approved = MediaStore.createWriteRequest(resolver, listOf(selected))
            withActualConsent(approved.intentSender, approve = true) { result ->
                assertEquals(Activity.RESULT_OK, result)
                assertTrue(granted(selected))
                assertFalse(granted(peer))
                unchangedBefore()
                MediaBatchRuntime.queueLock.withLock {
                    val owner = requireNotNull(MediaBatchRuntime.reserveIndexRefresh())
                    try {
                        val realPort = RepairAndroidPort(context, dao, owner, review.plan,
                            consentLive = { granted(selected) }, reviewStillCurrent = { true },
                            reindexMetadata = review.reindexMetadata,
                            reindexReviewed = review.snapshot)
                        var writes = 0
                        var stopped = 0
                        val faultPort = object : RepairExecutionPort by realPort {
                            override suspend fun reindex(expected: com.marios.swipephotocleaner.core.RepairFileEvidence): Boolean {
                                writes++
                                val success = realPort.reindex(expected)
                                if (success && killInFlight) {
                                    // Actual provider return; no durable RETURNED yet.
                                    val entry = dao.unresolvedRepairJournals().single()
                                    assertEquals("REINDEX_INTENT", entry.stage)
                                    assertNull(entry.reindexReturnedGeneration)
                                    assertEquals(review.plan, entry.plan())
                                    assertEquals(1, writes)
                                    val observed = requireNotNull(reader.snapshot(selected, before.file))
                                    assertEquals(RepairObservation.INTENDED_STATE_OBSERVED,
                                        observeRepair(review.plan, observed.file, false))
                                    assertEquals(before.inventory, observed.inventory)
                                    assertEquals(peerBefore, reader.snapshot(peer))
                                    assertTrue(metadata.all { (uri, values) -> reindexMetadata(uri) == values })
                                    assertTrue(granted(selected))
                                    assertFalse(granted(peer))
                                    assertTrue(prefs.edit().putString("operation", entry.operationId)
                                        .putString("selected", selected.toString()).putString("peer", peer.toString())
                                        .putString("selectedEvidence", fixtureEvidence(observed, metadata.getValue(selected)))
                                        .putString("peerEvidence", fixtureEvidence(peerBefore, metadata.getValue(peer)))
                                        .putString("fingerprint", entry.reindexEvidenceFingerprint)
                                        .putInt("startPid", Process.myPid()).commit())
                                    Log.i(TAG, "FOREIGN_KILL_READY stage=REINDEX_INTENT writes=1 exact=true pid=" + Process.myPid())
                                    // Host must terminate the live process, not simulate return.
                                    awaitCancellation()
                                }
                                return success
                            }
                            override suspend fun advance(from: String, to: String): Boolean {
                                if (from == "REINDEX_RETURNED" && to == "VERIFIED") {
                                    stopped++
                                    return false
                                }
                                return realPort.advance(from, to)
                            }
                        }
                        assertEquals(RepairExecutionResult.UNRESOLVED,
                            executeRepairPlan(review.plan, review.snapshot, faultPort))
                        assertEquals(1, writes)
                        assertEquals(1, stopped)
                        val observed = requireNotNull(reader.snapshot(selected, before.file))
                        val entry = dao.unresolvedRepairJournals().single()
                        assertEquals("REINDEX_RETURNED", entry.stage)
                        assertEquals(review.plan, entry.plan())
                        assertEquals(observed.file.generation, entry.reindexReturnedGeneration)
                        assertTrue(com.marios.swipephotocleaner.core.matchesReturnedReindex(review.plan,
                            entry.reindexEvidenceFingerprint, entry.reindexReturnedGeneration, observed,
                            reindexMetadata(selected), scannerMayBeOutstanding = false))
                        assertEquals(peerBefore, reader.snapshot(peer))
                        assertTrue(metadata.all { (uri, values) -> reindexMetadata(uri) == values })
                        durable = entry
                        returned = observed
                    } finally {
                        MediaBatchRuntime.finish(owner, "Synthetic stop before terminal verification.")
                    }
                }
            }
            Log.i(TAG, "FOREIGN_RECOVERY_STOP stage=REINDEX_RETURNED writes=1 terminal_refused=true")
        } finally { db.close() }
        val entry = requireNotNull(durable)
        val expected = requireNotNull(returned)
        assertTrue(prefs.edit().putString("operation", entry.operationId)
            .putString("selected", selected.toString()).putString("peer", peer.toString())
            .putString("selectedEvidence", fixtureEvidence(expected, metadata.getValue(selected)))
            .putString("peerEvidence", fixtureEvidence(peerBefore, metadata.getValue(peer)))
            .putString("selectedWithoutDevice", fixtureEvidence(expected, metadata.getValue(selected), includeDevice = false))
            .putString("peerWithoutDevice", fixtureEvidence(peerBefore, metadata.getValue(peer), includeDevice = false))
            .putString("selectedRemount", remountWitness(expected.file))
            .putString("peerRemount", remountWitness(peerBefore.file))
            .putInt("startPid", Process.myPid()).commit())
    }

    // Test-only remount characterization. No value collected here authorizes
    // journal closure, a write, or substituting a volume UUID for st_dev.
    private fun remountWitness(file: com.marios.swipephotocleaner.core.RepairFileEvidence): String {
        val path = java.io.File(file.absolutePath)
        val a = android.system.Os.stat(file.absolutePath)
        assertEquals(file.device, a.st_dev)
        assertEquals(file.inode, a.st_ino)
        assertEquals(file.size, a.st_size)
        assertEquals(file.mtimeMs, path.lastModified())
        val manager = context.getSystemService(android.os.storage.StorageManager::class.java)
        val pathUuid = try {
            manager?.getUuidForPath(path)?.let {
                if (it == android.os.storage.StorageManager.UUID_DEFAULT) "default" else it.toString()
            } ?: "unavailable"
        } catch (_: java.io.IOException) { "unavailable" }
          catch (_: SecurityException) { "unavailable" }
          catch (_: IllegalArgumentException) { "unavailable" }
        val volume = try { manager?.getStorageVolume(path) }
            catch (_: SecurityException) { null }
            catch (_: IllegalArgumentException) { null }
        val volumeUuid = volume?.uuid ?: "unavailable"
        val volumeIdentity = volume?.let {
            "${it.mediaStoreVolumeName}:${it.isPrimary}:${it.isEmulated}:${it.state}"
        } ?: "unavailable"
        val b = android.system.Os.stat(file.absolutePath)
        assertEquals(a.st_dev, b.st_dev)
        assertEquals(a.st_ino, b.st_ino)
        assertEquals(a.st_size, b.st_size)
        assertEquals(a.st_ctim.tv_sec, b.st_ctim.tv_sec)
        assertEquals(a.st_ctim.tv_nsec, b.st_ctim.tv_nsec)
        assertEquals(a.st_mtim.tv_sec, b.st_mtim.tv_sec)
        assertEquals(a.st_mtim.tv_nsec, b.st_mtim.tv_nsec)
        assertEquals(file.mtimeMs, path.lastModified())
        return listOf("${a.st_ctim.tv_sec}:${a.st_ctim.tv_nsec}",
            "${a.st_mtim.tv_sec}:${a.st_mtim.tv_nsec}", pathUuid, volumeUuid, volumeIdentity).joinToString("|")
    }

    private fun compareRemountWitness(label: String, previous: String, current: String): String {
        val before = previous.split('|')
        val after = current.split('|')
        require(before.size == 5 && after.size == 5)
        fun compare(index: Int): String = when {
            before[index] == "unavailable" || after[index] == "unavailable" -> "unavailable"
            before[index] != after[index] -> "changed"
            before[index] == "default" -> "default"
            else -> "same"
        }
        return listOf("ctime", "mtime", "path_uuid", "volume_uuid", "volume")
            .mapIndexed { index, field -> "${label}_$field=${compare(index)}" }.joinToString(" ")
    }

    /** Independent invocation after host-verified app stop or reboot.
     * Device changes never authorize closure. The device-neutral comparison
     * is test-only evidence for classifying a remount, not a recovery proof. */
    suspend fun resumeInterruptedReindex(rebooted: Boolean) {
        val prefs = context.getSharedPreferences(RECOVERY_PREFS, Context.MODE_PRIVATE)
        assertEquals(setOf("operation", "selected", "peer", "selectedEvidence", "peerEvidence",
            "selectedWithoutDevice", "peerWithoutDevice", "selectedRemount", "peerRemount", "startPid"), prefs.all.keys)
        assertTrue(prefs.getInt("startPid", 0) > 0)
        if (!rebooted) assertNotEquals(prefs.getInt("startPid", 0), Process.myPid())
        val selected = Uri.parse(requireNotNull(prefs.getString("selected", null)))
        val peer = Uri.parse(requireNotNull(prefs.getString("peer", null)))
        val provider = requireNotNull(context.packageManager.resolveContentProvider(requireNotNull(fixture.authority), 0))
        assertNotEquals(Process.myUid(), provider.applicationInfo.uid)
        assertFalse(MediaStore.canManageMedia(context))
        assertTrue(context.getDatabasePath(RECOVERY_DB).exists())
        val reader = RepairInventoryReader(context)
        val reopened = Room.databaseBuilder(context, AppDatabase::class.java, RECOVERY_DB).build()
        try {
            val dao = reopened.dao()
            val entry = dao.unresolvedRepairJournals().single()
            assertEquals(prefs.getString("operation", null), entry.operationId)
            assertEquals(selected.toString(), entry.photoUri)
            assertEquals("REINDEX_RETURNED", entry.stage)
            val plan = entry.plan()
            val before = plan.before
            assertTrue(before.folder.startsWith("Pictures/SPCD24Foreign_"))
            assertEquals("date_probe.jpg", before.name)
            assertFalse(MediaBatchRuntime.busy.value)
            val selectedGrant = granted(selected)
            val peerGrant = granted(peer)
            if ((rebooted && selectedGrant) || peerGrant)
                Log.i(TAG, "FOREIGN_RECOVERY_FAILURE stage=post_restart_grant selected=$selectedGrant peer=$peerGrant")
            if (rebooted) assertFalse("Selected write grant survived reboot", selectedGrant)
            assertFalse("Unexpected peer write grant", peerGrant)
            // Report the exact refusal from this single original read-only
            // attempt. A process restart is not a reboot. Never retry writes.
            val boundary = if (rebooted) "reboot" else "process-restart"
            suspend fun requiredSnapshot(uri: Uri, role: String): com.marios.swipephotocleaner.core.RepairSnapshot {
                var refusal = "none"
                val observed = reader.snapshot(uri, onRefusal = { reason -> refusal = reason })
                return requireNotNull(observed) {
                    "Recovery snapshot unavailable: boundary=$boundary role=$role reason=$refusal " +
                        "photoAccess=${mediaReadAccess(context, com.marios.swipephotocleaner.core.MediaKind.PHOTO).name} " +
                        "originalAccess=${context.checkSelfPermission(android.Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED} " +
                        "writeGrant=${granted(uri)}"
                }
            }
            val expected = requiredSnapshot(selected, "selected")
            val peerBefore = requiredSnapshot(peer, "peer")
            if (!before.sameIncarnation(expected.file) &&
                !(rebooted && before.device != expected.file.device &&
                    before.sameIncarnation(expected.file.copy(device = before.device)))) {
                val b = expected.file
                Log.i(TAG, "FOREIGN_RECOVERY_FAILURE stage=post_reboot_identity version=" +
                    (before.version == b.version) + " added_generation=" + (before.addedGeneration == b.addedGeneration) +
                    " generation=" + (entry.reindexReturnedGeneration == b.generation) +
                    " device=" + (before.device == b.device) + " inode=" + (before.inode == b.inode) +
                    " bytes=" + (before.sha256 == b.sha256) + " size=" + (before.size == b.size) +
                    " mtime=" + (before.mtimeMs == b.mtimeMs))
            }
            assertEquals(before.folder, peerBefore.file.folder)
            assertEquals("reindex_peer.jpg", peerBefore.file.name)
            assertEquals(setOf(selected.toString(), peer.toString()), expected.inventory.indexedNames.keys)
            assertEquals(expected.inventory, peerBefore.inventory)
            val metadata = listOf(selected, peer).associateWith { reindexMetadata(it) }
            val selectedExact = prefs.getString("selectedEvidence", null) == fixtureEvidence(expected, metadata.getValue(selected))
            val peerExact = prefs.getString("peerEvidence", null) == fixtureEvidence(peerBefore, metadata.getValue(peer))
            if (rebooted) {
                val s = compareRemountWitness("selected", requireNotNull(prefs.getString("selectedRemount", null)),
                    remountWitness(expected.file))
                val p = compareRemountWitness("peer", requireNotNull(prefs.getString("peerRemount", null)),
                    remountWitness(peerBefore.file))
                Log.i(TAG, "FOREIGN_RECOVERY_REMOUNT_WITNESS $s $p read_only=true")
            }
            if (rebooted && before.device != expected.file.device) {
                // All fields except the observed device number must still
                // match for this specific diagnostic classification.
                assertTrue(before.sameIncarnation(expected.file.copy(device = before.device)))
                assertFalse(selectedExact)
                assertEquals(prefs.getString("selectedWithoutDevice", null),
                    fixtureEvidence(expected, metadata.getValue(selected), includeDevice = false))
                assertEquals(prefs.getString("peerWithoutDevice", null),
                    fixtureEvidence(peerBefore, metadata.getValue(peer), includeDevice = false))
                assertFalse(reconcileReturnedReindex(context, dao, entry))
                assertFalse(reconcileInterruptedRepairs(context, dao))
                assertEquals(listOf(entry), dao.unresolvedRepairJournals())
                assertTrue(dao.hasUnresolvedRepairJournal())
                assertFalse(dao.prepareRepairJournal(entry.copy(operationId = "reboot-fence", stage = "PREPARED",
                    updatedAtMs = entry.createdAtMs, reindexReturnedGeneration = null)))
                assertEquals(expected, reader.snapshot(selected))
                assertEquals(peerBefore, reader.snapshot(peer))
                assertTrue(metadata.all { (uri, values) -> reindexMetadata(uri) == values })
                assertFalse(granted(selected))
                assertFalse(granted(peer))
                Log.i(TAG, "FOREIGN_RECOVERY_REBOOT_FENCED device_changed=true other_evidence_exact=true grant_absent=true journal_retained=true replay_refused=true recovery_verified=false")
                // Leave unresolved synthetic fixtures and Room intact on
                // this disposable emulator. Never fake terminal recovery.
                return
            }
            assertTrue("Selected incarnation changed", before.sameIncarnation(expected.file))
            if (!selectedExact || !peerExact)
                Log.i(TAG, "FOREIGN_RECOVERY_FAILURE stage=post_reboot_evidence selected=$selectedExact peer=$peerExact")
            assertTrue("Selected readback changed after reboot", selectedExact)
            assertTrue("Peer readback changed after reboot", peerExact)
            assertTrue(com.marios.swipephotocleaner.core.matchesReturnedReindex(plan,
                entry.reindexEvidenceFingerprint, entry.reindexReturnedGeneration, expected,
                metadata.getValue(selected), scannerMayBeOutstanding = false))
            Log.i(TAG, "FOREIGN_RECOVERY_REOPEN exact_returned=true selected_grant=" +
                (if (selectedGrant) "present" else "absent") + " peer_grant=absent")
            assertFalse(reconcileReturnedReindex(context, dao, entry.copy(stage = "REINDEX_INTENT")))
            assertFalse(reconcileReturnedReindex(context, dao, entry.copy(reindexReturnedGeneration = null)))
            val owner = requireNotNull(MediaBatchRuntime.reserveIndexRefresh())
            try { assertFalse(reconcileReturnedReindex(context, dao, entry)) }
            finally { MediaBatchRuntime.finish(owner, "Synthetic concurrent reservation released.") }
            // Corrupt only the disposable journal, never the media. A valid
            // but different fingerprint must fail actual independent readback.
            reopened.openHelper.writableDatabase.execSQL(
                "UPDATE repair_journal SET reindexEvidenceFingerprint = ? WHERE operationId = ?",
                arrayOf("v1:" + "0".repeat(64), entry.operationId))
            val corrupted = requireNotNull(dao.repairJournalFor(entry.operationId))
            assertFalse(reconcileReturnedReindex(context, dao, corrupted))
            assertFalse(reconcileInterruptedRepairs(context, dao))
            assertEquals(corrupted, dao.repairJournalFor(entry.operationId))
            assertEquals(expected, reader.snapshot(selected, before))
            reopened.openHelper.writableDatabase.execSQL(
                "UPDATE repair_journal SET reindexEvidenceFingerprint = ? WHERE operationId = ?",
                arrayOf(entry.reindexEvidenceFingerprint, entry.operationId))
            assertEquals(entry, dao.repairJournalFor(entry.operationId))
            // A second unresolved row must not be silently adopted or
            // closed by read-only recovery, even when media is unchanged.
            val extra = entry.copy(operationId = "recovery-second-row", stage = "PREPARED",
                updatedAtMs = entry.createdAtMs, reindexReturnedGeneration = null)
            assertTrue(dao.insertRepairJournal(extra) != -1L)
            assertFalse(reconcileReturnedReindex(context, dao, entry))
            assertFalse(reconcileInterruptedRepairs(context, dao))
            assertEquals(entry, dao.repairJournalFor(entry.operationId))
            assertEquals(extra, dao.repairJournalFor(extra.operationId))
            assertEquals(expected, reader.snapshot(selected, before))
            assertEquals(peerBefore, reader.snapshot(peer))
            reopened.openHelper.writableDatabase.execSQL(
                "DELETE FROM repair_journal WHERE operationId = ?", arrayOf(extra.operationId))
            assertEquals(listOf(entry), dao.unresolvedRepairJournals())
            Log.i(TAG, "FOREIGN_RECOVERY_REFUSALS intent_legacy_busy_corrupt=true unchanged=true")
            // A stale explicit refresh must neither adopt another row nor
            // finish after its reservation/current-revision proof is lost.
            assertNull(recheckInterruptedRepairOnRefresh(context, dao) { false })
            assertFalse(reconcileInterruptedRepairs(context, dao,
                expected = entry.copy(operationId = "different-recovery-row")))
            assertEquals(false, recheckInterruptedRepairOnRefresh(context, dao) {
                !MediaBatchRuntime.busy.value
            })
            assertEquals(listOf(entry), dao.unresolvedRepairJournals())
            assertEquals(expected, reader.snapshot(selected, before))
            assertEquals(peerBefore, reader.snapshot(peer))
            assertEquals(selectedGrant, granted(selected))
            assertFalse(granted(peer))
            assertEquals(true, recheckInterruptedRepairOnRefresh(context, dao) { true })
            val closed = requireNotNull(dao.repairJournalFor(entry.operationId))
            assertEquals(entry.copy(stage = "VERIFIED", updatedAtMs = closed.updatedAtMs), closed)
            assertFalse(dao.hasUnresolvedRepairJournal())
            assertFalse(reconcileReturnedReindex(context, dao, entry))
            assertTrue(reconcileInterruptedRepairs(context, dao))

            // A PREPARED record still needs fresh exact original readback.
            // Use the old synthetic selected plan after its verified reindex:
            // the selected row changed, so startup must retain the stale fence.
            val stalePrepared = entry.copy(operationId = "startup-stale-prepared", stage = "PREPARED",
                updatedAtMs = entry.createdAtMs, reindexReturnedGeneration = null)
            assertTrue(dao.prepareRepairJournal(stalePrepared))
            assertFalse(reconcileInterruptedRepairs(context, dao))
            assertEquals(listOf(stalePrepared), dao.unresolvedRepairJournals())
            reopened.openHelper.writableDatabase.execSQL(
                "DELETE FROM repair_journal WHERE operationId = ?", arrayOf(stalePrepared.operationId))

            // Construct a separate, never-executed synthetic peer plan using
            // actual current file and inventory evidence. Its target is only
            // a valid test value; no provider call or consent is requested.
            val peerTarget = minOf(requireNotNull(plan.targetCaptureMs), peerBefore.file.mtimeMs)
                .let { if (it == peerBefore.file.captureMs) it - 1L else it }
            val peerPlan = plan.copy(before = peerBefore.file, targetCaptureMs = peerTarget)
            assertTrue(peerPlan.valid())
            val peerFingerprint = requireNotNull(com.marios.swipephotocleaner.core.reindexEvidenceFingerprint(
                peerPlan, peerBefore.inventory, metadata.getValue(peer)))
            val prepared = RepairJournalEntry.prepared("startup-exact-prepared", peerPlan,
                System.currentTimeMillis(), peerFingerprint)
            assertTrue(dao.prepareRepairJournal(prepared))
            val busyOwner = requireNotNull(MediaBatchRuntime.reserveIndexRefresh())
            try {
                assertFalse(reconcileInterruptedRepairs(context, dao))
                assertEquals(listOf(prepared), dao.unresolvedRepairJournals())
            } finally { MediaBatchRuntime.finish(busyOwner, "Synthetic concurrent reservation released.") }
            val duplicatePrepared = prepared.copy(operationId = "startup-duplicate-prepared")
            assertTrue(dao.insertRepairJournal(duplicatePrepared) != -1L)
            assertFalse(reconcileInterruptedRepairs(context, dao))
            assertEquals(setOf(prepared, duplicatePrepared), dao.unresolvedRepairJournals().toSet())
            reopened.openHelper.writableDatabase.execSQL(
                "DELETE FROM repair_journal WHERE operationId = ?", arrayOf(duplicatePrepared.operationId))
            assertTrue(reconcileInterruptedRepairs(context, dao))
            val noWrite = requireNotNull(dao.repairJournalFor(prepared.operationId))
            assertEquals(prepared.copy(stage = "UNCHANGED", updatedAtMs = noWrite.updatedAtMs), noWrite)
            assertEquals(closed, dao.repairJournalFor(entry.operationId))
            assertFalse(dao.hasUnresolvedRepairJournal())
            assertTrue(reconcileInterruptedRepairs(context, dao))
            assertEquals(noWrite, dao.repairJournalFor(prepared.operationId))
            assertNull(recheckInterruptedRepairOnRefresh(context, dao) { true })
            assertEquals("Recovery must not change write grant state", selectedGrant, granted(selected))
            assertFalse(granted(peer))
            assertEquals(expected, reader.snapshot(selected, before))
            assertEquals(peerBefore, reader.snapshot(peer))
            assertTrue(metadata.all { (uri, values) -> reindexMetadata(uri) == values })
            Log.i(TAG, "FOREIGN_RECOVERY_CLOSED terminal=VERIFIED exact_generation=true grant_unchanged=true replay_refused=true explicit_recheck=true stale_guard_refused=true prepared_no_write=true")
        } finally { reopened.close() }
        assertTrue(context.deleteDatabase(RECOVERY_DB))
        assertTrue(prefs.edit().clear().commit())
        for (uri in listOf(selected, peer)) {
            val cleaned = requireNotNull(resolver.call(fixture, "cleanup", uri.toString(), null))
            assertEquals(1, cleaned.getInt("deleted"))
        }
        Log.i(TAG, "FOREIGN_RECOVERY_PROBE verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true publication_preserved=true reboot_resume=$rebooted external_samsung=NOT_RUN")
    }

    /** Actual same-boot host force-stop before durable RETURNED. Even exact
     * intended readback cannot promote an unreturned intent to success. */
    suspend fun resumeKilledReindex() {
        val prefs = context.getSharedPreferences(RECOVERY_PREFS, Context.MODE_PRIVATE)
        assertEquals(setOf("operation", "selected", "peer", "selectedEvidence", "peerEvidence",
            "fingerprint", "startPid"), prefs.all.keys)
        val oldPid = prefs.getInt("startPid", 0)
        assertTrue(oldPid > 0)
        assertNotEquals(oldPid, Process.myPid())
        val selected = Uri.parse(requireNotNull(prefs.getString("selected", null)))
        val peer = Uri.parse(requireNotNull(prefs.getString("peer", null)))
        assertNotEquals(selected, peer)
        assertFalse(granted(selected))
        assertFalse(granted(peer))
        assertFalse(MediaStore.canManageMedia(context))
        assertFalse(MediaBatchRuntime.busy.value)
        assertTrue(context.getDatabasePath(RECOVERY_DB).exists())
        val reader = RepairInventoryReader(context)
        val db = Room.databaseBuilder(context, AppDatabase::class.java, RECOVERY_DB).build()
        try {
            val dao = db.dao()
            val entry = dao.unresolvedRepairJournals().single()
            assertEquals(prefs.getString("operation", null), entry.operationId)
            assertEquals(selected.toString(), entry.photoUri)
            assertEquals("REINDEX_INTENT", entry.stage)
            assertNull(entry.reindexReturnedGeneration)
            assertEquals(prefs.getString("fingerprint", null), entry.reindexEvidenceFingerprint)
            assertTrue(com.marios.swipephotocleaner.core.validReindexEvidenceFingerprint(entry.reindexEvidenceFingerprint))
            val plan = entry.plan()
            assertTrue(plan.providerReindex)
            assertTrue(plan.before.folder.startsWith("Pictures/SPCD24Foreign_"))
            val observed = requireNotNull(reader.snapshot(selected, plan.before))
            val other = requireNotNull(reader.snapshot(peer))
            assertEquals(RepairObservation.INTENDED_STATE_OBSERVED, observeRepair(plan, observed.file, false))
            assertEquals(observed.inventory, other.inventory)
            assertEquals(setOf(selected.toString(), peer.toString()), observed.inventory.indexedNames.keys)
            assertEquals("reindex_peer.jpg", other.file.name)
            val metadata = listOf(selected, peer).associateWith { reindexMetadata(it) }
            assertEquals(prefs.getString("selectedEvidence", null),
                fixtureEvidence(observed, metadata.getValue(selected)))
            assertEquals(prefs.getString("peerEvidence", null),
                fixtureEvidence(other, metadata.getValue(peer)))
            assertFalse(reconcileReturnedReindex(context, dao, entry))
            assertFalse(reconcileInterruptedRepairs(context, dao))
            assertFalse(reconcileReturnedReindex(context, dao, entry.copy(stage = "REINDEX_RETURNED",
                reindexReturnedGeneration = observed.file.generation)))
            assertFalse(dao.advanceRepairJournal(entry.operationId, "REINDEX_INTENT", "VERIFIED",
                maxOf(entry.updatedAtMs, System.currentTimeMillis())))
            assertFalse(dao.prepareRepairJournal(entry.copy(operationId = "kill-replay", stage = "PREPARED",
                updatedAtMs = entry.createdAtMs)))
            assertEquals(listOf(entry), dao.unresolvedRepairJournals())
            assertEquals(observed, reader.snapshot(selected, plan.before))
            assertEquals(other, reader.snapshot(peer))
            assertTrue(metadata.all { (uri, values) -> reindexMetadata(uri) == values })
            assertFalse(granted(selected))
            assertFalse(granted(peer))
            assertFalse(MediaBatchRuntime.busy.value)
            Log.i(TAG, "FOREIGN_KILL_FENCED old_pid=$oldPid new_pid=" + Process.myPid() +
                " stage=REINDEX_INTENT exact=true grants_absent=true journal_retained=true replay_refused=true")
        } finally { db.close() }
        // Retain unresolved disposable fixtures and journal.
        Log.i(TAG, "FOREIGN_KILL_PROBE safety_fence=true recovery_verified=false external_samsung=NOT_RUN")
    }

    /** Test-only lossless equality serialization of bounded synthetic evidence.
     * Arrays preserve null, strings and exact numeric fields; no personal data. */
    private fun fixtureEvidence(snapshot: com.marios.swipephotocleaner.core.RepairSnapshot,
        metadata: Map<String, String?>, includeDevice: Boolean = true): String {
        val b = snapshot.file
        val inv = snapshot.inventory
        check(inv.protectedPeers.isEmpty())
        fun array(values: Iterable<Any?>): org.json.JSONArray = org.json.JSONArray().apply {
            for (value in values) put(value ?: org.json.JSONObject.NULL)
        }
        return array(listOf(
            array(listOf(b.uri, b.rowId, b.volume, b.folder, b.name, b.absolutePath, b.mime,
                b.version, b.addedGeneration, b.generation, b.addedMs, b.captureMs, b.modifiedMs,
                b.size, b.device.takeIf { includeDevice }, b.inode, b.mtimeMs, b.sha256)),
            array(inv.diskNames.sorted()),
            array(inv.indexedNames.toSortedMap().map { (uri, name) -> array(listOf(uri, name)) }),
            array(metadata.toSortedMap().map { (key, value) -> array(listOf(key, value)) })
        )).toString()
    }

    private fun reindexMetadata(uri: Uri): Map<String, String?> {
        val columns = arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
            MediaStore.MediaColumns.IS_PENDING, MediaStore.MediaColumns.IS_TRASHED,
            MediaStore.MediaColumns.IS_FAVORITE, MediaStore.MediaColumns.DATE_EXPIRES,
            MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT,
            MediaStore.MediaColumns.ORIENTATION, MediaStore.MediaColumns.TITLE,
            MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.DATE_MODIFIED)
        return requireNotNull(resolver.query(uri, columns, null, null, null)).use { cursor ->
            assertTrue(cursor.moveToFirst())
            val result = columns.mapIndexed { index, name ->
                name to if (cursor.isNull(index)) null else cursor.getString(index)
            }.toMap()
            assertFalse(cursor.moveToNext())
            result
        }
    }

    private fun granted(uri: Uri): Boolean =
        context.checkUriPermission(uri, Process.myPid(), Process.myUid(),
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** Keep the actual granting Activity alive for the entire execution.
     * Never substitute a fabricated RESULT_OK for native consent. */
    private suspend fun withActualConsent(sender: IntentSender, approve: Boolean,
        bridgeIntent: PendingIntent? = null, onResult: suspend (Int) -> Unit) {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        ConsentProbeActivity.results.clear()
        val scenario = ActivityScenario.launch<ConsentProbeActivity>(Intent(context, ConsentProbeActivity::class.java))
        try {
            val bridgeResult = CompletableDeferred<Int>()
            scenario.onActivity { activity ->
                if (bridgeIntent == null) activity.ask(sender)
                else activity.lifecycleScope.launch {
                    try {
                        bridgeResult.complete(com.marios.swipephotocleaner.ui.awaitRepairActivityConsent(
                            activity.activityResultRegistry, activity.lifecycle, bridgeIntent))
                    } catch (failure: Exception) {
                        bridgeResult.completeExceptionally(failure)
                    }
                }
            }
            val buttonId = if (approve) "button1" else "button2"
            val label = if (approve) "Allow" else "Cancel"
            val action = device.wait(Until.findObject(By.res("android", buttonId)), 12_000)
                ?: device.wait(Until.findObject(By.text(label)), 4_000)
                ?: if (!approve) device.wait(Until.findObject(By.text("Don't allow")), 4_000) else null
            assertNotNull("Expected actual Android write consent dialog", action)
            assertNotEquals(context.packageName, device.currentPackageName)
            assertTrue(requireNotNull(action).isEnabled)
            action.click()
            val first = if (bridgeIntent == null) ConsentProbeActivity.results.poll(2, TimeUnit.SECONDS)
                else withTimeoutOrNull(2_000) { bridgeResult.await() }
            val actual = first ?: run {
                val sameDialog = device.findObject(By.res("android", buttonId))
                    ?: device.findObject(By.text(label))
                if (sameDialog != null && sameDialog.isEnabled && device.currentPackageName != context.packageName)
                    sameDialog.click()
                if (bridgeIntent == null) requireNotNull(ConsentProbeActivity.results.poll(18, TimeUnit.SECONDS))
                else withTimeout(18_000) { bridgeResult.await() }
            }
            if (bridgeIntent != null)
                Log.i(TAG, "FOREIGN_ANDROID_CONSENT approve=$approve result=$actual bridge=activity")
            else Log.i(TAG, "FOREIGN_ANDROID_CONSENT approve=$approve result=$actual")
            onResult(actual)
        } finally { scenario.close() }
    }

    private companion object {
        const val TAG = "SPC_D24_FOREIGN"
        const val RECOVERY_DB = "d24-recovery-reboot.db"
        const val RECOVERY_PREFS = "d24-recovery-reboot"
    }
}
