package com.marios.swipephotocleaner.data

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.MediaStore
import android.util.Log
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.marios.swipephotocleaner.core.DateRepairScope
import com.marios.swipephotocleaner.core.RepairExecutionResult
import com.marios.swipephotocleaner.core.RepairObservation
import com.marios.swipephotocleaner.core.observeRepair
import com.marios.swipephotocleaner.testsupport.ConsentProbeActivity
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import org.junit.Assert.*

/** Actual separate-UID consent and exact executor diagnostic. No production
 * feature enablement; fixture owner alone creates and cleans synthetic media. */
internal class RepairForeignCapabilityProbe(private val context: Context) {
    private val resolver = context.contentResolver
    private val fixture = Uri.parse("content://com.marios.swipephotocleaner.m06fixture")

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
            val denied = requireNotNull(coordinator.request(review) { true })
            assertNull("Only one live consent request", coordinator.request(review) { true })
            withActualConsent(denied, approve = false) { result ->
                assertEquals(Activity.RESULT_CANCELED, result)
                assertEquals(RepairExecutionResult.REFUSED, coordinator.complete(denied, result) { true })
            }
            assertFalse(dao.hasUnresolvedRepairJournal())
            assertFalse(granted(selected.uri))
            assertEquals(review.snapshot, reader.snapshot(selected.uri, review.plan.before, mode == "burst"))
            assertEquals(RepairExecutionResult.REFUSED, coordinator.complete(denied, Activity.RESULT_OK) { true })
            Log.i(TAG, "FOREIGN_REPAIR_DENIAL no_journal=true bytes_unchanged=true replay_rejected=true mode=$mode")
            val approved = requireNotNull(coordinator.request(review) { true })
            withActualConsent(approved, approve = true) { result ->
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

    private fun granted(uri: Uri): Boolean =
        context.checkUriPermission(uri, Process.myPid(), Process.myUid(),
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** Keep the actual granting Activity alive for the entire execution.
     * Never substitute a fabricated RESULT_OK for native consent. */
    private suspend fun withActualConsent(request: RepairConsentRequest, approve: Boolean,
        onResult: suspend (Int) -> Unit) {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        ConsentProbeActivity.results.clear()
        val scenario = ActivityScenario.launch<ConsentProbeActivity>(Intent(context, ConsentProbeActivity::class.java))
        try {
            scenario.onActivity { it.ask(request.intent.intentSender) }
            val buttonId = if (approve) "button1" else "button2"
            val label = if (approve) "Allow" else "Cancel"
            val action = device.wait(Until.findObject(By.res("android", buttonId)), 12_000)
                ?: device.wait(Until.findObject(By.text(label)), 4_000)
                ?: if (!approve) device.wait(Until.findObject(By.text("Don't allow")), 4_000) else null
            assertNotNull("Expected actual Android write consent dialog", action)
            assertNotEquals(context.packageName, device.currentPackageName)
            assertTrue(requireNotNull(action).isEnabled)
            action.click()
            val first = ConsentProbeActivity.results.poll(2, TimeUnit.SECONDS)
            val actual = first ?: run {
                val sameDialog = device.findObject(By.res("android", buttonId))
                    ?: device.findObject(By.text(label))
                if (sameDialog != null && sameDialog.isEnabled && device.currentPackageName != context.packageName)
                    sameDialog.click()
                requireNotNull(ConsentProbeActivity.results.poll(18, TimeUnit.SECONDS))
            }
            Log.i(TAG, "FOREIGN_ANDROID_CONSENT approve=$approve result=$actual")
            onResult(actual)
        } finally { scenario.close() }
    }

    private companion object { const val TAG = "SPC_D24_FOREIGN" }
}
