package com.marios.swipephotocleaner.data

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.app.Activity
import android.Manifest
import android.os.SystemClock
import android.util.Log
import android.view.WindowInsets
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.atomic.AtomicInteger
import android.os.Bundle
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import java.nio.ByteBuffer
import java.util.regex.Pattern
import kotlin.math.roundToInt
import androidx.exifinterface.media.ExifInterface
import android.net.Uri
import android.provider.MediaStore
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.marios.swipephotocleaner.MainActivity
import com.marios.swipephotocleaner.core.FolderRules
import com.marios.swipephotocleaner.core.ConsentBatch
import com.marios.swipephotocleaner.core.SortScope
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.ui.OrganizerViewModel
import com.marios.swipephotocleaner.ui.Appearance
import com.marios.swipephotocleaner.ui.AppearancePreferences
import androidx.test.core.app.ActivityScenario
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.Until
import com.marios.swipephotocleaner.testsupport.ConsentProbeActivity
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * M06: genuine Android MediaProvider/SQLite integration on disposable, app-owned
 * synthetic JPEG images. Does NOT stand in for third-party media consent dialogs
 * or OEM-specific UI. Test-only APKs must never be distributed.
 */
@RunWith(AndroidJUnit4::class)
class MediaStoreDeviceTest {
    private lateinit var context: Context
    private lateinit var resolver: ContentResolver
    private lateinit var db: AppDatabase
    private val fixtures = mutableListOf<Uri>()

    private val origin = "Pictures/SwipePhotoCleanerM06Source/"
    private val destination = "Pictures/SwipePhotoCleanerM06Sorted/"

    @Before fun prepare() {
        // A failed system-consent test can leave an Android-owned overlay in
        // front of the next ActivityScenario. Every test starts from Home.
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressHome()
        context = InstrumentationRegistry.getInstrumentation().targetContext
        // This suite exercises fully authorized move/collision operations.
        // The independent SelectedPhotosDeviceTest owns actual limited/denied access.
        val readPermission = if (android.os.Build.VERSION.SDK_INT >= 33)
            Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
            context.packageName, readPermission
        )
        assertEquals(android.content.pm.PackageManager.PERMISSION_GRANTED,
            context.checkSelfPermission(readPermission))
        if (android.os.Build.VERSION.SDK_INT >= 33)
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        resolver = context.contentResolver
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @After fun cleanup() = runBlocking<Unit> {
        db.close()
        // Clean the local decisions of exactly the fixtures this test created,
        // before removing their media. A failed assertion must not pollute a
        // later aggregate Review count. Never clear another test's queue.
        try {
            val owned = fixtures.map { it.toString() }.distinct()
            if (owned.isNotEmpty()) {
                val dao = AppDatabase.get(context).dao()
                val remaining = dao.allPending().filter { it.photoUri in owned }
                if (remaining.isNotEmpty()) {
                    Log.i("SPC_M07_GESTURE", "AUDIT_TEST_QUEUE_CLEANUP owned_pending=${remaining.size}")
                    dao.removePending(remaining.map { it.photoUri })
                    assertTrue("Owned fixture decisions must not survive cleanup",
                        dao.allPending().none { it.photoUri in owned })
                }
            }
        } finally {
            // Only remove fixtures created and owned by this test application.
            // Production app code must never call permanent deletion.
            fixtures.forEach { uri -> runCatching { resolver.delete(uri, null, null) } }
            // No system dialog from a failed fixture may contaminate a later test.
            UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressHome()
        }
    }

    @Test fun appearancePersistsAcrossRecreationWithoutChangingOrganizerState() = runBlocking<Unit> {
        val dao = AppDatabase.get(context).dao()
        val previous = AppearancePreferences.read(context)
        val token = System.nanoTime()
        val source = "Pictures/SPCTheme_$token/"
        val photo = create("theme_move_$token.jpg", source)
        val trashPhoto = create("theme_trash_$token.jpg", source, Color.GREEN)
        // Compare now accepts related groups, not exact-only files.
        // Match the native scanner's established textured JPEG fixture.
        val a = create("theme_a_$token.jpg", source, width = 224, height = 224,
            patterned = true, jpegQuality = 92)
        val b = create("theme_b_$token.jpg", source, width = 224, height = 224,
            patterned = true, jpegQuality = 96)
        val pair = FolderPair(leftPath = "Pictures/ThemeA_$token/",
            rightPath = "Pictures/ThemeB_$token/")
        val pairId = dao.savePair(pair)
        val savedPair = requireNotNull(dao.pairFor(pairId))
        val catalog = MediaCatalog(context).loadPhotos().filter { it.uri in listOf(photo, trashPhoto, a, b) }
        assertEquals(4, catalog.size)
        val themeScan = SimilarityScanner(context).scan(catalog) {}
        val themeVisualGroups = themeScan.groups.filter { it.kind == com.marios.swipephotocleaner.core.SimilarityKind.VISUAL }
        val related = themeVisualGroups.single { it.photos.map { p -> p.uri }.toSet() == setOf(a, b) }
        assertNotEquals(hash(a), hash(b))
        fun decision(uri: Uri, path: String?, target: String): PendingDecision {
            val item = catalog.single { it.uri == uri }
            return PendingDecision(uri.toString(), path, target, item.path, item.volume, item.name,
                item.captureMs, item.modifiedMs, sourceSize = item.size, sourceGeneration = item.generation,
                sourceVersion = item.databaseVersion, sourceAddedGeneration = item.addedGeneration)
        }
        val pending = decision(photo, pair.leftPath, "folder")
        val trash = decision(trashPhoto, null, "trash")
        dao.savePending(pending)
        dao.savePending(trash)
        val allPhotos = listOf(photo, trashPhoto, a, b)
        val originalHashes = allPhotos.associateWith { hash(it) }
        assertEquals("Theme fixtures must have four distinct original digests", 4, originalHashes.values.toSet().size)
        val originalPaths = allPhotos.associateWith { metadata(it).path }
        val scopePrefs = context.getSharedPreferences("sort_scopes", Context.MODE_PRIVATE)
        val scopeKey = "pair:$pairId:folders"
        val folder = SortScope.folderKey(MediaStore.VOLUME_EXTERNAL_PRIMARY, source)
        assertTrue(scopePrefs.edit().putStringSet(scopeKey, setOf(folder)).commit())
        val cursorKey = SortScope(setOf(folder)).cursorKey("pair:$pairId")
        val originalCursor = dao.progressFor(cursorKey)
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        fun node(selector: BySelector) = requireNotNull(device.wait(Until.findObject(selector), 20_000)) {
            "Missing theme UI $selector: ${foregroundSnapshot(device)}"
        }
        fun backHome() {
            device.pressBack()
            node(By.res("homeList"))
        }
        fun awaitDismissed(sheet: BySelector, underlying: BySelector) {
            try {
                assertTrue("Theme overlay did not dismiss: $sheet",
                    device.wait(Until.gone(sheet), 15_000) == true)
                node(underlying)
                device.waitForIdle()
                assertTrue("Theme overlay remained after idle: $sheet",
                    device.wait(Until.gone(sheet), 5_000) == true)
                node(underlying)
            } catch (failure: Throwable) {
                runCatching { captureVisualEvidence("appearance-navigation-diagnostic", awaitIdle = false) }
                throw failure
            }
        }
        fun select(choice: Appearance) {
            findVisibleListNode(device, "settingsList", By.res("appearance:${choice.name}"),
                "Appearance ${choice.label}") { foregroundSnapshot(device) }.click()
            device.waitForIdle()
            assertEquals(choice, AppearancePreferences.read(context))
        }
        fun openSettings() {
            node(By.desc("Settings")).click()
            node(By.res("settingsList"))
        }
        suspend fun assertOrganizerUnchanged(choice: Appearance) {
            assertEquals(choice, AppearancePreferences.read(context))
            assertEquals(savedPair, dao.pairFor(pairId))
            assertEquals(pending, dao.pendingFor(photo.toString()))
            assertEquals(trash, dao.pendingFor(trashPhoto.toString()))
            assertEquals(originalCursor, dao.progressFor(cursorKey))
            for (uri in allPhotos) {
                assertEquals(originalPaths[uri], metadata(uri).path)
                assertEquals(originalHashes[uri], hash(uri))
            }
            assertNull(dao.pendingFor(a.toString()))
            assertNull(dao.pendingFor(b.toString()))
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                openSettings()
                for ((choice, suffix) in listOf(Appearance.LIGHT to "light", Appearance.DARK to "dark")) {
                    select(choice)
                    captureVisualEvidence("appearance-settings-$suffix")
                    backHome()
                    findHomeNode(device, By.res("pairCard:$pairId"), "Theme fixture pair")
                    captureVisualEvidence("appearance-home-$suffix")

                    findHomeNode(device, By.res("pairEdit:$pairId"), "Edit theme pair").click()
                    node(By.text("Edit pair"))
                    captureVisualEvidence("appearance-editor-$suffix")
                    val (pickerX, pickerY) = awaitNativeAction(device, "pairEditorLeftPicker",
                        "Choose left folder", enabled = true, stableForMs = 300L, minTargetDp = 48)
                    assertTrue("Open exact saved-pair left folder action", device.click(pickerX, pickerY))
                    node(By.res("folderPickerSearch"))
                    assertThemedPhotoStatusBar(scenario, "Full-screen folder picker $suffix")
                    captureVisualEvidence("appearance-folder-picker-$suffix")
                    clickNavigateBack(device)
                    awaitDismissed(By.res("folderPickerSearch"), By.res("pairEditorSave"))
                    backHome()

                    findHomeNode(device, By.res("folderPreview:${pair.leftPath}"), "Move queue").click()
                    node(By.text("1 pending photo"))
                    node(By.res("reviewSelectionToggle")).click()
                    node(By.desc("Select all")).click()
                    awaitReviewExecute(device, isTrash = false, count = 1)
                    captureVisualEvidence("appearance-move-review-$suffix")
                    node(By.res("reviewSelectionToggle")).click()
                    node(By.res("reviewTile:$photo")).click()
                    node(By.res("albumPreview"))
                    node(By.desc("Photo"))
                    captureVisualEvidence("appearance-preview-$suffix")
                    assertTrue(device.swipe(device.displayWidth / 2, device.displayHeight / 2,
                        device.displayWidth / 2, device.displayHeight / 2, 160))
                    node(By.text("Photo information"))
                    assertThemedPhotoStatusBar(scenario, "Photo information $suffix")
                    captureVisualEvidence("appearance-info-$suffix")
                    node(By.text("Done")).click()
                    awaitDismissed(By.text("Photo information"), By.res("albumPreview"))
                    // Still exercise actual system Back, but only once the
                    // bottom-sheet window has demonstrably dismissed.
                    device.pressBack()
                    awaitDismissed(By.res("albumPreview"), By.res("reviewGrid"))
                    backHome()

                    findHomeNode(device, By.res("homePendingTrash"), "Pending trash").click()
                    node(By.text("1 pending photo"))
                    node(By.res("reviewSelectionToggle")).click()
                    node(By.desc("Select all")).click()
                    awaitReviewExecute(device, isTrash = true, count = 1)
                    captureVisualEvidence("appearance-trash-review-$suffix")
                    backHome()

                    findHomeNode(device, By.res("pairSort:$pairId"), "Sort theme pair").click()
                    node(By.textStartsWith("2 remaining ·"))
                    node(By.desc("Photo"))
                    captureVisualEvidence("appearance-sort-$suffix")
                    // Inspect the actual expanded controls in each explicit
                    // theme. No filter change, jump, classification or write.
                    fun themeAction(tag: String, label: String, enabled: Boolean = true,
                        minTargetDp: Int? = 48) {
                        val (x, y) = awaitNativeAction(device, tag, label, enabled,
                            stableForMs = 300L, minTargetDp = minTargetDp)
                        if (enabled) assertTrue(device.click(x, y))
                    }
                    themeAction("sortTimeFilter", "All time")
                    node(By.text("Last 7 days"))
                    node(By.text("Custom dates"))
                    captureVisualEvidence("appearance-sort-date-menu-$suffix")
                    device.pressBack()
                    awaitDismissed(By.text("Last 7 days"), By.res("sortTimeFilter"))
                    themeAction("sortMediaTypeFilter", "Photos")
                    node(By.text("Videos"))
                    captureVisualEvidence("appearance-sort-media-menu-$suffix")
                    device.pressBack()
                    awaitDismissed(By.text("Videos"), By.res("sortMediaTypeFilter"))
                    themeAction("sortOptions", "Local decisions")
                    themeAction("sortGoToStart", "Go to start", enabled = false)
                    node(By.text("Browse album"))
                    captureVisualEvidence("appearance-sort-options-$suffix")
                    node(By.text("Sort order · Newest first")).click()
                    node(By.text("Smallest first"))
                    captureVisualEvidence("appearance-sort-order-menu-$suffix")
                    device.pressBack()
                    awaitDismissed(By.text("Smallest first"), By.res("sortOptions"))
                    themeAction("sortOptions", "Local decisions")
                    themeAction("sortBrowseAlbum", "Browse album")
                    node(By.res("sortBrowseGrid"))
                    awaitNativeAction(device, "sortBrowseTile:$a", "theme_a_$token.jpg",
                        enabled = true, stableForMs = 300L, minTargetDp = 48)
                    awaitNativeAction(device, "sortBrowseTile:$b", "theme_b_$token.jpg",
                        enabled = true, stableForMs = 300L, minTargetDp = 48)
                    captureVisualEvidence("appearance-sort-browse-$suffix")
                    device.pressBack()
                    awaitDismissed(By.res("sortBrowseDialog"), By.res("sortSourceAlbums"))
                    node(By.res("sortSourceAlbums")).click()
                    node(By.text("Source albums"))
                    assertThemedPhotoStatusBar(scenario, "Source albums $suffix")
                    captureVisualEvidence("appearance-source-albums-$suffix")
                    device.pressBack()
                    awaitDismissed(By.text("Source albums"), By.res("sortSourceAlbums"))
                    assertOrdinarySwipeHasNoComparisonSearch(device)
                    node(By.desc("Close sorting")).click()
                    node(By.res("homeList"))

                    // Both former comparison surfaces now share one actual
                    // Home scan. Retain two distinct themed result captures:
                    // exact inventory and visual groups, then actual A/B.
                    openUnifiedCompareScope(device, setOf(folder))
                    startUnifiedCompare(device)
                    themeAction("similarityCategory:DUPLICATE_FOLDERS", "Exact duplicates (0)", minTargetDp = null)
                    themeAction("duplicateByFile", "By file", minTargetDp = null)
                    node(By.res("duplicateInventory").text("0 groups · 0 copies · 0 extra"))
                    node(By.text("No verified duplicates found."))
                    assertThemedPhotoStatusBar(scenario, "Exact comparison results $suffix")
                    captureVisualEvidence("appearance-similarity-$suffix")
                    themeAction("similarityCategory:VISUAL", "Visual duplicates (${themeVisualGroups.size})", minTargetDp = null)
                    node(By.text("Related photos only. Compare before choosing."))
                    node(By.text("2 photos"))
                    assertThemedPhotoStatusBar(scenario, "Visual comparison results $suffix")
                    val compareTag = "similarityCompare:${related.id}"
                    findVisibleListNode(device, "similarityResultsList", By.res(compareTag),
                        "Theme fixture visual group")
                    assertFalse(device.hasObject(By.res("galleryCompareGrid")))
                    captureVisualEvidence("appearance-ab-picker-$suffix")
                    findVisibleListNode(device, "similarityResultsList", By.res(compareTag),
                        "Compare exact related fixture group")
                    val compareAction = awaitNativeAction(device, compareTag, "Compare A/B",
                        enabled = true, stableForMs = 300, minTargetDp = 48)
                    assertTrue(device.click(compareAction.first, compareAction.second))
                    node(By.res("compareToggle").enabled(true))
                    node(By.text("A · first photo"))
                    captureVisualEvidence("appearance-ab-comparison-$suffix")
                    device.pressBack()
                    awaitDismissed(By.res("similarityComparison"), By.res("galleryCompare"))
                    backFromUnifiedCompare(device)
                    node(By.res("homeList"))

                    scenario.recreate()
                    node(By.res("homeList"))
                    assertOrganizerUnchanged(choice)
                    openSettings()
                }
                select(Appearance.SYSTEM)
                scenario.recreate()
                node(By.res("settingsList"))
                assertOrganizerUnchanged(Appearance.SYSTEM)
                // The test owns a disposable emulator. Change the real OS
                // UI mode, observe the Activity configuration and actual bars,
                // then restore the original global setting even on failure.
                val previousMode = device.executeShellCommand("cmd uimode night").trim()
                    .substringAfter("Night mode: ").trim()
                assertTrue("Unexpected emulator night mode: $previousMode",
                    previousMode in setOf("yes", "no", "auto"))
                try {
                    for ((mode, dark) in listOf("yes" to true, "no" to false)) {
                        device.executeShellCommand("cmd uimode night $mode")
                        val deadline = SystemClock.uptimeMillis() + 15_000
                        var matched = false
                        do {
                            node(By.res("settingsList"))
                            scenario.onActivity { activity ->
                                val night = activity.resources.configuration.uiMode and
                                    android.content.res.Configuration.UI_MODE_NIGHT_MASK
                                matched = (night == android.content.res.Configuration.UI_MODE_NIGHT_YES) == dark
                            }
                            if (!matched) SystemClock.sleep(200)
                        } while (!matched && SystemClock.uptimeMillis() < deadline)
                        assertTrue("System appearance did not follow OS night mode $mode", matched)
                        assertThemedPhotoStatusBar(scenario, "System appearance $mode")
                        assertOrganizerUnchanged(Appearance.SYSTEM)
                    }
                } finally {
                    device.executeShellCommand("cmd uimode night $previousMode")
                }
            }
        } finally {
            AppearancePreferences.write(context, previous)
            scopePrefs.edit().remove(scopeKey).remove("pair:$pairId:range").commit()
            dao.removePending(listOf(photo.toString(), trashPhoto.toString()))
            dao.deletePair(savedPair)
        }
    }

    @Test fun sharedAliasAndRemovePairPreservePendingMediaAcrossRelaunch() = runBlocking<Unit> {
        val token = System.nanoTime()
        val shared = "Pictures/SPCShared_$token/"
        val orphan = "Pictures/SPCOrphan_$token/"
        val other = "Pictures/SPCOther_$token/"
        val a = create("shared_$token.jpg")
        val b = create("orphan_$token.jpg")
        val sharedEntry = decision(a, shared)
        val orphanEntry = decision(b, orphan)
        val dao = AppDatabase.get(context).dao()
        val firstId = dao.savePair(FolderPair(leftPath = shared, rightPath = orphan))
        val secondId = dao.savePair(FolderPair(leftPath = shared, rightPath = other))
        val first = requireNotNull(dao.pairFor(firstId))
        val second = requireNotNull(dao.pairFor(secondId))
        val firstProgress = SortProgress("pair:$firstId", 123L, 1L)
        val secondProgress = SortProgress("pair:$secondId", 456L, 2L)
        dao.saveProgress(firstProgress)
        dao.saveProgress(secondProgress)
        dao.savePending(sharedEntry)
        dao.savePending(orphanEntry)
        val hashes = listOf(a, b).associateWith { hash(it) }
        val providerRows = listOf(a, b).associateWith { metadata(it) }
        val alias = "Shared renamed"
        val key = FolderRules.directoryKey(shared)
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        fun node(selector: BySelector) = requireNotNull(device.wait(Until.findObject(selector), 20_000)) {
            "Missing pair removal UI $selector: ${foregroundSnapshot(device)}"
        }
        fun edit(id: Long) {
            findHomeNode(device, By.res("pairEdit:$id"), "Edit pair $id").click()
            node(By.text("Edit pair"))
        }
        fun remove() {
            findVisibleListNode(device, "pairEditorForm", By.res("pairEditorRemove"), "Remove pair") {
                foregroundSnapshot(device)
            }.click()
            node(By.text("Remove pair?"))
            node(By.textStartsWith("$alias · 1 pending"))
            node(By.textStartsWith("SPCOrphan_$token · 1 pending"))
        }
        suspend fun unchangedMedia() {
            assertEquals(sharedEntry, dao.pendingFor(a.toString()))
            assertEquals(orphanEntry, dao.pendingFor(b.toString()))
            assertEquals(second, dao.pairFor(secondId))
            assertEquals(secondProgress, dao.progressFor(secondProgress.modeKey))
            assertEquals(alias, dao.observeDestinationAliases().first().single { it.pathKey == key }.name)
            for (uri in listOf(a, b)) {
                assertEquals(hashes[uri], hash(uri))
                assertEquals(providerRows[uri], metadata(uri))
            }
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                edit(firstId)
                node(By.res("pairEditorLeftName")).text = alias
                settleEditorInput(scenario, device)
                node(By.res("pairEditorSave").enabled(true)).click()
                node(By.res("homeList"))
                unchangedMedia()
                // A custom name must not hide the destination's real identity
                // in the compact Home layout. The same shared path remains
                // actionable and readable after alias changes.
                findHomeNode(device, By.res("folderPreview:$shared"), "Exact aliased destination")
                findHomeNode(device, By.text(shared), "Visible real path of renamed destination")
                edit(secondId)
                assertEquals(alias, node(By.res("pairEditorLeftName")).text)
                device.pressBack()
                node(By.res("homeList"))
                edit(firstId)
                remove()
                captureVisualEvidence("pair-remove-confirmation")
                node(By.text("Cancel")).click()
                assertEquals(first, dao.pairFor(firstId))
                assertEquals(firstProgress, dao.progressFor(firstProgress.modeKey))
                unchangedMedia()
                remove()
                node(By.res("confirmRemovePair").enabled(true)).click()
                node(By.res("homeList"))
                assertNull(dao.pairFor(firstId))
                assertNull(dao.progressFor(firstProgress.modeKey))
                unchangedMedia()
                scenario.recreate()
                node(By.res("homeList"))
                findHomeNode(device, By.res("pendingFolder:$orphan"), "Orphaned pending destination")
                captureVisualEvidence("pair-remove-orphan-home")
                findHomeNode(device, By.res("pendingFolder:$orphan"), "Orphaned pending destination").click()
                node(By.text("1 pending photo"))
                node(By.res("reviewTile:$b"))
                device.pressBack()
                node(By.res("homeList"))
                findHomeNode(device, By.res("folderPreview:$shared"), "Shared pending destination").click()
                node(By.text(alias))
                node(By.text("1 pending photo"))
                node(By.res("reviewTile:$a"))
                unchangedMedia()
                assertNull(dao.pairFor(firstId))
            }
        } finally {
            dao.removePending(listOf(a.toString(), b.toString()))
            dao.deletePair(first)
            dao.deletePair(second)
            dao.clearPairProgress("pair:$firstId")
            dao.clearPairProgress("pair:$secondId")
            dao.clearDestinationAlias(key)
        }
    }

    // Setting text may show the IME and clip the editor's lower controls.
    // Hide only the IME, not the Activity, and wait for the actual window inset.
    private fun settleEditorInput(scenario: ActivityScenario<MainActivity>, device: UiDevice) {
        scenario.onActivity { activity ->
            activity.window.insetsController?.hide(WindowInsets.Type.ime())
        }
        val deadline = SystemClock.uptimeMillis() + 8_000
        do {
            var visible = true
            scenario.onActivity { activity ->
                visible = activity.window.decorView.rootWindowInsets
                    ?.isVisible(WindowInsets.Type.ime()) ?: true
            }
            if (!visible) {
                device.waitForIdle()
                return
            }
            SystemClock.sleep(120)
        } while (SystemClock.uptimeMillis() < deadline)
        fail("Pair editor IME did not close")
    }

    private fun create(
        name: String, directory: String = origin, shade: Int = Color.BLUE,
        width: Int = 24, height: Int = 24, patterned: Boolean = false, jpegQuality: Int = 90
    ): Uri {
        val uri = requireNotNull(resolver.insert(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, directory)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        )) { "Could not insert synthetic MediaStore image" }
        fixtures += uri
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            if (patterned) {
                val pixels = IntArray(width * height) { i ->
                    val x = i % width; val y = i / width
                    Color.rgb(255 - (x * 3 + y) % 256, 255 - (y * 2 + x) % 256,
                        255 - (x + y * 5) % 256)
                }
                bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
            } else bitmap.eraseColor(shade)
            resolver.openOutputStream(uri, "w")!!.use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, output))
            }
        } finally {
            bitmap.recycle()
        }
        check(resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, null, null) == 1)
        return uri
    }

    /**
     * Publish only a complete JPEG: do not reopen a published image to inject
     * EXIF, since provider metadata scanning can race the queue snapshot.
     */
    private fun createWithCaptureExif(
        name: String, directory: String, shade: Int, captured: String, offset: String? = null
    ): Uri {
        val scratch = File.createTempFile("m06-capture-", ".jpg", context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(shade)
                scratch.outputStream().use { output ->
                    check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, output))
                }
            } finally {
                bitmap.recycle()
            }
            ExifInterface(scratch.absolutePath).apply {
                setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, captured)
                offset?.let { setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, it) }
                saveAttributes()
            }
            val uri = requireNotNull(resolver.insert(
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, directory)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            )) { "Could not insert pending EXIF test image" }
            fixtures += uri
            resolver.openOutputStream(uri, "w")!!.use { output ->
                scratch.inputStream().use { input -> input.copyTo(output) }
            }
            check(resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null) == 1)
            return uri
        } finally {
            scratch.delete()
        }
    }

    private fun bytes(uri: Uri): ByteArray =
        requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun hash(uri: Uri): String =
        MessageDigest.getInstance("SHA-256").digest(bytes(uri))
            .joinToString("") { "%02x".format(it) }

    private data class Meta(
        val name: String, val path: String, val volume: String,
        val size: Long, val modifiedMs: Long?
    )

    private fun metadata(uri: Uri): Meta {
        val columns = arrayOf(
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.VOLUME_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED
        )
        return requireNotNull(resolver.query(uri, columns, null, null, null)).use { cursor ->
            check(cursor.moveToFirst()) { "Synthetic image is missing" }
            Meta(
                name = cursor.getString(0),
                path = cursor.getString(1),
                volume = cursor.getString(2),
                size = cursor.getLong(3),
                modifiedMs = if (cursor.isNull(4)) null else cursor.getLong(4) * 1000L
            )
        }
    }

    private fun decision(uri: Uri, to: String = destination): PendingDecision {
        val row = metadata(uri)
        val identity = requireNotNull(resolver.query(uri, arrayOf(
            MediaStore.MediaColumns.GENERATION_ADDED,
            MediaStore.MediaColumns.GENERATION_MODIFIED,
            MediaStore.MediaColumns.DATE_TAKEN), null, null, null)).use { cursor ->
            check(cursor.moveToFirst())
            Triple(cursor.getLong(0).takeIf { it > 0 }, cursor.getLong(1).takeIf { it > 0 },
                cursor.getLong(2).takeIf { it > 0 })
        }
        return PendingDecision(
            photoUri = uri.toString(),
            destinationPath = to, target = "folder",
            originalPath = row.path, sourceVolume = row.volume,
            originalName = row.name, captureMs = identity.third,
            modifiedMs = row.modifiedMs, sourceSize = row.size,
            sourceGeneration = identity.second, sourceAddedGeneration = identity.first,
            sourceVersion = mediaDatabaseVersion(context, row.volume)
        )
    }

    @Test fun thirdPartyOwnedMediaRequiresSystemWriteConsentAndPreservesBytes() = runBlocking {
        // This content:// provider runs under a separate CI-only package UID.
        // Owner assertion below prevents accidentally testing app-owned media.
        val fixtureAuthority = "com.marios.swipephotocleaner.m06fixture"
        val fixture = Uri.parse("content://$fixtureAuthority")
        assertNotNull(
            "Separate-UID fixture provider must be visible to debug app; " +
                "check debug-manifest <queries> and CI fixture installation",
            context.packageManager.resolveContentProvider(fixtureAuthority, 0)
        )
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_IMAGES)
        InstrumentationRegistry.getArguments().getString("spc_owned_path_phase")?.let { phase ->
            verifyForeignOwnedPathMovePhase(fixture, phase)
            return@runBlocking
        }
        val created = requireNotNull(resolver.call(fixture, "create", null, null)) {
            "CI-only separate-UID fixture provider was not installed"
        }
        val photo = Uri.parse(requireNotNull(created.getString("uri")))
        try {
            val owner = requireNotNull(resolver.query(photo,
                arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME), null, null, null
            )).use { c ->
                check(c.moveToFirst()) { "Foreign synthetic image not indexed" }
                c.getString(0)
            }
            assertEquals("Synthetic JPEG must be owned by the other application",
                "com.marios.swipephotocleaner.m06fixture", owner)
            val prior = metadata(photo)
            val beforeHash = hash(photo)
            val queued = decision(photo)
            db.dao().savePending(queued)

            // A rejected Android dialog cannot authorize an application move.
            val deniedSender = MediaStore.createWriteRequest(
                resolver, listOf(photo)
            ).intentSender
            assertEquals(Activity.RESULT_CANCELED,
                confirmSystemDialog(deniedSender, approve = false, evidence = "system-write-cancel"))
            assertEquals(queued, db.dao().pendingFor(photo.toString()))
            assertEquals(prior, metadata(photo))
            assertEquals(beforeHash, hash(photo))

            // Explicit system approval must be followed by the same production
            // fail-closed MediaStore move and SHA-256 verification as owned media.
            val approvedSender = MediaStore.createWriteRequest(
                resolver, listOf(photo)
            ).intentSender
            assertEquals(Activity.RESULT_OK,
                confirmSystemDialog(approvedSender, approve = true, evidence = "system-write-approve"))
            val outcome = MediaOperations(context, db.dao())
                .executeAfterConsent(listOf(queued), false)
            assertEquals("Foreign-owner move failed: ${outcome.lastError}",
                1, outcome.completed)
            assertNull(outcome.lastError)
            assertNull(db.dao().pendingFor(photo.toString()))
            assertEquals(destination, metadata(photo).path)
            assertEquals(prior.name, metadata(photo).name)
            assertEquals(prior.size, metadata(photo).size)
            assertEquals(beforeHash, hash(photo))
        } finally {
            // Cleanup runs in the fixture's owner UID, not the production app;
            // fixture provider rejects deletion of media it does not own.
            db.dao().removePending(listOf(photo.toString()))
            val cleaned = requireNotNull(
                resolver.call(fixture, "cleanup", photo.toString(), null)
            )
            assertEquals("Foreign test JPEG must be removed by its creator",
                1, cleaned.getInt("deleted"))
        }
        verifySpecialMediaWriteConsent(fixture)
    }

    /** Separate host-driven instrumentation sessions because revoking Android's
     * MANAGE_EXTERNAL_STORAGE AppOp can kill the entire target UID. Never
     * change that AppOp in a connected test or infer success from process exit.
     * Synthetic fixtures and their Room decisions survive the real restart. */
    private suspend fun verifyForeignOwnedPathMovePhase(fixture: Uri, phase: String) {
        require(phase in setOf("stage", "granted", "revoked"))
        val prefs = context.getSharedPreferences("spc_owned_path_probe", Context.MODE_PRIVATE)
        val ownedFolder = "Android/media/${fixture.authority}/SPCForeignMove/"
        val dao = AppDatabase.get(context).dao()
        val operations = MediaOperations(context, dao)
        assertEquals("Actual all-files state for $phase", phase == "granted",
            android.os.Environment.isExternalStorageManager())
        assertEquals(MediaAccess.FULL, mediaReadAccess(context, MediaKind.PHOTO))

        fun createOwned(): Uri {
            val result = requireNotNull(resolver.call(fixture, "createOwnedPath", null, null))
            return Uri.parse(requireNotNull(result.getString("uri")))
        }
        fun assertOwner(uri: Uri) {
            val owner = requireNotNull(resolver.query(uri,
                arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME), null, null, null)).use {
                check(it.moveToFirst()); it.getString(0)
            }
            assertEquals(fixture.authority, owner)
        }
        suspend fun approvedMove(row: PendingDecision): BatchOutcome {
            val request = operations.prepareConsentRequest(listOf(row), false, destination)
            assertEquals(Activity.RESULT_OK, confirmSystemDialog(request.intentSender,
                approve = true, allowImmediateResult = true))
            return operations.executeAfterConsent(listOf(row), false)
        }
        fun assertOriginal(uri: Uri, key: String, path: String) {
            val actual = metadata(uri)
            assertEquals(path, actual.path)
            assertEquals(prefs.getString("${key}_name", null), actual.name)
            assertEquals(prefs.getString("${key}_volume", null), actual.volume)
            assertEquals(prefs.getLong("${key}_size", -1), actual.size)
            assertEquals(prefs.getString("${key}_sha", null), hash(uri))
            val current = decision(uri)
            assertEquals(prefs.getLong("${key}_added", -1), requireNotNull(current.sourceAddedGeneration))
            assertEquals(prefs.getString("${key}_version", null), current.sourceVersion)
        }
        suspend fun refuse(row: PendingDecision) {
            val result = approvedMove(row)
            assertEquals(0, result.completed)
            assertTrue("Expected Android ownership rejection: ${result.lastError}",
                result.lastError?.contains("Enable All files access") == true)
            val locked = requireNotNull(dao.pendingFor(row.photoUri))
            assertTrue("Provider rejection must retain durable journal", locked.operationLocked)
            operations.reconcileInterrupted()
            val retry = requireNotNull(dao.pendingFor(row.photoUri))
            assertFalse("Only a verified intact original becomes retryable", retry.operationLocked)
            assertEquals(row.sourceAddedGeneration, retry.sourceAddedGeneration)
            assertEquals(row.sourceVersion, retry.sourceVersion)
        }
        if (phase == "stage") {
            assertFalse("Old fixture must not be reused", prefs.contains("photo_uri"))
            val photo = createOwned()
            val peer = createOwned()
            val edit = prefs.edit()
            for ((key, uri) in listOf("photo" to photo, "peer" to peer)) {
                assertOwner(uri)
                val before = metadata(uri)
                assertEquals(ownedFolder, before.path)
                val row = decision(uri)
                dao.savePending(row)
                edit.putString("${key}_uri", uri.toString())
                    .putString("${key}_name", before.name)
                    .putString("${key}_volume", before.volume)
                    .putLong("${key}_size", before.size)
                    .putString("${key}_sha", hash(uri))
                    .putLong("${key}_added", requireNotNull(row.sourceAddedGeneration))
                    .putString("${key}_version", requireNotNull(row.sourceVersion))
            }
            assertTrue(edit.commit())
            refuse(requireNotNull(dao.pendingFor(photo.toString())))
            assertOriginal(photo, "photo", ownedFolder)
            assertOriginal(peer, "peer", ownedFolder)
            assertNotNull(dao.pendingFor(peer.toString()))
        } else {
            val photo = Uri.parse(requireNotNull(prefs.getString("photo_uri", null)))
            val peer = Uri.parse(requireNotNull(prefs.getString("peer_uri", null)))
            assertOriginal(peer, "peer", ownedFolder)
            val peerRow = requireNotNull(dao.pendingFor(peer.toString()))
            assertFalse(peerRow.operationLocked)
            if (phase == "granted") {
                assertOriginal(photo, "photo", ownedFolder)
                val retry = requireNotNull(dao.pendingFor(photo.toString()))
                assertFalse(retry.operationLocked)
                val moved = approvedMove(retry)
                assertEquals("All-files foreign path move: ${moved.lastError}", 1, moved.completed)
                assertNull(moved.lastError)
                assertNull(dao.pendingFor(photo.toString()))
                assertOriginal(photo, "photo", destination)
                assertOriginal(peer, "peer", ownedFolder)
                assertEquals(peerRow, dao.pendingFor(peer.toString()))
            } else {
                assertNull("Completed move remains committed after real revoke", dao.pendingFor(photo.toString()))
                assertOriginal(photo, "photo", destination)
                refuse(peerRow)
                assertOriginal(peer, "peer", ownedFolder)
                assertOriginal(photo, "photo", destination)
                // Never delete an unproven file or a non-fixture row.
                for (uri in listOf(photo, peer)) {
                    assertOwner(uri)
                    dao.removePending(listOf(uri.toString()))
                    val cleaned = requireNotNull(resolver.call(fixture, "cleanup", uri.toString(), null))
                    assertEquals("Synthetic owner cleanup", 1, cleaned.getInt("deleted"))
                }
                assertTrue(prefs.edit().clear().commit())
            }
        }
        Log.i("SPC_OWNED_PATH", "SPC_OWNED_PATH_${phase.uppercase(java.util.Locale.ROOT)}_PASS")
    }

    /** Even with the optional AppOp, the exact production preflight and an
     * actual Android write result remain mandatory. No fake consent; the
     * provider's own UI may still be necessary on this API/OEM. */
    private suspend fun verifySpecialMediaWriteConsent(fixture: Uri) {
        if (android.os.Build.VERSION.SDK_INT < 31) return
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val packageName = context.packageName
        assertFalse("Normal consent tests must not inherit special access", MediaStore.canManageMedia(context))
        val created = requireNotNull(resolver.call(fixture, "create", null, null))
        val photo = Uri.parse(requireNotNull(created.getString("uri")))
        fun mode(value: String) {
            val result = device.executeShellCommand("cmd appops set $packageName MANAGE_MEDIA $value").trim()
            assertTrue("Cannot change disposable MANAGE_MEDIA AppOp: $result", result.isEmpty())
        }
        suspend fun awaitGrant(expected: Boolean) = kotlinx.coroutines.withTimeout(10_000) {
            while (MediaStore.canManageMedia(context) != expected) kotlinx.coroutines.delay(50)
        }
        try {
            val owner = requireNotNull(resolver.query(photo,
                arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME), null, null, null)).use {
                check(it.moveToFirst())
                it.getString(0)
            }
            assertEquals(fixture.authority, owner)
            val queued = decision(photo)
            val prior = metadata(photo)
            val originalHash = hash(photo)
            db.dao().savePending(queued)
            val operations = MediaOperations(context, db.dao())
            mode("allow")
            awaitGrant(true)
            // Special access cannot waive stale/invalid source identity.
            val rejected = runCatching {
                operations.prepareConsentRequest(listOf(queued.copy(originalName = "stale-name.jpg")),
                    false, destination)
            }.exceptionOrNull()
            assertNotNull("Stale source must fail before native request", rejected)
            assertEquals(queued, db.dao().pendingFor(photo.toString()))
            assertEquals(prior, metadata(photo))
            assertEquals(originalHash, hash(photo))

            val request = operations.prepareConsentRequest(listOf(queued), false, destination)
            assertEquals(queued, db.dao().pendingFor(photo.toString()))
            assertEquals(prior, metadata(photo))
            // A real result may arrive without a sheet. If Android does show a
            // sheet, approve only the actual visible system action for this
            // isolated synthetic photo. The result is never synthesized.
            val result = confirmSystemDialog(request.intentSender, approve = true, allowImmediateResult = true)
            assertEquals(Activity.RESULT_OK, result)
            assertEquals(queued, db.dao().pendingFor(photo.toString()))
            assertEquals(prior, metadata(photo))
            assertEquals(originalHash, hash(photo))
            val outcome = operations.executeAfterConsent(listOf(queued), false)
            assertEquals("Special-access move failed: ${outcome.lastError}", 1, outcome.completed)
            assertNull(outcome.lastError)
            assertNull(db.dao().pendingFor(photo.toString()))
            assertEquals(destination, metadata(photo).path)
            assertEquals(prior.name, metadata(photo).name)
            assertEquals(prior.size, metadata(photo).size)
            assertEquals(originalHash, hash(photo))
            Log.i("SPC_CONSENT_STATE", "SPC_SPECIAL_MEDIA_ACTUAL_WRITE_RESULT_PASS")
        } finally {
            // Always return to normal confirmation policy before the other
            // test cases. The separate owner alone cleans up synthetic media.
            try {
                mode("default")
                awaitGrant(false)
            } finally {
                db.dao().removePending(listOf(photo.toString()))
                val cleaned = requireNotNull(resolver.call(fixture, "cleanup", photo.toString(), null))
                assertEquals(1, cleaned.getInt("deleted"))
            }
        }
    }

    @Test fun foreignOwnerTwoOfThreeWriteConsentMovesOnlyApprovedSubset() = runBlocking {
        // Use real foreign-owner synthetic JPEGs and a genuine grouped Android
        // write request for exactly two URIs. Approval must not move anything
        // until the explicit reviewed selection is executed.
        val authority = "com.marios.swipephotocleaner.m06fixture"
        val provider = Uri.parse("content://" + authority)
        assertNotNull("Other UID synthetic fixture missing",
            context.packageManager.resolveContentProvider(authority, 0))
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_IMAGES)
        val created = mutableListOf<Uri>()
        val destinationPath = "Pictures/M06ForeignTwoOfThree" + System.nanoTime() + "/"
        try {
            repeat(3) {
                val result = requireNotNull(resolver.call(provider, "create", null, null)) {
                    "Separate-UID synthetic JPEG could not be created"
                }
                created += Uri.parse(requireNotNull(result.getString("uri")))
            }
            assertEquals("Three distinct foreign JPEGs required", 3, created.toSet().size)
            val metadataBefore = created.associateWith(::metadata)
            val hashesBefore = created.associateWith(::hash)
            created.forEach { uri ->
                val owner = requireNotNull(resolver.query(
                    uri, arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME),
                    null, null, null
                )).use { cursor ->
                    check(cursor.moveToFirst()) { "Foreign synthetic media missing" }
                    cursor.getString(0)
                }
                assertEquals("Must be genuinely owned by a different UID", authority, owner)
            }
            val decisions = created.map { decision(it, destinationPath) }
            decisions.forEach { db.dao().savePending(it) }
            assertEquals(3, db.dao().allPending().count { row ->
                created.any { it.toString() == row.photoUri }
            })

            val sender = MediaStore.createWriteRequest(
                resolver, created.take(2)
            ).intentSender
            assertEquals("Android must approve a real two-photo system write request",
                Activity.RESULT_OK, confirmSystemDialog(sender, approve = true))
            created.forEach { uri ->
                assertEquals("Consent alone cannot move any photo",
                    metadataBefore.getValue(uri), metadata(uri))
                assertEquals(hashesBefore.getValue(uri), hash(uri))
            }
            assertEquals("Consent alone must not dequeue anything",
                decisions.toSet(), db.dao().allPending()
                    .filter { row -> created.any { it.toString() == row.photoUri } }.toSet())

            val result = MediaOperations(context, db.dao())
                .executeAfterConsent(decisions.take(2), false)
            assertEquals("Approved foreign batch failure: " + result.lastError,
                2, result.completed)
            assertEquals(2, result.total)
            assertNull(result.lastError)
            created.forEachIndexed { index, uri ->
                val after = metadata(uri)
                val before = metadataBefore.getValue(uri)
                assertEquals(if (index < 2) destinationPath else before.path, after.path)
                assertEquals("No filename rewrite or collision suffix expected",
                    before.name, after.name)
                assertEquals("No original JPEG size change", before.size, after.size)
                assertEquals("Original synthetic JPEG bytes must be preserved",
                    hashesBefore.getValue(uri), hash(uri))
                if (index < 2) {
                    assertNull("Completed approved URI must be cleared",
                        db.dao().pendingFor(uri.toString()))
                } else {
                    assertEquals("Unselected third photo must remain at original path",
                        before, after)
                    assertEquals("Unselected foreign row must remain pending",
                        decisions[index], db.dao().pendingFor(uri.toString()))
                }
            }
            assertEquals("Exactly the unselected third photo remains pending",
                setOf(created[2].toString()),
                db.dao().allPending().filter { row ->
                    created.any { it.toString() == row.photoUri }
                }.map { it.photoUri }.toSet())
            println("M06_FOREIGN_BATCH_TWO_OF_THREE_PASS")
        } finally {
            db.dao().removePending(created.map { it.toString() })
            // Only the distinct owner application may permanently clean up
            // disposable fixture images; the production app never does so.
            created.forEach { uri ->
                val cleanup = requireNotNull(resolver.call(
                    provider, "cleanup", uri.toString(), null
                ))
                assertEquals("Fixture owner must clean synthetic JPEG", 1,
                    cleanup.getInt("deleted"))
            }
        }
    }

    @Test fun thirdPartyOwnedSystemTrashCancelPreservesOriginalAndQueue() = runBlocking {
        // A distinct application UID owns this synthetic JPEG. A real Android
        // system trash dialog MUST be cancelled without executing MediaOperations.
        val authority = "com.marios.swipephotocleaner.m06fixture"
        val provider = Uri.parse("content://$authority")
        assertNotNull("Separate UID synthetic provider not installed",
            context.packageManager.resolveContentProvider(authority, 0))
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_IMAGES)
        val created = requireNotNull(resolver.call(provider, "create", null, null)) {
            "Separate-UID synthetic fixture creation failed"
        }
        val photo = Uri.parse(requireNotNull(created.getString("uri")))
        try {
            val owner = requireNotNull(resolver.query(photo,
                arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME),
                null, null, null
            )).use { cursor ->
                check(cursor.moveToFirst())
                cursor.getString(0)
            }
            assertEquals("Must be other-app-owned synthetic media", authority, owner)
            val before = metadata(photo)
            val hashBefore = hash(photo)
            val decision = decision(photo).copy(target = "trash", destinationPath = null)
            db.dao().savePending(decision)
            assertFalse("Fixture must not start in Android trash", isTrashed(photo))
            val operations = MediaOperations(context, db.dao())
            // Invalid/legacy sentinel metadata must not produce a native
            // request, even for a readable, separately owned synthetic JPEG.
            for (incomplete in listOf(decision.copy(sourceSize = 0L),
                decision.copy(modifiedMs = 0L), decision.copy(sourceSize = null))) {
                val refusal = runCatching { operations.prepareTrashRequest(listOf(incomplete)) }.exceptionOrNull()
                assertNotNull("Incomplete identity must reject before native trash consent", refusal)
                assertTrue(refusal?.message.orEmpty().contains("metadata is incomplete"))
                assertEquals(decision, db.dao().pendingFor(photo.toString()))
                assertEquals(hashBefore, hash(photo))
                assertFalse(isTrashed(photo))
            }
            // Rejection belongs to the provider preflight too, not only
            // MainActivity or the ViewModel's selection guard.
            for (invalid in listOf(listOf(decision, decision),
                List(ConsentBatch.MAX_CONSENT_ITEMS + 1) { index ->
                    decision.copy(photoUri = "content://media/external_primary/images/media/" + (Long.MAX_VALUE - index))
                })) {
                val refusal = runCatching { operations.prepareTrashRequest(invalid) }.exceptionOrNull()
                assertTrue("Malformed batch must fail at selection validation",
                    refusal is IllegalArgumentException && refusal.message.orEmpty().contains("Selection changed"))
                assertEquals(decision, db.dao().pendingFor(photo.toString()))
                assertEquals(hashBefore, hash(photo))
                assertFalse(isTrashed(photo))
            }
            val intentSender = operations.prepareTrashRequest(listOf(decision)).intentSender
            assertEquals("User cancellation must be delivered by Android",
                Activity.RESULT_CANCELED,
                confirmSystemDialog(intentSender, approve = false, evidence = "system-trash-cancel"))
            // Explicitly NO executeAfterConsent call: app must never infer approval.
            assertFalse("Cancelled system request must not trash the foreign JPEG",
                isTrashed(photo))
            assertEquals("Cancelled request must not change the photo location",
                before, metadata(photo))
            assertEquals("Cancelled request must not change bytes",
                hashBefore, hash(photo))
            assertEquals("Cancelled request must leave selected row queued",
                decision, db.dao().pendingFor(photo.toString()))
            println("M06_FOREIGN_TRASH_CANCEL user denial leaves foreign JPEG and queue intact")
        } finally {
            db.dao().removePending(listOf(photo.toString()))
            val cleaned = requireNotNull(resolver.call(
                provider, "cleanup", photo.toString(), null
            ))
            assertEquals("Only the separate-UID fixture may clean its synthetic JPEG",
                1, cleaned.getInt("deleted"))
        }
    }

    @Test fun thirdPartyOwnedSystemTrashApprovalAndRestorePreservesOriginal() = runBlocking {
        // The owner is a separate installed CI-only application UID.
        // Unlike owned-media tests, both trash and restore require genuine
        // Android MediaStore system approval; no direct delete is performed.
        val authority = "com.marios.swipephotocleaner.m06fixture"
        val provider = Uri.parse("content://$authority")
        assertNotNull("Separate-UID fixture provider missing",
            context.packageManager.resolveContentProvider(authority, 0))
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_IMAGES)
        val created = requireNotNull(resolver.call(provider, "create", null, null)) {
            "Cannot create separately owned synthetic JPEG"
        }
        val photo = Uri.parse(requireNotNull(created.getString("uri")))
        try {
            val owner = requireNotNull(resolver.query(
                photo, arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME), null, null, null
            )).use { cursor ->
                check(cursor.moveToFirst())
                cursor.getString(0)
            }
            assertEquals("Photo must be owned by the other app", authority, owner)
            val before = metadata(photo)
            val beforeHash = hash(photo)
            val queued = decision(photo).copy(target = "trash", destinationPath = null)
            db.dao().savePending(queued)
            assertFalse("Foreign photo initially in Android trash", isTrashed(photo))

            val trashSender = MediaStore.createTrashRequest(
                resolver, listOf(photo), true
            ).intentSender
            assertEquals("Actual Android trash approval missing",
                Activity.RESULT_OK, confirmSystemDialog(trashSender, approve = true, evidence = "system-trash-approve"))
            assertTrue("Android did not mark foreign photo as trashed", isTrashed(photo))

            val result = MediaOperations(context, db.dao())
                .executeAfterConsent(listOf(queued), true)
            assertEquals("Approved foreign trash not reconciled: ${result.lastError}",
                1, result.completed)
            assertNull(result.lastError)
            assertNull("Only completed pending trash row should clear",
                db.dao().pendingFor(photo.toString()))
            assertTrue("Photo must stay in Android system trash, not deleted",
                isTrashed(photo))

            val restoreSender = MediaStore.createTrashRequest(
                resolver, listOf(photo), false
            ).intentSender
            assertEquals("Actual Android restore approval missing",
                Activity.RESULT_OK, confirmSystemDialog(restoreSender, approve = true))
            assertFalse("Foreign photo was not restored from trash", isTrashed(photo))
            assertEquals("Restore must keep original MediaStore metadata",
                before, metadata(photo))
            assertEquals("Restore must not rewrite the original JPEG",
                beforeHash, hash(photo))
            println("M06_FOREIGN_TRASH_APPROVE_RESTORE_VERIFIED")
        } finally {
            db.dao().removePending(listOf(photo.toString()))
            // Permanent cleanup is reserved exclusively for the fixture owner UID.
            val cleaned = requireNotNull(resolver.call(
                provider, "cleanup", photo.toString(), null
            ))
            assertEquals("Fixture owner must clean the disposable synthetic JPEG",
                1, cleaned.getInt("deleted"))
        }
    }

    @Test fun modernMediaFormatsDecodeAndMoveWithoutReencoding() = runBlocking<Unit> {
        // Generated synthetic original, 64x48 AVIF, not a renamed JPEG.
        val avif = android.util.Base64.decode(
            "AAAAIGZ0eXBhdmlmAAAAAGF2aWZtaWYxbWlhZk1BMUIAAADrbWV0YQAAAAAAAAAhaGRscgAAAAAAAAAAcGljdAAAAAAAAAAAAAAAAAAAAAAOcGl0bQAAAAAAAQAAAB5pbG9jAAAAAEQAAAEAAQAAAAEAAAETAAAALwAAAChpaW5mAAAAAAABAAAAGmluZmUCAAAAAAEAAGF2MDFDb2xvcgAAAABqaXBycAAAAEtpcGNvAAAAFGlzcGUAAAAAAAAAQAAAADAAAAAQcGl4aQAAAAADCAgIAAAADGF2MUOBAAwAAAAAE2NvbHJuY2x4AAEADQAGgAAAABdpcG1hAAAAAAAAAAEAAQQBAoMEAAAAN21kYXQSAAoJGBV/vaICGg0IMiASB/f2qQCCCD5AAADPzAvYbJhEg1QcmuyT5dAxCa5zqg==",
            android.util.Base64.DEFAULT)
        val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
        val encoded = try {
            bitmap.eraseColor(Color.BLUE)
            listOf(
                Triple("png", "image/png", java.io.ByteArrayOutputStream().use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)); it.toByteArray()
                }),
                Triple("webp", "image/webp", java.io.ByteArrayOutputStream().use {
                    check(bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 100, it)); it.toByteArray()
                }),
                Triple("avif", "image/avif", avif),
                Triple("svg", "image/svg+xml",
                    """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 48"><defs><linearGradient id="blue"><stop offset="0" stop-color="#0000ff"/><stop offset="1" stop-color="#0000ff"/></linearGradient><filter id="shadow" x="-8%" y="-10%" width="116%" height="125%"><feDropShadow dx="0" dy="2.2" stdDeviation="1.8" flood-color="#001b6b" flood-opacity=".28"/></filter><clipPath id="clip"><rect width="64" height="48"/></clipPath><mask id="mask" maskUnits="userSpaceOnUse" x="0" y="0" width="64" height="48"><rect width="64" height="48" fill="white"/></mask></defs><g filter="url(#shadow)" clip-path="url(#clip)" mask="url(#mask)"><rect width="64" height="48" fill="url(#blue)"/></g></svg>""".toByteArray())
            )
        } finally { bitmap.recycle() }
        for ((extension, mime, original) in encoded) {
            val name = "m06_format_${System.nanoTime()}.$extension"
            val uri = requireNotNull(resolver.insert(
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, origin)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }))
            fixtures += uri
            requireNotNull(resolver.openOutputStream(uri, "w")).use { it.write(original) }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null))
            val catalogPhoto = requireNotNull(MediaCatalog(context).loadPhotos().firstOrNull { it.uri == uri })
            assertEquals(name, catalogPhoto.name)
            assertEquals(mime, resolver.getType(uri))
            if (extension != "svg") {
                val thumbnail = resolver.loadThumbnail(uri, android.util.Size(128, 128), null)
                try {
                    assertTrue("Actual platform $mime thumbnail", thumbnail.width > 0 && thumbnail.height > 0)
                } finally { thumbnail.recycle() }
            }
            // Exercise the new bounded decoder directly, independent of whether
            // this provider happened to supply its own thumbnail.
            val rendered = decodeStillPreview(resolver, uri, catalogPhoto.name, 128)
            try {
                assertTrue("Bounded decoded $mime", rendered.width in 1..128 && rendered.height in 1..128)
                if (extension == "svg") {
                    assertEquals(128, rendered.width)
                    assertEquals(96, rendered.height)
                    assertEquals(Color.BLUE, rendered.getPixel(64, 48))
                    val document = readSvg(resolver, uri)
                    assertEquals(64, document.width)
                    assertEquals(48, document.height)
                    val originalFrame = requireNotNull(com.marios.swipephotocleaner.ui.decodeOriginal(
                        resolver, catalogPhoto, androidx.compose.ui.unit.IntSize(160, 120),
                        3f, androidx.compose.ui.geometry.Offset.Zero, true))
                    try {
                        assertTrue(originalFrame.bitmap.width.toLong() * originalFrame.bitmap.height <=
                            com.marios.swipephotocleaner.core.PhotoDecodeGeometry.MAX_OUTPUT_PIXELS)
                        assertEquals(Color.BLUE, originalFrame.bitmap.getPixel(
                            originalFrame.bitmap.width / 2, originalFrame.bitmap.height / 2))
                    } finally { originalFrame.bitmap.recycle() }
                    val difference = differenceRaster(context, catalogPhoto, 128)
                    assertEquals(Color.BLUE, difference.pixels[difference.pixels.size / 2])
                }
            } finally { rendered.recycle() }
            val entry = decision(uri)
            db.dao().savePending(entry)
            val outcome = MediaOperations(context, db.dao()).executeAfterConsent(listOf(entry), false)
            assertEquals("Move $mime: ${outcome.lastError}", 1, outcome.completed)
            assertEquals(destination, metadata(uri).path)
            assertEquals(name, metadata(uri).name)
            assertArrayEquals("Original $mime bytes must not change", original, bytes(uri))
            assertNull(db.dao().pendingFor(uri.toString()))
        }
        // Reject untrusted active/external/recursive SVG before the static renderer.
        val header = """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" viewBox="0 0 64 48">"""
        val good = "$header<rect width='64' height='48' fill='blue'/></svg>"
        validateSvgBytes(good.toByteArray())
        val shadow = "$header<defs><filter id='shadow'><feDropShadow dx='0' dy='1.2' stdDeviation='1.1' flood-color='#8a8a8a' flood-opacity='.18'/></filter></defs>" +
            "<rect width='64' height='48' fill='blue' style=\"filter:url(#shadow)\"/></svg>"
        validateSvgBytes(shadow.toByteArray())
        val localCss = "$header<defs><linearGradient id='paint'/></defs>" +
            "<rect width='64' height='48' style=\"fill:URL( '#paint' )\"/></svg>"
        validateSvgBytes(localCss.toByteArray())
        validateSvgBytes((header + "<!--" + "x".repeat(1_300_000) + "--><rect width='64' height='48'/></svg>").toByteArray())
        for (bad in listOf(
            "<!DOCTYPE svg [<!ENTITY x 'unsafe'>]>$header<text>&x;</text></svg>",
            "$header<script>bad()</script></svg>",
            "$header<image xlink:href='https://example.invalid/a.png' width='64' height='48'/></svg>",
            "$header<g id='cycle'><use xlink:href='#cycle'/></g></svg>",
            "$header<rect width='64' height='48' fill='url(https://example.invalid/paint)'/></svg>",
            "$header<rect style=\"fill:URL( 'https://example.invalid/paint' )\"/></svg>",
            "$header<rect fill='url(#missing)'/></svg>",
            "$header<rect fill='url(#malformed'/></svg>",
            "$header<foreignObject width='64' height='48'/></svg>",
            "$header<defs><filter id='bad'><feImage xlink:href='https://example.invalid/a.png'/></filter></defs></svg>",
            "$header<defs><filter id='bad'><feGaussianBlur stdDeviation='2'/></filter></defs></svg>",
            "$header<defs><filter id='bad'><feDropShadow/><feDropShadow/></filter></defs></svg>",
            "$header<defs><filter id='bad'><feDropShadow><script>bad()</script></feDropShadow></filter></defs></svg>",
            "$header<defs><filter id='bad'><feDropShadow onload='bad()'/></filter></defs></svg>",
            "$header<defs><filter id='bad'><feDropShadow xlink:href='#bad'/></filter></defs></svg>",
            "$header<defs><filter id='bad'><feDropShadow flood-color='url(https://example.invalid/a)'/></filter></defs></svg>",
            "$header<defs><filter id='bad'/></defs></svg>",
            "$header<feDropShadow/></svg>",
            "$header<rect id='duplicate'/><rect id='duplicate'/></svg>",
            "<?xml-stylesheet href='https://example.invalid/style.css'?>$good",
            header + "<g>".repeat(70) + "</g>".repeat(70) + "</svg>"
        )) assertTrue("Unsafe SVG must be rejected", runCatching { validateSvgBytes(bad.toByteArray()) }.isFailure)
        // Reverse declaration order intentionally exercises already-visited suffixes.
        val chain = (13 downTo 0).joinToString("") { i ->
            if (i == 13) "<linearGradient id='g13'/>"
            else "<linearGradient id='g$i' xlink:href='#g${i + 1}'/>"
        }
        assertTrue("Long local reference chain must be rejected", runCatching {
            validateSvgBytes(("$header<defs>$chain</defs></svg>").toByteArray())
        }.isFailure)
        assertTrue(isSvgName("MARK.SVGZ"))
        assertTrue(isSvgMime("image/svg+xml; charset=utf-8"))
        assertTrue(runCatching { validateSvgBytes(ByteArray(SVG_MAX_BYTES + 1)) }.isFailure)
        // The compressed form is bounded after inflation and uses the same parser.
        val compressed = java.io.File.createTempFile("vector", ".svgz", context.cacheDir)
        try {
            java.util.zip.GZIPOutputStream(compressed.outputStream()).use { it.write(shadow.toByteArray()) }
            val decoded = decodeStillPreview(resolver, Uri.fromFile(compressed), compressed.name, 128)
            try { assertEquals(Color.BLUE, decoded.getPixel(decoded.width / 2, decoded.height / 2)) }
            finally { decoded.recycle() }
            java.util.zip.GZIPOutputStream(compressed.outputStream()).use { output ->
                repeat(SVG_MAX_BYTES / 16384 + 1) { output.write(ByteArray(16384)) }
            }
            assertTrue("Inflated SVG budget", runCatching { readSvg(resolver, Uri.fromFile(compressed)) }.isFailure)
        } finally { compressed.delete() }
    }

    /** Actual provider scaling and repeated bounded decoder observations.
     * Only disposable owned fixtures; no move, trash or decision is authorized. */
    private suspend fun auditProviderScale() {
        val token = System.nanoTime()
        val folder = "Pictures/SPCAuditScale" + token + "/"
        val images = mutableListOf<Uri>()
        val digests = linkedMapOf<Uri, String>()
        val catalog = MediaCatalog(context)
        val dao = AppDatabase.get(context).dao()
        val queue = dao.allPending().toSet()
        fun sample(): String {
            val info = android.os.Debug.MemoryInfo().also { android.os.Debug.getMemoryInfo(it) }
            val runtime = Runtime.getRuntime()
            val fds = requireNotNull(File("/proc/self/fd").list()).size
            return listOf(info.totalPss.toLong(), runtime.totalMemory() - runtime.freeMemory(),
                android.os.Debug.getNativeHeapAllocatedSize(), fds.toLong()).joinToString(":")
        }
        for (size in listOf(64, 512)) {
            while (images.size < size) {
                val index = images.size
                val large = index % 64 == 0
                val uri = create("scale_" + index + ".jpg", folder, width = if (large) 1600 else 24,
                    height = if (large) 1200 else 24, patterned = large)
                images += uri
                digests[uri] = hash(uri)
            }
            val expected = images.toSet()
            val times = mutableListOf<Long>()
            repeat(3) {
                val start = SystemClock.elapsedRealtimeNanos()
                val observed = catalog.loadPhotos().filter { it.uri in expected }
                times += SystemClock.elapsedRealtimeNanos() - start
                assertEquals(expected, observed.map { it.uri }.toSet())
                assertEquals(size, observed.size)
                assertTrue(observed.all { it.path == folder })
            }
            android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_PROVIDER_SCALE_PASS rows=" + size +
                " scan_ns=" + times.joinToString(","))
        }
        val representative = images.filterIndexed { index, _ -> index % 64 == 0 }
        assertEquals(8, representative.size)
        val samples = mutableListOf(sample())
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            repeat(4) {
                for (uri in representative) {
                    val bitmap = requireNotNull(decodeStillPreview(resolver, uri, "audit.jpg", 512))
                    try {
                        assertTrue(bitmap.width in 1..512 && bitmap.height in 1..512)
                    } finally { bitmap.recycle() }
                    assertEquals(digests.getValue(uri), hash(uri))
                }
                samples += sample()
            }
        }
        for (uri in images) {
            assertEquals(digests.getValue(uri), hash(uri))
            assertEquals(folder, metadata(uri).path)
        }
        assertEquals(queue, dao.allPending().toSet())
        android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_PROVIDER_RESOURCE_PASS rows=512 decoded=32 unchanged=512 " +
            "samples_pss_kb_java_native_fds=" + samples.joinToString(","))
    }

    @Test fun realMediaProviderMovesOwnedJpegWithoutRewritingBytes() = runBlocking {
        if (InstrumentationRegistry.getArguments().getString("spc_audit_provider_scale") == "true") {
            auditProviderScale()
            return@runBlocking
        }
        val uri = create("m06_single_${System.nanoTime()}.jpg")
        val expected = bytes(uri)
        val entry = decision(uri)
        db.dao().savePending(entry)
        val result = MediaOperations(context, db.dao()).executeAfterConsent(listOf(entry), false)
        assertEquals("Move failure: ${result.lastError}", 1, result.completed)
        assertNull(result.lastError)
        assertNull(db.dao().pendingFor(uri.toString()))
        assertEquals(destination, metadata(uri).path)
        assertArrayEquals(expected, bytes(uri))
        assertEquals(entry.sourceSize, metadata(uri).size)
    }

    @Test fun realProviderCollisionPreservesExistingImageAndRenamesOnlyIncoming() = runBlocking {
        val name = "m06_collision_${System.nanoTime()}.jpg"
        val existing = create(name, destination, Color.RED)
        val incoming = create(name, origin, Color.GREEN)
        val prior = bytes(existing)
        val incomingBytes = bytes(incoming)
        val entry = decision(incoming)
        db.dao().savePending(entry)
        val result = MediaOperations(context, db.dao()).executeAfterConsent(listOf(entry), false)
        assertEquals("Collision failure: ${result.lastError}", 1, result.completed)
        assertEquals(name, metadata(existing).name)
        assertArrayEquals(prior, bytes(existing))
        assertEquals(destination, metadata(incoming).path)
        assertNotEquals(name, metadata(incoming).name)
        assertTrue(metadata(incoming).name.endsWith(".jpg"))
        assertArrayEquals(incomingBytes, bytes(incoming))
    }

    @Test fun realProviderExifCollisionUsesOriginalWallClockAndNumberedSuffix() = runBlocking {
        val name = "m06_exif_${System.nanoTime()}.jpg"
        val stem = name.removeSuffix(".jpg")
        val original = create(name, destination, Color.RED)
        val one = createWithCaptureExif(
            name, origin, Color.GREEN, "2021:02:03 04:05:06"
        )
        // Use distinct source directories to avoid MediaStore's own automatic
        // source filename collision. This test targets destination collisions.
        val alternateSource = "Pictures/SwipePhotoCleanerM06SourceAlternate/"
        val two = createWithCaptureExif(
            name, alternateSource, Color.BLUE, "2021:02:03 04:05:06"
        )
        assertEquals(name, metadata(one).name)
        assertEquals(name, metadata(two).name)
        assertEquals(origin, metadata(one).path)
        assertEquals(alternateSource, metadata(two).path)
        // Publish short fixtures first: IS_PENDING adds its own temporary prefix.
        // Rename the published rows to an exact 250-byte name before queueing.
        val longName = (stem + "_").padEnd(246, 'x') + ".jpg"
        for (uri in listOf(original, one, two)) {
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, longName)
            }, null, null))
            assertEquals(longName, metadata(uri).name)
        }
        val hashes = listOf(original, one, two).associateWith(::hash)
        val entries = listOf(decision(one), decision(two))
        entries.forEach { db.dao().savePending(it) }

        val result = MediaOperations(context, db.dao())
            .executeAfterConsent(entries, false)
        assertEquals("EXIF collision batch: ${result.lastError}", 2, result.completed)
        assertNull(result.lastError)
        assertEquals(longName, metadata(original).name)
        assertEquals(longName.removeSuffix(".jpg").take(235) + "_20210203_040506.jpg", metadata(one).name)
        assertEquals(longName.removeSuffix(".jpg").take(233) + "_20210203_040506_2.jpg", metadata(two).name)
        assertEquals(destination, metadata(one).path)
        assertEquals(destination, metadata(two).path)
        for (uri in listOf(one, two)) {
            val captured = resolver.openInputStream(uri)!!.use { source ->
                ExifInterface(source).getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
            }
            assertEquals("2021:02:03 04:05:06", captured)
        }
        for ((uri, expected) in hashes) assertEquals(
            "Media bytes must survive EXIF collision renaming", expected, hash(uri)
        )
        assertTrue(db.dao().allPending().isEmpty())
    }

    @Test fun interruptedJournalReconcilesOnlyIntactSourceAndKeepsRenamedUnverified() = runBlocking {
        val untouched = create("m06_unmoved_${System.nanoTime()}.jpg")
        val altered = create("m06_inflight_renamed_${System.nanoTime()}.jpg")
        val intact = decision(untouched).copy(
            operationState = "in_flight",
            expectedName = metadata(untouched).name,
            expectedSha256 = hash(untouched)
        )
        val uncertain = decision(altered).copy(
            operationState = "in_flight",
            expectedName = metadata(altered).name,
            expectedSha256 = hash(altered)
        )
        db.dao().savePending(intact)
        db.dao().savePending(uncertain)
        assertEquals(1, resolver.update(altered, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "m06_external_${System.nanoTime()}.jpg")
        }, null, null))
        val unchangedHash = hash(untouched)
        val renamedHash = hash(altered)

        MediaOperations(context, db.dao()).reconcileInterrupted()
        val retryable = requireNotNull(db.dao().pendingFor(untouched.toString()))
        assertEquals("pending", retryable.operationState)
        assertNull(retryable.expectedSha256)
        assertNull(retryable.expectedName)
        assertTrue(retryable.errorMessage.orEmpty().contains("Reconfirm"))
        val blocked = requireNotNull(db.dao().pendingFor(altered.toString()))
        assertEquals("in_flight", blocked.operationState)
        assertNotNull(blocked.expectedSha256)
        assertTrue(blocked.errorMessage.orEmpty().contains("cannot be verified"))
        assertEquals(origin, metadata(untouched).path)
        assertEquals(origin, metadata(altered).path)
        assertEquals(unchangedHash, hash(untouched))
        assertEquals(renamedHash, hash(altered))
    }

    @Test fun reopenedDiskJournalSeparatesMovedRetryableAndUnsafeSources() = runBlocking {
        // This tests persistent recovery using a REAL disk-backed Room database
        // and genuine synthetic MediaProvider images. Closing/reopening Room
        // simulates the persisted state after a crash; it does not claim an
        // operating-system process kill occurred during the provider update.
        val moved = create("m06_disk_moved_${System.nanoTime()}.jpg")
        val untouched = create("m06_disk_untouched_${System.nanoTime()}.jpg")
        val renamed = create("m06_disk_changed_${System.nanoTime()}.jpg")
        val photos = listOf(moved, untouched, renamed)
        val hashes = photos.associateWith(::hash)
        val meta = photos.associateWith(::metadata)
        val databaseName = "m06-journal-${System.nanoTime()}.db"
        context.deleteDatabase(databaseName)
        fun openJournal() = Room.databaseBuilder(
            context, AppDatabase::class.java, databaseName
        ).allowMainThreadQueries().build()
        try {
            val initial = openJournal()
            try {
                photos.forEach { uri ->
                    val entry = decision(uri)
                    initial.dao().savePending(entry.copy(
                        operationState = "in_flight",
                        expectedName = entry.originalName,
                        expectedSha256 = hashes.getValue(uri)
                    ))
                }
                assertEquals(3, initial.dao().allPending().size)
            } finally {
                initial.close()
            }

            // Three outcomes that a new process must distinguish by observing
            // MediaStore, never merely by reading the old journal state.
            assertEquals(1, resolver.update(moved, ContentValues().apply {
                put(MediaStore.MediaColumns.RELATIVE_PATH, destination)
            }, null, null))
            val externalName = "m06_external_after_journal_${System.nanoTime()}.jpg"
            assertEquals(1, resolver.update(renamed, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, externalName)
            }, null, null))
            assertEquals(destination, metadata(moved).path)
            assertEquals(origin, metadata(untouched).path)
            assertEquals(externalName, metadata(renamed).name)

            val reopened = openJournal()
            try {
                val operations = MediaOperations(context, reopened.dao())
                assertEquals(3, reopened.dao().allPending().size)
                operations.reconcileInterrupted()
                assertNull("Verified move must not be queued twice",
                    reopened.dao().pendingFor(moved.toString()))

                val safe = requireNotNull(reopened.dao().pendingFor(untouched.toString()))
                assertEquals("pending", safe.operationState)
                assertNull(safe.expectedName)
                assertNull(safe.expectedSha256)
                assertTrue("Safe untouched photo must require new confirmation",
                    safe.errorMessage.orEmpty().contains("Reconfirm"))

                val blocked = requireNotNull(reopened.dao().pendingFor(renamed.toString()))
                assertEquals("in_flight", blocked.operationState)
                assertNotNull(blocked.expectedSha256)
                assertTrue(blocked.errorMessage.orEmpty().contains("cannot be verified"))
                assertEquals(2, reopened.dao().allPending().size)

                // Reopening again must not resurrect a completed move or allow
                // an unsafe automatic retry. Retry an unverified item fail-closed.
                operations.reconcileInterrupted()
                assertEquals(setOf(untouched.toString(), renamed.toString()),
                    reopened.dao().allPending().map { it.photoUri }.toSet())
                val denied = operations.executeAfterConsent(listOf(blocked), false)
                assertEquals(0, denied.completed)
                assertEquals(1, denied.total)
                assertNotNull(denied.lastError)
                assertEquals("in_flight",
                    reopened.dao().pendingFor(renamed.toString())?.operationState)

                // With renewed explicit approval, only the unchanged source
                // may move. Existing moved and unsafe files remain untouched.
                val approved = operations.executeAfterConsent(listOf(safe), false)
                assertEquals("Safe retry failed: ${approved.lastError}", 1, approved.completed)
                assertNull(reopened.dao().pendingFor(untouched.toString()))
                assertEquals(setOf(renamed.toString()),
                    reopened.dao().allPending().map { it.photoUri }.toSet())
            } finally {
                reopened.close()
            }
            assertEquals(destination, metadata(moved).path)
            assertEquals(destination, metadata(untouched).path)
            assertEquals(origin, metadata(renamed).path)
            assertEquals(externalName, metadata(renamed).name)
            for (uri in photos) {
                assertEquals("Recovery must never rewrite a source image", hashes.getValue(uri),
                    hash(uri))
                assertEquals("Recovery must preserve image size", meta.getValue(uri).size,
                    metadata(uri).size)
            }
        } finally {
            context.deleteDatabase(databaseName)
        }
    }

    @Test fun twoFolderPairsAndKeepTrashShareOneQueueWithoutCrossModeDuplicates() = runBlocking {
        // Real disposable MediaProvider items, but the queue and mode cursors
        // are exercised through the production Room DAO without UI timing.
        val queuedPhoto = create("m06_modes_queued_${System.nanoTime()}.jpg")
        val keptPhoto = create("m06_modes_kept_${System.nanoTime()}.jpg", shade = Color.GREEN)
        val trashPhoto = create("m06_modes_trash_${System.nanoTime()}.jpg", shade = Color.RED)
        val protectedHashes = listOf(queuedPhoto, keptPhoto, trashPhoto).associateWith(::hash)
        val firstPair = FolderPair(
            leftPath = "Pictures/M06ModesFirstLeft/",
            rightPath = "Pictures/M06ModesFirstRight/"
        )
        val secondPair = FolderPair(
            leftPath = "Pictures/M06ModesSecondLeft/",
            rightPath = "Pictures/M06ModesSecondRight/"
        )
        val firstId = db.dao().savePair(firstPair)
        val secondId = db.dao().savePair(secondPair)
        val firstMode = "pair:$firstId"
        val secondMode = "pair:$secondId"
        val queued = decision(queuedPhoto, firstPair.leftPath)
        val firstCursor = SortProgress(firstMode, 300L, 3L)
        val rejectedSecondCursor = SortProgress(secondMode, 200L, 2L)
        assertTrue(db.dao().queueAndAdvance(queued, firstCursor))
        assertFalse(db.dao().queueAndAdvance(
            queued.copy(destinationPath = secondPair.rightPath), rejectedSecondCursor
        ))
        assertFalse(db.dao().keepAndAdvance(
            KeepReview(queuedPhoto.toString()), SortProgress("keep-trash", 300L, 3L)
        ))
        assertEquals(queued, db.dao().pendingFor(queuedPhoto.toString()))
        assertEquals(firstCursor, db.dao().progressFor(firstMode))
        assertNull(db.dao().progressFor(secondMode))
        assertNull(db.dao().progressFor("keep-trash"))

        // Keep is a review mark only for Keep/Trash, not a physical move and
        // not an exclusion from a regular folder pair.
        val keepCursor = SortProgress("keep-trash", 200L, 2L)
        assertTrue(db.dao().keepAndAdvance(KeepReview(keptPhoto.toString()), keepCursor))
        assertNotNull(db.dao().keptFor(keptPhoto.toString()))
        val secondQueued = decision(keptPhoto, secondPair.rightPath)
        val secondCursor = SortProgress(secondMode, 100L, 1L)
        assertTrue(db.dao().queueAndAdvance(secondQueued, secondCursor))
        assertNotNull(db.dao().keptFor(keptPhoto.toString()))

        val trashQueued = decision(trashPhoto).copy(target = "trash", destinationPath = null)
        val trashCursor = SortProgress("keep-trash", 50L, 1L)
        assertTrue(db.dao().queueAndAdvance(trashQueued, trashCursor))
        assertFalse(db.dao().queueAndAdvance(
            trashQueued.copy(target = "folder", destinationPath = firstPair.rightPath),
            SortProgress(firstMode, 50L, 1L)
        ))
        assertEquals(firstCursor, db.dao().progressFor(firstMode))
        assertEquals(secondCursor, db.dao().progressFor(secondMode))
        assertEquals(trashCursor, db.dao().progressFor("keep-trash"))
        assertEquals(3, db.dao().allPending().size)

        // Approve only the first pair's photo: other pair and trash decisions
        // must remain queued, with each cursor and Keep review untouched.
        val outcome = MediaOperations(context, db.dao())
            .executeAfterConsent(listOf(queued), false)
        assertEquals("First pair move failed: ${outcome.lastError}", 1, outcome.completed)
        assertNull(db.dao().pendingFor(queuedPhoto.toString()))
        assertEquals(firstPair.leftPath, metadata(queuedPhoto).path)
        assertEquals(secondQueued, db.dao().pendingFor(keptPhoto.toString()))
        assertEquals(trashQueued, db.dao().pendingFor(trashPhoto.toString()))
        assertEquals(2, db.dao().allPending().size)
        assertNotNull(db.dao().keptFor(keptPhoto.toString()))
        assertEquals(firstCursor, db.dao().progressFor(firstMode))
        assertEquals(secondCursor, db.dao().progressFor(secondMode))
        assertEquals(trashCursor, db.dao().progressFor("keep-trash"))
        assertEquals(origin, metadata(keptPhoto).path)
        assertEquals(origin, metadata(trashPhoto).path)
        assertFalse(isTrashed(trashPhoto))
        for ((uri, expectedHash) in protectedHashes) {
            assertEquals("Cross-mode actions must not rewrite image bytes",
                expectedHash, hash(uri))
        }
    }

    @Test fun actualHomeAndReviewKeepTwoPairsAndTrashQueuesSeparatedAfterRelaunch() =
        runBlocking {
        // The real MainActivity observes disk-backed production Room.
        // Unlike the in-memory two-pair DAO test, traverse each Review screen
        // and relaunch the Activity while the saved queues are still present.
        val token = System.nanoTime()
        val firstPath = "Pictures/M06ChainedFirst" + token + "/"
        val secondPath = "Pictures/M06ChainedSecond" + token + "/"
        val firstPair = FolderPair(
            leftPath = firstPath, rightPath = "Pictures/M06ChainedFirstOther" + token + "/"
        )
        val secondPair = FolderPair(
            leftPath = "Pictures/M06ChainedSecondOther" + token + "/",
            rightPath = secondPath
        )
        val first = create("m06_chain_first_" + token + ".jpg")
        val second = create("m06_chain_second_" + token + ".jpg", shade = Color.GREEN)
        val trash = create("m06_chain_trash_" + token + ".jpg", shade = Color.RED)
        val reviewedKeep = create("m06_chain_keep_" + token + ".jpg", shade = Color.YELLOW)
        val originals = listOf(first, second, trash, reviewedKeep).associateWith(::metadata)
        val hashes = originals.keys.associateWith(::hash)
        val dao = AppDatabase.get(context).dao()
        val firstId = dao.savePair(firstPair)
        val secondId = dao.savePair(secondPair)
        val keyOne = "pair:" + firstId
        val keyTwo = "pair:" + secondId
        val keepKey = "keep-trash"
        val selected = listOf(first, second, trash, reviewedKeep).map { it.toString() }
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        suspend fun showReview(homeLabel: String, title: String, pendingCount: Int, captureTrash: Boolean = false) {
            assertNotNull("Home did not render",
                device.wait(Until.findObject(By.text("SwipePhotoCleaner")), 15_000))
            val homeSelector = if (homeLabel.endsWith('/')) By.res("folderPreview:$homeLabel")
                else if (homeLabel.startsWith("Pending trash (")) By.res("homePendingTrash")
                else By.text(homeLabel)
            findHomeNode(device, homeSelector, homeLabel).click()
            assertNotNull("Wrong review title for " + homeLabel,
                device.wait(Until.findObject(By.text(title)), 10_000))
            val expected = if (pendingCount == 1) "1 pending photo"
                else pendingCount.toString() + " pending photos"
            assertNotNull("Review not isolated to expected folder: " + homeLabel,
                device.wait(Until.findObject(By.text(expected)), 10_000))
            assertTrue("Review must show synthetic image thumbnails",
                device.wait(Until.hasObject(By.desc("Photo")), 10_000))
            if (captureTrash) {
                captureVisualEvidence("trash-review")
                requireNotNull(device.wait(Until.findObject(By.text("Select")), 8_000)).click()
                requireNotNull(device.wait(Until.findObject(By.desc("Select all")), 8_000)).click()
                awaitReviewExecute(device, isTrash = true, count = 1)
                captureVisualEvidence("trash-selected")
                clickReviewExecute(device, isTrash = true, count = 1)
                assertNotNull(device.wait(Until.findObject(By.text("Move to system trash?")), 8_000))
                captureVisualEvidence("trash-confirmation")
                requireNotNull(device.wait(Until.findObject(By.text("Cancel")), 8_000)).click()
                awaitReviewExecute(device, isTrash = true, count = 1)
                captureVisualEvidence("trash-return-selected")

                // The fixed Trash shortcut is intentionally scoped. Test
                // switching groups through the separate unified Home entry.
                device.pressBack()
                requireNotNull(device.wait(Until.findObject(By.res("homeAllPending").enabled(true)), 15_000)).click()
                val totalPending = dao.allPending().count { !it.archivedUnresolved }
                val allGroup = awaitNativeAction(device, "reviewDestinationGroup",
                    "All pending ($totalPending)", enabled = true, stableForMs = 300)
                assertTrue(device.click(allGroup.first, allGroup.second))
                val trashGroup = awaitNativeAction(device, "reviewDestination:trash:",
                    "Trash (1)", enabled = true, stableForMs = 300, popupScopeTag = "reviewDestinationMenu")
                assertTrue(device.click(trashGroup.first, trashGroup.second))
                awaitNativeAction(device, "reviewDestinationGroup", "Trash (1)", enabled = true, stableForMs = 300)
                val select = awaitNativeAction(device, "reviewSelectionToggle", "Select", enabled = true, stableForMs = 300)
                assertTrue(device.click(select.first, select.second))
                clickReviewSelectAll(device, false)
                awaitReviewExecute(device, isTrash = true, count = 1)
                awaitReviewCheckedTiles(device, mapOf(trash.toString() to true), verifyPixels = false)
                // Switching groups must retire the old checked selection,
                // not transfer it to another destination.
                val (groupX, groupY) = awaitNativeAction(device, "reviewDestinationGroup",
                    "Trash (1)", enabled = true, stableForMs = 300)
                assertTrue(device.click(groupX, groupY))
                val firstLabel = firstPath.trimEnd('/').substringAfterLast('/') + " (1)"
                val firstTag = "reviewDestination:folder:$firstPath"
                val (folderX, folderY) = awaitNativeAction(device, firstTag,
                    firstLabel, enabled = true, stableForMs = 300, popupScopeTag = "reviewDestinationMenu")
                captureVisualEvidence("review-destination-groups")
                assertTrue(device.click(folderX, folderY))
                awaitNativeAction(device, "reviewDestinationGroup", firstLabel, enabled = true, stableForMs = 300)
                awaitNativeAction(device, "reviewSelectionToggle", "Select", enabled = true, stableForMs = 300)
                assertNotNull(device.wait(Until.findObject(By.res("reviewTile:$first")), 10_000))
                assertTrue(device.wait(Until.gone(By.res("reviewTile:$trash")), 10_000))
                assertEquals(setOf(first.toString()), reviewTiles(device).keys)
                assertFalse(device.hasObject(By.res("reviewSelectionCount")))
                val totalNode = requireNotNull(device.wait(Until.findObject(By.res("reviewTotalCount").text("1 pending photo")), 8_000))
                val groupNode = requireNotNull(device.wait(Until.findObject(By.res("reviewDestinationGroup")), 8_000))
                val totalBounds = totalNode.visibleBounds
                val groupBounds = groupNode.visibleBounds
                val maxCountHeight = (48 * context.resources.displayMetrics.density).toInt()
                assertTrue("Long group name must not squeeze the full summary: count=$totalBounds group=$groupBounds",
                    totalBounds.height() in 1..maxCountHeight && totalBounds.bottom <= groupBounds.top)
                captureVisualEvidence("review-destination-filtered")
                val tile = awaitBlueReviewTile(device, first, "filtered Review preview")
                assertTrue(device.click(tile.centerX(), tile.centerY()))
                val preview = requireNotNull(device.wait(Until.findObject(By.res("albumPreview")), 10_000))
                assertNotNull(preview.findObject(By.text(firstPath.trimEnd('/').substringAfterLast('/'))))
                assertNotNull(preview.findObject(By.text(firstPath)))
                assertNotNull(preview.findObject(By.text("1/1")))
                device.pressBack()
                awaitNativeAction(device, "reviewDestinationGroup", firstLabel, enabled = true, stableForMs = 300)
                assertEquals(setOf(first.toString()), reviewTiles(device).keys)
            }
            device.pressBack()
            assertNotNull("Review Back must return to Home",
                device.wait(Until.findObject(By.text("SwipePhotoCleaner")), 10_000))
        }
        try {
            assertTrue(dao.queueAndAdvance(
                decision(first, firstPath), SortProgress(keyOne, 310L, 3L)
            ))
            assertTrue(dao.queueAndAdvance(
                decision(second, secondPath), SortProgress(keyTwo, 210L, 2L)
            ))
            assertTrue(dao.keepAndAdvance(
                KeepReview(reviewedKeep.toString()), SortProgress(keepKey, 110L, 1L)
            ))
            // Keep is only a review mark: the same image can subsequently
            // receive a folder destination without losing its Keep mark.
            assertTrue(dao.queueAndAdvance(
                decision(reviewedKeep, secondPath), SortProgress(keyTwo, 90L, 1L)
            ))
            assertTrue(dao.queueAndAdvance(
                decision(trash).copy(target = "trash", destinationPath = null),
                SortProgress(keepKey, 60L, 1L)
            ))
            assertEquals(4, dao.allPending().count { it.photoUri in selected })
            assertNotNull(dao.keptFor(reviewedKeep.toString()))
            assertEquals(SortProgress(keyOne, 310L, 3L), dao.progressFor(keyOne))
            assertEquals(SortProgress(keyTwo, 90L, 1L), dao.progressFor(keyTwo))
            assertEquals(SortProgress(keepKey, 60L, 1L), dao.progressFor(keepKey))
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_IMAGES)

            repeat(2) { launchNumber ->
                ActivityScenario.launch(MainActivity::class.java).use {
                    showReview(firstPath, firstPath.trimEnd('/').substringAfterLast('/'), 1)
                    showReview(secondPath, secondPath.trimEnd('/').substringAfterLast('/'), 2)
                    showReview("Pending trash (1)", "Pending trash", 1, captureTrash = launchNumber == 0)
                    assertEquals("Keep review mark lost across UI navigation",
                        reviewedKeep.toString(),
                        dao.keptFor(reviewedKeep.toString())?.photoUri)
                    assertEquals("A second visit must not create new decisions", 4,
                        dao.allPending().count { it.photoUri in selected })
                }
                println("M06_CHAINED_REAL_HOME_REVIEW_PASS launch=" + launchNumber)
            }
            // Navigation and Activity recreation never commit MediaStore moves.
            originals.forEach { (uri, oldMeta) ->
                assertEquals(oldMeta, metadata(uri))
                assertEquals(hashes.getValue(uri), hash(uri))
            }
            assertEquals(4, dao.allPending().count { it.photoUri in selected })
        } finally {
            dao.removePending(selected)
            dao.removeKept(reviewedKeep.toString())
            dao.deletePair(firstPair.copy(id = firstId))
            dao.deletePair(secondPair.copy(id = secondId))
        }
    }

    // Stable URI-keyed tile identities are the actionable accessibility
    // nodes. Android can prune or delay individual decorative child nodes.
    private fun reviewTiles(device: UiDevice): Map<String, UiObject2> =
        device.findObjects(By.res(Pattern.compile("^reviewTile:.*"))).associateBy {
            it.resourceName.orEmpty().removePrefix("reviewTile:")
        }

    /** Actual decoded blue thumbnail at the exact URI-keyed actionable tile. */
    private fun awaitBlueReviewTile(device: UiDevice, uri: Uri, label: String): Rect {
        // The decoded image's generic child description can be
        // absent from the native tree. The actionable tile owns the
        // exact URI, so wait for fresh geometry AND real decoded
        // pixels before a single physical tap.
        val tileTag = "reviewTile:$uri"
        val tileDeadline = SystemClock.uptimeMillis() + 15_000L
        var previous: Rect? = null
        var ready: Rect? = null
        do {
            val nodes = freshNativeNodes(setOf("reviewGrid", tileTag))
            val tile = nodes[tileTag]
            val grid = nodes["reviewGrid"]?.bounds
            val bounds = tile?.bounds
            if (tile != null && tile.enabled && tile.clickable && bounds != null &&
                grid != null && grid.contains(bounds) &&
                bounds.width() > 0 && kotlin.math.abs(bounds.width() - bounds.height()) <= 3 &&
                bounds.left >= 0 && bounds.top >= 0 &&
                bounds.right <= device.displayWidth && bounds.bottom <= device.displayHeight) {
                val raw = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
                val decoded = if (raw != null) try {
                    val bitmap = if (raw.config == Bitmap.Config.HARDWARE)
                        requireNotNull(raw.copy(Bitmap.Config.ARGB_8888, false)) else raw
                    try {
                        bounds.right <= bitmap.width && bounds.bottom <= bitmap.height &&
                            listOf(.35f, .5f, .65f).all { y ->
                                listOf(.35f, .5f, .65f).all { x ->
                                    val px = bitmap.getPixel(bounds.left + (bounds.width() * x).toInt(),
                                        bounds.top + (bounds.height() * y).toInt())
                                    Color.blue(px) > 180 && Color.red(px) < 60 && Color.green(px) < 60
                                }
                            }
                    } finally { if (bitmap !== raw) bitmap.recycle() }
                } finally { raw.recycle() } else false
                if (decoded && bounds == previous) {
                    ready = Rect(bounds)
                    break
                }
                previous = if (decoded) Rect(bounds) else null
            } else previous = null
            SystemClock.sleep(150)
        } while (SystemClock.uptimeMillis() < tileDeadline)
        if (ready == null) {
            runCatching { captureVisualEvidence("$label-tile-diagnostic", awaitIdle = false) }
            throw AssertionError("Decoded exact Review tile not ready: $tileTag; " +
                nativeWindowEvidence("reviewGrid", "reviewTile:") + "; " + foregroundSnapshot(device))
        }
        return requireNotNull(ready)
    }

    /** Same real checkmark pixel oracle for phone and a clipped wide grid. */
    private fun reviewSelectionGlyph(bitmap: Bitmap, tile: Rect): Boolean? {
        val density = context.resources.displayMetrics.density
        val inset = (6 * density).roundToInt() +
            ((26 * density).roundToInt() - (16 * density).roundToInt()) / 2
        val side = (16 * density).roundToInt()
        val bounds = Rect(tile.right - inset - side, tile.top + inset,
            tile.right - inset, tile.top + inset + side)
        if (bounds.left < tile.left || bounds.bottom > tile.bottom ||
            bounds.left < 0 || bounds.top < 0 ||
            bounds.right > bitmap.width || bounds.bottom > bitmap.height || bounds.isEmpty) return null
        fun closeColor(pixel: Int, expected: Int): Boolean =
            kotlin.math.abs(Color.red(pixel) - Color.red(expected)) <= 12 &&
                kotlin.math.abs(Color.green(pixel) - Color.green(expected)) <= 12 &&
                kotlin.math.abs(Color.blue(pixel) - Color.blue(expected)) <= 12
        // The glyph uses onPrimary on primary in both approved themes.
        val palettes = listOf(0xFF5B4299.toInt() to Color.WHITE,
            0xFFC7B6FF.toInt() to 0xFF25164B.toInt())
        val area = bounds.width() * bounds.height()
        return palettes.any { (fill, glyph) ->
            var ink = 0
            var shortArm = 0
            var longArm = 0
            var background = 0
            for (y in bounds.top until bounds.bottom) {
                for (x in bounds.left until bounds.right) {
                    val pixel = bitmap.getPixel(x, y)
                    if (closeColor(pixel, glyph)) {
                        ink++
                        val u = (x - bounds.left + 0.5f) / bounds.width()
                        val v = (y - bounds.top + 0.5f) / bounds.height()
                        if (u in 0.18f..0.42f && v in 0.48f..0.78f) shortArm++
                        if (u in 0.56f..0.85f && v in 0.24f..0.56f) longArm++
                    }
                    if (closeColor(pixel, fill)) background++
                }
            }
            ink > area / 30 && shortArm > area / 100 &&
                longArm > area / 100 && background > area / 2
        }
    }

    private fun awaitReviewCheckedTiles(
        device: UiDevice, expected: Map<String, Boolean>,
        verifyPixels: Boolean = false
    ) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        var diagnostic = "No stable tile sample"
        do {
            try {
                // Invalidate cached virtual descendants, particularly
                // across all-selected -> cleared and filter changes.
                freshNativeRoot(automation)?.recycle()
                val tiles = reviewTiles(device)
                val missing = expected.keys - tiles.keys
                val mismatched = expected.filter { (uri, checked) ->
                    tiles[uri]?.isChecked != checked
                }.keys
                diagnostic = "missing=${missing.size} mismatched=${mismatched.size}"
                if (missing.isEmpty() && mismatched.isEmpty()) {
                    if (!verifyPixels) return
                    val raw = requireNotNull(InstrumentationRegistry.getInstrumentation()
                        .uiAutomation.takeScreenshot())
                    try {
                        val bitmap = if (raw.config == Bitmap.Config.HARDWARE)
                            requireNotNull(raw.copy(Bitmap.Config.ARGB_8888, false)) else raw
                        try {
                            for ((uri, checked) in expected) {
                                val tile = requireNotNull(tiles[uri]).visibleBounds
                                assertTrue("Expected fully visible square tile", tile.width() > 0 &&
                                    kotlin.math.abs(tile.width() - tile.height()) <= 3)
                                val hasBadge = reviewSelectionGlyph(bitmap, tile)
                                assertNotNull("Selection glyph must be observable within $tile", hasBadge)
                                assertEquals("Actual theme-colored selection badge at $tile",
                                    checked, hasBadge == true)
                            }
                            return
                        } finally { if (bitmap !== raw) bitmap.recycle() }
                    } finally { raw.recycle() }
                }
            } catch (stale: StaleObjectException) {
                diagnostic = "Replaced accessibility sample"
            } catch (failure: AssertionError) {
                diagnostic = failure.message.orEmpty()
            }
            SystemClock.sleep(200)
        } while (SystemClock.uptimeMillis() < deadline)
        runCatching { captureVisualEvidence("review-checked-tiles-diagnostic", awaitIdle = false) }
        val selection = runCatching { reviewSelectAllDiagnostic() }.getOrElse { it.javaClass.simpleName }
        val fresh = runCatching { freshNativeNodes(expected.keys.map { "reviewTile:$it" }.toSet()) }
            .getOrDefault(emptyMap())
        val freshMismatches = expected.count { (uri, checked) ->
            fresh["reviewTile:$uri"]?.active != checked
        }
        Log.i("SPC_M07_GESTURE", "AUDIT_REVIEW_SELECT_FAILURE expected=${expected.size} " +
            "wantChecked=${expected.values.count { it }} fresh=${fresh.size} freshMismatches=$freshMismatches " +
            "last=$diagnostic selection=$selection")
        fail("Expected exact checked tile identities and rendered glyphs: $diagnostic; " +
            "fresh=${fresh.size} freshMismatches=$freshMismatches; $selection")
    }

    private data class ReviewGridFrame(
        val bounds: Rect, val hash: String, val rowStarts: List<Int>
    )

    /**
     * Verify real, decoded pixels across the three columns, then hash every
     * pixel in the actual grid viewport. Child Photo nodes are not an oracle
     * for layout: they may be stale, clipped or omitted even with correct pixels.
     */
    private fun reviewGridFrame(device: UiDevice, palette: List<Int>): ReviewGridFrame? {
        val bounds = device.findObject(By.res("reviewGrid"))?.visibleBounds ?: return null
        if (bounds.width() <= 0 || bounds.height() <= 0) return null
        val raw = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        try {
            val bitmap = if (raw.config == Bitmap.Config.HARDWARE)
                requireNotNull(raw.copy(Bitmap.Config.ARGB_8888, false)) else raw
            try {
                if (bounds.left < 0 || bounds.top < 0 ||
                    bounds.right > bitmap.width || bounds.bottom > bitmap.height) return null
                val rowStarts = mutableListOf<Int>()
                val columns = (0..2).map { bounds.left + bounds.width() * (2 * it + 1) / 6 }
                val maxGap = (3 * context.resources.displayMetrics.density).roundToInt() + 4
                var gap = 0
                var wasDecoded = false
                fun matches(pixel: Int, color: Int) =
                    kotlin.math.abs(Color.red(pixel) - Color.red(color)) <= 10 &&
                        kotlin.math.abs(Color.green(pixel) - Color.green(color)) <= 10 &&
                        kotlin.math.abs(Color.blue(pixel) - Color.blue(color)) <= 10
                for (y in bounds.top until bounds.bottom) {
                    val decoded = columns.all { x ->
                        val pixel = bitmap.getPixel(x, y)
                        palette.any { matches(pixel, it) }
                    }
                    if (decoded) {
                        if (!wasDecoded) rowStarts += y
                        gap = 0
                    } else if (++gap > maxGap) return null
                    wasDecoded = decoded
                }
                if (rowStarts.size < 3) return null
                val digest = MessageDigest.getInstance("SHA-256")
                val row = IntArray(bounds.width())
                val packed = ByteBuffer.allocate(row.size * 4)
                val ints = packed.asIntBuffer()
                for (y in bounds.top until bounds.bottom) {
                    bitmap.getPixels(row, 0, row.size, bounds.left, y, row.size, 1)
                    ints.clear()
                    ints.put(row)
                    digest.update(packed.array())
                }
                val hash = digest.digest().joinToString("") { "%02x".format(it) }
                return ReviewGridFrame(bounds, hash, rowStarts)
            } finally { if (bitmap !== raw) bitmap.recycle() }
        } finally { raw.recycle() }
    }

    private fun awaitReviewGridFrame(
        device: UiDevice, palette: List<Int>, expected: ReviewGridFrame? = null
    ): ReviewGridFrame {
        val deadline = SystemClock.uptimeMillis() + 18_000
        var previous: ReviewGridFrame? = null
        do {
            try {
                val frame = reviewGridFrame(device, palette)
                if (frame != null && frame == previous && (expected == null || frame == expected))
                    return frame
                previous = frame
            } catch (_: StaleObjectException) {
                previous = null
            }
            SystemClock.sleep(250)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Review grid must retain exact decoded viewport: expected=$expected last=$previous")
    }

    /**
     * A View/Compose idle signal is not a decoded-thumbnail signal. For these
     * seven known fixtures require their actual center pixels before capturing
     * the ordinary populated grid, rather than three loading placeholders.
     */
    private fun awaitDecodedContrastTiles(
        device: UiDevice, solidTiles: Map<String, Int>, checkerUri: String
    ) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        var consecutive = 0
        var diagnostic = "No tile pixels"
        fun near(pixel: Int, expected: Int): Boolean =
            kotlin.math.abs(Color.red(pixel) - Color.red(expected)) <= 16 &&
                kotlin.math.abs(Color.green(pixel) - Color.green(expected)) <= 16 &&
                kotlin.math.abs(Color.blue(pixel) - Color.blue(expected)) <= 16
        do {
            try {
                val tiles = reviewTiles(device)
                val raw = requireNotNull(InstrumentationRegistry.getInstrumentation()
                    .uiAutomation.takeScreenshot())
                try {
                    val bitmap = if (raw.config == Bitmap.Config.HARDWARE)
                        requireNotNull(raw.copy(Bitmap.Config.ARGB_8888, false)) else raw
                    try {
                        fun samples(uri: String): List<Int> {
                            val tile = tiles[uri]?.visibleBounds ?: return emptyList()
                            if (tile.width() <= 0 || kotlin.math.abs(tile.width() - tile.height()) > 3 ||
                                tile.left < 0 || tile.top < 0 ||
                                tile.right > bitmap.width || tile.bottom > bitmap.height) return emptyList()
                            // Four central checker-cell centers per axis, away
                            // from interpolation edges and the selection badge.
                            return (5..11 step 2).flatMap { y ->
                                (5..11 step 2).map { x ->
                                    bitmap.getPixel(tile.left + tile.width() * x / 16,
                                        tile.top + tile.height() * y / 16)
                                }
                            }
                        }
                        val undecoded = solidTiles.filter { (uri, expected) ->
                            val pixels = samples(uri)
                            pixels.size != 16 || pixels.count { near(it, expected) } < 14
                        }.keys
                        val checker = samples(checkerUri)
                        val black = checker.count { near(it, Color.BLACK) }
                        val white = checker.count { near(it, Color.WHITE) }
                        diagnostic = "undecoded=${undecoded.size}, checker black=$black white=$white"
                        consecutive = if (undecoded.isEmpty() && black >= 6 && white >= 6)
                            consecutive + 1 else 0
                        if (consecutive >= 2) return
                    } finally { if (bitmap !== raw) bitmap.recycle() }
                } finally { raw.recycle() }
            } catch (_: StaleObjectException) {
                consecutive = 0
                diagnostic = "Replaced tile hierarchy"
            }
            SystemClock.sleep(200)
        } while (SystemClock.uptimeMillis() < deadline)
        fail("Expected all seven actual decoded contrast thumbnails: $diagnostic")
    }

    private fun awaitExpandedSelectedUris(device: UiDevice, expected: Set<String>) {
        var searched = false
        for (uri in expected) {
            if (uri !in reviewTiles(device)) {
                searched = true
                findVisibleListNode(device, "reviewGrid", By.res("reviewTile:$uri"),
                    "Expanded selected tile") { foregroundSnapshot(device) }
            }
            // Never require an entirely visible square accessibility bound:
            // check the real URI's native state before capturing the grid.
            awaitReviewCheckedTiles(device, mapOf(uri to true))
        }
        if (searched) {
            val bounds = requireNotNull(device.findObject(By.res("reviewGrid"))).visibleBounds
            assertTrue("Return expanded grid to top", device.swipe(bounds.centerX(),
                bounds.top + bounds.height() / 5, bounds.centerX(),
                bounds.bottom - bounds.height() / 5, 16))
            device.waitForIdle()
        }
    }

    /**
     * The wide viewport can omit or clip bottom-row accessibility child
     * bounds even when the thumbnails are drawn. Derive seven actual cell
     * interiors from the four measured first-row squares and grid gaps.
     * Require all fixture colors (one each) and the decoded checkerboard.
     */
    private fun awaitExpandedContrastGrid(device: UiDevice, shades: List<Int>) {
        val deadline = SystemClock.uptimeMillis() + 20_000L
        var stable = 0
        var diagnostic = "No measured grid"
        fun near(pixel: Int, color: Int): Boolean =
            kotlin.math.abs(Color.red(pixel) - Color.red(color)) <= 16 &&
                kotlin.math.abs(Color.green(pixel) - Color.green(color)) <= 16 &&
                kotlin.math.abs(Color.blue(pixel) - Color.blue(color)) <= 16
        do {
            try {
                val grid = device.findObject(By.res("reviewGrid"))?.visibleBounds
                val tiles = reviewTiles(device).values.map { it.visibleBounds }
                    .filter { it.width() > 0 && it.height() > 0 }
                val top = tiles.minOfOrNull { it.top }
                val first = tiles.filter { it.top == top && it.width() > 0 &&
                    kotlin.math.abs(it.width() - it.height()) <= 3 }.sortedBy { it.left }
                if (grid != null && first.size == 4) {
                    val gap = first[1].left - first[0].right
                    val height = first[0].height()
                    val rects = first + first.take(3).map { Rect(it.left,
                        it.top + height + gap, it.right, it.bottom + height + gap) }
                    val raw = requireNotNull(InstrumentationRegistry.getInstrumentation()
                        .uiAutomation.takeScreenshot())
                    try {
                        val bitmap = if (raw.config == Bitmap.Config.HARDWARE)
                            requireNotNull(raw.copy(Bitmap.Config.ARGB_8888, false)) else raw
                        try {
                            val matched = mutableListOf<Int>()
                            var checker = 0
                            var selectedGlyphs = 0
                            rects.forEach { rect ->
                                // The wide grid is scrollable. Android can clip
                                // a few pixels of the last row (CI #128), but
                                // all interior sample points and at least 90%
                                // of each nominal cell must actually be visible.
                                val visible = Rect(rect)
                                val points = (5..11 step 2).flatMap { y ->
                                    (5..11 step 2).map { x ->
                                        (rect.left + rect.width() * x / 16) to
                                            (rect.top + rect.height() * y / 16)
                                    }
                                }
                                val samples = if (gap > 0 && visible.intersect(grid) &&
                                    visible.intersect(0, 0, bitmap.width, bitmap.height) &&
                                    visible.width() * 10 >= rect.width() * 9 &&
                                    visible.height() * 10 >= rect.height() * 9 &&
                                    points.all { (x, y) -> visible.contains(x, y) }) {
                                    points.map { (x, y) -> bitmap.getPixel(x, y) }
                                } else emptyList()
                                if (samples.isNotEmpty() && reviewSelectionGlyph(bitmap, rect) == true)
                                    selectedGlyphs++
                                val color = shades.firstOrNull { expected ->
                                    samples.count { near(it, expected) } >= 14
                                }
                                if (color != null) matched += color
                                else if (samples.count { near(it, Color.BLACK) } >= 6 &&
                                    samples.count { near(it, Color.WHITE) } >= 6) checker++
                            }
                            diagnostic = "firstRow=${first.size}, gap=$gap, grid=$grid, " +
                                "matched=${matched.size}, distinct=${matched.distinct().size}, checker=$checker, " +
                                "selectedGlyphs=$selectedGlyphs"
                            stable = if (matched.sorted() == shades.sorted() && checker == 1 && selectedGlyphs == 7)
                                stable + 1 else 0
                            if (stable >= 2) return
                        } finally { if (bitmap !== raw) bitmap.recycle() }
                    } finally { raw.recycle() }
                } else {
                    stable = 0
                    diagnostic = "firstRow=${first.size}, grid=$grid, accessibleTiles=${tiles.size}"
                }
            } catch (_: StaleObjectException) {
                stable = 0
                diagnostic = "Replaced tile hierarchy"
            }
            SystemClock.sleep(250)
        } while (SystemClock.uptimeMillis() < deadline)
        fail("Expected seven decoded cells and seven selected glyphs in actual four-column grid: $diagnostic")
    }

    private fun awaitReviewSelectAllState(device: UiDevice, checked: Boolean, partial: Boolean = false): Pair<Int, Int> {
        val expected = when {
            checked -> AccessibilityNodeInfo.CHECKED_STATE_TRUE
            partial -> AccessibilityNodeInfo.CHECKED_STATE_PARTIAL
            else -> AccessibilityNodeInfo.CHECKED_STATE_FALSE
        }
        val description = when {
            checked -> "All selected"
            partial -> "Partially selected"
            else -> "None selected"
        }
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val deadline = SystemClock.uptimeMillis() + 15_000L
        var diagnostic = "node not found"
        // UIAutomator 2.3's By.checked uses the deprecated boolean
        // API. Query the actual API-36+ tri-state accessibility node
        // by stable resource name, not a possibly merged description.
        fun inspect(node: AccessibilityNodeInfo): Rect? {
            if (node.viewIdResourceName == "reviewSelectAll") {
                // A traversal may return a cached virtual node even
                // after the text/count has recomposed. Refresh from
                // the provider before evaluating its native state.
                // A removed/replaced node is not a valid oracle.
                if (!node.refresh() || node.viewIdResourceName != "reviewSelectAll") {
                    diagnostic = "Select-all virtual node replaced during refresh"
                    return null
                }
                val state = if (android.os.Build.VERSION.SDK_INT >= 36) node.checked
                    else if (node.isChecked) AccessibilityNodeInfo.CHECKED_STATE_TRUE
                    else if (node.stateDescription?.toString() == "Partially selected")
                        AccessibilityNodeInfo.CHECKED_STATE_PARTIAL
                    else AccessibilityNodeInfo.CHECKED_STATE_FALSE
                diagnostic = "checked=$state, stateDescription=${node.stateDescription}, " +
                    "checkable=${node.isCheckable}, enabled=${node.isEnabled}, clickable=${node.isClickable}"
                // Compose may expose Indeterminate through the legacy
                // unchecked value plus the explicit state description,
                // even on API 36+. None/all still require exact checked
                // values; partial also verifies each tile below.
                val checkedStateMatches = state == expected ||
                    (partial && state == AccessibilityNodeInfo.CHECKED_STATE_FALSE)
                if (node.isCheckable && node.isEnabled && node.isClickable && node.isVisibleToUser &&
                    checkedStateMatches && node.stateDescription?.toString() == description) {
                    val bounds = Rect()
                    node.getBoundsInScreen(bounds)
                    if (!bounds.isEmpty && bounds.left >= 0 && bounds.top >= 0 &&
                        bounds.right <= device.displayWidth && bounds.bottom <= device.displayHeight)
                        return bounds
                }
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                try { inspect(child)?.let { return it } }
                finally { child.recycle() }
            }
            return null
        }
        var previous: Rect? = null
        var stableSince = 0L
        do {
            val root = freshNativeRoot(automation)
            val bounds = if (root != null) try { inspect(root) }
                finally { root.recycle() } else null
            val now = SystemClock.uptimeMillis()
            if (bounds != null) {
                if (bounds != previous) { previous = bounds; stableSince = now }
                if (now - stableSince >= 300L) return bounds.centerX() to bounds.centerY()
            } else previous = null
            SystemClock.sleep(150)
        } while (SystemClock.uptimeMillis() < deadline)
        runCatching { captureVisualEvidence("review-select-all-diagnostic", awaitIdle = false) }
        throw AssertionError("Select-all accessibility expected $description ($expected), " +
            "$diagnostic; " + foregroundSnapshot(device))
    }
    // A delivered injection is not proof that the Compose callback ran.
    // Keep an exact, bounded fresh native sample to separate hit geometry,
    // a stale accessibility observation and an unchanged selection.
    /** Read only the actual Activity-scoped selection owner on failure.
     * Synthetic expected URIs only; no direct selection changes or retry. */
    private fun reviewOwnerDiagnostic(scenario: ActivityScenario<MainActivity>, expected: Set<String>): String =
        runCatching {
            var result = "owner unavailable"
            scenario.onActivity { activity ->
                val keys = androidx.lifecycle.ViewModelProvider(activity)[OrganizerViewModel::class.java]
                    .reviewSelection.value.keys
                result = "owner_count=${keys.size} owner_expected=${expected.size} " +
                    "owner_missing=${(expected - keys).size} owner_extra=${(keys - expected).size}"
            }
            result
        }.getOrElse { "owner observation failed: ${it.javaClass.simpleName}" }

    private fun reviewSelectAllDiagnostic(): String {
        val tags = setOf("reviewSelectAll", "reviewSelectionCount", "reviewSelectionToggle",
            "reviewTotalCount", "reviewReadyCount", "reviewExecute:move", "reviewExecute:trash")
        return freshNativeNodes(tags).toSortedMap().entries.joinToString(" | ") { (tag, node) ->
            "$tag text=${node.text} state=${node.stateDescription} checked=${node.checked} " +
                "enabled=${node.enabled} clickable=${node.clickable} bounds=${node.bounds}"
        }.ifEmpty { "no fresh Review selection nodes" }
    }
    private fun clickReviewSelectAll(device: UiDevice, checked: Boolean, partial: Boolean = false) {
        val (x, y) = awaitReviewSelectAllState(device, checked, partial)
        val before = runCatching { reviewSelectAllDiagnostic() }.getOrElse { it.javaClass.simpleName }
        val step = if (checked) "deselect-all" else if (partial) "complete-selection" else "select-all"
        Log.i("SPC_M07_GESTURE", "AUDIT_REVIEW_SELECT_INPUT step=$step x=$x y=$y before=$before")
        // Retain a single physical tap and the original subsequent independent
        // count, URI, pixel and execute assertions; never auto-toggle on failure.
        assertTrue("Select-all input did not reach accessible control", device.click(x, y))
    }

    /** The count is a real visible label, not a clickable action. Require
     * selection mode AND its fresh, tagged exact native text; the callers
     * independently verify actual checked URIs/glyphs and execute state. */
    private fun awaitReviewSelectionCount(device: UiDevice, count: Int) {
        val label = "$count selected"
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        var diagnostic = "count node missing"
        fun inspect(node: AccessibilityNodeInfo): Rect? {
            if (node.viewIdResourceName == "reviewSelectionCount") {
                if (!node.refresh() || node.viewIdResourceName != "reviewSelectionCount") {
                    diagnostic = "count node replaced during refresh"
                    return null
                }
                val bounds = Rect().also { node.getBoundsInScreen(it) }
                diagnostic = "text=${node.text}, visible=${node.isVisibleToUser}, bounds=$bounds"
                if (node.text?.toString() == label && node.isVisibleToUser &&
                    !bounds.isEmpty && bounds.left >= 0 && bounds.top >= 0 &&
                    bounds.right <= device.displayWidth && bounds.bottom <= device.displayHeight)
                    return bounds
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                try { inspect(child)?.let { return it } }
                finally { child.recycle() }
            }
            return null
        }
        try {
            awaitNativeAction(device, "reviewSelectionToggle", "Done", enabled = true, stableForMs = 300L)
            val deadline = SystemClock.uptimeMillis() + 15_000L
            var prior: Rect? = null
            var stableSince = 0L
            do {
                val root = freshNativeRoot(automation)
                val bounds = if (root != null) try { inspect(root) }
                    finally { root.recycle() } else null
                val now = SystemClock.uptimeMillis()
                if (bounds != null) {
                    if (prior != bounds) { prior = bounds; stableSince = now }
                    if (now - stableSince >= 300L) return
                } else prior = null
                SystemClock.sleep(150)
            } while (SystemClock.uptimeMillis() < deadline)
            throw AssertionError("Expected visible exactly $label in selection mode; $diagnostic")
        } catch (failure: AssertionError) {
            runCatching { captureVisualEvidence("review-select-all-diagnostic", awaitIdle = false) }
            throw AssertionError(failure.message + "; " + foregroundSnapshot(device) + "; " +
                nativeWindowEvidence("reviewSelection", "reviewSelectAll", "reviewExecute", "reviewTile:"), failure)
        }
    }

    private fun awaitReviewExecute(
        device: UiDevice, isTrash: Boolean, count: Int, enabled: Boolean = count > 0
    ): Pair<Int, Int> {
        val tag = if (isTrash) "reviewExecute:trash" else "reviewExecute:move"
        val label = if (isTrash) "Move to trash ($count)" else "Move ($count)"
        return try {
            awaitNativeAction(device, tag, label, enabled)
        } catch (failure: AssertionError) {
            runCatching { captureVisualEvidence("review-execute-diagnostic", awaitIdle = false) }
            throw AssertionError(failure.message + "; " + foregroundSnapshot(device), failure)
        }
    }

    private fun clickReviewExecute(device: UiDevice, isTrash: Boolean, count: Int) {
        val (x, y) = awaitReviewExecute(device, isTrash, count)
        assertTrue("Actual Review execute action did not receive physical input", device.click(x, y))
    }

    @Test fun phaseTwoPickerExclusionsAndHighContrastMultiSelectScreens() = runBlocking {
        // Capture the Phase 2 gaps on genuine Compose screens using only
        // disposable, app-owned synthetic JPEGs. Real photographs are never read.
        val token = System.nanoTime()
        val excludedPath = "Pictures/M07Excluded" + token + "/"
        val leftPath = "Pictures/M07ContrastLeft" + token + "/"
        val rightPath = "Pictures/M07ContrastRight" + token + "/"
        val shades = listOf(
            Color.WHITE, Color.BLACK, Color.BLUE,
            Color.YELLOW, Color.GREEN, Color.RED
        )
        val photos = shades.mapIndexed { index, shade ->
            create("m07_contrast_" + index + "_" + token + ".jpg", shade = shade)
        }.toMutableList()
        // Mix very light and very dark squares to expose checkmark contrast
        // problems invisible on solid-blue fixture screenshots.
        val patterned = requireNotNull(resolver.insert(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME,
                    "m07_checker_" + token + ".jpg")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, origin)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        ))
        fixtures += patterned
        val bitmap = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until 120) {
                for (x in 0 until 120) {
                    bitmap.setPixel(x, y, if ((x / 15 + y / 15) % 2 == 0)
                        Color.WHITE else Color.BLACK)
                }
            }
            requireNotNull(resolver.openOutputStream(patterned, "w")).use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it))
            }
        } finally {
            bitmap.recycle()
        }
        assertEquals(1, resolver.update(patterned, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, null, null))
        photos += patterned
        val expectedSolidTiles = photos.take(shades.size).map { it.toString() }.zip(shades).toMap()
        val fingerprints = photos.associateWith(::hash)
        val originalMeta = photos.associateWith(::metadata)
        val dao = AppDatabase.get(context).dao()
        val pair = FolderPair(leftPath = leftPath, rightPath = rightPath)
        val pairId = dao.savePair(pair)
        val exclusion = ExcludedFolder(excludedPath)
        val ids = photos.map { it.toString() }
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        try {
            dao.addExclusion(exclusion)
            photos.forEach { dao.savePending(decision(it, rightPath)) }
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_IMAGES)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                assertNotNull("Home did not load", device.wait(
                    Until.findObject(By.text("SwipePhotoCleaner")), 20_000))
                val settings = device.wait(Until.findObject(By.desc("Settings")), 10_000)
                assertNotNull("Settings gear is inaccessible", settings)
                settings!!.click()
                assertNotNull("Settings did not open",
                    device.wait(Until.findObject(By.text("Swipe exclusions")), 10_000))
                assertNotNull("Persisted exclusion missing from Settings",
                    device.wait(Until.findObject(By.text(excludedPath)), 10_000))
                captureVisualEvidence("settings-exclusions")

                val add = device.wait(Until.findObject(By.text("Add folder")), 8_000)
                assertNotNull("Settings folder picker trigger missing", add)
                add!!.click()
                assertNotNull("Settings folder picker did not appear",
                    device.wait(Until.findObject(By.text("Choose folder")), 10_000))
                captureVisualEvidence("folder-picker-settings")
                device.pressBack()
                assertTrue("Settings sheet did not dismiss",
                    device.wait(Until.gone(By.text("Choose folder")), 10_000) == true)
                device.pressBack()
                assertNotNull("Settings Back did not return Home",
                    device.wait(Until.findObject(By.text("SwipePhotoCleaner")), 10_000))

                // Home and the editor both display "New pair"; a text lookup
                // can match the Home button and falsely report navigation. The
                // loading storage header can also move the tap target.
                try {
                    requireNotNull(device.wait(Until.findObject(By.res("homeList")), 15_000)) {
                        "Settings Back did not return to actual Home: " + foregroundSnapshot(device)
                    }
                    assertTrue("Settings route remained visible",
                        device.wait(Until.gone(By.text("Swipe exclusions")), 10_000) == true)
                    awaitStableHomeControl(device, By.res("homeNewPair").enabled(true), "New pair").click()
                    if (device.wait(Until.gone(By.res("homeList")), 15_000) != true)
                        fail("New pair tap did not leave Home: " + foregroundSnapshot(device))
                    requireNotNull(device.wait(Until.findObject(By.res("pairEditorLeftName")), 15_000)) {
                        "Pair editor form did not open: " + foregroundSnapshot(device)
                    }
                    // Both folder buttons are visually present in #251, but
                    // the native cached selector missed the left trailing icon.
                    // Require each action's own accessible identity, label and
                    // stable full-size bounds; no guessed coordinates or retry.
                    fun pickerAction(side: String): Pair<Int, Int> =
                        awaitNativeAction(device, "pairEditor${side}Picker",
                            "Choose ${side.lowercase()} folder", enabled = true,
                            stableForMs = 300L, minTargetDp = 48)
                    val initialLeft = pickerAction("Left")
                    val initialRight = pickerAction("Right")
                    assertNotEquals("Separate folder picker targets", initialLeft, initialRight)
                    val (leftX, leftY) = pickerAction("Left")
                    assertTrue("Open exact new-pair left folder action", device.click(leftX, leftY))
                    requireNotNull(device.wait(Until.findObject(By.res("folderPickerSearch")), 12_000)) {
                        "Left folder dialog did not appear: " + foregroundSnapshot(device)
                    }
                    assertNotNull(device.wait(Until.findObject(By.text("Choose folder")), 8_000))
                    captureVisualEvidence("folder-picker-editor")
                    device.pressBack()
                    assertTrue("Left folder dialog did not dismiss",
                        device.wait(Until.gone(By.res("folderPickerSearch")), 12_000) == true)
                    assertTrue("Left folder sheet title did not disappear",
                        device.wait(Until.gone(By.text("Choose folder")), 12_000) == true)
                    device.waitForIdle()
                    val (rightX, rightY) = pickerAction("Right")
                    assertTrue("Open exact new-pair right folder action", device.click(rightX, rightY))
                    requireNotNull(device.wait(Until.findObject(By.res("folderPickerSearch")), 12_000)) {
                        "Right folder dialog did not appear: " + foregroundSnapshot(device)
                    }
                    assertNotNull(device.wait(Until.findObject(By.text("Choose folder")), 8_000))
                    device.pressBack()
                    assertTrue("Right folder dialog did not dismiss",
                        device.wait(Until.gone(By.res("folderPickerSearch")), 12_000) == true)
                    assertTrue("Right folder sheet title did not disappear",
                        device.wait(Until.gone(By.text("Choose folder")), 12_000) == true)
                    device.waitForIdle()
                    requireNotNull(device.wait(Until.findObject(By.res("pairEditorLeftName")), 12_000))
                    device.pressBack()
                    requireNotNull(device.wait(Until.findObject(By.res("homeList")), 15_000)) {
                        "Editor Back did not return to actual Home: " + foregroundSnapshot(device)
                    }
                    assertTrue("Editor form remained visible",
                        device.wait(Until.gone(By.res("pairEditorLeftName")), 10_000) == true)
                } catch (failure: Throwable) {
                    runCatching { captureVisualEvidence("pair-editor-navigation-diagnostic", awaitIdle = false) }
                    throw AssertionError("Pair editor navigation: ${failure.message}; " +
                        foregroundSnapshot(device) + "; " + nativeWindowEvidence("pairEditor"), failure)
                }

                awaitStableHomeControl(device, By.res("folderPreview:$rightPath"), "Synthetic destination").click()
                assertNotNull("Seven queued synthetic media missing in Review",
                    device.wait(Until.findObject(By.text("7 pending photos")), 12_000))
                awaitDecodedContrastTiles(device, expectedSolidTiles, patterned.toString())
                captureVisualEvidence("review-multi")
                awaitNativeAction(device, "reviewSelectionToggle", "Select", enabled = true, stableForMs = 300L).let {
                    assertTrue(device.click(it.first, it.second))
                }
                awaitReviewSelectionCount(device, 0)
                awaitReviewExecute(device, isTrash = false, count = 0)
                clickReviewSelectAll(device, false)
                awaitReviewSelectionCount(device, 7)
                // Independently verify all seven actual tiles before requiring
                // the native aggregate checked state and clicking deselect.
                awaitReviewCheckedTiles(device, photos.associate { it.toString() to true },
                    verifyPixels = true)
                awaitReviewExecute(device, isTrash = false, count = 7)
                clickReviewSelectAll(device, true)
                // Independently establish the actual rendered result before
                // the summary label, so absence of a virtual Text node
                // cannot obscure whether deselection really succeeded.
                try {
                    awaitReviewCheckedTiles(device, photos.associate { it.toString() to false },
                        verifyPixels = true)
                    awaitReviewSelectAllState(device, false)
                } catch (failure: AssertionError) {
                    val owner = reviewOwnerDiagnostic(scenario, emptySet())
                    Log.i("SPC_M07_GESTURE", "AUDIT_REVIEW_SELECT_FAILURE step=deselect-all $owner")
                    throw AssertionError(failure.message + "; " + owner, failure)
                }
                awaitReviewExecute(device, isTrash = false, count = 0)
                println("M07_REVIEW_DESELECT_RESULT all seven URI tiles unchecked, rendered badges absent, Move (0) disabled")
                awaitReviewSelectionCount(device, 0)
                requireNotNull(device.wait(
                    Until.findObject(By.res("reviewTile:${photos.first()}")), 8_000)).click()
                awaitReviewSelectionCount(device, 1)
                awaitReviewCheckedTiles(device,
                    photos.associate { it.toString() to (it == photos.first()) }, verifyPixels = true)
                awaitReviewExecute(device, isTrash = false, count = 1)
                clickReviewSelectAll(device, false, partial = true)
                awaitReviewSelectionCount(device, 7)
                // Verify the actual selected tiles first, then the freshly
                // queried aggregate accessibility node. Do not pass or publish
                // the required frame if either oracle disagrees.
                awaitReviewCheckedTiles(device, photos.associate { it.toString() to true },
                    verifyPixels = true)
                awaitReviewSelectAllState(device, true)
                awaitDecodedContrastTiles(device, expectedSolidTiles, patterned.toString())
                awaitReviewExecute(device, isTrash = false, count = 7)
                captureVisualEvidence("review-multi-selected")
                // A canceled search must retain the original seven selections.
                // Applying a changed filter clears selection and restricts Select
                // all and Execute to its exact visible URI set.
                fun editFilters() {
                    awaitNativeAction(device, "reviewFilters", "Filters", enabled = true, stableForMs = 300,
                        expectedState = "No filters applied", minTargetDp = 48).let {
                        assertTrue(device.click(it.first, it.second))
                    }
                    requireNotNull(device.wait(Until.findObject(By.res("reviewSearch")), 8_000)).text = "m07_checker_"
                }
                editFilters()
                requireNotNull(device.wait(Until.findObject(By.text("Cancel")), 8_000)).click()
                awaitReviewSelectionCount(device, 7)
                awaitReviewCheckedTiles(device, photos.associate { it.toString() to true }, verifyPixels = true)
                editFilters()
                captureVisualEvidence("review-filter-editor")
                val apply = awaitNativeAction(device, "reviewApplyFilters", "Apply", enabled = true)
                assertTrue(device.click(apply.first, apply.second))
                requireNotNull(device.wait(Until.findObject(By.res("reviewTotalCount").text("7 pending photos")), 8_000))
                requireNotNull(device.wait(Until.findObject(By.text("1 of 7 match filters")), 8_000))
                awaitReviewSelectionCount(device, 0)
                awaitReviewExecute(device, isTrash = false, count = 0)
                clickReviewSelectAll(device, false)
                awaitReviewSelectionCount(device, 1)
                awaitReviewCheckedTiles(device, mapOf(patterned.toString() to true), verifyPixels = true)
                assertEquals("Filtered grid must expose only the matching photo",
                    setOf(patterned.toString()), reviewTiles(device).keys)
                awaitReviewExecute(device, isTrash = false, count = 1)
                awaitNativeAction(device, "reviewFilters", "Filters", enabled = true, stableForMs = 300,
                    expectedState = "Filters on", minTargetDp = 48).let {
                    assertTrue(device.click(it.first, it.second))
                }
                requireNotNull(device.wait(Until.findObject(By.text("Reset filters")), 8_000)).click()
                val reset = awaitNativeAction(device, "reviewApplyFilters", "Apply", enabled = true)
                assertTrue(device.click(reset.first, reset.second))
                requireNotNull(device.wait(Until.findObject(By.text("7 pending photos")), 8_000))
                awaitReviewSelectionCount(device, 0)
                awaitNativeAction(device, "reviewFilters", "Filters", enabled = true,
                    expectedState = "No filters applied", minTargetDp = 48)
                awaitReviewCheckedTiles(device, photos.associate { it.toString() to false }, verifyPixels = true)
                awaitReviewExecute(device, isTrash = false, count = 0)

            }
            // Use the same disposable photos at a genuinely narrower logical
            // viewport. Restore the emulator's previous override even if a
            // visual assertion fails; never change a physical user's device.
            val oldSize = device.executeShellCommand("wm size")
            val oldOverride = Regex("Override size: (\\d+x\\d+)").find(oldSize)
                ?.groupValues?.get(1)
            val originalWidth = device.displayWidth
            val density = context.resources.displayMetrics.density
            val compactWidth = (320 * density).toInt()
            val compactHeight = (600 * density).toInt()
            try {
                device.executeShellCommand("wm size ${compactWidth}x${compactHeight}")
                val resizeDeadline = SystemClock.uptimeMillis() + 15_000
                while (device.displayWidth != compactWidth &&
                    SystemClock.uptimeMillis() < resizeDeadline) SystemClock.sleep(250)
                assertEquals("Compact emulator width was not applied", compactWidth, device.displayWidth)
                assertTrue("Compact viewport must be narrower", compactWidth < originalWidth)
                ActivityScenario.launch(MainActivity::class.java).use {
                    awaitStableHomeControl(device, By.res("folderPreview:$rightPath"), "Synthetic destination").click()
                    assertNotNull(device.wait(Until.findObject(By.text("7 pending photos")), 12_000))
                    awaitNativeAction(device, "reviewSelectionToggle", "Select", enabled = true, stableForMs = 300L).let {
                        assertTrue(device.click(it.first, it.second))
                    }
                    awaitReviewSelectionCount(device, 0)
                    awaitReviewExecute(device, isTrash = false, count = 0)
                    clickReviewSelectAll(device, false)
                    awaitReviewSelectionCount(device, 7)
                    awaitReviewCheckedTiles(device, photos.associate { it.toString() to true }, verifyPixels = true)
                    awaitReviewSelectAllState(device, true)
                    awaitDecodedContrastTiles(device, expectedSolidTiles, patterned.toString())
                    awaitReviewExecute(device, isTrash = false, count = 7)
                    captureVisualEvidence("review-compact-selected")
                    try {
                        // Screenshot capture waits for idle and sleeps; do not
                        // inject at coordinates selected before that wait.
                        val (moveX, moveY) = awaitNativeAction(device, "reviewExecute:move", "Move (7)",
                            enabled = true, stableForMs = 300)
                        println("M07_COMPACT_MOVE_INPUT x=$moveX y=$moveY display=${device.displayWidth}x${device.displayHeight}")
                        assertTrue("Compact Move button did not receive physical input", device.click(moveX, moveY))
                        assertNotNull("Compact Move tap did not open its app confirmation",
                            device.wait(Until.findObject(By.text("Move photos?")), 8_000))
                        awaitNativeAction(device, "reviewConfirmContinue", "Continue", enabled = true)
                        assertNotNull("Compact confirmation did not name the seven photos and actual destination",
                            device.wait(Until.findObject(By.textContains("7 selected photos. Move to: $rightPath.")), 8_000))
                        captureVisualEvidence("review-compact-confirmation")
                        val cancel = awaitNativeAction(device, "reviewConfirmCancel", "Cancel", enabled = true, stableForMs = 300)
                        assertTrue("Compact Cancel must receive real touch", device.click(cancel.first, cancel.second))
                        awaitReviewSelectionCount(device, 7)
                        awaitReviewExecute(device, isTrash = false, count = 7)
                    } catch (failure: AssertionError) {
                        runCatching { captureVisualEvidence("review-compact-confirmation-diagnostic", awaitIdle = false) }
                        throw AssertionError(failure.message + "; " + foregroundSnapshot(device), failure)
                    }
                }

                // Expanded window: retain selection affordances and use four
                // columns rather than stretching phone thumbnails. Capture
                // actual pixels for the Android 17 visual acceptance gate.
                val expandedWidth = (650 * density).toInt()
                val expandedHeight = (580 * density).toInt()
                device.executeShellCommand("wm size ${expandedWidth}x${expandedHeight}")
                val expandedDeadline = SystemClock.uptimeMillis() + 15_000
                while (device.displayWidth != expandedWidth &&
                    SystemClock.uptimeMillis() < expandedDeadline) SystemClock.sleep(250)
                assertEquals("Expanded viewport was not applied", expandedWidth, device.displayWidth)
                ActivityScenario.launch(MainActivity::class.java).use {
                    awaitStableHomeControl(device, By.res("folderPreview:$rightPath"), "Synthetic destination").click()
                    assertNotNull(device.wait(Until.findObject(By.text("7 pending photos")), 12_000))
                    awaitNativeAction(device, "reviewSelectionToggle", "Select", enabled = true, stableForMs = 300L).let {
                        assertTrue(device.click(it.first, it.second))
                    }
                    awaitReviewSelectionCount(device, 0)
                    awaitReviewExecute(device, isTrash = false, count = 0)
                    clickReviewSelectAll(device, false)
                    awaitReviewSelectionCount(device, 7)
                    awaitExpandedSelectedUris(device, photos.map { it.toString() }.toSet())
                    awaitReviewSelectAllState(device, true)
                    awaitReviewExecute(device, isTrash = false, count = 7)
                    try {
                        // Also requires exactly four fully measured first-row
                        // squares before validating all seven cells and badges.
                        awaitExpandedContrastGrid(device, shades)
                        captureVisualEvidence("review-expanded-selected")
                    } catch (failure: AssertionError) {
                        runCatching { captureVisualEvidence("review-expanded-selected-diagnostic", awaitIdle = false) }
                        throw failure
                    }
                }
            } finally {
                device.executeShellCommand(
                    if (oldOverride == null) "wm size reset" else "wm size $oldOverride"
                )
                val restoreDeadline = SystemClock.uptimeMillis() + 15_000
                while (device.displayWidth != originalWidth &&
                    SystemClock.uptimeMillis() < restoreDeadline) SystemClock.sleep(250)
                assertEquals("Failed to restore original emulator width", originalWidth, device.displayWidth)
            }
            assertEquals(7, dao.allPending().count { it.photoUri in ids })
            photos.forEach { uri ->
                assertEquals("Phase 2 screenshots must never modify source metadata",
                    originalMeta.getValue(uri), metadata(uri))
                assertEquals("Phase 2 screenshot must not touch original JPEG bytes",
                    fingerprints.getValue(uri), hash(uri))
            }
            println("M07_MULTI_CONTRAST_PICKER_EXCLUSIONS_VERIFIED seven disposable photos")
        } finally {
            dao.removePending(ids)
            dao.removeExclusion(exclusion)
            dao.deletePair(pair.copy(id = pairId))
        }
    }

    @Test fun phaseTwoReviewMenuAndAspectRatioPreviewsPreserveOriginals() = runBlocking {
        val token = System.nanoTime()
        val portrait = create("m07_portrait_${token}.jpg", width = 120, height = 360)
        val panorama = create("m07_panorama_${token}.jpg", width = 360, height = 90)
        val photos = listOf(portrait, panorama)
        val ids = photos.map { it.toString() }
        val original = photos.associateWith(::metadata)
        val fingerprints = photos.associateWith(::hash)
        val pair = FolderPair(
            leftPath = "Pictures/M07MenuLeft$token/",
            rightPath = "Pictures/M07MenuRight$token/"
        )
        val dao = AppDatabase.get(context).dao()
        val pairId = dao.savePair(pair)
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        try {
            dao.savePending(decision(portrait, pair.leftPath))
            dao.savePending(decision(panorama, pair.rightPath))
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_IMAGES)
            ActivityScenario.launch(MainActivity::class.java).use {
                fun click(text: String) {
                    requireNotNull(device.wait(Until.findObject(By.text(text)), 12_000)) {
                        "Missing action: $text"
                    }.click()
                }
                fun expect(text: String) {
                    assertNotNull("Missing state: $text",
                        device.wait(Until.findObject(By.text(text)), 12_000))
                }
                fun preview(uri: Uri, label: String, portraitAspect: Boolean) {
                    val target = awaitBlueReviewTile(device, uri, label)
                    assertTrue("Exact Review tile did not receive physical input", device.click(target.centerX(), target.centerY()))
                    assertNotNull(device.wait(Until.findObject(By.res("albumPreview")), 12_000))
                    expect("1/1")
                    val file = File(context.cacheDir, "$label.png")
                    val deadline = SystemClock.uptimeMillis() + 12_000
                    var aspect = 0.0
                    try {
                        do {
                            assertTrue(device.takeScreenshot(file))
                            val bitmap = requireNotNull(BitmapFactory.decodeFile(file.absolutePath))
                            try {
                                var minX = bitmap.width
                                var maxX = -1
                                var minY = bitmap.height
                                var maxY = -1
                                for (y in 0 until bitmap.height step 4) {
                                    for (x in 0 until bitmap.width step 4) {
                                        val pixel = bitmap.getPixel(x, y)
                                        if (Color.blue(pixel) > 180 && Color.red(pixel) < 60 &&
                                            Color.green(pixel) < 60) {
                                            minX = minOf(minX, x); maxX = maxOf(maxX, x)
                                            minY = minOf(minY, y); maxY = maxOf(maxY, y)
                                        }
                                    }
                                }
                                aspect = if (maxY > minY) (maxX - minX).toDouble() / (maxY - minY) else 0.0
                            } finally { bitmap.recycle() }
                            if (if (portraitAspect) aspect in 0.28..0.40 else aspect in 3.5..4.5) break
                            SystemClock.sleep(200)
                        } while (SystemClock.uptimeMillis() < deadline)
                        assertTrue("Decoded image must retain its aspect ratio: $label ratio=$aspect",
                            if (portraitAspect) aspect in 0.28..0.40 else aspect in 3.5..4.5)
                    } finally { file.delete() }
                    captureVisualEvidence(label)
                    clickNavigateBack(device)
                    expect("1 pending photo")
                }

                awaitStableHomeControl(device, By.res("folderPreview:${pair.leftPath}"), "Left Review destination").click()
                expect("1 pending photo")
                preview(portrait, "preview-portrait", true)
                clickNavigateBack(device)
                expect("SwipePhotoCleaner")
                awaitStableHomeControl(device, By.res("folderPreview:${pair.rightPath}"), "Right Review destination").click()
                expect("1 pending photo")
                preview(panorama, "preview-panorama", false)
                awaitNativeAction(device, "reviewSelectionToggle", "Select", enabled = true, stableForMs = 300L).let {
                    assertTrue(device.click(it.first, it.second))
                }
                clickReviewSelectAll(device, false)
                awaitReviewSelectionCount(device, 1)
                awaitReviewCheckedTiles(device, mapOf(panorama.toString() to true))
                awaitNativeAction(device, "reviewMoreActions", "More selection actions", enabled = true, stableForMs = 300L).let {
                    assertTrue(device.click(it.first, it.second))
                }
                expect("Change destination")
                expect("Undo decision")
                expect("Keep selected")
                captureVisualEvidence("review-overflow")
                click("Change destination")
                expect("New folder path")
                captureVisualEvidence("review-change-destination")
                click("Cancel")
                awaitReviewSelectionCount(device, 1)
                assertEquals(pair.rightPath, dao.pendingFor(panorama.toString())?.destinationPath)
                awaitNativeAction(device, "reviewMoreActions", "More selection actions", enabled = true, stableForMs = 300L).let {
                    assertTrue(device.click(it.first, it.second))
                }
                click("Change destination")
                requireNotNull(device.wait(Until.findObject(By.clazz("android.widget.EditText")), 10_000))
                    .text = pair.leftPath
                click("Change")
                expect("No pending photos")
                assertEquals(pair.leftPath, dao.pendingFor(panorama.toString())?.destinationPath)
                assertEquals(pair.leftPath, dao.pendingFor(portrait.toString())?.destinationPath)
                captureVisualEvidence("review-reassigned-empty")
                clickNavigateBack(device)
                expect("SwipePhotoCleaner")
                awaitStableHomeControl(device, By.res("folderPreview:${pair.leftPath}"), "Left Review destination").click()
                expect("2 pending photos")
                awaitNativeAction(device, "reviewSelectionToggle", "Select", enabled = true, stableForMs = 300L).let {
                    assertTrue(device.click(it.first, it.second))
                }
                clickReviewSelectAll(device, false)
                awaitReviewSelectionCount(device, 2)
                awaitReviewCheckedTiles(device, photos.associate { it.toString() to true })
                awaitNativeAction(device, "reviewMoreActions", "More selection actions", enabled = true, stableForMs = 300L).let {
                    assertTrue(device.click(it.first, it.second))
                }
                awaitNativeAction(device, "reviewUndoDecision", "Undo decision", enabled = true, minTargetDp = 48).let {
                    assertTrue(device.click(it.first, it.second))
                }
                expect("Undo 2 decisions?")
                // Bulk removal must be cancellable without losing reviewed work.
                click("Cancel")
                expect("2 pending photos")
                awaitReviewSelectionCount(device, 2)
                assertEquals(pair.leftPath, dao.pendingFor(portrait.toString())?.destinationPath)
                assertEquals(pair.leftPath, dao.pendingFor(panorama.toString())?.destinationPath)
                awaitNativeAction(device, "reviewMoreActions", "More selection actions", enabled = true, stableForMs = 300L).let {
                    assertTrue(device.click(it.first, it.second))
                }
                awaitNativeAction(device, "reviewUndoDecision", "Undo decision", enabled = true, minTargetDp = 48).let {
                    assertTrue(device.click(it.first, it.second))
                }
                expect("Undo 2 decisions?")
                awaitNativeAction(device, "reviewUndoConfirm", "Undo decisions", enabled = true, minTargetDp = 48).let {
                    assertTrue(device.click(it.first, it.second))
                }
                expect("No pending photos")
                // Assert enabled state on the tagged button, not its child text.
                // Preserve the exact screenshot even when the assertion fails.
                val disabledToggle = device.wait(Until.hasObject(
                    By.res("reviewSelectionToggle").enabled(false)), 8_000) == true
                captureVisualEvidence("review-removed-empty")
                assertTrue("Empty Review Select button must be disabled", disabledToggle)
                assertFalse("Empty Review must not display Done", device.hasObject(By.text("Done")))
                assertFalse("Empty Review must not offer Select all", device.hasObject(By.desc("Select all")))
                assertFalse("Empty Review must not offer batch actions", device.hasObject(By.desc("More selection actions")))
                photos.forEach { uri ->
                    assertNull("Undone decision must not remain pending", dao.pendingFor(uri.toString()))
                    assertNull("Undo without prior Keep must not classify media as kept", dao.keptFor(uri.toString()))
                    assertEquals(original[uri], metadata(uri))
                    assertEquals(fingerprints[uri], hash(uri))
                }
            }
        } finally {
            dao.removePending(ids)
            dao.deletePair(pair.copy(id = pairId))
        }
    }

    @Test fun unifiedPreviewCorrectionRetainsNeighborAndExactDecision() = runBlocking {
        val token = System.nanoTime()
        val first = create("preview_flow_${token}_a.jpg", shade = Color.BLUE)
        val middle = create("preview_flow_${token}_b.jpg", shade = Color.GREEN)
        val last = create("preview_flow_${token}_c.jpg", shade = Color.RED)
        val photos = listOf(first, middle, last)
        val before = photos.associateWith(::metadata)
        val hashes = photos.associateWith(::hash)
        val dao = AppDatabase.get(context).dao()
        val left = decision(first, "Pictures/FlowA$token/")
        val right = decision(middle, "Pictures/FlowB$token/")
        val trash = decision(last).copy(target = "trash", destinationPath = null)
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        try {
            val baseline = dao.allPending()
            assertTrue("Aggregate preview fixture requires an isolated pending queue; " +
                "unexpected_rows=${baseline.size} videos=${baseline.count { mediaKindForUri(Uri.parse(it.photoUri)) == MediaKind.VIDEO }} " +
                "states=${baseline.groupingBy { it.operationState }.eachCount()}", baseline.isEmpty())
            listOf(left, right, trash).forEach { dao.savePending(it) }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                fun node(selector: BySelector): UiObject2 = requireNotNull(device.wait(Until.findObject(selector), 12_000)) {
                    "Missing $selector: " + foregroundSnapshot(device)
                }
                fun text(label: String) = node(By.text(label))
                fun awaitPhotoColor(expected: Int) {
                    val deadline = SystemClock.uptimeMillis() + 12_000
                    var actual = Color.BLACK
                    do {
                        val raw = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
                        try {
                            val bitmap = if (raw.config == Bitmap.Config.HARDWARE)
                                requireNotNull(raw.copy(Bitmap.Config.ARGB_8888, false)) else raw
                            try { actual = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2) }
                            finally { if (bitmap !== raw) bitmap.recycle() }
                        } finally { raw.recycle() }
                        if (kotlin.math.abs(Color.red(actual) - Color.red(expected)) < 65 &&
                            kotlin.math.abs(Color.green(actual) - Color.green(expected)) < 65 &&
                            kotlin.math.abs(Color.blue(actual) - Color.blue(expected)) < 65) return
                        SystemClock.sleep(150)
                    } while (SystemClock.uptimeMillis() < deadline)
                    fail("Wrong decoded preview photo: expected $expected, saw $actual")
                }
                assertFalse("Home must not repeat all destination counts in an aggregate Pending card",
                    device.hasObject(By.text(Pattern.compile("^[0-9]+ pending items$"))))
                findHomeNode(device, By.res("homePendingMoves"), "Pending moves").click()
                text("Pending moves")
                node(By.res("reviewTile:$first"))
                node(By.res("reviewTile:$middle"))
                assertFalse("Move shortcut must not include trash", device.hasObject(By.res("reviewTile:$last")))
                device.pressBack()
                // The aggregate route is now a count-free app-bar action, not a repeat
                // of every destination's Pending count inside the scrolling list.
                val (reviewX, reviewY) = awaitNativeAction(device, "homeAllPending", "Review all pending",
                    enabled = true, minTargetDp = 48)
                assertTrue(device.click(reviewX, reviewY))
                text("All pending")
                node(By.res("reviewFilters").enabled(true)).click()
                node(By.res("reviewSearch")).text = "preview_flow_$token"
                text("Apply").click()
                text("3 pending photos")
                node(By.res("reviewTile:$middle")).click()
                text("2/3")
                val current = "Pending folder: FlowB$token · ${right.destinationPath}"
                text(current)
                awaitPhotoColor(Color.GREEN)
                scenario.recreate()
                text("2/3")
                text(current)
                awaitNativeAction(device, "previewEdit", "Edit pending decision", enabled = true, minTargetDp = 48).let {
                    assertTrue(device.click(it.first, it.second))
                }
                awaitNativeAction(device, "previewDecision:remove", "Undo decision", enabled = true, minTargetDp = 48).let {
                    assertTrue(device.click(it.first, it.second))
                }
                text("Current: $current")
                text("Undo decision?")
                text("New: Undo decision (restore any previous Keep)")
                captureVisualEvidence("preview-correction-context")
                text("Cancel").click()
                text("2/3")
                assertEquals(right, dao.pendingFor(middle.toString()))
                awaitNativeAction(device, "previewEdit", "Edit pending decision", enabled = true, minTargetDp = 48).let {
                    assertTrue(device.click(it.first, it.second))
                }
                awaitNativeAction(device, "previewDecision:remove", "Undo decision", enabled = true, minTargetDp = 48).let {
                    assertTrue(device.click(it.first, it.second))
                }
                val confirm = node(By.res("previewCorrectionConfirm").enabled(true))
                assertTrue(confirm.visibleBounds.width() > 0 && confirm.visibleBounds.height() > 0)
                confirm.click()
                text("2/2")
                text("Pending trash")
                awaitPhotoColor(Color.RED)
                assertNull(dao.pendingFor(middle.toString()))
                assertNull(dao.keptFor(middle.toString()))
                assertEquals("remove", dao.activeEventFor(middle.toString())?.action)
                assertEquals(left, dao.pendingFor(first.toString()))
                assertEquals(trash, dao.pendingFor(last.toString()))
                captureVisualEvidence("preview-correction-neighbor")
                scenario.recreate()
                text("2/2")
                text("Pending trash")
                awaitNativeAction(device, "previewEdit", "Edit pending decision", enabled = true, minTargetDp = 48).let {
                    assertTrue(device.click(it.first, it.second))
                }
                text("Undo decision")
                assertFalse("Already-trash photo must not offer Queue trash", device.hasObject(By.text("Queue trash")))
                awaitNativeAction(device, "previewDecision:remove", "Undo decision", enabled = true, minTargetDp = 48).let {
                    assertTrue(device.click(it.first, it.second))
                }
                text("Current: Pending trash")
                node(By.res("previewCorrectionConfirm").enabled(true)).click()
                text("1/1")
                text("Pending folder: FlowA$token · ${left.destinationPath}")
                awaitPhotoColor(Color.BLUE)
                assertNull(dao.pendingFor(last.toString()))
                assertNull(dao.keptFor(last.toString()))
                assertEquals("remove", dao.activeEventFor(last.toString())?.action)
                // A journal update while a local correction is confirmed must
                // invalidate that exact snapshot, never retarget the new row.
                awaitNativeAction(device, "previewEdit", "Edit pending decision", enabled = true, minTargetDp = 48).let {
                    assertTrue(device.click(it.first, it.second))
                }
                text("Queue trash").click()
                text("New: Queue for trash")
                val locked = left.copy(operationState = "in_flight")
                dao.savePending(locked)
                text("Pending folder: FlowA$token · ${left.destinationPath} · Verification required")
                assertTrue(device.wait(Until.gone(By.res("previewCorrectionConfirm")), 12_000))
                assertTrue(device.wait(Until.gone(By.res("previewEdit").enabled(true)), 12_000))
                assertEquals(locked, dao.pendingFor(first.toString()))
                clickNavigateBack(device)
                text("1 pending photo")
                node(By.res("reviewTile:$first"))
                // Exercise both real queue types with the distinct Keep action.
                // Restore only the test-owned row; stale confirmation above never applied.
                dao.savePending(left)
                dao.savePending(trash)
                text("2 pending photos")
                node(By.res("reviewTile:$first"))
                node(By.res("reviewTile:$last"))
                text("Select").click()
                node(By.desc("Select all")).click()
                text("2 selected")
                node(By.desc("More selection actions")).click()
                text("Undo decision")
                awaitNativeAction(device, "reviewKeepDecision", "Keep selected", enabled = true, minTargetDp = 48).let {
                    assertTrue(device.click(it.first, it.second))
                }
                text("Keep selected media?")
                text("Cancel").click()
                text("2 selected")
                assertEquals(left, dao.pendingFor(first.toString()))
                assertEquals(trash, dao.pendingFor(last.toString()))
                node(By.desc("More selection actions")).click()
                awaitNativeAction(device, "reviewKeepDecision", "Keep selected", enabled = true, minTargetDp = 48).let {
                    assertTrue(device.click(it.first, it.second))
                }
                text("Keep selected media?")
                awaitNativeAction(device, "reviewKeepConfirm", "Keep", enabled = true, minTargetDp = 48).let {
                    assertTrue(device.click(it.first, it.second))
                }
                text("No pending photos")
                listOf(first, last).forEach { uri ->
                    assertNull(dao.pendingFor(uri.toString()))
                    assertNotNull(dao.keptFor(uri.toString()))
                    assertEquals("keep", dao.activeEventFor(uri.toString())?.action)
                }
                // A later pair decision may supersede a verified Keep. Undo
                // through the single-item Review menu must restore Keep.
                val previous = requireNotNull(dao.activeEventFor(first.toString()))
                assertTrue(dao.recordDecision(previous.copy(id = 0, action = "folder",
                    expectedQueue = left.decisionFingerprint(), modeKey = "pair:$token",
                    createdAt = previous.createdAt + 1), left))
                assertEquals(previous.id, dao.priorKeepForPending(first.toString())?.id)
                assertNull(dao.keptFor(first.toString()))
                text("1 pending photo")
                text("Select").click()
                node(By.res("reviewTile:$first")).click()
                text("1 selected")
                node(By.desc("More selection actions")).click()
                awaitNativeAction(device, "reviewUndoDecision", "Undo decision", enabled = true, minTargetDp = 48).let {
                    assertTrue(device.click(it.first, it.second))
                }
                text("No pending photos")
                assertNull(dao.pendingFor(first.toString()))
                assertNotNull(dao.keptFor(first.toString()))
                assertEquals("keep", dao.activeEventFor(first.toString())?.action)
                photos.forEach {
                    assertEquals(before[it], metadata(it))
                    assertEquals(hashes[it], hash(it))
                }
            }
        } finally {
            dao.removePending(photos.map { it.toString() })
            photos.forEach { dao.removeKept(it.toString()) }
        }
    }

    @Test fun phaseTwoRealPartialMoveResultRetainsFailedSelection() = runBlocking {
        val token = System.nanoTime()
        val authority = "com.marios.swipephotocleaner.m06fixture"
        val fixture = Uri.parse("content://$authority")
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_IMAGES)
        // A separately owned member guarantees a genuine system write dialog;
        // the owned member can be changed by its owner while that dialog is open.
        val valid = Uri.parse(requireNotNull(requireNotNull(
            resolver.call(fixture, "create", null, null)).getString("uri")))
        val stale = create("m07_result_stale_$token.jpg", shade = Color.YELLOW)
        val deleted = create("m07_result_deleted_$token.jpg", shade = Color.GREEN)
        val right = "Pictures/M07Results$token/"
        val pair = FolderPair(leftPath = "Pictures/M07Other$token/", rightPath = right)
        val dao = AppDatabase.get(context).dao()
        val pairId = dao.savePair(pair)
        val ids = listOf(valid.toString(), stale.toString(), deleted.toString())
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        try {
            val owner = requireNotNull(resolver.query(valid,
                arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME), null, null, null)).use {
                    check(it.moveToFirst())
                    it.getString(0)
                }
            assertEquals("Real separate media owner required", authority, owner)
            val validBefore = metadata(valid)
            val validHash = hash(valid)
            val staleHash = hash(stale)
            val firstValid = decision(valid, right)
            val firstStale = decision(stale, right)
            dao.savePending(firstValid)
            dao.savePending(firstStale)
            val firstDeleted = decision(deleted, right)
            dao.savePending(firstDeleted)
            assertEquals(1, resolver.delete(deleted, null, null))
            fixtures.remove(deleted)
            fun renameOwned(name: String) {
                assertEquals(1, resolver.update(stale, ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                }, null, null))
                assertEquals(name, metadata(stale).name)
                assertEquals(staleHash, hash(stale))
            }
            fun selectBoth() {
                awaitStableHomeControl(device, By.res("folderPreview:$right"), "Exact result fixture destination").click()
                assertNotNull(device.wait(Until.findObject(By.text("2 pending photos")), 12_000))
                requireNotNull(device.wait(Until.findObject(By.text("Select")), 8_000)).click()
                requireNotNull(device.wait(Until.findObject(By.desc("Select all")), 8_000)).click()
                assertNotNull(device.wait(Until.findObject(By.text("2 selected")), 8_000))
            }

            // External rename and deletion must not block a verified subset;
            // bulk cleanup removes only the two unavailable local decisions.
            renameOwned("m07_result_preflight_$token.jpg")
            ActivityScenario.launch(MainActivity::class.java).use {
                awaitStableHomeControl(device, By.res("folderPreview:$right"), "Exact result fixture destination").click()
                assertNotNull(device.wait(Until.findObject(By.text("2 unavailable entries")), 12_000))
                assertNotNull(device.wait(Until.findObject(By.res("reviewTotalCount").text("3 pending photos")), 12_000))
                assertNotNull(device.wait(Until.findObject(By.res("reviewReadyCount").text("1 ready · 1 shown")), 8_000))
                assertFalse(device.hasObject(By.text("Unavailable")))
                requireNotNull(device.wait(Until.findObject(By.text("Select")), 8_000)).click()
                requireNotNull(device.wait(Until.findObject(By.desc("Select all")), 8_000)).click()
                assertNotNull(device.wait(Until.findObject(By.text("1 selected")), 8_000))
                awaitReviewExecute(device, isTrash = false, count = 1, enabled = true)
                // Showing unavailable rows must not implicitly include them.
                requireNotNull(device.wait(Until.findObject(By.res("reviewToggleUnavailable")), 8_000)).click()
                assertNotNull(device.wait(Until.findObject(By.text("Unavailable")), 8_000))
                assertNotNull(device.wait(Until.findObject(By.res("reviewTotalCount").text("3 pending photos")), 8_000))
                assertNotNull(device.wait(Until.findObject(By.res("reviewReadyCount").text("1 ready · 3 shown")), 8_000))
                assertNotNull(device.wait(Until.findObject(By.text("1 selected")), 8_000))
                awaitReviewExecute(device, isTrash = false, count = 1, enabled = true)
                assertTrue("A direct stale request still fails closed",
                    runCatching {
                        MediaOperations(context, dao).prepareConsentRequest(listOf(firstValid, firstStale), false, right)
                    }.isFailure)
                assertEquals(firstValid, dao.pendingFor(valid.toString()))
                assertEquals(firstStale, dao.pendingFor(stale.toString()))
                assertEquals(firstDeleted, dao.pendingFor(deleted.toString()))
                requireNotNull(device.wait(Until.findObject(By.res("reviewRemoveUnavailable")), 8_000)).click()
                assertNotNull(device.wait(Until.findObject(By.text("Remove 2 unavailable entries?")), 8_000))
                requireNotNull(device.wait(Until.findObject(By.text("Cancel")), 8_000)).click()
                assertEquals(firstDeleted, dao.pendingFor(deleted.toString()))
                requireNotNull(device.wait(Until.findObject(By.res("reviewRemoveUnavailable")), 8_000)).click()
                requireNotNull(device.wait(Until.findObject(By.res("reviewRemoveUnavailableConfirm")), 8_000)).click()
                kotlinx.coroutines.withTimeout(10_000L) {
                    dao.observePending().first { rows ->
                        rows.none { it.photoUri == stale.toString() || it.photoUri == deleted.toString() }
                    }
                }
                assertEquals(firstValid, dao.pendingFor(valid.toString()))
                assertEquals(validBefore, metadata(valid))
                assertEquals(origin, metadata(stale).path)
                assertEquals(staleHash, hash(stale))
                assertNotNull(device.wait(Until.findObject(By.text("1 selected")), 8_000))
                awaitReviewExecute(device, isTrash = false, count = 1, enabled = true)
            }

            // Recreate the test fixture with an explicitly newly inspected
            // immutable decision. No previous Android consent was requested.
            val inspected = decision(stale, right)
            dao.savePending(inspected)
            val renamed = "m07_result_after_consent_$token.jpg"
            ActivityScenario.launch(MainActivity::class.java).use {
                selectBoth()
                clickReviewExecute(device, isTrash = false, count = 2)
                requireNotNull(device.wait(Until.findObject(By.text("Continue")), 8_000)).click()
                fun systemApproval() = device.wait(Until.findObject(By.res("android", "button1")), 12_000)
                    ?: requireNotNull(device.wait(Until.findObject(By.text("Allow")), 8_000)) {
                        "Genuine foreign-owner consent missing; " + foregroundSnapshot(device)
                    }
                assertTrue("Expected genuine enabled write approval", systemApproval().isEnabled)
                assertEquals("No physical operation before consent", validBefore, metadata(valid))
                assertEquals(inspected, dao.pendingFor(stale.toString()))
                assertEquals(origin, metadata(stale).path)
                // Now the exact request already exists; mutate the owned item
                // before approving. The service must revalidate each original
                // snapshot and keep the changed row rather than blindly move it.
                renameOwned(renamed)
                val approve = systemApproval()
                assertTrue("System write approval must still be present", approve.isEnabled)
                val previousBatch = dao.lastBatchReceipt()?.batchId
                approve.click()
                val result = By.textStartsWith("Completed 1 of 2 selected. 1 of this batch remain pending.")
                // Collect diagnostics only if the actual wait fails. Eager
                // accessibility snapshots during the dialog-to-review transition
                // can throw before the wait is ever executed.
                if (device.wait(Until.findObject(result), 30_000) == null) {
                    throw AssertionError("Actual partial batch result missing; " + foregroundSnapshot(device))
                }
                val receipt = kotlinx.coroutines.withTimeout(10_000L) {
                    dao.observeBatchReceipt().first { receipts ->
                        receipts.any { it.batchId != previousBatch && it.status == "completed" }
                    }
                }.single()
                assertNotEquals("Must record a new physical batch", previousBatch, receipt.batchId)
                assertEquals(2, receipt.total)
                assertEquals(2, receipt.processed)
                assertEquals(1, receipt.verified)
                assertFalse(receipt.isTrash)
                assertEquals(right, dao.operationFor(receipt.batchId)?.destinationPath)
                assertNull("Verified move must remove its pending decision", dao.pendingFor(valid.toString()))
                assertEquals("failed", dao.pendingFor(stale.toString())?.operationState)
                assertEquals(inspected.selectionFingerprint(), dao.pendingFor(stale.toString())?.selectionFingerprint())
                // Observe a coherent terminal Review from one refreshed native tree.
                // A receipt and one visible warning alone do not prove the empty
                // state, nor distinguish an expanded or still-verifying queue.
                val tags = setOf("reviewUnavailableCount", "reviewToggleUnavailable",
                    "reviewEmptyState", "reviewAvailabilityStatus", "reviewGrid",
                    "reviewSelectionCount", "reviewSelectionToggle", "reviewTotalCount", "reviewReadyCount")
                val deadline = SystemClock.uptimeMillis() + 15_000L
                var previous = emptyMap<String, NativeNodeSnapshot>()
                var observed = emptyMap<String, NativeNodeSnapshot>()
                var stable = false
                do {
                    observed = freshNativeNodes(tags)
                    val coherent = observed["reviewUnavailableCount"] != null &&
                        observed["reviewToggleUnavailable"]?.enabled == true &&
                        observed["reviewAvailabilityStatus"] == null &&
                        (observed["reviewEmptyState"] != null || observed["reviewGrid"] != null)
                    if (coherent && observed == previous) {
                        stable = true
                        break
                    }
                    previous = if (coherent) observed else emptyMap()
                    SystemClock.sleep(300)
                } while (SystemClock.uptimeMillis() < deadline)
                if (!stable || observed["reviewUnavailableCount"]?.text != "1 unavailable entry" ||
                    observed["reviewToggleUnavailable"]?.stateDescription != "Collapsed" ||
                    observed["reviewEmptyState"]?.text != "No available pending media" ||
                    observed["reviewGrid"] != null || observed["reviewSelectionCount"] != null ||
                    observed["reviewSelectionToggle"]?.enabled != false ||
                    observed["reviewTotalCount"]?.text != "1 pending photo" ||
                    observed["reviewReadyCount"]?.text != "0 ready · 0 shown") {
                    throw AssertionError("Terminal partial Review not coherent: $observed; " +
                        foregroundSnapshot(device) + "; " + nativeWindowEvidence("review"))
                }
                assertFalse("Stale row must not remain selected", device.hasObject(By.text("1 selected")))
                captureVisualEvidence("review-partial-result")
                requireNotNull(device.wait(Until.findObject(By.text("Dismiss")), 8_000)).click()
                // Explicit inspection exposes the failed record and details,
                // but cannot re-authorize the changed source or block another row.
                val (showX, showY) = awaitNativeAction(device, "reviewToggleUnavailable",
                    "Show unavailable", enabled = true, expectedState = "Collapsed", stableForMs = 300L)
                assertTrue("Open the exact unavailable-entry action", device.click(showX, showY))
                assertNotNull(device.wait(Until.findObject(By.text("1 needs attention")), 8_000))
                assertNotNull(device.wait(Until.findObject(By.text("Unavailable")), 8_000))
                assertNotNull(device.wait(Until.findObject(By.res("reviewTotalCount").text("1 pending photo")), 8_000))
                assertNotNull(device.wait(Until.findObject(By.res("reviewReadyCount").text("0 ready · 1 shown")), 8_000))
                val execute = device.findObject(By.res("reviewExecute:move"))
                assertTrue("Unavailable source cannot be executed", execute == null || !execute.isEnabled)
                captureVisualEvidence("review-partial-retry")
                assertNull(dao.pendingFor(valid.toString()))
                assertEquals("failed", dao.pendingFor(stale.toString())?.operationState)
                assertEquals(inspected.selectionFingerprint(), dao.pendingFor(stale.toString())?.selectionFingerprint())
                assertEquals(right, metadata(valid).path)
                assertEquals(validBefore.name, metadata(valid).name)
                assertEquals(origin, metadata(stale).path)
                assertEquals(renamed, metadata(stale).name)
                assertEquals(validHash, hash(valid))
                assertEquals(staleHash, hash(stale))
            }
        } finally {
            // Clear only this test's terminal current receipt. The operation
            // history stays recorded; a failed fixture must not bleed a result
            // banner into the subsequent unrelated Home screenshot.
            dao.lastBatchReceipt()?.let { receipt ->
                if (receipt.status != "running" &&
                    dao.operationFor(receipt.batchId)?.destinationPath == right) {
                    dao.clearBatchReceipt(receipt.batchId)
                }
            }
            dao.removePending(ids)
            dao.deletePair(pair.copy(id = pairId))
            assertEquals("Separate owner must clean the synthetic foreign photo", 1,
                requireNotNull(resolver.call(fixture, "cleanup", valid.toString(), null)).getInt("deleted"))
        }
    }

    @Test fun editedPairKeepsOldPendingDestinationAfterActivityRelaunch() = runBlocking {
        // A real app-owned MediaStore JPEG is queued for the old pair's right
        // destination. Editing the pair must not silently retarget or hide it.
        val photo = create("m06_pair_edit_${System.nanoTime()}.jpg")
        val expectedHash = hash(photo)
        val original = metadata(photo)
        val suffix = System.nanoTime()
        val oldRight = "Pictures/M06OldRight$suffix/"
        val newRight = "Pictures/M06NewRight$suffix/"
        val pair = FolderPair(
            leftPath = "Pictures/M06Left$suffix/",
            rightPath = oldRight,
            showLeftSource = false,
            showRightSource = false
        )
        val dao = AppDatabase.get(context).dao()
        val pairId = dao.savePair(pair)
        val entry = decision(photo, oldRight)
        dao.savePending(entry)
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_IMAGES)
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        try {
            // Close a real Activity, not merely Compose navigation, so its
            // in-memory navigation state and UI are destroyed before relaunch.
            ActivityScenario.launch(MainActivity::class.java).use {
                val oldCard = findHomeNode(device, By.res("folderPreview:$oldRight"), "Expected Home destination")
                assertNotNull("Original pair destination missing from Home", oldCard)
                oldCard!!.click()
                assertNotNull("Queued photo not shown for original folder",
                    device.wait(Until.findObject(By.text("1 pending photo")), 12_000))
                assertNotNull("Wrong original Review title",
                    device.wait(Until.findObject(By.text(oldRight.trimEnd('/').substringAfterLast('/'))),
                        8_000))
            }
            assertEquals("Activity close must not discard pending decision",
                entry, dao.pendingFor(photo.toString()))

            // Model the persisted result of a pair edit, without touching
            // the queued decision. The reopened production Home/Review UI
            // must expose the orphaned original folder as Pending folders.
            dao.savePair(pair.copy(id = pairId, rightPath = newRight))
            ActivityScenario.launch(MainActivity::class.java).use {
                assertNotNull("New pair destination missing after relaunch",
                    findHomeNode(device, By.res("folderPreview:$newRight"), "Expected Home destination"))
                findHomeNode(device, By.res("pendingFoldersHeader"), "Pending folders")
                findHomeNode(device, By.res("pendingFolder:$oldRight"), "Old queued destination").click()
                assertNotNull("Old destination Review did not open",
                    device.wait(Until.findObject(By.text("1 pending photo")), 12_000))
                assertNotNull("Old destination Review title changed",
                    device.wait(Until.findObject(
                        By.text(oldRight.trimEnd('/').substringAfterLast('/'))), 8_000))
                assertNotNull("Queued synthetic photo missing in old Review",
                    device.wait(Until.findObject(By.desc("Photo")), 12_000))
            }
            assertEquals("Changing a pair must not retarget pending decisions",
                entry, dao.pendingFor(photo.toString()))
            assertEquals("No duplicate pending decision",
                1, dao.allPending().count { it.photoUri == photo.toString() })
            assertEquals("Pair edit must not physically move the photo",
                original, metadata(photo))
            assertEquals("Pair edit or restart must not rewrite the JPEG",
                expectedHash, hash(photo))
            println("M06_PAIR_EDIT_RELAUNCH old destination preserved")
        } finally {
            dao.removePending(listOf(photo.toString()))
            dao.deletePair(pair.copy(id = pairId, rightPath = newRight))
        }
    }

    /** Actual MainActivity window, not a narrow Box inside a large window.
     * Host sets/restores font_scale on the disposable emulator only. Observe
     * the combined landscape+IME state before drawing a product conclusion. */
    /** Match the exact field by tag before checking its full native text.
     * Combining the selector with expected text hides the distinction between
     * an unreachable node and a visible node with the wrong draft. */
    private fun auditExactEditorPath(device: UiDevice, side: String, expected: String, stage: String): UiObject2 {
        val tag = "pairEditor${side}Path"
        try {
            var node = pairEditorControl(device, By.res(tag), stage)
            if (stage == "landscape_before_ime" &&
                InstrumentationRegistry.getArguments().getString("spc_audit_three_button") == "true") {
                // In the alternate nav profile a 10px clipped strip satisfied
                // the old center-in-list helper but was not a usable tap.
                // Reveal a real touch target before the single IME-opening tap.
                val minPx = (48 * context.resources.displayMetrics.density).toInt() - 1
                val deadline = SystemClock.uptimeMillis() + 15_000
                var ready = false
                for (step in 0 until 8) {
                    if (SystemClock.uptimeMillis() >= deadline) break
                    val viewport = requireNotNull(device.findObject(By.res("pairEditorForm"))).visibleBounds
                    node = pairEditorControl(device, By.res(tag), stage)
                    val bounds = node.visibleBounds
                    if (viewport.contains(bounds) && bounds.height() >= minPx &&
                        bounds.width() >= minPx) {
                        ready = true
                        Log.i("SPC_AUDIT_A11Y", "AUDIT_EDITOR_IME_TARGET step=$step bounds=$bounds viewport=$viewport min_px=$minPx")
                        break
                    }
                    val downList = bounds.centerY() >= viewport.centerY()
                    val x = viewport.left + minOf(8, viewport.width() / 2)
                    val top = viewport.top + viewport.height() / 4
                    val bottom = viewport.bottom - viewport.height() / 4
                    assertTrue("Reveal clipped editor field", device.swipe(x,
                        if (downList) bottom else top, x, if (downList) top else bottom, 24))
                    SystemClock.sleep(300)
                }
                assertTrue("Exact editor field must expose a usable touch target before IME tap", ready)
            }
            val actual = node.text
            val bounds = node.visibleBounds
            Log.i("SPC_AUDIT_A11Y", "AUDIT_EDITOR_PATH stage=$stage tag=$tag text=$actual " +
                "expected=$expected bounds=$bounds enabled=${node.isEnabled}")
            assertEquals("Exact native draft at $stage", expected, actual)
            assertFalse("Native field must be visible at $stage", bounds.isEmpty)
            assertTrue("Path field must remain enabled at $stage", node.isEnabled)
            return node
        } catch (failure: Throwable) {
            // These are synthetic fixture paths only. Record the current native
            // field nodes before another gesture, even if the expected node
            // is not present in the accessible viewport.
            val native = freshNativeNodes(setOf("pairEditorForm", "pairEditorLeftPath",
                "pairEditorRightPath", "pairEditorValidation", "pairEditorSave"))
            Log.i("SPC_AUDIT_A11Y", "AUDIT_EDITOR_PATH_FAILURE stage=$stage native=$native")
            runCatching { captureVisualEvidence("pair-editor-fields-diagnostic", awaitIdle = false) }
            throw failure
        }
    }

    private suspend fun auditLandscapeEditor() {
        val dao = AppDatabase.get(context).dao()
        val token = System.nanoTime()
        val pair = FolderPair(leftPath = "Pictures/AuditLeft$token/", rightPath = "Pictures/AuditRight$token/")
        val pairId = dao.savePair(pair)
        val saved = requireNotNull(dao.pairFor(pairId))
        val queue = dao.allPending().toSet()
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val invalid = "/invalid/"
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val oldOrientation = AtomicInteger()
                scenario.onActivity { oldOrientation.set(it.requestedOrientation) }
                fun awaitLandscape() {
                    val deadline = SystemClock.uptimeMillis() + 15_000
                    var ready = false
                    do {
                        scenario.onActivity { activity ->
                            val config = activity.resources.configuration
                            ready = config.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE &&
                                config.fontScale >= 1.99f
                        }
                        if (ready && device.displayWidth > device.displayHeight) {
                            if (InstrumentationRegistry.getArguments().getString("spc_audit_three_button") == "true") {
                                scenario.onActivity { activity ->
                                    val id = activity.resources.getIdentifier("config_navBarInteractionMode", "integer", "android")
                                    assertTrue("Navigation mode resource unavailable", id != 0)
                                    assertEquals("Actual three-button navigation resource", 0, activity.resources.getInteger(id))
                                }
                                Log.i("SPC_AUDIT_A11Y", "AUDIT_NAV_MODE editor=0 font=2.0 landscape=true")
                            }
                            return
                        }
                        SystemClock.sleep(120)
                    } while (SystemClock.uptimeMillis() < deadline)
                    fail("Actual landscape and 2x font configuration not applied")
                }
                fun observe(stage: String): Pair<Boolean, Int> {
                    // Android/Compose may replace virtual nodes during IME
                    // animation and text replacement. Re-read observations
                    // only; never replay the input action or hide the IME to
                    // make a failed visible-state assertion pass.
                    val deadline = SystemClock.uptimeMillis() + 8_000
                    var stale = 0
                    var last: Pair<Boolean, Int>? = null
                    var description = ""
                    var stableSince = 0L
                    do {
                        try {
                            var ime = false
                            var bottom = 0
                            var windowHeight = 0
                            var font = 0f
                            scenario.onActivity { activity ->
                                val view = activity.window.decorView
                                ime = view.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
                                bottom = view.rootWindowInsets?.getInsets(WindowInsets.Type.ime())?.bottom ?: 0
                                windowHeight = view.height
                                font = activity.resources.configuration.fontScale
                            }
                            val form = device.findObject(By.res("pairEditorForm"))?.visibleBounds
                            val field = device.findObject(By.res("pairEditorLeftPath"))
                            val path = field?.visibleBounds
                            val text = field?.text
                            val focused = device.findObject(By.res("pairEditorLeftPath").focused(true)) != null
                            val validation = device.findObject(By.res("pairEditorValidation"))?.visibleBounds
                            val save = device.findObject(By.res("pairEditorSave"))?.visibleBounds
                            val usable = ime && bottom > 0 && form != null && !form.isEmpty &&
                                path != null && !path.isEmpty && form.contains(path.centerX(), path.centerY()) &&
                                path.bottom <= windowHeight - bottom && focused && text == invalid
                            val sample = "font=$font display=${device.displayWidth}x${device.displayHeight} " +
                                "window_height=$windowHeight ime=$ime inset=$bottom form=$form path=$path " +
                                "focused=$focused text=$text validation=$validation save=$save usable=$usable"
                            last = usable to bottom
                            if (description != sample) {
                                description = sample
                                stableSince = SystemClock.uptimeMillis()
                            }
                            // The visible-state acceptance requires a stable
                            // actual focused field with exact draft and IME.
                            // Other stages are diagnostic snapshots only.
                            if (stage != "visible" ||
                                (usable && SystemClock.uptimeMillis() - stableSince >= 400L)) {
                                Log.i("SPC_AUDIT_A11Y", "AUDIT_LANDSCAPE_EDITOR_OBSERVED stage=$stage $description stale_reads=$stale")
                                return last
                            }
                        } catch (_: StaleObjectException) {
                            stale++
                            stableSince = 0L
                            description = ""
                        }
                        SystemClock.sleep(120)
                    } while (SystemClock.uptimeMillis() < deadline)
                    Log.i("SPC_AUDIT_A11Y", "AUDIT_LANDSCAPE_EDITOR_OBSERVED stage=$stage $description stale_reads=$stale stable=false")
                    // A stale or unstable snapshot is not a successful
                    // visible-state observation even if an earlier sample
                    // temporarily contained the field.
                    return false to (last?.second ?: 0)
                }
                // The emulator's IME can show a one-time notice following
                // the test's system font-scale change. Acknowledge only this
                // exact notice and its own keyboard-package button, never an
                // app confirmation, and do not close or replace the keyboard.
                fun acknowledgeKeyboardFontNotice() {
                    // Both exact notice variants have been observed on the
                    // same disposable guest configuration in DI and DJ.
                    val message = java.util.regex.Pattern.compile(
                        "^(Emoji and keyboard font size updated|Keyboard font size updated)$")
                    val imeId = android.provider.Settings.Secure.getString(
                        context.contentResolver, android.provider.Settings.Secure.DEFAULT_INPUT_METHOD)
                    val imePackage = requireNotNull(imeId?.let {
                        android.content.ComponentName.unflattenFromString(it)?.packageName
                    }) { "Cannot identify active IME" }
                    val notice = By.pkg(imePackage).text(message)
                    if (device.wait(Until.hasObject(notice), 5000) == true) {
                        val notices = device.findObjects(notice)
                        assertEquals("Unique exact keyboard notice", 1, notices.size)
                        val actualNotice = notices.single().text
                        val buttons = device.findObjects(By.pkg(imePackage).text("OK"))
                        assertEquals("Unique keyboard notice acknowledgement", 1, buttons.size)
                        buttons.single().click()
                        assertTrue("Keyboard notice must be dismissed",
                            device.wait(Until.gone(notice), 8000) == true)
                        Log.i("SPC_AUDIT_A11Y", "AUDIT_LANDSCAPE_IME_NOTICE acknowledged=true package=$imePackage text=$actualNotice")
                    } else {
                        Log.i("SPC_AUDIT_A11Y", "AUDIT_LANDSCAPE_IME_NOTICE acknowledged=false package=$imePackage")
                    }
                }
                // Page the actual short scroll viewport using its exported
                // scroll action. A 92px viewport needs many more steps than
                // an ordinary editor. Each action targets a freshly read
                // app scroll owner, never the keyboard or an unrelated list.
                data class ShortEditorTarget(
                    val bounds: Rect, val text: String?, val description: String?, val enabled: Boolean,
                    val associatedLabel: Boolean
                )
                fun shortEditorNode(selector: BySelector, label: String,
                    expectedLabel: String? = null, minHeightDp: Int = 0): ShortEditorTarget {
                    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
                    val tag = "pairEditorForm"
                    var actions = 0
                    val density = context.resources.displayMetrics.density
                    val minimumHeight = (minHeightDp * density).toInt() - 1
                    // Match the exact tagged button or its own visible
                    // non-clickable text/description descendants. Compose
                    // can export the label on a child, not on the button's
                    // contentDescription. Never borrow a window-wide label.
                    fun associated(node: UiObject2, bounds: Rect, expected: String): Boolean {
                        if (node.text == expected || node.contentDescription == expected) return true
                        fun childLabel(child: UiObject2): Boolean {
                            val childBounds = child.visibleBounds
                            if (child.isClickable || childBounds.isEmpty || !bounds.contains(childBounds))
                                return false
                            return child.text == expected || child.contentDescription == expected ||
                                child.children.any { childLabel(it) }
                        }
                        return node.children.any { childLabel(it) }
                    }
                    fun visible(): ShortEditorTarget? = try {
                        val viewport = device.findObject(By.res(tag))?.visibleBounds
                        val node = device.findObject(selector)
                        val bounds = node?.visibleBounds
                        if (viewport != null && node != null && bounds != null &&
                            !bounds.isEmpty && viewport.contains(bounds) && bounds.height() >= minimumHeight) {
                            val named = expectedLabel == null || associated(node, bounds, expectedLabel)
                            if (named) ShortEditorTarget(Rect(bounds), node.text,
                                node.contentDescription, node.isEnabled, named) else null
                        } else null
                    } catch (_: StaleObjectException) { null }
                    fun page(down: Boolean): Boolean {
                        val action = if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                            else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                        fun visit(node: AccessibilityNodeInfo): Boolean? {
                            if (node.viewIdResourceName == tag && node.refresh() &&
                                node.viewIdResourceName == tag && node.isVisibleToUser) {
                                return node.actionList.any { it.id == action } && node.performAction(action)
                            }
                            for (i in 0 until node.childCount) {
                                val child = node.getChild(i) ?: continue
                                try { visit(child)?.let { return it } } finally { child.recycle() }
                            }
                            return null
                        }
                        val active = freshNativeRoot(automation)
                        if (active != null) try {
                            if (active.packageName?.toString() == context.packageName)
                                visit(active)?.let { return it }
                        } finally { active.recycle() }
                        val windows = automation.windows
                        try {
                            for (window in windows) {
                                val root = window.root ?: continue
                                try {
                                    if (root.packageName?.toString() == context.packageName && root.refresh())
                                        visit(root)?.let { return it }
                                } finally { root.recycle() }
                            }
                        } finally { windows.forEach { it.recycle() } }
                        return false
                    }
                    val result = withNativePopupWindows {
                        visible()?.let { return@withNativePopupWindows it }
                        for (down in listOf(true, false)) {
                            val deadline = SystemClock.uptimeMillis() + 60_000
                            var noAction = 0
                            for (step in 0 until 80) {
                                if (SystemClock.uptimeMillis() >= deadline || noAction >= 3) break
                                val moved = page(down)
                                if (moved) { actions++; noAction = 0 } else noAction++
                                SystemClock.sleep(150)
                                visible()?.let { return@withNativePopupWindows it }
                            }
                        }
                        null
                    }
                    val node = requireNotNull(result) {
                        "Actual short-window $label not reachable after $actions native scroll actions; " +
                            nativeWindowEvidence("pairEditor")
                    }
                    val bounds = node.bounds
                    var ime = false
                    var available = 0
                    scenario.onActivity { activity ->
                        val view = activity.window.decorView
                        ime = view.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
                        available = view.height - (view.rootWindowInsets?.getInsets(WindowInsets.Type.ime())?.bottom ?: 0)
                    }
                    assertTrue("IME must remain visible for $label", ime)
                    assertTrue("Actual $label bounds above keyboard", !bounds.isEmpty && bounds.bottom <= available)
                    Log.i("SPC_AUDIT_A11Y", "AUDIT_LANDSCAPE_SCROLL label=$label actions=$actions bounds=$bounds ime=true available=$available " +
                        "min_height_dp=$minHeightDp associated_label=${node.associatedLabel} text=${node.text} description=${node.description}")
                    return node
                }
                try {
                    scenario.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
                    awaitLandscape()
                    findHomeNode(device, By.res("pairEdit:$pairId"), "Exact landscape pair edit action").click()
                    assertNotNull(device.wait(Until.findObject(By.text("Edit pair")), 12_000))
                    auditExactEditorPath(device, "Left", pair.leftPath, "landscape_original").setText(invalid)
                    // This intermediate snapshot is diagnostic; the strict
                    // hidden and visible field assertions follow separately.
                    observe("after_text")
                    settleEditorInput(scenario, device)
                    auditExactEditorPath(device, "Left", invalid, "landscape_invalid_hidden")
                    awaitNativeAction(device, "pairEditorSave", "Save", enabled = false)
                    assertNotNull(device.wait(Until.findObject(By.res("pairEditorValidation")
                        .text("Use a valid relative folder path.")), 8_000))
                    observe("hidden")
                    auditExactEditorPath(device, "Left", invalid, "landscape_before_ime").click()
                    val deadline = SystemClock.uptimeMillis() + 8_000
                    var imeShown = false
                    while (SystemClock.uptimeMillis() < deadline) {
                        scenario.onActivity { activity ->
                            imeShown = activity.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
                        }
                        if (imeShown) break
                        SystemClock.sleep(100)
                    }
                    assertTrue("Real landscape IME must open", imeShown)
                    acknowledgeKeyboardFontNotice()
                    device.waitForIdle()
                    val (usable, inset) = observe("visible")
                    assertTrue("Actual IME inset required", inset > 0)
                    captureVisualEvidence("audit-landscape-editor-ime", awaitIdle = false)
                    assertTrue("Actual landscape IME must leave the focused destination visible", usable)
                    // Native scrolling must reach the other field, exact
                    // validation and disabled Save without closing the IME.
                    val otherField = shortEditorNode(By.res("pairEditorRightPath"), "other_field",
                        minHeightDp = 48)
                    assertEquals(pair.rightPath, otherField.text)
                    assertTrue(otherField.enabled)
                    shortEditorNode(By.res("pairEditorValidation")
                        .text("Use a valid relative folder path."), "validation", minHeightDp = 24)
                    val disabledSave = shortEditorNode(By.res("pairEditorSave").enabled(false), "disabled_save",
                        expectedLabel = "Save", minHeightDp = 48)
                    captureVisualEvidence("audit-landscape-editor-footer", awaitIdle = false)
                    assertFalse(disabledSave.enabled)
                    assertTrue("Save label belongs to the exact disabled button", disabledSave.associatedLabel)
                    settleEditorInput(scenario, device)
                    auditExactEditorPath(device, "Left", invalid, "landscape_recovered").setText(pair.leftPath)
                    settleEditorInput(scenario, device)
                    auditExactEditorPath(device, "Left", pair.leftPath, "landscape_corrected")
                    auditExactEditorPath(device, "Right", pair.rightPath, "landscape_other_retained")
                    awaitNativeAction(device, "pairEditorSave", "Save pair", enabled = true)
                    observe("restored")
                    assertEquals(saved, dao.pairFor(pairId))
                    assertEquals(queue, dao.allPending().toSet())
                    Log.i("SPC_AUDIT_A11Y", "AUDIT_LANDSCAPE_EDITOR_COMPLETE visible_usable=$usable recovered=true footer_reachable=true other_field_reachable=true no_save=true queue_unchanged=true")
                } catch (failure: Throwable) {
                    runCatching { observe("failure") }
                    runCatching { captureVisualEvidence("audit-landscape-editor-failure", awaitIdle = false) }
                    throw failure
                } finally {
                    scenario.onActivity { it.requestedOrientation = oldOrientation.get() }
                }
            }
        } finally {
            dao.deletePair(saved)
        }
    }

    @Test fun pairEditorUiPreservesQueuedOldDestinationAcrossRestart() = runBlocking {
        if (InstrumentationRegistry.getArguments().getString("spc_audit_landscape_editor") == "true") {
            auditLandscapeEditor()
            return@runBlocking
        }
        // Unlike the DAO-level pair edit regression, this exercises the real
        // Compose pair editor and its Save action before a fresh Activity opens.
        val photo = create("m06_ui_pair_edit_${System.nanoTime()}.jpg")
        val originalMetadata = metadata(photo)
        val originalHash = hash(photo)
        val suffix = System.nanoTime()
        val oldRight = "Pictures/M06EditorOldRight$suffix/"
        val newRight = "Pictures/M06EditorNewRight$suffix/"
        val left = "Pictures/M06EditorLeft${suffix}/A long destination name for the pair editor/"
        val pair = FolderPair(leftPath = left, rightPath = oldRight)
        val dao = AppDatabase.get(context).dao()
        val pairId = dao.savePair(pair)
        val entry = decision(photo, oldRight)
        dao.savePending(entry)
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_IMAGES)
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                findHomeNode(device, By.res("pairEdit:$pairId"), "Exact pair edit action").click()
                assertNotNull("Pair editor did not open",
                    device.wait(Until.findObject(By.text("Edit pair")), 12_000))

                // The scrollable form can initially expose only the left inputs.
                // Match the exact tagged field and path in the current viewport.
                pairEditorControl(device, By.res("pairEditorRightPath").text(oldRight).enabled(true),
                    "Initial right destination")
                awaitNativeAction(device, "pairEditorSave", "Save pair", enabled = true, stableForMs = 300)
                captureVisualEvidence("editor-populated-long")
                pairEditorControl(device, By.res("pairEditorRightPath").text(oldRight).enabled(true),
                    "Initial right destination").setText(left)
                settleEditorInput(scenario, device)
                pairEditorControl(device, By.res("pairEditorRightPath").text(left),
                    "Right duplicate destination")
                pairEditorControl(device, By.res("pairEditorLeftPath").text(left),
                    "Unchanged left destination")
                awaitNativeAction(device, "pairEditorSave", "Save", enabled = false)
                assertNotNull("Duplicate destination must explain the disabled Save",
                    device.wait(Until.findObject(By.res("pairEditorValidation")
                        .text("Choose a different folder for the right swipe.")), 8_000))
                pairEditorControl(device, By.res("pairEditorRightPath").text(left),
                    "Right duplicate destination")
                captureVisualEvidence("editor-duplicate-disabled")
                auditExactEditorPath(device, "Right", left, "normal_duplicate").setText("/Pictures/NotRelative/")
                Log.i("SPC_AUDIT_A11Y", "AUDIT_EDITOR_PATH_AFTER_TEXT stage=normal_invalid native=" +
                    freshNativeNodes(setOf("pairEditorRightPath", "pairEditorForm", "pairEditorValidation")))
                settleEditorInput(scenario, device)
                auditExactEditorPath(device, "Right", "/Pictures/NotRelative/", "normal_invalid")
                assertNotNull("Invalid destination must explain the disabled Save",
                    device.wait(Until.findObject(By.res("pairEditorValidation")
                        .text("Use a valid relative folder path.")), 8_000))
                awaitNativeAction(device, "pairEditorSave", "Save", enabled = false)
                auditExactEditorPath(device, "Right", "/Pictures/NotRelative/", "normal_before_correct").setText(newRight)
                settleEditorInput(scenario, device)
                auditExactEditorPath(device, "Right", newRight, "normal_corrected")
                val (saveX, saveY) = awaitNativeAction(device, "pairEditorSave", "Save pair",
                    enabled = true, stableForMs = 300)
                assertTrue("Save pair did not receive physical input", device.click(saveX, saveY))

                val savedPair = kotlinx.coroutines.withTimeout(12_000) {
                    dao.observePairs().first { rows -> rows.any { it.id == pairId && it.rightPath == newRight } }
                }.single { it.id == pairId }
                assertEquals(left, savedPair.leftPath)
                assertEquals(entry, dao.pendingFor(photo.toString()))
                assertNotNull("New right destination not shown after UI save",
                    awaitStableHomeControl(device, By.res("folderPreview:$newRight"), "Exact saved right destination"))
                findHomeNode(device, By.res("pendingFoldersHeader"), "Pending folders")
                findHomeNode(device, By.res("pendingFolder:$oldRight"), "Old queued destination").click()
                assertNotNull("Old Review lost queued photo after editor Save",
                    device.wait(Until.findObject(By.text("1 pending photo")), 12_000))
            }

            val edited = dao.observePairs().first().single { it.id == pairId }
            assertEquals("Right destination was not persisted", newRight, edited.rightPath)
            assertEquals("Left destination changed unexpectedly", left, edited.leftPath)
            assertEquals("UI pair editor retargeted queued photo",
                entry, dao.pendingFor(photo.toString()))

            ActivityScenario.launch(MainActivity::class.java).use {
                assertNotNull("Edited destination missing after Activity relaunch",
                    awaitStableHomeControl(device, By.res("folderPreview:$newRight"), "Exact reopened right destination"))
                findHomeNode(device, By.res("pendingFolder:$oldRight"), "Old queued destination after relaunch").click()
                assertNotNull("Old Review not restored on Activity relaunch",
                    device.wait(Until.findObject(By.text("1 pending photo")), 12_000))
                assertNotNull("Original photo absent in restored Review",
                    device.wait(Until.findObject(By.desc("Photo")), 12_000))
            }
            assertEquals("No duplicate pending decision should exist",
                1, dao.allPending().count { it.photoUri == photo.toString() })
            assertEquals("Original pending destination changed",
                entry, dao.pendingFor(photo.toString()))
            assertEquals("UI edit must not move the source photo",
                originalMetadata, metadata(photo))
            assertEquals("UI edit must not rewrite the JPEG",
                originalHash, hash(photo))
            println("M06_PAIR_EDITOR_UI old pending destination survived relaunch")
        } finally {
            dao.removePending(listOf(photo.toString()))
            dao.deletePair(pair.copy(id = pairId, rightPath = newRight))
        }
    }

    @Test fun settingsExclusionFiltersNestedPhotosButStillAllowsTargetFolder() = runBlocking {
        // No real user media: two disposable MediaStore JPEGs and a unique folder
        // tree. The red photo is newer, so without the exclusion it sorts first.
        val suffix = System.nanoTime()
        val excludedRoot = "Pictures/M06Excluded$suffix/"
        val nestedSource = excludedRoot + "Nested/"
        val initialRight = "Pictures/M06TargetBefore$suffix/"
        val left = "Pictures/M06OtherSide$suffix/"
        val visible = create("m06_allowed_$suffix.jpg", "Pictures/M06Visible$suffix/", Color.BLUE)
        val hidden = create("m06_hidden_$suffix.jpg", nestedSource, Color.RED)
        val visibleHash = hash(visible)
        val hiddenHash = hash(hidden)
        val visibleMetadata = metadata(visible)
        val hiddenMetadata = metadata(hidden)
        val pair = FolderPair(leftPath = left, rightPath = initialRight)
        val dao = AppDatabase.get(context).dao()
        val pairId = dao.savePair(pair)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.grantRuntimePermission(
            context.packageName, Manifest.permission.READ_MEDIA_IMAGES
        )
        val catalog = MediaCatalog(context)
        val available = catalog.loadPhotos()
        assertTrue("Both test JPEGs must be in the real authorized gallery",
            available.any { it.uri == visible } && available.any { it.uri == hidden })
        assertTrue("Excluded test image must be newer than the allowed one",
            available.indexOfFirst { it.uri == hidden } < available.indexOfFirst { it.uri == visible })
        assertTrue("Nested photo should be sortable without global exclusions",
            FolderRules.isVisibleSource(
                nestedSource, left, initialRight, false, false, emptyList()
            ))
        val device = UiDevice.getInstance(instrumentation)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val settings = device.wait(Until.findObject(By.desc("Settings")), 20_000)
                assertNotNull("Home Settings action missing", settings)
                settings!!.click()
                assertNotNull("Settings exclusions section missing",
                    device.wait(Until.findObject(By.text("Swipe exclusions")), 12_000))
                val add = device.wait(Until.findObject(By.text("Add folder")), 12_000)
                assertNotNull("Settings Add folder action missing", add)
                add!!.click()
                assertNotNull("Real folder picker was not displayed",
                    device.wait(Until.findObject(By.text("Choose folder")), 12_000))
                requireNotNull(device.wait(Until.findObject(By.res("folderPickerOpenNew")), 12_000)).click()
                val newPath = device.wait(Until.findObject(By.res("folderPickerNew")), 12_000)
                assertNotNull("Folder picker new-path input missing", newPath)
                newPath!!.setText(excludedRoot)
                val use = device.wait(Until.findObject(By.res("folderPickerUseNew").enabled(true)), 12_000)
                assertNotNull("Cannot select excluded ancestor as new folder", use)
                use!!.click()
                val deadline = SystemClock.uptimeMillis() + 12_000
                while (SystemClock.uptimeMillis() < deadline &&
                    dao.observeExclusions().first().none { it.path == excludedRoot }) {
                    SystemClock.sleep(120)
                }
                assertTrue("UI exclusion was not persisted",
                    dao.observeExclusions().first().any { it.path == excludedRoot })
                assertFalse("Global exclusion must hide the nested photo",
                    FolderRules.isVisibleSource(
                        nestedSource, left, initialRight, false, false, listOf(excludedRoot)
                    ))

                clickNavigateBack(device)
                findHomeNode(device, By.res("pairSort:$pairId").enabled(true), "Pair sorting entry").click()
                assertNotNull("Allowed photo not rendered in Sort",
                    device.wait(Until.findObject(By.desc("Photo")), 16_000))
                // The accessibility Photo node may precede its decoded bitmap.
                // Require the same actual blue frame as after destination editing.
                awaitBlueSyntheticPhotoVisible("excluded-source")
                assertNull("Excluded photo must never be queued merely by browsing",
                    dao.pendingFor(hidden.toString()))
                val close = device.wait(Until.findObject(By.desc("Close sorting")), 12_000)
                assertNotNull("Sort Close action missing", close)
                close!!.click()

                // The globally excluded ancestor must still be a legal target.
                // Set it through the real pair editor, not directly in Room.
                findHomeNode(device, By.res("pairEdit:$pairId"), "Exact pair edit after Sort").click()
                assertNotNull("Pair editor did not open",
                    device.wait(Until.findObject(By.text("Edit pair")), 12_000))
                pairEditorControl(device, By.res("pairEditorRightPath").text(initialRight).enabled(true),
                    "Initial right destination")
                pairEditorControl(device, By.res("pairEditorRightSource").enabled(true),
                    "Initial enabled right source switch")
                pairEditorControl(device, By.res("pairEditorRightPath").text(initialRight).enabled(true),
                    "Right destination to edit").setText(excludedRoot)
                settleEditorInput(scenario, device)
                pairEditorControl(device, By.res("pairEditorRightPath").text(excludedRoot),
                    "New excluded destination")
                pairEditorControl(device, By.res("pairEditorRightSource").enabled(false).checked(false),
                    "Excluded destination source switch disabled and unchecked")
                pairEditorControl(device, By.res("pairEditorLeftSource").enabled(true),
                    "Unexcluded left source switch enabled")
                // Restore the right switch viewport for the required frame.
                pairEditorControl(device, By.res("pairEditorRightSource").enabled(false).checked(false),
                    "Excluded destination source switch disabled and unchecked")
                captureVisualEvidence("editor-excluded-source")
                val (saveX, saveY) = awaitNativeAction(device, "pairEditorSave", "Save pair",
                    enabled = true, stableForMs = 300)
                assertTrue("Save pair did not receive physical input", device.click(saveX, saveY))
                assertNotNull("Excluded folder was not accepted as a destination",
                    findHomeNode(device, By.res("folderPreview:$excludedRoot"), "Exact excluded destination"))
                findHomeNode(device, By.res("pairSort:$pairId").enabled(true), "Edited pair sorting entry").click()
                assertNotNull("Allowed photo unavailable after changing target",
                    device.wait(Until.findObject(By.desc("Photo")), 16_000))
                awaitBlueSyntheticPhotoVisible("excluded-target")
                val width = device.displayWidth
                val height = device.displayHeight
                assertTrue("Android refused real right swipe",
                    device.swipe(
                        (width * 0.20f).toInt(), (height * 0.52f).toInt(),
                        (width * 0.84f).toInt(), (height * 0.52f).toInt(), 24
                    ))
                val queueDeadline = SystemClock.uptimeMillis() + 15_000
                while (dao.pendingFor(visible.toString()) == null &&
                    SystemClock.uptimeMillis() < queueDeadline) {
                    SystemClock.sleep(120)
                }
                assertEquals("Excluded folder must remain a legal queued destination",
                    excludedRoot, dao.pendingFor(visible.toString())?.destinationPath)
                assertNull("Nested excluded photo must remain untouched",
                    dao.pendingFor(hidden.toString()))
            }
            val updated = dao.observePairs().first().single { it.id == pairId }
            assertEquals("Edited right target not saved", excludedRoot, updated.rightPath)
            assertFalse("Excluded target cannot become a visible sorting source",
                updated.showRightSource)
            assertTrue("Stored exclusion missing after Activity close",
                dao.observeExclusions().first().any { it.path == excludedRoot })
            assertEquals("Swipe should only queue, not physically move media",
                visibleMetadata, metadata(visible))
            assertEquals(visibleHash, hash(visible))
            assertEquals(hiddenMetadata, metadata(hidden))
            assertEquals(hiddenHash, hash(hidden))
            println("M06_EXCLUSION_UI nested red hidden, blue target queued unchanged")
        } finally {
            dao.removePending(listOf(visible.toString(), hidden.toString()))
            dao.removeExclusion(ExcludedFolder(excludedRoot))
            val updated = dao.observePairs().first().firstOrNull { it.id == pairId }
            if (updated != null) dao.deletePair(updated)
        }
    }

    @Test fun settingsTreeCanIncludeAndReexcludeOneSubtreeWithoutMutatingMedia() = runBlocking {
        val token = System.nanoTime()
        val root = "Pictures/M06Tree$token/"
        val restored = root + "A-Allowed/"
        val nested = restored + "Nested/"
        val other = root + "B-Hidden/"
        val third = root + "C-Hidden/"
        val fixturesByPath = listOf(root, restored, nested, other, third).associateWith {
            create("tree_${it.trimEnd('/').substringAfterLast('/')}_$token.jpg", it, Color.BLUE)
        }
        val bytesBefore = fixturesByPath.values.associateWith(::hash)
        val metadataBefore = fixturesByPath.values.associateWith(::metadata)
        val dao = AppDatabase.get(context).dao()
        val pair = FolderPair(leftPath = "Pictures/TreeLeft$token/", rightPath = "Pictures/TreeRight$token/")
        val id = dao.savePair(pair)
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val catalog = MediaCatalog(context)
        val all = catalog.loadPhotos()
        assertTrue(fixturesByPath.values.all { uri -> all.any { it.uri == uri } })
        val existingRules = dao.allExclusions().asFolderRules()
        val pendingUris = dao.allPending().map { it.photoUri }.toSet()
        val keptUris = dao.observeKept().first().map { it.photoUri }.toSet()
        val baseline = all.filter {
            !FolderRules.isWithin(it.path, root) &&
                FolderRules.isVisibleSource(it.path, pair.leftPath, pair.rightPath,
                    false, false, existingRules) && it.uri.toString() !in pendingUris
        }
        suspend fun waitForRule(path: String, excluded: Boolean) {
            val deadline = SystemClock.uptimeMillis() + 12_000
            while (SystemClock.uptimeMillis() < deadline &&
                FolderRules.isExcluded(path, dao.allExclusions().asFolderRules()) != excluded)
                SystemClock.sleep(120)
            assertEquals("Persisted effective rule for $path", excluded,
                FolderRules.isExcluded(path, dao.allExclusions().asFolderRules()))
        }
        fun desc(label: String) = requireNotNull(device.wait(Until.findObject(By.desc(label)), 12_000)) {
            "Missing $label: " + foregroundSnapshot(device)
        }
        fun exclusionAction(path: String, include: Boolean, click: Boolean = false) {
            val action = if (include) "Include" else "Exclude"
            val tag = "exclusionToggle:$path"
            findVisibleListNode(device, "settingsList", By.res(tag), "$action $path") {
                foregroundSnapshot(device)
            }
            val (x, y) = awaitNativeAction(device, tag, action, enabled = true, stableForMs = 300L)
            if (click) assertTrue("Cannot inject $action for $path", device.click(x, y))
        }
        fun label(text: String) = requireNotNull(device.wait(Until.findObject(By.text(text)), 12_000)) {
            "Missing $text: " + foregroundSnapshot(device)
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                desc("Settings").click()
                label("Add folder").click()
                label("Choose folder")
                val search = requireNotNull(device.wait(Until.findObject(By.res("folderPickerSearch")), 12_000))
                search.setText("M06Tree$token")
                assertNotNull("Search field must retain typed query", device.wait(
                    Until.findObject(By.res("folderPickerSearch").text("M06Tree$token")), 8_000))
                requireNotNull(device.wait(
                    Until.findObject(By.res("folderPickerPath:$root")), 12_000)) {
                    "Parent tree row missing: " + foregroundSnapshot(device)
                }
                // The search IME may leave only the first three rows in the
                // viewport. Find each exact path, never a global state label.
                fun pickerState(path: String, expected: String) {
                    val tag = "folderPickerPath:$path"
                    findVisibleListNode(device, "folderPickerList", By.res(tag), "Folder $path")
                    val deadline = SystemClock.uptimeMillis() + 12_000
                    var stable = 0
                    while (SystemClock.uptimeMillis() < deadline) {
                        // Android exports Compose's unmerged native tree.
                        // Read the exact tagged row and its visible descendants
                        // in one fresh snapshot; never count other folder rows.
                        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
                        val rootNode = freshNativeRoot(automation)
                        var observed: Pair<String?, Int>? = null
                        var matches = 0
                        fun countPath(node: AccessibilityNodeInfo): Int? {
                            if (!node.isVisibleToUser) return 0
                            var count = node.text?.toString()?.let {
                                Regex(Regex.escape(path)).findAll(it).count()
                            } ?: 0
                            for (i in 0 until node.childCount) {
                                val child = node.getChild(i) ?: return null
                                try { count += countPath(child) ?: return null }
                                finally { child.recycle() }
                            }
                            return count
                        }
                        fun inspect(node: AccessibilityNodeInfo) {
                            if (node.viewIdResourceName == tag) {
                                matches++
                                if (node.isVisibleToUser && node.isEnabled && node.isClickable) {
                                    val count = countPath(node)
                                    if (count != null)
                                        observed = node.stateDescription?.toString() to count
                                }
                                return
                            }
                            for (i in 0 until node.childCount) {
                                val child = node.getChild(i) ?: continue
                                try { inspect(child) } finally { child.recycle() }
                            }
                        }
                        if (rootNode != null) try { inspect(rootNode) } finally { rootNode.recycle() }
                        stable = if (matches == 1 && observed == (expected to 1)) stable + 1 else 0
                        if (stable >= 2) return
                        SystemClock.sleep(150)
                    }
                    error("Missing state $expected or unique canonical path for $path: " + foregroundSnapshot(device))
                }
                pickerState(root, "Included")
                findVisibleListNode(device, "folderPickerList", By.res("folderPickerPath:$root"), "Exclude root").click()
                waitForRule(root, true)
                pickerState(root, "Excluded")
                pickerState(restored, "Excluded by parent")
                findVisibleListNode(device, "folderPickerList", By.res("folderPickerPath:$restored"),
                    "Inherited exclusion row").click()
                waitForRule(restored, false)
                pickerState(restored, "Included")
                pickerState(nested, "Included")
                pickerState(other, "Excluded by parent")
                pickerState(third, "Excluded by parent")
                pickerState(root, "Excluded · exceptions")
                captureVisualEvidence("exclusion-picker-tree")
                clickNavigateBack(device)
                assertTrue(device.wait(Until.gone(By.res("folderPickerSearch")), 12_000) == true)
                fun settingsState(path: String, expected: String) {
                    val tag = "settingsExclusionState:$path"
                    findVisibleListNode(device, "settingsList", By.res(tag), "Settings exclusion state $path")
                    val deadline = SystemClock.uptimeMillis() + 12_000
                    var stable = 0
                    while (SystemClock.uptimeMillis() < deadline) {
                        val observed = freshNativeNodes(setOf(tag))[tag]
                        stable = if (observed?.stateDescription == expected) stable + 1 else 0
                        if (stable >= 2) return
                        SystemClock.sleep(150)
                    }
                    error("Missing Settings state $expected for $path: " + foregroundSnapshot(device))
                }
                settingsState(root, "Excluded · exceptions")
                settingsState(restored, "Included")
                settingsState(nested, "Included")
                settingsState(other, "Excluded by parent")
                settingsState(third, "Excluded by parent")
                exclusionAction(restored, include = false)
                assertTrue(FolderRules.isExcluded(root, dao.allExclusions().asFolderRules()))
                assertTrue(FolderRules.isExcluded(other, dao.allExclusions().asFolderRules()))
                assertTrue(FolderRules.isExcluded(third, dao.allExclusions().asFolderRules()))
                assertFalse(FolderRules.isExcluded(nested, dao.allExclusions().asFolderRules()))
                assertFalse(FolderRules.isExcluded(restored + "Future/", dao.allExclusions().asFolderRules()))
                captureVisualEvidence("settings-exclusion-tree")
                scenario.recreate()
                exclusionAction(restored, include = false, click = true)
                waitForRule(restored, true)
                exclusionAction(restored, include = true, click = true)
                waitForRule(restored, false)
                exclusionAction(restored, include = false)
                clickNavigateBack(device)
                findHomeNode(device, By.res("folderPreview:${pair.leftPath}"), "Included subtree pair")
                findHomeNode(device, By.res("pairSort:$id").enabled(true), "Included subtree sorting entry").click()
                assertNotNull("Both photos from the included subtree must be sortable",
                    device.wait(Until.findObject(By.textStartsWith("${baseline.size + 2} remaining ·")), 20_000))
                desc("Close sorting").click()
                label("Keep / Trash")
                findHomeNode(device, By.res("homeKeepTrash"), "Keep / Trash").click()
                assertNotNull("The same rule must apply to Keep / Trash",
                    device.wait(Until.findObject(By.textStartsWith(
                        "${baseline.count { it.uri.toString() !in keptUris } + 2} remaining ·")), 20_000))
                desc("Close sorting").click()
                desc("Settings").click()
                exclusionAction(root, include = true, click = true)
                waitForRule(root, false)
                assertTrue("Removing the parent must clear its now-redundant overrides",
                    dao.allExclusions().none { FolderRules.isWithin(it.path, root) })
            }
            fixturesByPath.values.forEach { uri ->
                assertNull(dao.pendingFor(uri.toString()))
                assertNull(dao.keptFor(uri.toString()))
                assertEquals(bytesBefore[uri], hash(uri))
                assertEquals(metadataBefore[uri], metadata(uri))
            }
        } finally {
            dao.setFolderExcluded(root, false)
            dao.deletePair(pair.copy(id = id))
        }
    }

    @Test fun approvedSubsetAfterReopeningDiskQueueLeavesThirdPhotoPending() = runBlocking {
        // This test has a normal disk-backed Room regression and two separate
        // CI-only stages that prove actual Android process restart via adb.
        when (InstrumentationRegistry.getArguments().getString("m06_three_photo_restart_phase")) {
            "stage" -> {
                stageThreePhotoRestartQueue()
                return@runBlocking
            }
            "verify" -> {
                verifyThreePhotoRestartQueue()
                return@runBlocking
            }
        }
        // All three are complete JPEGs with real EXIF capture dates before
        // MediaStore publishes them. This extends the existing two-of-three
        // move regression to check that metadata inside JPEG bytes survives.
        val captureDates = listOf(
            "2021:02:03 04:05:06",
            "2022:03:04 05:06:07",
            "2023:04:05 06:07:08"
        )
        val a = createWithCaptureExif(
            "m06_a_${System.nanoTime()}.jpg", origin, Color.RED, captureDates[0]
        )
        val b = createWithCaptureExif(
            "m06_b_${System.nanoTime()}.jpg", origin, Color.GREEN, captureDates[1]
        )
        val c = createWithCaptureExif(
            "m06_c_${System.nanoTime()}.jpg", origin, Color.BLUE, captureDates[2]
        )
        val ordered = listOf(a, b, c)
        fun captureDate(uri: Uri): String? =
            requireNotNull(resolver.openInputStream(uri)).use {
                ExifInterface(it).getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
            }
        assertEquals(captureDates, ordered.map(::captureDate))
        val first = decision(a)
        val second = decision(b)
        val third = decision(c)
        val untouched = bytes(c)
        val originalMetadata = listOf(a, b, c).associateWith(::metadata)
        val originalHashes = listOf(a, b, c).associateWith(::hash)
        val databaseName = "m06-device-${System.nanoTime()}.db"
        context.deleteDatabase(databaseName)
        try {
            val disk = Room.databaseBuilder(context, AppDatabase::class.java, databaseName)
                .allowMainThreadQueries().build()
            try {
                disk.dao().savePending(first)
                disk.dao().savePending(second)
                disk.dao().savePending(third)
            } finally {
                disk.close()
            }
            val reopened = Room.databaseBuilder(context, AppDatabase::class.java, databaseName)
                .allowMainThreadQueries().build()
            try {
                assertEquals(3, reopened.dao().allPending().size)
                val result = MediaOperations(context, reopened.dao())
                    .executeAfterConsent(listOf(first, second), false)
                assertEquals("Batch failure: ${result.lastError}", 2, result.completed)
                assertEquals(2, result.total)
                assertEquals(setOf(third.photoUri),
                    reopened.dao().allPending().map { it.photoUri }.toSet())
            } finally {
                reopened.close()
            }
            assertEquals(destination, metadata(a).path)
            assertEquals(destination, metadata(b).path)
            assertEquals(origin, metadata(c).path)
            assertArrayEquals(untouched, bytes(c))
            for ((uri, expected) in originalHashes) {
                assertEquals("Two moves and untouched third must preserve every SHA-256",
                    expected, hash(uri))
                assertEquals("MediaStore size must remain constant",
                    originalMetadata[uri]?.size, metadata(uri).size)
                assertEquals("MediaStore modification timestamp must remain constant",
                    originalMetadata[uri]?.modifiedMs, metadata(uri).modifiedMs)
            }
            assertEquals(
                "Both moved photos and untouched third must retain original EXIF dates",
                captureDates, ordered.map(::captureDate)
            )
            println("M06_THREE_PHOTO_EXIF two moved + one pending retained capture dates")
        } finally {
            context.deleteDatabase(databaseName)
        }
    }

    /**
     * Two isolated instrumentation invocations, externally separated by adb's
     * confirmed process death and fresh production MainActivity launch.
     * Only disposable app-owned JPEGs are used. Test helper calls to
     * executeAfterConsent do not claim a separate-UID system consent dialog.
     */
    private suspend fun stageThreePhotoRestartQueue() {
        val pref = context.getSharedPreferences("m06_three_photo_restart", Context.MODE_PRIVATE)
        assertFalse("Stale M06-A restart fixture", pref.contains("uri_0"))
        val dates = listOf(
            "2021:02:03 04:05:06",
            "2022:03:04 05:06:07",
            "2023:04:05 06:07:08"
        )
        val token = System.nanoTime()
        val photos = dates.mapIndexed { index, captured ->
            createWithCaptureExif(
                "m06_os_restart_" + index + "_" + token + ".jpg",
                origin, listOf(Color.RED, Color.GREEN, Color.BLUE)[index], captured
            )
        }
        val dao = AppDatabase.get(context).dao()
        val ids = photos.map { it.toString() }
        try {
            photos.forEach { dao.savePending(decision(it)) }
            assertEquals(3, dao.allPending().count { it.photoUri in ids })
            val edit = pref.edit()
            photos.forEachIndexed { index, photo ->
                val meta = metadata(photo)
                edit.putString("uri_" + index, photo.toString())
                edit.putString("hash_" + index, hash(photo))
                edit.putString("name_" + index, meta.name)
                edit.putLong("size_" + index, meta.size)
                edit.putLong("modified_" + index, meta.modifiedMs ?: -1L)
                edit.putString("date_" + index, dates[index])
            }
            check(edit.commit()) { "Cannot persist three-photo restart evidence" }
            // The separate post-kill verification invocation owns these images.
            fixtures.removeAll(photos)
            println("M06_THREE_PHOTO_RESTART_STAGE_READY")
        } catch (failure: Throwable) {
            dao.removePending(ids)
            throw failure
        }
    }

    private suspend fun verifyThreePhotoRestartQueue() {
        val pref = context.getSharedPreferences("m06_three_photo_restart", Context.MODE_PRIVATE)
        val photos = (0..2).map { index ->
            Uri.parse(requireNotNull(pref.getString("uri_" + index, null)) {
                "M06-A stage not persisted for index " + index
            })
        }
        val ids = photos.map { it.toString() }
        val dao = AppDatabase.get(context).dao()
        fun readExif(uri: Uri): String? =
            requireNotNull(resolver.openInputStream(uri)).use { source ->
                ExifInterface(source).getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
            }
        try {
            // An independent adb script has observed PID disappearance and
            // launched a new production MainActivity before this invocation.
            val pending = photos.map { uri ->
                requireNotNull(dao.pendingFor(uri.toString())) {
                    "OS process restart lost a pending photo: " + uri
                }
            }
            assertEquals("Only one pending decision per synthetic URI",
                3, dao.allPending().count { it.photoUri in ids })
            photos.forEachIndexed { i, photo ->
                val meta = metadata(photo)
                assertEquals(origin, meta.path)
                assertEquals(pref.getString("name_" + i, null), meta.name)
                assertEquals(pref.getLong("size_" + i, -1), meta.size)
                assertEquals(pref.getLong("modified_" + i, -1), meta.modifiedMs ?: -1L)
                assertEquals(pref.getString("hash_" + i, null), hash(photo))
                assertEquals(pref.getString("date_" + i, null), readExif(photo))
            }
            // Explicitly select only two app-owned photos for this operation.
            val result = MediaOperations(context, dao).executeAfterConsent(
                pending.take(2), false
            )
            assertEquals("Two-photo move failed: " + result.lastError, 2, result.completed)
            assertEquals(2, result.total)
            assertEquals(setOf(ids[2]),
                dao.allPending().filter { it.photoUri in ids }.map { it.photoUri }.toSet())
            photos.forEachIndexed { i, photo ->
                val meta = metadata(photo)
                assertEquals(if (i < 2) destination else origin, meta.path)
                assertEquals(pref.getString("name_" + i, null), meta.name)
                assertEquals(pref.getLong("size_" + i, -1), meta.size)
                assertEquals(pref.getLong("modified_" + i, -1), meta.modifiedMs ?: -1L)
                assertEquals(pref.getString("hash_" + i, null), hash(photo))
                assertEquals(pref.getString("date_" + i, null), readExif(photo))
            }
            println("M06_THREE_PHOTO_RESTART_VERIFIED 2 moved 1 pending bytes EXIF")
        } finally {
            dao.removePending(ids)
            photos.forEach { uri -> runCatching { resolver.delete(uri, null, null) } }
            pref.edit().clear().commit()
        }
    }

    @Test fun externalRenameBeforeExecutionIsRejectedWithoutChangingLocation() = runBlocking {
        val uri = create("m06_rename_${System.nanoTime()}.jpg")
        val original = decision(uri)
        db.dao().savePending(original)
        val newName = "m06_externally_renamed_${System.nanoTime()}.jpg"
        assertEquals(1, resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, newName)
        }, null, null))
        val result = MediaOperations(context, db.dao()).executeAfterConsent(listOf(original), false)
        assertEquals(0, result.completed)
        assertTrue(result.lastError.orEmpty().contains("renamed"))
        assertEquals(origin, metadata(uri).path)
        assertEquals(newName, metadata(uri).name)
        assertEquals("failed", db.dao().pendingFor(uri.toString())?.operationState)
    }

    @Test fun externalRenameAtDurableBoundaryRejectsMoveWithoutChangingSourceBytes() = runBlocking {
        val uri = create("audit_boundary_rename_${System.nanoTime()}.jpg")
        val entry = decision(uri)
        val originalHash = hash(uri)
        val newName = "audit_boundary_renamed_${System.nanoTime()}.jpg"
        db.dao().savePending(entry)
        var reached = false
        val ops = MediaOperations(context, db.dao(), beforeProviderUpdate = {
            reached = true
            check(resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, newName)
            }, null, null) == 1)
        })
        val result = ops.executeAfterConsent(listOf(entry), false)
        assertTrue(reached)
        assertEquals(0, result.completed)
        assertTrue(result.lastError.orEmpty().contains("metadata changed"))
        assertEquals(origin, metadata(uri).path)
        assertEquals(newName, metadata(uri).name)
        assertEquals(originalHash, hash(uri))
        val pending = requireNotNull(db.dao().pendingFor(uri.toString()))
        assertEquals("failed", pending.operationState)
        assertNull(pending.expectedName)
        assertNull(pending.expectedSha256)
        ops.reconcileInterrupted()
        assertNotNull(db.dao().pendingFor(uri.toString()))
    }

    @Test fun newlyOccupiedDestinationAtDurableBoundaryPreservesBothImagesAndAllowsRetry() = runBlocking {
        val name = "audit_boundary_collision_${System.nanoTime()}.jpg"
        val uri = create(name)
        val entry = decision(uri)
        val originalHash = hash(uri)
        db.dao().savePending(entry)
        var occupant: Uri? = null
        val ops = MediaOperations(context, db.dao(), beforeProviderUpdate = {
            occupant = create(name, destination, Color.RED)
        })
        val result = ops.executeAfterConsent(listOf(entry), false)
        val existing = requireNotNull(occupant)
        val existingHash = hash(existing)
        assertEquals(0, result.completed)
        assertTrue(result.lastError.orEmpty().contains("became occupied"))
        assertEquals(origin, metadata(uri).path)
        assertEquals(name, metadata(uri).name)
        assertEquals(originalHash, hash(uri))
        assertEquals(destination, metadata(existing).path)
        assertEquals(name, metadata(existing).name)
        val pending = requireNotNull(db.dao().pendingFor(uri.toString()))
        assertEquals("failed", pending.operationState)
        assertNull(pending.expectedName)
        assertNull(pending.expectedSha256)
        // Reconfirm an unchanged source; collision naming now sees the occupant.
        val retry = MediaOperations(context, db.dao()).executeAfterConsent(listOf(pending), false)
        assertEquals("Retry failed: " + retry.lastError, 1, retry.completed)
        assertEquals(destination, metadata(uri).path)
        assertNotEquals(name, metadata(uri).name)
        assertEquals(originalHash, hash(uri))
        assertEquals(name, metadata(existing).name)
        assertEquals(existingHash, hash(existing))
        assertNull(db.dao().pendingFor(uri.toString()))
    }

    @Test fun externallyMovedSourceIsRejectedWithoutDamagingOtherImages() = runBlocking {
        val photo = create("m06_external_move_${System.nanoTime()}.jpg")
        val existing = create("m06_protected_${System.nanoTime()}.jpg", destination, Color.RED)
        val originalHash = hash(photo)
        val protectedHash = hash(existing)
        val queued = decision(photo)
        db.dao().savePending(queued)

        val externalPath = "Pictures/SwipePhotoCleanerM06External/"
        assertEquals(1, resolver.update(photo, ContentValues().apply {
            put(MediaStore.MediaColumns.RELATIVE_PATH, externalPath)
        }, null, null))
        assertEquals(externalPath, metadata(photo).path)

        val result = MediaOperations(context, db.dao())
            .executeAfterConsent(listOf(queued), false)
        assertEquals(0, result.completed)
        assertEquals(1, result.total)
        assertTrue("An externally moved source must fail closed",
            result.lastError.orEmpty().contains("moved externally"))
        assertEquals("failed", db.dao().pendingFor(photo.toString())?.operationState)
        assertEquals(externalPath, metadata(photo).path)
        assertEquals(originalHash, hash(photo))
        assertEquals(destination, metadata(existing).path)
        assertEquals(protectedHash, hash(existing))
    }

    @Test fun externallyDeletedSourceRemainsUnresolvedWithoutMovingOtherFiles() = runBlocking {
        val photo = create("m06_external_delete_${System.nanoTime()}.jpg")
        val existing = create("m06_untouched_${System.nanoTime()}.jpg", destination, Color.RED)
        val protectedHash = hash(existing)
        val queued = decision(photo)
        db.dao().savePending(queued)

        // Only delete this disposable test-owned JPEG to emulate removal
        // outside the app. Production operations never delete media.
        assertEquals(1, resolver.delete(photo, null, null))
        val result = MediaOperations(context, db.dao())
            .executeAfterConsent(listOf(queued), false)
        assertEquals(0, result.completed)
        assertEquals(1, result.total)
        assertNotNull("Missing source must be reported, not silently completed",
            result.lastError)
        val retained = requireNotNull(db.dao().pendingFor(photo.toString()))
        assertEquals("failed", retained.operationState)
        assertNotNull(retained.errorMessage)
        assertEquals(destination, metadata(existing).path)
        assertEquals(protectedHash, hash(existing))
    }

    @Test fun systemTrashedSyntheticPhotoCanBeRestoredWithBytesUnchanged() = runBlocking {
        val photo = create("m06_trash_restore_${System.nanoTime()}.jpg")
        val originalHash = hash(photo)
        val originalMeta = metadata(photo)
        val queued = decision(photo).copy(target = "trash", destinationPath = null)
        db.dao().savePending(queued)

        val toTrash = MediaStore.createTrashRequest(resolver, listOf(photo), true).intentSender
        assertEquals(Activity.RESULT_OK, confirmSystemDialog(toTrash, approve = true))
        assertTrue(isTrashed(photo))
        val result = MediaOperations(context, db.dao())
            .executeAfterConsent(listOf(queued), true)
        assertEquals("System trash result: ${result.lastError}", 1, result.completed)
        assertNull(db.dao().pendingFor(photo.toString()))

        val restore = MediaStore.createTrashRequest(resolver, listOf(photo), false).intentSender
        assertEquals(Activity.RESULT_OK, confirmSystemDialog(restore, approve = true))
        assertFalse("Photo must be restored from Android's system trash", isTrashed(photo))
        assertEquals(originalMeta.path, metadata(photo).path)
        assertEquals(originalHash, hash(photo))
    }

    /** Two-phase CI-only synthetic recovery test. Force-stop is issued by
     * adb OUTSIDE instrumentation, after durable in-flight journal staging.
     * This does not claim to kill inside the MediaStore.update() syscall.
     */
    private suspend fun stageForceStopJournal() {
        val pref = context.getSharedPreferences("m06_force_stop_synthetic", Context.MODE_PRIVATE)
        assertFalse("Stale force-stop fixture", pref.contains("moved"))
        val token = System.nanoTime()
        val moved = create("m06_kill_moved_$token.jpg")
        val still = create("m06_kill_still_$token.jpg", shade = Color.GREEN)
        val unsafe = create("m06_kill_unsafe_$token.jpg", shade = Color.RED)
        val uris = listOf(moved, still, unsafe)
        val hashes = uris.associateWith(::hash)
        val dao = AppDatabase.get(context).dao()
        uris.forEach { uri ->
            val entry = decision(uri)
            dao.savePending(entry.copy(operationState = "in_flight",
                expectedName = entry.originalName,
                expectedSha256 = hashes.getValue(uri)))
        }
        assertEquals(1, resolver.update(moved, ContentValues().apply {
            put(MediaStore.MediaColumns.RELATIVE_PATH, destination)
        }, null, null))
        val altered = "m06_kill_altered_$token.jpg"
        assertEquals(1, resolver.update(unsafe, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, altered)
        }, null, null))
        assertTrue("Failed to persist fixture IDs before force-stop", pref.edit()
            .putString("moved", moved.toString())
            .putString("still", still.toString())
            .putString("unsafe", unsafe.toString())
            .putString("movedHash", hashes.getValue(moved))
            .putString("stillHash", hashes.getValue(still))
            .putString("unsafeHash", hashes.getValue(unsafe))
            .putString("altered", altered).commit())
        // The next Android instrumentation invocation must own cleanup.
        fixtures.removeAll(uris)
        // Instrumentation may terminate the app process upon completion.
        // The external shell deliberately restarts MainActivity with gallery
        // access revoked before checking/killing its PID, so the app does not
        // reconcile the staged in-flight journal prematurely.
        println("M06_FORCESTOP_STAGE_READY")
    }

    private suspend fun verifyForceStopJournal() {
        val pref = context.getSharedPreferences("m06_force_stop_synthetic", Context.MODE_PRIVATE)
        val moved = Uri.parse(requireNotNull(pref.getString("moved", null)))
        val still = Uri.parse(requireNotNull(pref.getString("still", null)))
        val unsafe = Uri.parse(requireNotNull(pref.getString("unsafe", null)))
        val movedHash = requireNotNull(pref.getString("movedHash", null))
        val stillHash = requireNotNull(pref.getString("stillHash", null))
        val unsafeHash = requireNotNull(pref.getString("unsafeHash", null))
        val altered = requireNotNull(pref.getString("altered", null))
        val dao = AppDatabase.get(context).dao()
        val ids = listOf(moved, still, unsafe).map { it.toString() }
        var recoveryActivity: ActivityScenario<MainActivity>? = null
        try {
            // CI has already confirmed a live target PID, force-stopped it,
            // confirmed PID gone, then launched actual MainActivity anew.
            // am instrument may replace the process launched by adb. In that
            // case recovery in the old ViewModel can stop partway through its
            // durable per-row work. Launch the actual Activity in this observing
            // process too; never call the reconciliation function from the test.
            println("M06_FORCESTOP_VERIFY_PROCESS pid=${android.os.Process.myPid()}")
            recoveryActivity = ActivityScenario.launch(MainActivity::class.java)
            val deadline = SystemClock.uptimeMillis() + 60_000L
            while (SystemClock.uptimeMillis() < deadline) {
                val retry = dao.pendingFor(still.toString())
                val unsafeRow = dao.pendingFor(unsafe.toString())
                if (dao.pendingFor(moved.toString()) == null &&
                    retry?.operationState == "pending" &&
                    unsafeRow?.operationState == "in_flight" &&
                    !unsafeRow.errorMessage.isNullOrEmpty()) break
                SystemClock.sleep(150)
            }
            assertNull("Verified moved row must clear only once",
                dao.pendingFor(moved.toString()))
            val retry = requireNotNull(dao.pendingFor(still.toString()))
            assertEquals("Unchanged source must be retryable", "pending", retry.operationState)
            assertTrue("Retry must require reconfirmation",
                retry.errorMessage.orEmpty().contains("Reconfirm"))
            val blocked = requireNotNull(dao.pendingFor(unsafe.toString()))
            assertEquals("Externally changed source must stay unverified",
                "in_flight", blocked.operationState)
            assertTrue("Unsafe item must report a reason after production startup; " +
                "state=${blocked.operationState}, reason=${blocked.errorMessage}, " +
                "observedName=${metadata(unsafe).name}, expectedName=$altered",
                !blocked.errorMessage.isNullOrEmpty())
            assertEquals("No duplicate or silent queue loss", 2,
                dao.allPending().count { it.photoUri in ids })
            assertEquals(destination, metadata(moved).path)
            assertEquals(origin, metadata(still).path)
            assertEquals(origin, metadata(unsafe).path)
            assertEquals(altered, metadata(unsafe).name)
            assertEquals(movedHash, hash(moved))
            assertEquals(stillHash, hash(still))
            assertEquals(unsafeHash, hash(unsafe))
            println("M06_FORCESTOP_RECOVERY_PASS")
        } finally {
            runCatching { recoveryActivity?.close() }
            dao.removePending(ids)
            listOf(moved, still, unsafe).forEach { uri ->
                runCatching { resolver.delete(uri, null, null) }
            }
            pref.edit().clear().commit()
        }
    }

    /**
     * External Android 35 CI phase pair around the durable-before-provider
     * boundary of actual MediaOperations.moveOne. A test-only hook pauses
     * after the in-flight journal is saved but before resolver.update().
     * This is NOT a kill inside the MediaStore provider syscall.
     */
    private fun beforeProviderPrefs() =
        context.getSharedPreferences("m06_before_provider_kill", Context.MODE_PRIVATE)

    private suspend fun stageKillBeforeProviderUpdate() {
        val pref = beforeProviderPrefs()
        assertFalse("Stale M06-E pre-provider synthetic fixture", pref.contains("uri"))
        val uri = create("m06_pre_provider_" + System.nanoTime() + ".jpg")
        val meta = metadata(uri)
        val digest = hash(uri)
        val dao = AppDatabase.get(context).dao()
        val entry = decision(uri)
        dao.savePending(entry)
        dao.saveBatchReceipt(BatchReceipt(batchId = "pre-provider:$uri", isTrash = false, total = 1))
        assertTrue("Cannot persist interrupted-operation fixture", pref.edit()
            .putString("uri", uri.toString())
            .putString("name", meta.name)
            .putString("path", meta.path)
            .putString("sha256", digest)
            .putLong("size", meta.size)
            .putLong("modifiedMs", meta.modifiedMs ?: -1L).commit())
        // Cleanup belongs to a separate post-kill instrumentation invocation.
        fixtures.remove(uri)
        val operations = MediaOperations(context, dao, beforeProviderUpdate = {
            // This callback only runs after MediaOperations has persisted the
            // in-flight row with the expected filename and SHA-256.
            Log.i("M06_PRE_PROVIDER", "M06_PRE_PROVIDER_DURABLE_BOUNDARY_READY")
            SystemClock.sleep(70_000L)
            error("External adb did not terminate the stage process")
        })
        operations.executeAfterConsent(listOf(entry), false)
        fail("The stage must be terminated by external adb before provider update")
    }

    private suspend fun verifyKillBeforeProviderUpdate() {
        val pref = beforeProviderPrefs()
        val uri = Uri.parse(requireNotNull(pref.getString("uri", null)) {
            "No staged synthetic photo from the pre-provider process"
        })
        val dao = AppDatabase.get(context).dao()
        try {
            val deadline = SystemClock.uptimeMillis() + 25_000L
            var pending = dao.pendingFor(uri.toString())
            while (SystemClock.uptimeMillis() < deadline &&
                (pending?.operationState != "pending" ||
                    pending.errorMessage.orEmpty().contains("Reconfirm").not())) {
                SystemClock.sleep(150)
                pending = dao.pendingFor(uri.toString())
            }
            val receipt = requireNotNull(dao.lastBatchReceipt())
            assertEquals("pre-provider:$uri", receipt.batchId)
            assertEquals("interrupted", receipt.status)
            assertEquals(0, receipt.verified)
            val row = requireNotNull(pending) {
                "After OS restart the interrupted decision must remain durable"
            }
            assertEquals("Unchanged original source should be retryable", "pending",
                row.operationState)
            assertTrue("Fresh permission confirmation required after process death",
                row.errorMessage.orEmpty().contains("Reconfirm"))
            assertNull("Reconciled row must not retain stale expected filename",
                row.expectedName)
            assertNull("Reconciled row must not retain stale expected hash",
                row.expectedSha256)
            val meta = metadata(uri)
            assertEquals(pref.getString("path", null), meta.path)
            assertEquals(pref.getString("name", null), meta.name)
            assertEquals(pref.getLong("size", -1L), meta.size)
            assertEquals(pref.getLong("modifiedMs", -1L), meta.modifiedMs ?: -1L)
            assertEquals(pref.getString("sha256", null), hash(uri))
            assertEquals("No silent loss or duplicate pending decisions", 1,
                dao.allPending().count { it.photoUri == uri.toString() })

            // A genuine new Android approval (not the previous interrupted
            // callback) is required to attempt the move after reconciliation.
            val sender = MediaStore.createWriteRequest(
                resolver, listOf(uri)
            ).intentSender
            assertEquals(Activity.RESULT_OK, confirmSystemDialog(sender, approve = true))
            val result = MediaOperations(context, dao).executeAfterConsent(listOf(row), false)
            assertEquals("Freshly approved retry failed: " + result.lastError,
                1, result.completed)
            assertEquals(1, result.total)
            assertNull(result.lastError)
            assertNull("Retry must remove exactly the completed decision",
                dao.pendingFor(uri.toString()))
            assertEquals(destination, metadata(uri).path)
            assertEquals(pref.getString("name", null), metadata(uri).name)
            assertEquals(pref.getString("sha256", null), hash(uri))
            assertEquals(0, dao.allPending().count { it.photoUri == uri.toString() })
            println("M06_PRE_PROVIDER_KILL_RECOVERY_PASS original safe, fresh consent, one move")
        } finally {
            dao.removePending(listOf(uri.toString()))
            dao.clearBatchReceipt("pre-provider:$uri")
            runCatching { resolver.delete(uri, null, null) }
            pref.edit().clear().commit()
        }
    }

    @Test fun interruptedMoveIsReconciledUsingActualProviderAndSha256() = runBlocking {
        when (InstrumentationRegistry.getArguments().getString("m06_pre_provider_phase")) {
            "stage" -> {
                stageKillBeforeProviderUpdate()
                return@runBlocking
            }
            "verify" -> {
                verifyKillBeforeProviderUpdate()
                return@runBlocking
            }
        }
        when (InstrumentationRegistry.getArguments().getString("m06_force_stop_phase")) {
            "stage" -> {
                stageForceStopJournal()
                return@runBlocking
            }
            "verify" -> {
                verifyForceStopJournal()
                return@runBlocking
            }
        }
        val uri = create("m06_restart_${System.nanoTime()}.jpg")
        val entry = decision(uri)
        val expectedHash = hash(uri)
        val changed = resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.RELATIVE_PATH, destination)
        }, null, null)
        assertEquals(1, changed)
        db.dao().savePending(entry.copy(
            operationState = "in_flight", expectedName = entry.originalName,
            expectedSha256 = expectedHash
        ))
        MediaOperations(context, db.dao()).reconcileInterrupted()
        assertNull("Verified completed move should be reconciled", db.dao().pendingFor(uri.toString()))
        assertEquals(destination, metadata(uri).path)
        assertEquals(expectedHash, hash(uri))
    }

    /** Home has a scrollable storage header and potentially many pair cards.
     * Search real visible controls from either direction; never click a clipped
     * stale offscreen node or assume all queued folders fit on one screen. */
    /** Pair fields can be clipped independently as IME/insets change.
     * Always resolve the exact tagged control in the current scroll viewport. */
    private fun pairEditorControl(device: UiDevice, selector: BySelector, label: String): UiObject2 =
        try {
            findVisibleListNode(device, "pairEditorForm", selector, label) { foregroundSnapshot(device) }
        } catch (failure: Exception) {
            runCatching { captureVisualEvidence("pair-editor-fields-diagnostic") }
            throw failure
        } catch (failure: AssertionError) {
            runCatching { captureVisualEvidence("pair-editor-fields-diagnostic") }
            throw failure
        }

    private fun findHomeNode(device: UiDevice, selector: BySelector, label: String): UiObject2 {
        return findVisibleListNode(device, "homeList", selector, label) { foregroundSnapshot(device) }
    }

    /**
     * Home's asynchronous storage summary and batch receipt can change list
     * geometry. Do not tap a node whose location is still shifting, or a
     * generic route title that happens to exist in more than one screen.
     */
    private fun awaitStableHomeControl(device: UiDevice, selector: BySelector, label: String): UiObject2 {
        if (device.wait(Until.gone(By.res("storageScanning")), 20_000) != true)
            fail("Storage summary did not settle before locating $label")
        findHomeNode(device, selector, label)
        val deadline = SystemClock.uptimeMillis() + 20_000
        var last: Rect? = null
        var stableSince = 0L
        while (SystemClock.uptimeMillis() < deadline) {
            try {
                val viewport = device.findObject(By.res("homeList"))?.visibleBounds
                val candidate = device.findObject(selector)
                val bounds = candidate?.visibleBounds
                if (viewport != null && candidate != null && bounds != null &&
                    bounds.width() > 0 && bounds.height() > 0 &&
                    viewport.contains(bounds.centerX(), bounds.centerY()) &&
                    !device.hasObject(By.res("storageScanning"))) {
                    val now = SystemClock.uptimeMillis()
                    if (bounds != last) {
                        last = Rect(bounds)
                        stableSince = now
                    } else if (now - stableSince >= 600L) {
                        return candidate
                    }
                } else {
                    last = null
                }
            } catch (_: StaleObjectException) {
                last = null
            }
            SystemClock.sleep(200)
        }
        throw AssertionError("Home control did not settle: $label; " + foregroundSnapshot(device))
    }

    private fun foregroundSnapshot(device: UiDevice): String {
        // Diagnostic collection is best-effort: a disappearing accessibility
        // node must never replace the original assertion or abort a real wait.
        fun texts(clazz: String): List<String> = try {
            device.findObjects(By.clazz(clazz)).take(16).map { node ->
                try { node.text.orEmpty() }
                catch (_: StaleObjectException) { "<node changed>" }
            }
        } catch (_: StaleObjectException) { listOf("<tree changed>") }
        val buttons = texts("android.widget.Button")
        val labels = texts("android.widget.TextView")
        val foreground = try { device.currentPackageName }
            catch (_: StaleObjectException) { "<window changed>" }
        return "foreground=$foreground; buttons=$buttons; labels=$labels"
    }

    private fun confirmSystemDialog(sender: IntentSender, approve: Boolean, evidence: String? = null,
        allowImmediateResult: Boolean = false): Int {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        ConsentProbeActivity.results.clear()
        // launch(Class) can resolve against the separate .test APK package under
        // instrumentation, leaving the host unresolvable. Pin the debug app's
        // component instead; it is declared non-exported only in debug.
        val probeIntent = Intent(context, ConsentProbeActivity::class.java)
        val scenario = ActivityScenario.launch<ConsentProbeActivity>(probeIntent)
        try {
            scenario.onActivity { activity -> activity.ask(sender) }
            val desired = if (approve) "button1" else "button2"
            if (allowImmediateResult) {
                require(approve && evidence == null)
                val deadline = SystemClock.uptimeMillis() + 20_000
                while (SystemClock.uptimeMillis() < deadline) {
                    ConsentProbeActivity.results.poll()?.let {
                        Log.i("SPC_CONSENT_STATE", "SPC_SPECIAL_MEDIA_RESULT_WITHOUT_OBSERVED_SHEET")
                        return it
                    }
                    val actual = device.findObject(By.res("android", desired))
                        ?: device.findObject(By.text("Allow"))
                    if (actual != null && device.currentPackageName != context.packageName && actual.isEnabled) {
                        actual.click()
                        Log.i("SPC_CONSENT_STATE", "SPC_SPECIAL_MEDIA_ACTUAL_SHEET_APPROVED")
                        return requireNotNull(ConsentProbeActivity.results.poll(18, TimeUnit.SECONDS)) {
                            "No Android result after special-access system approval; " + foregroundSnapshot(device)
                        }
                    }
                    SystemClock.sleep(100)
                }
                throw AssertionError("Neither actual Android result nor consent sheet observed; " + foregroundSnapshot(device))
            }
            val button = device.wait(Until.findObject(By.res("android", desired)), 12_000)
                ?: device.wait(Until.findObject(By.text(if (approve) "Allow" else "Cancel")), 4_000)
                ?: device.wait(Until.findObject(By.text(if (approve) "Move to trash" else "Don't allow")), 4_000)
                ?: throw AssertionError(
                    "Android consent dialog missing expected " +
                    (if (approve) "positive" else "negative") +
                    " action; " + foregroundSnapshot(device)
                )
            if (evidence != null) {
                captureVisualEvidence(evidence)
                // Capture must not authorize the operation or replace its actual UI action.
                assertTrue("System consent action no longer visible after capture", button.isEnabled)
            }
            button.click()
            // UiAutomator may report a click before Android's modal has consumed
            // its touch. If that exact action is still visibly available after
            // a short grace period, retry the tap on the *same dialog only*.
            // Never launch a second consent request or synthesize an approval.
            ConsentProbeActivity.results.poll(2, TimeUnit.SECONDS)?.let { return it }
            val stillVisible = device.findObject(By.res("android", desired))
                ?: device.findObject(By.text(if (approve) "Allow" else "Cancel"))
                ?: device.findObject(By.text(if (approve) "Move to trash" else "Don't allow"))
            if (stillVisible != null) {
                println("M06_CONSENT_DIALOG_STILL_VISIBLE retrying same action once")
                stillVisible.click()
            }
            return requireNotNull(ConsentProbeActivity.results.poll(18, TimeUnit.SECONDS)) {
                "Android did not deliver system-consent Activity result after " +
                    (if (approve) "approval" else "cancellation") +
                    "; dialogStillVisible=${device.hasObject(By.res("android", desired))}; " +
                    foregroundSnapshot(device)
            }
        } finally {
            scenario.close()
        }
    }

    private fun isTrashed(uri: Uri): Boolean {
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
        }
        return requireNotNull(resolver.query(
            uri, arrayOf(MediaStore.MediaColumns.IS_TRASHED), args, null
        )).use { cursor ->
            check(cursor.moveToFirst()) { "Synthetic photo disappeared from MediaStore" }
            cursor.getInt(0) == 1
        }
    }

    @Test fun trashPreflightRejectsEntireBatchAfterExternalRenameAndMissingSource() = runBlocking {
        val token = System.nanoTime()
        val valid = create("m09_trash_valid_$token.jpg")
        val stale = create("m09_trash_stale_$token.jpg")
        val rows = listOf(valid, stale).map {
            decision(it).copy(target = "trash", destinationPath = null)
        }
        val dao = AppDatabase.get(context).dao()
        val hashes = listOf(valid, stale).associateWith(::hash)
        try {
            rows.forEach { dao.savePending(it) }
            val renamed = "m09_trash_renamed_$token.jpg"
            assertEquals(1, resolver.update(stale, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, renamed)
            }, null, null))
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                context.packageName, Manifest.permission.READ_MEDIA_IMAGES)
            val vm = OrganizerViewModel(context.applicationContext as android.app.Application)
            val selected = rows.map { it.photoUri }.toSet()
            assertNull(vm.prepareTrashConsent(selected, rows.associate { it.photoUri to it.decisionFingerprint() }))
            assertTrue(vm.message.value.orEmpty().contains("renamed"))
            rows.forEach { assertEquals(it, dao.pendingFor(it.photoUri)) }
            listOf(valid, stale).forEach {
                assertFalse(isTrashed(it))
                assertEquals(hashes.getValue(it), hash(it))
            }
            assertEquals(renamed, metadata(stale).name)
            assertEquals(1, resolver.delete(stale, null, null))
            assertNull(vm.prepareTrashConsent(selected, rows.associate { it.photoUri to it.decisionFingerprint() }))
            assertTrue(vm.message.value.orEmpty().contains("remain pending"))
            rows.forEach { assertEquals(it, dao.pendingFor(it.photoUri)) }
            assertFalse(isTrashed(valid))
            assertEquals(hashes.getValue(valid), hash(valid))
            val request = requireNotNull(vm.prepareTrashConsent(setOf(valid.toString()), mapOf(rows.first().photoUri to rows.first().decisionFingerprint())))
            assertEquals(Activity.RESULT_CANCELED, confirmSystemDialog(request.intentSender, approve = false))
            assertFalse(isTrashed(valid))
            assertEquals(rows.first(), dao.pendingFor(valid.toString()))
        } finally {
            dao.removePending(rows.map { it.photoUri })
        }
    }

    @Test fun cancelledSystemTrashConsentKeepsPhotoAndQueueUntouched() = runBlocking {
        val uri = create("m06_cancel_trash_${System.nanoTime()}.jpg")
        val item = decision(uri).copy(target = "trash", destinationPath = null)
        db.dao().savePending(item)
        val before = bytes(uri)
        val sender = MediaStore.createTrashRequest(resolver, listOf(uri), true).intentSender
        assertEquals(Activity.RESULT_CANCELED, confirmSystemDialog(sender, approve = false))
        assertFalse(isTrashed(uri))
        assertArrayEquals(before, bytes(uri))
        assertEquals(item, db.dao().pendingFor(uri.toString()))
        println("M06_SYSTEM_TRASH_CANCEL verified")
    }

    @Test fun approvedSystemTrashConsentUsesSystemTrashNotPermanentDeletion() = runBlocking {
        val uri = create("m06_approve_trash_${System.nanoTime()}.jpg")
        val item = decision(uri).copy(target = "trash", destinationPath = null)
        db.dao().savePending(item)
        val sender = MediaStore.createTrashRequest(resolver, listOf(uri), true).intentSender
        assertEquals(Activity.RESULT_OK, confirmSystemDialog(sender, approve = true))
        assertTrue("Android must mark the image as trashed", isTrashed(uri))
        val initialReceipt = BatchReceipt(batchId = "atomic-trash-" + System.nanoTime(), isTrash = true, total = 1)
        db.dao().saveBatchReceipt(initialReceipt)
        val outcome = MediaOperations(context, db.dao()).executeAfterConsent(listOf(item), true,
            batchReceipt = initialReceipt) { checked, verified ->
            // The verification journal, receipt and history must survive
            // independently of the observer notification callback.
            assertEquals(1, checked)
            assertEquals(1, verified)
            assertNull(db.dao().pendingFor(uri.toString()))
            assertEquals(1, db.dao().lastBatchReceipt()?.processed)
            assertEquals(1, db.dao().lastBatchReceipt()?.verified)
            assertEquals(1, db.dao().operationFor(initialReceipt.batchId)?.verified)
        }
        assertEquals("System trash verification failed: ${outcome.lastError}",
            1, outcome.completed)
        assertNull(db.dao().pendingFor(uri.toString()))
        assertTrue(isTrashed(uri))
        println("M06_SYSTEM_TRASH_APPROVED verified")
    }

    @Test fun approvedSystemWriteConsentAllowsActualMediaProviderMove() = runBlocking {
        val uri = create("m06_approve_write_${System.nanoTime()}.jpg")
        val item = decision(uri)
        db.dao().savePending(item)
        val before = bytes(uri)
        val sender = MediaStore.createWriteRequest(resolver, listOf(uri)).intentSender
        assertEquals(Activity.RESULT_OK, confirmSystemDialog(sender, approve = true))
        val initialReceipt = BatchReceipt(batchId = "atomic-move-" + System.nanoTime(), isTrash = false, total = 1)
        db.dao().saveBatchReceiptWithDestination(initialReceipt, destination)
        val outcome = MediaOperations(context, db.dao()).executeAfterConsent(listOf(item), false,
            batchReceipt = initialReceipt) { checked, verified ->
            // The local completion and history must already be durable at
            // this boundary, even if the foreground observer never returns.
            assertEquals(1, checked)
            assertEquals(1, verified)
            assertNull(db.dao().pendingFor(uri.toString()))
            assertEquals(1, db.dao().lastBatchReceipt()?.processed)
            assertEquals(1, db.dao().lastBatchReceipt()?.verified)
            val history = requireNotNull(db.dao().operationFor(initialReceipt.batchId))
            assertEquals(1, history.verified)
            assertEquals(destination, history.destinationPath)
        }
        assertEquals("Approved write failed: ${outcome.lastError}", 1, outcome.completed)
        assertEquals(destination, metadata(uri).path)
        assertArrayEquals(before, bytes(uri))
        assertNull(db.dao().pendingFor(uri.toString()))
        println("M06_SYSTEM_WRITE_APPROVED verified")
    }

    @Test fun approvedForeignBatchContinuesAfterActivityClosesAndReportsNotification() =
        backgroundBatchContinuesAfterActivityCloses(isTrash = false)

    @Test fun approvedForeignTrashContinuesAfterTaskRemovalAndReportsNotification() =
        backgroundBatchContinuesAfterActivityCloses(isTrash = true)

    /** Observe the real foreground MainActivity's result publication, not
     * the isolated ReviewScreen or an injected ViewModel message. A bounded
     * event window is not a screen reader speech oracle. */
    private fun observeRootBatchFeedback(batchId: String, total: Int, release: () -> Unit) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val prefix = "Completed " + total + " of " + total + " selected. 0 of this batch remain pending."
        var label: String? = null
        var rootPresent = false
        var matches = 0
        var directLive = 0
        var ancestorLive = 0
        var visited = 0
        var capped = false
        var events = 0
        var related = 0
        var liveSource = 0
        var unavailable = 0
        try {
            automation.executeAndWaitForEvent(Runnable {
                release()
                val deadline = SystemClock.uptimeMillis() + 60_000
                do {
                    val result = MediaBatchRuntime.result.value?.takeIf { it.id == batchId }
                    if (result != null) {
                        assertTrue("Actual operation must succeed: " + result.message, result.success)
                        assertTrue("Actual receipt feedback must state verified outcome", result.message.startsWith(prefix))
                        label = result.message
                        val root = freshNativeRoot(automation)
                        matches = 0; directLive = 0; ancestorLive = 0; visited = 0; capped = false
                        fun visit(node: AccessibilityNodeInfo, inherited: Boolean) {
                            if (++visited > 3000) { capped = true; return }
                            val live = node.liveRegion != android.view.View.ACCESSIBILITY_LIVE_REGION_NONE
                            if (node.isVisibleToUser && (node.text?.toString() == label ||
                                    node.contentDescription?.toString() == label)) {
                                matches++
                                if (live) directLive++
                                if (inherited) ancestorLive++
                            }
                            for (i in 0 until node.childCount) {
                                if (capped) break
                                val child = node.getChild(i) ?: continue
                                try { visit(child, inherited || live) } finally { child.recycle() }
                            }
                        }
                        rootPresent = root?.packageName?.toString() == context.packageName
                        if (root != null) try { if (rootPresent) visit(root, false) } finally { root.recycle() }
                        if (matches > 0) break
                    }
                    SystemClock.sleep(80)
                } while (SystemClock.uptimeMillis() < deadline)
            }, { event ->
                if (event.packageName?.toString() == context.packageName) {
                    events++
                    var match = label != null && (event.text.any { it?.toString() == label } ||
                        event.contentDescription?.toString() == label)
                    val source = runCatching { event.source }.getOrNull()
                    if (source == null) unavailable++ else try {
                        match = match || (label != null && (source.text?.toString() == label ||
                            source.contentDescription?.toString() == label))
                        if (match && source.liveRegion != android.view.View.ACCESSIBILITY_LIVE_REGION_NONE)
                            liveSource++
                    } finally { source.recycle() }
                    if (match) related++
                }
                events >= 256
            }, 1800L).recycle()
        } catch (_: java.util.concurrent.TimeoutException) {
            // Expected when the bounded event window has fewer than 256 events.
            // Zero related events remains an observation, never a speech PASS.
        }
        Log.i("SPC_AUDIT_A11Y", "AUDIT_ROOT_STATUS_OBSERVED root=" + rootPresent +
            " matches=" + matches + " direct_live=" + directLive + " ancestor_live=" + ancestorLive +
            " visited=" + visited + " tree_capped=" + capped + " events=" + events +
            " label_events=" + related + " live_source_events=" + liveSource +
            " source_unavailable=" + unavailable + " event_capped=" + (events >= 256))
        assertTrue("Production MainActivity root must be observed", rootPresent)
        assertFalse("Production status tree must not be capped", capped)
        assertEquals("Exactly one visible actual terminal feedback label", 1, matches)
    }

    private fun backgroundBatchContinuesAfterActivityCloses(isTrash: Boolean) = runBlocking<Unit> {
        val auditTimeout = InstrumentationRegistry.getArguments().getString("spc_audit_fgs_timeout") == "true"
        val auditRootStatus = InstrumentationRegistry.getArguments().getString("spc_audit_root_status") == "true"
        check(!auditRootStatus || (!auditTimeout && !isTrash))
        if (auditTimeout) {
            check(!isTrash && android.os.Build.VERSION.SDK_INT >= 35)
        }
        val token = System.nanoTime()
        val target = "Pictures/BackgroundBatch$token/"
        val owner = Uri.parse("content://com.marios.swipephotocleaner.m06fixture")
        val photos = (1..20).map {
            Uri.parse(requireNotNull(requireNotNull(resolver.call(owner, "create", null, null)).getString("uri")))
        }
        val ids = photos.map { it.toString() }.toSet()
        val originals = photos.associateWith(::hash)
        val originalMetadata = if (auditTimeout) photos.associateWith(::metadata) else emptyMap()
        val dao = AppDatabase.get(context).dao()
        val originalReceipt = dao.lastBatchReceipt()
        val oldReceipt = originalReceipt?.batchId
        val pair = FolderPair(leftPath = "Pictures/BackgroundOther$token/", rightPath = target)
        val pairId = if (isTrash) null else dao.savePair(pair)
        val progressLabel = if (isTrash) "background-trash-progress" else "background-operation-progress"
        val resultLabel = if (isTrash) "background-trash-result" else "background-operation-result"
        val progressTitle = if (isTrash) "Verifying photo trash" else "Moving photos"
        val progressText = if (isTrash) "0% checked · 0/${photos.size} trashed"
            else "0/${photos.size} checked"
        val resultTitle = if (isTrash) "Photo trash completed" else "Photo operation completed"
        val resultText = if (isTrash) "${photos.size}/${photos.size} trashed · 0 failed checks"
            else "${photos.size} of ${photos.size} verified"
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        var receiptId: String? = null
        var scenario: ActivityScenario<MainActivity>? = null
        try {
            photos.forEach { photo ->
                val actualOwner = requireNotNull(resolver.query(photo,
                    arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME), null, null, null)).use {
                    check(it.moveToFirst())
                    it.getString(0)
                }
                assertEquals("com.marios.swipephotocleaner.m06fixture", actualOwner)
                dao.savePending(if (isTrash) decision(photo).copy(target = "trash", destinationPath = null)
                    else decision(photo, target))
            }
            val staged = if (auditTimeout) dao.allPending().filter { it.photoUri in ids }.toSet() else emptySet()
            val activity = ActivityScenario.launch(MainActivity::class.java)
            scenario = activity
            awaitStableHomeControl(device, if (isTrash) By.res("homePendingTrash") else By.res("folderPreview:$target"),
                "Background batch destination").click()
            requireNotNull(device.wait(Until.findObject(By.text("Select")), 12_000)).click()
            requireNotNull(device.wait(Until.findObject(By.desc("Select all")), 12_000)).click()
            if (auditRootStatus) {
                val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
                var received = false
                var type = 0
                try {
                    val event = automation.executeAndWaitForEvent(Runnable {
                        clickReviewExecute(device, isTrash = false, count = photos.size)
                    }, { e -> e.packageName?.toString() == context.packageName &&
                        (e.eventType == android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                            e.eventType == android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) }, 8000L)
                    received = true
                    type = event.eventType
                    event.recycle()
                } catch (_: java.util.concurrent.TimeoutException) {
                    // The actual confirmation must still exist; do not replay input.
                }
                Log.i("SPC_AUDIT_A11Y", "AUDIT_ROOT_STATUS_CONTROL received=" + received + " type=" + type)
            } else clickReviewExecute(device, isTrash = isTrash, count = photos.size)
            requireNotNull(device.wait(Until.findObject(By.text("Continue")), 12_000)).click()
            val approve = device.wait(Until.findObject(By.res("android", "button1")), 12_000)
                ?: requireNotNull(device.wait(Until.findObject(By.text(if (isTrash) "Move to trash" else "Allow")), 8_000))
            val notifications = requireNotNull(context.getSystemService(android.app.NotificationManager::class.java))
            notifications.cancel(MediaBatchService.NOTIFICATION)
            notifications.createNotificationChannel(android.app.NotificationChannel(
                MediaBatchService.CHANNEL, "Photo operations", android.app.NotificationManager.IMPORTANCE_LOW))
            // Seed an ordinary prior result, not a successful outcome oracle.
            // Verify that the actual new accepted service removes it.
            val previousResult = notifications.activeNotifications.firstOrNull {
                it.id == MediaBatchService.RESULT_NOTIFICATION
            }
            if (previousResult == null) {
                notifications.notify(MediaBatchService.RESULT_NOTIFICATION,
                    androidx.core.app.NotificationCompat.Builder(context, MediaBatchService.CHANNEL)
                        .setSmallIcon(com.marios.swipephotocleaner.R.drawable.ic_launcher_monochrome)
                        .setContentTitle("Previous synthetic result")
                        .setContentText("Previous batch").build())
            }
            val priorDeadline = SystemClock.uptimeMillis() + 5_000
            while (SystemClock.uptimeMillis() < priorDeadline && notifications.activeNotifications.none {
                    it.id == MediaBatchService.RESULT_NOTIFICATION
                }) SystemClock.sleep(100)
            assertTrue("Previous result must actually be present",
                notifications.activeNotifications.any { it.id == MediaBatchService.RESULT_NOTIFICATION })
            // Hold the same queue lock as the service, so the fixture proves
            // actual writes occur after Activity destruction even on a fast runner.
            MediaBatchRuntime.queueLock.lock()
            var lockHeld = true
            try {
                approve.click()
                val startDeadline = SystemClock.uptimeMillis() + 20_000
                while (SystemClock.uptimeMillis() < startDeadline &&
                    (!MediaBatchRuntime.busy.value || notifications.activeNotifications.none {
                        it.id == MediaBatchService.NOTIFICATION
                    } || notifications.activeNotifications.any {
                        it.id == MediaBatchService.RESULT_NOTIFICATION
                    })) SystemClock.sleep(100)
                assertTrue("Service must reserve the exact approved batch", MediaBatchRuntime.busy.value)
                val ongoing = requireNotNull(notifications.activeNotifications.firstOrNull {
                    it.id == MediaBatchService.NOTIFICATION
                })
                assertTrue("No previous result may survive the new progress record",
                    notifications.activeNotifications.none { it.id == MediaBatchService.RESULT_NOTIFICATION })
                if (android.os.Build.VERSION.SDK_INT >= 36) {
                    val nativeStyle = android.app.Notification.Builder
                        .recoverBuilder(context, ongoing.notification).style
                    assertTrue("Android 16+ must receive native ProgressStyle",
                        nativeStyle is android.app.Notification.ProgressStyle)
                    nativeStyle as android.app.Notification.ProgressStyle
                    assertEquals("Progress bar must use the approved batch size", photos.size,
                        nativeStyle.progressSegments.sumOf { it.length })
                    assertEquals(0, nativeStyle.progress)
                    assertTrue("Large ongoing batch must request Live Update eligibility",
                        ongoing.notification.extras.getBoolean(
                            androidx.core.app.NotificationCompat.EXTRA_REQUEST_PROMOTED_ONGOING))
                    // Actual promotion depends on user, system and OEM settings.
                } else {
                    assertEquals("Progress bar must use the actual approved batch size", photos.size,
                        ongoing.notification.extras.getInt(android.app.Notification.EXTRA_PROGRESS_MAX))
                    assertEquals(0, ongoing.notification.extras.getInt(android.app.Notification.EXTRA_PROGRESS))
                }
                if (isTrash) {
                    assertEquals(progressText, ongoing.notification.extras
                        .getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString())
                    // Removing the actual task, rather than only navigating,
                    // exercises stopWithTask=false while the service is reserved.
                    activity.onActivity { it.finishAndRemoveTask() }
                }
                if (auditRootStatus) {
                    val batch = requireNotNull(MediaBatchRuntime.moveStop.value).batchId
                    observeRootBatchFeedback(batch, photos.size) {
                        MediaBatchRuntime.queueLock.unlock()
                        lockHeld = false
                    }
                    val actualReceipt = kotlinx.coroutines.withTimeout(60_000) {
                        dao.observeBatchReceipt().first { rows ->
                            rows.any { it.batchId == batch && it.status != "running" }
                        }.single { it.batchId == batch }
                    }
                    receiptId = actualReceipt.batchId
                    assertEquals("completed", actualReceipt.status)
                    assertEquals(photos.size, actualReceipt.processed)
                    assertEquals(photos.size, actualReceipt.verified)
                    assertFalse(MediaBatchRuntime.busy.value)
                    for (photo in photos) {
                        assertNull(dao.pendingFor(photo.toString()))
                        assertEquals(target, metadata(photo).path)
                        assertEquals(originals.getValue(photo), hash(photo))
                    }
                    Log.i("SPC_AUDIT_A11Y", "AUDIT_ROOT_STATUS_PASS rows=" + photos.size +
                        " exact_receipt=true bytes_unchanged=true runtime_released=true")
                    return@runBlocking
                }
                // The production grant must remain valid after Activity destruction.
                activity.close()
                device.pressHome()
                assertTrue("Operation still reserved after Activity closes", MediaBatchRuntime.busy.value)
                if (auditTimeout) {
                    // Host sets/restores Android's documented dataSync time limit.
                    // Hold the real queue lock until the OS cancels the real service;
                    // no manual onTimeout, stopService, force-stop or media mutation.
                    val batch = requireNotNull(MediaBatchRuntime.moveStop.value).batchId
                    val deadline = SystemClock.uptimeMillis() + 60_000
                    var nextObservation = 0L
                    try {
                        while (MediaBatchRuntime.busy.value && SystemClock.uptimeMillis() < deadline) {
                            val now = SystemClock.uptimeMillis()
                            if (now >= nextObservation) {
                                val state = device.executeShellCommand("am get-uid-state ${android.os.Process.myUid()}").trim()
                                val setting = device.executeShellCommand("dumpsys activity settings")
                                    .lineSequence().firstOrNull { it.trim().startsWith("data_sync_fgs_timeout_duration=") }?.trim()
                                android.util.Log.i("SPC_AUDIT_TIMEOUT", "AUDIT_FGS_WAIT uid_state=$state effective=$setting")
                                nextObservation = now + 10_000
                            }
                            SystemClock.sleep(100)
                        }
                        assertFalse("Android timeout must retire the reserved service", MediaBatchRuntime.busy.value)
                    } catch (failure: Throwable) {
                        // Only failure cleanup: stop before releasing the held
                        // queue lock so the failed timeout probe cannot start writes.
                        // This path always rethrows, never counts as OS timeout.
                        MediaBatchRuntime.requestMoveStop(batch)
                        context.stopService(Intent(context, MediaBatchService::class.java))
                        val cleanupDeadline = SystemClock.uptimeMillis() + 10_000
                        while (MediaBatchRuntime.busy.value && SystemClock.uptimeMillis() < cleanupDeadline)
                            SystemClock.sleep(100)
                        android.util.Log.i("SPC_AUDIT_TIMEOUT", "AUDIT_FGS_FAILED_CLEANUP released=${!MediaBatchRuntime.busy.value}")
                        throw failure
                    }
                    val result = requireNotNull(MediaBatchRuntime.result.value)
                    assertEquals(batch, result.id)
                    assertFalse(result.success)
                    assertTrue(result.message.contains("interrupted", ignoreCase = true))
                    assertNull(MediaBatchRuntime.moveStop.value)
                    val resultDeadline = SystemClock.uptimeMillis() + 10_000
                    while (SystemClock.uptimeMillis() < resultDeadline &&
                        (notifications.activeNotifications.any { it.id == MediaBatchService.NOTIFICATION } ||
                         notifications.activeNotifications.none { it.id == MediaBatchService.RESULT_NOTIFICATION }))
                        SystemClock.sleep(100)
                    assertFalse(notifications.activeNotifications.any { it.id == MediaBatchService.NOTIFICATION })
                    val terminal = requireNotNull(notifications.activeNotifications.firstOrNull {
                        it.id == MediaBatchService.RESULT_NOTIFICATION
                    }).notification
                    assertEquals("Photo operation interrupted", terminal.extras
                        .getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString())
                    assertEquals("0 of ${photos.size} verified · ${photos.size} need review", terminal.extras
                        .getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString())
                    assertEquals(0, terminal.flags and (android.app.Notification.FLAG_ONGOING_EVENT or
                        android.app.Notification.FLAG_FOREGROUND_SERVICE))
                    assertEquals(photos.size, staged.size)
                    assertEquals(staged, dao.allPending().filter { it.photoUri in ids }.toSet())
                    assertEquals(originalReceipt, dao.lastBatchReceipt())
                    for (photo in photos) {
                        assertEquals(originalMetadata.getValue(photo), metadata(photo))
                        assertEquals(originals.getValue(photo), hash(photo))
                        assertFalse(isTrashed(photo))
                    }
                    Log.i("SPC_AUDIT_TIMEOUT", "AUDIT_FGS_PREWRITE_TIMEOUT_PASS rows=${photos.size} verified=0 queue_unchanged=true originals_unchanged=true runtime_released=true receipt_unchanged=true")
                    return@runBlocking
                }
                captureNotificationEvidence(device, progressTitle, progressText, progressLabel)
            } finally {
                if (lockHeld) MediaBatchRuntime.queueLock.unlock()
            }
            val receipt = kotlinx.coroutines.withTimeout(60_000) {
                dao.observeBatchReceipt().first { rows ->
                    rows.any { it.batchId != oldReceipt && it.status != "running" }
                }.single()
            }
            receiptId = receipt.batchId
            assertEquals("completed", receipt.status)
            assertEquals(photos.size, receipt.processed)
            assertEquals(photos.size, receipt.verified)
            val notificationDeadline = SystemClock.uptimeMillis() + 10_000
            var summary = ""
            var progressPresent = true
            while (SystemClock.uptimeMillis() < notificationDeadline) {
                val active = notifications.activeNotifications
                progressPresent = active.any { it.id == MediaBatchService.NOTIFICATION }
                summary = active.firstOrNull { it.id == MediaBatchService.RESULT_NOTIFICATION }
                    ?.notification?.extras?.getCharSequence(android.app.Notification.EXTRA_TEXT).toString()
                if (!MediaBatchRuntime.busy.value && !progressPresent &&
                    summary.contains(resultText)) break
                SystemClock.sleep(100)
            }
            if (progressPresent || !summary.contains(resultText)) {
                val active = notifications.activeNotifications.filter {
                    it.id == MediaBatchService.NOTIFICATION || it.id == MediaBatchService.RESULT_NOTIFICATION
                }.map { "${it.id}: title=${it.notification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)} " +
                    "text=${it.notification.extras.getCharSequence(android.app.Notification.EXTRA_TEXT)} flags=${it.notification.flags}" }
                android.util.Log.i("SPC_BATCH_NOTIFICATION",
                    "stale terminal observation: records=$active busy=${MediaBatchRuntime.busy.value}")
                runCatching { captureVisualEvidence("$resultLabel-diagnostic", awaitIdle = false) }
            }
            assertFalse("Final result must retire the old foreground progress record", progressPresent)
            assertFalse("Approved batch must release the runtime reservation", MediaBatchRuntime.busy.value)
            assertTrue("Final notification must show verified count: $summary",
                summary.contains(resultText))
            val finalNotification = requireNotNull(notifications.activeNotifications
                .firstOrNull { it.id == MediaBatchService.RESULT_NOTIFICATION }).notification
            assertEquals("Final notification must contain the actual completion title",
                resultTitle, finalNotification.extras
                    .getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString())
            assertFalse("Completed batch must stop requesting Live Update",
                finalNotification.extras.getBoolean(
                    androidx.core.app.NotificationCompat.EXTRA_REQUEST_PROMOTED_ONGOING))
            assertEquals("Completed batch must no longer be ongoing/foreground", 0,
                finalNotification.flags and (android.app.Notification.FLAG_ONGOING_EVENT or
                    android.app.Notification.FLAG_FOREGROUND_SERVICE))
            // Keep the shade open across the real ongoing-to-completed transition.
            // Capture the final native row before the potentially lengthy per-file checks.
            captureNotificationEvidence(device, resultTitle, resultText, resultLabel)
            device.executeShellCommand("cmd statusbar collapse")
            photos.forEach {
                assertNull(dao.pendingFor(it.toString()))
                if (isTrash) {
                    assertTrue("A completed trash row must still exist in system trash", isTrashed(it))
                } else {
                    assertEquals(target, metadata(it).path)
                    assertEquals(originals[it], hash(it))
                }
            }
            // The two real native states must not be duplicate launcher frames.
            val notificationFrames = listOf(progressLabel, resultLabel)
                .map { label ->
                    val sha = device.executeShellCommand(
                        "sha256sum /data/local/tmp/SwipePhotoCleanerM07/$label.png"
                    ).trim().substringBefore(' ')
                    assertTrue("Missing notification screenshot hash: $label", sha.matches(Regex("[0-9a-f]{64}")))
                    sha
                }
            assertNotEquals("Running and completed notifications must show distinct frames",
                notificationFrames[0], notificationFrames[1])
            // Successful receipts must remain durable without cluttering an unrelated Home.
            // Verify the exact batch in actual Settings history after reopening, not
            // merely the transient notification or an unrelated completed row.
            assertTrue("Native shade must close before reopening the durable receipt",
                awaitNotificationShade(device, visible = false, timeoutMs = 5_000))
            val reopened = ActivityScenario.launch(MainActivity::class.java)
            try {
                // Settings is a fixed header action, not a child of homeList.
                assertNotNull(device.wait(Until.findObject(By.res("homeList")), 20_000))
                assertTrue("Reopened Home storage must settle",
                    device.wait(Until.gone(By.res("storageScanning")), 20_000))
                awaitNativeAction(device, "homeSettings", "Settings", enabled = true,
                    stableForMs = 300, minTargetDp = 48)
                assertFalse("Completed receipt must not clutter Home",
                    device.hasObject(By.text("Last operation completed")))
                assertEquals(receipt, dao.lastBatchReceipt())
                val history = kotlinx.coroutines.withTimeout(10_000) {
                    dao.observeOperationHistory().first { rows -> rows.any { it.batchId == receipt.batchId } }
                }.single { it.batchId == receipt.batchId }
                assertEquals(receipt.isTrash, history.isTrash)
                assertEquals(if (isTrash) null else target, history.destinationPath)
                assertEquals(receipt.total, history.total)
                assertEquals(receipt.processed, history.processed)
                assertEquals(receipt.verified, history.verified)
                assertEquals(receipt.status, history.status)
                val (settingsX, settingsY) = awaitNativeAction(device, "homeSettings", "Settings",
                    enabled = true, stableForMs = 300, minTargetDp = 48)
                assertTrue(device.click(settingsX, settingsY))
                assertNotNull(device.wait(Until.findObject(By.res("settingsList")), 12_000))
                findVisibleListNode(device, "settingsList", By.text("Operation history"), "Operation history").click()
                requireNotNull(device.wait(Until.findObject(By.res("operationHistoryDialog")), 12_000))
                val row = findVisibleListNode(device, "operationHistoryList",
                    By.res("operationHistory:${receipt.batchId}"), "Exact persisted operation history row") {
                    nativeWindowEvidence("operationHistory")
                }
                assertNotNull(row.findObject(By.text(if (isTrash) "Trash" else target)))
                assertNotNull(row.findObject(By.text("${photos.size}/${photos.size} verified · completed")))
                // The move and trash probes both verify real persisted
                // details. Capture one pair of distinct states on the move lane.
                if (!isTrash) captureVisualEvidence("operation-history-list")
                val detailTag = "operationHistoryDetails:${receipt.batchId}"
                findVisibleListNode(device, "operationHistoryList", By.res(detailTag), "Persisted receipt detail action")
                val (detailsX, detailsY) = awaitNativeAction(device, detailTag, "Show details",
                    enabled = true, stableForMs = 300)
                assertTrue(device.click(detailsX, detailsY))
                findVisibleListNode(device, "operationHistoryList",
                    By.text("${photos.size}/${photos.size} checked"), "Exact checked count")
                assertFalse("Fully verified receipt must not show unresolved counts",
                    device.hasObject(By.text("0 without a recorded check; final state not established")))
                if (!isTrash) captureVisualEvidence("operation-history-expanded")
                val (doneX, doneY) = awaitNativeAction(device, "operationHistoryDone", "Done",
                    enabled = true, stableForMs = 300)
                assertTrue(device.click(doneX, doneY))
                assertNotNull(device.wait(Until.findObject(By.res("settingsList")), 12_000))
                dao.clearBatchReceipt(receipt.batchId)
                assertTrue(dao.observeOperationHistory().first().any { it.batchId == receipt.batchId })
            } finally { reopened.close() }
        } finally {
            runCatching { device.executeShellCommand("cmd statusbar collapse") }
            runCatching { scenario?.close() }
            // Wait for an already-approved operation before deleting disposable fixtures.
            val deadline = SystemClock.uptimeMillis() + 60_000
            while (MediaBatchRuntime.busy.value && SystemClock.uptimeMillis() < deadline)
                SystemClock.sleep(100)
            check(!MediaBatchRuntime.busy.value) { "Foreground operation did not stop" }
            dao.removePending(ids.toList())
            pairId?.let { dao.deletePair(pair.copy(id = it)) }
            receiptId?.let { dao.clearBatchReceipt(it) }
            photos.forEach { photo ->
                requireNotNull(resolver.call(owner, "cleanup", photo.toString(), null))
            }
        }
    }

    @Test fun repeatedApprovedWriteResultCannotMoveTheSamePhotoTwice() = runBlocking {
        // A real Android consent happens once. Repeated callbacks at the
        // production ViewModel entry must not repeat the physical move.
        val photo = create("m06_repeat_approved_" + System.nanoTime() + ".jpg")
        val before = metadata(photo)
        val beforeHash = hash(photo)
        val pending = decision(photo)
        val dao = AppDatabase.get(context).dao()
        dao.savePending(pending)
        val visibleActivity = ActivityScenario.launch(MainActivity::class.java)
        try {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_IMAGES)
            val sender = MediaStore.createWriteRequest(resolver, listOf(photo)).intentSender
            assertEquals("Must obtain real Android system approval",
                Activity.RESULT_OK, confirmSystemDialog(sender, approve = true))
            assertEquals(pending, dao.pendingFor(photo.toString()))
            val vm = OrganizerViewModel(context.applicationContext as android.app.Application)
            val selected = setOf(photo.toString())
            vm.executeApproved(selected, isTrash = false, approvedDestination = destination,
                fingerprints = mapOf(pending.photoUri to pending.decisionFingerprint()))
            assertTrue("First callback must lock execution synchronously", vm.working.value)
            vm.executeApproved(selected, isTrash = false, approvedDestination = destination,
                fingerprints = mapOf(pending.photoUri to pending.decisionFingerprint()))

            val deadline = SystemClock.uptimeMillis() + 20_000L
            while (SystemClock.uptimeMillis() < deadline &&
                (vm.working.value || dao.pendingFor(photo.toString()) != null)) {
                SystemClock.sleep(120)
            }
            assertFalse("Execution must finish", vm.working.value)
            assertNull("Only approved Room decision should be removed",
                dao.pendingFor(photo.toString()))
            assertEquals("Actual MediaStore path must change once",
                destination, metadata(photo).path)
            assertEquals("Image bytes must remain unchanged", beforeHash, hash(photo))
            assertEquals("No spurious collision suffix should be generated",
                before.name, metadata(photo).name)
            kotlinx.coroutines.withTimeout(5_000) {
                vm.successMessage.first { it.orEmpty().contains("Completed 1 of 1") }
            }

            kotlinx.coroutines.withTimeout(8_000) { vm.successMessage.first { it == null } }
            assertEquals("completed", dao.lastBatchReceipt()?.status)

            // A late, third callback with the same old approval cannot
            // resurrect or execute a decision already removed by the first.
            vm.executeApproved(selected, isTrash = false, approvedDestination = destination,
                fingerprints = mapOf(pending.photoUri to pending.decisionFingerprint()))
            val lateDeadline = SystemClock.uptimeMillis() + 15_000L
            while (SystemClock.uptimeMillis() < lateDeadline && vm.working.value) {
                SystemClock.sleep(100)
            }
            assertFalse("Late callback must finish safely", vm.working.value)
            kotlinx.coroutines.withTimeout(5_000) {
                vm.message.first { it.orEmpty().contains("Pending selection changed during Android confirmation") }
            }
            assertNull("Late consent must not recreate a pending decision",
                dao.pendingFor(photo.toString()))
            assertEquals(destination, metadata(photo).path)
            assertEquals(before.name, metadata(photo).name)
            assertEquals(beforeHash, hash(photo))
            assertEquals(0, dao.allPending().count { it.photoUri == photo.toString() })
            println("M06_REPEATED_APPROVAL_UI one real move, duplicate and late callbacks safe")
        } finally {
            visibleActivity.close()
            dao.removePending(listOf(photo.toString()))
            dao.lastBatchReceipt()?.let { dao.clearBatchReceipt(it.batchId) }
        }
    }

    @Test fun sequentialSystemWriteBatchesRejectStaleDestinationWithoutMovingOtherPhotos() =
        runBlocking {
        // Two separate real Android system-write approvals. A changed queue
        // destination after the second dialog must invalidate its old callback.
        // A third queued photo must remain untouched through both batches.
        val token = System.nanoTime()
        val firstPath = "Pictures/M06ConsentBatchFirst$token/"
        val stalePath = "Pictures/M06ConsentBatchStale$token/"
        val updatedPath = "Pictures/M06ConsentBatchUpdated$token/"
        val firstPhoto = create("m06_batch_first_$token.jpg", shade = Color.RED)
        val secondPhoto = create("m06_batch_second_$token.jpg", shade = Color.GREEN)
        val untouchedPhoto = create("m06_batch_untouched_$token.jpg", shade = Color.BLUE)
        val firstOriginal = metadata(firstPhoto)
        val secondOriginal = metadata(secondPhoto)
        val untouchedOriginal = metadata(untouchedPhoto)
        val hashes = listOf(firstPhoto, secondPhoto, untouchedPhoto).associateWith(::hash)
        val firstEntry = decision(firstPhoto, firstPath)
        val secondEntry = decision(secondPhoto, stalePath)
        val untouchedEntry = decision(untouchedPhoto, updatedPath)
        val dao = AppDatabase.get(context).dao()
        val selectionFirst = setOf(firstPhoto.toString())
        val selectionSecond = setOf(secondPhoto.toString())
        val ids = listOf(firstPhoto, secondPhoto, untouchedPhoto).map { it.toString() }
        fun awaitIdle(vm: OrganizerViewModel) {
            val deadline = SystemClock.uptimeMillis() + 20_000L
            while (vm.working.value && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(120)
            }
            assertFalse("Consent batch did not finish", vm.working.value)
        }
        val visibleActivity = ActivityScenario.launch(MainActivity::class.java)
        try {
            dao.savePending(firstEntry)
            dao.savePending(secondEntry)
            dao.savePending(untouchedEntry)
            assertEquals("All three decisions must exist before approval", 3,
                dao.allPending().count { it.photoUri in ids })

            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_IMAGES)
            val vm = OrganizerViewModel(context.applicationContext as android.app.Application)

            val firstSender = MediaStore.createWriteRequest(
                resolver, listOf(firstPhoto)
            ).intentSender
            assertEquals("First actual Android write approval missing",
                Activity.RESULT_OK, confirmSystemDialog(firstSender, approve = true))
            vm.executeApproved(selectionFirst, isTrash = false, approvedDestination = firstPath,
                fingerprints = mapOf(firstEntry.photoUri to firstEntry.decisionFingerprint()))
            assertTrue("First batch must lock before background execution", vm.working.value)
            awaitIdle(vm)
            assertNull("Only first queued row should be removed",
                dao.pendingFor(firstPhoto.toString()))
            assertEquals(firstPath, metadata(firstPhoto).path)
            assertEquals(firstOriginal.name, metadata(firstPhoto).name)
            assertEquals(hashes.getValue(firstPhoto), hash(firstPhoto))
            assertEquals(secondEntry, dao.pendingFor(secondPhoto.toString()))
            assertEquals(untouchedEntry, dao.pendingFor(untouchedPhoto.toString()))
            assertEquals(secondOriginal, metadata(secondPhoto))
            assertEquals(untouchedOriginal, metadata(untouchedPhoto))

            val staleSender = MediaStore.createWriteRequest(
                resolver, listOf(secondPhoto)
            ).intentSender
            assertEquals("Second actual Android write approval missing",
                Activity.RESULT_OK, confirmSystemDialog(staleSender, approve = true))
            val updatedEntry = secondEntry.copy(destinationPath = updatedPath)
            dao.savePending(updatedEntry)
            // Android's URI approval alone is insufficient: the earlier
            // user-facing destination confirmation no longer matches Room.
            vm.executeApproved(selectionSecond, isTrash = false, approvedDestination = stalePath,
                fingerprints = mapOf(secondEntry.photoUri to secondEntry.decisionFingerprint()))
            assertTrue("Stale callback must be processed as a rejection", vm.working.value)
            awaitIdle(vm)
            kotlinx.coroutines.withTimeout(5_000) {
                vm.message.first { it.orEmpty().contains("Pending selection changed during Android confirmation") }
            }
            assertEquals(updatedEntry, dao.pendingFor(secondPhoto.toString()))
            assertEquals(secondOriginal, metadata(secondPhoto))
            assertEquals(hashes.getValue(secondPhoto), hash(secondPhoto))
            assertEquals(untouchedEntry, dao.pendingFor(untouchedPhoto.toString()))

            // Require a new distinct Android system consent before accepting
            // the changed destination; no approval is silently carried over.
            val freshSender = MediaStore.createWriteRequest(
                resolver, listOf(secondPhoto)
            ).intentSender
            assertEquals("Fresh Android approval after retarget missing",
                Activity.RESULT_OK, confirmSystemDialog(freshSender, approve = true))
            vm.executeApproved(selectionSecond, isTrash = false, approvedDestination = updatedPath,
                fingerprints = mapOf(updatedEntry.photoUri to updatedEntry.decisionFingerprint()))
            assertTrue("Second batch must lock before background execution", vm.working.value)
            awaitIdle(vm)
            assertNull(dao.pendingFor(secondPhoto.toString()))
            assertEquals(updatedPath, metadata(secondPhoto).path)
            assertEquals(secondOriginal.name, metadata(secondPhoto).name)
            assertEquals(hashes.getValue(secondPhoto), hash(secondPhoto))

            // Replaying first batch's old callback cannot repeat a move.
            vm.executeApproved(selectionFirst, isTrash = false, approvedDestination = firstPath,
                fingerprints = mapOf(firstEntry.photoUri to firstEntry.decisionFingerprint()))
            awaitIdle(vm)
            assertNull(dao.pendingFor(firstPhoto.toString()))
            assertEquals(firstPath, metadata(firstPhoto).path)
            assertEquals(firstOriginal.name, metadata(firstPhoto).name)
            assertEquals(hashes.getValue(firstPhoto), hash(firstPhoto))
            assertEquals("Unselected photo remains pending at its original location",
                untouchedEntry, dao.pendingFor(untouchedPhoto.toString()))
            assertEquals(untouchedOriginal, metadata(untouchedPhoto))
            assertEquals(hashes.getValue(untouchedPhoto), hash(untouchedPhoto))
            assertEquals("Only the untouched row should remain", setOf(untouchedPhoto.toString()),
                dao.allPending().filter { it.photoUri in ids }.map { it.photoUri }.toSet())
            println("M06_SEQUENTIAL_CONSENT retarget rejects stale callback; 2 moved, 1 pending")
        } finally {
            visibleActivity.close()
            dao.removePending(ids)
            dao.lastBatchReceipt()?.let { dao.clearBatchReceipt(it.batchId) }
        }
    }

    @Test fun realProviderPartialBatchKeepsStalePhotoPending() = runBlocking {
        val valid = create("m06_valid_${System.nanoTime()}.jpg")
        val changed = create("m06_stale_${System.nanoTime()}.jpg")
        val one = decision(valid)
        val two = decision(changed)
        db.dao().savePending(one)
        db.dao().savePending(two)
        val altered = "m06_changed_${System.nanoTime()}.jpg"
        assertEquals(1, resolver.update(changed, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, altered)
        }, null, null))
        val partialReceipt = BatchReceipt(batchId = "atomic-partial-move-" + System.nanoTime(),
            isTrash = false, total = 2)
        db.dao().saveBatchReceiptWithDestination(partialReceipt, destination)
        val outcome = MediaOperations(context, db.dao())
            .executeAfterConsent(listOf(one, two), false, batchReceipt = partialReceipt) { checked, verified ->
                assertEquals(1, verified)
                val durable = requireNotNull(db.dao().lastBatchReceipt())
                assertEquals(partialReceipt.batchId, durable.batchId)
                assertEquals(checked, durable.processed)
                assertEquals(verified, durable.verified)
                val history = requireNotNull(db.dao().operationFor(partialReceipt.batchId))
                assertEquals(checked, history.processed)
                assertEquals(verified, history.verified)
                assertEquals(destination, history.destinationPath)
                assertNull(db.dao().pendingFor(valid.toString()))
                if (checked == 2) assertEquals("failed", db.dao().pendingFor(changed.toString())?.operationState)
            }
        assertEquals(1, outcome.completed)
        assertEquals(2, outcome.total)
        assertNull(db.dao().pendingFor(valid.toString()))
        assertEquals("failed", db.dao().pendingFor(changed.toString())?.operationState)
        assertEquals(destination, metadata(valid).path)
        assertEquals(origin, metadata(changed).path)
        assertEquals(altered, metadata(changed).name)

        // Real app-controlled moves: stop only before another row begins,
        // never by cancelling a coroutine or guessing the provider outcome.
        val firstStop = create("m06_stop_first_${System.nanoTime()}.jpg")
        val secondStop = create("m06_stop_next_${System.nanoTime()}.jpg")
        val firstEntry = decision(firstStop)
        val secondEntry = decision(secondStop)
        val firstBytes = bytes(firstStop)
        val secondBytes = bytes(secondStop)
        val secondMetadata = metadata(secondStop)
        db.dao().savePending(firstEntry)
        db.dao().savePending(secondEntry)
        var stop = false
        var checks = 0
        val stopped = MediaOperations(context, db.dao()).executeAfterConsent(
            listOf(firstEntry, secondEntry), false, stopBeforeNextMove = { stop }) { checked, verified ->
            checks++
            assertEquals(1, checked)
            assertEquals(1, verified)
            assertNull(db.dao().pendingFor(firstStop.toString()))
            stop = true
        }
        assertTrue(stopped.stopped)
        assertEquals(1, stopped.completed)
        assertEquals(2, stopped.total)
        assertEquals(1, checks)
        assertEquals(destination, metadata(firstStop).path)
        assertArrayEquals(firstBytes, bytes(firstStop))
        assertEquals(secondEntry, db.dao().pendingFor(secondStop.toString()))
        assertEquals(secondMetadata, metadata(secondStop))
        assertArrayEquals(secondBytes, bytes(secondStop))
        val beforeFirst = MediaOperations(context, db.dao()).executeAfterConsent(
            listOf(secondEntry), false, stopBeforeNextMove = { true }) { _, _ -> fail("Stopped row was entered") }
        assertTrue(beforeFirst.stopped)
        assertEquals(0, beforeFirst.completed)
        assertEquals(secondEntry, db.dao().pendingFor(secondStop.toString()))
        assertEquals(secondMetadata, metadata(secondStop))
        assertArrayEquals(secondBytes, bytes(secondStop))
        println("M06_PARTIAL_REAL_PROVIDER verified")
    }

    @Test fun cancelledSystemWriteConsentLeavesOriginalLocationAndDecision() = runBlocking {
        val uri = create("m06_cancel_write_${System.nanoTime()}.jpg")
        val item = decision(uri)
        db.dao().savePending(item)
        val original = bytes(uri)
        val sender = MediaStore.createWriteRequest(resolver, listOf(uri)).intentSender
        assertEquals(Activity.RESULT_CANCELED, confirmSystemDialog(sender, approve = false))
        assertEquals(origin, metadata(uri).path)
        assertArrayEquals(original, bytes(uri))
        assertEquals(item, db.dao().pendingFor(uri.toString()))
        println("M06_SYSTEM_WRITE_CANCEL verified")
    }


    /**
     * Native notification evidence must show the actual SystemUI row. UiDevice
     * can report success before the shade is visible; a launcher capture is
     * not evidence of an operation notification.
     */
    private fun captureNotificationEvidence(
        device: UiDevice, title: String, summary: String, label: String
    ) {
        // RemoteViews may expose either the app or SystemUI package. The
        // Activity is closed; require both the unique title and the actual
        // batch count in the visible shade, not merely a successful open call.
        fun visibleText(value: String): Boolean = listOf(By.textContains(value),
            By.descContains(value)).any { selector ->
            device.findObjects(selector).any { node ->
                val bounds = node.visibleBounds
                bounds.width() > 0 && bounds.height() > 0 &&
                    bounds.centerY() > device.displayHeight / 10
            }
        }
        fun visibleNotification(): Boolean = try {
            visibleText(title) && visibleText(summary)
        } catch (_: StaleObjectException) { false }
        fun awaitNotification(timeoutMs: Long): Boolean {
            val deadline = SystemClock.uptimeMillis() + timeoutMs
            do {
                if (visibleNotification()) return true
                SystemClock.sleep(200)
            } while (SystemClock.uptimeMillis() < deadline)
            return false
        }
        fun expandedQuickSettings(): Boolean = try {
            // This control is only exposed in the full Quick Settings panel,
            // not by the collapsed notification shade on the API-37 runner.
            device.hasObject(By.descContains("Edit order of Quick Settings")) ||
                device.hasObject(By.textContains("Edit order of Quick Settings"))
        } catch (_: StaleObjectException) { false }
        fun awaitRowInShade(): Boolean {
            // Wait for the actual target row, not generic SystemUI content.
            // Never send a second expansion gesture during a slow animation.
            if (awaitNotification(12_000)) return true
            if (expandedQuickSettings()) {
                // The prior diagnostic showed *full* Quick Settings. Back
                // may return to notifications or close the panel; observe it.
                device.pressBack()
                if (awaitNotification(6_000)) return true
            }
            // Completion can migrate into the Silent section. Scroll only
            // a genuine SystemUI notification stack, never Quick Settings/Home.
            if (!expandedQuickSettings()) {
                repeat(2) {
                    val scroller = device.findObject(By.res("com.android.systemui",
                        "notification_stack_scroller").scrollable(true))
                    if (scroller != null) {
                        try { scroller.scroll(Direction.DOWN, 0.5f) }
                        catch (_: StaleObjectException) { /* hierarchy changed; recheck row */ }
                        if (awaitNotification(3_000)) return true
                    }
                }
            }
            return false
        }
        fun collapseShade() {
            device.executeShellCommand("cmd statusbar collapse")
            assertTrue("Native panel did not close before opening notifications",
                awaitNotificationShade(device, visible = false, timeoutMs = 8_000))
            // Allow the panel animation to finish on a loaded emulator;
            // do not use this delay instead of the actual hierarchy check.
            SystemClock.sleep(700)
        }
        fun shadeSnapshot(): String = runCatching {
            val nodes = device.findObjects(By.pkg("com.android.systemui"))
                .mapNotNull { node -> (node.text ?: node.contentDescription)?.takeIf { it.isNotBlank() } }
                .distinct().take(40).joinToString(" | ").take(1200)
            "foreground=${device.currentPackageName}; SystemUI=$nodes"
        }.getOrDefault("SystemUI hierarchy unavailable")
        try {
            // Preserve a genuine open shade across the update. If it is
            // closed, make one native accessibility open request and wait.
            // A second attempt uses the shell action only after real collapse.
            if (!visibleNotification()) {
                if (!notificationShadeVisible(device)) {
                    collapseShade()
                    device.openNotification()
                }
                if (!awaitRowInShade()) {
                    collapseShade()
                    device.executeShellCommand("cmd statusbar expand-notifications")
                    if (!awaitRowInShade()) fail("Notification shade missing actual row: $title / $summary; " +
                        shadeSnapshot())
                }
            }
            assertTrue("Native notification row is not visible in the pane: ${shadeSnapshot()}",
                visibleNotification())
            // Never accept a blank/launcher/stale progress frame. If a row
            // moves while capturing, fail and preserve a separate diagnostic.
            captureVisualEvidence(label, awaitIdle = false)
            assertTrue("SystemUI notification disappeared while capturing $label: ${shadeSnapshot()}",
                visibleNotification())
        } catch (failure: AssertionError) {
            runCatching { captureVisualEvidence("$label-diagnostic", awaitIdle = false) }
            // A failed capture must not survive as a required success frame.
            runCatching { device.executeShellCommand("rm -f /data/local/tmp/SwipePhotoCleanerM07/$label.png") }
            throw failure
        }
        // Leave the actual shade open across the operation transition. The
        // owning test is responsible for closing it, including on failure.
    }

    private fun notificationShadeVisible(device: UiDevice): Boolean = try {
        device.findObjects(By.res("com.android.systemui", "notification_stack_scroller"))
            .any { it.visibleBounds.height() > device.displayHeight / 5 } ||
            device.findObjects(By.pkg("com.android.systemui")).any { node ->
                val bounds = node.visibleBounds
                !((node.text ?: node.contentDescription).isNullOrBlank()) &&
                    bounds.width() > 0 && bounds.height() > 0 &&
                    bounds.centerY() in (device.displayHeight / 8)..(device.displayHeight * 9 / 10)
            }
    } catch (_: StaleObjectException) { false }

    private fun awaitNotificationShade(device: UiDevice, visible: Boolean, timeoutMs: Long): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        // A single transient hierarchy read cannot demonstrate a completed
        // animation. Require two matching samples 200ms apart.
        var matches = 0
        do {
            matches = if (notificationShadeVisible(device) == visible) matches + 1 else 0
            if (matches >= 2) return true
            SystemClock.sleep(200)
        } while (SystemClock.uptimeMillis() < deadline)
        return false
    }

    /**
     * Capture real Compose surfaces while instrumented synthetic fixtures exist.
     * Write PNGs to shell-only /data/local/tmp, NOT public Download: gallery
     * MediaStore could index evidence screenshots as user-sortable images.
     * Files survive the test package's uninstall and are read via adb only.
     */
    private fun captureVisualEvidence(label: String, awaitIdle: Boolean = true) {
        require(label.matches(Regex("[a-z-]+")))
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        if (awaitIdle) device.waitForIdle()
        SystemClock.sleep(500)
        val directory = "/data/local/tmp/SwipePhotoCleanerM07"
        device.executeShellCommand("mkdir -p $directory")
        device.executeShellCommand("screencap -p $directory/$label.png")
        val listing = device.executeShellCommand("ls -l $directory/$label.png")
        assertTrue("Unable to persist real Android screen $label: $listing",
            listing.contains("$label.png"))
    }

    /**
     * Pixel-backed validation: accessibility alone can report a Sort or Preview
     * route while an old emulator composition remains visible in screencap.
     * The disposable fixture is solid blue, so the display center must decode
     * as blue rather than a stale confirmation dialog or blank frame.
     */
    private fun assertBlueSyntheticPhotoVisible(label: String) {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val imageFile = File(context.cacheDir, "m06-verified-$label.png")
        try {
            device.waitForIdle()
            assertTrue("Could not capture $label screenshot",
                device.takeScreenshot(imageFile))
            val image = requireNotNull(BitmapFactory.decodeFile(imageFile.absolutePath)) {
                "Could not decode $label screenshot"
            }
            try {
                val pixel = image.getPixel(image.width / 2, image.height / 2)
                assertTrue(
                    "$label center pixel does not show synthetic blue photo: " +
                        "rgb=(${Color.red(pixel)},${Color.green(pixel)},${Color.blue(pixel)})",
                    Color.blue(pixel) >= 175 &&
                        Color.red(pixel) <= 85 && Color.green(pixel) <= 85
                )
            } finally {
                image.recycle()
            }
        } finally {
            imageFile.delete()
        }
    }

    /**
     * A Compose Photo accessibility node can precede bitmap frame delivery
     * during navigation back into Sort. Await the actual synthetic-blue pixels,
     * fail closed after a bounded interval and include foreground diagnostics.
     * This is not a blind sleep and does not accept a permanently dark frame.
     */
    private fun awaitBlueSyntheticPhotoVisible(label: String, timeoutMs: Long = 12_000L) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        var lastFailure: AssertionError? = null
        do {
            try {
                assertBlueSyntheticPhotoVisible(label)
                return
            } catch (failure: AssertionError) {
                lastFailure = failure
                if (SystemClock.uptimeMillis() >= deadline) break
                SystemClock.sleep(250)
            }
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError(
            "Timed out waiting for actual blue synthetic photo frame ($label): " +
                (lastFailure?.message ?: "unknown pixel error") + "; " +
                foregroundSnapshot(UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())),
            lastFailure
        )
    }

    private data class DragTitlePixels(
        val bounds: Rect?, val whiteSamples: Int, val centerWhiteSamples: Int, val edgeWhiteSamples: Int
    )

    /**
     * Real compositor pixels, not a possibly culled virtual Text child.
     * Synthetic fixtures have saturated red/green/blue and a dark letterbox;
     * only the title is near-white inside the upper stationary photo viewport.
     */
    private fun dragTitlePixels(stage: Rect): DragTitlePixels? {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val captured = automation.takeScreenshot() ?: return null
        try {
            val image = if (captured.config == Bitmap.Config.HARDWARE)
                captured.copy(Bitmap.Config.ARGB_8888, false) ?: return null else captured
            try {
                assertTrue("Invalid stationary photo stage: $stage",
                    stage.width() > 0 && stage.height() > 0 &&
                        stage.left >= 0 && stage.top >= 0 &&
                        stage.right <= image.width && stage.bottom <= image.height)
                val centerLeft = stage.left + (stage.width() * 0.22f).toInt()
                val centerRight = stage.left + (stage.width() * 0.78f).toInt()
                val y0 = stage.top + (stage.height() * 0.02f).toInt()
                val y1 = stage.top + (stage.height() * 0.28f).toInt()
                fun white(x: Int, y: Int): Boolean {
                    val pixel = image.getPixel(x, y)
                    return Color.red(pixel) >= 225 && Color.green(pixel) >= 225 && Color.blue(pixel) >= 225
                }
                var minX = stage.right; var maxX = stage.left
                var minY = y1; var maxY = y0
                var count = 0; var center = 0
                for (y in y0 until y1 step 3) {
                    for (x in stage.left until stage.right step 3) {
                        if (white(x, y)) {
                            count++
                            if (x in centerLeft until centerRight) center++
                            minX = minOf(minX, x); maxX = maxOf(maxX, x)
                            minY = minOf(minY, y); maxY = maxOf(maxY, y)
                        }
                    }
                }
                val edgeWidth = (stage.width() * 0.025f).toInt().coerceAtLeast(1)
                var edge = 0
                for (y in y0 until y1 step 3) {
                    for (dx in 0 until edgeWidth step 2) {
                        if (white(stage.left + dx, y)) edge++
                        if (white(stage.right - 1 - dx, y)) edge++
                    }
                }
                return DragTitlePixels(
                    if (count > 0) Rect(minX, minY, maxX + 1, maxY + 1) else null,
                    count, center, edge
                )
            } finally { if (image !== captured) image.recycle() }
        } finally { captured.recycle() }
    }

    /** Observe an exact live card/choice and the actual visible glyph bounds.
     * A transformed Text may be omitted from Android's accessibility subtree
     * despite visible pixels (CI #181 Keep frame). The stationary viewport
     * exposes the SAME owner-checked name used to draw the title. Require
     * exact state plus real pixels; if the leaf is exported, it must agree. */
    private fun awaitHeldSwipeTitle(uri: Uri, label: String, stage: Rect,
                                    requireCenter: Boolean = false): Rect {
        val cardTag = "sortPhoto:$uri"
        val choiceTag = "sortChoice:$uri"
        val deadline = SystemClock.uptimeMillis() + 8_000L
        var diagnostic = ""
        do {
            val nodes = freshNativeNodes(setOf(cardTag, choiceTag))
            val card = nodes[cardTag]
            val leaf = nodes[choiceTag]
            val pixels = dragTitlePixels(stage)
            val bounds = pixels?.bounds
            diagnostic = "card=$card; leaf=$leaf; pixels=$pixels"
            if (card != null && card.stateDescription == "Dragging: $label" && card.bounds == stage &&
                (leaf == null || (leaf.text == label &&
                    stage.contains(leaf.bounds.centerX(), leaf.bounds.centerY()))) &&
                pixels != null && bounds != null && stage.contains(bounds) &&
                pixels.whiteSamples >= 20 && pixels.edgeWhiteSamples <= 4 &&
                (!requireCenter || pixels.centerWhiteSamples >= 20)) return bounds
            SystemClock.sleep(120)
        } while (SystemClock.uptimeMillis() < deadline)
        runCatching { captureVisualEvidence("sort-held-choice-diagnostic", awaitIdle = false) }
        throw AssertionError("Missing or clipped exact moving title $label: $diagnostic; " +
            foregroundSnapshot(UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())))
    }

    /** A neutral drag or fully returned card has neither an active choice
     * state nor any visible title. Do not equate an omitted leaf with absence. */
    private fun awaitNeutralSwipeTitle(uri: Uri, stage: Rect, state: String) {
        val cardTag = "sortPhoto:$uri"
        val choiceTag = "sortChoice:$uri"
        val deadline = SystemClock.uptimeMillis() + 8_000L
        var diagnostic = ""
        do {
            val nodes = freshNativeNodes(setOf(cardTag, choiceTag))
            val card = nodes[cardTag]
            val pixels = dragTitlePixels(stage)
            diagnostic = "card=$card; leaf=${nodes[choiceTag]}; pixels=$pixels"
            if (card != null && card.stateDescription == state && card.bounds == stage &&
                nodes[choiceTag] == null && pixels != null && pixels.whiteSamples <= 4) return
            SystemClock.sleep(120)
        } while (SystemClock.uptimeMillis() < deadline)
        runCatching { captureVisualEvidence("sort-held-choice-diagnostic", awaitIdle = false) }
        throw AssertionError("Stale swipe title at $state: $diagnostic")
    }

    /** Real native state and pixels for the exact source before a new pointer.
     * Undo and loading can replace the accessibility subtree; do not hold a
     * cached card or infer readiness from the header/remaining count. */
    private fun awaitReadySwipeStage(uri: Uri, label: String): Rect {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val tag = "sortPhoto:$uri"
        device.waitForIdle(1_000)
        awaitBlueSyntheticPhotoVisible(label)
        val deadline = SystemClock.uptimeMillis() + 15_000L
        var previous: NativeNodeSnapshot? = null
        var stable = 0
        var diagnostic = "No exact photo node"
        do {
            val card = freshNativeNodes(setOf(tag))[tag]
            diagnostic = "expected=$tag observed=$card"
            if (card != null && card.stateDescription == "Ready to swipe" && card.enabled &&
                card.bounds.left >= 0 && card.bounds.top >= 0 &&
                card.bounds.right <= device.displayWidth && card.bounds.bottom <= device.displayHeight) {
                stable = if (card == previous) stable + 1 else 1
                if (stable >= 2) return card.bounds
            } else stable = 0
            previous = card
            SystemClock.sleep(150)
        } while (SystemClock.uptimeMillis() < deadline)
        runCatching { captureVisualEvidence("sort-ready-stage-diagnostic", awaitIdle = false) }
        throw AssertionError("Exact source not ready ($label): $diagnostic; " +
            nativeWindowEvidence("sortPhoto:", "sortChoice:") + "; " + foregroundSnapshot(device))
    }

    @Test fun realSortHorizontalDragShowsDestinationAndCancelDoesNotQueue() = runBlocking {
        val uri = create("m07_drag_${System.nanoTime()}.jpg")
        val originalHash = hash(uri)
        val dao = AppDatabase.get(context).dao()
        val pair = FolderPair(
            leftPath = "Pictures/M07DragLeft/",
            rightPath = "Pictures/M07DragRight multiword destination/",
            showLeftSource = false,
            showRightSource = false
        )
        val pairId = dao.savePair(pair)
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_IMAGES)
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                assertNotNull("Drag pair missing in actual Home",
                    findHomeNode(device, By.res("folderPreview:${pair.leftPath}"), "Expected Home destination"))
                findHomeNode(device, By.res("pairSort:$pairId").enabled(true), "Drag pair sorting entry").click()
                assertNotNull("Synthetic photo not rendered in Sort",
                    device.wait(Until.findObject(By.desc("Photo")), 16_000))
                val photoStage = awaitReadySwipeStage(uri, "drag-rest")
                val leftArrow = requireNotNull(device.wait(Until.findObject(By.res("sortLeftDirection")), 5_000))
                val rightArrow = requireNotNull(device.wait(Until.findObject(By.res("sortRightDirection")), 5_000))
                val leftName = requireNotNull(device.wait(Until.findObject(By.res("sortLeftDestination")), 5_000))
                val rightName = requireNotNull(device.wait(Until.findObject(By.res("sortRightDestination")), 5_000))
                assertEquals("←", leftArrow.text)
                assertEquals("→", rightArrow.text)
                assertEquals("M07DragLeft", leftName.text)
                assertEquals("M07DragRight multiword destination", rightName.text)
                assertTrue(leftArrow.visibleBounds.right <= leftName.visibleBounds.left)
                assertTrue(rightName.visibleBounds.right <= rightArrow.visibleBounds.left)
                assertTrue(leftArrow.visibleBounds.width() > 0 && rightArrow.visibleBounds.width() > 0)

                val width = photoStage.width().toFloat()
                val x = photoStage.exactCenterX()
                val y = photoStage.exactCenterY()
                suspend fun dragAndCancel(right: Boolean) {
                    val downTime = SystemClock.uptimeMillis()
                    fun inject(action: Int, atX: Float) {
                        val event = MotionEvent.obtain(
                            downTime, SystemClock.uptimeMillis(), action, atX, y, 0
                        )
                        try {
                            event.source = InputDevice.SOURCE_TOUCHSCREEN
                            assertTrue("Android rejected injected drag event $action",
                                automation.injectInputEvent(event, true))
                        } finally {
                            event.recycle()
                        }
                    }
                    val sign = if (right) 1f else -1f
                    val label = if (right) "M07DragRight multiword destination" else "M07DragLeft"
                    val capture = if (right) "sort-drag-right" else "sort-drag-left"
                    // The real user interaction is to drag back to the photo's
                    // original position before lifting the finger. Android's
                    // injected ACTION_CANCEL is a different interruption path
                    // and is not substituted for drag-back cancellation here.
                    var pointerDown = false
                    inject(MotionEvent.ACTION_DOWN, x)
                    pointerDown = true
                    try {
                        // Observe the exact associated choice and actual moving
                        // glyphs at two distinct physical held displacements.
                        inject(MotionEvent.ACTION_MOVE, x + sign * width * .09f)
                        for (step in 3..5) {
                            SystemClock.sleep(65)
                            inject(MotionEvent.ACTION_MOVE, x + sign * width * step * .045f)
                        }
                        val first = awaitHeldSwipeTitle(uri, label, photoStage)
                        for (step in 6..7) {
                            SystemClock.sleep(65)
                            inject(MotionEvent.ACTION_MOVE, x + sign * width * step * .045f)
                        }
                        val second = awaitHeldSwipeTitle(uri, label, photoStage, requireCenter = true)
                        val shift = (second.centerX() - first.centerX()) * sign
                        assertTrue("Visible destination must move with card: first=$first second=$second",
                            shift > photoStage.width() * .045f)
                        captureVisualEvidence(capture, awaitIdle = false)
                        for (step in 6 downTo 0) {
                            SystemClock.sleep(65)
                            inject(MotionEvent.ACTION_MOVE, x + sign * width * step * .045f)
                        }
                        if (right) {
                            // Reverse the same still-held gesture across neutral.
                            // The old destination must not label the opposite side.
                            awaitNeutralSwipeTitle(uri, photoStage, "Dragging")
                            for (step in 1..5) {
                                SystemClock.sleep(65)
                                inject(MotionEvent.ACTION_MOVE, x - width * step * .045f)
                            }
                            awaitHeldSwipeTitle(uri, "M07DragLeft", photoStage)
                            for (step in 4 downTo 0) {
                                SystemClock.sleep(65)
                                inject(MotionEvent.ACTION_MOVE, x - width * step * .045f)
                            }
                        }
                        inject(MotionEvent.ACTION_UP, x)
                        pointerDown = false
                    } finally {
                        // Never strand a held pointer if assertions or capture fail.
                        if (pointerDown) inject(MotionEvent.ACTION_CANCEL, x)
                    }
                    SystemClock.sleep(350)
                    awaitNeutralSwipeTitle(uri, photoStage, "Ready to swipe")
                    captureVisualEvidence(if (right) "sort-return-right" else "sort-return-left")
                    assertBlueSyntheticPhotoVisible("drag-return")
                    assertNull("Drag returned to center must not queue a move",
                        dao.pendingFor(uri.toString()))
                    assertEquals(origin, metadata(uri).path)
                    assertEquals(originalHash, hash(uri))
                }
                dragAndCancel(right = true)
                dragAndCancel(right = false)
                assertTrue("Cancelled drag must leave gallery item visible",
                    device.hasObject(By.desc("Photo")))
                println("M07_SORT_DRAG_OVERLAYS moving bounds, reversal and cancelled left/right verified")

                // Convert the same real pair through the editor, keeping its ID.
                // Both physical directions must choose the one exact destination;
                // Undo in between must restore the same source, not create a duplicate.
                requireNotNull(device.wait(Until.findObject(By.desc("Close sorting")), 12_000)).click()
                findHomeNode(device, By.res("pairEdit:$pairId"), "Edit existing sorting setup").click()
                awaitNativeAction(device, "pairEditorSave", "Save pair", enabled = true, stableForMs = 300)
                val rightInput = findVisibleListNode(device, "pairEditorForm",
                    By.res("pairEditorRightPath"), "Right destination field") { foregroundSnapshot(device) }
                rightInput.setText("")
                settleEditorInput(scenario, device)
                assertNotNull(device.wait(Until.findObject(By.res("pairEditorSingleHint")
                    .text("Both swipes move to this folder.")), 8_000))
                // Compose's button label may be on the parent or an associated
                // child. Verify exact visible action, label and stable geometry
                // together rather than searching for a transient detached Text.
                try {
                    awaitNativeAction(device, "pairEditorSave", "Save single", enabled = true, stableForMs = 300)
                    captureVisualEvidence("editor-single")
                    val (saveX, saveY) = awaitNativeAction(device, "pairEditorSave", "Save single", enabled = true)
                    assertTrue("Save single did not receive physical input", device.click(saveX, saveY))
                } catch (failure: AssertionError) {
                    runCatching { captureVisualEvidence("editor-single-diagnostic") }
                    throw failure
                }
                val single = kotlinx.coroutines.withTimeout(12_000) {
                    dao.observePairs().first { rows -> rows.any { it.id == pairId && it.isSingleDestination() } }
                }.single { it.id == pairId }
                assertEquals(pair.leftPath, single.leftPath)
                assertEquals(pair.leftPath, single.rightPath)
                assertEquals(listOf(pair.leftPath), single.destinationPaths())
                findHomeNode(device, By.res("folderPreview:${pair.leftPath}"), "Single destination")
                assertTrue("Former right destination must not be duplicated",
                    device.wait(Until.gone(By.res("folderPreview:${pair.rightPath}")), 8_000) == true)
                findHomeNode(device, By.res("pairSort:$pairId").enabled(true), "Single sorting entry").click()

                suspend fun assignSingle(right: Boolean) {
                    val stage = awaitReadySwipeStage(uri, if (right) "single-right" else "single-left-after-undo")
                    val fromX = stage.left + (stage.width() * (if (right) .30f else .70f)).toInt()
                    val toX = stage.left + (stage.width() * (if (right) .70f else .30f)).toInt()
                    assertTrue(device.swipe(fromX, stage.centerY(), toX, stage.centerY(), 20))
                    val assigned = kotlinx.coroutines.withTimeout(12_000) {
                        dao.observePending().first { rows -> rows.any { it.photoUri == uri.toString() } }
                    }.single { it.photoUri == uri.toString() }
                    assertEquals("Both swipes must queue the same exact path", pair.leftPath, assigned.destinationPath)
                    assertEquals("folder", assigned.target)
                    assertEquals(origin, metadata(uri).path)
                    assertEquals(originalHash, hash(uri))
                }
                assignSingle(right = true)
                requireNotNull(device.wait(Until.findObject(By.desc("Undo").enabled(true)), 12_000)).click()
                kotlinx.coroutines.withTimeout(12_000) {
                    dao.observePending().first { rows -> rows.none { it.photoUri == uri.toString() } }
                }
                assignSingle(right = false)
                requireNotNull(device.wait(Until.findObject(By.desc("Close sorting")), 12_000)).click()
                findHomeNode(device, By.res("folderPreview:${pair.leftPath}"), "Single destination after assignment")
                assertEquals(1, device.findObjects(By.res("folderPreview:${pair.leftPath}")).size)
                assertNotNull(device.wait(Until.findObject(By.res("folderPending:${pair.leftPath}").text("1 pending")), 8_000))
                captureVisualEvidence("home-single")
                findHomeNode(device, By.res("folderPreview:${pair.leftPath}"), "Review single destination").click()
                assertNotNull(device.wait(Until.findObject(By.text("1 pending photo")), 12_000))
                assertEquals(originalHash, hash(uri))
                println("M07_SINGLE_DESTINATION_PASS left+right, Undo, exact queue and original bytes")
            }
        } finally {
            dao.removePending(listOf(uri.toString()))
            dao.deletePair(pair.copy(id = pairId))
        }
    }

    @Test fun nativeAndroidActionCancelDuringHorizontalDragNeverQueues() = runBlocking {
        val uri = create("m06_native_cancel_${System.nanoTime()}.jpg")
        val originalHash = hash(uri)
        val dao = AppDatabase.get(context).dao()
        val pair = FolderPair(
            leftPath = "Pictures/M06NativeCancelLeft/",
            rightPath = "Pictures/M06NativeCancelRight/",
            showLeftSource = false,
            showRightSource = false
        )
        val pairId = dao.savePair(pair)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.grantRuntimePermission(
            context.packageName, Manifest.permission.READ_MEDIA_IMAGES
        )
        val device = UiDevice.getInstance(instrumentation)
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                assertNotNull(
                    "Native-cancel pair did not render on Home",
                    findHomeNode(device, By.res("folderPreview:${pair.leftPath}"), "Expected Home destination")
                )
                findHomeNode(device, By.res("pairSort:$pairId").enabled(true), "Native-cancel sorting entry").click()
                assertNotNull(
                    "Synthetic photo not rendered before ACTION_CANCEL",
                    device.wait(Until.findObject(By.desc("Photo")), 16_000)
                )
                fun inject(action: Int, atX: Float, atY: Float, downTime: Long) {
                    val event = MotionEvent.obtain(
                        downTime, SystemClock.uptimeMillis(), action, atX, atY, 0
                    )
                    try {
                        event.source = InputDevice.SOURCE_TOUCHSCREEN
                        assertTrue(
                            "Android rejected native pointer action=$action",
                            instrumentation.uiAutomation.injectInputEvent(event, true)
                        )
                    } finally {
                        event.recycle()
                    }
                }
                suspend fun interruptedDrag(right: Boolean) {
                    val sign = if (right) 1f else -1f
                    val label = if (right) "M06NativeCancelRight" else "M06NativeCancelLeft"
                    val stage = awaitReadySwipeStage(uri, "native-cancel-$label")
                    val width = stage.width().toFloat()
                    val x = stage.exactCenterX()
                    val y = stage.exactCenterY()
                    val downTime = SystemClock.uptimeMillis()
                    var activePointer = true
                    inject(MotionEvent.ACTION_DOWN, x, y, downTime)
                    try {
                        // Start inside the exact decoded viewport and cross touch
                        // slop promptly (not a fixed screen point or tiny moves).
                        inject(MotionEvent.ACTION_MOVE, x + sign * width * .09f, y, downTime)
                        for (step in 3..5) {
                            SystemClock.sleep(65)
                            inject(MotionEvent.ACTION_MOVE, x + sign * width * step * .045f, y, downTime)
                        }
                        // Same owner-checked semantics AND real glyph pixels as
                        // drag-back, not a possibly culled moving Text leaf.
                        awaitHeldSwipeTitle(uri, label, stage)
                        // No ACTION_UP: interrupt the actual held gesture.
                        inject(MotionEvent.ACTION_CANCEL, x + sign * width * .225f, y, downTime)
                        activePointer = false
                    } finally {
                        if (activePointer) inject(MotionEvent.ACTION_CANCEL, x, y, downTime)
                    }
                    awaitNeutralSwipeTitle(uri, stage, "Ready to swipe")
                    awaitBlueSyntheticPhotoVisible("native-cancel-return")
                    assertTrue("Cancelled photo must remain visible",
                        device.hasObject(By.desc("Photo")))
                    assertNull("ACTION_CANCEL must not queue any folder move",
                        dao.pendingFor(uri.toString()))
                    assertEquals("ACTION_CANCEL changed original folder",
                        origin, metadata(uri).path)
                    assertEquals("ACTION_CANCEL changed image bytes",
                        originalHash, hash(uri))
                }
                interruptedDrag(right = true)
                interruptedDrag(right = false)
                println("M06_NATIVE_ACTION_CANCEL left/right verified")
            }
        } finally {
            dao.removePending(listOf(uri.toString()))
            dao.deletePair(pair.copy(id = pairId))
        }
    }

    /** Bind one actual exported custom action to the exact pair handle.
     * Poll observation only; never retry the action itself. */
    private fun performPairAuditAction(id: Long, label: String) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val deadline = SystemClock.uptimeMillis() + 15_000
        val tag = "pairDragHandle:" + id
        do {
            val root = freshNativeRoot(automation)
            val matches = mutableListOf<Pair<AccessibilityNodeInfo, Int>>()
            var visited = 0
            var capped = false
            fun visit(node: AccessibilityNodeInfo) {
                if (++visited > 2048) { capped = true; return }
                if (node.viewIdResourceName == tag && node.refresh() && node.viewIdResourceName == tag &&
                    node.isEnabled && node.isVisibleToUser) {
                    for (item in node.actionList.filter { it.label?.toString() == label }) {
                        matches += AccessibilityNodeInfo.obtain(node) to item.id
                    }
                }
                for (i in 0 until node.childCount) {
                    if (capped) break
                    val child = node.getChild(i) ?: continue
                    try { visit(child) } finally { child.recycle() }
                }
            }
            try {
                if (root != null) visit(root)
                assertFalse("Pair action tree was capped", capped)
                assertTrue("Ambiguous exact pair action", matches.size <= 1)
                if (matches.size == 1) {
                    val (node, actionId) = matches.single()
                    assertTrue("Native pair action rejected: " + label, node.performAction(actionId))
                    return
                }
            } finally {
                matches.forEach { it.first.recycle() }
                root?.recycle()
            }
            SystemClock.sleep(120)
        } while (SystemClock.uptimeMillis() < deadline)
        fail("Missing native pair action: " + label)
    }

    @Test fun longPressPairReorderPersistsNamesAndStableIdentifiers() = runBlocking {
        val token = System.nanoTime()
        val first = FolderPair(leftPath = "Pictures/DragLeft$token/", rightPath = "Pictures/DragRight$token/",
            name = "First pair")
        val second = FolderPair(leftPath = "Pictures/DragOther$token/", rightPath = "Pictures/DragAgain$token/",
            name = "Second pair")
        val dao = AppDatabase.get(context).dao()
        val firstId = requireNotNull(dao.savePairAndAliases(first, "First", "pair"))
        val secondId = requireNotNull(dao.savePairAndAliases(second, "Second", "pair"))
        // Legacy pair title remains stored independently of aliases.
        dao.savePair(requireNotNull(dao.pairFor(firstId)).copy(name = "First pair"))
        dao.savePair(requireNotNull(dao.pairFor(secondId)).copy(name = "Second pair"))
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val firstTitle = "First / pair"
                val secondTitle = "Second / pair"
                fun title(label: String) = requireNotNull(device.wait(Until.findObject(By.text(label)), 4_000))
                fun showBothTitles(topTitle: String, bottomTitle: String) {
                    findHomeNode(device, By.text(topTitle), "Upper pair title")
                    repeat(8) {
                        if (device.hasObject(By.text(topTitle)) && device.hasObject(By.text(bottomTitle))) return
                        val bounds = requireNotNull(device.findObject(By.res("homeList"))).visibleBounds
                        val mid=bounds.centerY()
                        val travel=bounds.height()/6
                        device.swipe(bounds.centerX(), mid+travel, bounds.centerX(), mid-travel, 18)
                        SystemClock.sleep(300)
                    }
                    throw AssertionError("Both pair title rows must be visible for the physical drag")
                }
                showBothTitles(firstTitle, secondTitle)
                if (InstrumentationRegistry.getArguments().getString("spc_audit_pair_actions") == "true") {
                    val queue = dao.allPending().toSet()
                    val originalOrder = dao.orderedPairIds()
                    val originalPairs = originalOrder.associateWith { dao.pairFor(it) }
                    val aliases = dao.allAliases().toSet()
                    assertEquals(listOf(firstId, secondId), originalOrder.filter { it == firstId || it == secondId })
                    suspend fun order(expected: List<Long>) {
                        val deadline = SystemClock.uptimeMillis() + 12_000
                        while (dao.orderedPairIds().filter { it == firstId || it == secondId } != expected &&
                            SystemClock.uptimeMillis() < deadline) SystemClock.sleep(120)
                        assertEquals(expected, dao.orderedPairIds().filter { it == firstId || it == secondId })
                    }
                    performPairAuditAction(firstId, "Move pair down")
                    order(listOf(secondId, firstId))
                    scenario.recreate()
                    showBothTitles(secondTitle, firstTitle)
                    assertTrue(title(secondTitle).visibleBounds.centerY() < title(firstTitle).visibleBounds.centerY())
                    performPairAuditAction(firstId, "Move pair up")
                    order(listOf(firstId, secondId))
                    scenario.recreate()
                    showBothTitles(firstTitle, secondTitle)
                    assertTrue(title(firstTitle).visibleBounds.centerY() < title(secondTitle).visibleBounds.centerY())
                    assertEquals(originalOrder, dao.orderedPairIds())
                    for ((id, old) in originalPairs) {
                        val current = requireNotNull(dao.pairFor(id))
                        assertEquals(old?.leftPath, current.leftPath)
                        assertEquals(old?.rightPath, current.rightPath)
                        assertEquals(old?.name, current.name)
                    }
                    assertEquals(aliases, dao.allAliases().toSet())
                    assertEquals(queue, dao.allPending().toSet())
                    Log.i("SPC_AUDIT_A11Y", "AUDIT_PAIR_ACTIONS_PASS down=1 up=1 persisted=true queue_unchanged=true")
                    return@use
                }
                val from = title(firstTitle).visibleBounds
                val to = title(secondTitle).visibleBounds
                assertTrue("Both fixture pairs should be visible before dragging", to.centerY() > from.centerY())
                val x = from.centerX().toFloat()
                val y = from.centerY().toFloat()
                val dy = (to.centerY() - from.centerY()).toFloat() + device.displayHeight * .02f
                val downTime = SystemClock.uptimeMillis()
                fun inject(action: Int, atY: Float) {
                    val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, atY, 0)
                    try { event.source = InputDevice.SOURCE_TOUCHSCREEN; assertTrue(automation.injectInputEvent(event, true)) }
                    finally { event.recycle() }
                }
                inject(MotionEvent.ACTION_DOWN, y)
                var held = true
                try {
                    SystemClock.sleep(750)
                    for (step in 1..12) {
                        inject(MotionEvent.ACTION_MOVE, y + dy * step / 12f)
                        SystemClock.sleep(45)
                    }
                    inject(MotionEvent.ACTION_UP, y + dy)
                    held = false
                } finally { if (held) inject(MotionEvent.ACTION_CANCEL, y) }
                val deadline = SystemClock.uptimeMillis() + 12_000
                while (dao.orderedPairIds().filter { it == firstId || it == secondId } != listOf(secondId, firstId) &&
                    SystemClock.uptimeMillis() < deadline) SystemClock.sleep(150)
                assertEquals(listOf(secondId, firstId), dao.orderedPairIds().filter { it == firstId || it == secondId })
                scenario.recreate()
                showBothTitles(secondTitle, firstTitle)
                assertTrue(title(secondTitle).visibleBounds.centerY() < title(firstTitle).visibleBounds.centerY())
                assertEquals(first.leftPath, dao.pairFor(firstId)?.leftPath)
                assertEquals(second.rightPath, dao.pairFor(secondId)?.rightPath)
                assertEquals("First pair", dao.pairFor(firstId)?.name)
                captureVisualEvidence("home-reordered-pairs")
                // Dedicated handle: immediate drag, reverse direction and
                // quick release without waiting for the title hold timeout.
                fun handleDrag(cancel: Boolean) {
                    val handle = requireNotNull(device.wait(Until.findObject(
                        By.res("pairDragHandle:$firstId")), 10_000)).visibleBounds
                    val target = title(secondTitle).visibleBounds
                    val x = handle.exactCenterX()
                    val start = handle.exactCenterY()
                    val end = target.exactCenterY() - device.displayHeight * .025f
                    val downAt = SystemClock.uptimeMillis()
                    fun send(action: Int, y: Float) {
                        val event = MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), action, x, y, 0)
                        try {
                            event.source = InputDevice.SOURCE_TOUCHSCREEN
                            assertTrue(automation.injectInputEvent(event, true))
                        } finally { event.recycle() }
                    }
                    send(MotionEvent.ACTION_DOWN, start)
                    var released = false
                    try {
                        for (step in 1..4) {
                            send(MotionEvent.ACTION_MOVE, start + (end - start) * step / 4f)
                            SystemClock.sleep(20)
                        }
                        send(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, end)
                        released = true
                    } finally { if (!released) send(MotionEvent.ACTION_CANCEL, start) }
                }
                handleDrag(cancel = true)
                SystemClock.sleep(350)
                assertEquals(listOf(secondId, firstId),
                    dao.orderedPairIds().filter { it == firstId || it == secondId })
                assertTrue(title(secondTitle).visibleBounds.centerY() < title(firstTitle).visibleBounds.centerY())
                handleDrag(cancel = false)
                val reversedDeadline = SystemClock.uptimeMillis() + 12_000
                while (dao.orderedPairIds().filter { it == firstId || it == secondId } != listOf(firstId, secondId) &&
                    SystemClock.uptimeMillis() < reversedDeadline) SystemClock.sleep(150)
                assertEquals(listOf(firstId, secondId), dao.orderedPairIds().filter { it == firstId || it == secondId })
                scenario.recreate()
                showBothTitles(firstTitle, secondTitle)
                assertTrue(title(firstTitle).visibleBounds.centerY() < title(secondTitle).visibleBounds.centerY())
                verifyPairEdgeScroll(scenario, device, firstId, token)
            }
        } finally {
            dao.deletePair(first.copy(id = firstId))
            listOf(first.leftPath, first.rightPath, second.leftPath, second.rightPath).forEach { dao.clearDestinationAlias(com.marios.swipephotocleaner.core.FolderRules.directoryKey(it)) }
            dao.deletePair(second.copy(id = secondId))
        }
    }

    /** Real longer LazyColumn: keep the finger at the bottom edge until an
     * initially offscreen pair is reached, then release and verify persistence.
     * Aliases vary in length; no production test hooks or reorder DAO calls. */
    private suspend fun verifyPairEdgeScroll(
        scenario: ActivityScenario<MainActivity>, device: UiDevice, firstId: Long, token: Long
    ) {
        val dao = AppDatabase.get(context).dao()
        val extra = mutableListOf<FolderPair>()
        val queue = dao.allPending().toSet()
        try {
            for (i in 1..7) {
                val pair = FolderPair(leftPath = "Pictures/DragEdge${token}_${i}L/",
                    rightPath = "Pictures/DragEdge${token}_${i}R/", name = "Edge $i")
                val alias = if (i % 2 == 0) "Long destination name ".repeat(4).trim() else "Edge $i"
                val id = requireNotNull(dao.savePairAndAliases(pair, alias, "Right $i"))
                extra += requireNotNull(dao.pairFor(id))
            }
            val baseline = dao.orderedPairIds()
            val saved = baseline.associateWith { dao.pairFor(it) }
            val aliases = dao.allAliases().toSet()
            scenario.recreate()
            val from = findVisibleListNode(device, "homeList", By.res("pairDragHandle:$firstId"),
                "First pair before edge scroll").visibleBounds
            val viewport = requireNotNull(device.findObject(By.res("homeList"))).visibleBounds
            val x = from.exactCenterX()
            val y = from.exactCenterY()
            val edge = (viewport.bottom - 12).toFloat()
            assertTrue("The start must be inside the list and above its bottom edge", y < edge-30)
            val initiallyHidden = extra.drop(2).map { it.id }.filterNot {
                device.hasObject(By.res("pairDragHandle:$it"))
            }
            assertTrue("Long test must include offscreen rows", initiallyHidden.isNotEmpty())
            val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
            val downAt = SystemClock.uptimeMillis()
            fun send(action: Int, atY: Float) {
                val event = MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), action, x, atY, 0)
                try { event.source = InputDevice.SOURCE_TOUCHSCREEN; assertTrue(automation.injectInputEvent(event, true)) }
                finally { event.recycle() }
            }
            send(MotionEvent.ACTION_DOWN, y)
            var released = false
            try {
                for (step in 1..12) {
                    send(MotionEvent.ACTION_MOVE, y+(edge-y)*step/12)
                    SystemClock.sleep(40)
                }
                // Observe any previously offscreen fixture independently of
                // the final order; the held finger should scroll, not commit.
                val deadline = SystemClock.uptimeMillis()+12_000
                while (initiallyHidden.none { device.hasObject(By.res("pairDragHandle:$it")) } &&
                    SystemClock.uptimeMillis()<deadline) SystemClock.sleep(120)
                assertTrue("A held edge drag must reveal an initially offscreen pair",
                    initiallyHidden.any { device.hasObject(By.res("pairDragHandle:$it")) })
                assertEquals("The draft must not persist while the finger is down", baseline, dao.orderedPairIds())
                send(MotionEvent.ACTION_UP, edge)
                released = true
            } finally { if (!released) send(MotionEvent.ACTION_CANCEL, y) }
            val deadline = SystemClock.uptimeMillis()+12_000
            var after = dao.orderedPairIds()
            while (after == baseline && SystemClock.uptimeMillis()<deadline) {
                SystemClock.sleep(120); after = dao.orderedPairIds()
            }
            assertTrue("The dragged stable ID must cross at least two rows",
                after.indexOf(firstId) >= baseline.indexOf(firstId)+2)
            assertEquals(baseline.filterNot { it == firstId },after.filterNot { it == firstId })
            scenario.recreate()
            findVisibleListNode(device, "homeList", By.res("pairDragHandle:$firstId"), "Reordered offscreen pair")
            assertEquals(after,dao.orderedPairIds())
            for ((id, old) in saved) {
                val current=requireNotNull(dao.pairFor(id))
                assertEquals(old?.leftPath,current.leftPath)
                assertEquals(old?.rightPath,current.rightPath)
                assertEquals(old?.name,current.name)
            }
            assertEquals(aliases, dao.allAliases().toSet())
            assertEquals(queue, dao.allPending().toSet())
        } finally {
            for (pair in extra) {
                dao.deletePair(pair)
                listOf(pair.leftPath,pair.rightPath).forEach {
                    dao.clearDestinationAlias(com.marios.swipephotocleaner.core.FolderRules.directoryKey(it))
                }
            }
        }
    }

    @Test fun longPressReviewDragSelectsRangeAndSkipsUnverifiedRows() = runBlocking {
        val token = System.nanoTime()
        val pair = FolderPair(leftPath = "Pictures/RangeLeft$token/", rightPath = "Pictures/RangeRight$token/")
        val dao = AppDatabase.get(context).dao()
        val pairId = dao.savePair(pair)
        val images = (0 until 6).map { create("m07_range_${token}_$it.jpg") }
        val originals = images.associateWith { hash(it) }
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        try {
            images.forEachIndexed { index, uri ->
                dao.savePending(decision(uri, pair.rightPath).copy(
                    queuedAt = index.toLong(), operationState = if (index == 2) "in_flight" else "pending"
                ))
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                requireNotNull(findHomeNode(device, By.res("folderPreview:${pair.rightPath}"), "Expected Home destination")).click()
                assertNotNull(device.wait(Until.findObject(By.text("6 pending photos")), 12_000))
                // The Room count is published before the asynchronous catalog.
                // Verify the six specific actionable tiles and actual decoded
                // blue center pixels, not the number of child Photo nodes.
                fun tiles(): List<Rect> {
                    val deadline = SystemClock.uptimeMillis() + 15_000
                    val expected = images.map { it.toString() }.toSet()
                    do {
                        try {
                            val nodes = reviewTiles(device)
                            if (nodes.keys.containsAll(expected)) {
                                val bounds = expected.map { nodes.getValue(it).visibleBounds }
                                    .sortedWith(compareBy({ it.top }, { it.left }))
                                if (bounds.all { it.width() > 0 &&
                                        kotlin.math.abs(it.width() - it.height()) <= 3 }) {
                                    val raw = requireNotNull(automation.takeScreenshot())
                                    try {
                                        val bitmap = if (raw.config == Bitmap.Config.HARDWARE)
                                            requireNotNull(raw.copy(Bitmap.Config.ARGB_8888, false)) else raw
                                        try {
                                            if (bounds.all {
                                                val color = bitmap.getPixel(it.centerX(), it.centerY())
                                                Color.blue(color) >= 175 && Color.red(color) <= 85 &&
                                                    Color.green(color) <= 85
                                            }) return bounds
                                        } finally { if (bitmap !== raw) bitmap.recycle() }
                                    } finally { raw.recycle() }
                                }
                            }
                        } catch (_: StaleObjectException) {
                            // Retry on a fresh accessibility/rendered snapshot.
                        }
                        SystemClock.sleep(160)
                    } while (SystemClock.uptimeMillis() < deadline)
                    throw AssertionError("Expected six exact decoded visible Review tiles")
                }
                val before = tiles()
                assertEquals(6, before.size)
                if (InstrumentationRegistry.getArguments().getString("spc_audit_review_actions") == "true") {
                    val queue = dao.allPending().toSet()
                    val toggle = awaitNativeAction(device, "reviewSelectionToggle", "Select", enabled = true, stableForMs = 300L)
                    assertTrue(device.click(toggle.first, toggle.second))
                    clickReviewSelectAll(device, false)
                    val chosen = images.filterIndexed { index, _ -> index != 2 }
                    awaitReviewSelectAllState(device, true)
                    awaitReviewCheckedTiles(device, images.associate { it.toString() to (it in chosen) }, verifyPixels = true)
                    assertNotNull(device.wait(Until.findObject(By.text("5 selected")), 12_000))
                    clickReviewSelectAll(device, true)
                    awaitReviewSelectAllState(device, false)
                    awaitReviewCheckedTiles(device, images.associate { it.toString() to false }, verifyPixels = true)
                    assertEquals(queue, dao.allPending().toSet())
                    for (uri in images) assertEquals(originals[uri], hash(uri))
                    Log.i("SPC_AUDIT_A11Y", "AUDIT_REVIEW_ACTIONS_PASS select=5 clear=0 blocked=1 bytes_unchanged=6")
                    return@use
                }
                val first = before.first()
                val downTime = SystemClock.uptimeMillis()
                fun inject(action: Int, x: Float, y: Float) {
                    val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
                    try {
                        event.source = InputDevice.SOURCE_TOUCHSCREEN
                        assertTrue(automation.injectInputEvent(event, true))
                    } finally { event.recycle() }
                }
                val x = first.centerX().toFloat()
                val y = first.centerY().toFloat()
                inject(MotionEvent.ACTION_DOWN, x, y)
                var held = true
                try {
                    SystemClock.sleep(750)
                    assertNotNull(device.wait(Until.findObject(By.text("1 selected")), 8_000))
                    val last = tiles().last()
                    for (step in 1..8) {
                        val ratio = step / 8f
                        inject(MotionEvent.ACTION_MOVE,
                            x + (last.centerX() - x) * ratio, y + (last.centerY() - y) * ratio)
                        SystemClock.sleep(40)
                    }
                    inject(MotionEvent.ACTION_UP, last.centerX().toFloat(), last.centerY().toFloat())
                    held = false
                } finally {
                    if (held) inject(MotionEvent.ACTION_CANCEL, x, y)
                }
                assertNotNull(device.wait(Until.findObject(By.text("5 selected")), 12_000))
                val expectedSelected = images.filterIndexed { index, _ -> index != 2 }
                assertNotNull("Unverified row must have a plain-language status",
                    device.wait(Until.findObject(By.text("Awaiting verification")), 8_000))
                assertFalse("Raw persisted state must not be shown", device.hasObject(By.text("in_flight")))
                captureVisualEvidence("review-drag-selected")
                awaitReviewCheckedTiles(device, images.associate {
                    it.toString() to (it in expectedSelected)
                }, verifyPixels = true)
                images.forEach { uri ->
                    assertNotNull(dao.pendingFor(uri.toString()))
                    assertEquals(originals[uri], hash(uri))
                }
            }
        } finally {
            dao.removePending(images.map { it.toString() })
            dao.deletePair(pair.copy(id = pairId))
        }
    }

    /** A real singleton album must not start a comparison. Keep this native
     * route in a separate suspend helper rather than growing the long Sort test. */
    private suspend fun verifySingletonUnifiedCompareScope(device: UiDevice, catalog: MediaCatalog, singletonUri: Uri) {
        val singleton = catalog.loadPhotos().single { it.uri == singletonUri }
        val singletonKey = SortScope.folderKey(singleton.volume, singleton.path)
        assertEquals(setOf(singletonUri), catalog.loadPhotos().filter {
            SortScope.folderKey(it.volume, it.path) == singletonKey
        }.map { it.uri }.toSet())
        assertTrue(catalog.loadVideos().none {
            SortScope.folderKey(it.volume, it.path) == singletonKey
        })
        requireNotNull(device.wait(Until.findObject(By.desc("Close sorting")), 15_000)).click()
        requireNotNull(device.wait(Until.findObject(By.res("homeList")), 15_000))
        openUnifiedCompareScope(device, setOf(singletonKey))
        requireNotNull(device.wait(Until.findObject(By.text("Not enough files to compare.")), 20_000)) {
            "Missing singleton Compare refusal: " + foregroundSnapshot(device)
        }
        awaitNativeAction(device, "galleryCompareStart", "Run all", enabled = false)
        assertFalse(device.hasObject(By.res("similarityResults")))
        backFromUnifiedCompare(device)
        requireNotNull(device.wait(Until.findObject(By.res("homeList")), 15_000))
    }

    @Test fun sortingSourceAlbumAndTimeFilterPersistWithoutMediaMutations() = runBlocking {
        val token = System.nanoTime()
        val album = "000ScopeAlbum"
        val path = "DCIM/$album/"
        val recent = create("scope_recent_$token.jpg", path, Color.BLUE)
        val old = createWithCaptureExif("scope_old_$token.jpg", path, Color.RED,
            "2001:01:01 12:00:00", offset = "+00:00")
        val nestedPath = "${path}Nested/"
        val nested = create("scope_nested_$token.jpg", nestedPath, Color.YELLOW)
        val other = create("scope_other_$token.jpg", "Pictures/ZZScopeOther/", Color.GREEN)
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
            context.packageName, Manifest.permission.READ_MEDIA_VIDEO)
        val fixtureAuthority = "com.marios.swipephotocleaner.m06fixture"
        val fixtureProvider = Uri.parse("content://$fixtureAuthority")
        val createdVideo = requireNotNull(resolver.call(fixtureProvider, "createVideo", null, null))
        val video = Uri.parse(requireNotNull(createdVideo.getString("uri")))
        val images = listOf(recent, old, nested, other, video)
        val original = images.associateWith { hash(it) }
        val dao = AppDatabase.get(context).dao()
        val pair = FolderPair(leftPath = "Pictures/ScopeLeft$token/", rightPath = "Pictures/ScopeRight$token/")
        val id = dao.savePair(pair)
        val key = "pair:$id"
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        try {
            // DATE_TAKEN is provider-indexed from the original time AND offset.
            // Verify the real fixture rather than assuming the JPEG was indexed.
            val expectedOldCapture = java.time.Instant.parse("2001-01-01T12:00:00Z").toEpochMilli()
            val catalog = MediaCatalog(context)
            val deadline = SystemClock.uptimeMillis() + 12_000
            var indexed = catalog.loadPhotos()
            while (SystemClock.uptimeMillis() < deadline &&
                (indexed.none { it.uri == old && it.captureMs == expectedOldCapture } ||
                    indexed.none { it.uri == recent } ||
                    indexed.none { it.uri == nested && it.path == nestedPath })) {
                SystemClock.sleep(120)
                indexed = catalog.loadPhotos()
            }
            assertEquals("Old fixture must have its indexed EXIF capture time", expectedOldCapture,
                indexed.firstOrNull { it.uri == old }?.captureMs ?: -1L)
            assertEquals("Nested fixture must be indexed in the selected album subtree",
                nestedPath, indexed.firstOrNull { it.uri == nested }?.path)
            var indexedVideo = catalog.loadVideos().firstOrNull { it.uri == video }
            val videoDeadline = SystemClock.uptimeMillis() + 12_000
            while (SystemClock.uptimeMillis() < videoDeadline &&
                (indexedVideo == null || indexedVideo.durationMs == null)) {
                SystemClock.sleep(120)
                indexedVideo = catalog.loadVideos().firstOrNull { it.uri == video }
            }
            val fallbackFrame = requireNotNull(decodeVideoPreview(context, video, 128))
            try {
                assertTrue("Bounded native video fallback", fallbackFrame.width in 1..128 && fallbackFrame.height in 1..128)
            } finally { fallbackFrame.recycle() }
            val owner = requireNotNull(resolver.query(video,
                arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME), null, null, null)).use { cursor ->
                check(cursor.moveToFirst())
                cursor.getString(0)
            }
            assertEquals("Video must be owned by the other installed fixture app", fixtureAuthority, owner)
            assertNotNull("Indexed MP4 fixture", indexedVideo)
            assertTrue("Video duration must be indexed", (indexedVideo?.durationMs ?: 0) > 0)
            val now = System.currentTimeMillis()
            assertTrue("Recent fixture must be within the real last-seven-days interval",
                (indexed.firstOrNull { it.uri == recent }?.chronologicalMs ?: -1L) in
                    (now - 7 * 86_400_000L)..now)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                fun awaitText(label: String) = requireNotNull(device.wait(Until.findObject(By.text(label)), 20_000)) {
                    "Missing $label: " + foregroundSnapshot(device)
                }
                assertNotNull(findHomeNode(device, By.res("folderPreview:${pair.leftPath}"), "Expected Home destination"))
                findHomeNode(device, By.res("pairSort:$id").enabled(true), "Scoped sorting entry").click()
                fun openSourceAlbums() {
                    requireNotNull(device.wait(Until.findObject(
                        By.res("sortSourceAlbums").enabled(true)), 12_000)).click()
                    awaitText("Source albums")
                }
                val exactAlbumTag = "sourceAlbum:${SortScope.folderKey(MediaStore.VOLUME_EXTERNAL_PRIMARY, path)}"
                fun albumRow() = findVisibleListNode(device, "sourceAlbumList",
                    By.res(exactAlbumTag).enabled(true), "Exact source album $album")
                fun chooseExactAlbum() {
                    findVisibleListNode(device, "sourceAlbumList", By.res("sourceAlbumNone"),
                        "Clear source selection").click()
                    requireNotNull(device.wait(Until.findObject(
                        By.textStartsWith("No albums selected ·")), 12_000))
                    albumRow().click()
                    requireNotNull(device.wait(Until.findObject(
                        By.textStartsWith("1 selected ·")), 12_000))
                }
                awaitText("All photos")
                openSourceAlbums()
                chooseExactAlbum()
                try { assertThemedPhotoStatusBar(scenario, "Source albums") }
                finally { captureVisualEvidence("sort-source-albums") }
                awaitText("Apply").click()
                awaitText(album)
                assertNotNull(device.wait(Until.findObject(By.textStartsWith("2 remaining ·")), 20_000))
                // Change only the subtree flag, not the selected album keys,
                // date, or MediaStore rows. All membership-derived state must
                // update on the existing composition and after recreation.
                fun openLocalDecisions() {
                    requireNotNull(device.wait(Until.findObject(
                        By.desc("Local decisions").enabled(true)), 12_000)).click()
                }
                // The exact album contains two photos in known chronological order.
                // Jumping in the thumbnail grid only changes the persisted cursor.
                fun jumpAction(tag: String, label: String) {
                    val (x, y) = awaitNativeAction(device, tag, label, enabled = true, stableForMs = 200L)
                    assertTrue(device.click(x, y))
                }
                val scopedKey = SortScope(folders = setOf(SortScope.folderKey(MediaStore.VOLUME_EXTERNAL_PRIMARY, path))).cursorKey(key)
                val observedSortUris = images.toMutableSet()
                suspend fun awaitJump(step: String, uri: Uri) {
                    val expectedId = android.content.ContentUris.parseId(uri)
                    val tag = "sortPhoto:$uri"
                    val until = SystemClock.uptimeMillis() + 15_000L
                    var ready: Boolean
                    var lastObservation: String
                    do {
                        val node = freshNativeNodes(setOf(tag))[tag]
                        val saved = dao.progressFor(scopedKey)
                        ready = node?.enabled == true && node.stateDescription == "Ready to swipe" &&
                            saved?.anchorId == expectedId && saved.anchorVolume == MediaStore.VOLUME_EXTERNAL_PRIMARY
                        lastObservation = "nodeState=${node?.stateDescription} nodeEnabled=${node?.enabled} " +
                            "anchorId=${saved?.anchorId} anchorVolume=${saved?.anchorVolume} " +
                            "anchorCaptureMs=${saved?.anchorCaptureMs}"
                        if (!ready) SystemClock.sleep(150)
                    } while (!ready && SystemClock.uptimeMillis() < until)
                    if (!ready) {
                        // Do not change the timeout, click again, or waive either
                        // assertion. Distinguish an incorrect persisted cursor,
                        // an unsettled/missing card and an unexpected route.
                        // All listed URIs are disposable fixture identities.
                        val observed = runCatching {
                            val tags = observedSortUris.mapTo(mutableSetOf()) { "sortPhoto:$it" } +
                                setOf("sortBrowseGrid", "sortPhotoStage", "homeList", "sortPending")
                            freshNativeNodes(tags).entries.joinToString(";") { (id, node) ->
                                "$id=${node.stateDescription}/enabled:${node.enabled}"
                            }
                        }.getOrElse { "unavailable:${it.javaClass.simpleName}" }
                        val window = runCatching { foregroundSnapshot(device) }
                            .getOrElse { "unavailable:${it.javaClass.simpleName}" }.take(400)
                        assertTrue("Exact cursor and swipe-ready card must agree after jump " +
                            "step=$step expectedId=$expectedId expectedVolume=${MediaStore.VOLUME_EXTERNAL_PRIMARY} " +
                            "scope=$scopedKey last=[$lastObservation] visible=[$observed] $window", ready)
                    }
                }
                openLocalDecisions()
                awaitNativeAction(device, "sortBrowseAlbum", "Browse album", enabled = true, stableForMs = 200L)
                captureVisualEvidence("sort-position-options")
                jumpAction("sortBrowseAlbum", "Browse album")
                assertNotNull(device.wait(Until.findObject(By.res("sortBrowseGrid")), 12_000))
                assertFalse(device.hasObject(By.res("sortBrowseTile:$nested")))
                assertFalse(device.hasObject(By.res("sortBrowseTile:$other")))
                awaitNativeAction(device, "sortBrowseTile:$old", "scope_old_$token.jpg", enabled = true, stableForMs = 200L)
                captureVisualEvidence("sort-browse-album")
                jumpAction("sortBrowseTile:$old", "scope_old_$token.jpg")
                awaitJump("initial-browse-old", old)
                openLocalDecisions()
                jumpAction("sortBrowseAlbum", "Browse album")
                assertNotNull(device.wait(Until.findObject(By.res("sortBrowseGrid")), 12_000))
                device.pressBack()
                awaitJump("cancel-browser-keeps-old", old)
                openLocalDecisions()
                jumpAction("sortGoToStart", "Go to start")
                awaitJump("initial-go-to-start", recent)

                // Real foreground MediaStore publication after an explicit end.
                // The observer must reveal the new eligible card and persist its
                // exact cursor, including across a temporary Review handoff.
                openLocalDecisions()
                jumpAction("sortBrowseAlbum", "Browse album")
                jumpAction("sortBrowseTile:$old", "scope_old_$token.jpg")
                awaitJump("before-first-terminal", old)
                openLocalDecisions()
                jumpAction("sortSkipToEnd", "Skip to end")
                awaitText("End of session · 2 unclassified")
                val endDeadline = SystemClock.uptimeMillis() + 12_000L
                while (dao.progressFor(scopedKey)?.anchorId != Long.MIN_VALUE &&
                    SystemClock.uptimeMillis() < endDeadline) SystemClock.sleep(150)
                assertEquals(Long.MIN_VALUE, dao.progressFor(scopedKey)?.anchorId ?: 0L)
                // Activity recreation is still the same Sort visit, not a fresh Home entry.
                scenario.recreate()
                awaitText("End of session · 2 unclassified")
                assertEquals(Long.MIN_VALUE, dao.progressFor(scopedKey)?.anchorId ?: 0L)
                // Publish while the album browser is open. The refresh must
                // preserve the dialog, hide any invalid snapshot, and expose
                // the new exact card without a manual reopen or decision.
                openLocalDecisions()
                jumpAction("sortBrowseAlbum", "Browse album")
                assertNotNull(device.wait(Until.findObject(By.res("sortBrowseGrid")), 12_000))
                val late = create("scope_late_$token.jpg", path, Color.CYAN)
                observedSortUris += late
                val lateHash = hash(late)
                val lateMetadata = metadata(late)
                try {
                    awaitNativeAction(device, "sortBrowseTile:$late", "scope_late_$token.jpg",
                        enabled = true, timeoutMs = 30_000L, stableForMs = 300L,
                        expectedState = "Current card", minTargetDp = 48)
                    assertNotNull(device.wait(Until.findObject(By.text("3 cards · Newest first")), 12_000))
                    device.pressBack()
                    awaitJump("live-insertion-browser-return", late)
                    captureVisualEvidence("sort-live-new-card")
                    val (rx, ry) = awaitNativeAction(device, "sortPending", "Pending folders (0)",
                        enabled = true, stableForMs = 300L)
                    assertTrue(device.click(rx, ry))
                    awaitText("ScopeLeft$token (0)").click()
                    awaitText("No pending photos")
                    device.pressBack()
                    awaitJump("live-card-review-return", late)
                    assertNull(dao.pendingFor(late.toString()))
                    assertNull(dao.keptFor(late.toString()))
                    assertEquals(lateHash, hash(late))
                    assertEquals(lateMetadata, metadata(late))
                } finally {
                    // Only the disposable fixture owned by this test is removed.
                    assertEquals(1, resolver.delete(late, null, null))
                }
                assertNotNull(device.wait(Until.findObject(By.textStartsWith("2 remaining ·")), 20_000))
                // The header can already show two remaining while provider
                // invalidation is still propagating. Observe the actual
                // authoritative two-fixture snapshot before opening Browse;
                // do not reopen or replay the menu/tile on failure.
                val removed = observedSortUris.single { it !in images }
                val refreshDeadline = SystemClock.uptimeMillis() + 20_000L
                var currentSnapshot = false
                var observation = ""
                do {
                    scenario.onActivity { activity ->
                        val vm = androidx.lifecycle.ViewModelProvider(activity)[OrganizerViewModel::class.java]
                        val snapshot = vm.gallerySnapshot.value
                        val relevant = snapshot.photos.filter { it.uri == old || it.uri == recent || it.uri == removed }
                        currentSnapshot = !snapshot.failed && relevant.map { it.uri }.toSet() == setOf(old, recent) &&
                            relevant.all { vm.isGalleryPhotoCurrent(it, snapshot.permissionRevision) }
                        observation = "revision=${snapshot.permissionRevision} batch=${snapshot.batchRevision} " +
                            "failed=${snapshot.failed} rows=${relevant.map { it.uri }} current=$currentSnapshot"
                    }
                    if (!currentSnapshot) SystemClock.sleep(150)
                } while (!currentSnapshot && SystemClock.uptimeMillis() < refreshDeadline)
                assertTrue("Authoritative gallery after fixture removal: $observation", currentSnapshot)
                // Explicit end lasts this visit, but does not suppress all
                // unclassified rows on a genuinely new Home -> Sort visit.
                try {
                    openLocalDecisions()
                    jumpAction("sortBrowseAlbum", "Browse album")
                    assertNotNull("Actual Browse grid after one menu action",
                        device.wait(Until.findObject(By.res("sortBrowseGrid")), 15_000))
                    val (x, y) = awaitNativeAction(device, "sortBrowseTile:$old", "scope_old_$token.jpg",
                        enabled = true, stableForMs = 300L, popupScopeTag = "sortBrowseDialog")
                    assertTrue(device.click(x, y))
                    awaitJump("browse-old-after-late-removal", old)
                } catch (failure: Throwable) {
                    runCatching { captureVisualEvidence("sort-browse-removal-diagnostic", awaitIdle = false) }
                    throw AssertionError("Browse after fixture removal: $observation; " +
                        nativeWindowEvidence("sortBrowse", "sortPhoto", "sortProgress", "sortPending", "homeList") +
                        "; " + foregroundSnapshot(device), failure)
                }
                openLocalDecisions()
                jumpAction("sortSkipToEnd", "Skip to end")
                awaitText("End of session · 2 unclassified")
                requireNotNull(device.wait(Until.findObject(By.desc("Close sorting")), 12_000)).click()
                findHomeNode(device, By.res("pairSort:$id").enabled(true), "Reopen exact album").click()
                awaitJump("fresh-home-reopen-from-terminal", recent)
                // A fresh reopen also persists its first eligible card before
                // any swipe. Review return cannot resurrect the saved END.
                val (reopenX, reopenY) = awaitNativeAction(device, "sortPending", "Pending folders (0)",
                    enabled = true, stableForMs = 300L)
                assertTrue(device.click(reopenX, reopenY))
                awaitText("ScopeLeft$token (0)").click()
                awaitText("No pending photos")
                device.pressBack()
                awaitJump("reopened-card-review-return", recent)
                // The last eligible card can be deferred with an earlier
                // unclassified card still present. Recreation is not a new
                // visit and must not reopen that earlier card automatically.
                openLocalDecisions()
                jumpAction("sortBrowseAlbum", "Browse album")
                jumpAction("sortBrowseTile:$old", "scope_old_$token.jpg")
                awaitJump("browse-old-before-defer", old)
                openLocalDecisions()
                awaitText("Decide later").click()
                awaitText("End of session · 1 unclassified")
                awaitText("1 deferred")
                val deferredDeadline = SystemClock.uptimeMillis() + 12_000L
                while (dao.progressFor(scopedKey)?.anchorId != Long.MIN_VALUE &&
                    SystemClock.uptimeMillis() < deferredDeadline) SystemClock.sleep(150)
                assertEquals(Long.MIN_VALUE, dao.progressFor(scopedKey)?.anchorId ?: 0L)
                assertEquals("defer", dao.activeEventFor(old.toString())?.action)
                assertNull(dao.activeEventFor(recent.toString()))
                scenario.recreate()
                awaitText("End of session · 1 unclassified")
                awaitText("1 deferred")
                assertEquals("defer", dao.activeEventFor(old.toString())?.action)
                requireNotNull(device.wait(Until.findObject(By.desc("Undo").enabled(true)), 12_000)).click()
                awaitJump("undo-defer-after-recreate", old)
                openLocalDecisions()
                jumpAction("sortGoToStart", "Go to start")
                awaitJump("final-go-to-start", recent)
                assertNull(dao.pendingFor(old.toString()))
                assertNull(dao.pendingFor(recent.toString()))
                assertNull(dao.keptFor(old.toString()))
                assertNull(dao.keptFor(recent.toString()))
                assertEquals(original[old], hash(old))
                assertEquals(original[recent], hash(recent))
                awaitText(album)
                openSourceAlbums()
                awaitText("Include subfolders").click()
                device.pressBack()
                assertNotNull("Cancel must preserve the exact scope",
                    device.wait(Until.findObject(By.textStartsWith("2 remaining ·")), 20_000))
                awaitText(album)
                openSourceAlbums()
                awaitText("Include subfolders").click()
                awaitText("Apply").click()
                assertNotNull("Subtree must include the nested photo immediately",
                    device.wait(Until.findObject(By.textStartsWith("3 remaining ·")), 20_000))
                openLocalDecisions()
                awaitText("Session summary").click()
                awaitText("3 in current scope")
                awaitText("3 unclassified · 0 pending")
                awaitText("Done").click()
                scenario.recreate()
                awaitText(album)
                assertNotNull("Subtree scope must survive activity recreation",
                    device.wait(Until.findObject(By.textStartsWith("3 remaining ·")), 20_000))
                awaitText(album)
                openSourceAlbums()
                awaitText("Include subfolders").click()
                awaitText("Apply").click()
                assertNotNull("Exact scope must exclude the nested photo immediately",
                    device.wait(Until.findObject(By.textStartsWith("2 remaining ·")), 20_000))
                openLocalDecisions()
                awaitText("Session summary").click()
                awaitText("2 in current scope")
                awaitText("2 unclassified · 0 pending")
                awaitText("Done").click()
                // Deselecting the final source is an explicit empty scope,
                // not an implicit switch to the complete gallery.
                openSourceAlbums()
                albumRow().click()
                requireNotNull(device.wait(Until.findObject(
                    By.textStartsWith("No albums selected ·")), 12_000))
                awaitText("Apply").click()
                assertNotNull(device.wait(Until.findObject(By.textStartsWith("0 remaining ·")), 20_000))
                scenario.recreate()
                assertNotNull("Explicit empty source scope must survive recreation",
                    device.wait(Until.findObject(By.textStartsWith("0 remaining ·")), 20_000))
                awaitText("No albums selected")
                openSourceAlbums()
                requireNotNull(device.wait(Until.findObject(
                    By.res("sourceAlbumAll").enabled(true)), 12_000)).click()
                requireNotNull(device.wait(Until.findObject(
                    By.textStartsWith("All eligible albums ·")), 12_000))
                awaitText("Apply").click()
                assertNotNull("Explicit All must include the other and nested photo",
                    device.wait(Until.findObject(By.text(Pattern.compile("^(?:[4-9]|[1-9][0-9]+) remaining ·.*"))), 20_000))
                openSourceAlbums()
                chooseExactAlbum()
                awaitText("Apply").click()
                awaitText(album)
                assertNotNull(device.wait(Until.findObject(By.textStartsWith("2 remaining ·")), 20_000))
                // An absent review baseline must not replace the exact current
                // source/time scope with a misleading empty or expanded deck.
                assertNull(dao.lastReviewedAt(key))
                awaitText("All time").click()
                awaitText("Added since last review").click()
                awaitText("No previous review is recorded for this mode.")
                awaitText("All time")
                assertNotNull(device.wait(Until.findObject(By.textStartsWith("2 remaining ·")), 20_000))
                awaitText("Dismiss").click()
                // Use the fixture's indexed civil day to verify the real calendar,
                // inclusive membership, persistence, filter chip, and unchanged media.
                val zone = java.time.ZoneId.systemDefault()
                val recentRow = indexed.first { it.uri == recent }
                val recentDate = java.time.Instant.ofEpochMilli(
                    requireNotNull(recentRow.captureMs?.takeIf { it > 0 } ?: recentRow.modifiedMs)
                ).atZone(zone).toLocalDate()
                val month = java.time.YearMonth.from(recentDate)
                val monthLabel = com.marios.swipephotocleaner.core.CalendarRange.month(month).label()
                fun dateAction(tag: String) {
                    requireNotNull(device.wait(Until.findObject(By.res(tag).enabled(true)), 12_000)) {
                        "Missing calendar action: $tag"
                    }.click()
                }
                awaitText("All time").click()
                awaitText("Custom dates").click()
                dateAction("dateMonthMode")
                dateAction("dateChooseMonth:${month.monthValue}")
                awaitText(monthLabel)
                captureVisualEvidence("date-month-picker")
                dateAction("dateRangeApply")
                awaitText(monthLabel)
                assertNotNull(device.wait(Until.findObject(By.textStartsWith("1 remaining ·")), 20_000))
                dateAction("sortTimeFilter")
                awaitText("Custom dates").click()
                dateAction("dateRangeMode")
                // SPC-10 conditional verification: actual calendar native
                // geometry and neighboring cell boundaries at this viewport.
                val dateNode = requireNotNull(device.wait(Until.findObject(By.res("dateCell:$recentDate").enabled(true)), 12_000))
                val dateBounds = dateNode.visibleBounds
                val neighbor = recentDate.minusDays(1).takeIf { it.month == recentDate.month }
                    ?.let { device.findObject(By.res("dateCell:$it")) }
                val nextDay = recentDate.plusDays(1).takeIf { it.month == recentDate.month }
                    ?.let { device.findObject(By.res("dateCell:$it")) }
                val above = recentDate.minusDays(7).takeIf { it.month == recentDate.month }
                    ?.let { device.findObject(By.res("dateCell:$it")) }
                val below = recentDate.plusDays(7).takeIf { it.month == recentDate.month }
                    ?.let { device.findObject(By.res("dateCell:$it")) }
                val density = context.resources.displayMetrics.density
                assertTrue(dateBounds.width() > 0 && dateBounds.height() > 0)
                Log.i("SPC_AUDIT_A11Y", "D26_SPC10_CALENDAR viewport=${device.displayWidth}x${device.displayHeight} density=$density cell=$dateBounds previous=${neighbor?.visibleBounds} next=${nextDay?.visibleBounds} above=${above?.visibleBounds} below=${below?.visibleBounds}")
                dateAction("dateCell:$recentDate")
                val earlier = recentDate.minusDays(1).takeIf { it.month == recentDate.month }
                val from = earlier ?: recentDate
                if (earlier != null) dateAction("dateCell:$earlier")
                val label = com.marios.swipephotocleaner.core.CalendarRange(from, recentDate).label()
                awaitText(label)
                captureVisualEvidence("date-range-picker")
                dateAction("dateRangeApply")
                awaitText(label)
                assertNotNull(device.wait(Until.findObject(By.textStartsWith("1 remaining ·")), 20_000))
                scenario.recreate()
                awaitText(label)
                assertNotNull(device.wait(Until.findObject(By.textStartsWith("1 remaining ·")), 20_000))
                images.forEach { assertEquals(original[it], hash(it)) }
                dateAction("sortTimeFilter")
                awaitText("Last 7 days").click()
                val filtered = device.wait(Until.findObject(By.textStartsWith("1 remaining ·")), 20_000)
                captureVisualEvidence("sort-time-filter")
                assertNotNull("Unexpected date-filter count: " + foregroundSnapshot(device), filtered)
                suspend fun verifyInspectedTrashAndPriorKeepUndo() {
                    val centerX = device.displayWidth / 2
                    val centerY = device.displayHeight / 2
                    assertTrue(device.swipe(centerX, centerY, centerX, centerY, 160))
                    awaitText("Photo information")
                    awaitText("scope_recent_$token.jpg")
                    // Done remains visible without scrolling the metadata.
                    assertNotNull(device.wait(Until.findObject(By.text("Format")), 12_000))
                    try { assertThemedPhotoStatusBar(scenario, "Photo information") }
                    finally { captureVisualEvidence("sort-info") }
                    // The red shortcut must not be a second Done action. Verify
                    // actual native target and durable local-only queue, then Undo.
                    val trashCountBefore = dao.allPending().count { it.target == "trash" && !it.archivedUnresolved }
                    val queueTarget = awaitNativeAction(device, "photoInfoQueueTrash",
                        "Queue for trash", enabled = true, minTargetDp = 48)
                    val doneBounds = awaitText("Done").visibleBounds
                    assertTrue("Trash action must be away from Done",
                        queueTarget.first < doneBounds.left && queueTarget.second > doneBounds.centerY())
                    assertTrue(device.click(queueTarget.first, queueTarget.second))
                    val trashDeadline = SystemClock.uptimeMillis() + 12_000L
                    while (dao.pendingFor(recent.toString()) == null && SystemClock.uptimeMillis() < trashDeadline)
                        SystemClock.sleep(150)
                    val inspected = requireNotNull(dao.pendingFor(recent.toString()))
                    assertEquals("trash", inspected.target)
                    assertNull(inspected.destinationPath)
                    images.filter { it != recent }.forEach { assertNull(dao.pendingFor(it.toString())) }
                    images.forEach { assertEquals(original[it], hash(it)) }
                    awaitText("Sorting completed")
                    scenario.recreate()
                    awaitText("Sorting completed")
                    val queueMenu = awaitNativeAction(device, "sortPending", "Pending folders (0)",
                        enabled = true, stableForMs = 300L)
                    assertTrue(device.click(queueMenu.first, queueMenu.second))
                    awaitText("Pending trash (${trashCountBefore + 1})").click()
                    requireNotNull(device.wait(Until.findObject(By.res("reviewTile:$recent")), 12_000))
                    device.pressBack()
                    awaitText("Sorting completed")
                    requireNotNull(device.wait(Until.findObject(By.desc("Undo").enabled(true)), 12_000)).click()
                    val trashUndoDeadline = SystemClock.uptimeMillis() + 12_000L
                    while (dao.pendingFor(recent.toString()) != null && SystemClock.uptimeMillis() < trashUndoDeadline)
                        SystemClock.sleep(150)
                    assertNull("Undo must remove only the inspected trash decision", dao.pendingFor(recent.toString()))
                    images.forEach { assertEquals(original[it], hash(it)) }
                    awaitText("Last 7 days")
                    assertNotNull(device.wait(Until.findObject(By.textStartsWith("1 remaining ·")), 20_000))
                    // Pair sorting deliberately shows previously kept photos. Seed the
                    // exact prior Keep in Room, then exercise the real shortcut and Undo.
                    val keptPhoto = MediaCatalog(context).loadPhotos().single { it.uri == recent }
                    assertNull(dao.activeEventFor(recent.toString()))
                    assertTrue(dao.recordDecision(DecisionEvent(
                        photoUri = recent.toString(), identity = keptPhoto.decisionIdentity(), action = "keep",
                        expectedQueue = null, modeKey = "keep-trash",
                        previousCaptureMs = null, previousId = null, previousVolume = null,
                        expectedCaptureMs = null, expectedId = null, expectedVolume = null,
                        createdAt = System.currentTimeMillis()
                    ), null))
                    val priorKeep = requireNotNull(dao.activeEventFor(recent.toString()))
                    val priorKeptRow = requireNotNull(dao.keptFor(recent.toString()))
                    scenario.recreate()
                    awaitText("Last 7 days")
                    assertNotNull(device.wait(Until.findObject(By.textStartsWith("1 remaining ·")), 20_000))
                    assertTrue(device.swipe(centerX, centerY, centerX, centerY, 160))
                    awaitText("Photo information")
                    awaitText("scope_recent_$token.jpg")
                    val keptTrash = awaitNativeAction(device, "photoInfoQueueTrash",
                        "Queue for trash", enabled = true, minTargetDp = 48)
                    assertTrue(device.click(keptTrash.first, keptTrash.second))
                    awaitText("Sorting completed")
                    val replacement = requireNotNull(dao.activeEventFor(recent.toString()))
                    assertEquals("trash", replacement.action)
                    assertEquals(priorKeep.id, dao.predecessorFor(replacement.id)?.priorEventId)
                    assertEquals("trash", dao.pendingFor(recent.toString())?.target)
                    assertNull(dao.keptFor(recent.toString()))
                    images.forEach { assertEquals(original[it], hash(it)) }
                    scenario.recreate()
                    awaitText("Sorting completed")
                    requireNotNull(device.wait(Until.findObject(By.desc("Undo").enabled(true)), 12_000)).click()
                    awaitText("Last 7 days")
                    assertNotNull(device.wait(Until.findObject(By.textStartsWith("1 remaining ·")), 20_000))
                    assertEquals(priorKeep, dao.activeEventFor(recent.toString()))
                    assertEquals(priorKeptRow, dao.keptFor(recent.toString()))
                    assertNull(dao.pendingFor(recent.toString()))
                    images.forEach { assertEquals(original[it], hash(it)) }
                    assertTrue(dao.revisitReview(recent.toString(), priorKeep.identity))
                    assertNull(dao.keptFor(recent.toString()))
                }
                verifyInspectedTrashAndPriorKeepUndo()
                scenario.recreate()
                awaitText(album)
                awaitText("Last 7 days")
                assertNotNull(device.wait(Until.findObject(By.textStartsWith("1 remaining ·")), 20_000))
                assertOrdinarySwipeHasNoComparisonSearch(device)
                // A corner queue entry reuses Review and returns to the filtered Sort.
                // The icon description can be a child of the text-labeled
                // Pending button. Verify the count on the actual action,
                // then inject on stable button geometry, not an icon node.
                val (pendingX, pendingY) = awaitNativeAction(
                    device, "sortPending", "Pending folders (0)", enabled = true, stableForMs = 300L)
                assertTrue("Cannot open the exact Sort pending control", device.click(pendingX, pendingY))
                awaitText("ScopeLeft$token (0)").click()
                awaitText("No pending photos")
                device.pressBack()
                awaitText(album)
                awaitText("Last 7 days")
                fun selectMediaType(label: String) {
                    requireNotNull(device.wait(Until.findObject(By.res("sortMediaTypeFilter").enabled(true)), 12_000)).click()
                    awaitText(label).click()
                }
                selectMediaType("Videos")
                assertNotNull(device.wait(Until.findObject(By.textStartsWith("1 remaining ·")), 20_000))
                val play = requireNotNull(device.wait(Until.findObject(By.textStartsWith("Play video")), 20_000))
                captureVisualEvidence("sort-video-filter")
                play.click()
                awaitText("Video preview")
                val muteAction = awaitNativeAction(device, "videoMute", "Mute", enabled = true, minTargetDp = 48)
                assertTrue(device.click(muteAction.first, muteAction.second))
                val unmuteAction = awaitNativeAction(device, "videoMute", "Unmute", enabled = true, minTargetDp = 48)
                assertTrue(device.click(unmuteAction.first, unmuteAction.second))
                awaitNativeAction(device, "videoMute", "Mute", enabled = true, minTargetDp = 48)
                awaitNativeAction(device, "videoPlayPause", "Play", enabled = true, minTargetDp = 48)
                // The pinned synthetic MP4 is one second of blue H.264. A
                // prepared decoder/control is not evidence of a visible frame.
                val frameDeadline = SystemClock.uptimeMillis() + 8_000
                var visibleBlue = false
                val stageBounds = requireNotNull(device.wait(Until.findObject(By.res("videoStage")), 8_000)).visibleBounds
                assertTrue("Video stage must have a visible viewport", stageBounds.width() > 0 && stageBounds.height() > 0)
                do {
                    val raw = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
                    try {
                        val bitmap = if (raw.config == Bitmap.Config.HARDWARE)
                            requireNotNull(raw.copy(Bitmap.Config.ARGB_8888, false)) else raw
                        try {
                            val pixel = bitmap.getPixel(stageBounds.centerX(), stageBounds.centerY())
                            visibleBlue = Color.blue(pixel) > 200 && Color.red(pixel) < 45 && Color.green(pixel) < 45
                        } finally { if (bitmap !== raw) bitmap.recycle() }
                    } finally { raw.recycle() }
                    if (!visibleBlue) SystemClock.sleep(200)
                } while (!visibleBlue && SystemClock.uptimeMillis() < frameDeadline)
                if (!visibleBlue) runCatching { captureVisualEvidence("video-frame-diagnostic", awaitIdle = false) }
                assertTrue("Prepared video must show its actual blue first frame", visibleBlue)
                captureVisualEvidence("sort-video-preview")
                val playback = awaitNativeAction(device, "videoPlayPause", "Play", enabled = true, minTargetDp = 48)
                assertTrue("Play must receive real touch", device.click(playback.first, playback.second))
                awaitText("0:01 / 0:01")
                awaitNativeAction(device, "videoPlayPause", "Play", enabled = true, minTargetDp = 48)
                captureVisualEvidence("sort-video-completed")
                val beforeStop = awaitNativeAction(device, "videoMute", "Mute", enabled = true, minTargetDp = 48)
                assertTrue(device.click(beforeStop.first, beforeStop.second))
                awaitNativeAction(device, "videoMute", "Unmute", enabled = true, minTargetDp = 48)
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                awaitText("Video preview")
                awaitNativeAction(device, "videoMute", "Unmute", enabled = true, minTargetDp = 48)
                awaitNativeAction(device, "videoPlayPause", "Play", enabled = true, minTargetDp = 48)
                awaitText("0:01 / 0:01")
                clickNavigateBack(device)
                assertNotNull(device.wait(Until.findObject(By.desc("Video thumbnail")), 12_000))
                // Repeated actual VideoView mount/release, separate from the
                // original playback/restore screenshot contract. Record bounded
                // process-level observations, never claim that a PSS delta proves
                // or disproves a leak. The same fixture must stay unmodified.
                fun videoResourceSample(): String {
                    val memory = android.os.Debug.MemoryInfo().also { android.os.Debug.getMemoryInfo(it) }
                    val fds = java.io.File("/proc/self/fd").list()?.size ?: -1
                    return "${memory.totalPss}:$fds"
                }
                val videoSamples = mutableListOf(videoResourceSample())
                repeat(4) {
                    val open = requireNotNull(device.wait(Until.findObject(By.textStartsWith("Play video")), 20_000))
                    open.click()
                    awaitText("Video preview")
                    awaitNativeAction(device, "videoPlayPause", "Play", enabled = true, minTargetDp = 48)
                    clickNavigateBack(device)
                    assertNotNull(device.wait(Until.findObject(By.desc("Video thumbnail")), 12_000))
                    assertTrue(device.wait(Until.gone(By.res("videoStage")), 8_000))
                    assertNull(dao.pendingFor(video.toString()))
                    videoSamples += videoResourceSample()
                }
                assertEquals(original[video], hash(video))
                android.util.Log.i("SPC_A05_PERF", "AUDIT_VIDEO_CYCLES_PASS cycles=4 " +
                    "samples_pss_kb_fds=${videoSamples.joinToString(",")}")
                // Real horizontal swipe queues the exact video, then Undo
                // restores it without changing any provider metadata or bytes.
                val x1 = (device.displayWidth * .2f).toInt()
                val x2 = (device.displayWidth * .84f).toInt()
                val y = device.displayHeight / 2
                assertTrue(device.swipe(x1, y, x2, y, 24))
                val queueDeadline = SystemClock.uptimeMillis() + 12_000L
                while (dao.pendingFor(video.toString()) == null && SystemClock.uptimeMillis() < queueDeadline)
                    SystemClock.sleep(150)
                assertEquals(pair.rightPath, dao.pendingFor(video.toString())?.destinationPath)
                try {
                    awaitText("Sorting completed")
                    awaitText("1 pending")
                } catch (failure: IllegalArgumentException) {
                    // Capture the actual failed terminal screen (not the earlier
                    // completed Video preview). Read the durable row and same
                    // Activity's gallery owner before the test tears them down.
                    runCatching { captureVisualEvidence("sort-video-terminal-diagnostic", awaitIdle = false) }
                    val row = dao.pendingFor(video.toString())
                    val state = runCatching {
                        var result = "owner unavailable"
                        scenario.onActivity { activity ->
                            val vm = androidx.lifecycle.ViewModelProvider(activity)[OrganizerViewModel::class.java]
                            val snapshot = vm.gallerySnapshot.value
                            val current = snapshot.photos.singleOrNull { it.uri == video }
                            val scope = vm.sortScope(key)
                            result = "revision=${snapshot.permissionRevision} galleryFailed=${snapshot.failed} " +
                                "videoFailed=${snapshot.videoFailed} exactVideo=${current != null} " +
                                "rowMatches=${current?.let { row?.matchesSource(it) }} " +
                                "folderMatches=${current?.let { scope?.containsFolder(it.volume, it.path) }} " +
                                "kind=${scope?.mediaType} range=${scope?.range}"
                        }
                        result
                    }.getOrElse { "owner observation failed: ${it.javaClass.simpleName}" }
                    val native = runCatching { nativeWindowEvidence("sortPhotoStage", "sortPhoto:", "sortPending") }
                        .getOrElse { it.javaClass.simpleName }
                    val diagnostic = "pending=${row != null} pendingState=${row?.operationState} $state $native"
                    Log.i("SPC_M07_GESTURE", "AUDIT_SORT_TERMINAL_FAILURE $diagnostic")
                    throw IllegalArgumentException(failure.message + "; " + diagnostic, failure)
                }
                captureVisualEvidence("sort-classified-empty")
                awaitText("Review pending").click()
                requireNotNull(device.wait(Until.findObject(By.res("reviewTile:$video")), 12_000))
                device.pressBack()
                awaitText("Sorting completed")
                requireNotNull(device.wait(Until.findObject(By.desc("Undo").enabled(true)), 12_000)).click()
                val undoDeadline = SystemClock.uptimeMillis() + 12_000L
                while (dao.pendingFor(video.toString()) != null && SystemClock.uptimeMillis() < undoDeadline)
                    SystemClock.sleep(150)
                assertNull("Undo must remove the video decision", dao.pendingFor(video.toString()))
                assertEquals(original[video], hash(video))
                requireNotNull(device.wait(Until.findObject(By.textStartsWith("Play video")), 20_000))
                openLocalDecisions()
                awaitText("Decide later").click()
                awaitText("No eligible media remaining")
                awaitText("1 deferred")
                awaitText("Revisit media")
                assertNull(dao.pendingFor(video.toString()))
                assertEquals(original[video], hash(video))
                captureVisualEvidence("sort-deferred-empty")
                requireNotNull(device.wait(Until.findObject(By.desc("Undo").enabled(true)), 12_000)).click()
                requireNotNull(device.wait(Until.findObject(By.textStartsWith("Play video")), 20_000))
                assertEquals("VIDEOS", context.getSharedPreferences("sort_scopes", Context.MODE_PRIVATE)
                    .getString("$key:mediaType", null))
                scenario.recreate()
                awaitText(album)
                awaitText("Last 7 days")
                awaitText("Videos")
                assertNotNull(device.wait(Until.findObject(By.textStartsWith("Play video")), 20_000))
                selectMediaType("All")
                assertNotNull(device.wait(Until.findObject(By.textStartsWith("2 remaining ·")), 20_000))
                captureVisualEvidence("sort-all-media-filter")
                assertOrdinarySwipeHasNoComparisonSearch(device)
                selectMediaType("Photos")
                assertNotNull(device.wait(Until.findObject(By.textStartsWith("1 remaining ·")), 20_000))
                awaitText(album)
                awaitText("Last 7 days")
                images.forEach {
                    assertNull(dao.pendingFor(it.toString()))
                    assertNull(dao.keptFor(it.toString()))
                    assertEquals(original[it], hash(it))
                }
                verifySingletonUnifiedCompareScope(device, catalog, other)
                images.forEach {
                    assertNull(dao.pendingFor(it.toString()))
                    assertNull(dao.keptFor(it.toString()))
                    assertEquals(original[it], hash(it))
                }
            }
            // The MP4 is separately owned: require genuine native write and
            // trash consent, cancellation, exact byte verification and restore.
            val before = metadata(video)
            val queuedVideo = decision(video, "Movies/SPCScopeVideo_$token/")
            db.dao().savePending(queuedVideo)
            val operations = MediaOperations(context, db.dao())
            fun writeRequest() = MediaStore.createWriteRequest(resolver, listOf(video)).intentSender
            assertEquals(Activity.RESULT_CANCELED, confirmSystemDialog(writeRequest(), approve = false))
            assertEquals(before, metadata(video))
            assertEquals(original[video], hash(video))
            assertEquals(queuedVideo, db.dao().pendingFor(video.toString()))
            assertEquals(Activity.RESULT_OK, confirmSystemDialog(writeRequest(), approve = true))
            val outcome = operations.executeAfterConsent(listOf(queuedVideo), false)
            assertEquals(outcome.lastError, 1, outcome.completed)
            assertEquals(queuedVideo.destinationPath, metadata(video).path)
            assertEquals(original[video], hash(video))
            assertNull(db.dao().pendingFor(video.toString()))
            val moved = metadata(video)
            val trash = decision(video).copy(target = "trash", destinationPath = null)
            db.dao().savePending(trash)
            assertEquals(Activity.RESULT_CANCELED, confirmSystemDialog(
                operations.prepareTrashRequest(listOf(trash)).intentSender, approve = false))
            assertFalse(isTrashed(video))
            assertEquals(trash, db.dao().pendingFor(video.toString()))
            assertEquals(Activity.RESULT_OK, confirmSystemDialog(
                operations.prepareTrashRequest(listOf(trash)).intentSender, approve = true))
            assertTrue(isTrashed(video))
            assertEquals(1, operations.executeAfterConsent(listOf(trash), true).completed)
            assertNull(db.dao().pendingFor(video.toString()))
            assertEquals(Activity.RESULT_OK, confirmSystemDialog(
                MediaStore.createTrashRequest(resolver, listOf(video), false).intentSender, approve = true))
            assertFalse(isTrashed(video))
            assertEquals(moved, metadata(video))
            assertEquals(original[video], hash(video))
        } finally {
            context.getSharedPreferences("sort_scopes", Context.MODE_PRIVATE).edit()
                .remove("$key:folders").remove("$key:range").remove("$key:mediaType")
                .remove("$key:includeSubfolders").commit()
            dao.removePending(listOf(video.toString()))
            dao.deletePair(pair.copy(id = id))
            db.dao().removePending(listOf(video.toString()))
            val cleaned = requireNotNull(resolver.call(fixtureProvider, "cleanup", video.toString(), null))
            assertEquals("Only the separate UID may clean its synthetic MP4", 1, cleaned.getInt("deleted"))
        }
    }

    @Test fun realActivitySwipeQueuesThenUndoRestoresExactlyOnePhoto() = runBlocking {
        val uri = create("m06_ui_swipe_${System.nanoTime()}.jpg")
        val dao = AppDatabase.get(context).dao()
        val pair = FolderPair(
            leftPath = "Pictures/SwipeM06Left/",
            rightPath = "Pictures/SwipeM06Right/",
            showLeftSource = false,
            showRightSource = false
        )
        val id = dao.savePair(pair)
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_IMAGES)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val pairTitle = findHomeNode(device, By.res("pairCard:$id"), "SwipeM06Left / SwipeM06Right")
                assertNotNull("Folder pair did not render in the actual Activity; " + foregroundSnapshot(device), pairTitle)
                assertNotNull(findHomeNode(device, By.res("folderPreview:${pair.leftPath}"), "Left destination"))
                assertNotNull(findHomeNode(device, By.res("folderPreview:${pair.rightPath}"), "Right destination"))
                captureVisualEvidence("home-populated")
                findHomeNode(device, By.res("pairSort:$id").enabled(true), "Exact pair sorting entry").click()
                SystemClock.sleep(1700)
                captureVisualEvidence("sort-photo")
                assertBlueSyntheticPhotoVisible("sort")
                val width = device.displayWidth
                val height = device.displayHeight
                assertTrue(device.swipe(
                    (width * 0.20f).toInt(), (height * 0.52f).toInt(),
                    (width * 0.84f).toInt(), (height * 0.52f).toInt(), 24
                ))
                val deadline = SystemClock.uptimeMillis() + 15000
                while (dao.pendingFor(uri.toString()) == null &&
                    SystemClock.uptimeMillis() < deadline) {
                    SystemClock.sleep(200)
                }
                assertNotNull("Swipe must persist one queued MediaStore URI",
                    dao.pendingFor(uri.toString()))
                val undo = device.wait(Until.findObject(By.desc("Undo").enabled(true)), 12000)
                assertNotNull("Undo must appear after a durable swipe", undo)
                captureVisualEvidence("sort-undo")
                undo!!.click()
                val undoDeadline = SystemClock.uptimeMillis() + 15000
                while (dao.pendingFor(uri.toString()) != null &&
                    SystemClock.uptimeMillis() < undoDeadline) {
                    SystemClock.sleep(200)
                }
                assertNull("Undo must restore queue without modifying image bytes",
                    dao.pendingFor(uri.toString()))
                assertEquals(origin, metadata(uri).path)
                println("M06_UI_SWIPE_UNDO real Activity verified")
            }
        } finally {
            dao.deletePair(pair.copy(id = id))
            dao.removePending(listOf(uri.toString()))
        }
    }

    @Test fun phaseTwoVerticalDiagonalAndKeepTrashGesturesPreserveMedia() = runBlocking {
        fun stage(label: String) { Log.i("SPC_M07_GESTURE", label) }
        stage("begin fixture setup")
        val token = System.nanoTime()
        val shades = listOf(Color.BLUE, Color.GREEN, Color.RED)
        val images = shades.mapIndexed { i, shade ->
            create("m07_browse_${token}_$i.jpg", shade = shade)
        }
        val expectedShade = images.zip(shades).toMap()
        val originalHashes = images.associateWith { hash(it) }
        val originalMetadata = images.associateWith { metadata(it) }
        val database = AppDatabase.get(context)
        val dao = database.dao()
        val keepKey = "keep-trash"
        val previousKeepCursor = dao.progressFor(keepKey)
        val pair = FolderPair(leftPath = "Pictures/M07BrowseLeft/", rightPath = "Pictures/M07BrowseRight/")
        val pairId = dao.savePair(pair)
        val pairKey = "pair:$pairId"
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        try {
            automation.grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_IMAGES)
            val ordered = MediaCatalog(context).loadPhotos().filter { it.uri in images }
            assertEquals(3, ordered.size)
            fun cursor(key: String, index: Int): SortProgress {
                val photo = ordered[index]
                return SortProgress(key, photo.chronologicalMs, photo.id, photo.volume)
            }
            dao.saveProgress(cursor(pairKey, 0))
            dao.saveProgress(cursor(keepKey, 0))

            fun awaitReady(index: Int): NativeNodeSnapshot {
                val tag = "sortPhoto:${ordered[index].uri}"
                val deadline = SystemClock.uptimeMillis() + 12_000L
                var previous: NativeNodeSnapshot? = null
                var last: NativeNodeSnapshot? = null
                do {
                    last = freshNativeNodes(setOf(tag))[tag]
                    if (last != null && last.enabled && last.stateDescription == "Ready to swipe" &&
                        last.bounds.centerX() in 0 until device.displayWidth &&
                        last.bounds.centerY() in 0 until device.displayHeight) {
                        if (last == previous) return last
                        previous = last
                    } else previous = null
                    SystemClock.sleep(150)
                } while (SystemClock.uptimeMillis() < deadline)
                runCatching { captureVisualEvidence("sort-held-choice-diagnostic", awaitIdle = false) }
                throw AssertionError("Current photo $index expected $tag never became swipe-ready: $last; " +
                    nativeWindowEvidence("sortPhoto:", "sortChoice:") + "; " + foregroundSnapshot(device))
            }
            fun awaitShade(index: Int, label: String) {
                stage("await frame: $label")
                awaitReady(index)
                val shade = expectedShade.getValue(ordered[index].uri)
                val deadline = SystemClock.uptimeMillis() + 12_000
                var lastPixel = Color.BLACK
                do {
                    // Sample actual display pixels directly; avoid encoding and
                    // decoding a full-screen PNG on every polling iteration.
                    val captured = automation.takeScreenshot()
                    if (captured != null) {
                        try {
                            val bitmap = if (captured.config == Bitmap.Config.HARDWARE)
                                captured.copy(Bitmap.Config.ARGB_8888, false) else captured
                            if (bitmap != null) {
                                try {
                                    lastPixel = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
                                    if (kotlin.math.abs(Color.red(lastPixel) - Color.red(shade)) < 65 &&
                                        kotlin.math.abs(Color.green(lastPixel) - Color.green(shade)) < 65 &&
                                        kotlin.math.abs(Color.blue(lastPixel) - Color.blue(shade)) < 65) {
                                        stage("frame verified: $label")
                                        return
                                    }
                                } finally { if (bitmap !== captured) bitmap.recycle() }
                            }
                        } finally { captured.recycle() }
                    }
                    SystemClock.sleep(350)
                } while (SystemClock.uptimeMillis() < deadline)
                fail("$label expected decoded shade $shade, got $lastPixel")
            }
            suspend fun awaitCursor(key: String, index: Int) {
                val deadline = SystemClock.uptimeMillis() + 12_000
                while (dao.progressFor(key) != cursor(key, index) &&
                    SystemClock.uptimeMillis() < deadline) SystemClock.sleep(150)
                assertEquals("Cursor $key index $index", cursor(key, index), dao.progressFor(key))
                stage("cursor verified: $key index $index")
            }
            fun swipe(x0: Float, y0: Float, x1: Float, y1: Float) {
                assertTrue(device.swipe(
                    (device.displayWidth * x0).toInt(), (device.displayHeight * y0).toInt(),
                    (device.displayWidth * x1).toInt(), (device.displayHeight * y1).toInt(), 24
                ))
            }
            suspend fun assertNoDecisions() {
                images.forEach {
                    assertNull(dao.pendingFor(it.toString()))
                    assertNull(dao.keptFor(it.toString()))
                }
            }

            stage("launch MainActivity")
            ActivityScenario.launch(MainActivity::class.java).use {
                assertNotNull(findHomeNode(device, By.res("folderPreview:${pair.leftPath}"), "Expected Home destination"))
                stage("enter folder sort")
                findHomeNode(device, By.res("pairSort:$pairId").enabled(true), "Gesture pair sorting entry").click()
                awaitShade(0, "pair start")
                // Representative short one-handed gesture on a tall viewport.
                val compactTravel = device.displayWidth * .26f / device.displayHeight
                swipe(.5f, .62f, .5f, .62f - compactTravel)
                awaitShade(1, "vertical up")
                awaitCursor(pairKey, 1)
                captureVisualEvidence("sort-vertical-next")
                swipe(.5f, .38f, .5f, .38f + compactTravel)
                awaitShade(0, "vertical down")
                awaitCursor(pairKey, 0)
                captureVisualEvidence("sort-vertical-previous")
                // Vertical displacement dominates in physical pixels, despite
                // horizontal travel beyond the ordinary assignment threshold.
                swipe(.3f, .72f, .65f, .28f)
                awaitShade(1, "diagonal up")
                awaitCursor(pairKey, 1)
                // The permanent header now has a standalone exact name.
                // Verify absence of the transient choice on the current card,
                // not absence of the valid stationary destination label.
                val diagonalStage = awaitReady(1).bounds
                val header = requireNotNull(device.wait(Until.findObject(By.res("sortRightDestination")), 5_000))
                assertEquals("M07BrowseRight", header.text)
                assertTrue("Stationary destination must precede the photo", header.visibleBounds.bottom <= diagonalStage.top)
                awaitNeutralSwipeTitle(ordered[1].uri, diagonalStage, "Ready to swipe")
                captureVisualEvidence("sort-diagonal-next")
                assertNoDecisions()
                requireNotNull(device.wait(Until.findObject(By.desc("Close sorting")), 8_000)).click()
                assertNotNull(device.wait(Until.findObject(By.text("Keep / Trash")), 12_000))
                stage("enter Keep / Trash")
                findHomeNode(device, By.res("homeKeepTrash"), "Keep / Trash").click()
                awaitShade(0, "keep/trash start")
                swipe(.5f, .62f, .5f, .62f - compactTravel)
                awaitShade(1, "keep/trash short up")
                awaitCursor(keepKey, 1)
                swipe(.5f, .38f, .5f, .38f + compactTravel)
                awaitShade(0, "keep/trash short down")
                awaitCursor(keepKey, 0)
                assertNoDecisions()

                fun heldChoice(index: Int, right: Boolean) {
                    val viewport = awaitReady(index).bounds
                    val uri = ordered[index].uri
                    stage("held gesture: index=$index right=$right viewport=$viewport")
                    val x = viewport.exactCenterX()
                    val y = viewport.exactCenterY()
                    val width = viewport.width().toFloat()
                    val sign = if (right) 1f else -1f
                    val downTime = SystemClock.uptimeMillis()
                    fun inject(action: Int, atX: Float) {
                        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, atX, y, 0)
                        try {
                            event.source = InputDevice.SOURCE_TOUCHSCREEN
                            assertTrue(automation.injectInputEvent(event, true))
                        } finally { event.recycle() }
                    }
                    var pointerDown = false
                    try {
                        inject(MotionEvent.ACTION_DOWN, x)
                        pointerDown = true
                        // Cross touch slop promptly; a delayed first movement can
                        // instead trigger the intentional photo-information hold.
                        inject(MotionEvent.ACTION_MOVE, x + sign * width * .09f)
                        stage("held first move: ${SystemClock.uptimeMillis() - downTime}ms after down")
                        for (step in 3..5) {
                            SystemClock.sleep(65)
                            inject(MotionEvent.ACTION_MOVE, x + sign * width * step * .045f)
                        }
                        val label = if (right) "Keep" else "Trash"
                        awaitHeldSwipeTitle(uri, label, viewport)
                        stage("capture held overlay: $label")
                        // Do not wait for UI idle while the native pointer remains down.
                        captureVisualEvidence(if (right) "keep-held" else "trash-held", awaitIdle = false)
                        val finish = x + sign * width * .35f
                        inject(MotionEvent.ACTION_MOVE, finish)
                        inject(MotionEvent.ACTION_UP, finish)
                        pointerDown = false
                    } finally {
                        if (pointerDown) inject(MotionEvent.ACTION_CANCEL, x)
                    }
                }

                heldChoice(index = 0, right = true)
                awaitShade(1, "after Keep")
                awaitCursor(keepKey, 1)
                assertNotNull(dao.keptFor(ordered[0].uri.toString()))
                assertNull(dao.pendingFor(ordered[0].uri.toString()))
                captureVisualEvidence("keep-settled")
                heldChoice(index = 1, right = false)
                awaitShade(2, "after Trash")
                awaitCursor(keepKey, 2)
                assertEquals("trash", dao.pendingFor(ordered[1].uri.toString())?.target)
                assertNull(dao.keptFor(ordered[1].uri.toString()))
                captureVisualEvidence("trash-settled")
                assertNull(dao.pendingFor(ordered[2].uri.toString()))
                assertNull(dao.keptFor(ordered[2].uri.toString()))
                assertEquals(cursor(pairKey, 1), dao.progressFor(pairKey))
                images.forEach {
                    assertEquals(originalHashes[it], hash(it))
                    assertEquals(originalMetadata[it], metadata(it))
                }
                stage("all gesture and media invariants verified")
                println("M07_VERTICAL_DIAGONAL_KEEP_TRASH actual gestures and media invariants verified")
            }
        } finally {
            stage("cleanup fixture state")
            dao.removePending(images.map { it.toString() })
            images.forEach { dao.removeKept(it.toString()) }
            dao.deletePair(pair.copy(id = pairId))
            database.openHelper.writableDatabase.execSQL(
                "DELETE FROM sort_progress WHERE modeKey = ?", arrayOf(pairKey))
            if (previousKeepCursor != null) dao.saveProgress(previousKeepCursor)
            else database.openHelper.writableDatabase.execSQL(
                "DELETE FROM sort_progress WHERE modeKey = ?", arrayOf(keepKey))
        }
    }

    @Test fun scrolledReviewReturnsToExactGridOffsetAfterPreview() = runBlocking {
        val token = System.nanoTime()
        val pair = FolderPair(
            leftPath = "Pictures/M07ScrollLeft$token/",
            rightPath = "Pictures/M07ScrollRight$token/"
        )
        val dao = AppDatabase.get(context).dao()
        val pairId = dao.savePair(pair)
        // Distinct synthetic colors for all 30 tiles detect horizontal
        // identity swaps as well as any changed vertical offset.
        val shades = List(30) { index ->
            Color.rgb(40 + (index % 5) * 40, 50 + (index / 5) * 32, 200)
        }
        val images = shades.mapIndexed { index, shade ->
            create("m07_scroll_${token}_$index.jpg", shade = shade)
        }
        val entries = images.mapIndexed { index, uri ->
            decision(uri, pair.rightPath).copy(queuedAt = index.toLong())
        }
        val originalHashes = images.associateWith { hash(it) }
        val originalMetadata = images.associateWith { metadata(it) }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        try {
            entries.forEach { dao.savePending(it) }
            instrumentation.uiAutomation.grantRuntimePermission(
                context.packageName, Manifest.permission.READ_MEDIA_IMAGES)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                requireNotNull(findHomeNode(device, By.res("folderPreview:${pair.rightPath}"), "Expected Home destination")).click()
                assertNotNull(device.wait(Until.findObject(By.text("30 pending photos")), 12_000))
                val initial = awaitReviewGridFrame(device, shades)
                val pitch = initial.rowStarts[2] - initial.rowStarts[1]
                assertTrue("Review row spacing must be positive", pitch > 0)
                val x = initial.bounds.centerX()
                val y = initial.bounds.top + initial.bounds.height() * 3 / 4
                assertNotNull(device.wait(Until.findObject(By.text("Select")), 8_000))
                device.executeShellCommand("input swipe $x $y $x ${y - initial.bounds.height() / 3} 220")
                assertNotNull("Scroll must not enter selection mode",
                    device.wait(Until.findObject(By.text("Select")), 8_000))
                var scrolled = awaitReviewGridFrame(device, shades)
                fun phase(frame: ReviewGridFrame): Int {
                    val delta = kotlin.math.abs(frame.rowStarts[1] - initial.rowStarts[1]) % pitch
                    return minOf(delta, pitch - delta)
                }
                if (phase(scrolled) <= 12) {
                    device.executeShellCommand("input swipe $x $y $x ${y - pitch / 3} 180")
                    assertNotNull("Offset adjustment must remain in browse mode",
                        device.wait(Until.findObject(By.text("Select")), 8_000))
                    scrolled = awaitReviewGridFrame(device, shades)
                }
                assertTrue("Test must exercise a nonzero intra-row scroll offset",
                    phase(scrolled) > 12)
                assertNotEquals("The viewport must have actually scrolled", initial.hash, scrolled.hash)
                captureVisualEvidence("review-scrolled-before")
                val before = awaitReviewGridFrame(device, shades)
                assertTrue("Settled offset must remain nonzero", phase(before) > 12)
                assertNotEquals("Settled viewport must remain scrolled", initial.hash, before.hash)
                val targetY = before.rowStarts[1] + pitch / 2
                assertTrue(targetY in before.bounds.top until before.bounds.bottom)
                assertTrue(device.click(before.bounds.centerX(), targetY))
                assertNotNull("Tap must open Preview before testing offset restoration",
                    device.wait(Until.findObject(By.res("albumPreview")), 12_000))
                assertNotNull(device.wait(Until.findObject(By.desc("Photo")), 12_000))
                clickNavigateBack(device)
                assertNotNull(device.wait(Until.findObject(By.text("30 pending photos")), 12_000))
                // Require the exact same raw pixels and viewport coordinates,
                // including partial rows. Bounded wait permits fresh bitmap
                // delivery, not an approximate or shifted restoration.
                captureVisualEvidence("review-scrolled-return-diagnostic")
                val after = awaitReviewGridFrame(device, shades, before)
                assertEquals("Exact decoded grid must survive Preview", before, after)
                captureVisualEvidence("review-scrolled-return")
                assertNotNull(device.wait(Until.findObject(By.text("Select")), 8_000))
                // Exercise actual Activity configuration change after the
                // original exact pixel-offset assertion. No physical mutation.
                val originalOrientation = AtomicInteger()
                scenario.onActivity { originalOrientation.set(it.requestedOrientation) }
                val windows = mutableListOf<String>()
                fun awaitOrientation(orientation: Int, landscape: Boolean) {
                    val deadline = SystemClock.uptimeMillis() + 15_000L
                    var actual = 0
                    do {
                        scenario.onActivity { activity -> actual = activity.resources.configuration.orientation }
                        if (actual == orientation && (device.displayWidth > device.displayHeight) == landscape) break
                        SystemClock.sleep(150)
                    } while (SystemClock.uptimeMillis() < deadline)
                    assertEquals("Requested Activity orientation not applied", orientation, actual)
                    assertEquals("Actual display aspect did not rotate", landscape,
                        device.displayWidth > device.displayHeight)
                }
                // The independent rotation oracle is exact retained owner URI
                // membership + native tri-state + actual enabled/disabled Move(N).
                // A virtual Text node can be pruned even in an empty selection.
                // Keep its observation separate; missing never means label PASS.
                val countNodes = mutableListOf<String>()
                fun verifySelectionWindow(expected: Set<String>): Pair<Int, Int> {
                    try {
                        awaitNativeAction(device, "reviewSelectionToggle", "Done", enabled = true, stableForMs = 300L)
                        val selectAll = awaitReviewSelectAllState(device, expected.isNotEmpty())
                        awaitReviewExecute(device, isTrash = false, count = expected.size)
                        scenario.onActivity { activity ->
                            val keys = androidx.lifecycle.ViewModelProvider(activity)[OrganizerViewModel::class.java]
                                .reviewSelection.value.keys
                            assertEquals("Exact retained selection identities", expected, keys)
                        }
                        val count = freshNativeNodes(setOf("reviewSelectionCount"))["reviewSelectionCount"]
                        if (count != null) assertEquals("${expected.size} selected", count.text)
                        countNodes += "${expected.size}:${if (count == null) "not-exposed" else "exact"}"
                        return selectAll
                    } catch (failure: AssertionError) {
                        val owner = reviewOwnerDiagnostic(scenario, expected)
                        Log.i("SPC_M07_GESTURE", "AUDIT_REVIEW_SELECT_FAILURE step=rotation-window $owner")
                        runCatching { captureVisualEvidence("review-rotation-selection-diagnostic", awaitIdle = false) }
                        throw AssertionError(failure.message + "; " + owner, failure)
                    }
                }
                fun verifySelectedWindow() {
                    assertNotNull(device.wait(Until.findObject(By.res("reviewTotalCount").text("30 pending photos")), 12_000))
                    val selectAll = verifySelectionWindow(images.map { it.toString() }.toSet())
                    val grid = requireNotNull(device.wait(Until.findObject(By.res("reviewGrid")), 12_000)).visibleBounds
                    assertTrue("Review grid must remain usable", grid.width() > 0 && grid.height() > 0)
                    assertTrue("Selection control outside display", selectAll.first in 0 until device.displayWidth &&
                        selectAll.second in 0 until device.displayHeight)
                    windows += "${device.displayWidth}x${device.displayHeight}:${grid.width()}x${grid.height()}"
                }
                val toggle = awaitNativeAction(device, "reviewSelectionToggle", "Select", enabled = true, stableForMs = 300L)
                assertTrue(device.click(toggle.first, toggle.second))
                verifySelectionWindow(emptySet())
                clickReviewSelectAll(device, false)
                verifySelectedWindow()
                try {
                    scenario.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
                    awaitOrientation(android.content.res.Configuration.ORIENTATION_LANDSCAPE, true)
                    verifySelectedWindow()
                    scenario.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
                    awaitOrientation(android.content.res.Configuration.ORIENTATION_PORTRAIT, false)
                    verifySelectedWindow()
                    val done = awaitNativeAction(device, "reviewSelectionToggle", "Done", enabled = true)
                    assertTrue(device.click(done.first, done.second))
                    awaitNativeAction(device, "reviewSelectionToggle", "Select", enabled = true)
                    // Physical edge gesture only when the real emulator is in
                    // gesture navigation. Never turn on a different global mode
                    // or mistake an ordinary KEYCODE_BACK for predictive progress.
                    val navMode = device.executeShellCommand("settings get secure navigation_mode").trim()
                    val leftInset = AtomicInteger()
                    scenario.onActivity { activity ->
                        leftInset.set(activity.window.decorView.rootWindowInsets
                            ?.getInsets(WindowInsets.Type.systemGestures())?.left ?: 0)
                    }
                    val safeMode = if (navMode in setOf("0", "1", "2")) navMode else "unknown"
                    if (navMode == "2" && leftInset.get() > 0) {
                        fun gridBounds(): Rect? = freshNativeNodes(setOf("reviewGrid"))["reviewGrid"]?.bounds
                        val neutral = requireNotNull(gridBounds()) { "Native Review grid missing before Back gesture" }
                        fun injectBack(action: Int, x: Float, y: Float, downTime: Long) {
                            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
                            try {
                                event.source = InputDevice.SOURCE_TOUCHSCREEN
                                assertTrue("Android refused Back pointer action=$action",
                                    instrumentation.uiAutomation.injectInputEvent(event, true))
                            } finally { event.recycle() }
                        }
                        fun gesture(cancel: Boolean): Int {
                            val startX = 1f
                            val y = device.displayHeight / 2f
                            val down = SystemClock.uptimeMillis()
                            var active = true
                            var x = startX
                            var shrink = 0
                            injectBack(MotionEvent.ACTION_DOWN, x, y, down)
                            try {
                                for (step in 1..8) {
                                    SystemClock.sleep(45)
                                    x = startX + device.displayWidth * .5f * step / 8f
                                    injectBack(MotionEvent.ACTION_MOVE, x, y, down)
                                }
                                val deadline = SystemClock.uptimeMillis() + 2000L
                                do {
                                    val held = gridBounds()
                                    if (held != null) {
                                        shrink = maxOf(shrink, neutral.width() - held.width(),
                                            neutral.height() - held.height())
                                    }
                                    if (shrink >= 2) break
                                    SystemClock.sleep(100)
                                } while (SystemClock.uptimeMillis() < deadline)
                                injectBack(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP,
                                    x, y, down)
                                active = false
                            } finally {
                                if (active) injectBack(MotionEvent.ACTION_CANCEL, x, y, down)
                            }
                            return shrink
                        }
                        val cancelledShrink = gesture(cancel = true)
                        assertNotNull("Cancelled Back must keep the actual Review route",
                            device.wait(Until.findObject(By.res("reviewTotalCount").text("30 pending photos")), 12_000))
                        val restoreDeadline = SystemClock.uptimeMillis() + 6000L
                        var restored = gridBounds()
                        while (restored != neutral && SystemClock.uptimeMillis() < restoreDeadline) {
                            SystemClock.sleep(100)
                            restored = gridBounds()
                        }
                        assertEquals("Cancelled Back must restore original grid bounds", neutral, restored)
                        entries.forEach { assertEquals(it, dao.pendingFor(it.photoUri)) }
                        val committedShrink = gesture(cancel = false)
                        val destinationAfterGesture = requireNotNull(findHomeNode(device,
                            By.res("folderPreview:${pair.rightPath}"), "Original destination after committed edge Back"))
                        entries.forEach { assertEquals(it, dao.pendingFor(it.photoUri)) }
                        destinationAfterGesture.click()
                        assertNotNull(device.wait(Until.findObject(By.res("reviewTotalCount").text("30 pending photos")), 12_000))
                        awaitNativeAction(device, "reviewSelectionToggle", "Select", enabled = true)
                        android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_PREDICTIVE_BACK_OBSERVED " +
                            "mode=$safeMode left_inset=$leftInset cancel_route_retained=true cancel_bounds_restored=true " +
                            "commit_home=true cancel_shrink_px=$cancelledShrink commit_shrink_px=$committedShrink " +
                            "progress_observed=${cancelledShrink >= 2 && committedShrink >= 2}")
                    } else {
                        android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_PREDICTIVE_BACK_OBSERVED " +
                            "mode=$safeMode left_inset=$leftInset gesture=NOT_RUN")
                    }
                    // pressBack() also waits for a WINDOW_CONTENT_CHANGED event.
                    // Send the system key once and separately require its actual
                    // destination, not an incidental accessibility event.
                    assertTrue("Android refused Back key input", device.pressKeyCode(android.view.KeyEvent.KEYCODE_BACK))
                    requireNotNull(findHomeNode(device, By.res("folderPreview:${pair.rightPath}"), "Original destination after system Back"))
                    entries.forEach { assertEquals(it, dao.pendingFor(it.photoUri)) }
                    android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_REVIEW_ROTATION_PASS " +
                        "windows=${windows.joinToString(",")} selected=30 system_back=true queue_unchanged=true " +
                        "native_count_nodes=${countNodes.joinToString(",")}")
                } finally {
                    scenario.onActivity { it.requestedOrientation = originalOrientation.get() }
                }
            }
            entries.forEach { assertEquals(it, dao.pendingFor(it.photoUri)) }
            images.forEach {
                assertEquals(originalHashes[it], hash(it))
                assertEquals(originalMetadata[it], metadata(it))
            }
        } finally {
            dao.removePending(images.map { it.toString() })
            dao.deletePair(pair.copy(id = pairId))
        }
    }


    @Test fun pendingAlbumPagesAndLiveFolderCoversStayReadOnlyAndCurrent() = runBlocking {
        val token = System.nanoTime()
        val shades = listOf(Color.BLUE, Color.RED, Color.GREEN)
        val images = shades.mapIndexed { index, shade ->
            create("album_${token}_$index.jpg", shade = shade)
        }
        val pair = FolderPair(leftPath = "Pictures/AlbumL$token/", rightPath = "Pictures/AlbumR$token/")
        val dao = AppDatabase.get(context).dao()
        val pairId = dao.savePair(pair)
        val entries = images.mapIndexed { index, uri ->
            decision(uri, if (index < 2) pair.leftPath else pair.rightPath)
                .copy(queuedAt = index.toLong())
        }
        val original = images.associateWith(::metadata)
        val fingerprints = images.associateWith(::hash)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        try {
            entries.forEach { dao.savePending(it) }
            ActivityScenario.launch(MainActivity::class.java).use {
                fun node(text: String) = requireNotNull(device.wait(Until.findObject(By.text(text)), 12_000)) {
                    "Missing album state: $text"
                }
                fun colorAt(x: Int, y: Int): Int {
                    val raw = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                    try {
                        val bitmap = if (raw.config == Bitmap.Config.HARDWARE)
                            requireNotNull(raw.copy(Bitmap.Config.ARGB_8888, false)) else raw
                        try { return bitmap.getPixel(x, y) }
                        finally { if (bitmap !== raw) bitmap.recycle() }
                    } finally { raw.recycle() }
                }
                fun matches(actual: Int, expected: Int) =
                    kotlin.math.abs(Color.red(actual) - Color.red(expected)) < 65 &&
                    kotlin.math.abs(Color.green(actual) - Color.green(expected)) < 65 &&
                    kotlin.math.abs(Color.blue(actual) - Color.blue(expected)) < 65
                fun awaitColor(label: String, expected: Int, point: () -> Pair<Int, Int>) {
                    val deadline = SystemClock.uptimeMillis() + 12_000
                    var actual = Color.BLACK
                    do {
                        val (x, y) = point()
                        actual = colorAt(x, y)
                        if (matches(actual, expected)) return
                        SystemClock.sleep(150)
                    } while (SystemClock.uptimeMillis() < deadline)
                    if (label.contains("cover")) runCatching {
                        captureVisualEvidence("home-cover-diagnostic", awaitIdle = false)
                    }
                    fail("$label expected $expected, saw $actual")
                }
                fun coverPoint(path: String, pending: Int): Pair<Int, Int> {
                    val cardTag = "folderPreview:$path"
                    val coverTag = "folderCover:$path"
                    val pathTag = "folderPath:$path"
                    val pendingTag = "folderPending:$path"
                    // Locate the exact current destination, then read the
                    // card/cover/list together. Independent UiObject2 bounds
                    // can refer to different generations during recomposition.
                    try {
                        findHomeNode(device, By.res(coverTag), "Exact visible cover for $path")
                    } catch (failure: Throwable) {
                        runCatching { captureVisualEvidence("home-cover-diagnostic", awaitIdle = false) }
                        throw failure
                    }
                    val deadline = SystemClock.uptimeMillis() + 8_000L
                    var previous: List<NativeNodeSnapshot>? = null
                    var diagnostic = "No fresh native nodes"
                    do {
                        val nodes = freshNativeNodes(setOf(cardTag, coverTag, pathTag, pendingTag, "homeList"))
                        val card = nodes[cardTag]
                        val thumb = nodes[coverTag]
                        val pathNode = nodes[pathTag]
                        val pendingNode = nodes[pendingTag]
                        val list = nodes["homeList"]
                        diagnostic = "card=$card; cover=$thumb; path=$pathNode; pending=$pendingNode; list=$list"
                        if (card != null && thumb != null && list != null &&
                            pathNode != null && pendingNode != null &&
                            card.enabled && card.clickable &&
                            pathNode.text == path && pendingNode.text == "$pending pending" &&
                            thumb.stateDescription == (if (pending == 0) "Empty cover" else "Folder cover")) {
                            val viewport = list.bounds
                            fun inCard(node: NativeNodeSnapshot): Boolean {
                                val x = node.bounds.centerX()
                                val y = node.bounds.centerY()
                                return card.bounds.contains(x, y) && viewport.contains(x, y)
                            }
                            val x = thumb.bounds.centerX()
                            val y = thumb.bounds.centerY()
                            val area = Rect(thumb.bounds)
                            // The sampling point must be in the actual visible
                            // intersection. A clipped edge need not be fully
                            // contained by the accessibility card rectangle.
                            if (inCard(pathNode) && inCard(pendingNode) &&
                                area.intersect(card.bounds) && area.intersect(viewport) &&
                                area.contains(x, y) && x in 0 until device.displayWidth &&
                                y in 0 until device.displayHeight) {
                                val current = listOf(card, thumb, pathNode, pendingNode, list)
                                if (current == previous) return x to y
                                previous = current
                            } else previous = null
                        } else previous = null
                        SystemClock.sleep(150)
                    } while (SystemClock.uptimeMillis() < deadline)
                    runCatching { captureVisualEvidence("home-cover-diagnostic", awaitIdle = false) }
                    throw AssertionError("Could not obtain current cover bounds for $path ($pending pending): $diagnostic; " +
                        foregroundSnapshot(device))
                }
                fun pagePoint() = device.displayWidth / 2 to device.displayHeight / 2
                fun pageSwipe(left: Boolean) {
                    val x = (device.displayWidth * if (left) .8f else .2f).toInt()
                    val end = (device.displayWidth * if (left) .2f else .8f).toInt()
                    val y = device.displayHeight / 2
                    assertTrue("Album swipe injection failed", device.swipe(x, y, end, y, 24))
                }

                // Pending photos exist outside these as-yet-uncreated destination
                // folders. The card must show the newest current queued image.
                awaitColor("left cover", Color.RED) { coverPoint(pair.leftPath, 2) }
                awaitColor("right cover", Color.GREEN) { coverPoint(pair.rightPath, 1) }
                captureVisualEvidence("home-live-covers")
                findHomeNode(device, By.res("folderPreview:${pair.leftPath}"), "Left album destination").click()
                node("2 pending photos")
                val blueTile = awaitBlueReviewTile(device, images.first(), "album-first")
                assertTrue(device.click(blueTile.centerX(), blueTile.centerY()))
                node("1/2")
                awaitColor("album first", Color.BLUE, ::pagePoint)
                captureVisualEvidence("album-first")
                pageSwipe(left = true)
                node("2/2")
                awaitColor("album second", Color.RED, ::pagePoint)
                captureVisualEvidence("album-next")
                pageSwipe(left = true)
                node("2/2")
                pageSwipe(left = false)
                node("1/2")
                awaitColor("album previous", Color.BLUE, ::pagePoint)
                pageSwipe(left = false)
                node("1/2")
                clickNavigateBack(device)
                node("2 pending photos")
                node("Select")
                entries.forEach { assertEquals(it, dao.pendingFor(it.photoUri)) }
                images.forEach {
                    assertEquals(original[it], metadata(it))
                    assertEquals(fingerprints[it], hash(it))
                }
                clickNavigateBack(device)
                // First observe the returned Home and existing cover. Back
                // injection alone does not establish that the route settled.
                awaitColor("left cover after returning Home", Color.RED) { coverPoint(pair.leftPath, 2) }
                // Observe live Room-driven cover changes without restarting.
                dao.removePending(listOf(entries[1].photoUri))
                awaitColor("left cover after removal", Color.BLUE) { coverPoint(pair.leftPath, 1) }
                dao.removePending(listOf(entries[0].photoUri))
                val clearDeadline = SystemClock.uptimeMillis() + 12_000
                var cleared = false
                do {
                    val (x, y) = coverPoint(pair.leftPath, 0)
                    val color = colorAt(x, y)
                    // coverPoint verified the empty state of this exact
                    // path, not an unrelated folder icon elsewhere on Home.
                    if (!matches(color, Color.BLUE) && !matches(color, Color.RED)) {
                        cleared = true
                        break
                    }
                    SystemClock.sleep(150)
                } while (SystemClock.uptimeMillis() < clearDeadline)
                if (!cleared) runCatching { captureVisualEvidence("home-cover-diagnostic", awaitIdle = false) }
                assertTrue("Empty destination must clear the stale cover", cleared)
                awaitColor("right cover unchanged", Color.GREEN) { coverPoint(pair.rightPath, 1) }
                captureVisualEvidence("home-cover-cleared")
                assertNull(dao.pendingFor(entries[0].photoUri))
                assertNull(dao.pendingFor(entries[1].photoUri))
                assertEquals(entries[2], dao.pendingFor(entries[2].photoUri))
                images.forEach {
                    assertEquals(original[it], metadata(it))
                    assertEquals(fingerprints[it], hash(it))
                }
            }
        } finally {
            dao.removePending(images.map { it.toString() })
            dao.deletePair(pair.copy(id = pairId))
        }
    }

    /**
     * Independent service-driven Review probe on disposable synthetic media.
     * Keep TalkBack running while observing native focus. Do not equate event
     * payloads with audible speech, or perform the positive Move confirmation.
     */
    private fun auditTalkBackReview() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = requireNotNull(instrumentation.getUiAutomation(
            android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES))
        val component = "com.google.android.marvin.talkback/.TalkBackService"
        val manager = requireNotNull(context.getSystemService(android.view.accessibility.AccessibilityManager::class.java))
        fun shell(command: String): String =
            android.os.ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command))
                .bufferedReader().use { it.readText().trim() }
        val oldServices = shell("settings get secure enabled_accessibility_services")
        val oldEnabled = shell("settings get secure accessibility_enabled")
        assertTrue("Disposable guest must start without another enabled service",
            oldServices == "null" || oldServices.isEmpty())
        fun restore(key: String, value: String) {
            if (value == "null") shell("settings delete secure $key")
            else shell("settings put secure $key '$value'")
            assertEquals("Restore guest accessibility setting $key", value,
                shell("settings get secure $key"))
        }
        fun serviceActive(): Boolean =
            manager.isEnabled && manager.isTouchExplorationEnabled &&
                manager.getEnabledAccessibilityServiceList(
                    android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                    .any { android.content.ComponentName.unflattenFromString(it.id) ==
                        android.content.ComponentName.unflattenFromString(component) }
        fun awaitState(label: String, timeout: Long = 12_000, predicate: () -> Boolean) {
            val end = SystemClock.uptimeMillis() + timeout
            while (SystemClock.uptimeMillis() < end) {
                if (predicate()) return
                SystemClock.sleep(150)
            }
            val root = freshNativeRoot(automation)
            val pkg = try { root?.packageName?.toString() } finally { root?.recycle() }
            error("$label not observed; activePackage=$pkg serviceActive=${serviceActive()}")
        }
        data class Focus(val tag: String, val label: String, val role: String,
            val bounds: Rect, val actionable: Boolean, val visible: Boolean) {
            val key: String get() = "$tag|$label|$role|$bounds"
        }
        fun focus(): Focus? {
            val root = freshNativeRoot(automation) ?: return null
            try {
                if (root.packageName?.toString() != context.packageName) return null
                val node = root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY) ?: return null
                try {
                    val bounds = Rect().also { node.getBoundsInScreen(it) }
                    var tag = node.viewIdResourceName.orEmpty()
                    var actionable = node.isClickable && node.isEnabled
                    var parent = node.parent
                    var depth = 0
                    while (parent != null && depth++ < 5) {
                        val p = parent
                        if (tag.isEmpty()) tag = p.viewIdResourceName.orEmpty()
                        actionable = actionable || (p.isClickable && p.isEnabled)
                        parent = p.parent
                        p.recycle()
                    }
                    parent?.recycle()
                    val label = listOfNotNull(node.text?.toString(), node.contentDescription?.toString(),
                        node.stateDescription?.toString()).joinToString(" | ")
                    return Focus(tag, label, node.className?.toString().orEmpty(), bounds,
                        actionable, node.isVisibleToUser)
                } finally { node.recycle() }
            } finally { root.recycle() }
        }
        fun textPresent(text: String): Boolean {
            val root = freshNativeRoot(automation) ?: return false
            try {
                if (root.packageName?.toString() != context.packageName) return false
                val matches = root.findAccessibilityNodeInfosByText(text)
                return try {
                    matches.any { it.isVisibleToUser &&
                        (it.text?.toString() == text || it.contentDescription?.toString() == text) }
                } finally { matches.forEach { it.recycle() } }
            } finally { root.recycle() }
        }
        val dm = context.resources.displayMetrics
        val w = dm.widthPixels
        val h = dm.heightPixels
        fun swipe(forward: Boolean) {
            val x1 = if (forward) w * 3 / 10 else w * 7 / 10
            val x2 = if (forward) w * 7 / 10 else w * 3 / 10
            shell("input touchscreen swipe $x1 ${h/2} $x2 ${h/2} 180")
            SystemClock.sleep(450)
        }
        fun observe(stage: String): Focus? = focus()?.also {
            Log.i("SPC_AUDIT_A11Y", "AUDIT_TALKBACK_FOCUS stage=$stage tag=${it.tag} label=${it.label} role=${it.role} visible=${it.visible} actionable=${it.actionable} bounds=${it.bounds}")
        }
        fun matches(f: Focus?, tag: String, label: String): Boolean =
            f != null && f.visible && f.actionable && !f.bounds.isEmpty &&
                (f.tag == tag || f.label.split(" | ").any { it == label }) &&
                f.label.split(" | ").any { it == label }
        fun reach(tag: String, label: String): Focus {
            // Search via service navigation only; no ACTION_ACCESSIBILITY_FOCUS
            // or ACTION_CLICK fallback. Both directions are bounded.
            for (direction in listOf(true, false)) {
                val seen = mutableSetOf<String>()
                var repeats = 0
                for (step in 0 until 22) {
                    val f = observe("$tag-${if (direction) "next" else "previous"}-$step")
                    if (matches(f, tag, label)) return requireNotNull(f)
                    if (f != null && !seen.add(f.key)) repeats++ else repeats = 0
                    if (repeats >= 3) break
                    swipe(direction)
                }
            }
            error("Service traversal did not reach exact $tag/$label")
        }
        fun activate(tag: String, label: String) {
            val f = reach(tag,label)
            assertTrue("TalkBack must still be active before activation", serviceActive())
            assertTrue("Focused action must remain visible", matches(focus(), tag,label))
            val x = w/2f
            val y = h/2f
            repeat(2) {
                val down = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    try { assertTrue("Inject actual double-tap gesture", automation.injectInputEvent(event, true)) }
                    finally { event.recycle() }
                    SystemClock.sleep(35)
                }
                SystemClock.sleep(55)
            }
            Log.i("SPC_AUDIT_A11Y", "AUDIT_TALKBACK_ACTIVATE tag=$tag label=$label bounds=${f.bounds}")
        }
        val events = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val count = AtomicInteger()
        val dir = "/data/local/tmp/SwipePhotoCleanerM07"
        fun capture(name: String) {
            shell("mkdir -p $dir; screencap -p $dir/$name.png")
        }
        try {
            shell("settings put secure enabled_accessibility_services $component")
            shell("settings put secure accessibility_enabled 1")
            awaitState("Actual enabled TalkBack and touch exploration", 25_000) { serviceActive() }
            Log.i("SPC_AUDIT_A11Y", "AUDIT_TALKBACK_ACTIVE component=$component touch_exploration=true speech=NOT_MEASURED")
            awaitState("Review remains the active application window", 20_000) { textPresent("1 pending photo") }
            automation.setOnAccessibilityEventListener { event ->
                if (event.packageName?.toString() == context.packageName &&
                    event.eventType in listOf(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED,
                        android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
                        android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
                        android.view.accessibility.AccessibilityEvent.TYPE_ANNOUNCEMENT) &&
                    count.incrementAndGet() <= 100) {
                    runCatching {
                        val source = event.source
                        try {
                            events.add("type=${event.eventType} content=${event.contentChangeTypes} tag=${source?.viewIdResourceName} text=${event.text} live=${source?.liveRegion}")
                        } finally { source?.recycle() }
                    }.onFailure { events.add("source_unavailable=${it.javaClass.simpleName}") }
                }
            }
            activate("reviewSelectionToggle","Select")
            awaitState("Selection mode entered") { textPresent("Select all") }
            activate("reviewSelectAll","Select all")
            awaitState("One selected") { textPresent("1 selected") }
            reach("reviewExecute:move","Move (1)")
            capture("audit-talkback-review")
            activate("reviewExecute:move","Move (1)")
            awaitState("Local confirmation") { textPresent("Move photos?") }
            reach("reviewConfirmContinue","Continue")
            capture("audit-talkback-continue")
            reach("reviewConfirmCancel","Cancel")
            capture("audit-talkback-cancel")
            activate("reviewConfirmCancel","Cancel")
            awaitState("Return to selected Review") { textPresent("1 selected") && textPresent("Move (1)") }
            reach("reviewExecute:move","Move (1)")
            assertTrue("TalkBack must remain active throughout", serviceActive())
            Log.i("SPC_AUDIT_A11Y", "AUDIT_TALKBACK_REVIEW_COMPLETE selection=true modal_continue_reached=true cancel=true returned=true speech=NOT_MEASURED")
        } catch (failure: Throwable) {
            runCatching { capture("audit-talkback-failure") }
            throw failure
        } finally {
            automation.setOnAccessibilityEventListener(null)
            events.forEach { Log.i("SPC_AUDIT_A11Y", "AUDIT_TALKBACK_EVENT $it") }
            try { restore("enabled_accessibility_services", oldServices) }
            finally { restore("accessibility_enabled", oldEnabled) }
            Log.i("SPC_AUDIT_A11Y", "AUDIT_TALKBACK_RESTORE service_settings=true")
        }
    }

    @Test fun actualReviewPreviewSelectionAndCancelledBatchKeepsOriginalImage() = runBlocking {
        val uri = create("m06_review_preview_${System.nanoTime()}.jpg")
        val initialBytes = bytes(uri)
        val dao = AppDatabase.get(context).dao()
        val pair = FolderPair(
            leftPath = "Pictures/M06PreviewLeft/",
            rightPath = "Pictures/M06PreviewRight/",
            showLeftSource = false,
            showRightSource = false
        )
        val pairId = dao.savePair(pair)
        val pendingEntry = decision(uri).copy(destinationPath = pair.rightPath)
        dao.savePending(pendingEntry)
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_IMAGES)
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        try {
            val scenario = ActivityScenario.launch(MainActivity::class.java)
            try {
                val card = findHomeNode(device, By.res("folderPreview:${pair.rightPath}"), "Expected Home Review destination")
                assertNotNull("Review destination card missing from Home; " + foregroundSnapshot(device), card)
                card!!.click()
                assertNotNull("Queued item missing in Review",
                    device.wait(Until.findObject(By.text("1 pending photo")), 12000))
                assertNotNull("Review header should show destination name, not full path",
                    device.wait(Until.findObject(By.text("M06PreviewRight")), 8000))
                awaitBlueReviewTile(device, uri, "review-populated")
                if (InstrumentationRegistry.getArguments().getString("spc_audit_talkback_review") == "true") {
                    auditTalkBackReview()
                    assertEquals(pendingEntry, dao.pendingFor(uri.toString()))
                    assertEquals(origin, metadata(uri).path)
                    assertArrayEquals(initialBytes, bytes(uri))
                    Log.i("SPC_AUDIT_A11Y", "AUDIT_TALKBACK_INTEGRITY original_unchanged=true queue_unchanged=true")
                    return@runBlocking
                }
                if (InstrumentationRegistry.getArguments().getString("spc_audit_review_2x") == "true") {
                    scenario.onActivity { assertEquals(2f, it.resources.configuration.fontScale, .01f) }
                    val threeButton = InstrumentationRegistry.getArguments().getString("spc_audit_three_button") == "true"
                    fun reviewAction(tag: String, label: String): Pair<Int, Int> {
                        val point = awaitNativeAction(device, tag, label, enabled = true, minTargetDp = 48)
                        if (threeButton) {
                            var safe: Rect? = null
                            scenario.onActivity { activity ->
                                val decor = activity.window.decorView
                                val insets = requireNotNull(decor.rootWindowInsets).getInsets(
                                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                                val xy = IntArray(2)
                                decor.getLocationOnScreen(xy)
                                val navId = activity.resources.getIdentifier("config_navBarInteractionMode", "integer", "android")
                                assertTrue("Navigation mode resource unavailable", navId != 0)
                                assertEquals("Actual three-button navigation resource", 0, activity.resources.getInteger(navId))
                                safe = Rect(xy[0]+insets.left, xy[1]+insets.top,
                                    xy[0]+decor.width-insets.right, xy[1]+decor.height-insets.bottom)
                            }
                            val bounds = requireNotNull(freshNativeNodes(setOf(tag))[tag]) { "Missing exact Review action $tag" }.bounds
                            assertTrue("Review action outside safe area: $tag $bounds vs $safe",
                                !bounds.isEmpty && requireNotNull(safe).contains(bounds))
                            Log.i("SPC_AUDIT_A11Y", "AUDIT_REVIEW_SAFE tag=$tag bounds=$bounds safe=$safe nav_mode=0")
                        }
                        return point
                    }
                    val selectPoint = reviewAction("reviewSelectionToggle", "Select")
                    assertTrue(device.click(selectPoint.first, selectPoint.second))
                    val allPoint = reviewAction("reviewSelectAll", "Select all")
                    assertTrue(device.click(allPoint.first, allPoint.second))
                    requireNotNull(device.wait(Until.findObject(By.res("reviewSelectionCount")
                        .text("1 selected")), 15_000))
                    if (threeButton) reviewAction("reviewExecute:move", "Move (1)")
                    else awaitReviewExecute(device, isTrash = false, count = 1)
                    captureVisualEvidence("audit-review-large-selected")
                    clickReviewExecute(device, isTrash = false, count = 1)
                    requireNotNull(device.wait(Until.findObject(By.text("Move photos?")), 15_000))
                    reviewAction("reviewConfirmContinue", "Continue")
                    val cancelPoint = reviewAction("reviewConfirmCancel", "Cancel")
                    captureVisualEvidence("audit-review-large-consent")
                    assertTrue(device.click(cancelPoint.first, cancelPoint.second))
                    awaitReviewExecute(device, isTrash = false, count = 1)
                    assertEquals(pendingEntry, dao.pendingFor(uri.toString()))
                    assertEquals(origin, metadata(uri).path)
                    assertArrayEquals(initialBytes, bytes(uri))
                    Log.i("SPC_AUDIT_A11Y", "AUDIT_REVIEW_2X_PASS font=2.0 selected=1 " +
                        "select_all=true consent_controls=true cancel=true original_unchanged=true queue_unchanged=true")
                    return@runBlocking
                }
                captureVisualEvidence("review-populated")
                // Re-observe the actual target after capture; one tap only.
                val fresh = awaitBlueReviewTile(device, uri, "review-populated")
                assertTrue(device.click(fresh.centerX(), fresh.centerY()))
                assertNotNull("Photo preview screen did not open",
                    device.wait(Until.findObject(By.res("albumPreview")), 10000))
                captureVisualEvidence("preview")
                assertBlueSyntheticPhotoVisible("preview")
                // A square JPEG is letterboxed at rest. Pinch to increase the
                // visible vertical blue span; accessibility alone cannot prove zoom.
                fun blueSpan(): Int {
                    val file = File(context.cacheDir, "m07-preview-zoom.png")
                    try {
                        assertTrue(device.takeScreenshot(file))
                        val bitmap = requireNotNull(BitmapFactory.decodeFile(file.absolutePath))
                        try {
                            return (0 until bitmap.height step 4).count { y ->
                                val pixel = bitmap.getPixel(bitmap.width / 2, y)
                                Color.blue(pixel) > 180 && Color.red(pixel) < 60 && Color.green(pixel) < 60
                            }
                        } finally { bitmap.recycle() }
                    } finally { file.delete() }
                }
                val beforeZoom = blueSpan()
                val photoNode = requireNotNull(device.wait(Until.findObject(By.desc("Photo")), 8_000))
                photoNode.pinchOpen(0.7f)
                device.waitForIdle()
                SystemClock.sleep(500)
                assertTrue("Pinch must visibly enlarge decoded image", blueSpan() > beforeZoom + 15)
                captureVisualEvidence("preview-zoom")
                // Accessibility can still expose Back when the scaled image has
                // painted over it. Check actual header pixels and tap the button.
                awaitNativeAction(device, "navigateBack", "Back", enabled = true, stableForMs = 300)
                val backBounds = requireNotNull(device.wait(Until.findObject(By.res("navigateBack")), 8_000)).visibleBounds
                val zoomScreenshot = File(context.cacheDir, "m07-preview-header.png")
                try {
                    assertTrue(device.takeScreenshot(zoomScreenshot))
                    val bitmap = requireNotNull(BitmapFactory.decodeFile(zoomScreenshot.absolutePath))
                    try {
                        var white = 0
                        var ink = 0
                        var blue = 0
                        for (y in backBounds.top until backBounds.bottom step 2) {
                            for (x in backBounds.left until backBounds.right step 2) {
                                val pixel = bitmap.getPixel(x, y)
                                if (Color.red(pixel) > 210 && Color.green(pixel) > 210 &&
                                    Color.blue(pixel) > 210) white++
                                if (Color.red(pixel) < 140 && Color.green(pixel) < 140 &&
                                    Color.blue(pixel) < 140) ink++
                                if (Color.blue(pixel) > 180 && Color.red(pixel) < 60 &&
                                    Color.green(pixel) < 60) blue++
                            }
                        }
                        assertTrue("Zoomed Back must retain its visible clear surface; white=$white", white > 8)
                        assertTrue("Zoomed Back must retain visible icon ink; ink=$ink", ink > 8)
                        assertEquals("Zoomed image must not paint over Back", 0, blue)
                        println("M07_PREVIEW_HEADER white=$white ink=$ink blue=$blue")
                    } finally { bitmap.recycle() }
                } finally { zoomScreenshot.delete() }
                clickNavigateBack(device)
                assertNotNull("Back from preview did not restore Review",
                    device.wait(Until.findObject(By.text("1 pending photo")), 10000))
                captureVisualEvidence("preview-return")
                val select = device.wait(Until.findObject(By.text("Select")), 8000)
                assertNotNull("Review selection action missing", select)
                select!!.click()
                val all = device.wait(Until.findObject(By.desc("Select all")), 8000)
                assertNotNull("Select all action missing", all)
                all!!.click()
                awaitReviewExecute(device, isTrash = false, count = 1)
                captureVisualEvidence("review-selected")
                // A configuration change must retain the exact checked set,
                // not just the selection-mode flag while the queue reloads.
                scenario.recreate()
                assertNotNull("Review selection must survive Activity recreation",
                    device.wait(Until.findObject(By.text("1 selected")), 20_000))
                awaitReviewExecute(device, isTrash = false, count = 1)
                assertEquals(pendingEntry, dao.pendingFor(uri.toString()))
                clickReviewExecute(device, isTrash = false, count = 1)
                assertNotNull("Batch confirmation did not appear",
                    device.wait(Until.findObject(By.text("Move photos?")), 8000))
                captureVisualEvidence("move-confirmation")
                val cancel = device.wait(Until.findObject(By.text("Cancel")), 8000)
                assertNotNull("Batch confirmation cannot be cancelled", cancel)
                cancel!!.click()
                awaitReviewExecute(device, isTrash = false, count = 1)
                assertEquals("Cancelled review confirmation must preserve pending row",
                    pendingEntry, dao.pendingFor(uri.toString()))
                assertEquals(origin, metadata(uri).path)
                assertArrayEquals(initialBytes, bytes(uri))
                // A previously opened app confirmation cannot submit a row
                // that becomes locked while the dialog is still displayed.
                clickReviewExecute(device, isTrash = false, count = 1)
                awaitNativeAction(device, "reviewConfirmContinue", "Continue", enabled = true)
                dao.savePending(pendingEntry.copy(
                    operationState = "in_flight",
                    errorMessage = "Previous operation cannot be verified."
                ))
                awaitNativeAction(device, "reviewConfirmContinue", "Continue", enabled = false)
                assertNotNull(device.wait(Until.findObject(By.textContains(
                    "Selection changed. Cancel and review the available items again.")), 8_000))
                captureVisualEvidence("review-confirmation-blocked")
                val lockedCancel = awaitNativeAction(device, "reviewConfirmCancel", "Cancel", enabled = true)
                assertTrue(device.click(lockedCancel.first, lockedCancel.second))
                assertNotNull("Unverified entry must leave the checked subset",
                    device.wait(Until.findObject(By.text("0 selected")), 12_000))
                awaitReviewExecute(device, isTrash = false, count = 0)
                assertEquals("in_flight", dao.pendingFor(uri.toString())?.operationState)
                assertEquals(origin, metadata(uri).path)
                assertArrayEquals(initialBytes, bytes(uri))
                println("M06_UI_REVIEW_PREVIEW_CANCEL verified; A12_SELECTION_RECREATE_AND_PRUNE_PASS")
            } finally {
                scenario.close()
            }
        } finally {
            dao.removePending(listOf(uri.toString()))
            dao.deletePair(pair.copy(id = pairId))
        }
    }

    @Test fun realReviewLongDestinationAndActionableErrorAreReadable() = runBlocking {
        val uri = create("m07_long_review_${System.nanoTime()}.jpg")
        val originalHash = hash(uri)
        val dao = AppDatabase.get(context).dao()
        val longName = "M07ReviewDestinationWithAnIntentionallyVeryLongFolderName123456789"
        val path = "Pictures/$longName/"
        val pair = FolderPair(
            leftPath = "Pictures/M07LongSourceLeft/",
            rightPath = path
        )
        val pairId = dao.savePair(pair)
        val details = "Source metadata changed. Remove this photo from the pending list and sort it again."
        val queued = decision(uri).copy(
            destinationPath = path,
            operationState = "failed",
            errorMessage = details
        )
        dao.savePending(queued)
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_IMAGES)
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                val leftDestination = findHomeNode(device, By.res("folderPreview:${pair.leftPath}"), "Left long-name pair destination")
                val rightDestination = findHomeNode(device, By.res("folderPreview:$path"), "Exact long folder destination")
                // Refresh both nodes after the second scroll; on a phone the long-name
                // pair uses the stacked, full-width layout instead of squeezing columns.
                val refreshedLeft = device.findObject(By.res("folderPreview:${pair.leftPath}"))
                if (refreshedLeft != null && refreshedLeft.visibleBounds.height() > 0) {
                    assertTrue("Long-name destination rows overlap",
                        refreshedLeft.visibleBounds.bottom <= rightDestination.visibleBounds.top)
                    assertTrue("Long-name destinations are not full-width peers",
                        kotlin.math.abs(refreshedLeft.visibleBounds.left - rightDestination.visibleBounds.left) <= 2)
                }
                assertNotNull(leftDestination)
                val longTitle = findHomeNode(device, By.text(longName), "Visible long folder name")
                // Accessibility can lead the rendered frame on the software renderer.
                // Check the exact persisted screenshot for text in both the Home
                // header and the destination path, excluding system bars.
                val homeTitle = device.wait(Until.findObject(By.text("SwipePhotoCleaner")), 8_000)
                    ?: error("Home header missing")
                val titleBounds = homeTitle.visibleBounds
                val pathBounds = longTitle.visibleBounds
                val screenshotPath = "/data/local/tmp/SwipePhotoCleanerM07/home-long-name.png"
                val deadline = SystemClock.uptimeMillis() + 12_000
                var visibleText = false
                do {
                    captureVisualEvidence("home-long-name")
                    val bitmap = android.os.ParcelFileDescriptor.AutoCloseInputStream(
                        InstrumentationRegistry.getInstrumentation().uiAutomation
                            .executeShellCommand("cat $screenshotPath")
                    ).use { requireNotNull(BitmapFactory.decodeStream(it)) }
                    try {
                        fun hasDarkText(bounds: android.graphics.Rect): Boolean {
                            var dark = 0
                            for (y in bounds.top.coerceAtLeast(0) until
                                bounds.bottom.coerceAtMost(bitmap.height) step 2) {
                                for (x in bounds.left.coerceAtLeast(0) until
                                    bounds.right.coerceAtMost(bitmap.width) step 2) {
                                    val pixel = bitmap.getPixel(x, y)
                                    if (Color.red(pixel) < 100 && Color.green(pixel) < 100 &&
                                        Color.blue(pixel) < 100) dark++
                                }
                            }
                            return dark >= 12
                        }
                        visibleText = hasDarkText(titleBounds) && hasDarkText(pathBounds)
                    } finally {
                        bitmap.recycle()
                    }
                    if (!visibleText) SystemClock.sleep(150)
                } while (!visibleText && SystemClock.uptimeMillis() < deadline)
                assertTrue("Persisted long-name Home PNG missing visible header or folder-name text", visibleText)
                findHomeNode(device, By.res("folderPreview:$path"), "Exact long folder destination").click()
                assertNotNull("Long destination Review not opened",
                    device.wait(Until.findObject(By.text("1 pending photo")), 12_000))
                assertNotNull("Review title should use the exact leaf name",
                    device.wait(Until.findObject(By.text(longName)), 8_000))
                assertNotNull("Failed row must have a plain-language state",
                    device.wait(Until.findObject(By.text("Needs review")), 8_000))
                captureVisualEvidence("review-long-name")
                assertNotNull("Failed pending decision has no warning",
                    device.wait(Until.findObject(By.text("1 needs attention")), 8_000))
                val detailsButton = device.wait(Until.findObject(By.text("Details")), 8_000)
                assertNotNull("Missing failure details button", detailsButton)
                detailsButton!!.click()
                assertNotNull("Failure details dialog missing",
                    device.wait(Until.findObject(By.text("Pending operation details")), 8_000))
                assertNotNull("Actionable failure explanation missing",
                    device.wait(Until.findObject(By.text(details)), 8_000))
                captureVisualEvidence("review-error-details")
                assertEquals(queued, dao.pendingFor(uri.toString()))
                assertEquals(origin, metadata(uri).path)
                assertEquals(originalHash, hash(uri))
                // Simulate a legacy interrupted journal over a real owned
                // provider row, not a running or repeated physical request.
                requireNotNull(device.wait(Until.findObject(By.text("Close")), 8_000)).click()
                val orphan = queued.copy(operationState = "in_flight", sourceVersion = null,
                    sourceAddedGeneration = null, errorMessage = "Unverified legacy operation")
                dao.savePending(orphan)
                assertNotNull(device.wait(Until.findObject(By.text("Awaiting verification")), 12_000))
                requireNotNull(device.wait(Until.findObject(By.text("Details")), 8_000)).click()
                requireNotNull(device.wait(Until.findObject(By.text("Archive unresolved")), 8_000)).click()
                requireNotNull(device.wait(Until.findObject(By.text("Archive records")), 8_000)).click()
                assertNotNull(device.wait(Until.findObject(By.text("0 pending photos")), 12_000))
                val archived = requireNotNull(dao.pendingFor(uri.toString()))
                assertEquals("quarantined", archived.operationState)
                assertTrue(archived.operationLocked)
                requireNotNull(device.wait(Until.findObject(By.text("Inspect")), 8_000)).click()
                assertNotNull(device.wait(Until.findObject(By.text("Archived unresolved")), 8_000))
                assertEquals(QueueEditResult.SELECTION_CHANGED, dao.removeSelected(setOf(uri.toString())))
                assertEquals(origin, metadata(uri).path)
                assertEquals(originalHash, hash(uri))
                // Now fixture supplies positive evidence of an obsolete
                // incarnation; a second explicit archive retires only metadata.
                dao.savePending(archived.copy(sourceVersion = "fixture-obsolete-epoch",
                    sourceAddedGeneration = queued.sourceAddedGeneration,
                    errorMessage = "Obsolete provider epoch"))
                requireNotNull(device.wait(Until.findObject(By.text("Details")), 8_000)).click()
                assertNotNull(device.wait(Until.findObject(By.text("Obsolete provider epoch")), 8_000))
                requireNotNull(device.wait(Until.findObject(By.text("Archive unresolved")), 8_000)).click()
                requireNotNull(device.wait(Until.findObject(By.text("Archive records")), 8_000)).click()
                assertNotNull(device.wait(Until.findObject(By.text("0 archived unresolved")), 12_000))
                assertNull(dao.pendingFor(uri.toString()))
                assertTrue(dao.unresolvedOperationEvents().any { event -> event.photoUri == uri.toString() })
                assertEquals(origin, metadata(uri).path)
                assertEquals(originalHash, hash(uri))
            }
        } finally {
            dao.removePending(listOf(uri.toString()))
            dao.deletePair(pair.copy(id = pairId))
        }
    }

    @Test fun realHomeHeaderIsBelowAndroidStatusBarInset() {
        // prepare() grants the actual supported API-specific read permission.
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val title = device.wait(Until.findObject(By.text("SwipePhotoCleaner")), 20000)
            assertNotNull("Home title did not appear; " + foregroundSnapshot(device), title)
            val inset = AtomicInteger(0)
            scenario.onActivity { activity ->
                inset.set(activity.window.decorView.rootWindowInsets
                    ?.getInsets(WindowInsets.Type.statusBars())?.top ?: 0)
            }
            assertTrue("Android status bar inset should be present", inset.get() > 0)
            assertTrue(
                "Home title overlaps status bar: titleTop=${title!!.visibleBounds.top}, " +
                "statusBarInset=${inset.get()}",
                title.visibleBounds.top >= inset.get()
            )
        } finally {
            scenario.close()
        }
    }

    @Test fun managePhotoAccessOpensAndroidAppSettingsEvenWhenPermissionAlreadyGranted() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.grantRuntimePermission(
            context.packageName, Manifest.permission.READ_MEDIA_IMAGES
        )
        val device = UiDevice.getInstance(instrumentation)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val settingsButton = device.wait(Until.findObject(By.desc("Settings")), 20000)
            assertNotNull("Home Settings icon did not appear; " + foregroundSnapshot(device), settingsButton)
            settingsButton!!.click()
            findVisibleListNode(device, "settingsList", By.text("Export / import"), "Configuration backup").click()
            assertNotNull(device.wait(Until.findObject(By.text("Configuration backup")), 12_000))
            assertNotNull(device.wait(Until.findObject(By.text("Export configuration")), 8_000))
            assertNotNull(device.wait(Until.findObject(By.text("Import configuration")), 8_000))
            captureVisualEvidence("configuration-backup")
            // Synthetic app-cache document tests the real decoder and
            // retained UI owner without relying on a particular SAF UI.
            val token = System.nanoTime().toString(36)
            val root = "Pictures/ConfigPreview-$token/"
            val document = File(context.cacheDir, "config-recreation-$token.json")
            val priorAppearance = AppearancePreferences.read(context)
            val fixturePair = FolderPair(leftPath = root + "Left/", rightPath = root + "Right/",
                showLeftSource = true, name = "Preview pair")
            val fixtureRule = ExcludedFolder(root + "Private/")
            val fixtureAlias = DestinationAlias(FolderRules.directoryKey(fixturePair.leftPath), "Preview alias")
            val incoming = OrganizerConfig(listOf(fixturePair), listOf(fixtureRule), listOf(fixtureAlias),
                if (priorAppearance == Appearance.DARK) "LIGHT" else "DARK")
            val configDao = AppDatabase.get(context).dao()
            fun configurationRows() = runBlocking {
                Triple(configDao.allPairs(), configDao.allExclusions(), configDao.allAliases())
            }
            val beforeRows = configurationRows()
            val beforeDecisions = runBlocking { configDao.decisionSnapshot() }
            val beforeCursors = runBlocking { configDao.observeProgressKeys().first().toSet() }
            assertFalse(beforeRows.first.any { it.leftPath == fixturePair.leftPath || it.rightPath == fixturePair.rightPath })
            assertFalse(beforeRows.second.any { it.path == fixtureRule.path })
            assertFalse(beforeRows.third.any { it.pathKey == fixtureAlias.pathKey })
            try {
                document.writeText(incoming.encode())
                var owner: com.marios.swipephotocleaner.ui.ConfigTransferSession? = null
                scenario.onActivity { activity ->
                    val vm = androidx.lifecycle.ViewModelProvider(activity)[OrganizerViewModel::class.java]
                    owner = vm.configTransfer
                    // A late unsolicited result cannot silently load a draft.
                    vm.configTransfer.receiveImport(Uri.fromFile(document))
                    assertNull(vm.configTransfer.preview)
                    assertFalse(vm.configTransfer.running)
                    vm.configTransfer.launchImportPicker { }
                    assertTrue(vm.configTransfer.busy)
                    // A mismatched export callback must not consume this request.
                    vm.configTransfer.receiveExport(Uri.fromFile(document))
                    assertTrue(vm.configTransfer.busy)
                    vm.configTransfer.receiveImport(Uri.fromFile(document))
                }
                assertNotNull(device.wait(Until.findObject(By.text("Review configuration import")), 20_000))
                scenario.recreate()
                assertNotNull(device.wait(Until.findObject(By.text("Review configuration import")), 20_000))
                scenario.onActivity { activity ->
                    val vm = androidx.lifecycle.ViewModelProvider(activity)[OrganizerViewModel::class.java]
                    assertSame(owner, vm.configTransfer)
                    // Export intentionally omits creation times and database IDs.
                    assertEquals(incoming.encode(), vm.configTransfer.preview?.encode())
                    assertEquals(priorAppearance, vm.appearance)
                }
                assertNotNull("Reviewed alias must be visible after recreation",
                    device.wait(Until.findObject(By.text("Alias: Preview alias · ${fixtureAlias.pathKey}")), 8_000))
                captureVisualEvidence("configuration-import-review")
                scenario.onActivity { activity ->
                    val session = androidx.lifecycle.ViewModelProvider(activity)[OrganizerViewModel::class.java].configTransfer
                    session.importReviewed { _, _ -> error("synthetic dispatcher failure before submission") }
                    assertFalse(session.busy)
                    assertNotNull(session.preview)
                    assertEquals("Unable to start import. Check Settings before retrying.", session.message)
                    // A late duplicate completion from a rejected attempt must
                    // not clear a newly submitted review.
                    var late: ((com.marios.swipephotocleaner.ui.ConfigImportCompletion?) -> Unit)? = null
                    session.importReviewed { _, done -> late = done; done(null) }
                    assertFalse(session.busy)
                    session.importReviewed { _, done ->
                        requireNotNull(late)(null)
                        assertTrue(session.busy)
                        done(null)
                    }
                    assertFalse(session.busy)
                    assertNotNull(session.preview)
                }
                val (cancelX, cancelY) = awaitNativeAction(device, "configTransferCancel", "Cancel",
                    enabled = true, timeoutMs = 15_000, stableForMs = 300)
                assertTrue(device.click(cancelX, cancelY))
                assertNotNull("Cancel must restore Configuration backup; " + nativeWindowEvidence("configTransfer"),
                    device.wait(Until.findObject(By.text("Configuration backup")), 12_000))
                scenario.onActivity { activity ->
                    val session = androidx.lifecycle.ViewModelProvider(activity)[OrganizerViewModel::class.java].configTransfer
                    assertTrue(session.visible)
                    assertFalse(session.busy)
                    assertNull(session.preview)
                }
                assertEquals(priorAppearance, AppearancePreferences.read(context))
                assertEquals(beforeRows, configurationRows())

                // Repeat the explicit document selection, then exercise the
                // real app Import action and actual Room/preference owners.
                scenario.onActivity { activity ->
                    val session = androidx.lifecycle.ViewModelProvider(activity)[OrganizerViewModel::class.java].configTransfer
                    session.launchImportPicker { }
                    session.receiveImport(Uri.fromFile(document))
                }
                assertNotNull(device.wait(Until.findObject(By.text("Review configuration import")), 20_000))
                val (importX, importY) = awaitNativeAction(device, "configTransferImport", "Import",
                    enabled = true, timeoutMs = 15_000, stableForMs = 300)
                assertTrue(device.click(importX, importY))
                val completed = "Added 1 pair, 1 rule and 1 alias."
                assertNotNull("Real configuration import did not complete",
                    device.wait(Until.findObject(By.text(completed)), 20_000))
                scenario.recreate()
                assertNotNull("Import result must survive Activity recreation",
                    device.wait(Until.findObject(By.text(completed)), 20_000))
                val imported = configurationRows()
                val pairRow = imported.first.single { it.leftPath == fixturePair.leftPath && it.rightPath == fixturePair.rightPath }
                assertEquals(fixturePair.copy(id = pairRow.id, createdAt = pairRow.createdAt, sortOrder = pairRow.sortOrder), pairRow)
                assertEquals(beforeRows.first.toSet() + pairRow, imported.first.toSet())
                assertEquals(beforeRows.second.toSet() + fixtureRule, imported.second.toSet())
                assertEquals(beforeRows.third.toSet() + fixtureAlias, imported.third.toSet())
                val expectedAppearance = Appearance.valueOf(incoming.appearance)
                assertEquals(expectedAppearance, AppearancePreferences.read(context))
                scenario.onActivity { activity ->
                    assertEquals(expectedAppearance,
                        androidx.lifecycle.ViewModelProvider(activity)[OrganizerViewModel::class.java].appearance)
                }
                assertEquals(beforeDecisions, runBlocking { configDao.decisionSnapshot() })
                assertEquals(beforeCursors, runBlocking { configDao.observeProgressKeys().first().toSet() })
                println("M06_CONFIG_IMPORT_UI_COMMIT verified additive rows, preference, retained result and unchanged decisions")
            } finally {
                // Remove only this test's unique, synthetic configuration;
                // never clear the database or unrelated organizer records.
                try {
                    runBlocking {
                        configDao.allPairs().filter { it.leftPath == fixturePair.leftPath &&
                            it.rightPath == fixturePair.rightPath }.forEach { configDao.deletePair(it) }
                        configDao.allExclusions().filter { it.path == fixtureRule.path }
                            .forEach { configDao.removeExclusion(it) }
                        configDao.clearDestinationAlias(fixtureAlias.pathKey)
                    }
                } finally {
                    try {
                        scenario.onActivity { activity ->
                            androidx.lifecycle.ViewModelProvider(activity)[OrganizerViewModel::class.java].setAppearance(priorAppearance)
                        }
                        assertTrue(AppearancePreferences.writeChecked(context, priorAppearance))
                    } finally { document.delete() }
                }
            }
            assertEquals(beforeRows, configurationRows())
            val (configDoneX, configDoneY) = awaitNativeAction(device, "configTransferDone", "Done",
                enabled = true, stableForMs = 300)
            assertTrue(device.click(configDoneX, configDoneY))
            findVisibleListNode(device, "settingsList", By.text("Operation history"), "Operation history").click()
            assertNotNull(device.wait(Until.findObject(By.res("operationHistoryDialog")), 8_000))
            val (historyDoneX, historyDoneY) = awaitNativeAction(device, "operationHistoryDone", "Done",
                enabled = true, stableForMs = 300)
            assertTrue(device.click(historyDoneX, historyDoneY))
            @Suppress("DEPRECATION")
            val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            val versionNode = findVisibleListNode(device, "settingsList", By.res("appVersion"), "Installed version")
            assertEquals("Version ${packageInfo.versionName}", versionNode.text)
            val buildNode = findVisibleListNode(device, "settingsList", By.res("appBuild"), "Installed build")
            assertEquals("Build ${packageInfo.longVersionCode}", buildNode.text)
            assertFalse("Ordinary connected tests must not inherit broad storage access",
                android.os.Environment.isExternalStorageManager())
            // Compose can export a TextButton's label as a visible child of
            // the tagged native action, not as UiObject2.text on the parent.
            findVisibleListNode(device, "settingsList",
                By.res("manageAllFilesSettings"), "Optional all files access")
            assertEquals("Not allowed", findVisibleListNode(device, "settingsList",
                By.res("manageAllFilesState"), "Actual optional access state").text)
            awaitNativeAction(device, "manageAllFilesSettings",
                "Allow all files access", enabled = true, minTargetDp = 48, stableForMs = 300)
            captureVisualEvidence("settings-all-files-access")
            val (allFilesX, allFilesY) = awaitNativeAction(device, "manageAllFilesSettings",
                "Allow all files access", enabled = true, minTargetDp = 48, stableForMs = 300)
            assertTrue(device.click(allFilesX, allFilesY))
            assertTrue("All files access must open native Android Settings",
                device.wait(Until.hasObject(By.pkg("com.android.settings")), 12_000) == true)
            assertEquals("Native Settings must be the foreground package",
                "com.android.settings", device.currentPackageName)
            assertTrue(device.pressKeyCode(android.view.KeyEvent.KEYCODE_BACK))
            assertNotNull(device.wait(Until.findObject(By.res("settingsList")), 12_000))
            assertFalse("Opening Settings alone must not grant access",
                android.os.Environment.isExternalStorageManager())
            assertEquals("Not allowed", findVisibleListNode(device, "settingsList",
                By.res("manageAllFilesState"), "Actual optional access state").text)
            findVisibleListNode(device, "settingsList", By.text("Manage access"), "Manage access").click()
            val deadline = SystemClock.uptimeMillis() + 12000
            var openedPackage: String? = null
            while (SystemClock.uptimeMillis() < deadline) {
                val foreground = device.currentPackageName
                if (!foreground.isNullOrBlank() && foreground != context.packageName) {
                    openedPackage = foreground
                    break
                }
                SystemClock.sleep(250)
            }
            assertEquals("Manage access must open Android's system app settings",
                "com.android.settings", openedPackage)
            device.pressBack()
        } finally {
            scenario.close()
        }
    }


    @Test fun nestedSourceCanQueueAndRetargetToParentWithoutChangingOriginal() = runBlocking {
        val suffix = System.nanoTime()
        val parent = "Pictures/M09Parent$suffix/"
        val child = parent + "Nested/"
        val other = "Pictures/M09Other$suffix/"
        val uri = create("m09_nested_$suffix.jpg", child)
        val original = metadata(uri)
        val originalHash = hash(uri)
        val dao = AppDatabase.get(context).dao()
        val pairId = dao.savePair(FolderPair(leftPath = other, rightPath = parent,
            showRightSource = true))
        val mode = "pair:$pairId"
        val vm = OrganizerViewModel(context.applicationContext as android.app.Application)
        try {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                context.packageName, Manifest.permission.READ_MEDIA_IMAGES
            )
            val revision = vm.nextPermissionRevision()
            vm.refreshPhotos(revision)
            val photo = kotlinx.coroutines.withTimeout(20_000) {
                vm.gallerySnapshot.first { it.permissionRevision == revision && it.photos.any { p -> p.uri == uri } }
            }.photos.single { it.uri == uri }
            assertTrue(FolderRules.isVisibleSource(child, other, parent, false, true, emptyList()))
            assertFalse(FolderRules.isVisibleSource(child, other, parent, false, true, listOf(parent)))
            val rejected = kotlinx.coroutines.CompletableDeferred<Boolean>()
            vm.decide(photo, child, false, true, mode,
                com.marios.swipephotocleaner.core.SortCursor.END, revision) { rejected.complete(it) }
            assertFalse(kotlinx.coroutines.withTimeout(10_000) { rejected.await() })
            assertNull(dao.pendingFor(uri.toString()))
            val accepted = kotlinx.coroutines.CompletableDeferred<Boolean>()
            vm.decide(photo, parent, false, true, mode,
                com.marios.swipephotocleaner.core.SortCursor.END, revision) { accepted.complete(it) }
            assertTrue(kotlinx.coroutines.withTimeout(10_000) { accepted.await() })
            assertEquals(parent, dao.pendingFor(uri.toString())?.destinationPath)

            suspend fun retarget(path: String) {
                vm.changeDestinations(setOf(uri.toString()), path)
                val deadline = SystemClock.uptimeMillis() + 10_000
                while (dao.pendingFor(uri.toString())?.destinationPath != path &&
                    SystemClock.uptimeMillis() < deadline) {
                    kotlinx.coroutines.delay(100)
                }
                assertEquals(path, dao.pendingFor(uri.toString())?.destinationPath)
            }
            retarget(other)
            retarget(parent)
            assertEquals(original, metadata(uri))
            assertEquals(originalHash, hash(uri))
            // App-owned synthetic media; tests the provider move, not foreign consent.
            val outcome = MediaOperations(context, dao).executeAfterConsent(
                listOf(requireNotNull(dao.pendingFor(uri.toString()))), false)
            assertEquals(outcome.lastError, 1, outcome.completed)
            assertEquals(parent, metadata(uri).path)
            assertEquals(originalHash, hash(uri))
            assertNull(dao.pendingFor(uri.toString()))
        } finally {
            dao.removePending(listOf(uri.toString()))
            dao.observePairs().first().firstOrNull { it.id == pairId }?.let { dao.deletePair(it) }
        }
    }

    @Test fun newPermissionRevisionClearsStaleGalleryButPreservesQueuedDecisions() = runBlocking {
        val uri = create("m06_access_revision_" + System.nanoTime() + ".jpg")
        val unqueuedUri = create("m09_old_gesture_" + System.nanoTime() + ".jpg")
        val queued = decision(uri)
        val persistentDao = AppDatabase.get(context).dao()
        persistentDao.savePending(queued)
        val app = context.applicationContext as android.app.Application
        val vm = OrganizerViewModel(app)
        val token = System.nanoTime()
        val pairId = persistentDao.savePair(FolderPair(
            leftPath = "Pictures/SPCPermissionLeft_$token/",
            rightPath = "Pictures/SPCPermissionRight_$token/"
        ))
        val pair = requireNotNull(persistentDao.pairFor(pairId))
        val mode = "pair:$pairId"
        try {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_IMAGES)
            val firstRevision = vm.nextPermissionRevision()
            vm.refreshPhotos(firstRevision)
            val before = kotlinx.coroutines.withTimeout(20_000) {
                vm.gallerySnapshot.first { snapshot ->
                    snapshot.permissionRevision == firstRevision &&
                        snapshot.photos.any { it.uri == uri } && snapshot.photos.any { it.uri == unqueuedUri }
                }
            }
            val oldPhoto = before.photos.single { it.uri == unqueuedUri }
            assertTrue(vm.isGalleryPhotoCurrent(oldPhoto, firstRevision))

            // The active sorting deck may still contain this exact cached row
            // after an external provider metadata change. A local decision
            // must freshly validate it before either queue or cursor writes.
            val originalBytes = hash(unqueuedUri)
            assertEquals(1, context.contentResolver.update(unqueuedUri, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "stale_generation_$token.jpg")
            }, null, null))
            assertTrue(vm.isGalleryPhotoCurrent(oldPhoto, firstRevision))
            val staleDecision = kotlinx.coroutines.CompletableDeferred<Boolean>()
            vm.decide(oldPhoto, pair.rightPath, false, true, mode,
                com.marios.swipephotocleaner.core.SortCursor.END, firstRevision) { staleDecision.complete(it) }
            assertFalse(kotlinx.coroutines.withTimeout(10_000) { staleDecision.await() })
            assertNull(persistentDao.pendingFor(unqueuedUri.toString()))
            assertNull(persistentDao.progressFor(mode))
            assertEquals(originalBytes, hash(unqueuedUri))

            // Revisit must not remove a previous classification based on
            // another stale cached identity; re-use the refreshed original.
            val refreshed = kotlinx.coroutines.withTimeout(20_000) {
                vm.gallerySnapshot.first { snapshot -> snapshot.permissionRevision == firstRevision &&
                    snapshot.photos.any { it.uri == unqueuedUri && it.name == "stale_generation_$token.jpg" } }
            }.photos.single { it.uri == unqueuedUri }
            val legacyKeep = KeepReview(unqueuedUri.toString())
            persistentDao.markKept(legacyKeep)
            try {
                assertEquals(1, context.contentResolver.update(unqueuedUri, ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "stale_revisit_$token.jpg")
                }, null, null))
                assertTrue(vm.isGalleryPhotoCurrent(refreshed, firstRevision))
                val revisit = kotlinx.coroutines.CompletableDeferred<Boolean>()
                vm.revisit(refreshed, firstRevision) { revisit.complete(it) }
                assertFalse(kotlinx.coroutines.withTimeout(10_000) { revisit.await() })
                assertEquals(legacyKeep, persistentDao.keptFor(unqueuedUri.toString()))
                assertEquals(originalBytes, hash(unqueuedUri))
            } finally { persistentDao.removeKept(unqueuedUri.toString()) }

            // Allocate a fresh token as a recreated composition does, even
            // before its asynchronous refresh/invalidation has run.
            val newRevision = vm.nextPermissionRevision()
            assertNotEquals(firstRevision, newRevision)
            assertFalse("Reserved new revision must reject old gesture", vm.isGalleryPhotoCurrent(oldPhoto, firstRevision))
            assertEquals(firstRevision, vm.gallerySnapshot.value.permissionRevision)
            val rejected = kotlinx.coroutines.CompletableDeferred<Boolean>()
            vm.decide(oldPhoto, pair.rightPath, false, true, mode,
                com.marios.swipephotocleaner.core.SortCursor.END, firstRevision) { rejected.complete(it) }
            assertFalse(kotlinx.coroutines.withTimeout(10_000) { rejected.await() })
            val rejectedBrowse = kotlinx.coroutines.CompletableDeferred<Boolean>()
            vm.saveProgress(mode, oldPhoto, firstRevision) { rejectedBrowse.complete(it) }
            assertFalse("Old vertical gesture must not advance the durable cursor",
                kotlinx.coroutines.withTimeout(10_000) { rejectedBrowse.await() })
            assertNull(persistentDao.keptFor(unqueuedUri.toString()))
            assertNull(persistentDao.pendingFor(unqueuedUri.toString()))
            assertNull(persistentDao.progressFor(mode))

            vm.invalidatePhotos(newRevision)
            assertEquals(-1, vm.gallerySnapshot.value.permissionRevision)
            assertTrue("Old full-access photos must be immediately cleared", vm.gallerySnapshot.value.photos.isEmpty())
            assertEquals("Access change must retain queued decisions", queued, persistentDao.pendingFor(uri.toString()))
            // A superseded effect must not reactivate its old revision.
            vm.refreshPhotos(firstRevision)
            kotlinx.coroutines.delay(450)
            assertEquals(-1, vm.gallerySnapshot.value.permissionRevision)
            assertTrue(vm.gallerySnapshot.value.photos.isEmpty())

            vm.refreshPhotos(newRevision)
            val after = kotlinx.coroutines.withTimeout(20_000) {
                vm.gallerySnapshot.first { snapshot ->
                    snapshot.permissionRevision == newRevision && snapshot.photos.any { it.uri == unqueuedUri }
                }
            }
            val freshPhoto = after.photos.single { it.uri == unqueuedUri }
            assertTrue(vm.isGalleryPhotoCurrent(freshPhoto, newRevision))
            assertFalse(vm.isGalleryPhotoCurrent(oldPhoto, firstRevision))
            val acceptedBrowse = kotlinx.coroutines.CompletableDeferred<Boolean>()
            vm.saveProgress(mode, freshPhoto, newRevision) { acceptedBrowse.complete(it) }
            assertTrue("Current vertical gesture must save only its actual cursor",
                kotlinx.coroutines.withTimeout(10_000) { acceptedBrowse.await() })
            assertEquals(SortProgress(mode, freshPhoto.chronologicalMs, freshPhoto.id, freshPhoto.volume),
                persistentDao.progressFor(mode))
            assertNull(persistentDao.pendingFor(unqueuedUri.toString()))
            assertNull(persistentDao.keptFor(unqueuedUri.toString()))

            // Confirmed removal deletes only the saved pair and associated
            // cursor: a still-current gallery photo must not revive that mode.
            assertTrue(persistentDao.removePairIfUnchanged(pair, 0, 0))
            assertNull(persistentDao.progressFor(mode))
            val removedBrowse = kotlinx.coroutines.CompletableDeferred<Boolean>()
            vm.saveProgress(mode, freshPhoto, newRevision) { removedBrowse.complete(it) }
            assertFalse("Removed pair must reject even a fresh vertical gesture",
                kotlinx.coroutines.withTimeout(10_000) { removedBrowse.await() })
            val removedDecision = kotlinx.coroutines.CompletableDeferred<Boolean>()
            vm.decide(freshPhoto, pair.rightPath, false, true, mode,
                com.marios.swipephotocleaner.core.SortCursor.END, newRevision) { removedDecision.complete(it) }
            assertFalse("Removed pair must reject even a fresh classification",
                kotlinx.coroutines.withTimeout(10_000) { removedDecision.await() })
            assertNull(persistentDao.progressFor(mode))
            assertNull(persistentDao.pendingFor(unqueuedUri.toString()))
            assertNull(persistentDao.keptFor(unqueuedUri.toString()))
            assertEquals(queued, persistentDao.pendingFor(uri.toString()))
        } finally {
            persistentDao.deletePair(pair)
            persistentDao.clearPairProgress(mode)
            persistentDao.removePending(listOf(uri.toString(), unqueuedUri.toString()))
            persistentDao.removeKept(unqueuedUri.toString())
        }
    }

}
