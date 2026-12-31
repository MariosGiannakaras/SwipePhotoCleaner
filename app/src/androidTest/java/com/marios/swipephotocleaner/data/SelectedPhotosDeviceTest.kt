package com.marios.swipephotocleaner.data

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.net.Uri
import android.provider.MediaStore
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.marios.swipephotocleaner.testsupport.ConsentProbeActivity
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.marios.swipephotocleaner.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

/**
 * Standalone synthetic-only Android 35 selected-photo permission scenario.
 * The CI runner must revoke READ_MEDIA_IMAGES and VISUAL_USER_SELECTED via
 * adb before this test starts. It is excluded from the default Gradle suite.
 */
@RunWith(AndroidJUnit4::class)
class SelectedPhotosDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val resolver = context.contentResolver
    private val fixtureAuthority = "com.marios.swipephotocleaner.m06fixture"
    private val fixture = Uri.parse("content://" + fixtureAuthority)

    private fun foreground(): String {
        // The native permission/photo picker replaces its entire node tree
        // during transitions. An individual UiObject2 can become stale
        // between findObjects and getText. Diagnostics must never abort the
        // actual screenshot/URI assertion.
        fun labels(selector: androidx.test.uiautomator.BySelector): List<String> =
            runCatching { device.findObjects(selector) }.getOrDefault(emptyList())
                .take(25).mapNotNull { node ->
                    runCatching { node.text?.takeIf { it.isNotBlank() } }.getOrNull()
                }
        val pkg = runCatching { device.currentPackageName }.getOrNull()
        return "package=" + pkg +
            " labels=" + labels(By.clazz("android.widget.TextView")) +
            " buttons=" + labels(By.clazz("android.widget.Button"))
    }

    private data class PickerSelectionObservation(
        val count: Int, val preview: Boolean, val done: Rect?
    )

    /** Actual Android 37 Google Photo Picker permission-management mode.
     * Count and Done belong to the same freshly observed system window.
     * Do not substitute generic button matching or infer selection from a tap. */
    private fun pickerSelectionObservation(): PickerSelectionObservation? {
        val pickerPackage = "com.google.android.photopicker"
        if (device.currentPackageName != pickerPackage) return null
        val root = freshNativeRoot(instrumentation.uiAutomation) ?: return null
        val counts = mutableListOf<Int>()
        var header = false
        var previews = 0
        val done = mutableListOf<Rect?>()
        fun visit(node: AccessibilityNodeInfo) {
            if (node.packageName?.toString() == pickerPackage && node.isVisibleToUser) {
                val label = node.text?.toString()
                when (label) {
                    "Manage the photos and videos SwipePhotoCleaner has access to" -> header = true
                    "Preview" -> previews++
                    "Done" -> done.add(Rect().also { node.getBoundsInScreen(it) }
                        .takeIf { node.isEnabled && !it.isEmpty })
                    else -> label?.toIntOrNull()?.let { counts.add(it) }
                }
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                try { visit(child) } finally { child.recycle() }
            }
        }
        try {
            if (root.packageName?.toString() != pickerPackage) return null
            visit(root)
        } finally { root.recycle() }
        val count = counts.singleOrNull() ?: return null
        if (!header || previews > 1 || done.size != 1 ||
            device.currentPackageName != pickerPackage) return null
        return PickerSelectionObservation(count, previews == 1, done.single())
    }

    private fun awaitPickerSelection(count: Int): PickerSelectionObservation {
        val deadline = SystemClock.uptimeMillis() + 15_000L
        var previous: PickerSelectionObservation? = null
        do {
            val current = pickerSelectionObservation()
            if (current != null && current == previous && current.count == count &&
                current.preview == (count == 1) && (count == 0 || current.done != null)) {
                return current
            }
            previous = current
            SystemClock.sleep(150)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Native Google picker must show exact selection count $count; " +
            "observed=$previous; " + foreground())
    }

    private fun greenThumbnail(): Pair<Int, Int>? {
        val png = File(context.cacheDir, "m06-selected-synthetic-picker.png")
        try {
            val deadline = SystemClock.uptimeMillis() + 20_000
            var previous: Pair<String, Pair<Int, Int>>? = null
            while (SystemClock.uptimeMillis() < deadline) {
                val foregroundPackage = device.currentPackageName
                var candidate: Pair<Int, Int>? = null
                // A failed screenshot must not leave the previous PNG as a
                // new observation; confirm foreground on both sides.
                png.delete()
                if (device.takeScreenshot(png) && !foregroundPackage.isNullOrBlank() &&
                    foregroundPackage != context.packageName &&
                    device.currentPackageName == foregroundPackage) {
                    val bitmap = BitmapFactory.decodeFile(png.absolutePath)
                    if (bitmap != null) {
                        try {
                            fun green(x: Int, y: Int): Boolean {
                                val p = bitmap.getPixel(x, y)
                                return Color.green(p) > 140 &&
                                    Color.red(p) < 100 && Color.blue(p) < 100
                            }
                            // Require an interior patch of the synthetic
                            // thumbnail, not its edge or a small green icon.
                            search@ for (y in 60 until bitmap.height - 60 step 12) {
                                for (x in bitmap.width / 20 until bitmap.width * 19 / 20 step 12) {
                                    if (x < 36 || y < 36 || x + 36 >= bitmap.width ||
                                        y + 36 >= bitmap.height) continue
                                    if (green(x, y) && green(x - 24, y) &&
                                        green(x + 24, y) && green(x, y - 24) &&
                                        green(x, y + 24)) {
                                        candidate = Pair(x, y)
                                        break@search
                                    }
                                }
                            }
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
                val observed = candidate?.let { point -> foregroundPackage?.let { it to point } }
                if (observed != null && observed == previous) return observed.second
                previous = observed
                SystemClock.sleep(300)
            }
            // This is a disposable emulator with only test-created foreign
            // JPEGs. Record the actual native sheet, rather than guessing a
            // widget label or treating missing green pixels as a product bug.
            if (png.exists()) {
                Log.i("M06_PARTIAL", "M06_SELECTED_PICKER_PNG_BASE64_BEGIN")
                Base64.encodeToString(png.readBytes(), Base64.NO_WRAP)
                    .chunked(480).forEach { Log.i("M06_PARTIAL", "PNG_CHUNK:" + it) }
                Log.i("M06_PARTIAL", "M06_SELECTED_PICKER_PNG_BASE64_END")
            }
            Log.i("M06_PARTIAL", "M06_SELECTED_PICKER_FOREGROUND: " + foreground())
            return null
        } finally {
            png.delete()
        }
    }

    /**
     * Separate adb-orchestrated sessions: a queue in disk-backed Room must
     * survive real Android full-media permission revocation and restoration.
     * All media belongs to the separate-UID synthetic fixture provider.
     */
    private fun persistedRevocationFixture() =
        context.getSharedPreferences("m06_real_permission_revocation", Context.MODE_PRIVATE)

    private fun photoDigest(uri: Uri): String {
        val hash = MessageDigest.getInstance("SHA-256")
        requireNotNull(resolver.openInputStream(uri)).use { stream ->
            val chunk = ByteArray(8192)
            while (true) {
                val size = stream.read(chunk)
                if (size < 0) break
                hash.update(chunk, 0, size)
            }
        }
        return hash.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 255) }
    }

    private suspend fun stageDurableQueuedPhotoBeforeRealRevocation(readPermission: String = Manifest.permission.READ_MEDIA_IMAGES) {
        val prefs = persistedRevocationFixture()
        assertFalse("Old synthetic fixture must not be reused", prefs.contains("uri"))
        assertEquals(PackageManager.PERMISSION_GRANTED,
            ContextCompat.checkSelfPermission(context, readPermission))
        val created = requireNotNull(resolver.call(fixture, "create", null, null))
        val uri = Uri.parse(requireNotNull(created.getString("uri")))
        val gallery = MediaCatalog(context).loadPhotos()
        val photo = requireNotNull(gallery.firstOrNull { it.uri == uri }) {
            "Foreign JPEG missing from full-access provider before revocation"
        }
        val digest = photoDigest(uri)
        val decision = PendingDecision(
            photoUri = uri.toString(),
            destinationPath = "Pictures/M06RevokedAccessSorted/",
            target = "folder",
            originalPath = photo.path,
            sourceVolume = photo.volume,
            originalName = photo.name,
            captureMs = photo.captureMs,
            modifiedMs = photo.modifiedMs,
            sourceSize = photo.size, sourceGeneration = photo.generation,
                sourceVersion = photo.databaseVersion, sourceAddedGeneration = photo.addedGeneration
        )
        AppDatabase.get(context).dao().savePending(decision)
        assertTrue("Room/fixture markers must be durable across OS permission change",
            prefs.edit().putString("uri", uri.toString())
                .putString("sha256", digest)
                .putString("originalPath", photo.path)
                .putString("originalName", photo.name).commit())
        println("M06_REAL_REVOKE_STAGE_READY durable queued foreign synthetic JPEG")
    }

    private suspend fun verifyDurableQueueWhileReallyRevoked(readPermission: String = Manifest.permission.READ_MEDIA_IMAGES) {
        assertEquals(PackageManager.PERMISSION_DENIED,
            ContextCompat.checkSelfPermission(context, readPermission))
        if (android.os.Build.VERSION.SDK_INT >= 34)
            assertEquals(PackageManager.PERMISSION_DENIED,
                ContextCompat.checkSelfPermission(
                    context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
        val uri = Uri.parse(requireNotNull(persistedRevocationFixture().getString("uri", null)))
        val pending = requireNotNull(AppDatabase.get(context).dao().pendingFor(uri.toString())) {
            "Actual Android revocation must never lose the disk-backed queue"
        }
        assertEquals("pending", pending.operationState)
        val accessible = runCatching { MediaCatalog(context).loadPhotos() }.getOrDefault(emptyList())
        assertTrue("Revoked access must not expose foreign-owned JPEG",
            accessible.none { it.uri == uri })
        ActivityScenario.launch(MainActivity::class.java).use {
            assertNotNull("App must show denied-access prompt and preserve durable queue: " +
                foreground(), device.wait(Until.findObject(By.text("Grant photo access")), 20_000))
            requireNotNull(device.wait(Until.findObject(By.text("Manage pending and settings")), 8_000)).click()
            val (reviewX, reviewY) = awaitNativeAction(device, "homeAllPending", "Review all pending",
                enabled = true, minTargetDp = 48)
            assertTrue(device.click(reviewX, reviewY))
            assertNotNull(device.wait(Until.findObject(By.text("All pending")), 12_000))
            try {
                // Denied access is not deletion. The record is hidden from
                // execution but remains inspectable and explicitly removable.
                assertNotNull(device.wait(Until.findObject(By.text("1 unavailable entry")), 12_000))
                assertNotNull(device.wait(Until.findObject(By.text("No available pending media")), 12_000))
                awaitNativeAction(device, "reviewSelectionToggle", "Select", enabled = false,
                    stableForMs = 300)
                requireNotNull(device.wait(Until.findObject(By.res("reviewToggleUnavailable")), 8_000)).click()
                assertNotNull(device.wait(Until.findObject(By.text("Unavailable")), 8_000))
                assertFalse(device.hasObject(By.res("reviewExecute:move")))
                assertNotNull(device.wait(Until.findObject(By.res("reviewRemoveUnavailable")), 8_000))
                // No cleanup confirmation here; regrant must still restore
                // the exact original durable pending decision.

            } catch (failure: AssertionError) {
                // Capture before the ActivityScenario closes; post-test
                // launcher pixels would not diagnose the actual Review state.
                runCatching { device.executeShellCommand(
                    "screencap -p /data/local/tmp/spc-revoke-diagnostic.png") }
                throw AssertionError(failure.message + "; " + foreground(), failure)
            }
        }
        assertEquals(pending, AppDatabase.get(context).dao().pendingFor(uri.toString()))
        println("M06_REAL_REVOKE_DENIED_PASS URI inaccessible, durable pending row intact")
    }

    private suspend fun verifyQueuedPhotoAfterActualRegrant(readPermission: String = Manifest.permission.READ_MEDIA_IMAGES) {
        val prefs = persistedRevocationFixture()
        val uri = Uri.parse(requireNotNull(prefs.getString("uri", null)))
        val expectedHash = requireNotNull(prefs.getString("sha256", null))
        val originalPath = requireNotNull(prefs.getString("originalPath", null))
        val originalName = requireNotNull(prefs.getString("originalName", null))
        val dao = AppDatabase.get(context).dao()
        try {
            assertEquals(PackageManager.PERMISSION_GRANTED,
                ContextCompat.checkSelfPermission(context, readPermission))
            val pending = requireNotNull(dao.pendingFor(uri.toString()))
            assertEquals("Restored access must not auto-execute user decision",
                "pending", pending.operationState)
            val deadline = SystemClock.uptimeMillis() + 20_000L
            var photo: GalleryPhoto? = null
            while (SystemClock.uptimeMillis() < deadline && photo == null) {
                photo = MediaCatalog(context).loadPhotos().firstOrNull { it.uri == uri }
                if (photo == null) SystemClock.sleep(180)
            }
            val restored = requireNotNull(photo) {
                "Previously inaccessible foreign photo must reappear after actual OS regrant"
            }
            assertEquals(originalPath, restored.path)
            assertEquals(originalName, restored.name)
            assertEquals(expectedHash, photoDigest(uri))
            assertEquals(pending, dao.pendingFor(uri.toString()))
            println("M06_REAL_REVOKE_REGRANT_PASS original JPEG and queued decision preserved")
        } finally {
            dao.removePending(listOf(uri.toString()))
            val cleaned = requireNotNull(resolver.call(fixture, "cleanup", uri.toString(), null))
            assertEquals("Only the fixture's original UID may clean its own JPEG",
                1, cleaned.getInt("deleted"))
            prefs.edit().clear().commit()
        }
    }


    /**
     * Isolated external-adb phase: queue a different-UID synthetic image and
     * hold a genuine OS write-consent sheet open. The shell revokes full
     * gallery access while this instrumentation remains inside the dialog.
     * The process may be killed by Android and is deliberately not expected
     * to finish this stage as an ordinary JUnit PASS.
     */
    private fun liveConsentPrefs() =
        context.getSharedPreferences("m06_live_consent_revoke", Context.MODE_PRIVATE)

    private suspend fun stageLiveConsentRevocation() {
        assertEquals(PackageManager.PERMISSION_GRANTED,
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES))
        val prefs = liveConsentPrefs()
        assertFalse("Stale live-consent test fixture", prefs.contains("uri"))
        assertNotNull("Different-UID fixture provider must exist",
            context.packageManager.resolveContentProvider(fixtureAuthority, 0))
        val created = requireNotNull(resolver.call(fixture, "create", null, null))
        val uri = Uri.parse(requireNotNull(created.getString("uri")))
        val photo = requireNotNull(MediaCatalog(context).loadPhotos().firstOrNull {
            it.uri == uri
        }) { "Synthetic foreign JPEG is unavailable before actual revoke" }
        val dao = AppDatabase.get(context).dao()
        val item = PendingDecision(
            photoUri = uri.toString(),
            destinationPath = "Pictures/M06LiveConsentRevoke/",
            target = "folder",
            originalPath = photo.path,
            sourceVolume = photo.volume,
            originalName = photo.name,
            captureMs = photo.captureMs,
            modifiedMs = photo.modifiedMs,
            sourceSize = photo.size, sourceGeneration = photo.generation,
                sourceVersion = photo.databaseVersion, sourceAddedGeneration = photo.addedGeneration
        )
        val digest = photoDigest(uri)
        dao.savePending(item)
        assertTrue("Cannot persist expected synthetic source metadata",
            prefs.edit().putString("uri", uri.toString())
                .putString("hash", digest)
                .putString("path", photo.path)
                .putString("name", photo.name)
                .putLong("size", photo.size).commit())

        // Identical debug-only probe used in the existing consent tests.
        val sender = MediaStore.createWriteRequest(resolver, listOf(uri)).intentSender
        val intent = Intent(context, ConsentProbeActivity::class.java)
        ConsentProbeActivity.results.clear()
        ActivityScenario.launch<ConsentProbeActivity>(intent).use { scenario ->
            scenario.onActivity { activity -> activity.ask(sender) }
            val positive = device.wait(
                Until.findObject(By.res("android", "button1")), 16_000
            ) ?: device.wait(Until.findObject(By.text("Allow")), 4_000)
            assertNotNull("Actual Android write-consent dialog did not open: " +
                foreground(), positive)
            assertNotEquals("Write consent must be an OS overlay",
                context.packageName, device.currentPackageName)
            assertTrue("No approval may be delivered before user interaction",
                ConsentProbeActivity.results.isEmpty())
            // External CI watches this marker and only then calls adb pm revoke.
            Log.i("M06_LIVE_CONSENT", "M06_LIVE_CONSENT_DIALOG_VISIBLE")
            // Do not click Allow/Cancel, simulate a result, or close the sheet.
            // OS revocation may terminate the entire instrumented target PID.
            SystemClock.sleep(70_000L)
            fail("Live dialog stage was not interrupted by external OS revocation")
        }
    }

    private suspend fun verifyLiveConsentDenied() {
        val prefs = liveConsentPrefs()
        val uri = Uri.parse(requireNotNull(prefs.getString("uri", null)))
        assertEquals(PackageManager.PERMISSION_DENIED,
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES))
        assertEquals(PackageManager.PERMISSION_DENIED,
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
        val pending = requireNotNull(AppDatabase.get(context).dao().pendingFor(uri.toString())) {
            "Revoking access while the OS consent dialog was open lost the queue"
        }
        assertEquals("pending", pending.operationState)
        assertEquals(prefs.getString("path", null), pending.originalPath)
        assertTrue("Revoked permission must hide separately owned synthetic media",
            MediaCatalog(context).loadPhotos().none { it.uri == uri })
        Log.i("M06_LIVE_CONSENT", "M06_LIVE_CONSENT_DENIED_VERIFIED")
    }

    private suspend fun verifyLiveConsentRestored() {
        val prefs = liveConsentPrefs()
        val uri = Uri.parse(requireNotNull(prefs.getString("uri", null)))
        val dao = AppDatabase.get(context).dao()
        try {
            assertEquals(PackageManager.PERMISSION_GRANTED,
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES))
            val row = requireNotNull(dao.pendingFor(uri.toString())) {
                "Unapproved system write request must stay pending after regrant"
            }
            assertEquals("pending", row.operationState)
            val deadline = SystemClock.uptimeMillis() + 20_000L
            var visible: GalleryPhoto? = null
            while (SystemClock.uptimeMillis() < deadline && visible == null) {
                visible = MediaCatalog(context).loadPhotos().firstOrNull { it.uri == uri }
                if (visible == null) SystemClock.sleep(180)
            }
            val photo = requireNotNull(visible) {
                "Original synthetic JPEG did not reappear after full access restored"
            }
            assertEquals(prefs.getString("path", null), photo.path)
            assertEquals(prefs.getString("name", null), photo.name)
            assertEquals(prefs.getLong("size", -1L), photo.size)
            assertEquals(prefs.getString("hash", null), photoDigest(uri))
            assertEquals(row, dao.pendingFor(uri.toString()))
            Log.i("M06_LIVE_CONSENT", "M06_LIVE_CONSENT_RESTORED_VERIFIED")
        } finally {
            dao.removePending(listOf(uri.toString()))
            val cleaned = requireNotNull(resolver.call(
                fixture, "cleanup", uri.toString(), null))
            assertEquals("Only fixture owner UID may clean its synthetic JPEG",
                1, cleaned.getInt("deleted"))
            prefs.edit().clear().commit()
        }
    }

    /** Independent OS revocation of original access, while normal gallery
     * access remains granted. No redacted stream may stand in for identity. */
    private suspend fun originalAccessRevocation(phase: String) {
        val prefs = context.getSharedPreferences("m06_original_access_revocation", Context.MODE_PRIVATE)
        val dao = AppDatabase.get(context).dao()
        assertEquals(PackageManager.PERMISSION_GRANTED,
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES))
        assertEquals(if (phase == "original_denied") PackageManager.PERMISSION_DENIED else PackageManager.PERMISSION_GRANTED,
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION))
        if (phase == "original_stage") {
            assertFalse(prefs.contains("first"))
            val created = mutableListOf<Uri>()
            try {
                val rows = List(2) {
                    requireNotNull(resolver.call(fixture, "createOriginalDuplicate", "a", null)).also {
                        created += Uri.parse(requireNotNull(it.getString("uri")))
                    }
                }
                val digest = requireNotNull(rows.first().getString("sha256"))
                assertEquals(digest, rows.last().getString("sha256"))
                val photos = MediaCatalog(context).loadPhotos().filter { it.uri in created }
                assertEquals(2, photos.size)
                val scan = scanDuplicateFolders(context, photos) { }
                val set = exactDuplicateSets(scan.groups).single()
                assertEquals(created.toSet(), set.copies.map { it.uri }.toSet())
                for (photo in photos) assertEquals(digest, hashOriginalMedia(resolver, photo))
                val pending = photos.single { it.uri == created.last() }
                dao.savePending(PendingDecision(pending.uri.toString(), null, "trash", pending.path,
                    pending.volume, pending.name, pending.captureMs, pending.modifiedMs,
                    sourceSize = pending.size, sourceGeneration = pending.generation,
                    sourceVersion = pending.databaseVersion, sourceAddedGeneration = pending.addedGeneration))
                assertTrue(prefs.edit().putString("first", created.first().toString())
                    .putString("second", created.last().toString()).putString("digest", digest).commit())
            } catch (failure: Throwable) {
                dao.removePending(created.map { it.toString() })
                created.forEach { resolver.call(fixture, "cleanup", it.toString(), null) }
                throw failure
            }
        } else {
            val first = Uri.parse(requireNotNull(prefs.getString("first", null)))
            val second = Uri.parse(requireNotNull(prefs.getString("second", null)))
            val digest = requireNotNull(prefs.getString("digest", null))
            val pending = requireNotNull(dao.pendingFor(second.toString()))
            try {
                assertEquals("trash", pending.target)
                assertEquals("pending", pending.operationState)
                val photos = MediaCatalog(context).loadPhotos().filter { it.uri == first || it.uri == second }
                assertEquals("Normal gallery access remains available", 2, photos.size)
                val set = ExactDuplicateSet(photos)
                val plan = DuplicateKeepPlan(listOf(set), setOf(first.toString()))
                if (phase == "original_denied") {
                    for (photo in photos) assertNull(hashOriginalMedia(resolver, photo))
                    val scan = scanDuplicateFolders(context, photos) { }
                    assertTrue(scan.groups.isEmpty())
                    assertEquals(2, scan.skipped)
                    assertFalse(verifyExactDuplicatePlan(resolver, plan))
                } else {
                    for (photo in photos) assertEquals(digest, hashOriginalMedia(resolver, photo))
                    assertEquals(1, exactDuplicateSets(scanDuplicateFolders(context, photos) { }.groups).size)
                    assertTrue(verifyExactDuplicatePlan(resolver, plan))
                }
                assertEquals(pending, dao.pendingFor(second.toString()))
                assertNull(dao.pendingFor(first.toString()))
                assertNull(dao.keptFor(first.toString()))
            } finally {
                if (phase == "original_restored") {
                    dao.removePending(listOf(second.toString()))
                    for (uri in listOf(first, second))
                        assertEquals(1, requireNotNull(resolver.call(fixture, "cleanup", uri.toString(), null)).getInt("deleted"))
                    assertTrue(prefs.edit().clear().commit())
                }
            }
        }
        Log.i("SPC_ORIGINAL_REVOKE", "M06_ORIGINAL_ACCESS_" + phase.uppercase(java.util.Locale.ROOT) + "_PASS")
    }

    /** Separate recovery invocation begins with POST_NOTIFICATIONS actually
     * revoked by adb, before the instrumentation process is launched. */
    private suspend fun verifyNotificationsDenied() {
        if (android.os.Build.VERSION.SDK_INT < 33) return
        assertEquals(PackageManager.PERMISSION_DENIED,
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS))
        val manager = requireNotNull(context.getSystemService(android.app.NotificationManager::class.java))
        assertFalse("Android must report notifications disabled", manager.areNotificationsEnabled())
        val prefix = "SPC denied notification fixture " + System.nanoTime()
        fun assertNoRecord() {
            assertFalse(manager.activeNotifications.any {
                it.notification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)
                    ?.toString()?.startsWith(prefix) == true
            })
        }
        // Exceed the production notice delay; notification denial must never
        // change the actual result, stage reporting or failure propagation.
        val result = notifiedOperation(context, "$prefix success", { _: Int -> "Complete" }) { notice ->
            notice.progress("Checking media", 1, 2)
            kotlinx.coroutines.delay(1_750)
            assertNoRecord()
            notice.progress("Checking media", 2, 2)
            42
        }
        assertEquals(42, result)
        val failure = runCatching {
            notifiedOperation(context, "$prefix failure", { _: Unit -> "Unexpected completion" }) {
                kotlinx.coroutines.delay(1_750)
                assertNoRecord()
                throw IllegalStateException("synthetic denied-notification failure")
            }
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertNoRecord()
        assertFalse(manager.areNotificationsEnabled())
        Log.i("M06_PARTIAL", "SPC_NOTIFICATION_DENIED_OPERATION_PASS")
    }

    /** Separate older-API runner phases, only on the fresh hosted emulator.
     * API34 limited-empty is a shell-granted selected permission without a
     * picker selection; it does not claim that a real picker was exercised. */
    private suspend fun verifyOlderApiPermissionPhase(phase: String) {
        val api = android.os.Build.VERSION.SDK_INT
        require(api in setOf(30, 33, 34, 35))
        require(phase in setOf("stage", "denied", "limited-empty", "restored"))
        val photoPermission = if (api == 30) Manifest.permission.READ_EXTERNAL_STORAGE
            else Manifest.permission.READ_MEDIA_IMAGES
        val photoKind = com.marios.swipephotocleaner.core.MediaKind.PHOTO
        val videoKind = com.marios.swipephotocleaner.core.MediaKind.VIDEO
        assertFalse("Compatibility fixture must not have All files access",
            android.os.Environment.isExternalStorageManager())
        fun assertAccess(photo: MediaAccess, video: MediaAccess) {
            assertEquals(photo, mediaReadAccess(context, photoKind))
            assertEquals(video, mediaReadAccess(context, videoKind))
        }
        suspend fun verifyRefusal(limited: Boolean) {
            val dao = AppDatabase.get(context).dao()
            val uri = Uri.parse(requireNotNull(persistedRevocationFixture().getString("uri", null)))
            val pending = requireNotNull(dao.pendingFor(uri.toString()))
            assertEquals("pending", pending.operationState)
            // Confirm the foreign row itself is hidden under the real grant.
            // A provider exception is not evidence that the whole library is empty.
            val result = runCatching { MediaCatalog(context).loadPhotos() }
            result.getOrNull()?.let { assertTrue(it.none { row -> row.uri == uri }) }
            if (limited) assertTrue("Limited permission must return a bounded visible catalog", result.isSuccess)
            val ops = MediaOperations(context, dao)
            val moveFailure = runCatching {
                ops.prepareConsentRequest(listOf(pending), false, pending.destinationPath)
            }.exceptionOrNull()
            assertTrue(moveFailure is IllegalStateException &&
                moveFailure.message.orEmpty().contains("Full photo access is required"))
            if (!limited) {
                val trash = pending.copy(target = "trash", destinationPath = null)
                val trashFailure = runCatching { ops.prepareTrashRequest(listOf(trash)) }.exceptionOrNull()
                assertTrue(trashFailure is IllegalStateException &&
                    trashFailure.message.orEmpty().contains("Media access has changed"))
            }
            assertEquals("Refused operation must not alter queued decision", pending, dao.pendingFor(uri.toString()))
        }
        when (phase) {
            "stage" -> {
                assertAccess(MediaAccess.FULL, if (api == 30) MediaAccess.FULL else MediaAccess.DENIED)
                stageDurableQueuedPhotoBeforeRealRevocation(photoPermission)
            }
            "denied" -> {
                assertAccess(MediaAccess.DENIED, MediaAccess.DENIED)
                verifyRefusal(limited = false)
                verifyDurableQueueWhileReallyRevoked(photoPermission)
            }
            "limited-empty" -> {
                require(api >= 34)
                assertEquals(PackageManager.PERMISSION_GRANTED,
                    ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
                assertAccess(MediaAccess.LIMITED, MediaAccess.LIMITED)
                verifyRefusal(limited = true)
            }
            "restored" -> {
                assertAccess(MediaAccess.FULL, if (api == 30) MediaAccess.FULL else MediaAccess.DENIED)
                verifyQueuedPhotoAfterActualRegrant(photoPermission)
            }
        }
        Log.i("SPC_COMPAT_ACCESS", "AUDIT_COMPAT_ACCESS_PHASE_PASS api=$api phase=$phase")
    }

    @Test fun realUserSelectedOnlyOneForeignJpegIsVisible() = runBlocking {
        InstrumentationRegistry.getArguments().getString("spc_compat_access_phase")?.let { phase ->
            verifyOlderApiPermissionPhase(phase)
            return@runBlocking
        }
        // The external CI shell invokes this same isolated test in three extra
        // Android OS permission states, preserving its Room + fixture data.
        when (InstrumentationRegistry.getArguments().getString("m06_live_consent_phase")) {
            "stage" -> {
                stageLiveConsentRevocation()
                return@runBlocking
            }
            "denied" -> {
                verifyLiveConsentDenied()
                return@runBlocking
            }
            "restored" -> {
                verifyLiveConsentRestored()
                return@runBlocking
            }
        }
        when (val phase = InstrumentationRegistry.getArguments().getString("m06_revoke_phase")) {
            "original_stage", "original_denied", "original_restored" -> {
                originalAccessRevocation(requireNotNull(phase))
                return@runBlocking
            }
            "stage" -> {
                stageDurableQueuedPhotoBeforeRealRevocation()
                return@runBlocking
            }
            "denied" -> {
                verifyDurableQueueWhileReallyRevoked()
                return@runBlocking
            }
            "restored" -> {
                verifyQueuedPhotoAfterActualRegrant()
                return@runBlocking
            }
        }
        verifyNotificationsDenied()
        assertEquals("Must start with full photo access revoked",
            PackageManager.PERMISSION_DENIED,
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES))
        assertEquals("Must start with no previous selection",
            PackageManager.PERMISSION_DENIED,
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
        assertNotNull("Separate-UID synthetic media provider not installed",
            context.packageManager.resolveContentProvider(fixtureAuthority, 0))
        val photos = mutableListOf<Uri>()
        try {
            repeat(2) {
                val result = requireNotNull(resolver.call(fixture, "create", null, null))
                photos += Uri.parse(requireNotNull(result.getString("uri")))
            }
            assertNotEquals("Fixture must create two separate photos", photos[0], photos[1])
            val catalog = MediaCatalog(context)
            assertTrue("Foreign synthetic photos visible before user selection",
                catalog.loadPhotos().none { it.uri in photos })
            ActivityScenario.launch(MainActivity::class.java).use {
                // A disappeared permission button alone does not establish that
                // the picker opened. Retry once only when Android actually
                // returned to the denied app without granting either permission.
                val partialButton = By.text("Allow limited access")
                val grantButton = By.text("Grant photo access")
                var green: Pair<Int, Int>? = null
                for (requestAttempt in 1..2) {
                    val grant = device.wait(Until.findObject(grantButton), 20_000)
                    assertNotNull("Denied-permission prompt missing: " + foreground(), grant)
                    grant!!.click()
                    assertNotNull("Android partial access action missing: " + foreground(),
                        device.wait(Until.findObject(partialButton), 15_000))
                    for (clickAttempt in 1..4) {
                        val button = device.findObject(partialButton) ?: break
                        runCatching { button.click() }.onFailure {
                            Log.i("M06_PARTIAL", "M06_LIMITED_CLICK_RETRY attempt=" + clickAttempt +
                                " error=" + it.javaClass.simpleName)
                        }
                        if (device.wait(Until.gone(partialButton), 4_000) == true) break
                    }
                    assertTrue("Native limited-photo dialog did not transition: " + foreground(),
                        !device.hasObject(partialButton))
                    Log.i("M06_PARTIAL", "M06_SELECTED_AFTER_LIMITED_CLICK: " + foreground())
                    green = greenThumbnail()
                    if (green != null) break
                    val stillDenied = ContextCompat.checkSelfPermission(context,
                        Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_DENIED &&
                        ContextCompat.checkSelfPermission(context,
                            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_DENIED
                    if (requestAttempt == 2 || !stillDenied ||
                        device.currentPackageName != context.packageName ||
                        !device.hasObject(grantButton)) break
                    Log.i("M06_PARTIAL", "M06_SELECTED_RETRY_ACTUAL_DENIED_PROMPT: " + foreground())
                }
                assertNotNull("System selector lacks green synthetic thumbnails: " + foreground(), green)
                val thumbnail = requireNotNull(green)
                val initial = awaitPickerSelection(0)
                println("M06_SELECTED_BEFORE_THUMBNAIL: $initial; " + foreground())
                assertEquals("Picker must still show zero before the single thumbnail input",
                    initial, pickerSelectionObservation())
                assertTrue("One physical thumbnail input required",
                    device.click(thumbnail.first, thumbnail.second))
                val selectedOne = awaitPickerSelection(1)
                println("M06_SELECTED_BEFORE_CONFIRM: $selectedOne; " + foreground())
                // The actual Google picker exposes the count separately
                // from Done; #289 proved this state, not an Allow (1) label.
                assertEquals("Fresh selected-count state before confirmation",
                    selectedOne, pickerSelectionObservation())
                val confirmed = requireNotNull(selectedOne.done)
                assertTrue("One physical selected-count confirmation required",
                    device.click(confirmed.centerX(), confirmed.centerY()))
                println("M06_SELECTED_CONFIRM_INPUT_DELIVERED")
                val deadline = SystemClock.uptimeMillis() + 20_000
                var visible = emptyList<Uri>()
                while (SystemClock.uptimeMillis() < deadline) {
                    visible = catalog.loadPhotos().map { it.uri }.filter { it in photos }
                    if (visible.size == 1) break
                    SystemClock.sleep(250)
                }
                println("M06_SELECTED_AFTER_CONFIRM count=${visible.size}; " + foreground())
                assertEquals("Native Android selection must expose precisely " +
                    "one of two foreign JPEGs; " + foreground(), 1, visible.size)
                val hidden = photos.single { it !in visible }
                assertFalse("Unselected foreign image leaked into MediaStore",
                    catalog.loadPhotos().any { it.uri == hidden })
                assertEquals(PackageManager.PERMISSION_DENIED,
                    ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES))
                assertEquals(PackageManager.PERMISSION_GRANTED,
                    ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
                // Exercise the physical executor directly, as if a stale
                // approval callback reached it. No actual write grant is
                // acquired here; the full-read guard must fire first.
                val selected = catalog.loadPhotos().single { it.uri == visible.single() }
                val originalHash = photoDigest(selected.uri)
                val decision = PendingDecision(
                    photoUri = selected.uri.toString(),
                    destinationPath = "Pictures/M06LimitedAccessSorted/",
                    target = "folder",
                    originalPath = selected.path,
                    sourceVolume = selected.volume,
                    originalName = selected.name,
                    captureMs = selected.captureMs,
                    modifiedMs = selected.modifiedMs,
                    sourceSize = selected.size, sourceGeneration = selected.generation,
                sourceVersion = selected.databaseVersion, sourceAddedGeneration = selected.addedGeneration
                )
                val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
                try {
                    db.dao().savePending(decision)
                    val rejected = MediaOperations(context, db.dao())
                        .executeAfterConsent(listOf(decision), false)
                    assertEquals(0, rejected.completed)
                    assertTrue(rejected.lastError.orEmpty().contains("Full photo access is required"))
                    val retained = requireNotNull(db.dao().pendingFor(decision.photoUri))
                    assertEquals("failed", retained.operationState)
                    assertNull(retained.expectedSha256)
                    val after = catalog.loadPhotos().single { it.uri == selected.uri }
                    assertEquals(selected.path, after.path)
                    assertEquals(selected.name, after.name)
                    assertEquals(selected.size, after.size)
                    assertEquals(originalHash, photoDigest(selected.uri))
                    println("A11_REAL_LIMITED_EXECUTOR_REJECTED")
                } finally {
                    db.close()
                }
                println("M06_REAL_SELECTED_SCOPE_PASS one of two foreign JPEGs visible")
            }
        } finally {
            device.pressHome()
            photos.forEach { photo ->
                val result = requireNotNull(resolver.call(
                    fixture, "cleanup", photo.toString(), null))
                assertEquals("Separate UID provider must clean its own fixture",
                    1, result.getInt("deleted"))
            }
        }
    }
}
