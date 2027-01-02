package com.marios.swipephotocleaner.data

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.provider.MediaStore
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.InputDevice
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import androidx.compose.runtime.key
import com.marios.swipephotocleaner.ui.Appearance
import com.marios.swipephotocleaner.ui.OrganizerTheme
import com.marios.swipephotocleaner.ui.SimilarityComparison
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.core.app.ActivityScenario
import androidx.lifecycle.Lifecycle
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import com.marios.swipephotocleaner.MainActivity
import androidx.test.platform.app.InstrumentationRegistry
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.imageembedder.ImageEmbedder
import com.marios.swipephotocleaner.core.PhotoSimilarity
import com.marios.swipephotocleaner.core.SimilarityKind
import com.marios.swipephotocleaner.core.SortScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.marios.swipephotocleaner.ui.DateRepairSession
import com.marios.swipephotocleaner.ui.OrganizerViewModel
import com.marios.swipephotocleaner.ui.repairUiCapability
import com.marios.swipephotocleaner.ui.RetainedScan
import com.marios.swipephotocleaner.ui.SortSimilarityRoute
import com.marios.swipephotocleaner.ui.ScanInput
import com.marios.swipephotocleaner.ui.dateCandidates
import com.marios.swipephotocleaner.ui.retainsDateSnapshot
import com.marios.swipephotocleaner.ui.DateRefreshApproval
import com.marios.swipephotocleaner.ui.isCorrectionCandidate
import com.marios.swipephotocleaner.core.CaptureEvidence
import com.marios.swipephotocleaner.core.CaptureEvidenceSource
import com.marios.swipephotocleaner.core.DateRepairScope
import com.marios.swipephotocleaner.core.IndexRefreshResult
import com.marios.swipephotocleaner.core.assessCaptureDay
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class)
class SimilarityDeviceTest {
    /** Separate-UID originals with actual synthetic GPS metadata and MP4.
     * The fixture supplies the digest of the bytes it wrote, independently
     * of the app's original-byte reader. No private media or real location. */
    private suspend fun verifyForeignOriginalDuplicates(context: android.content.Context) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val resolver = context.contentResolver
        val fixture = Uri.parse("content://com.marios.swipephotocleaner.m06fixture")
        val created = linkedMapOf<Uri, Pair<Long, String>>()
        fun create(method: String, variant: String? = null): Uri {
            val result = requireNotNull(resolver.call(fixture, method, variant, null))
            val uri = Uri.parse(requireNotNull(result.getString("uri")))
            created[uri] = result.getLong("size") to requireNotNull(result.getString("sha256"))
            return uri
        }
        try {
            val a = create("createOriginalDuplicate", "a")
            val copy = create("createOriginalDuplicate", "a")
            val metadataOnly = create("createOriginalDuplicate", "b")
            val video = create("createVideo")
            val videoCopy = create("createVideo")
            assertEquals(created.getValue(a), created.getValue(copy))
            assertEquals(created.getValue(a).first, created.getValue(metadataOnly).first)
            assertNotEquals(created.getValue(a).second, created.getValue(metadataOnly).second)
            assertEquals(created.getValue(video), created.getValue(videoCopy))
            val catalog = MediaCatalog(context)
            val photoInput = catalog.loadPhotos().filter { it.uri in setOf(a, copy, metadataOnly) }
            val videoInput = catalog.loadVideos().filter { it.uri in setOf(video, videoCopy) }
            assertEquals(3, photoInput.size)
            assertEquals(2, videoInput.size)
            assertEquals("Fresh CI app must not be pre-granted original access",
                android.content.pm.PackageManager.PERMISSION_DENIED,
                context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION))
            for (photo in photoInput) assertNull("Foreign original must not be replaced by redacted bytes",
                hashOriginalMedia(resolver, photo))
            val deniedProgress = mutableListOf<DuplicateScanProgress>()
            val denied = scanDuplicateFolders(context, photoInput) { deniedProgress += it }
            assertEquals(DuplicateScanProgress(DuplicateScanStage.VERIFYING, 0, 0), deniedProgress.last())
            assertTrue(denied.groups.isEmpty())
            assertEquals(3, denied.skipped)
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.ACCESS_MEDIA_LOCATION)
            assertEquals(android.content.pm.PackageManager.PERMISSION_GRANTED,
                context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION))
            // A real permission transition invalidates the old gallery revision
            // in production. Capture a new authoritative snapshot for the
            // positive test, retaining the exact original fixture incarnations.
            val oldInput = (photoInput + videoInput).associateBy { it.uri }
            val input = (catalog.loadPhotos() + catalog.loadVideos()).filter { it.uri in created }
            assertEquals(created.keys, input.map { it.uri }.toSet())
            for (media in input) {
                val old = oldInput.getValue(media.uri)
                assertEquals(old.volume, media.volume)
                assertEquals(old.path, media.path)
                assertEquals(old.name, media.name)
                assertEquals(old.databaseVersion, media.databaseVersion)
                assertEquals(old.addedGeneration, media.addedGeneration)
                assertTrue(media.hasDecisionIdentity())
                val expected = created.getValue(media.uri)
                assertEquals(expected.first, media.size)
                assertEquals(expected.second, hashOriginalMedia(resolver, media))
                assertTrue("Fresh fixture row changed before scan: ${media.kind}", catalog.matchesCurrent(media))
            }
            val scanned = scanDuplicateFolders(context, input) { }
            assertEquals("Foreign original scan skipped rows: reasons=${scanned.verificationFailures}; " +
                "kinds=${scanned.unverified.groupingBy { it.kind }.eachCount()}; work=${scanned.work}",
                0, scanned.skipped)
            val sets = exactDuplicateSets(scanned.groups)
            assertEquals(setOf(setOf(a, copy), setOf(video, videoCopy)),
                sets.map { it.copies.map { media -> media.uri }.toSet() }.toSet())
            verifyCombinedBenchmark(context, "foreign-photo-video", input,
                mapOf(SimilarityKind.EXACT to listOf(setOf(a, copy), setOf(video, videoCopy))))
            val plan = DuplicateKeepPlan(sets, setOf(a.toString(), video.toString()))
            assertTrue(verifyExactDuplicatePlan(resolver, plan))
            val visuallyEqualButDifferent = ExactDuplicateSet(input.filter { it.uri in setOf(a, metadataOnly) })
            assertFalse(verifyExactDuplicatePlan(resolver,
                DuplicateKeepPlan(listOf(visuallyEqualButDifferent), setOf(a.toString()))))
            for (media in input) assertEquals(created.getValue(media.uri).second, hashOriginalMedia(resolver, media))
            android.util.Log.i("SPC_SIMILARITY", "foreign_original_denied_granted_metadata_video_verified")
        } finally {
            for (uri in created.keys) {
                val cleaned = requireNotNull(resolver.call(fixture, "cleanup", uri.toString(), null))
                assertEquals(1, cleaned.getInt("deleted"))
            }
        }
    }

    /** Native provider regression on disposable, app-owned originals.
     * Exact scan does not decode an image or load the AI model. */
    private suspend fun verifyBurstAndFolderDuplicates(context: android.content.Context) {
        val resolver = context.contentResolver
        val root = "Pictures/SPCGrouped_${System.nanoTime()}/"
        val owned = linkedMapOf<Uri, ByteArray>()
        fun encoded(color: Int): ByteArray {
            val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            return try {
                bitmap.eraseColor(color)
                ByteArrayOutputStream().use { out ->
                    check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out))
                    out.toByteArray()
                }
            } finally { bitmap.recycle() }
        }
        fun create(folder: String, name: String, bytes: ByteArray): Uri {
            val uri = requireNotNull(resolver.insert(
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, root + folder + "/")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }))
            owned[uri] = bytes
            requireNotNull(resolver.openOutputStream(uri)).use { it.write(bytes) }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null))
            return uri
        }
        // Publishing synthetic MediaStore rows can trigger asynchronous indexing.
        // Settle the fixture's exact current catalog revision, not the desired
        // duplicate result. Never retry a scan or weaken its stale-row checks.
        suspend fun settledPhotos(): List<GalleryPhoto> = withTimeout(15_000L) {
            val catalog = MediaCatalog(context)
            var previous: List<GalleryPhoto>? = null
            var stableSince = 0L
            var settled: List<GalleryPhoto>? = null
            while (settled == null) {
                val current = catalog.loadPhotos().filter { it.uri in owned }
                val coherent = current.map { it.uri }.toSet() == owned.keys &&
                    current.all { catalog.matchesCurrent(it) }
                val now = SystemClock.elapsedRealtime()
                if (!coherent || current != previous) {
                    previous = if (coherent) current else null
                    stableSince = now
                } else if (now - stableSince >= 1_500L) {
                    settled = current
                }
                if (settled == null) delay(100)
            }
            requireNotNull(settled)
        }
        try {
            val red = encoded(Color.RED)
            val blue = encoded(Color.BLUE)
            val green = encoded(Color.GREEN)
            val a1 = create("A", "20261208_131415_001.jpg", red)
            val a2 = create("A", "20261208_131415_002.jpg", blue)
            val unique = create("A", "20261208_131415_003.jpg", green)
            val b1 = create("B", if (auditCheckboxProbe()) "20261208_131415_001.jpg" else "renamed.jpg", red)
            val b2 = create("B", "different-name.jpg", blue)
            val photos = settledPhotos()
            assertEquals(5, photos.size)
            assertEquals(setOf(a1, a2, unique), burstGroups(photos).single().photos.map { it.uri }.toSet())
            if (auditCompare2x()) {
                verifyCompareLargeText(context, photos, owned)
                return
            }
            val progress = mutableListOf<DuplicateScanProgress>()
            val result = scanDuplicateFolders(context, photos) { progress += it }
            val candidates = photos.filter { it.sizeKnown && it.size > 0 }
                .groupBy { it.size }.values.filter { it.size > 1 }.sumOf { it.size }
            val hashing = progress.takeWhile { it.stage == DuplicateScanStage.HASHING }
            val verifying = progress.drop(hashing.size)
            assertEquals(DuplicateScanProgress(DuplicateScanStage.HASHING, 0, candidates), hashing.first())
            assertEquals(DuplicateScanProgress(DuplicateScanStage.HASHING, candidates, candidates), hashing.last())
            assertEquals(DuplicateScanProgress(DuplicateScanStage.VERIFYING, 0, 4), verifying.first())
            assertEquals(DuplicateScanProgress(DuplicateScanStage.VERIFYING, 4, 4), verifying.last())
            assertTrue(hashing.all { it.total == candidates && it.done in 0..it.total })
            assertTrue(verifying.all { it.stage == DuplicateScanStage.VERIFYING && it.total == 4 && it.done in 0..it.total })
            assertTrue(hashing.zipWithNext().all { (a, b) -> a.done <= b.done })
            assertTrue(verifying.zipWithNext().all { (a, b) -> a.done <= b.done })
            assertEquals("Initial exact scan rejected rows: ${result.verificationFailures}", 0, result.skipped)
            verifyCombinedBenchmark(context, "burst-exact-overlap", photos, mapOf(
                SimilarityKind.EXACT to listOf(setOf(a1,b1), setOf(a2,b2)),
                SimilarityKind.VISUAL to emptyList(), SimilarityKind.SIMILAR to emptyList(),
                SimilarityKind.BURST to listOf(setOf(a1,a2,unique))))
            // Real original descriptors, same exact catalog, and isolated
            // reset operations. Never change organizer or other cache rows.
            val warm = scanDuplicateFolders(context, photos) { }
            assertEquals(result.groups, warm.groups)
            assertEquals(0, warm.skipped)
            assertFalse(warm.cacheUnavailable)
            assertTrue("Expected at least one original digest cache hit", warm.reused > 0)
            val fresh = scanDuplicateFolders(context, photos, ScanCacheMode.FRESH) { }
            assertEquals(0, fresh.reused)
            assertEquals(result.groups, fresh.groups)
            val fingerprints = SimilarityCache.get(context).fingerprints()
            val sentinel = "exact-cache-isolation-${System.nanoTime()}"
            fingerprints.save(CachedFingerprint(sentinel))
            val cleared = scanDuplicateFolders(context, photos, ScanCacheMode.CLEAR) { }
            assertEquals(0, cleared.reused)
            assertEquals(result.groups, cleared.groups)
            assertFalse(cleared.cacheUnavailable)
            assertNotNull(fingerprints.get(sentinel))
            assertTrue(scanDuplicateFolders(context, photos) { }.reused > 0)
            val pair = duplicateFolderPairs(result.groups).single()
            assertEquals(2, pair.exactSets.size)
            assertEquals(setOf(a1,a2,b1,b2), pair.photos.map { it.uri }.toSet())
            assertTrue(verifyDuplicateSets(resolver, pair))
            val choices = pair.decisions(true, false)
            assertEquals(2, choices.values.count { it == "keep" })
            assertEquals(2, choices.values.count { it == "trash" })
            owned.forEach { (uri, bytes) ->
                assertArrayEquals(bytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            }
            verifyGroupedWorkflows(photos, pair, unique, owned)
            // The isolated native accessibility probe owns only these real
            // grouped dialog journeys; the regular method still runs in full.
            if (auditCheckboxProbe() || auditBurstProbe()) return
            // Fresh baseline after the preceding workflow and its provider
            // refreshes, not a catalog snapshot from before those actions.
            val dateInput = MediaCatalog(context).loadPhotos().filter { it.uri in setOf(b1, b2) }
            verifyDateRepairUi(context, dateInput, owned)
            // Extend the real provider fixture after the existing four-policy UI
            // case: one same-folder exact set and one cross-folder three-way set.
            val same = create("A", "unique-copy.jpg", green)
            val third = create("C", "red-third.jpg", red)
            val expandedPhotos = settledPhotos()
            val expanded = scanDuplicateFolders(context, expandedPhotos) { }
            assertEquals(0, expanded.skipped)
            val sets = exactDuplicateSets(expanded.groups)
            assertEquals(setOf(setOf(a1,b1,third), setOf(a2,b2), setOf(unique,same)),
                sets.map { set -> set.copies.map { it.uri }.toSet() }.toSet())
            val inventory = duplicateInventory(sets)
            assertEquals(3, inventory.groups)
            assertEquals(7L, inventory.copies)
            assertEquals(4L, inventory.extraCopies)
            val allPairs = duplicateFolderPairs(expanded.groups)
            assertEquals(3, allPairs.size)
            // Red participates in three pairs; the blue atom adds one
            // match to A/B. The same-folder green atom appears in none.
            assertEquals(8, allPairs.sumOf { it.photos.size })
            val ab = allPairs.single { it.first == pair.first && it.second == pair.second }
            assertEquals(2, ab.exactSets.size)
            assertFalse(ab.preservesOtherCopies(ab.decisions(false, false)) { false })
            assertTrue(ab.preservesOtherCopies(ab.decisions(false, false)) { it.uri == third })
            assertTrue(ab.preservesOtherCopies(ab.decisions(true, false)) { false })
            val thirdAlbum = DuplicateAlbum(expandedPhotos.single { it.uri == third }.volume,
                expandedPhotos.single { it.uri == third }.path)
            val anchored = duplicateFolderPairs(expanded.groups, thirdAlbum)
            assertEquals(2, anchored.size)
            assertTrue(anchored.all { it.first == thirdAlbum || it.second == thirdAlbum })
            assertTrue(anchored.all { it.photos.none { photo -> photo.uri == unique || photo.uri == same } })
            val priorityCounts = duplicatePriorityAlbumCounts(sets)
            assertEquals(mapOf(pair.first to 2, pair.second to 2,
                DuplicateAlbum(expandedPhotos.single { it.uri == third }.volume,
                    expandedPhotos.single { it.uri == third }.path) to 1), priorityCounts)
            val priority = requireNotNull(duplicatePriorityPlan(sets, listOf(pair.second, pair.first)))
            assertEquals(setOf(b1,b2), priority.decisions.filterValues { it == "keep" }.keys.map { it.uri }.toSet())
            assertEquals(setOf(a1,a2,third), priority.decisions.filterValues { it == "trash" }.keys.map { it.uri }.toSet())
            assertTrue(verifyExactDuplicatePlan(resolver, priority))
            val afterScan = MediaCatalog(context).loadPhotos().filter { it.uri in owned }
            assertEquals(expandedPhotos.toSet(), afterScan.toSet())
            owned.forEach { (uri, bytes) ->
                assertArrayEquals(bytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            }
            // Change the real original at the hash/verification boundary.
            // Keep the length identical: a cached group may not be published
            // merely because its previous size or digest matched.
            val modifiedRed = red.copyOf().also { bytes ->
                bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
            }
            var changedDuringVerification = false
            val lateEdit = scanDuplicateFolders(context, expandedPhotos) { stage ->
                if (!changedDuringVerification && stage.stage == DuplicateScanStage.VERIFYING) {
                    requireNotNull(resolver.openOutputStream(b1, "wt")).use { it.write(modifiedRed) }
                    changedDuringVerification = true
                }
            }
            assertTrue(changedDuringVerification)
            assertEquals(setOf(setOf(a2,b2), setOf(unique,same)),
                exactDuplicateSets(lateEdit.groups).map { set -> set.copies.map { it.uri }.toSet() }.toSet())
            assertTrue(lateEdit.skipped >= 3)
            assertFalse(verifyDuplicateSets(resolver, pair))
            assertFalse(verifyExactDuplicatePlan(resolver, priority))
        } finally {
            owned.keys.forEach { resolver.delete(it, null, null) }
        }
    }

    /** Observe an actual provider-notified catalog revision while the native
     * rescan menu is open. Do not write, replay input, or start a scan. */
    private fun verifyPassiveComparisonRefresh(
        scenario: ActivityScenario<MainActivity>, resolver: android.content.ContentResolver,
        notifyUri: Uri, sourceKeys: Set<String>, expectedUris: Set<Uri>
    ) {
        require(notifyUri in expectedUris)
        var revision = -1
        var generation = -1L
        scenario.onActivity { activity ->
            val vm = ViewModelProvider(activity)[OrganizerViewModel::class.java]
            revision = vm.gallerySnapshot.value.permissionRevision
            generation = vm.compareSession.combined.attemptGeneration
            assertNull(vm.compareSession.combined.input)
        }
        resolver.notifyChange(notifyUri, null)
        val deadline = SystemClock.uptimeMillis() + 15_000L
        var refreshed = false
        do {
            scenario.onActivity { activity ->
                val vm = ViewModelProvider(activity)[OrganizerViewModel::class.java]
                val snapshot = vm.gallerySnapshot.value
                val current = snapshot.photos.filter { SortScope.folderKey(it.volume, it.path) in sourceKeys }
                refreshed = snapshot.permissionRevision > revision && !snapshot.failed &&
                    current.map { it.uri }.toSet() == expectedUris &&
                    current.all { vm.isGalleryPhotoCurrent(it, snapshot.permissionRevision) }
                if (refreshed) {
                    assertNull(vm.compareSession.combined.input)
                    assertEquals(generation, vm.compareSession.combined.attemptGeneration)
                }
            }
            if (!refreshed) SystemClock.sleep(100)
        } while (!refreshed && SystemClock.uptimeMillis() < deadline)
        assertTrue("Owned URI notification must publish a new authoritative revision", refreshed)
    }

    /** Keep this suspend flow out of the already large grouped provider test.
     * Same actual native input, captured fixture and assertions; no new JUnit identity. */
    private suspend fun verifyIndependentCompareTools(
        scenario: ActivityScenario<MainActivity>, device: UiDevice,
        allUris: Set<String>, burstUris: Set<String>,
        duplicateInventory: (String) -> Unit, capture: (String) -> Unit,
        assertUnchanged: suspend () -> Unit
    ) {
        fun tap(tag: String, label: String) {
            val (x, y) = awaitNativeAction(device, tag, label, enabled = true,
                timeoutMs = 30_000, stableForMs = 300)
            assertTrue(device.click(x, y))
        }
        fun node(label: String) = requireNotNull(device.wait(Until.findObject(By.text(label)), 30_000)) {
            "Missing Compare UI: $label; " + nativeWindowEvidence("comparison", "similarity", "galleryCompare")
        }
        // Physical UI choices on the same real provider scope. Check
        // actual results/attempt identity, not only visible chip labels.
        fun toolStatus(request: ComparisonRequest, expected: String) {
            val tag = "comparisonToolStatus:${request.name}"
            findVisibleListNode(device, "comparisonToolsList", By.res(tag), "$request status")
            requireNotNull(device.wait(Until.findObject(By.res(tag).text(expected)), 15_000))
        }
        fun toolAction(tag: String, label: String) {
            findVisibleListNode(device, "comparisonToolsList", By.res(tag).enabled(true), label)
            tap(tag, label)
        }
        fun settledResult(request: ComparisonRequest): Pair<Long, ComparisonAnalysisResult> {
            val resultRoot = device.wait(Until.findObject(By.res("similarityResults")), 60_000)
            if (resultRoot == null && auditCheckboxProbe()) {
                var state = ""
                scenario.onActivity { activity ->
                    val vm = ViewModelProvider(activity)[OrganizerViewModel::class.java]
                    val session = vm.compareSession
                    val scan = session.combined
                    val input = scan.input?.photos?.map { it.uri.toString() }?.toSet()
                    state = "request=${session.combinedRequest} generation=${scan.attemptGeneration} " +
                        "input=${input?.size} exactScope=${input == allUris} result=${scan.result != null} " +
                        "failed=${scan.failed} cancelled=${scan.cancelled} " +
                        "galleryRevision=${vm.gallerySnapshot.value.permissionRevision}"
                }
                android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_COMPARE_FAILURE $state " +
                    nativeWindowEvidence("comparison", "similarity", "galleryCompare"))
                runCatching { capture("audit-compare-failure") }
            }
            requireNotNull(resultRoot) { "Missing actual Compare result: $request" }
            var result: Pair<Long, ComparisonAnalysisResult>? = null
            scenario.onActivity { activity ->
                val session = ViewModelProvider(activity)[OrganizerViewModel::class.java].compareSession
                val analysis = requireNotNull(session.combined.result)
                assertEquals(request, session.combinedRequest)
                assertEquals(allUris, analysis.snapshot.media.map { it.uri.toString() }.toSet())
                assertEquals(allUris, session.combined.input?.photos?.map { it.uri.toString() }?.toSet())
                result = session.combined.attemptGeneration to analysis
            }
            return requireNotNull(result)
        }
        toolStatus(ComparisonRequest.EXACT, "Not scanned")
        toolStatus(ComparisonRequest.VISUAL, "Not scanned")
        toolStatus(ComparisonRequest.SIMILAR, "Not scanned")
        toolStatus(ComparisonRequest.BURST, "Not scanned")
        toolAction("comparisonScan:EXACT", "Scan")
        val (exactGeneration, exactOnly) = settledResult(ComparisonRequest.EXACT)
        assertEquals(ComparisonCompletion.COMPLETE, exactOnly.exact.completion)
        assertEquals(2, exactOnly.exact.groups.size)
        assertEquals(listOf(ComparisonCompletion.NOT_RUN, ComparisonCompletion.NOT_RUN, ComparisonCompletion.NOT_RUN),
            listOf(exactOnly.visual.completion, exactOnly.similar.completion, exactOnly.burst.completion))
        assertNull(exactOnly.visualScan)
        duplicateInventory("2 groups · 4 copies · 2 extra")
        tap("comparisonTools", "Scan tools")
        toolStatus(ComparisonRequest.EXACT, "2 groups")
        toolStatus(ComparisonRequest.VISUAL, "Not scanned")
        toolStatus(ComparisonRequest.BURST, "Not scanned")
        // Open the exact result, with no new scan or scope refresh.
        toolAction("comparisonView:EXACT", "View")
        val (viewGeneration, viewed) = settledResult(ComparisonRequest.EXACT)
        assertEquals(exactGeneration, viewGeneration)
        assertSame(exactOnly, viewed)
        tap("comparisonTools", "Scan tools")
        findVisibleListNode(device, "comparisonToolsList",
            By.res("galleryCompareStart").enabled(true), "Run all")
        capture("comparison-tools-exact")
        toolAction("comparisonScan:BURST", "Scan")
        val (burstGeneration, burstOnly) = settledResult(ComparisonRequest.BURST)
        assertTrue(burstGeneration > exactGeneration)
        assertNotSame(exactOnly, burstOnly)
        assertEquals(ComparisonCompletion.COMPLETE, burstOnly.burst.completion)
        assertEquals(burstUris, burstOnly.burst.groups.single().photos.map { it.uri.toString() }.toSet())
        assertEquals(listOf(ComparisonCompletion.NOT_RUN, ComparisonCompletion.NOT_RUN, ComparisonCompletion.NOT_RUN),
            listOf(burstOnly.exact.completion, burstOnly.visual.completion, burstOnly.similar.completion))
        assertNull(burstOnly.exactScan)
        assertNull(burstOnly.visualScan)
        tap("comparisonTools", "Scan tools")
        toolStatus(ComparisonRequest.EXACT, "Not scanned")
        toolStatus(ComparisonRequest.BURST, "1 group")
        findVisibleListNode(device, "comparisonToolsList",
            By.res("galleryCompareStart").enabled(true), "Run all")
        capture("comparison-tools-burst")
        assertUnchanged()
        // A tiny fixture can finish before a physical Cancel arrives.
        // Hold a controlled in-progress job on the real ViewModel and
        // exact same native screen; never inject a synthetic result.
        // Real provider behavior is tested by the requests above.
        val heldStarted = CompletableDeferred<Unit>()
        val heldStopped = CompletableDeferred<Unit>()
        val heldResult = CompletableDeferred<ComparisonAnalysisResult>()
        var cancelGeneration = -1L
        var cancelInput: ScanInput? = null
        try {
            scenario.onActivity { activity ->
                val session = ViewModelProvider(activity)[OrganizerViewModel::class.java].compareSession
                val input = requireNotNull(session.combined.input)
                cancelInput = input
                session.combined.reset()
                session.showTools = false
                session.combined.start(requireNotNull(session.scope), input,
                    ComparisonProgress(ComparisonStage.BURST, "Recognizing burst names", 2, input.photos.size)) {
                    try {
                        heldStarted.complete(Unit)
                        heldResult.await()
                    } finally { heldStopped.complete(Unit) }
                }
                cancelGeneration = session.combined.attemptGeneration
            }
            withTimeout(10_000L) { heldStarted.await() }
            val fixedCount = "Recognizing burst names · 2 / ${allUris.size}"
            node(fixedCount)
            capture("comparison-progress-held")
            node(fixedCount)
            scenario.onActivity { activity ->
                val scan = ViewModelProvider(activity)[OrganizerViewModel::class.java].compareSession.combined
                assertEquals(ComparisonProgress(ComparisonStage.BURST, "Recognizing burst names", 2, allUris.size), scan.progress)
                assertEquals(cancelGeneration, scan.attemptGeneration)
                assertNull(scan.result)
            }
            tap("similarityCancelScan", "Cancel scan")
            withTimeout(10_000L) { heldStopped.await() }
            node("Scan cancelled. No files or decisions changed.")
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            node("Scan cancelled. No files or decisions changed.")
            scenario.onActivity { activity ->
                val session = ViewModelProvider(activity)[OrganizerViewModel::class.java].compareSession
                assertEquals(ComparisonRequest.BURST, session.combinedRequest)
                assertTrue(session.combined.cancelled)
                assertEquals(cancelInput, session.combined.input)
                assertNull(session.combined.result)
                assertNull(session.combined.progress)
                assertTrue(session.combined.attemptGeneration > cancelGeneration)
                assertFalse(session.combined.cancel(requireNotNull(cancelInput), cancelGeneration))
            }
            tap("comparisonCancelledTools", "Scan tools")
            toolStatus(ComparisonRequest.BURST, "Not scanned")
        } finally { heldResult.cancel() }
        toolAction("galleryCompareStart", "Run all")
        val (allGeneration, allResult) = settledResult(ComparisonRequest.ALL)
        assertTrue(allGeneration > burstGeneration)
        assertNotSame(burstOnly, allResult)
        assertEquals(ComparisonCompletion.COMPLETE, allResult.exact.completion)
        assertEquals(ComparisonCompletion.COMPLETE, allResult.burst.completion)
    }

    /** Exercise the real Sort and Similarity controls and their actual durable
     * Room results with the same five provider originals. No system deletion. */
    private suspend fun verifyGroupedWorkflows(
        photos: List<GalleryPhoto>, duplicatePair: DuplicateFolderPair, unique: Uri,
        originals: Map<Uri, ByteArray>
    ) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val dao = AppDatabase.get(context).dao()
        val device = UiDevice.getInstance(instrumentation)
        val burst = burstGroups(photos).single()
        val burstUris = burst.photos.map { it.uri.toString() }.toSet()
        val allUris = photos.map { it.uri.toString() }.toSet()
        val before = dao.allPending().toSet()
        val prefs = context.getSharedPreferences("sort_scopes", android.content.Context.MODE_PRIVATE)
        val source = burst.photos.first()
        val sourceKeys = photos.map { SortScope.folderKey(it.volume, it.path) }.toSet()
        val pairs = mutableListOf<FolderPair>()
        fun auditStage(stage: String) {
            if (auditCheckboxProbe()) android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_CHECKBOX_STAGE $stage")
        }
        fun node(label: String) = requireNotNull(device.wait(Until.findObject(By.text(label)), 30_000)) {
            "Missing actual grouped UI: $label; " + nativeWindowEvidence("similarity", "duplicate", "sort")
        }
        fun tap(tag: String, label: String) {
            val (x, y) = awaitNativeAction(device, tag, label, enabled = true, timeoutMs = 30_000, stableForMs = 300)
            assertTrue(device.click(x, y))
        }
        fun capture(label: String) {
            device.waitForIdle()
            val dir = "/data/local/tmp/SwipePhotoCleanerM07"
            device.executeShellCommand("mkdir -p $dir")
            device.executeShellCommand("screencap -p $dir/$label.png")
            assertTrue(device.executeShellCommand("ls -l $dir/$label.png").contains("$label.png"))
        }
        // The global summary is a tagged, read-only result, not an
        // unrelated Text from a different window. Observe a coherent
        // native subtree before asserting its exact counts.
        fun duplicateInventory(expected: String) {
            val tags = setOf("similarityResults", "duplicateInventory")
            val deadline = SystemClock.uptimeMillis() + 30_000L
            var prior = emptyMap<String, NativeNodeSnapshot>()
            var current = emptyMap<String, NativeNodeSnapshot>()
            do {
                current = freshNativeNodes(tags)
                val root = current["similarityResults"]
                val summary = current["duplicateInventory"]
                if (root != null && summary != null && root.bounds.contains(summary.bounds) &&
                    current == prior) {
                    assertEquals("Exact duplicate inventory", expected, summary.text)
                    return
                }
                prior = current
                SystemClock.sleep(150)
            } while (SystemClock.uptimeMillis() < deadline)
            runCatching { capture("similarity-duplicate-inventory-diagnostic") }
            val labels = runCatching {
                device.findObjects(By.clazz("android.widget.TextView")).take(25)
                    .map { runCatching { it.text }.getOrNull() }
            }.getOrDefault(emptyList())
            throw AssertionError("Missing coherent duplicate inventory: expected=$expected, observed=$current, " +
                "foreground=${device.currentPackageName}, labels=$labels; " +
                nativeWindowEvidence("similarity", "duplicate", "sort", "gallery"))
        }
        suspend fun setup(label: String, folders: Set<String>): FolderPair {
            val pair = FolderPair(leftPath = "Pictures/SPCGroupLeft_${System.nanoTime()}/",
                rightPath = "Pictures/SPCGroupRight_${System.nanoTime()}/", name = label)
            val id = requireNotNull(dao.savePairWithOrder(pair))
            return pair.copy(id = id).also {
                pairs += it
                assertTrue(prefs.edit().putStringSet("pair:$id:folders", folders).commit())
            }
        }
        fun openPair(pair: FolderPair) {
            findVisibleListNode(device, "homeList", By.res("pairSort:${pair.id}"), pair.name ?: "Grouped pair").click()
        }
        fun readyBounds(uri: Uri): Rect {
            val tag = "sortPhoto:$uri"
            val deadline = SystemClock.uptimeMillis() + 30_000
            var previous: Rect? = null
            fun inspect(n: AccessibilityNodeInfo): Rect? {
                if (n.viewIdResourceName == tag && n.refresh() && n.viewIdResourceName == tag &&
                    n.isVisibleToUser && n.isEnabled && n.stateDescription?.toString() == "Ready to swipe") {
                    val bounds = Rect()
                    n.getBoundsInScreen(bounds)
                    if (!bounds.isEmpty && bounds.left >= 0 && bounds.right <= device.displayWidth &&
                        bounds.top >= 0 && bounds.bottom <= device.displayHeight) return bounds
                }
                for (i in 0 until n.childCount) {
                    val child = n.getChild(i) ?: continue
                    try { inspect(child)?.let { return it } } finally { child.recycle() }
                }
                return null
            }
            do {
                val root = freshNativeRoot(instrumentation.uiAutomation)
                val bounds = try { root?.let(::inspect) } finally { root?.recycle() }
                if (bounds != null && bounds == previous) return bounds
                previous = bounds
                SystemClock.sleep(150)
            } while (SystemClock.uptimeMillis() < deadline)
            error("Burst representative did not become swipe ready: " + nativeWindowEvidence("sortPhoto:"))
        }
        try {
            val first = setup("Burst native validation", setOf(SortScope.folderKey(source.volume, source.path)))
            val second = setup("Duplicates native validation", sourceKeys)
            val representative = sortGallery(burst.photos).first()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                // Keep the full integrated journey intact. The isolated label
                // observer starts directly at Compare; the independently
                // executed burst probe owns the earlier failed swipe.
                if (!auditCheckboxProbe()) {
                    openPair(first)
                    node("Burst · 3 photos")
                    node("Swipe sorts all 3")
                    readyBounds(representative.uri)
                    capture("sort-burst-card")
                    tap("sortBurstOpen", "Review individually")
                    requireNotNull(device.wait(Until.findObject(By.textStartsWith("Burst shots · 3 remaining")), 30_000))
                    assertFalse(device.hasObject(By.res("sortBurstOpen")))
                    tap("sortClearGroup", "Clear group")
                    node("Burst · 3 photos")
                    val bounds = readyBounds(representative.uri)
                    if (auditBurstProbe()) {
                        val vmState = scenario.let {
                            var state = ""
                            it.onActivity { activity ->
                                val vm = ViewModelProvider(activity)[OrganizerViewModel::class.java]
                                val snapshot = vm.gallerySnapshot.value
                                state = "revision=${snapshot.permissionRevision} failed=${snapshot.failed} " +
                                    "current=${burst.photos.count { p -> vm.isGalleryPhotoCurrent(p, snapshot.permissionRevision) }}"
                            }
                            state
                        }
                        android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_BURST_BEFORE width=${bounds.width()} height=${bounds.height()} " +
                            "dx=${bounds.width()/2} pending=${dao.allPending().count { it.photoUri in burstUris }} $vmState")
                    }
                    assertTrue(device.swipe(bounds.left + bounds.width() / 4, bounds.centerY(),
                        bounds.left + bounds.width() * 3 / 4, bounds.centerY(), 20))
                    try {
                        // Native export may combine the completion heading
                        // with its adjacent detail. Run 52971538745 showed the
                        // correct rendered heading, 3 pending and 100% despite
                        // the whole-node exact text lookup timing out. Match
                        // the heading prefix, still require this Sort stage
                        // and the independent exact queue/Undo checks below.
                        requireNotNull(device.wait(Until.findObject(By.textStartsWith("Sorting completed")), 30_000)) {
                            "Missing actual grouped completion heading; " +
                                nativeWindowEvidence("sortPhotoStage", "sortPending", "sortProgress")
                        }
                        assertTrue(device.hasObject(By.res("sortPhotoStage")))
                    } catch (failure: Exception) {
                        if (auditBurstProbe()) {
                            var state = ""
                            scenario.onActivity { activity ->
                                val vm = ViewModelProvider(activity)[OrganizerViewModel::class.java]
                                val snapshot = vm.gallerySnapshot.value
                                state = "revision=${snapshot.permissionRevision} failed=${snapshot.failed} " +
                                    "current=${burst.photos.count { p -> vm.isGalleryPhotoCurrent(p, snapshot.permissionRevision) }}"
                            }
                            // Record only fixed, non-private app terminal labels,
                            // not arbitrary provider names or the desired assertion.
                            val labels = listOf("Sorting completed", "Group sorting completed",
                                "Waiting for saved decisions…", "No eligible media remaining",
                                "No current photos in this group", "No photos match these filters",
                                "No media match these filters", "No photos to sort", "No media to sort",
                                "Loading progress…", "Unable to read saved sorting progress.",
                                "Unable to read gallery.", "End of session ·")
                                .filter { device.hasObject(By.textStartsWith(it)) }
                            android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_BURST_FAILURE pending=${dao.allPending().count { it.photoUri in burstUris }} $state labels=$labels")
                            runCatching { capture("audit-burst-failure") }
                        }
                        throw failure
                    }
                    // Wait for the post-commit actionable pending control; the
                    // optimistic deck alone is not evidence of a saved transaction.
                    awaitNativeAction(device, "sortPending", "Pending folders (3)", enabled = true, stableForMs = 300)
                    val queued = dao.allPending().toSet() - before
                    assertEquals(burstUris, queued.map { row -> row.photoUri }.toSet())
                    assertTrue(queued.all { row -> row.target == "folder" && row.destinationPath == first.rightPath })
                    val latest = requireNotNull(dao.latestUndoEvent())
                    val batch = requireNotNull(latest.decisionBatchId)
                    assertEquals(burstUris, dao.activeDecisionBatch(batch).map { e -> e.photoUri }.toSet())
                    requireNotNull(device.wait(Until.findObject(By.desc("Undo").enabled(true)), 30_000)).click()
                    node("Burst · 3 photos")
                    readyBounds(representative.uri)
                    awaitNativeAction(device, "sortPending", "Pending folders (0)", enabled = true, stableForMs = 300)
                    assertEquals(before, dao.allPending().toSet())
                    assertTrue(dao.activeDecisionBatch(batch).isEmpty())
                    assertOrdinarySwipeHasNoComparisonSearch(device)
                    closeSortingAndAwaitRoot(device, "homeList")
                    if (auditBurstProbe()) {
                        android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_BURST_SEPARATE_PASS queued=3 undo=3")
                        return@use
                    }
                }
                openUnifiedCompareScope(device, sourceKeys)
                verifyIndependentCompareTools(scenario, device, allUris, burstUris, ::duplicateInventory, ::capture) {
                    assertEquals(before, dao.allPending().toSet())
                    originals.forEach { (uri, bytes) ->
                        assertArrayEquals(bytes, requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() })
                    }
                }
                lateinit var retainedAnalysis: ComparisonAnalysisResult
                var retainedGeneration = -1L
                scenario.onActivity { activity ->
                    val scan = ViewModelProvider(activity)[OrganizerViewModel::class.java].compareSession.combined
                    retainedAnalysis = requireNotNull(scan.result)
                    retainedGeneration = scan.attemptGeneration
                }
                tap("similarityCategory:BURST", "Burst shots (1)")
                node("Recognized burst sequences in accessible, included sources · no image analysis.")
                scenario.onActivity { activity ->
                    val scan = ViewModelProvider(activity)[OrganizerViewModel::class.java].compareSession.combined
                    assertSame(retainedAnalysis, scan.result)
                    assertEquals(retainedGeneration, scan.attemptGeneration)
                }
                node("Sort frames")
                capture("similarity-burst-results")
                findVisibleListNode(device, "similarityResultsList", By.res("comparisonGroupActions:${burst.id}"), "Group Actions")
                tap("comparisonGroupActions:${burst.id}", "Actions")
                node("Choose photo decisions")
                requireNotNull(device.wait(Until.findObject(By.res("comparisonSelectedCount").text("0 selected")), 15_000))
                awaitNativeAction(device, "confirmComparisonDecision", "Confirm 0", enabled = false)
                if (auditCheckboxProbe()) {
                    // Independent Compare deliberately ignores Swipe folder
                    // exclusions. Exercise actual unavailable-pending state
                    // using a locked synthetic row, without a provider write
                    // or starting a media operation. Restore the exact queue.
                    val photo = burst.photos.first()
                    val tag = "comparisonDecision:${photo.uri}"
                    val label = "Select ${photo.name} · ${photo.path} · ${photo.volume}"
                    val locked = PendingDecision(photo.uri.toString(), null, "trash", photo.path,
                        photo.volume, photo.name, photo.captureMs, photo.modifiedMs,
                        sourceSize = photo.size, operationState = "quarantined",
                        sourceGeneration = photo.generation, sourceVersion = photo.databaseVersion,
                        sourceAddedGeneration = photo.addedGeneration)
                    assertNull(dao.pendingFor(locked.photoUri))
                    try {
                        dao.savePending(locked)
                        findVisibleListNode(device, "comparisonDecisionList", By.res(tag), "Unavailable comparison checkbox")
                        assertAuditCheckbox("comparison-disabled", tag, label, false, enabled = false)
                        awaitNativeAction(device, "confirmComparisonDecision", "Confirm 0", enabled = false)
                        assertEquals(before + locked, dao.allPending().toSet())
                    } finally {
                        dao.removePendingChunk(listOf(locked.photoUri))
                    }
                    assertEquals(before, dao.allPending().toSet())
                    assertAuditCheckbox("comparison-restored", tag, label, false)
                }
                tap("comparisonSelectEligible", "Select eligible")
                requireNotNull(device.wait(Until.findObject(By.res("comparisonSelectedCount").text("3 selected")), 15_000))
                awaitNativeAction(device, "confirmComparisonDecision", "Confirm 3", enabled = true)
                if (auditCheckboxProbe()) {
                    val photo = burst.photos.first()
                    findVisibleListNode(device, "comparisonDecisionList", By.textContains(photo.name), "Comparison photo label")
                    val tag = "comparisonDecision:${photo.uri}"
                    val label = "Select ${photo.name} · ${photo.path} · ${photo.volume}"
                    assertAuditCheckbox("comparison", tag, label, true, perform = true)
                    requireNotNull(device.wait(Until.findObject(By.res("comparisonSelectedCount").text("2 selected")), 15_000))
                    assertAuditCheckbox("comparison", tag, label, false, perform = true)
                    requireNotNull(device.wait(Until.findObject(By.res("comparisonSelectedCount").text("3 selected")), 15_000))
                    assertAuditCheckbox("comparison", tag, label, true)
                    android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_CHECKBOX_VERIFIED context=comparison toggles=2 disabled=true")
                }
                capture("comparison-group-actions")
                tap("comparisonSelectEligible", "Deselect all")
                awaitNativeAction(device, "confirmComparisonDecision", "Confirm 0", enabled = false)
                tap("comparisonCancelDecision", "Cancel")
                requireNotNull(device.wait(Until.findObject(By.res("similarityResults")), 15_000))
                assertEquals(before, dao.allPending().toSet())
                scenario.onActivity { activity ->
                    val scan = ViewModelProvider(activity)[OrganizerViewModel::class.java].compareSession.combined
                    assertSame(retainedAnalysis, scan.result)
                    assertEquals(retainedGeneration, scan.attemptGeneration)
                }
                if (!auditCheckboxProbe()) {
                    findVisibleListNode(device, "similarityResultsList", By.res("similaritySort:${burst.id}"), "Sort frames")
                    tap("similaritySort:${burst.id}", "Sort frames")
                    requireNotNull(device.wait(Until.findObject(By.res("compareSortMode:${first.id}").enabled(true)), 30_000)).click()
                    requireNotNull(device.wait(Until.findObject(By.textStartsWith("Burst shots · 3 remaining")), 30_000))
                    assertFalse(device.hasObject(By.res("sortBurstOpen")))
                    tap("sortClearGroup", "Clear group")
                    node("Burst · 3 photos")
                    closeSortingAndAwaitRoot(device, "galleryCompare")
                    // Model the loss of the in-memory group owner independently
                    // of the saved route requirement. No wider deck or implicit
                    // classification may replace that group.
                    tap("similaritySort:${burst.id}", "Sort frames")
                    requireNotNull(device.wait(Until.findObject(By.res("compareSortMode:${first.id}").enabled(true)), 30_000)).click()
                    requireNotNull(device.wait(Until.findObject(By.textStartsWith("Burst shots · 3 remaining")), 30_000))
                    scenario.onActivity { activity ->
                        ViewModelProvider(activity)[OrganizerViewModel::class.java]
                            .sortSimilarityRoute.retire("pair:${first.id}")
                    }
                    requireNotNull(device.wait(Until.findObject(By.res("sortGroupUnavailable")), 30_000))
                    assertFalse(device.hasObject(By.res("sortPhotoStage")))
                    assertFalse(device.hasObject(By.res("sortBurstOpen")))
                    assertEquals(before, dao.allPending().toSet())
                    capture("sort-group-unavailable")
                    tap("sortGroupUnavailableBack", "Return")
                    requireNotNull(device.wait(Until.findObject(By.res("galleryCompare")), 30_000))
                }
                tap("similarityCategory:DUPLICATE_FOLDERS", "Exact duplicates (2)")
                duplicateInventory("2 groups · 4 copies · 2 extra")
                scenario.onActivity { activity ->
                    val scan = ViewModelProvider(activity)[OrganizerViewModel::class.java].compareSession.combined
                    assertSame(retainedAnalysis, scan.result)
                    assertEquals(retainedGeneration, scan.attemptGeneration)
                }
                awaitNativeAction(device, "similarityCategory:DUPLICATE_FOLDERS", "Exact duplicates (2)", enabled = true)
                val exactCopies = if (auditCheckboxProbe()) duplicatePair.exactSets.single { copies ->
                    copies.map { it.name }.distinct().size == 1
                } else duplicatePair.exactSets.first()
                val firstCover = exactCopies.minByOrNull { it.uri.toString() }!!
                findVisibleListNode(device, "duplicateFileList", By.res("duplicateFile:${firstCover.uri}"), "One exact file cover")
                capture("similarity-duplicate-files")
                val detailTag = "duplicateFileDetails:${firstCover.uri}"
                val pendingBeforeDisclosure = dao.allPending().toSet()
                val keptBeforeDisclosure = exactCopies.associate { it.uri to dao.keptFor(it.uri.toString()) }
                assertTrue(exactCopies.all { photo ->
                    pendingBeforeDisclosure.none { it.photoUri == photo.uri.toString() } &&
                        keptBeforeDisclosure[photo.uri] == null && dao.activeEventFor(photo.uri.toString()) == null
                })
                findVisibleListNode(device, "duplicateFileList", By.res(detailTag), "Exact copy disclosure").click()
                awaitNativeAction(device, detailTag, "Show less", enabled = true)
                for (photo in exactCopies) {
                    val albumTag = "duplicateFileAlbum:${firstCover.uri}:${photo.volume}:${photo.path}"
                    val albumNode = findVisibleListNode(device, "duplicateFileList", By.res(albumTag), "Full exact album identity")
                    assertEquals("${photo.path} · ${photo.volume}", albumNode.text)
                    val copyNode = findVisibleListNode(device, "duplicateFileList",
                        By.res("duplicateFileCopy:${firstCover.uri}:${photo.uri}"), "Exact copy and local state")
                    assertEquals("${photo.name} · Not classified", copyNode.text)
                }
                findVisibleListNode(device, "duplicateFileList", By.res(detailTag), "Collapse exact copy details").click()
                awaitNativeAction(device, detailTag, "Show all copies", enabled = true)
                assertTrue(device.wait(Until.gone(By.res("duplicateFileCopy:${firstCover.uri}:${firstCover.uri}")), 8_000) == true)
                assertEquals(pendingBeforeDisclosure, dao.allPending().toSet())
                for (photo in exactCopies) assertEquals(keptBeforeDisclosure[photo.uri], dao.keptFor(photo.uri.toString()))
                tap("duplicateByFolder", "By folder")
                node("2 matching files · 4 copies")
                awaitNativeAction(device, "similarityCategory:DUPLICATE_FOLDERS", "Exact duplicates (2)", enabled = true)
                capture("similarity-duplicate-folders")
                val choices = listOf(
                    (true to false) to "Keep first folder",
                    (false to true) to "Keep second folder",
                    (true to true) to "Keep both folders",
                    (false to false) to "Keep neither folder"
                )
                for ((index, option) in choices.withIndex()) {
                    tap("manageDuplicateFolders", "Choose folders to keep")
                    tap("duplicateKeep:$index", option.second)
                    val pairImpact = requireNotNull(device.wait(Until.findObject(By.res("duplicatePairImpact")), 15_000))
                    assertEquals(if (index < 2) "2 Keep · 2 Queue trash" else if (index == 2) "4 Keep · 0 Queue trash" else "0 Keep · 4 Queue trash", pairImpact.text)
                    if (index > 0) assertNotNull(device.wait(Until.findObject(
                        By.res("duplicatePairReplacement").text("Replaces existing local decisions.")), 15_000))
                    if (index == 3) {
                        awaitNativeAction(device, "applyDuplicateFolders", "Save decisions", enabled = false)
                        val acknowledge = requireNotNull(device.wait(Until.findObject(By.res("acknowledgeDuplicateNeither")), 15_000))
                        if (auditCheckboxProbe()) {
                            val tag = "acknowledgeDuplicateNeither"
                            val label = "No copy will be kept in either folder. I understand the last copy may be lost."
                            assertAuditCheckbox("last-copy", tag, label, false, perform = true)
                            awaitNativeAction(device, "applyDuplicateFolders", "Save decisions", enabled = true)
                            assertAuditCheckbox("last-copy", tag, label, true, perform = true)
                            awaitNativeAction(device, "applyDuplicateFolders", "Save decisions", enabled = false)
                            assertAuditCheckbox("last-copy", tag, label, false, perform = true)
                            assertAuditCheckbox("last-copy", tag, label, true)
                            capture("audit-last-copy-labelled")
                            android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_CHECKBOX_VERIFIED context=last-copy toggles=3")
                        } else acknowledge.click()
                    }
                    if (index == 0) capture("similarity-duplicate-choice")
                    auditStage("pair-$index-save-start")
                    tap("applyDuplicateFolders", "Save decisions")
                    node("Duplicate decisions saved")
                    auditStage("pair-$index-save-return")
                    val expected = duplicatePair.decisions(option.first.first, option.first.second)
                    val expectedTrash = expected.filterValues { it == "trash" }.keys.map { p -> p.uri.toString() }.toSet()
                    val expectedKeep = expected.filterValues { it == "keep" }.keys.map { p -> p.uri.toString() }.toSet()
                    val newQueue = dao.allPending().toSet() - before
                    assertEquals(expectedTrash, newQueue.map { row -> row.photoUri }.toSet())
                    assertTrue(newQueue.all { row -> row.target == "trash" })
                    val kept = mutableSetOf<String>()
                    for (uri in allUris) if (dao.keptFor(uri) != null) kept += uri
                    assertEquals(expectedKeep, kept)
                    assertNull(dao.activeEventFor(unique.toString()))
                    originals.forEach { (uri, bytes) ->
                        assertArrayEquals(bytes, requireNotNull(context.contentResolver.openInputStream(uri)).use { stream -> stream.readBytes() })
                    }
                    auditStage("pair-$index-close-start")
                    node("Close").click()
                    auditStage("pair-$index-close-return")
                }
                // Priority must operate once across complete sets, replacing
                // only the inspected existing local states. Keep neither was
                // the previous explicit pair policy; Undo restores it exactly.
                val beforePriority = dao.allPending().toSet()
                auditStage("priority-open-start")
                tap("duplicateFolderPriority", "Folder priority")
                auditStage("priority-open-return")
                val priorityTag = "duplicatePriority:${duplicatePair.second.volume}:${duplicatePair.second.path}"
                findVisibleListNode(device, "exactPlanList", By.res(priorityTag), "Rank second folder")
                if (auditCheckboxProbe()) {
                    val album = duplicatePair.second
                    val label = "Include ${album.path.trimEnd('/').substringAfterLast('/')} · 2 copies in folder priority · ${album.path} · ${album.volume}"
                    auditStage("priority-first-toggle-start")
                    assertAuditCheckbox("folder-priority", priorityTag, label, false, perform = true)
                    assertAuditCheckbox("folder-priority", priorityTag, label, true)
                    auditStage("priority-first-toggle-return")
                    // The row's disclosure remains an independent TextButton.
                    val compact = album.path.trimEnd('/').substringAfterLast('/') + " · 2 copies"
                    val disclosure = By.textStartsWith("1. " + compact)
                    auditStage("priority-details-start")
                    findVisibleListNode(device, "exactPlanList", disclosure, "Ranked folder details").click()
                    findVisibleListNode(device, "exactPlanList", By.text("${album.path} · ${album.volume}"), "Expanded exact folder identity")
                    assertAuditCheckbox("folder-priority-disclosure", priorityTag, label, true)
                    findVisibleListNode(device, "exactPlanList", disclosure, "Collapse ranked folder details").click()
                    auditStage("priority-details-return")
                    val other = duplicatePair.first
                    val otherTag = "duplicatePriority:${other.volume}:${other.path}"
                    val otherCompact = other.path.trimEnd('/').substringAfterLast('/') + " · 2 copies"
                    val otherLabel = "Include $otherCompact in folder priority · ${other.path} · ${other.volume}"
                    findVisibleListNode(device, "exactPlanList", By.res(otherTag), "Rank first folder temporarily")
                    assertAuditCheckbox("folder-priority-other", otherTag, otherLabel, false, perform = true)
                    assertAuditCheckbox("folder-priority-other", otherTag, otherLabel, true)
                    findVisibleListNode(device, "exactPlanList", By.textStartsWith("2. " + otherCompact), "Second priority")
                    // An icon's enabled state is not its parent's action
                    // state. Bind the real independent button to the exact
                    // checked row before one semantic action; do not replay
                    // a click when the expected rank transition is missing.
                    try {
                        auditStage("priority-raise-start")
                        performAuditRankAction(otherTag, "Raise folder priority")
                        findVisibleListNode(device, "exactPlanList", By.textStartsWith("1. " + otherCompact), "Raised first priority")
                        findVisibleListNode(device, "exactPlanList", By.textStartsWith("2. " + compact), "Former first is second")
                        auditStage("priority-lower-start")
                        performAuditRankAction(otherTag, "Lower folder priority")
                        findVisibleListNode(device, "exactPlanList", By.textStartsWith("2. " + otherCompact), "Restored second priority")
                        findVisibleListNode(device, "exactPlanList", By.textStartsWith("1. " + compact), "Restored first priority")
                    } catch (failure: Throwable) {
                        runCatching { capture("audit-compare-failure") }
                        android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_CHECKBOX_STAGE priority-rank-failure " +
                            nativeWindowEvidence("exactPlanList", "duplicatePriority:"))
                        throw failure
                    }
                    assertAuditCheckbox("folder-priority-other", otherTag, otherLabel, true, perform = true)
                    assertAuditCheckbox("folder-priority-other", otherTag, otherLabel, false)
                    assertAuditCheckbox("folder-priority", priorityTag, label, true)
                    assertEquals(beforePriority, dao.allPending().toSet())
                    capture("audit-folder-priority-labelled")
                    android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_CHECKBOX_VERIFIED context=folder-priority toggles=3 disclosure=true ranking=true")
                } else findVisibleListNode(device, "exactPlanList", By.res(priorityTag), "Rank second folder").click()
                fun exactImpact(expected: String) {
                    assertNotNull(device.wait(Until.findObject(By.res("exactPlanImpact").text(expected)), 15_000))
                    assertNotNull(device.wait(Until.findObject(
                        By.res("exactPlanReplacement").text("Replaces existing local decisions.")), 15_000))
                }
                exactImpact("2 files · 2 Keep · 2 Queue trash")
                findVisibleListNode(device, "exactPlanList", By.res("duplicateAffectedFiles"), "Affected exact contents").click()
                findVisibleListNode(device, "exactPlanList", By.res("duplicateFile:${firstCover.uri}"), "Actual affected exact content")
                exactImpact("2 files · 2 Keep · 2 Queue trash")
                capture("similarity-duplicate-priority")
                tap("applyExactDuplicatePlan", "Save decisions")
                node("Duplicate decisions saved")
                val expectedPriority = duplicatePair.decisions(false, true)
                assertEquals(expectedPriority.filterValues { it == "trash" }.keys.map { it.uri.toString() }.toSet(),
                    (dao.allPending().toSet() - before).map { it.photoUri }.toSet())
                for ((photo, action) in expectedPriority) assertEquals(action == "keep", dao.keptFor(photo.uri.toString()) != null)
                assertNull(dao.activeEventFor(unique.toString()))
                val priorityBatch = requireNotNull(requireNotNull(dao.latestUndoEvent()).decisionBatchId)
                val priorityMembers = dao.activeDecisionBatch(priorityBatch)
                assertEquals(duplicatePair.photos.map { it.uri.toString() }.toSet(), priorityMembers.map { it.photoUri }.toSet())
                assertEquals(LocalUndoResult.CURSOR_UNCHANGED, dao.undoDecisionBatch(priorityBatch,
                    priorityMembers.associate { it.id to it.identity }, emptySet()))
                assertEquals(beforePriority, dao.allPending().toSet())
                node("Close").click()
                auditStage("keep-copy-open-start")
                tap("duplicateByFile", "By file")
                val set = exactCopies
                if (auditCheckboxProbe()) {
                    assertEquals(1, set.map { it.name }.distinct().size)
                    assertEquals(set.size, set.map { it.volume to it.path }.distinct().size)
                }
                findVisibleListNode(device, "duplicateFileList", By.res("manageDuplicateFile:${firstCover.uri}"), "Choose one exact content")
                tap("manageDuplicateFile:${firstCover.uri}", "Choose")
                for ((index, photo) in set.withIndex()) {
                    val tag = "keepExactCopy:${photo.uri}"
                    findVisibleListNode(device, "exactPlanList", By.res(tag), "Individual physical copy")
                    if (auditCheckboxProbe()) {
                        val label = "Keep ${photo.name} · ${photo.path} · ${photo.volume}"
                        assertAuditCheckbox("keep-copy", tag, label, true, perform = true)
                        assertAuditCheckbox("keep-copy", tag, label, false)
                    } else findVisibleListNode(device, "exactPlanList", By.res(tag), "Individual physical copy").click()
                }
                findVisibleListNode(device, "exactPlanList", By.text("Keep at least one copy."), "Last-copy warning")
                awaitNativeAction(device, "applyExactDuplicatePlan", "Save decisions", enabled = false)
                if (auditCheckboxProbe()) {
                    capture("audit-keep-copy-labelled")
                    android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_CHECKBOX_VERIFIED context=keep-copy toggles=${set.size} same_name=true")
                }
                val keepTag = "keepDuplicateAlbum:${duplicatePair.first.volume}:${duplicatePair.first.path}"
                findVisibleListNode(device, "exactPlanList", By.res(keepTag), "Keep this file's first folder").click()
                exactImpact("1 file · 1 Keep · 1 Queue trash")
                tap("applyExactDuplicatePlan", "Save decisions")
                node("Duplicate decisions saved")
                val kept = set.single { it.volume == duplicatePair.first.volume && it.path == duplicatePair.first.path }
                assertNotNull(dao.keptFor(kept.uri.toString()))
                assertNull(dao.pendingFor(kept.uri.toString()))
                assertEquals(beforePriority.filter { it.photoUri != kept.uri.toString() }.map { it.photoUri }.toSet(),
                    dao.allPending().map { it.photoUri }.toSet())
                val fileBatch = requireNotNull(requireNotNull(dao.latestUndoEvent()).decisionBatchId)
                val fileMembers = dao.activeDecisionBatch(fileBatch)
                assertEquals(set.map { it.uri.toString() }.toSet(), fileMembers.map { it.photoUri }.toSet())
                assertEquals(LocalUndoResult.CURSOR_UNCHANGED, dao.undoDecisionBatch(fileBatch,
                    fileMembers.associate { it.id to it.identity }, emptySet()))
                assertEquals(beforePriority, dao.allPending().toSet())
                assertNull(dao.activeEventFor(unique.toString()))
                originals.forEach { (uri, bytes) ->
                    assertArrayEquals(bytes, requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() })
                }
                node("Close").click()
                android.util.Log.i("SPC_SIMILARITY", "exact_file_priority_and_undo_verified")
                if (auditCheckboxProbe()) return@use

                // The saved-plan dialog has just closed. Observe the actual
                // Compare window before delivering one system Back.
                backFromUnifiedCompare(device)
                node("SwipePhotoCleaner")
                openUnifiedCompareScope(device, sourceKeys, afterPickerOpened = { capture("gallery-duplicates-source-albums") })
                startUnifiedCompare(device)
                tap("similarityCategory:DUPLICATE_FOLDERS", "Exact duplicates (2)")
                node("2 albums")
                duplicateInventory("2 groups · 4 copies · 2 extra")
                assertFalse(device.hasObject(By.res("galleryCompareGrid")))
                val exactCard = SimilarityGroup(SimilarityKind.EXACT, duplicatePair.exactSets.first())
                // Both Undo operations restore the earlier explicit Keep
                // neither policy, not an unclassified group. Exact copies
                // remain inspectable but queued members cannot enter Sort.
                assertEquals(beforePriority, dao.allPending().toSet())
                for (member in exactCard.photos) {
                    assertEquals("trash", dao.pendingFor(member.uri.toString())?.target)
                    assertNull(dao.keptFor(member.uri.toString()))
                }
                findVisibleListNode(device, "duplicateFileList", By.res("groupSortEligibility:${exactCard.id}").text("At most 0 eligible in one sorting mode · need 2"), "No eligible queued copies")
                findVisibleListNode(device, "duplicateFileList", By.res("similaritySort:${exactCard.id}"), "Disabled scoped exact Sort group")
                awaitNativeAction(device, "similaritySort:${exactCard.id}", "Sort group", enabled = false)
                // A/B and individual file preview remain available despite
                // the durable local queue; independent positive Sort after
                // Undo is exercised by the exact-group workflow below.
                findVisibleListNode(device, "duplicateFileList", By.res("similarityCompare:${exactCard.id}"), "Inspectable queued exact copies")
                awaitNativeAction(device, "similarityCompare:${exactCard.id}", "Compare A/B", enabled = true)
                findVisibleListNode(device, "duplicateFileList", By.res("duplicateFile:${firstCover.uri}"), "Scoped exact group")
                capture("gallery-duplicates-results")
                findVisibleListNode(device, "duplicateFileList", By.res("duplicateFilePreview:${firstCover.uri}"), "Scoped exact preview").click()
                requireNotNull(device.wait(Until.findObject(By.res("galleryPhotoPreview")), 15_000))
                node(firstCover.name)
                device.pressBack()
                requireNotNull(device.wait(Until.findObject(By.res("galleryCompare")), 15_000))
                duplicateInventory("2 groups · 4 copies · 2 extra")
                assertEquals(beforePriority, dao.allPending().toSet())
                assertNull(dao.activeEventFor(unique.toString()))
                originals.forEach { (uri, bytes) ->
                    assertArrayEquals(bytes, requireNotNull(context.contentResolver.openInputStream(uri)).use { stream -> stream.readBytes() })
                }
                // An explicit date filter with exactly the same fresh fixture
                // membership must start a new scan, not strand idle progress
                // or reuse a previous result. Read the actual retained owner.
                var previousInput: ScanInput? = null
                var previousResult: DuplicateFolderScan? = null
                var previousRevision = -1L
                scenario.onActivity { activity ->
                    val session = ViewModelProvider(activity)[OrganizerViewModel::class.java].compareSession
                    previousInput = requireNotNull(session.combined.input)
                    previousResult = requireNotNull(session.combined.result?.exactScan)
                    previousRevision = session.scopeRevision
                }
                val recent = SortScope(range = com.marios.swipephotocleaner.core.SortRange.WEEK)
                assertTrue(requireNotNull(previousInput).photos.all {
                    recent.matchesTime(it.captureMs, it.modifiedMs, java.time.Instant.now(),
                        java.time.ZoneId.systemDefault(), it.addedMs)
                })
                tap("galleryCompareDates", "All time")
                node("Last 7 days").click()
                scenario.onActivity { activity ->
                    assertNull(ViewModelProvider(activity)[OrganizerViewModel::class.java].compareSession.combined.result)
                }
                startUnifiedCompare(device, requireExplicitStart = true)
                withTimeout(30_000) {
                    var refreshed = false
                    while (!refreshed) {
                        scenario.onActivity { activity ->
                            val session = ViewModelProvider(activity)[OrganizerViewModel::class.java].compareSession
                            if (session.scopeRevision > previousRevision &&
                                session.combined.result?.exactScan != null && session.combined.result?.exactScan !== previousResult) {
                                assertEquals(previousInput, session.combined.input)
                                refreshed = true
                            }
                        }
                        if (!refreshed) delay(50)
                    }
                }
                node("Last 7 days")
                duplicateInventory("2 groups · 4 copies · 2 extra")
                requireNotNull(device.wait(Until.findObject(By.res("galleryCompareAlbums")), 15_000)).click()
                node("2 selected · ${requireNotNull(previousInput).photos.size} available items")
                tap("cancelSourceAlbums", "Cancel")
                duplicateInventory("2 groups · 4 copies · 2 extra")
                assertEquals(beforePriority, dao.allPending().toSet())
                android.util.Log.i("SPC_SIMILARITY", "duplicate_equal_membership_scope_restart_verified")
                // Provider changes while Duplicates stays open. Equal length
                // is not exact content. Explicit Rescan must refresh both.
                val original = requireNotNull(originals[firstCover.uri])
                val resolver = context.contentResolver
                fun insertRescanFixture(name: String, bytes: ByteArray): Uri {
                    val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.getContentUri(firstCover.volume),
                        ContentValues().apply {
                            put(MediaStore.Images.Media.DISPLAY_NAME, name)
                            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                            put(MediaStore.Images.Media.RELATIVE_PATH, firstCover.path)
                            put(MediaStore.Images.Media.IS_PENDING, 1)
                        }))
                    try {
                        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                        assertEquals(1, resolver.update(uri, ContentValues().apply {
                            put(MediaStore.Images.Media.IS_PENDING, 0)
                        }, null, null))
                        return uri
                    } catch (failure: Throwable) {
                        resolver.delete(uri, null, null)
                        throw failure
                    }
                }
                // The live MediaStore observer can withdraw the current result
                // surface (and its popup) after fixture insert/edit/delete.
                // Before each explicit input, observe the exact current catalog,
                // retained scan identity and a stable authoritative snapshot.
                // Never wait for the desired group count or replay the menu click.
                val baseScope = requireNotNull(previousInput).photos.map { it.uri }.toSet()
                suspend fun settledScan(expectedUris: Set<Uri>,
                    after: Pair<Long, DuplicateFolderScan>? = null): Pair<Long, DuplicateFolderScan> = withTimeout(30_000L) {
                    val catalog = MediaCatalog(context)
                    var previous: Triple<Int, Long, DuplicateFolderScan>? = null
                    var stableSince = 0L
                    var settled: Pair<Long, DuplicateFolderScan>? = null
                    while (settled == null) {
                        val current = catalog.loadPhotos().filter { it.uri in expectedUris }.toSet()
                        var observed: Triple<Int, Long, DuplicateFolderScan>? = null
                        if (current.map { it.uri }.toSet() == expectedUris &&
                            current.size == expectedUris.size && current.all { catalog.matchesCurrent(it) }) {
                            scenario.onActivity { activity ->
                                val vm = ViewModelProvider(activity)[OrganizerViewModel::class.java]
                                val snapshot = vm.gallerySnapshot.value
                                val scan = vm.compareSession.combined
                                val completed = scan.result?.exactScan
                                if (snapshot.permissionRevision > 0 && !snapshot.failed &&
                                    current.all { vm.isGalleryPhotoCurrent(it, snapshot.permissionRevision) } &&
                                    scan.input?.photos == current && completed != null &&
                                    completed.scopeCount == current.size &&
                                    (after == null || (scan.attemptGeneration > after.first && completed !== after.second))) {
                                    observed = Triple(snapshot.permissionRevision, scan.attemptGeneration, completed)
                                }
                            }
                        }
                        val sample = observed
                        val now = SystemClock.elapsedRealtime()
                        if (sample == null || sample != previous) {
                            previous = sample
                            stableSince = now
                        } else if (now - stableSince >= 1_500L) {
                            settled = sample.second to sample.third
                        }
                        if (settled == null) delay(100)
                    }
                    requireNotNull(settled)
                }
                var previousScan = settledScan(baseScope)
                suspend fun menuScan(expectedUris: Set<Uri>, command: String, label: String,
                    captureMenu: Boolean = false, notifyUri: Uri? = null): Pair<DuplicateFolderScan, DuplicateFolderScan> {
                    // A provider change can retire the result before the next
                    // explicit scan. The shared menu is also available on idle.
                    val before = previousScan
                    val catalog = MediaCatalog(context)
                    withTimeout(30_000L) {
                        var previous: Pair<Int, Set<GalleryPhoto>>? = null
                        var stableSince = 0L
                        var stable = false
                        while (!stable) {
                            val actual = catalog.loadPhotos().filter {
                                SortScope.folderKey(it.volume, it.path) in sourceKeys
                            }.toSet()
                            var observed: Pair<Int, Set<GalleryPhoto>>? = null
                            if (actual.map { it.uri }.toSet() == expectedUris && actual.all { catalog.matchesCurrent(it) }) {
                                scenario.onActivity { activity ->
                                    val vm = ViewModelProvider(activity)[OrganizerViewModel::class.java]
                                    val snapshot = vm.gallerySnapshot.value
                                    val current = snapshot.photos.filter { SortScope.folderKey(it.volume, it.path) in sourceKeys }.toSet()
                                    if (snapshot.permissionRevision > 0 && !snapshot.failed && current == actual &&
                                        current.all { vm.isGalleryPhotoCurrent(it, snapshot.permissionRevision) })
                                        observed = snapshot.permissionRevision to current
                                }
                            }
                            val now = SystemClock.elapsedRealtime()
                            if (observed == null || observed != previous) {
                                previous = observed
                                stableSince = now
                            } else if (now - stableSince >= 1_500L) stable = true
                            if (!stable) delay(100)
                        }
                    }
                    withNativePopupWindows {
                        try {
                            tap("comparisonRescan", "Rescan")
                            val actionTag = "comparisonRescan:$command"
                            fun menuAction(companions: Map<String, String> = emptyMap()) = awaitNativeAction(device,
                                actionTag, label, enabled = true, timeoutMs = 30_000L,
                                stableForMs = 300L, minTargetDp = 48, popupScopeTag = "comparisonRescan:menu",
                                popupCompanions = companions)
                            if (captureMenu) {
                                // Inspect one coherent actual menu, not successive
                                // subscriptions that can replace accessibility windows.
                                val all = mapOf("comparisonRescan:reuse" to "Rescan",
                                    "comparisonRescan:fresh" to "Full rescan",
                                    "comparisonRescan:clear" to "Clear cache & rescan")
                                assertEquals(label, all[actionTag])
                                menuAction(all - actionTag)
                                // Notify the real observer using a test-owned URI
                                // without changing its bytes or metadata. An open
                                // read-only rescan menu must survive a new catalog
                                // revision; the observer must not start analysis.
                                if (notifyUri != null) {
                                    verifyPassiveComparisonRefresh(scenario, resolver, notifyUri, sourceKeys, expectedUris)
                                    menuAction(all - actionTag)
                                }
                                capture("gallery-duplicates-rescan-menu")
                            }
                            // Capture is not input evidence: read the actual
                            // selected action again before a single physical tap.
                            val (x, y) = menuAction()
                            assertTrue(device.click(x, y))
                        } catch (failure: AssertionError) {
                            runCatching { capture("similarity-results-transition-diagnostic") }
                            throw failure
                        }
                    }
                    val after = settledScan(expectedUris, before)
                    previousScan = after
                    return before.second to after.second
                }
                val different = original.copyOf().also { bytes ->
                    bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
                }
                val distinctUri = insertRescanFixture("rescan-distinct-${System.nanoTime()}.jpg", different)
                var copiedUri: Uri? = null
                try {
                    val exactUri = insertRescanFixture("rescan-exact-${System.nanoTime()}.jpg", original)
                    copiedUri = exactUri
                    val expandedScope = baseScope + setOf(distinctUri, exactUri)
                    menuScan(expandedScope, "reuse", "Rescan", captureMenu = true, notifyUri = exactUri)
                    duplicateInventory("2 groups · 5 copies · 3 extra")
                    // Edit a previously cached exact original without changing
                    // its length. It must leave its old group and join the
                    // independently created equal-byte variant, not reuse stale evidence.
                    requireNotNull(resolver.openOutputStream(exactUri, "wt")).use { it.write(different) }
                    menuScan(expandedScope, "reuse", "Rescan")
                    duplicateInventory("3 groups · 6 copies · 3 extra")
                    scenario.onActivity { activity ->
                        val result = requireNotNull(ViewModelProvider(activity)[OrganizerViewModel::class.java]
                            .compareSession.combined.result?.exactScan)
                        val sets = exactDuplicateSets(result.groups)
                        assertTrue(sets.any { it.copies.map { photo -> photo.uri }.toSet() == setOf(exactUri, distinctUri) })
                        assertFalse(sets.any { it.copies.any { photo -> photo.uri == exactUri } &&
                            it.copies.any { photo -> photo.uri == firstCover.uri } })
                    }
                    // Rare menu commands must actually start fresh attempts,
                    // not merely be visible or report the old same-count result.
                    suspend fun verifyMenuScan(command: String, label: String) {
                        val (old, current) = menuScan(expandedScope, command, label)
                        assertEquals(0, current.reused)
                        assertFalse(current.cacheUnavailable)
                        assertEquals(old.groups, current.groups)
                    }
                    verifyMenuScan("fresh", "Full rescan")
                    verifyMenuScan("clear", "Clear cache & rescan")
                    assertEquals(1, resolver.delete(exactUri, null, null))
                    copiedUri = null
                    menuScan(baseScope + distinctUri, "reuse", "Rescan")
                    duplicateInventory("2 groups · 4 copies · 2 extra")
                    assertEquals(beforePriority, dao.allPending().toSet())
                    android.util.Log.i("SPC_SIMILARITY", "duplicate_rescan_fresh_provider_and_equal_size_distinct_verified")
                } finally {
                    copiedUri?.let { resolver.delete(it, null, null) }
                    resolver.delete(distinctUri, null, null)
                }
                backFromUnifiedCompare(device)
                node("SwipePhotoCleaner")
                android.util.Log.i("SPC_SIMILARITY", "standalone_duplicates_scope_and_preview_verified")
            }
        } finally {
            // Only our disposable fixture's local decisions and pair rows.
            dao.removePending(allUris.toList())
            for (uri in allUris) {
                dao.removeKept(uri)
                dao.activeEventFor(uri)?.let { dao.closeEvent(it.id, "invalid") }
            }
            pairs.forEach {
                dao.clearPairProgress("pair:${it.id}")
                dao.deletePair(it)
                prefs.edit().remove("pair:${it.id}:folders").commit()
            }
        }
        assertEquals(before, dao.allPending().toSet())
        android.util.Log.i("SPC_SIMILARITY", "burst_and_duplicate_ui_verified")
    }

    /** Actual Home route, real provider read-only scan and calendar/selection
     * actions over two owned JPEGs with no original EXIF. No fake index write
     * or date proposal, no private media. The scope is seeded by the fixture
     * to isolate its two files; user-facing scope controls remain unchanged. */
    private suspend fun verifyDateRepairUi(context: android.content.Context, input: List<GalleryPhoto>,
        originals: Map<Uri, ByteArray>) {
        assertEquals(2, input.size)
        val dao = AppDatabase.get(context).dao()
        val before = dao.decisionSnapshot()
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val zone = ZoneId.systemDefault()
        assertTrue(repairUiCapability(context))
        val fixture = Uri.parse("content://com.marios.swipephotocleaner.m06fixture")
        val created = requireNotNull(context.contentResolver.call(fixture, "createRepairFixtures", "reindex", null))
        val correctionUris = requireNotNull(created.getStringArrayList("uris")).map(Uri::parse).toSet()
        assertEquals(2, correctionUris.size)
        try {
        val correctionInput = withTimeout(15_000L) {
            val catalog = MediaCatalog(context)
            var previous: List<GalleryPhoto>? = null
            var stableSince = 0L
            while (true) {
                val current = catalog.loadPhotos().filter { it.uri in correctionUris }
                val coherent = current.map { it.uri }.toSet() == correctionUris &&
                    current.all { catalog.matchesCurrent(it) }
                val now = SystemClock.elapsedRealtime()
                if (!coherent || previous != current) {
                    previous = if (coherent) current else null
                    stableSince = now
                } else if (now - stableSince >= 1_000L) break
                delay(100)
            }
            requireNotNull(previous)
        }
        val correction = correctionInput.single { it.name == "date_probe.jpg" }
        val peer = correctionInput.single { it.name == "reindex_peer.jpg" }
        val originalHashes = correctionInput.associateWith {
            requireNotNull(hashOriginalMedia(context.contentResolver, it))
        }
        val currentDay = Instant.ofEpochMilli(requireNotNull(correction.captureMs)).atZone(zone).toLocalDate()
        val proposedDay = Instant.parse("2020-07-01T22:30:00.125Z").atZone(zone).toLocalDate()
        assertNotEquals(currentDay, proposedDay)
        fun tap(tag: String, label: String) {
            val (x, y) = awaitNativeAction(device, tag, label, enabled = true, timeoutMs = 30_000, stableForMs = 300)
            assertTrue(device.click(x, y))
        }
        fun node(selector: androidx.test.uiautomator.BySelector) =
            requireNotNull(device.wait(Until.findObject(selector), 30_000)) {
                "Date Repair UI unavailable for $selector: " + nativeWindowEvidence("dateRepair", "calendarRangeDialog")
            }
        fun capture(label: String) {
            device.waitForIdle()
            val dir = "/data/local/tmp/SwipePhotoCleanerM07"
            device.executeShellCommand("mkdir -p $dir")
            device.executeShellCommand("screencap -p $dir/$label.png")
            assertTrue(device.executeShellCommand("ls -l $dir/$label.png").contains("$label.png"))
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            var appearance: Appearance? = null
            try {
                scenario.onActivity { activity ->
                    val vm = ViewModelProvider(activity)[OrganizerViewModel::class.java]
                    appearance = vm.appearance
                    vm.setAppearance(Appearance.LIGHT)
                    vm.dateRepairSession.changeAlbums(input.map { SortScope.folderKey(it.volume, it.path) }.toSet(), false)
                }
                findVisibleListNode(device, "homeList", By.res("homeDateRepair"), "Date Repair").click()
                node(By.res("dateRepairScreen"))
                // A zero-result date range retains accessible album identities
                // but must not count their out-of-range media as available.
                val absentDay = LocalDate.of(1970, 1, 1)
                val emptyDates = DateRepairScope(absentDay, absentDay)
                assertTrue(input.none { emptyDates.includes(
                    com.marios.swipephotocleaner.core.effectiveGalleryDate(it.captureMs, it.modifiedMs), zone) })
                scenario.onActivity { activity ->
                    ViewModelProvider(activity)[OrganizerViewModel::class.java].dateRepairSession.changeDates(emptyDates)
                }
                node(By.text("0 available items"))
                node(By.res("dateRepairAlbums")).click()
                val albumCount = input.map { SortScope.folderKey(it.volume, it.path) }.toSet().size
                node(By.text("$albumCount selected · 0 available items"))
                node(By.res("cancelSourceAlbums")).click()
                scenario.onActivity { activity ->
                    ViewModelProvider(activity)[OrganizerViewModel::class.java].dateRepairSession.changeDates(DateRepairScope())
                }
                val (scanX, scanY) = awaitNativeAction(device, "dateRepairStart", "Scan dates",
                    enabled = true, timeoutMs = 30_000, stableForMs = 300)
                node(By.text("2 available items"))
                capture("date-repair-scope-light")
                assertTrue(device.click(scanX, scanY))
                node(By.res("dateRepairSummary").text("2 checked · 0 corrections"))
                node(By.res("dateRepairIncomplete").text("2 originals not fully verified"))
                node(By.res("dateRepairEmpty").text("No supported corrections found in the checked evidence."))
                awaitNativeAction(device, "dateRepairReview", "Review corrections", enabled = false, stableForMs = 300)
                assertFalse(device.hasObject(By.res("dateRepairCategory")))
                assertFalse(device.hasObject(By.res("dateRepairBefore")))
                assertFalse(device.hasObject(By.res("dateRepairAfter")))
                scenario.onActivity { activity ->
                    val session = ViewModelProvider(activity)[OrganizerViewModel::class.java].dateRepairSession
                    val rows = requireNotNull(session.scan.result).rows
                    assertEquals(input.map { it.uri }.toSet(), rows.map { it.photo.uri }.toSet())
                    assertTrue(rows.all { it.status == DateMetadataStatus.READ && it.assessment?.suggestedInstant == null })
                    assertTrue(session.selected.isEmpty())
                    assertNull(session.approval())
                }
                assertTrue(input.none { device.hasObject(By.res("dateRepairRow:${it.uri}")) })
                capture("date-repair-empty-light")
                // These two plain synthetic JPEGs have no reliable original
                // date metadata. Expand the reasons without changing the scan
                // or creating any correction/approval.
                scenario.onActivity { activity ->
                    val session = ViewModelProvider(activity)[OrganizerViewModel::class.java].dateRepairSession
                    assertTrue(requireNotNull(session.scan.result).rows.all {
                        it.assessment?.reason == com.marios.swipephotocleaner.core.DateRepairReason.NO_RELIABLE_ORIGINAL
                    })
                }
                tap("dateRepairIncompleteReasons", "Why?")
                findVisibleListNode(device, "dateRepairResults",
                    By.text("2 · No reliable original date evidence"), "Exact incomplete reason count")
                node(By.res("dateRepairReasonBreakdown"))
                capture("date-repair-incomplete-reasons")
                tap("dateRepairIncompleteReasons", "Hide reasons")
                node(By.res("dateRepairEmpty").text("No supported corrections found in the checked evidence."))
                assertFalse(device.hasObject(By.res("dateRepairReasonBreakdown")))
                scenario.onActivity { activity ->
                    val session = ViewModelProvider(activity)[OrganizerViewModel::class.java].dateRepairSession
                    assertTrue(session.selected.isEmpty())
                    assertNull(session.approval())
                }

                // Positive native fixture: an actual stale indexed date, with
                // a correct peer in the same scope. Do not repair in this test.
                scenario.onActivity { activity ->
                    ViewModelProvider(activity)[OrganizerViewModel::class.java].dateRepairSession.changeAlbums(
                        correctionInput.map { SortScope.folderKey(it.volume, it.path) }.toSet(), false)
                }
                tap("dateRepairStart", "Scan dates")
                val uri = correction.uri
                val rowTag = "dateRepairRow:$uri"
                val selectTag = "dateRepairSelect:$uri"
                val currentTag = "dateRepairDisplayedDay:$uri"
                val proposedTag = "dateRepairProposedDay:$uri"
                fun verifyCorrection(selected: Boolean) {
                    node(By.res("dateRepairSummary").text("2 checked · 1 correction"))
                    findVisibleListNode(device, "dateRepairResults", By.res(rowTag), "Exact correction row")
                    val tags = setOf("dateRepairResults", rowTag, selectTag, currentTag, proposedTag)
                    val deadline = SystemClock.uptimeMillis() + 10_000L
                    var previous: Map<String, NativeNodeSnapshot>? = null
                    var observed: Map<String, NativeNodeSnapshot> = emptyMap()
                    var stable = false
                    do {
                        observed = freshNativeNodes(tags)
                        if (observed.keys == tags && observed == previous) { stable = true; break }
                        previous = observed
                        SystemClock.sleep(150)
                    } while (SystemClock.uptimeMillis() < deadline)
                    assertTrue("Incoherent correction tree: $observed", stable)
                    for (tag in listOf(currentTag, proposedTag)) {
                        val day = observed.getValue(tag)
                        assertTrue(observed.getValue(rowTag).bounds.contains(day.bounds) &&
                            observed.getValue("dateRepairResults").bounds.contains(day.bounds))
                    }
                    assertEquals(currentDay.toString(), observed.getValue(currentTag).text)
                    assertEquals(proposedDay.toString(), observed.getValue(proposedTag).text)
                    assertEquals(selected, observed.getValue(selectTag).active)
                    assertFalse(device.hasObject(By.res("dateRepairRow:${peer.uri}")))
                    scenario.onActivity { activity ->
                        val session = ViewModelProvider(activity)[OrganizerViewModel::class.java].dateRepairSession
                        val rows = requireNotNull(session.scan.result).rows
                        assertEquals(correctionUris, rows.map { it.photo.uri }.toSet())
                        assertEquals(uri, rows.single { it.isCorrectionCandidate() }.photo.uri)
                        assertEquals(if (selected) setOf(uri) else emptySet<Uri>(), session.selected.map { it.uri }.toSet())
                        if (selected) assertEquals(listOf(uri), requireNotNull(session.approval()).rows.map { it.photo.uri })
                        else assertNull(session.approval())
                    }
                }
                verifyCorrection(false)
                capture("date-repair-correction-light")
                val sourcesTag = "dateRepairSources:$uri"
                val detailsTag = "dateRepairSourceDetails:$uri"
                try {
                    findVisibleListNode(device, "dateRepairResults", By.res(sourcesTag), "Exact source action")
                    val (openX, openY) = awaitNativeAction(device, sourcesTag, "Date sources",
                        enabled = true, expectedState = "Collapsed", stableForMs = 300, minTargetDp = 48)
                    assertFalse(device.hasObject(By.res(detailsTag)))
                    assertTrue(device.click(openX, openY))
                    awaitNativeAction(device, sourcesTag, "Hide date sources",
                        enabled = true, expectedState = "Expanded", stableForMs = 300, minTargetDp = 48)
                    // The button state is not sufficient: the exact row must
                    // actually expose its timezone and verified original source.
                    val details = node(By.res(detailsTag).text("Gallery time zone: ${zone.id}"))
                    val source = node(By.textStartsWith("EXIF original:"))
                    val bounds = node(By.res(rowTag)).visibleBounds
                    assertTrue(bounds.contains(details.visibleBounds))
                    assertTrue(bounds.contains(source.visibleBounds))
                    verifyCorrection(false)
                    capture("date-repair-sources-light")
                    // Reobserve the same exact action after capturing; never
                    // reuse coordinates from a potentially replaced subtree.
                    val (x, y) = awaitNativeAction(device, sourcesTag, "Hide date sources",
                        enabled = true, expectedState = "Expanded", stableForMs = 300, minTargetDp = 48)
                    assertTrue(device.click(x, y))
                    awaitNativeAction(device, sourcesTag, "Date sources",
                        enabled = true, expectedState = "Collapsed", stableForMs = 300, minTargetDp = 48)
                    assertTrue(device.wait(Until.gone(By.res(detailsTag)), 10_000))
                    verifyCorrection(false)
                } catch (failure: Throwable) {
                    runCatching { capture("date-repair-sources-light-diagnostic") }
                    throw failure
                }
                findVisibleListNode(device, "dateRepairResults", By.res(selectTag).enabled(true), "Select exact date").click()
                verifyCorrection(true)
                findVisibleListNode(device, "dateRepairResults", By.res("dateRepairPreview:$uri"), "Photo preview").click()
                node(By.res("galleryPhotoPreview"))
                node(By.text(correction.name))
                assertFalse(device.hasObject(By.text("Select for A/B")))
                device.pressBack()
                assertTrue(device.wait(Until.gone(By.res("galleryPhotoPreview")), 10_000))
                verifyCorrection(true)
                tap("dateRepairReview", "Review corrections")
                node(By.res("dateRepairReviewDialog"))
                node(By.text("Review date corrections"))
                node(By.res("dateRepairReviewImpact").text("1 index refresh candidate"))
                awaitNativeAction(device, "dateRepairConfirmRefresh", "Refresh (1)", enabled = true, stableForMs = 300)
                capture("date-repair-review-light")
                node(By.text("Cancel")).click()
                verifyCorrection(true)
                scenario.onActivity { activity ->
                    ViewModelProvider(activity)[OrganizerViewModel::class.java].setAppearance(Appearance.DARK)
                }
                verifyCorrection(true)
                capture("date-repair-correction-dark")
                device.pressBack()
                node(By.text("SwipePhotoCleaner"))
                findVisibleListNode(device, "homeList", By.res("homeDateRepair"), "Date Repair").click()
                verifyCorrection(true)
                var priorScan: DateRepairScan? = null
                scenario.onActivity { activity ->
                    priorScan = ViewModelProvider(activity)[OrganizerViewModel::class.java].dateRepairSession.scan.result
                }
                assertNotNull(priorScan)
                tap("dateRepairRescan", "Rescan")
                node(By.res("dateRepairRescanSummary").text("1 previous drafts retained · 0 cleared"))
                scenario.onActivity { activity ->
                    val session = ViewModelProvider(activity)[OrganizerViewModel::class.java].dateRepairSession
                    assertNotSame(priorScan, session.scan.result)
                    assertNull(session.rescanRequest)
                }
                verifyCorrection(true)
                tap("dateRepairClear", "Deselect all")
                verifyCorrection(false)
                tap("dateRepairSelectAll", "Select all")
                verifyCorrection(true)
                tap("dateRepairClear", "Deselect all")
                verifyCorrection(false)
                device.pressBack()
                node(By.text("SwipePhotoCleaner"))
                verifyDateRefreshMutationBoundary(scenario, dao, input.first())
            } finally {
                scenario.onActivity { activity ->
                    val vm = ViewModelProvider(activity)[OrganizerViewModel::class.java]
                    vm.dateRepairSession.clear()
                    appearance?.let(vm::setAppearance)
                }
            }
        }
        verifyDateRepairLargeText(context, input, correctionInput)
        val unchanged = MediaCatalog(context).loadPhotos().filter { it.uri in correctionUris }
        assertEquals(correctionInput.toSet(), unchanged.toSet())
        for (photo in unchanged) assertEquals(originalHashes.getValue(photo),
            hashOriginalMedia(context.contentResolver, photo))
        assertEquals(before, dao.decisionSnapshot())
        val after = MediaCatalog(context).loadPhotos().filter { item -> input.any { it.uri == item.uri } }
        assertEquals(input.toSet(), after.toSet())
        for (photo in after) assertArrayEquals(requireNotNull(originals[photo.uri]),
            requireNotNull(context.contentResolver.openInputStream(photo.uri)).use { it.readBytes() })
        android.util.Log.i("SPC_DATE_REPAIR", "DATE_REPAIR_NATIVE_CORRECTION bytes_unchanged=true review_only=true")
        } finally {
            for (uri in correctionUris) {
                val cleaned = requireNotNull(context.contentResolver.call(fixture, "cleanup", uri.toString(), null))
                assertEquals(1, cleaned.getInt("deleted"))
            }
        }
    }

    /** Supplement actual changed-state visual evidence without changing production
     * UI or repeating a physical media mutation. Only a disposable emulator
     * may receive a temporary system font-scale override. */
    private suspend fun verifyDateRepairLargeText(context: android.content.Context, input: List<GalleryPhoto>,
        correctionInput: List<GalleryPhoto>) {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        assertTrue("Font-scale evidence requires a disposable emulator",
            listOf("ro.kernel.qemu", "ro.boot.qemu").any {
                device.executeShellCommand("getprop $it").trim() == "1"
            })
        val original = device.executeShellCommand("settings get system font_scale").trim()
        val originalScale = if (original == "null") 1f else requireNotNull(original.toFloatOrNull())
        assertTrue(originalScale.isFinite() && originalScale > 0f)
        val large = 1.3f
        val expectedUris = input.map { it.uri }.toSet()
        val summary = "2 checked · 0 corrections"
        val empty = "No supported corrections found in the checked evidence."
        val correction = correctionInput.single { it.name == "date_probe.jpg" }
        val correctionUris = correctionInput.map { it.uri }.toSet()
        fun node(selector: androidx.test.uiautomator.BySelector) =
            requireNotNull(device.wait(Until.findObject(selector), 30_000)) {
                "Large-text Date Repair node unavailable: $selector " + nativeWindowEvidence("dateRepair")
            }
        fun tap(tag: String, label: String) {
            val (x, y) = awaitNativeAction(device, tag, label, enabled = true,
                timeoutMs = 30_000, stableForMs = 300, minTargetDp = 48)
            assertTrue(device.click(x, y))
        }
        fun capture(label: String) {
            device.waitForIdle()
            val dir = "/data/local/tmp/SwipePhotoCleanerM07"
            device.executeShellCommand("mkdir -p $dir")
            device.executeShellCommand("screencap -p $dir/$label.png")
            assertTrue(device.executeShellCommand("ls -l $dir/$label.png").contains("$label.png"))
        }
        try {
            device.executeShellCommand("settings put system font_scale $large")
            assertEquals(large, requireNotNull(device.executeShellCommand(
                "settings get system font_scale").trim().toFloatOrNull()), .01f)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                var appearance: Appearance? = null
                try {
                    withTimeout(15_000L) {
                        var configured = false
                        while (!configured) {
                            scenario.onActivity { activity ->
                                configured = kotlin.math.abs(activity.resources.configuration.fontScale - large) < .01f
                            }
                            if (!configured) delay(100)
                        }
                    }
                    scenario.onActivity { activity ->
                        val vm = ViewModelProvider(activity)[OrganizerViewModel::class.java]
                        appearance = vm.appearance
                        vm.setAppearance(Appearance.LIGHT)
                        vm.dateRepairSession.changeAlbums(input.map { SortScope.folderKey(it.volume, it.path) }.toSet(), false)
                    }
                    findVisibleListNode(device, "homeList", By.res("homeDateRepair"), "Date Repair").click()
                    node(By.res("dateRepairScreen"))
                    node(By.text("2 available items"))
                    tap("dateRepairStart", "Scan dates")
                    fun verifyEmpty() {
                        node(By.text(summary))
                        val list = node(By.res("dateRepairResults")).visibleBounds
                        val message = node(By.text(empty)).visibleBounds
                        assertTrue("Zero-flagged message is clipped or absent: $message in $list",
                            !message.isEmpty && list.contains(message))
                        awaitNativeAction(device, "dateRepairRescan", "Rescan",
                            enabled = true, stableForMs = 300, minTargetDp = 48)
                        awaitNativeAction(device, "dateRepairReview", "Review corrections",
                            enabled = false, stableForMs = 300)
                        assertTrue(expectedUris.none { device.hasObject(By.res("dateRepairRow:$it")) })
                    }
                    fun verifyScan() {
                        scenario.onActivity { activity ->
                            assertEquals(large, activity.resources.configuration.fontScale, .01f)
                            val session = ViewModelProvider(activity)[OrganizerViewModel::class.java].dateRepairSession
                            val result = requireNotNull(session.scan.result)
                            assertEquals(expectedUris, result.rows.map { it.photo.uri }.toSet())
                            assertEquals(expectedUris.size, result.rows.size)
                            assertTrue(result.rows.all { it.status == DateMetadataStatus.READ &&
                                it.assessment?.category == com.marios.swipephotocleaner.core.DateRepairCategory.UNVERIFIED })
                            assertTrue(session.selected.isEmpty())
                            assertNull(session.approval())
                        }
                    }
                    verifyEmpty()
                    verifyScan()
                    capture("date-repair-empty-large-light")
                    scenario.onActivity { activity ->
                        ViewModelProvider(activity)[OrganizerViewModel::class.java].dateRepairSession.changeAlbums(
                            correctionInput.map { SortScope.folderKey(it.volume, it.path) }.toSet(), false)
                    }
                    tap("dateRepairStart", "Scan dates")
                    fun verifyLargeCorrection() {
                        node(By.res("dateRepairSummary").text("2 checked · 1 correction"))
                        val uri = correction.uri
                        val row = findVisibleListNode(device, "dateRepairResults", By.res("dateRepairRow:$uri"), "Correction row")
                        val current = findVisibleListNode(device, "dateRepairResults", By.res("dateRepairDisplayedDay:$uri"), "Current date")
                        val proposed = findVisibleListNode(device, "dateRepairResults", By.res("dateRepairProposedDay:$uri"), "Proposed date")
                        assertTrue(row.visibleBounds.contains(current.visibleBounds))
                        assertTrue(row.visibleBounds.contains(proposed.visibleBounds))
                        assertEquals(Instant.ofEpochMilli(requireNotNull(correction.captureMs)).atZone(ZoneId.systemDefault()).toLocalDate().toString(), current.text)
                        assertEquals(Instant.parse("2020-07-01T22:30:00.125Z").atZone(ZoneId.systemDefault()).toLocalDate().toString(), proposed.text)
                        awaitNativeAction(device, "dateRepairRescan", "Rescan", enabled = true,
                            stableForMs = 300, minTargetDp = 48)
                        val checkbox = findVisibleListNode(device, "dateRepairResults",
                            By.res("dateRepairSelect:$uri").enabled(true), "Correction checkbox")
                        assertFalse(checkbox.isChecked)
                        scenario.onActivity { activity ->
                            assertEquals(large, activity.resources.configuration.fontScale, .01f)
                            val session = ViewModelProvider(activity)[OrganizerViewModel::class.java].dateRepairSession
                            val result = requireNotNull(session.scan.result)
                            assertEquals(correctionUris, result.rows.map { it.photo.uri }.toSet())
                            assertEquals(uri, result.rows.single { it.isCorrectionCandidate() }.photo.uri)
                            assertTrue(session.selected.isEmpty())
                            assertNull(session.approval())
                        }
                    }
                    verifyLargeCorrection()
                    capture("date-repair-correction-large-light")
                    scenario.onActivity { activity ->
                        ViewModelProvider(activity)[OrganizerViewModel::class.java].setAppearance(Appearance.DARK)
                    }
                    verifyLargeCorrection()
                    capture("date-repair-correction-large-dark")
                    scenario.onActivity { activity ->
                        ViewModelProvider(activity)[OrganizerViewModel::class.java].dateRepairSession.changeAlbums(
                            input.map { SortScope.folderKey(it.volume, it.path) }.toSet(), false)
                    }
                    tap("dateRepairStart", "Scan dates")
                    verifyEmpty()
                    verifyScan()
                    capture("date-repair-empty-large-dark")
                    device.pressBack()
                    node(By.text("SwipePhotoCleaner"))
                    android.util.Log.i("SPC_DATE_REPAIR", "DATE_REPAIR_LARGE_TEXT font_scale=1.3 zero_corrections=true supported_correction_reachable=true both_themes=true")
                } finally {
                    scenario.onActivity { activity ->
                        val vm = ViewModelProvider(activity)[OrganizerViewModel::class.java]
                        vm.dateRepairSession.clear()
                        appearance?.let(vm::setAppearance)
                    }
                }
            }
        } finally {
            if (original == "null") device.executeShellCommand("settings delete system font_scale")
            else device.executeShellCommand("settings put system font_scale $original")
            assertEquals(original, device.executeShellCommand("settings get system font_scale").trim())
            withTimeout(15_000L) {
                while (kotlin.math.abs(context.resources.configuration.fontScale - originalScale) >= .01f)
                    delay(100)
            }
        }
    }

    /** A navigation cursor and exclusion update are source mutations too.
     * Hold the real process queue lock until both UI-owner actions are
     * queued, then acquire the date lease. Neither may sneak through after
     * the conflict/selection boundary is reserved. No provider scan here. */
    private suspend fun verifyDateRefreshMutationBoundary(
        scenario: ActivityScenario<MainActivity>, dao: OrganizerDao, fixture: GalleryPhoto
    ) {
        val mode = "keep-trash:date-guard-test"
        val path = "Pictures/SPCDateGuard_${System.nanoTime()}/"
        val cursorBefore = dao.progressFor(mode)
        val rulesBefore = dao.allExclusions()
        var revision = -1
        withTimeout(10_000L) {
            while (revision < 0) {
                scenario.onActivity { activity ->
                    val vm = ViewModelProvider(activity)[OrganizerViewModel::class.java]
                    val snapshot = vm.gallerySnapshot.value
                    if (vm.isGalleryPhotoCurrent(fixture, snapshot.permissionRevision))
                        revision = snapshot.permissionRevision
                }
                if (revision < 0) delay(50)
            }
        }
        val result = CompletableDeferred<Boolean>()
        val queued = CompletableDeferred<Boolean>()
        var owner: String? = null
        try {
            MediaBatchRuntime.queueLock.lock()
            try {
                scenario.onActivity { activity ->
                    val vm = ViewModelProvider(activity)[OrganizerViewModel::class.java]
                    assertFalse(MediaBatchRuntime.busy.value)
                    vm.setFolderExcluded(path, true)
                    vm.saveProgress(mode, fixture, revision, onResult = { result.complete(it) })
                    assertFalse(result.isCompleted)
                    owner = requireNotNull(MediaBatchRuntime.reserveIndexRefresh())
                    // Also refuse an immediate action while the lease is active.
                    vm.saveProgress(mode, fixture, revision, onResult = { queued.complete(it) })
                    vm.setFolderExcluded(path, true)
                }
            } finally { MediaBatchRuntime.queueLock.unlock() }
            assertFalse(withTimeout(10_000L) { queued.await() })
            assertFalse(withTimeout(10_000L) { result.await() })
            // Both launches were issued in this order on Main. Drain any
            // queued writer under the same mutex before inspecting Room.
            MediaBatchRuntime.queueLock.lock()
            try {
                assertEquals(cursorBefore, dao.progressFor(mode))
                assertEquals(rulesBefore.toSet(), dao.allExclusions().toSet())
            } finally { MediaBatchRuntime.queueLock.unlock() }
        } finally {
            owner?.let { MediaBatchRuntime.finish(it, "Synthetic date guard completed") }
        }
        android.util.Log.i("SPC_DATE_REPAIR", "DATE_REPAIR_MUTATION_BOUNDARY cursor_and_exclusions_unchanged=true")
    }

    /** Controlled read-only work tests the actual Activity/ViewModel lifetime
     * independent of scan speed. Actual provider and UI scans are exercised
     * separately in this same connected case. */
    private suspend fun verifyRetainedScanLifecycle() {
        val scan = RetainedScan<String, Int>()
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val key = ScanInput(emptySet(), false, MediaAccess.FULL, MediaAccess.FULL)
        var starts = 0
        var owner: OrganizerViewModel? = null
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            try {
                scenario.onActivity { activity ->
                    val vm = ViewModelProvider(activity)[OrganizerViewModel::class.java]
                    owner = vm
                    vm.compareSession.duplicateByFile = false
                    vm.compareSession.duplicateAnchor = DuplicateAlbum("external_primary", "Pictures/Anchor/")
                    scan.start(requireNotNull(vm.compareSession.scope), key, 0) { update ->
                        starts++
                        update(1)
                        started.complete(Unit)
                        gate.await()
                        update(2)
                        "finished"
                    }
                }
                withTimeout(10_000) { started.await() }
                scenario.moveToState(Lifecycle.State.CREATED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                scenario.onActivity { activity ->
                    val vm = ViewModelProvider(activity)[OrganizerViewModel::class.java]
                    assertSame(owner, vm)
                    val duplicateOwner = vm.compareSession
                    val anchor = DuplicateAlbum("external_primary", "Pictures/Anchor/")
                    val otherVolume = DuplicateAlbum("external_other", anchor.path)
                    val albums = listOf(anchor, otherVolume) +
                        (1..31).map { DuplicateAlbum("external_primary", "Pictures/Other$it/") }
                    assertFalse(duplicateOwner.duplicateByFile)
                    assertEquals(anchor, duplicateOwner.duplicateAnchor)
                    assertEquals(anchor, duplicateOwner.duplicateAnchorFor(albums))
                    duplicateOwner.combined.reset()
                    duplicateOwner.reconcileDuplicateAnchor(null)
                    assertEquals(anchor, duplicateOwner.duplicateAnchor)
                    val smaller = albums.dropLast(1)
                    assertEquals(32, smaller.size)
                    duplicateOwner.reconcileDuplicateAnchor(smaller)
                    assertNull(duplicateOwner.duplicateAnchorFor(smaller))
                    assertEquals(anchor, duplicateOwner.duplicateAnchor)
                    assertEquals(anchor, duplicateOwner.duplicateAnchorFor(albums))
                    val removed = albums - anchor
                    duplicateOwner.reconcileDuplicateAnchor(removed)
                    assertNull(duplicateOwner.duplicateAnchor)
                    assertTrue(otherVolume in removed)
                    duplicateOwner.duplicateByFile = true
                    assertEquals(1, scan.progress ?: -1)
                    // Explicitly changed scope may still contain identical
                    // media; its effect revision must be distinct anyway.
                    val before = vm.compareSession.scopeRevision
                    vm.compareSession.invalidateScope()
                    assertEquals(before + 1, vm.compareSession.scopeRevision)
                    scan.start(requireNotNull(vm.compareSession.scope), key, 0) { starts++; "incorrect restart" }
                    assertEquals(1, starts)
                }
                gate.complete(Unit)
                withTimeout(10_000) {
                    var value: String? = null
                    while (value == null) {
                        scenario.onActivity { value = scan.result }
                        if (value == null) delay(50)
                    }
                    assertEquals("finished", value)
                }
                scenario.onActivity {
                    assertEquals(2, scan.progress ?: -1)
                    scan.invalidateAccess(MediaAccess.DENIED, MediaAccess.FULL, false)
                    assertNull(scan.result)
                    assertNull(scan.input)
                }
                // The inactive category must not keep running after an input
                // change, even if its own start() is never called again.
                val obsoleteStarted = CompletableDeferred<Unit>()
                val obsoleteCancelled = CompletableDeferred<Unit>()
                val obsoleteGate = CompletableDeferred<Unit>()
                val changed = key.copy(originalAccess = true)
                scenario.onActivity { activity ->
                    val vm = ViewModelProvider(activity)[OrganizerViewModel::class.java]
                    scan.start(requireNotNull(vm.compareSession.scope), key, 0) { update ->
                        try {
                            update(1)
                            obsoleteStarted.complete(Unit)
                            obsoleteGate.await()
                            "obsolete"
                        } finally { obsoleteCancelled.complete(Unit) }
                    }
                }
                try {
                    withTimeout(10_000) { obsoleteStarted.await() }
                    scenario.onActivity {
                        scan.invalidateInput(key)
                        assertEquals(key, scan.input)
                        assertEquals(1, scan.progress ?: -1)
                        scan.invalidateInput(changed)
                        assertNull(scan.input)
                        assertNull(scan.progress)
                        assertNull(scan.result)
                    }
                    withTimeout(10_000) { obsoleteCancelled.await() }
                    obsoleteGate.complete(Unit)
                    scenario.onActivity {
                        assertNull(scan.result)
                        assertNull(scan.input)
                    }
                } finally {
                    obsoleteGate.complete(Unit)
                    scenario.onActivity { scan.reset() }
                }
                verifyIndependentScanCancellation(scenario, key)
                verifyIndependentSortOwners(scenario, key)
                verifyVisualLane()
                verifyDateReviewOwner(scenario)
                android.util.Log.i("SPC_SIMILARITY", "retained_scan_viewmodel_lifecycle_verified")
            } finally { gate.complete(Unit); scenario.onActivity { scan.reset() } }
        }
    }

    /** Separate jobs continue together; cancellation is exact-attempt only
     * and revisiting a cancelled input does not silently restart it. */
    private suspend fun verifyIndependentScanCancellation(scenario: ActivityScenario<MainActivity>, key: ScanInput) {
        val first = RetainedScan<String, Int>()
        val second = RetainedScan<String, Int>()
        val readyFirst = CompletableDeferred<Unit>()
        val readySecond = CompletableDeferred<Unit>()
        val stoppedFirst = CompletableDeferred<Unit>()
        val finishSecond = CompletableDeferred<Unit>()
        val finishReplacement = CompletableDeferred<Unit>()
        val readyReplacement = CompletableDeferred<Unit>()
        var firstStarts = 0
        var token = -1L
        try {
            scenario.onActivity { activity ->
                val vm = ViewModelProvider(activity)[OrganizerViewModel::class.java]
                first.start(requireNotNull(vm.compareSession.scope), key, 0) { update ->
                    firstStarts++
                    try {
                        update(1); readyFirst.complete(Unit)
                        CompletableDeferred<Unit>().await()
                        "not reached"
                    } finally { stoppedFirst.complete(Unit) }
                }
                token = first.attemptGeneration
                second.start(requireNotNull(vm.compareSession.scope), key, 0) { update ->
                    update(2); readySecond.complete(Unit)
                    finishSecond.await(); "other finished"
                }
            }
            withTimeout(10_000L) { readyFirst.await(); readySecond.await() }
            scenario.onActivity { activity ->
                val vm = ViewModelProvider(activity)[OrganizerViewModel::class.java]
                assertTrue(first.cancel(key, token))
                assertTrue(first.cancelled)
                assertNull(first.result)
                assertFalse(second.cancelled)
                assertEquals(2, second.progress)
                first.start(requireNotNull(vm.compareSession.scope), key, 0) { firstStarts++; "unexpected" }
                assertEquals(1, firstStarts)
                val passiveChange = key.copy(photos = setOf(GalleryPhoto(
                    1L, Uri.parse("content://media/external_primary/images/media/1"),
                    "external_primary", "Pictures/Test/", "new.jpg", 1L, 1L, 10L)))
                first.invalidateInput(passiveChange)
                first.start(requireNotNull(vm.compareSession.scope), passiveChange, 0) { firstStarts++; "unexpected" }
                assertTrue(first.cancelled)
                assertEquals(1, firstStarts)
                assertEquals(passiveChange, first.input)
                first.reset()
                first.start(requireNotNull(vm.compareSession.scope), key, 0) {
                    firstStarts++; readyReplacement.complete(Unit); finishReplacement.await(); "replacement"
                }
                assertFalse(first.cancel(key, token))
            }
            withTimeout(10_000L) { stoppedFirst.await(); readyReplacement.await() }
            finishSecond.complete(Unit)
            finishReplacement.complete(Unit)
            withTimeout(10_000L) {
                var done = false
                while (!done) {
                    scenario.onActivity {
                        done = first.result == "replacement" && second.result == "other finished"
                    }
                    if (!done) delay(50)
                }
            }
            scenario.onActivity {
                assertEquals(2, firstStarts)
                assertFalse(first.cancel(key, first.attemptGeneration))
                assertEquals("replacement", first.result)
                assertEquals("other finished", second.result)
            }
        } finally {
            finishSecond.complete(Unit); finishReplacement.complete(Unit)
            scenario.onActivity { first.reset(); second.reset() }
        }
    }

    /** Pair visits preserve frozen group ownership, not a second scan.
     * Editing a pair or its saved scope retires only that group's state. */
    private suspend fun verifyIndependentSortOwners(scenario: ActivityScenario<MainActivity>, key: ScanInput) {
        val firstPair = FolderPair(id = 101L, leftPath = "Pictures/A/", rightPath = "Pictures/B/")
        val secondPair = FolderPair(id = 102L, leftPath = "Pictures/C/", rightPath = "Pictures/D/")
        val photos = (1L..2L).map { id -> GalleryPhoto(id,
            Uri.parse("content://media/external_primary/images/media/$id"), "external_primary",
            "Pictures/Test/", "$id.jpg", id, id, 100L) }
        val group = SimilarityGroup(SimilarityKind.VISUAL, photos)
        scenario.onActivity {
            val owner = SortSimilarityRoute()
            val first = owner.stateFor("pair:101", "scope-a", firstPair)
            val second = owner.stateFor("pair:102", "scope-b", secondPair)
            first.activeGroup = group
            second.activeGroup = group
            second.comparison = photos.first() to photos
            assertNotSame(first, second)
            assertSame(first, owner.stateFor("pair:101", "scope-a", firstPair))
            owner.reconcilePairs(listOf(secondPair, firstPair))
            assertSame(second, owner.stateFor("pair:102", "scope-b", secondPair))
            val replacement = owner.stateFor("pair:101", "scope-a-changed", firstPair)
            assertNotSame(first, replacement)
            assertNull(first.activeGroup)
            assertEquals(group, second.activeGroup)
            owner.invalidateUnavailable { it == photos.last() }
            assertNull(second.comparison)
            assertEquals(group, second.activeGroup) // no silent widening
            owner.reconcilePairs(listOf(secondPair))
            assertSame(second, owner.stateFor("pair:102", "scope-b", secondPair))
            val edited = secondPair.copy(rightPath = "Pictures/E/")
            owner.reconcilePairs(listOf(edited))
            assertNull(second.activeGroup)
            assertNotSame(second, owner.stateFor("pair:102", "scope-b", edited))
            owner.clear()
        }
    }

    /** No second native model/cache writer while the first is alive.
     * Cancelling a queued or running job cannot strand the shared slot. */
    private suspend fun verifyVisualLane() = kotlinx.coroutines.coroutineScope {
        withTimeout(10_000L) {
            val lane = AnalysisLane()
            val active = CompletableDeferred<Unit>()
            val waiting = CompletableDeferred<Unit>()
            val replacementWaiting = CompletableDeferred<Unit>()
            val independent = CompletableDeferred<Unit>()
            val first = async {
                lane.run(onWaiting = { fail("Unexpected initial wait") }) {
                    active.complete(Unit)
                    CompletableDeferred<Unit>().await()
                }
            }
            active.await()
            val second = async {
                lane.run(onWaiting = { waiting.complete(Unit) }) {
                    fail("Cancelled waiter must not enter")
                }
            }
            waiting.await()
            val unrelated = async { independent.complete(Unit); "independent" }
            independent.await()
            assertEquals("independent", unrelated.await())
            second.cancel()
            second.join()
            assertTrue(first.isActive)
            val replacement = async {
                lane.run(onWaiting = { replacementWaiting.complete(Unit) }) { "replacement" }
            }
            replacementWaiting.await()
            first.cancel()
            first.join()
            assertEquals("replacement", replacement.await())
            assertEquals("released", lane.run(onWaiting = { fail("Leaked slot") }) { "released" })
        }
    }

    /** Test-owned retained AndroidViewModel uses the actual session class.
     * Synthetic identities must not be published into the live catalog owner:
     * production refresh correctly invalidates unavailable exact identities.
     * Actual MainActivity repair/consent/relaunch is tested independently. */
    class SyntheticDateReviewOwner(application: android.app.Application) : AndroidViewModel(application) {
        internal val session = DateRepairSession(application, viewModelScope)
    }

    /** Exercise the real session implementation and Activity ViewModelStore
     * retention without racing the production provider refresh. */
    private suspend fun verifyDateReviewOwner(scenario: ActivityScenario<MainActivity>) {
        fun controlledOwner(activity: MainActivity) = ViewModelProvider(activity)[SyntheticDateReviewOwner::class.java]
        val zone = ZoneOffset.UTC
        val now = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli()
        val time = LocalDateTime.parse("2020-07-01T22:30:00")
        val evidence = CaptureEvidence(time.toLocalDate(), time, zone, CaptureEvidenceSource.EXIF_ORIGINAL)
        val rows = (1L..3L).map { id ->
            val photo = GalleryPhoto(id, Uri.parse("content://media/external_primary/images/media/$id"),
                "external_primary", "Pictures/SyntheticDateOwner/", "date$id.jpg", now, now, 128L)
            val hints = if (id == 3L) emptyList() else listOf(evidence)
            DateRepairRow(photo, now, hints, assessCaptureDay(now, hints, zone), DateMetadataStatus.READ,
                providerMime = "image/jpeg")
        }
        val scanResult = DateRepairScan(rows, 0, 0, zone)
        val scopeDay = LocalDate.of(2026, 1, 1)
        val outside = rows[0].photo.copy(id = 102L,
            uri = Uri.parse("content://media/external_primary/images/media/102"),
            captureMs = now - 86_400_000L)
        val bounded = ScanInput(rows.mapTo(HashSet()) { it.photo } + outside, true,
            MediaAccess.FULL, MediaAccess.FULL, DateRepairScope(scopeDay, scopeDay), zone)
        assertEquals(rows.map { it.photo }.toSet(), bounded.dateCandidates())
        val removedOutside = bounded.copy(photos = bounded.photos - outside)
        assertTrue(bounded.retainsDateSnapshot(removedOutside))
        val movedIntoScope = bounded.copy(photos = bounded.photos - outside + outside.copy(captureMs = now))
        assertTrue(bounded.retainsDateSnapshot(movedIntoScope))
        assertEquals(4, movedIntoScope.dateCandidates().size)
        assertFalse(bounded.retainsDateSnapshot(bounded.copy(photos = bounded.photos - rows[0].photo)))
        assertFalse(bounded.retainsDateSnapshot(bounded.copy(originalAccess = false)))
        var staleApproval: DateRefreshApproval? = null
        suspend fun publish(result: DateRepairScan) {
            val key = ScanInput(result.rows.mapTo(HashSet()) { it.photo }, true, MediaAccess.FULL, MediaAccess.FULL,
                DateRepairScope(), zone)
            scenario.onActivity { activity ->
                val owner = controlledOwner(activity)
                owner.session.resetScan()
                owner.session.scan.start(owner.viewModelScope, key, 0 to result.rows.size) {
                    result
                }
            }
            withTimeout(10_000) {
                var ready = false
                while (!ready) {
                    scenario.onActivity { activity ->
                        ready = controlledOwner(activity).session.scan.result === result
                    }
                    if (!ready) delay(50)
                }
            }
        }
        try {
            publish(scanResult)
            scenario.onActivity { activity ->
                val session = controlledOwner(activity).session
                val original = requireNotNull(session.scan.input)
                val added = rows[0].photo.copy(id = 100L,
                    uri = Uri.parse("content://media/external_primary/images/media/100"), name = "new.jpg")
                session.selectCorrections(rows, session.scan.result)
                session.invalidateInput(original.copy(photos = original.photos + added))
                assertSame(scanResult, session.scan.result)
                assertEquals(1, session.unscannedAdditions)
                assertEquals(rows.take(2).map { it.photo }.toSet(), session.selected)
                assertNull("A changed complete scope cannot authorize an old refresh", session.approval())
                // Identity, not just URI/count, must be checked.
                val changed = rows[0].photo.copy(modifiedMs = now + 1000)
                session.invalidateInput(original.copy(photos = original.photos - rows[0].photo + changed))
                assertNull(session.scan.result)
                assertTrue(session.snapshotInvalidated)
                assertTrue(session.selected.isEmpty())
            }
            publish(scanResult)
            scenario.onActivity { activity ->
                val session = controlledOwner(activity).session
                session.selectCorrections(rows, session.scan.result)
                session.invalidateUnavailable { it == rows.first().photo }
                assertNull(session.scan.result)
                assertTrue(session.snapshotInvalidated)
                assertTrue(session.selected.isEmpty())
            }
            publish(scanResult)
            scenario.onActivity { activity ->
                val session = controlledOwner(activity).session
                val original = requireNotNull(session.scan.input)
                session.selectCorrections(rows, session.scan.result)
                                assertFalse(session.requestRescan(scanResult.copy(), 100))
                val oldRevision = session.scanRevision
                assertTrue(session.requestRescan(scanResult, 100))
                val draft = requireNotNull(session.rescanRequest)
                assertNull(session.scan.result)
                assertFalse(draft.ready(original, 100))
                assertTrue(draft.ready(original, 101))
                assertFalse(draft.ready(original.copy(originalAccess = false), 101))
                assertFalse(draft.ready(original.copy(dateZone = ZoneId.of("Europe/Athens")), 101))
                val changed = rows.first().copy(descriptorModifiedMs = now + 1000)
                val restored = draft.restore(scanResult.copy(rows = listOf(changed, rows[1], rows.last())))
                assertEquals(setOf(rows[1].photo), restored.selected)
                assertEquals(1, restored.kept)
                assertEquals(1, restored.dropped)
                val same = draft.restore(scanResult.copy())
                assertEquals(rows.take(2).map { it.photo }.toSet(), same.selected)
                assertEquals(2, same.kept)
                assertEquals(0, same.dropped)
                val currentRevision = session.scanRevision
                session.start(original, original.photos.toList(), oldRevision)
                session.start(original, original.photos.toList(), currentRevision)
                session.cancelScan(oldRevision)
                session.resumeRescan(original, original.photos.toList(), 101, oldRevision)
                session.resumeRescan(original, original.photos.toList(), 100, currentRevision)
                assertSame(draft, session.rescanRequest)
                assertNull(session.scan.input)
                session.invalidateAccess(MediaAccess.DENIED, MediaAccess.FULL, true)
                assertNull(session.rescanRequest)
                assertTrue(session.snapshotInvalidated)
                assertTrue(session.selected.isEmpty())
            }
            // A failed reader must not discard the old exact rescan draft,
            // and Retry must wait for another authoritative gallery revision.
            publish(scanResult)
            scenario.onActivity { activity ->
                val owner = controlledOwner(activity)
                val session = owner.session
                val original = requireNotNull(session.scan.input)
                session.toggleCorrection(rows[1], true, scanResult)
                assertTrue(session.requestRescan(scanResult, 200))
                // Exercise the real retained-owner failure path without provider I/O.
                session.scan.start(owner.viewModelScope, original, 0 to 3) {
                    throw IllegalStateException("Synthetic date reader failure")
                }
            }
            withTimeout(10_000) {
                var failed = false
                while (!failed) {
                    scenario.onActivity { activity ->
                        failed = controlledOwner(activity).session.scan.failed
                    }
                    if (!failed) delay(50)
                }
            }
            scenario.onActivity { activity ->
                val session = controlledOwner(activity).session
                val original = requireNotNull(session.scan.input)
                val draft = requireNotNull(session.rescanRequest)
                val revision = session.scanRevision
                assertFalse(session.retryFailedRescan(revision - 1, 201))
                assertTrue(session.retryFailedRescan(revision, 201))
                val retry = requireNotNull(session.rescanRequest)
                assertEquals(draft.copy(afterRevision = 201), retry)
                assertFalse(retry.ready(original, 201))
                assertTrue(retry.ready(original, 202))
                assertEquals(setOf(rows[1].photo), retry.restore(scanResult).selected)
                assertNull(session.scan.input)
                session.cancelScan(session.scanRevision)
                assertNull(session.rescanRequest)
                assertTrue(session.scanCancelled)
                session.invalidateInput(original)
                assertTrue(session.scanCancelled)
                assertNull(session.scan.input)
            }
            publish(scanResult)
            scenario.onActivity { activity ->
                val session = controlledOwner(activity).session
                session.cancelScan(session.scanRevision)
                assertSame(scanResult, session.scan.result)
                assertFalse(session.scanCancelled)
            }
            // Deterministic active-work case: addition while the existing
            // coroutine is suspended must preserve the same input and progress.
            val addGate = CompletableDeferred<Unit>()
            val runningKey = ScanInput(rows.mapTo(HashSet()) { it.photo }, true, MediaAccess.FULL,
                MediaAccess.FULL, DateRepairScope(), zone)
            try {
                scenario.onActivity { activity ->
                    val owner = controlledOwner(activity)
                    val session = owner.session
                    session.resetScan()
                    session.scan.start(owner.viewModelScope, runningKey, 1 to 3) {
                        addGate.await()
                        scanResult
                    }
                    val extraPhoto = rows[0].photo.copy(id = 101L,
                        uri = Uri.parse("content://media/external_primary/images/media/101"), name = "extra.jpg")
                    session.invalidateInput(runningKey.copy(photos = runningKey.photos + extraPhoto))
                    assertSame(runningKey, session.scan.input)
                    assertEquals(1 to 3, session.scan.progress)
                    assertEquals(1, session.unscannedAdditions)
                }
                addGate.complete(Unit)
                withTimeout(10_000) {
                    var ready = false
                    while (!ready) {
                        scenario.onActivity { activity ->
                            val session = controlledOwner(activity).session
                            ready = session.scan.result === scanResult
                        }
                        if (!ready) delay(50)
                    }
                }
            } finally { addGate.complete(Unit) }
            val protectedRows = rows.mapIndexed { i, row -> if (i == 0) row.copy(indexProtected = true) else row }
            publish(scanResult.copy(rows = protectedRows))
            scenario.onActivity { activity ->
                val session = controlledOwner(activity).session
                val exact = requireNotNull(session.scan.result)
                session.selectCorrections(protectedRows, exact)
                assertEquals(setOf(protectedRows[1].photo), session.selected)
                assertEquals(listOf(protectedRows[1]), requireNotNull(session.approval()).rows)
                session.toggleCorrection(protectedRows[0], true, exact)
                session.toggleCorrection(protectedRows[2], true, exact)
                session.toggleCorrection(protectedRows[1].copy(providerMime = null), true, exact)
                assertEquals(setOf(protectedRows[1].photo), session.selected)
                session.toggleCorrection(protectedRows[1], true, exact)
                assertNull(session.approval())
                assertTrue(session.selected.isEmpty())
            }
            val extra = (4L..54L).map { id ->
                rows[1].copy(photo = rows[1].photo.copy(id = id,
                    uri = Uri.parse("content://media/external_primary/images/media/$id"),
                    name = "date$id.jpg"))
            }
            val largeRows = protectedRows + extra
            val largeScan = scanResult.copy(rows = largeRows)
            publish(largeScan)
            scenario.onActivity { activity ->
                val session = controlledOwner(activity).session
                val eligible = listOf(protectedRows[1]) + extra
                session.selectCorrections(largeRows, largeScan)
                assertNull(session.approval())
                assertFalse(session.keepFirstRefreshBatch(largeScan.copy(), eligible))
                assertFalse(session.keepFirstRefreshBatch(largeScan, eligible.dropLast(1)))
                assertEquals(eligible.map { it.photo }.toSet(), session.selected)
                assertTrue(session.keepFirstRefreshBatch(largeScan, eligible))
                val first50 = eligible.take(50)
                assertEquals(first50, requireNotNull(session.approval()).rows)
                assertEquals(first50.map { it.photo }.toSet(), session.selected)
                assertEquals(eligible.drop(50).map { it.photo }.toSet(), session.deferredSelection)
                assertNull(session.refreshProgress)
            }
            publish(scanResult)
            scenario.onActivity { activity ->
                val session = controlledOwner(activity).session
                session.selectCorrections(rows, session.scan.result)
                assertEquals(rows.take(2).map { it.photo }.toSet(), session.selected)
                val approval = requireNotNull(session.approval())
                assertEquals(rows.take(2), approval.rows)
                // A fully prepared review is not executable without a live
                // Activity confirmation, even when the platform supports repair.
                val vm = ViewModelProvider(activity)[OrganizerViewModel::class.java]
                val revision = MediaBatchRuntime.mediaRevision.value
                val receipt = MediaBatchRuntime.result.value
                val busy = MediaBatchRuntime.busy.value
                val liveResult = vm.dateRepairSession.scan.result
                val liveApproval = vm.dateRepairSession.approval()
                vm.refreshSelectedDates(approval, 0)
                assertSame(liveResult, vm.dateRepairSession.scan.result)
                assertEquals(liveApproval, vm.dateRepairSession.approval())
                assertEquals(if (repairUiCapability(activity))
                    "Photo repair requires a live Activity confirmation."
                    else "Date Repair is preview only. No dates were changed.", vm.message.value)
                assertSame(scanResult, session.scan.result)
                assertEquals(approval, session.approval())
                assertNull(session.refreshProgress)
                assertNull(session.refreshOutcome)
                assertEquals(busy, MediaBatchRuntime.busy.value)
                assertEquals(revision, MediaBatchRuntime.mediaRevision.value)
                assertEquals(receipt, MediaBatchRuntime.result.value)
                vm.clearMessage()
                staleApproval = approval
                session.invalidateAccess(MediaAccess.FULL, MediaAccess.FULL, false)
                assertNull(session.approval())
                assertTrue(session.selected.isEmpty())
            }
            val replacement = scanResult.copy()
            publish(replacement)
            scenario.onActivity { activity ->
                val session = controlledOwner(activity).session
                session.selectCorrections(rows, session.scan.result)
                // Structurally identical replacement rows do not make a
                // queued action from a prior scan current.
                val originalSelection = session.selected
                session.toggleCorrection(rows.first(), true, scanResult)
                session.toggleCorrection(rows.last(), true, replacement)
                session.toggleCorrection(rows.first(), false, replacement)
                session.selectCorrections(emptyList(), scanResult)
                session.clearSelection(scanResult)
                assertEquals(originalSelection, session.selected)
                // Structural equality is not enough: a prior scan instance
                // cannot authorize the next operation even for identical rows.
                assertFalse(session.beginRefresh(requireNotNull(staleApproval)))
                val approval = requireNotNull(session.approval())
                session.toggleCorrection(rows.first(), true, replacement)
                assertFalse(session.beginRefresh(approval))
                session.toggleCorrection(rows.first(), true, replacement)
                assertTrue(session.beginRefresh(requireNotNull(session.approval())))
                assertNull(session.approval())
                assertNull(session.scan.result)
                val progress = requireNotNull(session.refreshProgress)
                    .record(rows.first().photo, IndexRefreshResult.REQUEST_UNVERIFIED)
                session.updateRefresh(progress)
                assertEquals(1, progress.checked)
                assertEquals(0, progress.verified)
                assertEquals("0 verified · 1 not attempted · 1 unverified", progress.summary)
            }
            // Actual Activity recreation retains the controlled owner and
            // cannot restart the discarded scan or replay a confirmation.
            var retainedOwner: SyntheticDateReviewOwner? = null
            scenario.onActivity { retainedOwner = controlledOwner(it) }
            scenario.recreate()
            scenario.onActivity { activity ->
                val owner = controlledOwner(activity)
                assertSame(retainedOwner, owner)
                val session = owner.session
                val progress = requireNotNull(session.refreshProgress)
                assertEquals(IndexRefreshResult.REQUEST_UNVERIFIED, progress.results[rows.first().photo])
                assertNull(progress.results[rows[1].photo])
                assertNull(session.approval())
                session.finishRefresh(progress)
                assertNull(session.refreshProgress)
                assertEquals(progress, session.refreshOutcome)
                assertEquals(1, session.remainingDraftCount)
                assertFalse(session.requestPostRefreshRescan(progress.copy(), 300))
                assertTrue(session.requestPostRefreshRescan(progress, 300))
                assertNull(session.refreshOutcome)
                assertNull(session.approval())
                assertNull(session.scan.result)
                val draft = requireNotNull(session.rescanRequest)
                val restored = draft.restore(replacement)
                assertEquals(setOf(rows[1].photo), restored.selected)
                assertFalse(draft.ready(draft.input, 300))
                assertTrue(draft.ready(draft.input, 301))
            }
            android.util.Log.i("SPC_DATE_REPAIR", "DATE_REPAIR_RETAINED_OWNER verified_no_replay=true")
        } finally {
            scenario.onActivity { activity ->
                val session = controlledOwner(activity).session
                session.refreshProgress?.let(session::finishRefresh)
                session.clear()
            }
        }
    }

    /** Observe actual NotificationManager records, not just a synthetic progress model.
     * The grant is for the disposable CI installation only; revoking a runtime
     * permission from the instrumentation target can terminate that process. */
    private suspend fun verifyOrdinaryOperationNotifications(context: android.content.Context) =
        kotlinx.coroutines.coroutineScope {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
                    Manifest.permission.POST_NOTIFICATIONS)
            }
            val manager = requireNotNull(context.getSystemService(android.app.NotificationManager::class.java))
            assertTrue("CI notification permission must actually be enabled", manager.areNotificationsEnabled())
            val availability = operationNotificationAvailability(context)
            assertEquals(manager.getNotificationChannel(OperationNotification.CHANNEL)?.importance !=
                android.app.NotificationManager.IMPORTANCE_NONE, availability.analysis)
            assertEquals(manager.getNotificationChannel(MediaBatchService.CHANNEL)?.importance !=
                android.app.NotificationManager.IMPORTANCE_NONE, availability.media)
            assertEquals("Enabled", OperationNotificationAvailability(true, true).label)
            assertEquals("Analysis only — photo operation notifications disabled.",
                OperationNotificationAvailability(true, false).label)
            assertEquals("Photo operations only — analysis notifications disabled.",
                OperationNotificationAvailability(false, true).label)
            assertEquals("Disabled — progress remains available inside the app.",
                OperationNotificationAvailability(false, false).label)
            val prefix = "SPC notification fixture " + System.nanoTime()
            fun active() = manager.activeNotifications.filter {
                it.notification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)
                    ?.toString()?.startsWith(prefix) == true
            }
            suspend fun awaitRecord(title: String, predicate: (android.app.Notification) -> Boolean):
                android.service.notification.StatusBarNotification =
                withTimeout(15_000) {
                    var found: android.service.notification.StatusBarNotification? = null
                    while (found == null) {
                        found = active().firstOrNull {
                            it.notification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)
                                ?.toString() == title && predicate(it.notification)
                        }
                        if (found == null) delay(50)
                    }
                    requireNotNull(found)
                }
            fun ongoing(n: android.app.Notification) =
                n.flags and android.app.Notification.FLAG_ONGOING_EVENT != 0
            fun text(n: android.app.Notification) =
                n.extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString()
            val first = "$prefix first"
            val second = "$prefix second"
            val quick = "$prefix quick"
            val failed = "$prefix failure"
            val firstGate = CompletableDeferred<Unit>()
            val secondGate = CompletableDeferred<Unit>()
            val failureGate = CompletableDeferred<Unit>()
            val updateGate = CompletableDeferred<Unit>()
            val jobs = mutableListOf<kotlinx.coroutines.Job>()
            try {
                assertEquals(7, notifiedOperation(context, quick, { "Quick complete" }) { 7 })
                assertTrue(active().isEmpty())
                val a = async {
                    notifiedOperation(context, first, { "Verified 3 of 4" }) { notice ->
                        notice.progress("Hashing candidates", 1, 4)
                        updateGate.await()
                        notice.progress("Hashing candidates", 3, 4)
                        firstGate.await()
                        3
                    }
                }
                jobs += a
                val b = async {
                    val exactJob = requireNotNull(kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job])
                    notifiedOperation(context, second, { "Unexpected completion" },
                        onCancel = { exactJob.cancel() }) { notice ->
                        notice.progress("Checking media")
                        secondGate.await()
                    }
                }
                jobs += b
                val runningA = awaitRecord(first) { ongoing(it) && text(it) == "Hashing candidates · 1/4" }
                val runningB = awaitRecord(second) { ongoing(it) && text(it) == "Checking media" }
                assertNotEquals(runningA.tag, runningB.tag)
                assertEquals(4, runningA.notification.extras.getInt(android.app.Notification.EXTRA_PROGRESS_MAX))
                assertEquals(1, runningA.notification.extras.getInt(android.app.Notification.EXTRA_PROGRESS))
                assertTrue(runningB.notification.extras.getBoolean(android.app.Notification.EXTRA_PROGRESS_INDETERMINATE))
                assertEquals(android.app.Notification.VISIBILITY_PRIVATE, runningA.notification.visibility)
                assertTrue(runningA.notification.actions.orEmpty().none { it.title == "Cancel" })
                val cancelAction = requireNotNull(runningB.notification.actions.orEmpty().single { it.title == "Cancel" }.actionIntent)
                cancelAction.send()
                withTimeout(15_000) { b.join() }
                assertTrue(b.isCancelled)
                val cancelled = awaitRecord(second) { !ongoing(it) && text(it) == "Operation cancelled" }
                assertEquals(runningB.tag, cancelled.tag)
                assertTrue(cancelled.notification.actions.orEmpty().none { it.title == "Cancel" })
                assertTrue(active().any { it.tag == runningA.tag && ongoing(it.notification) })
                // Update only after the actual one-second throttle interval.
                delay(1_100)
                updateGate.complete(Unit)
                val updated = awaitRecord(first) { ongoing(it) && text(it) == "Hashing candidates · 3/4" }
                assertEquals(runningA.tag, updated.tag)
                assertEquals(3, updated.notification.extras.getInt(android.app.Notification.EXTRA_PROGRESS))
                firstGate.complete(Unit)
                assertEquals(3, a.await())
                val done = awaitRecord(first) { !ongoing(it) && text(it) == "Verified 3 of 4" }
                assertEquals(runningA.tag, done.tag)
                assertTrue(done.notification.flags and android.app.Notification.FLAG_AUTO_CANCEL != 0)
                val replacementGate = CompletableDeferred<Unit>()
                val replacement = async {
                    val exactJob = requireNotNull(kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job])
                    notifiedOperation(context, second, { "Replacement complete" },
                        onCancel = { exactJob.cancel() }) { replacementGate.await() }
                }
                jobs += replacement
                val runningReplacement = awaitRecord(second) { ongoing(it) }
                assertNotEquals(runningB.tag, runningReplacement.tag)
                cancelAction.send() // stale token must not stop another same-title attempt
                delay(500)
                assertTrue(replacement.isActive)
                replacementGate.complete(Unit)
                replacement.await()
                val replacementDone = awaitRecord(second) { !ongoing(it) && text(it) == "Replacement complete" }
                assertEquals(runningReplacement.tag, replacementDone.tag)
                val error = async {
                    runCatching {
                        notifiedOperation(context, failed, { _: Unit -> "Unexpected completion" }) {
                            failureGate.await()
                            throw IllegalStateException("synthetic failure")
                        }
                    }
                }
                jobs += error
                val runningError = awaitRecord(failed) { ongoing(it) }
                failureGate.complete(Unit)
                assertTrue(error.await().exceptionOrNull() is IllegalStateException)
                val terminalError = awaitRecord(failed) { !ongoing(it) && text(it) == "Operation failed" }
                assertEquals(runningError.tag, terminalError.tag)
                assertTrue(active().none { ongoing(it.notification) })
                assertTrue(active().none {
                    it.notification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString() == quick
                })
            } finally {
                // Join before cleanup: a cancelled child can still publish its final
                // notification in NonCancellable. Do not remove unrelated records.
                jobs.forEach { it.cancel() }
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    jobs.forEach { it.join() }
                    active().forEach { manager.cancel(it.tag, it.id) }
                }
            }
        }

    /** Exercise Android's real MANAGE_MEDIA AppOp and the app's resumed state.
     * Shell changes apply only to the disposable test installation; no media
     * request is launched or falsely approved here. Default denial is restored. */
    private suspend fun verifyMediaManagementState(context: android.content.Context) {
        if (android.os.Build.VERSION.SDK_INT < 31) return
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val packageName = context.packageName
        assertFalse("Fresh CI installation must start without special media access",
            MediaStore.canManageMedia(context))
        val initial = device.executeShellCommand("cmd appops get $packageName MANAGE_MEDIA").trim()
        assertTrue("Unexpected pre-existing MANAGE_MEDIA state: $initial",
            initial == "No operations." || initial.startsWith("MANAGE_MEDIA: default"))
        fun mode(value: String) {
            val result = device.executeShellCommand("cmd appops set $packageName MANAGE_MEDIA $value").trim()
            assertTrue("Could not set disposable MANAGE_MEDIA AppOp: $result", result.isEmpty())
        }
        suspend fun awaitGrant(expected: Boolean) = withTimeout(10_000) {
            while (MediaStore.canManageMedia(context) != expected) delay(50)
        }
        fun state(label: String) {
            val target = By.res("manageMediaState").text(label)
            if (!device.hasObject(target)) {
                UiScrollable(UiSelector().scrollable(true))
                    .scrollIntoView(UiSelector().resourceId("manageMediaState"))
            }
            assertNotNull("Missing actual permission state $label",
                device.wait(Until.findObject(target), 20_000))
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                requireNotNull(device.wait(Until.findObject(By.desc("Settings")), 30_000)).click()
                assertNotNull(device.wait(Until.findObject(By.res("settingsList")), 20_000))
                state("Not allowed")
                scenario.moveToState(Lifecycle.State.CREATED)
                mode("allow")
                awaitGrant(true)
                scenario.moveToState(Lifecycle.State.RESUMED)
                state("Allowed in Android settings")
                scenario.moveToState(Lifecycle.State.CREATED)
                mode("ignore")
                awaitGrant(false)
                scenario.moveToState(Lifecycle.State.RESUMED)
                state("Not allowed")
            }
        } finally {
            mode("default")
            awaitGrant(false)
        }
    }

    /** Isolated Android main-thread observation of the exact Date approval
     * owner, with logical synthetic rows only (not MediaStore writes).
     * No invented latency SLA: report every sample for independent review. */
    private suspend fun auditDenseDateApproval() {
        val zone = ZoneOffset.UTC
        val now = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli()
        val time = LocalDateTime.parse("2020-07-01T22:30:00")
        val evidence = CaptureEvidence(time.toLocalDate(), time, zone, CaptureEvidenceSource.EXIF_ORIGINAL)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            for (size in listOf(100, 1000, 10000)) {
                val rows = (1L..size.toLong()).map { id ->
                    val photo = GalleryPhoto(id, Uri.parse("content://media/external_primary/images/media/" + id),
                        "external_primary", "Pictures/SyntheticAuditDense/", "date" + id + ".jpg", now, now, 128L)
                    val hints = listOf(evidence)
                    DateRepairRow(photo, now, hints, assessCaptureDay(now, hints, zone), DateMetadataStatus.READ,
                        providerMime = "image/jpeg")
                }
                val result = DateRepairScan(rows, 0, 0, zone)
                val key = ScanInput(rows.mapTo(HashSet()) { it.photo }, true, MediaAccess.FULL, MediaAccess.FULL,
                    DateRepairScope(), zone)
                val chosen = rows.take(50)
                scenario.onActivity { activity ->
                    val owner = ViewModelProvider(activity)[SyntheticDateReviewOwner::class.java]
                    owner.session.resetScan()
                    owner.session.scan.start(owner.viewModelScope, key, 0 to size) { result }
                }
                withTimeout(10_000) {
                    var ready = false
                    while (!ready) {
                        scenario.onActivity { activity ->
                            ready = ViewModelProvider(activity)[SyntheticDateReviewOwner::class.java].session.scan.result === result
                        }
                        if (!ready) delay(50)
                    }
                }
                scenario.onActivity { activity ->
                    val session = ViewModelProvider(activity)[SyntheticDateReviewOwner::class.java].session
                    session.selectCorrections(rows.take(51), result)
                    assertEquals(51, session.selected.size)
                    assertNull("Oversized approval must be refused", session.approval())
                    session.selectCorrections(chosen, result)
                    assertEquals(chosen.map { it.photo }.toSet(), session.selected)
                }
                val samples = mutableListOf<Long>()
                repeat(22) { index ->
                    scenario.onActivity { activity ->
                        val session = ViewModelProvider(activity)[SyntheticDateReviewOwner::class.java].session
                        assertSame(android.os.Looper.getMainLooper(), android.os.Looper.myLooper())
                        val start = SystemClock.elapsedRealtimeNanos()
                        val approval = requireNotNull(session.approval())
                        val elapsed = SystemClock.elapsedRealtimeNanos() - start
                        assertSame(result, approval.scan)
                        assertEquals(chosen, approval.rows)
                        assertEquals(chosen.map { it.photo }.toSet(), approval.selected)
                        if (index >= 2) samples += elapsed
                    }
                }
                scenario.onActivity { activity ->
                    val session = ViewModelProvider(activity)[SyntheticDateReviewOwner::class.java].session
                    session.invalidateInput(key.copy(photos = key.photos - chosen.first().photo))
                    assertNull("Removed reviewed identity must revoke approval", session.approval())
                    session.resetScan()
                }
                assertEquals(20, samples.size)
                android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_DENSE_DATE_PASS rows=" + size +
                    " selected=50 oversize_refused=true removed_refused=true main_ns=" + samples.joinToString(","))
            }
        }
    }

    @Test fun bundledModelExecutesLocallyAndExactVisualScannerNeverWritesMedia() = runBlocking<Unit> {
        fun phase(name: String) { android.util.Log.i("SPC_SIMILARITY", name) }
        phase("begin")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_IMAGES)
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_VIDEO)
        if (InstrumentationRegistry.getArguments().getString("spc_audit_dense_date") == "true") {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.ACCESS_MEDIA_LOCATION)
            if (android.os.Build.VERSION.SDK_INT >= 33)
                instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
            auditDenseDateApproval()
            return@runBlocking
        }
        if (auditCheckboxProbe() || auditBurstProbe() || auditCompare2x()) {
            // The isolated methods skip the ordinary preceding tests. Own
            // their disposable prerequisites explicitly instead of depending
            // on a previous test granting original/notification access.
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.ACCESS_MEDIA_LOCATION)
            assertEquals(android.content.pm.PackageManager.PERMISSION_GRANTED,
                context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION))
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
                assertEquals(android.content.pm.PackageManager.PERMISSION_GRANTED,
                    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS))
            }
            android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_ISOLATED_GRANTS original=true notifications=true")
            verifyBurstAndFolderDuplicates(context)
            return@runBlocking
        }
        verifyRetainedScanLifecycle()
        verifyForeignOriginalDuplicates(context)
        verifyBurstAndFolderDuplicates(context)
        phase("burst_and_duplicate_provider_verified")
        val resolver = context.contentResolver
        val directory = "Pictures/SPCSimilarity_${System.nanoTime()}/"
        val owned = mutableListOf<Uri>()
        val bitmap = Bitmap.createBitmap(224, 224, Bitmap.Config.ARGB_8888)
        try {
            val pixels = IntArray(224 * 224) { i ->
                val x = i % 224; val y = i / 224
                Color.rgb((x * 3 + y) % 256, (y * 2 + x) % 256, (x + y * 5) % 256)
            }
            bitmap.setPixels(pixels, 0, 224, 0, 0, 224, 224)
            val embedder = ImageEmbedder.createFromOptions(context, ImageEmbedder.ImageEmbedderOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath("mobilenet_v3_small.tflite").build())
                .setL2Normalize(true).build())
            try {
                val image = BitmapImageBuilder(requireNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, false))).build()
                try {
                    val embedding = embedder.embed(image).embeddingResult().embeddings().first().floatEmbedding()
                    assertEquals(1024, embedding.size)
                    val vector = requireNotNull(PhotoSimilarity.quantize(embedding))
                    assertEquals(1.0, PhotoSimilarity.cosine(vector, vector), 0.0001)
                } finally { image.close() }
            } finally { embedder.close() }

            fun create(name: String, bytes: ByteArray, mime: String): Uri {
                val uri = requireNotNull(resolver.insert(
                    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                        put(MediaStore.MediaColumns.MIME_TYPE, mime)
                        put(MediaStore.MediaColumns.RELATIVE_PATH, directory)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                ))
                owned += uri
                requireNotNull(resolver.openOutputStream(uri, "w")).use { it.write(bytes) }
                assertEquals(1, resolver.update(uri, ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }, null, null))
                return uri
            }
            fun encoded(format: Bitmap.CompressFormat, quality: Int) =
                ByteArrayOutputStream().also { assertTrue(bitmap.compress(format, quality, it)) }.toByteArray()
            // Real original bytes (not ContentResolver.loadThumbnail): the
            // center crop must contain more source detail than fit resolution.
            val rich = Bitmap.createBitmap(3072, 2048, Bitmap.Config.ARGB_8888)
            val richUri = try {
                val stripe = IntArray(rich.width) { x -> if (x % 8 < 4) Color.BLACK else Color.WHITE }
                for (y in 0 until rich.height) rich.setPixels(stripe, 0, rich.width, 0, y, rich.width, 1)
                val bytes = ByteArrayOutputStream().also {
                    assertTrue(rich.compress(Bitmap.CompressFormat.PNG, 100, it))
                }.toByteArray()
                create("detail.png", bytes, "image/png")
            } finally { rich.recycle() }
            try {
                val photo = MediaCatalog(context).loadPhotos().single { it.uri == richUri }
                val viewport = androidx.compose.ui.unit.IntSize(720, 1280)
                val zero = androidx.compose.ui.geometry.Offset.Zero
                val fit = requireNotNull(com.marios.swipephotocleaner.ui.decodeOriginal(
                    resolver, photo, viewport, 1f, zero, false))
                val detail = requireNotNull(com.marios.swipephotocleaner.ui.decodeOriginal(
                    resolver, photo, viewport, 5f, zero, true))
                try {
                    assertEquals(3072, fit.sourceWidth)
                    assertEquals(2048, fit.sourceHeight)
                    assertEquals(720, fit.bitmap.width)
                    assertTrue(detail.region.targetWidth > fit.region.targetWidth)
                    assertTrue(detail.region.width < detail.region.targetWidth)
                    val samples = (0 until detail.bitmap.width).map { x ->
                        Color.red(detail.bitmap.getPixel(x, detail.bitmap.height / 2))
                    }
                    assertTrue("Original detail must retain the encoded stripe pattern",
                        samples.any { it <= 10 } && samples.any { it >= 245 })
                } finally {
                    fit.bitmap.recycle()
                    detail.bitmap.recycle()
                }
            } finally {
                assertEquals(1, resolver.delete(richUri, null, null))
                owned.remove(richUri)
            }
            phase("model_and_original_detail_verified")
            val png = encoded(Bitmap.CompressFormat.PNG, 100)
            val a = create("a.png", png, "image/png")
            val b = create("b.png", png, "image/png")
            // Separate visual group: invert the labeled source so it cannot
            // be the same perceptual group as the exact copies. Use different
            // encodings of the same visual scene to exercise multi-reference.
            val inverted = pixels.map { p -> Color.rgb(255 - Color.red(p), 255 - Color.green(p), 255 - Color.blue(p)) }.toIntArray()
            bitmap.setPixels(inverted, 0, 224, 0, 0, 224, 224)
            val visualPng = encoded(Bitmap.CompressFormat.PNG, 100)
            val jpeg = encoded(Bitmap.CompressFormat.JPEG, 92)
            val jpeg2 = encoded(Bitmap.CompressFormat.JPEG, 96)
            val c = create("c.png", visualPng, "image/png")
            val d = create("d.jpg", jpeg, "image/jpeg")
            val e = create("e.jpg", jpeg2, "image/jpeg")
            val visualUris = listOf(c, d, e)
            val inputs = MediaCatalog(context).loadPhotos().filter { it.uri in owned }
            assertEquals(5, inputs.size)
            val scanner = SimilarityScanner(context)
            val initialProgress = mutableListOf<SimilarityProgress>()
            val result = scanner.scan(inputs) { initialProgress += it }
            val visualProgress = initialProgress.filter { it.stage == SimilarityKind.VISUAL.label }
            assertTrue(visualProgress.isNotEmpty())
            assertEquals(0, visualProgress.first().done)
            assertEquals(4, visualProgress.first().total) // one exact atom plus three visual candidates
            assertEquals(4, visualProgress.last().done)
            assertTrue(visualProgress.all { it.total == 4 && it.done in 0..4 })
            assertTrue(visualProgress.zipWithNext().all { (a, b) -> a.done <= b.done })
            assertTrue(result.groups.any { it.kind == SimilarityKind.EXACT &&
                it.photos.map { p -> p.uri }.toSet() == setOf(a, b) })
            assertTrue(result.groups.any { it.kind == SimilarityKind.VISUAL &&
                it.photos.map { p -> p.uri }.containsAll(visualUris) })
            assertEquals(result.groups.sumOf { it.photos.size }, result.groups.flatMap { it.photos }.map { it.uri }.distinct().size)
            assertTrue(result.groups.all { it.suggested != null })
            val usage = StorageUsageReader(context).read(inputs)
            assertEquals(5L, usage.all.images.count)
            assertEquals(inputs.sumOf { it.size }, usage.all.images.bytes)
            assertEquals(0L, usage.all.videos.count) // exactly the supplied authoritative snapshot
            phase("initial_scan_verified")
            verifyCombinedBenchmark(context, "byte-visual", inputs, mapOf(
                SimilarityKind.EXACT to listOf(setOf(a, b)),
                SimilarityKind.VISUAL to listOf(visualUris.toSet()),
                SimilarityKind.SIMILAR to emptyList(),
                SimilarityKind.BURST to emptyList()), exerciseCache = true)
            val again = scanner.scan(inputs) {}
            assertEquals(result.groups.map { it.id }, again.groups.map { it.id })
            // Different screenshot content must not be grouped just because
            // its low-resolution global fingerprint is almost unchanged.
            val screenshotA = create("Screenshot_first.png", visualPng, "image/png")
            val edited = inverted.copyOf()
            for (y in 100..105) for (x in 100..105) edited[y*224+x] = Color.RED
            bitmap.setPixels(edited, 0, 224, 0, 0, 224, 224)
            val editedPng = encoded(Bitmap.CompressFormat.PNG, 100)
            val screenshotB = create("Screenshot_second.png", editedPng, "image/png")
            try {
                val shots = MediaCatalog(context).loadPhotos().filter { it.uri in listOf(screenshotA, screenshotB) }
                assertEquals(2, shots.size)
                val screenshotProgress = mutableListOf<SimilarityProgress>()
                assertTrue(scanner.scan(shots) { screenshotProgress += it }.groups.isEmpty())
                verifyCombinedBenchmark(context, "screenshots", shots, mapOf(
                    SimilarityKind.EXACT to emptyList(), SimilarityKind.VISUAL to emptyList(),
                    SimilarityKind.SIMILAR to emptyList(), SimilarityKind.BURST to emptyList()))
                // Screenshot atoms are exact-only. The visual stage must
                // report zero eligible candidates, not the whole input scope.
                assertEquals(listOf(SimilarityProgress(SimilarityKind.VISUAL.label, 0, 0)),
                    screenshotProgress.filter { it.stage == SimilarityKind.VISUAL.label })
                assertEquals(listOf(SimilarityProgress("Analyzing photos", 0, 0)),
                    screenshotProgress.filter { it.stage == "Analyzing photos" })
                val firstShot = shots.single { it.uri == screenshotA }
                val secondShot = shots.single { it.uri == screenshotB }
                val maps = requireNotNull(readPairDifferences(context, firstShot, secondShot, 384))
                try {
                    assertTrue(maps.hasChanges)
                    assertEquals(0, Color.alpha(maps.first.getPixel(30, 30)))
                    assertTrue(Color.alpha(maps.first.getPixel(102, 102)) > 0)
                    assertTrue(Color.alpha(maps.second.getPixel(102, 102)) > 0)
                } finally { maps.first.recycle(); maps.second.recycle() }
                assertArrayEquals(visualPng, requireNotNull(resolver.openInputStream(screenshotA)).use { it.readBytes() })
                assertArrayEquals(editedPng, requireNotNull(resolver.openInputStream(screenshotB)).use { it.readBytes() })
            } finally {
                for (u in listOf(screenshotA, screenshotB)) {
                    assertEquals(1, resolver.delete(u, null, null)); owned.remove(u)
                }
            }
            // The same localized *photographic* edit must remain an advisory
            // similar pair, not collapse into an exact/visual-copy category.
            // Use ordinary photo names to exercise the independent MobileNet
            // path instead of the screenshot-safe exact-only policy.
            val originalPhoto = create("local_original.png", visualPng, "image/png")
            val editedPhoto = create("local_edited.png", editedPng, "image/png")
            bitmap.eraseColor(Color.rgb(128, 128, 128))
            val flatPng = encoded(Bitmap.CompressFormat.PNG, 100)
            val flatPhoto = create("local_flat.png", flatPng, "image/png")
            val scenePixels = registrationScene()
            val sceneEdited = registrationForeground(scenePixels, 192, 144, 2.0, -1.0, .025, 1.018)
            fun sceneBytes(pixels: IntArray): ByteArray {
                val image = Bitmap.createBitmap(pixels, 192, 144, Bitmap.Config.ARGB_8888)
                return try { ByteArrayOutputStream().also {
                    assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                }.toByteArray() } finally { image.recycle() }
            }
            val sceneABytes = sceneBytes(scenePixels)
            val sceneBBytes = sceneBytes(sceneEdited)
            val sceneA = create("local_scene_a.png", sceneABytes, "image/png")
            val sceneB = create("local_scene_b.png", sceneBBytes, "image/png")
            try {
                val pairPhotos = MediaCatalog(context).loadPhotos().filter { it.uri in listOf(originalPhoto, editedPhoto) }
                assertEquals(2, pairPhotos.size)
                val localResult = scanner.scan(pairPhotos) {}
                assertEquals(1, localResult.groups.size)
                assertEquals(SimilarityKind.SIMILAR, localResult.groups.single().kind)
                assertEquals(setOf(originalPhoto, editedPhoto), localResult.groups.single().photos.map { it.uri }.toSet())
                val flat = MediaCatalog(context).loadPhotos().single { it.uri == flatPhoto }
                verifyCombinedBenchmark(context, "local-edit-negative", pairPhotos + flat, mapOf(
                    SimilarityKind.EXACT to emptyList(), SimilarityKind.VISUAL to emptyList(),
                    SimilarityKind.SIMILAR to listOf(setOf(originalPhoto, editedPhoto)),
                    SimilarityKind.BURST to emptyList()))
                assertNull(readPairDifferences(context, pairPhotos.single { it.uri == originalPhoto }, flat, 384))
                val scenePhotos = MediaCatalog(context).loadPhotos().filter { it.uri == sceneA || it.uri == sceneB }
                val firstScene = scenePhotos.single { it.uri == sceneA }
                val secondScene = scenePhotos.single { it.uri == sceneB }
                val rasterA = differenceRaster(context, firstScene, 384)
                val rasterB = differenceRaster(context, secondScene, 384)
                assertNull("Fixture must exercise geometric fallback rather than direct translation",
                    compareRasters(rasterA, rasterB, {}, true))
                val registered = requireNotNull(readPairDifferences(context, firstScene, secondScene, 384))
                try {
                    assertTrue(registered.overlap in .75..0.998)
                    assertTrue(registered.hasChanges)
                    assertTrue(Color.alpha(registered.first.getPixel(96, 72)) > 0)
                    assertTrue(Color.alpha(registered.second.getPixel(98, 71)) > 0)
                    assertEquals(0, Color.alpha(registered.first.getPixel(0, 0)))
                } finally { registered.first.recycle(); registered.second.recycle() }
                verifyLocalizedDifferenceUi(instrumentation, originalPhoto, editedPhoto, flatPhoto, sceneA, sceneB)
                assertArrayEquals(sceneABytes, requireNotNull(resolver.openInputStream(sceneA)).use { it.readBytes() })
                assertArrayEquals(sceneBBytes, requireNotNull(resolver.openInputStream(sceneB)).use { it.readBytes() })
                assertArrayEquals(flatPng, requireNotNull(resolver.openInputStream(flatPhoto)).use { it.readBytes() })
                assertArrayEquals(visualPng, requireNotNull(resolver.openInputStream(originalPhoto)).use { it.readBytes() })
                assertArrayEquals(editedPng, requireNotNull(resolver.openInputStream(editedPhoto)).use { it.readBytes() })
            } finally {
                for (u in listOf(originalPhoto, editedPhoto, flatPhoto, sceneA, sceneB)) {
                    assertEquals(1, resolver.delete(u, null, null)); owned.remove(u)
                }
            }
            phase("local_edit_similar_not_duplicate_verified")
            verifyComparisonUi(instrumentation, directory, inputs, a, b, visualUris, result, ::phase)
            for ((uri, original) in listOf(a to png, b to png, c to visualPng, d to jpeg, e to jpeg2)) {
                assertArrayEquals(original, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            }
            phase("original_bytes_verified")
        } finally {
            bitmap.recycle()
            owned.forEach { resolver.delete(it, null, null) }
            phase("fixture_cleanup_complete")
        }
        verifyOrdinaryOperationNotifications(context)
        phase("ordinary_operation_notifications_verified")
        verifyMediaManagementState(context)
        phase("media_management_state_verified")
    }

    // Deterministic nonprivate camera-scene fixture used to exercise the actual
    // original decode → failed direct fit → geometry → projected mask route.
    private fun registrationScene(w: Int = 192, h: Int = 144, seed: Int = 17): IntArray {
        fun noise(x:Int,y:Int):Int {
            var v=(x.toLong()*73856093L xor y.toLong()*19349663L xor
                seed.toLong()*83492791L) and 0x7fffffffL
            v=((v xor (v shr 13))*1274126177L) and 0x7fffffffL
            return 30+(v and 191L).toInt()
        }
        fun gray(v:Int) = (255 shl 24) or (v shl 16) or (v shl 8) or v
        return IntArray(w*h) { i ->
            val x=i%w; val y=i/w; val gx=x/4; val gy=y/4
            val fx=(x%4)/4.0; val fy=(y%4)/4.0
            val value=((noise(gx,gy)*(1-fx)+noise(gx+1,gy)*fx)*(1-fy)+
                (noise(gx,gy+1)*(1-fx)+noise(gx+1,gy+1)*fx)*fy)
            val anchor=kotlin.math.abs((x+.5)%(w/6.0)-w/12.0)<11 &&
                kotlin.math.abs((y+.5)%(h/6.0)-h/12.0)<9
            val central=x>w*.29 && x<w*.71 && y>h*.29 && y<h*.71
            gray(if (central) 45+(x*2+y*3)%130 else if (anchor) kotlin.math.round(value).toInt() else 215)
        }
    }

    private fun registrationForeground(a:IntArray,w:Int,h:Int,dx:Double,dy:Double,
                                angle:Double=0.0,scale:Double=1.0):IntArray {
        val c=kotlin.math.cos(angle)*scale; val s=kotlin.math.sin(angle)*scale
        val cx=(w-1)/2.0; val cy=(h-1)/2.0
        fun sample(x:Double,y:Double):Int {
            if (x<0 || y<0 || x>w-1 || y>h-1) return 215
            val x0=x.toInt(); val y0=y.toInt(); val x1=minOf(w-1,x0+1); val y1=minOf(h-1,y0+1)
            val fx=x-x0; val fy=y-y0
            fun v(u:Int,v:Int)=a[v*w+u] and 255
            return kotlin.math.round((v(x0,y0)*(1-fx)+v(x1,y0)*fx)*(1-fy)+
                (v(x0,y1)*(1-fx)+v(x1,y1)*fx)*fy).toInt().coerceIn(0,255)
        }
        return IntArray(w*h){ i ->
            val x=i%w;val y=i/w;val u=x-cx-dx;val v=y-cy-dy
            val ax=(c*u+s*v)/(scale*scale)+cx;val ay=(-s*u+c*v)/(scale*scale)+cy
            val changed=x>w*.29+dx && x<w*.71+dx && y>h*.29+dy && y<h*.71+dy
            val gray=if (changed) 180+(x*3)%35 else sample(ax,ay)
            (255 shl 24) or (gray shl 16) or (gray shl 8) or gray
        }
    }

    /** Exercise the rendered overlay, not only the computed mask or its legend.
     * The fixture has a 6x6 local edit at (100..105,100..105) of a 224px square. */
    private suspend fun verifyLocalizedDifferenceUi(
        instrumentation: android.app.Instrumentation, original: Uri, edited: Uri, unrelated: Uri,
        sceneA: Uri, sceneB: Uri
    ) {
        val device = UiDevice.getInstance(instrumentation)
        val dao = AppDatabase.get(instrumentation.targetContext).dao()
        val queue = dao.allPending().toSet()
        val keeps = listOf(original, edited, unrelated, sceneA, sceneB).associateWith { dao.keptFor(it.toString()) }
        fun node(label: String) = requireNotNull(device.wait(Until.findObject(By.text(label)), 20_000))
        fun tagged(tag: String) = requireNotNull(device.wait(Until.findObject(By.res(tag)), 20_000))
        fun capture(label: String) {
            val dir = "/data/local/tmp/SwipePhotoCleanerM07"
            device.executeShellCommand("mkdir -p $dir")
            device.executeShellCommand("screencap -p $dir/$label.png")
            assertTrue(device.executeShellCommand("ls -l $dir/$label.png").contains("$label.png"))
        }
        fun distance(a: Int, b: Int) = kotlin.math.abs(Color.red(a)-Color.red(b)) +
            kotlin.math.abs(Color.green(a)-Color.green(b)) + kotlin.math.abs(Color.blue(a)-Color.blue(b))
        // Use the actual fitted viewport and coherent stable rendered samples.
        // Positions are known from the fixture, not inferred from mask output.
        fun samples(tag: String): List<Int> {
            val positions = listOf(102.5 to 102.5, 30.0 to 30.0, 54.0 to 169.0, 170.0 to 48.0)
            var previous: List<Int>? = null
            var stable = 0
            val deadline = SystemClock.uptimeMillis() + 12_000
            do {
                try {
                    val bounds = tagged(tag).visibleBounds
                    val fitted = minOf(bounds.width(), bounds.height())
                    val raw = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                    try {
                        val image = if (raw.config == Bitmap.Config.HARDWARE)
                            requireNotNull(raw.copy(Bitmap.Config.ARGB_8888, false)) else raw
                        try {
                            val colors = positions.map { (x, y) ->
                                image.getPixel((bounds.centerX() + (x-112)*fitted/224).toInt(),
                                    (bounds.centerY() + (y-112)*fitted/224).toInt())
                            }
                            if (fitted > 100 && colors.distinct().size >= 3) {
                                stable = if (previous?.zip(colors)?.all { (a,b) -> distance(a,b) <= 5 } == true)
                                    stable + 1 else 0
                                if (stable >= 2) return colors
                                previous = colors
                            }
                        } finally { if (image !== raw) image.recycle() }
                    } finally { raw.recycle() }
                } catch (_: StaleObjectException) { stable = 0 }
                SystemClock.sleep(180)
            } while (SystemClock.uptimeMillis() < deadline)
            throw AssertionError("No stable decoded photographic samples for $tag")
        }
        fun verify(before: List<Int>, after: List<Int>) {
            assertTrue("The local edit must be visibly highlighted on A", distance(before.first(),after.first()) >= 24)
            assertTrue("Unchanged photographic pixels must remain uncolored",
                before.drop(1).zip(after.drop(1)).all { (a,b) -> distance(a,b) <= 9 })
        }
        fun awaitDifferenceState(description: String, active: Boolean) {
            val tag = "comparisonDifferences"
            val deadline = SystemClock.uptimeMillis() + 8_000L
            var previous: NativeNodeSnapshot? = null
            var observed: NativeNodeSnapshot? = null
            do {
                observed = freshNativeNodes(setOf(tag))[tag]
                if (observed != null && observed.stateDescription == description &&
                    observed.enabled && observed.clickable && observed == previous) {
                    // Material FilterChip uses native checkbox selection on
                    // some Compose/platform versions, not UiObject2.isSelected.
                    // Check the role-appropriate state after it has settled;
                    // a stable inconsistent state is a failure, not a retry.
                    if (observed.active == active) return
                    break
                }
                previous = observed
                SystemClock.sleep(150)
            } while (SystemClock.uptimeMillis() < deadline)
            runCatching { capture("similarity-difference-state-diagnostic") }
            throw AssertionError("Differences expected $description, active=$active; observed $observed")
        }
        // Render the actual production comparator with disposable provider
        // originals. Unrelated or deliberately misaligned pairs are negative
        // component fixtures, not a way to enter an unrelated product group.
        // The separate Home test below exercises the real group-first route.
        val fixture = MediaCatalog(instrumentation.targetContext).loadPhotos().associateBy { it.uri }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            fun showPair(firstUri: Uri, secondUri: Uri) {
                val first = fixture.getValue(firstUri)
                val second = fixture.getValue(secondUri)
                scenario.onActivity { activity ->
                    // Mirror the production dark Surface and Activity bar
                    // ownership; this component fixture replaces MainActivity content.
                    WindowCompat.getInsetsController(activity.window, activity.window.decorView).apply {
                        isAppearanceLightStatusBars = false
                        isAppearanceLightNavigationBars = false
                    }
                    activity.setContent {
                        OrganizerTheme(Appearance.DARK) {
                            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background,
                                contentColor = MaterialTheme.colorScheme.onBackground) {
                                key(firstUri, secondUri) {
                                    SimilarityComparison(first, listOf(second),
                                        isCurrent = { it == first || it == second },
                                        onClose = { activity.finish() }, currentLabel = "A · first photo")
                                }
                            }
                        }
                    }
                }
                node("A · first photo")
                tagged("comparisonPhoto:$firstUri")
            }
            showPair(original, edited)
            requireNotNull(device.wait(Until.findObject(By.res("compareToggle").enabled(true)), 15_000))
            val tag = "comparisonPhoto:$original"
            val before = samples(tag)
            val chip = "comparisonDifferences"
            tagged(chip).click()
            node("Yellow to red · increasing difference")
            awaitDifferenceState("Active", true)
            verify(before, samples(tag))
            capture("similarity-difference-overlay-a")
            tagged(chip).click()
            node("Compare only")
            awaitDifferenceState("Off", false)
            assertTrue("Disabling Differences must restore every sampled pixel",
                before.zip(samples(tag)).all { (a,b) -> distance(a,b) <= 9 })
            node("Side by side").click()
            val splitA = "comparisonSplit:A:$original"
            val splitB = "comparisonSplit:B:$edited"
            val beforeA = samples(splitA)
            val beforeB = samples(splitB)
            tagged(chip).click()
            node("Yellow to red · increasing difference")
            awaitDifferenceState("Active", true)
            verify(beforeA, samples(splitA))
            // B's edited patch is red already, so a red overlay need not
            // increase its RGB distance. Both masks' alpha was checked above.
            assertTrue("Unchanged reference pixels must remain uncolored",
                beforeB.drop(1).zip(samples(splitB).drop(1)).all { (a,b) -> distance(a,b) <= 9 })
            capture("similarity-difference-overlay-split")
            tagged(chip).click()
            node("Compare only")
            awaitDifferenceState("Off", false)
            showPair(original, unrelated)
            tagged(chip).click()
            node("Reliable alignment unavailable")
            node("No overlay without reliable alignment. Both views remain available.")
            awaitDifferenceState("Requested · Reliable alignment unavailable", false)
            // The previous conditional explanation resized the original
            // viewport on readiness, causing repeated decode/layout cycles.
            // Require one coherent stable negative state and exact viewport
            // over several observations, rather than a transient label.
            val unavailableTag = "comparisonPhoto:$original"
            val settledBounds = tagged(unavailableTag).visibleBounds
            repeat(5) {
                SystemClock.sleep(150)
                val observed = freshNativeNodes(setOf(chip, unavailableTag))
                assertEquals("Requested · Reliable alignment unavailable", observed[chip]?.stateDescription)
                assertFalse(requireNotNull(observed[chip]).active)
                assertEquals(settledBounds, observed[unavailableTag]?.bounds)
            }
            tagged(chip).click()
            node("Compare only")
            awaitDifferenceState("Off", false)
            showPair(sceneA, sceneB)
            val sceneTag = "comparisonPhoto:$sceneA"
            fun centerPixel(): Int {
                val bounds = tagged(sceneTag).visibleBounds
                val raw = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                try {
                    val image = if (raw.config == Bitmap.Config.HARDWARE)
                        requireNotNull(raw.copy(Bitmap.Config.ARGB_8888, false)) else raw
                    try { return image.getPixel(bounds.centerX(), bounds.centerY()) }
                    finally { if (image !== raw) image.recycle() }
                } finally { raw.recycle() }
            }
            val deadline = SystemClock.uptimeMillis() + 15_000
            var beforeCenter = centerPixel()
            while ((Color.red(beforeCenter) !in 40..110 ||
                    kotlin.math.abs(Color.red(beforeCenter)-Color.blue(beforeCenter)) > 8) &&
                SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(180); beforeCenter = centerPixel()
            }
            assertTrue("Expected original gray foreground", Color.red(beforeCenter) in 40..110 &&
                kotlin.math.abs(Color.red(beforeCenter)-Color.blue(beforeCenter)) <= 8)
            tagged(chip).click()
            node("Aligned area only · yellow to red")
            awaitDifferenceState("Active", true)
            val paintDeadline = SystemClock.uptimeMillis() + 8_000
            var afterCenter = centerPixel()
            while (distance(beforeCenter, afterCenter) < 24 && SystemClock.uptimeMillis() < paintDeadline) {
                SystemClock.sleep(180); afterCenter = centerPixel()
            }
            val registeredHighlight = distance(beforeCenter, afterCenter) >= 24 &&
                Color.red(afterCenter) > Color.blue(afterCenter)
            if (!registeredHighlight) runCatching { capture("similarity-difference-state-diagnostic") }
            assertTrue("Registered edit must be visibly highlighted: before=$beforeCenter after=$afterCenter",
                registeredHighlight)
            capture("similarity-difference-registered")
            tagged(chip).click()
            node("Compare only")
            awaitDifferenceState("Off", false)
            // Closing the component fixture disposes the viewer; no local decisions exist.
        }
        assertEquals(queue, dao.allPending().toSet())
        for ((uri, keep) in keeps) assertEquals(keep, dao.keptFor(uri.toString()))
    }

    // UiDevice.pressBack() returns whether a WINDOW_CONTENT_CHANGED event
    // arrived inside 1000ms, not whether the key was injected or the route
    // changed. Check both real key delivery and the destination separately.
    // Never retry Back: that could accidentally pop an already reached route.
    private fun backTo(device: UiDevice, destination: String, diagnostic: String,
        capture: (String) -> Unit) {
        try {
            assertTrue("Android KEYCODE_BACK was not injected",
                device.pressKeyCode(KeyEvent.KEYCODE_BACK))
            assertTrue("Single Android Back did not reach: $destination",
                device.wait(Until.hasObject(By.text(destination)), 30_000) == true)
        } catch (failure: Throwable) {
            runCatching { capture(diagnostic) }
            throw failure
        }
    }

    private fun verifyCompactStorageGeometry() {
        val diskTags = listOf("storageDiskTitle", "storageDiskFree", "storageDiskUsed", "storagePrimaryLabel")
        val mediaTags = listOf("storageIndexedTitle", "storagePhotoLine", "storageVideoLine")
        val tags = (diskTags + mediaTags + "storageUsage").toSet()
        val deadline = SystemClock.uptimeMillis() + 15_000L
        var previous: Map<String, NativeNodeSnapshot>? = null
        var last: Map<String, NativeNodeSnapshot> = emptyMap()
        do {
            last = freshNativeNodes(tags)
            val photo = last["storagePhotoLine"]?.text
            val video = last["storageVideoLine"]?.text
            val loaded = last.keys == tags &&
                last["storageDiskFree"]?.text?.endsWith(" free") == true &&
                last["storageDiskUsed"]?.text?.contains(" used of ") == true &&
                photo?.startsWith("Photos: ") == true && video?.startsWith("Videos: ") == true &&
                photo?.contains("checking") == false && video?.contains("checking") == false
            if (loaded && last == previous) {
                val card = last.getValue("storageUsage").bounds
                val disk = diskTags.map { last.getValue(it).bounds }
                val media = mediaTags.map { last.getValue(it).bounds }
                assertEquals("Device storage", last.getValue("storageDiskTitle").text)
                assertEquals("Primary storage", last.getValue("storagePrimaryLabel").text)
                assertEquals("Indexed media · all volumes", last.getValue("storageIndexedTitle").text)
                assertTrue("Storage text must fit within its actual card: $last",
                    (disk + media).all { card.contains(it) })
                assertTrue("Disk and indexed labels must be separately stacked in the compact columns: $last",
                    disk.zipWithNext().all { (a, b) -> a.bottom <= b.top } &&
                    media.zipWithNext().all { (a, b) -> a.bottom <= b.top })
                assertTrue("Full-access compact summaries must not overlap: $last",
                    disk.maxOf { it.right } <= media.minOf { it.left })
                return
            }
            previous = if (loaded) last else null
            SystemClock.sleep(150)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Compact storage did not expose stable, decoded native labels: $last")
    }

    // Keep the instrumentation entry point and the two actual UI phases in
    // separate coroutine methods: the JVM limits each method to 64 KiB.
    private suspend fun verifyComparisonUi(
        instrumentation: android.app.Instrumentation,
        directory: String, inputs: List<GalleryPhoto>, a: Uri, b: Uri,
        visualUris: List<Uri>, result: SimilarityResult, phase: (String) -> Unit
    ) {
        val context = instrumentation.targetContext
        // Actual Compose route: top storage summary, on-demand sheet, and
        // isolated group sorting without touching the existing queue.
        val dao = AppDatabase.get(context).dao()
        val pair = FolderPair(leftPath = "Pictures/SPCLeft_${System.nanoTime()}/",
            rightPath = "Pictures/SPCRight_${System.nanoTime()}/", name = "Similarity validation")
        val pairId = dao.savePairWithOrder(pair) ?: error("Could not insert test pair")
        val scopePrefs = context.getSharedPreferences("sort_scopes", android.content.Context.MODE_PRIVATE)
        val folderPreference = "pair:$pairId:folders"
        assertTrue(scopePrefs.edit().putStringSet(folderPreference,
            setOf(SortScope.folderKey(MediaStore.VOLUME_EXTERNAL_PRIMARY, directory))).commit())
        val beforeQueue = dao.allPending().toSet()
        val device = UiDevice.getInstance(instrumentation)
        fun node(text: String) = requireNotNull(device.wait(Until.findObject(By.text(text)), 30_000)) {
            "Missing actual UI: $text"
        }
        fun capture(label: String) {
            device.waitForIdle()
            val dir = "/data/local/tmp/SwipePhotoCleanerM07"
            device.executeShellCommand("mkdir -p $dir")
            device.executeShellCommand("screencap -p $dir/$label.png")
            assertTrue(device.executeShellCommand("ls -l $dir/$label.png").contains("$label.png"))
        }
        fun similarityAction(tag: String, label: String, click: Boolean = true) {
            try {
                val (x, y) = awaitNativeAction(device, tag, label, enabled = true,
                    timeoutMs = 30_000L, stableForMs = 450L)
                if (click) assertTrue("Actual $tag ($label) must receive input", device.click(x, y))
            } catch (failure: Throwable) {
                runCatching { capture("similarity-results-transition-diagnostic") }
                throw failure
            }
        }
        fun verifySimilarityResults() {
            try {
                assertTrue("Compare results must be visible without implicit rescan",
                    device.wait(Until.hasObject(By.res("similarityResults")), 30_000L) == true)
                for (category in listOf(SimilarityKind.EXACT, SimilarityKind.VISUAL, SimilarityKind.SIMILAR)) {
                    val count = result.groups.count { it.kind == category }
                    val tag = if (category == SimilarityKind.EXACT) "DUPLICATE_FOLDERS" else category.name
                    val label = if (category == SimilarityKind.EXACT) "Exact duplicates" else category.label
                    similarityAction("similarityCategory:$tag", "$label ($count)", click = category == SimilarityKind.EXACT)
                }
                similarityAction("similarityCategory:BURST", "Burst shots (0)", click = false)
            } catch (failure: Throwable) {
                runCatching { capture("similarity-results-transition-diagnostic") }
                throw failure
            }
            phase("sort_similarity_results_verified")
        }
        fun clearSortingGroup() {
            similarityAction("sortClearGroup", "Clear group")
            assertOrdinarySwipeHasNoComparisonSearch(device)
            try {
                assertFalse("Clear group must return to ordinary Sort", device.hasObject(By.res("sortCompare")))
            } catch (failure: Throwable) {
                runCatching { capture("similarity-results-transition-diagnostic") }
                throw failure
            }
            phase("sort_similarity_group_cleared")
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                findVisibleListNode(device, "homeList", By.res("storageUsage"), "Device storage")
                // Both media permissions are FULL in this test. The compact
                // disk and indexed summaries must occupy distinct columns.
                verifyCompactStorageGeometry()
                capture("home-storage")
                openUnifiedCompareScope(device, setOf(SortScope.folderKey(MediaStore.VOLUME_EXTERNAL_PRIMARY, directory)))
                startUnifiedCompare(device)
                verifySimilarityResults()
                try { assertThemedPhotoStatusBar(scenario, "Compare") }
                finally { capture("similarity-results") }
                lateinit var retainedAnalysis: ComparisonAnalysisResult
                var retainedGeneration = -1L
                scenario.onActivity { activity ->
                    val scan = ViewModelProvider(activity)[OrganizerViewModel::class.java].compareSession.combined
                    retainedAnalysis = requireNotNull(scan.result)
                    retainedGeneration = scan.attemptGeneration
                }
                fun returnToRetainedComparison() {
                    try {
                        closeSortingAndAwaitRoot(device, "galleryCompare")
                        assertTrue("The same Compare results must return without another scan",
                            device.wait(Until.hasObject(By.res("similarityResults")), 30_000L) == true)
                        scenario.onActivity { activity ->
                            val scan = ViewModelProvider(activity)[OrganizerViewModel::class.java].compareSession.combined
                            assertSame(retainedAnalysis, scan.result)
                            assertEquals(retainedGeneration, scan.attemptGeneration)
                        }
                    } catch (failure: Throwable) {
                        runCatching { capture("similarity-results-transition-diagnostic") }
                        throw failure
                    }
                }
                val normalMode = SortScope(setOf(SortScope.folderKey(
                    MediaStore.VOLUME_EXTERNAL_PRIMARY, directory))).cursorKey("pair:$pairId")
                val exactMode = normalMode + ":similar:" +
                    result.groups.single { it.kind == SimilarityKind.EXACT }.id
                val visualMode = normalMode + ":similar:" +
                    result.groups.first { it.kind == SimilarityKind.VISUAL &&
                        it.photos.map { p -> p.uri }.containsAll(visualUris) }.id
                val normalProgress = dao.progressFor(normalMode)
                val beforeExact = dao.progressFor(exactMode)
                val beforeVisual = dao.progressFor(visualMode)
                val beforeKept = inputs.associate { it.uri to dao.keptFor(it.uri.toString()) }

                fun enterCompare() {
                    requireNotNull(device.wait(Until.findObject(By.res("sortCompare").enabled(true)), 15_000)).click()
                    node("Compare photos")
                    node("A · current")
                }
                data class ComparisonIdentity(val uri: Uri, val side: String, val name: String)
                val fixtureNames = inputs.associate { it.uri to it.name }
                val sideLabel = Regex("A · (current|first photo)|B · reference [0-9]+/[0-9]+")
                fun shownPhoto(candidates: List<Uri>, expectedSide: String): Uri {
                    assertTrue("Comparison must finish both bounded decodes", device.wait(
                        Until.hasObject(By.res("compareToggle").enabled(true)), 15_000) == true)
                    requireNotNull(device.wait(Until.findObject(By.desc("Photo")), 8_000))
                    val automation = instrumentation.uiAutomation
                    val deadline = SystemClock.uptimeMillis() + 8_000
                    var previous: ComparisonIdentity? = null
                    var stable = 0
                    var diagnostic = "No comparison subtree"
                    // The title, filename and virtual viewport ID may be
                    // published to native accessibility in different frames
                    // after UP/CANCEL. Observe the actual refreshed subtree,
                    // not three independent hasObject calls on cached IDs.
                    // Never wait for the *expected* A or B URI: three stable
                    // coherent samples of any eligible identity are returned
                    // and the caller still asserts the exact required URI.
                    do {
                        val tags = mutableListOf<String>()
                        val sides = mutableListOf<String>()
                        val names = mutableListOf<String>()
                        var controlReady = false
                        fun visit(n: AccessibilityNodeInfo, inComparison: Boolean) {
                            val inside = inComparison || n.viewIdResourceName == "similarityComparison"
                            if (inside) {
                                val oldId = n.viewIdResourceName.orEmpty()
                                val oldText = n.text?.toString().orEmpty()
                                val relevant = oldId.startsWith("comparisonPhoto:") ||
                                    oldId == "compareToggle" || sideLabel.matches(oldText) ||
                                    oldText in fixtureNames.values
                                if (relevant && n.refresh() && n.isVisibleToUser) {
                                    val id = n.viewIdResourceName.orEmpty()
                                    val label = n.text?.toString().orEmpty()
                                    val bounds = Rect()
                                    n.getBoundsInScreen(bounds)
                                    if (!bounds.isEmpty) {
                                        if (id.startsWith("comparisonPhoto:")) tags.add(id)
                                        if (id == "compareToggle" && n.isEnabled) controlReady = true
                                        if (sideLabel.matches(label)) sides.add(label)
                                        if (label in fixtureNames.values) names.add(label)
                                    }
                                }
                            }
                            for (index in 0 until n.childCount) {
                                val child = n.getChild(index) ?: continue
                                try { visit(child, inside) } finally { child.recycle() }
                            }
                        }
                        val root = freshNativeRoot(automation)
                        if (root != null) try { visit(root, false) } finally { root.recycle() }
                        val uri = tags.singleOrNull()?.let { tag ->
                            candidates.singleOrNull { tag == "comparisonPhoto:$it" }
                        }
                        val side = sides.singleOrNull()
                        val name = names.singleOrNull()
                        val sample = if (controlReady && uri != null && side != null &&
                            name != null && fixtureNames[uri] == name) {
                            ComparisonIdentity(uri, side, name)
                        } else null
                        stable = if (sample != null) {
                            if (sample == previous) stable + 1 else 1
                        } else 0
                        diagnostic = "viewports=$tags sides=$sides filenames=$names ready=$controlReady stable=$stable"
                        previous = sample
                        if (sample != null && stable >= 3) {
                            if (sample.side != expectedSide) {
                                runCatching { capture("similarity-identity-diagnostic") }
                                assertEquals("Stable native comparison side", expectedSide, sample.side)
                            }
                            return sample.uri
                        }
                        SystemClock.sleep(150)
                    } while (SystemClock.uptimeMillis() < deadline)
                    runCatching { capture("similarity-identity-diagnostic") }
                    throw AssertionError("No stable coherent native comparison identity: $diagnostic")
                }
                fun holdReference(cancel: Boolean = false, block: () -> Unit) {
                    val (x, y) = awaitNativeAction(device, "compareToggle", "Hold to view B",
                        enabled = true, expectedState = "Showing A", stableForMs = 150)
                    val downTime = SystemClock.uptimeMillis()
                    fun event(action: Int) {
                        val motion = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action,
                            x.toFloat(), y.toFloat(), 0)
                        motion.source = InputDevice.SOURCE_TOUCHSCREEN
                        try { assertTrue(instrumentation.uiAutomation.injectInputEvent(motion, true)) }
                        finally { motion.recycle() }
                    }
                    event(MotionEvent.ACTION_DOWN)
                    try {
                        awaitNativeAction(device, "compareToggle", "Showing B", enabled = true,
                            expectedState = "Showing B", timeoutMs = 8_000, stableForMs = 150)
                        block()
                    } finally { event(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP) }
                    try {
                        awaitNativeAction(device, "compareToggle", "Hold to view B", enabled = true,
                            expectedState = "Showing A", timeoutMs = 8_000, stableForMs = 150)
                    } catch (failure: AssertionError) {
                        runCatching { capture("similarity-hold-release-diagnostic") }
                        throw failure
                    }
                }

                fun photoBounds(uri: Uri) = requireNotNull(device.wait(
                    Until.findObject(By.res("comparisonPhoto:$uri")), 8_000)).visibleBounds
                data class ViewportSample(val bounds: Rect, val pixels: List<Int>)
                fun pixelDistance(a: List<Int>, b: List<Int>): Double =
                    a.zip(b).map { (left, right) ->
                        (kotlin.math.abs(Color.red(left) - Color.red(right)) +
                            kotlin.math.abs(Color.green(left) - Color.green(right)) +
                            kotlin.math.abs(Color.blue(left) - Color.blue(right))) / 3.0
                    }.average()
                fun imageSamples(uri: Uri): ViewportSample {
                    device.waitForIdle(1_500)
                    val deadline = SystemClock.uptimeMillis() + 8_000
                    var previous: ViewportSample? = null
                    var stable = 0
                    var diagnostic = "viewport not found"
                    do {
                        try {
                            val node = device.findObject(By.res("comparisonPhoto:$uri"))
                            if (node != null) {
                                val bounds = Rect(node.visibleBounds)
                                val raw = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                                val sample = try {
                                    val image = if (raw.config == Bitmap.Config.HARDWARE)
                                        requireNotNull(raw.copy(Bitmap.Config.ARGB_8888, false)) else raw
                                    try {
                                        check(bounds.width() > 0 && bounds.height() > 0 &&
                                            bounds.left >= 0 && bounds.top >= 0 &&
                                            bounds.right <= image.width && bounds.bottom <= image.height)
                                        ViewportSample(bounds, (2..6).flatMap { row ->
                                            (2..6).map { col -> image.getPixel(
                                                bounds.left + bounds.width() * col / 8,
                                                bounds.top + bounds.height() * row / 8) }
                                        })
                                    } finally { if (image !== raw) image.recycle() }
                                } finally { raw.recycle() }
                                // The accessibility tree may lead the
                                // compositor. Require three independently
                                // sampled stable frames of this exact URI,
                                // without using the expected A/B pixels as
                                // the condition that ends the wait.
                                val stillVisible = device.findObject(By.res("comparisonPhoto:$uri"))
                                if (stillVisible?.visibleBounds == bounds) {
                                    val last = previous
                                    stable = if (last != null && last.bounds == bounds &&
                                        pixelDistance(last.pixels, sample.pixels) <= 0.5) stable + 1 else 1
                                    diagnostic = "bounds=$bounds stableFrames=$stable"
                                    previous = sample
                                    if (stable >= 3) return sample
                                } else {
                                    stable = 0
                                    previous = null
                                }
                            } else {
                                stable = 0
                                previous = null
                            }
                        } catch (_: StaleObjectException) {
                            stable = 0
                            previous = null
                            diagnostic = "viewport replaced"
                        }
                        SystemClock.sleep(150)
                    } while (SystemClock.uptimeMillis() < deadline)
                    throw AssertionError("No stable rendered viewport for $uri: $diagnostic")
                }
                fun viewportDistance(a: ViewportSample, b: ViewportSample): Double {
                    assertEquals("A/B must use the same actual screen viewport", a.bounds, b.bounds)
                    return pixelDistance(a.pixels, b.pixels)
                }
                fun doubleTapPhoto(uri: Uri) {
                    val bounds = photoBounds(uri)
                    val x = bounds.left + bounds.width() * .63f
                    val y = bounds.top + bounds.height() * .53f
                    repeat(2) {
                        val start = SystemClock.uptimeMillis()
                        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, y, 0)
                            event.source = InputDevice.SOURCE_TOUCHSCREEN
                            try { assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true)) }
                            finally { event.recycle() }
                        }
                        SystemClock.sleep(80)
                    }
                }

                // Compare from the result before a sorting decision, then return
                // to the same retained scan result without starting a cursor.
                val exactGroup = result.groups.single { it.kind == SimilarityKind.EXACT }
                findVisibleListNode(device, "duplicateFileList",
                    By.res("similarityCompare:${exactGroup.id}"), "Exact result Compare A/B").click()
                node("A · first photo")
                val resultA = shownPhoto(listOf(a, b), "A · first photo")
                holdReference {
                    node("B · reference 1/1")
                    assertNotEquals(resultA, shownPhoto(listOf(a, b), "B · reference 1/1"))
                    capture("similarity-compare-from-results")
                }
                node("A · first photo")
                assertEquals(resultA, shownPhoto(listOf(a, b), "A · first photo"))
                // A real Activity stop/start (without destruction) must not
                // close the inspected result or reset the A/B anchor.
                scenario.moveToState(Lifecycle.State.CREATED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                node("A · first photo")
                assertEquals(resultA, shownPhoto(listOf(a, b), "A · first photo"))
                holdReference {
                    node("B · reference 1/1")
                    assertNotEquals(resultA, shownPhoto(listOf(a, b), "B · reference 1/1"))
                }
                phase("result_comparison_resumed")
                // Byte-identical files retain the exact, transparent
                // difference oracle through Sort's exact group, not Home.
                node("Side by side").click()
                node("Hold view")
                requireNotNull(device.wait(Until.findObject(By.res("comparisonDifferences")), 10_000)).click()
                node("No visible differences")
                requireNotNull(device.wait(Until.findObject(By.res("comparisonDifferences")), 10_000)).click()
                node("Local decisions only")
                node("Hold view").click()
                node("A · first photo")
                // A local decision changes sorting eligibility, not the scanned
                // photo's identity. Its success dialog and Review handoff must
                // survive that very change, and Back restores the comparison.
                node("A · Actions").click()
                node("Choose photo decisions")
                findVisibleListNode(device, "comparisonDecisionList", By.text("Queue trash"), "Queue local trash").click()
                val queueConfirm = awaitNativeAction(device, "confirmComparisonDecision", "Confirm 1", enabled = true)
                assertTrue(device.click(queueConfirm.first, queueConfirm.second))
                node("Local decision saved")
                val savedGroupDecision = requireNotNull(dao.latestUndoEvent())
                assertEquals(resultA.toString(), savedGroupDecision.photoUri)
                assertEquals("trash", dao.pendingFor(resultA.toString())?.target)
                node("Review pending").click()
                node("Pending trash")
                device.pressBack()
                node("A · first photo")
                assertEquals(resultA, shownPhoto(listOf(a, b), "A · first photo"))
                // The exact result is still inspectable, but only one photo
                // is eligible for Sort. No source change or rescan occurred.
                clickNavigateBack(device)
                requireNotNull(device.wait(Until.findObject(By.res("duplicateFileList")), 30_000))
                findVisibleListNode(device, "duplicateFileList",
                    By.res("groupSortEligibility:${exactGroup.id}").text("At most 1 eligible in one sorting mode · need 2"), "Retained group eligibility")
                findVisibleListNode(device, "duplicateFileList",
                    By.res("similaritySort:${exactGroup.id}"), "Disabled retained Sort group")
                awaitNativeAction(device, "similaritySort:${exactGroup.id}", "Sort group", enabled = false)
                assertEquals("trash", dao.pendingFor(resultA.toString())?.target)
                findVisibleListNode(device, "duplicateFileList",
                    By.res("similarityCompare:${exactGroup.id}"), "Compare retained exact result").click()
                node("A · first photo")
                assertEquals(resultA, shownPhoto(listOf(a, b), "A · first photo"))
                assertEquals(LocalUndoResult.CURSOR_UNCHANGED,
                    dao.undoRecorded(savedGroupDecision.id, savedGroupDecision.identity))
                node("A · Actions").click()
                node("Not classified")
                node("Cancel").click()
                assertNull(dao.pendingFor(resultA.toString()))
                clickNavigateBack(device)
                requireNotNull(device.wait(Until.findObject(By.res("duplicateFileList")), 30_000))
                assertEquals(beforeExact, dao.progressFor(exactMode))
                findVisibleListNode(device, "duplicateFileList",
                    By.res("groupSortEligibility:${exactGroup.id}").text("Up to 2 eligible in one sorting mode"), "Restored group eligibility")
                findVisibleListNode(device, "duplicateFileList",
                    By.res("similaritySort:${exactGroup.id}"), "Enabled restored Sort group")
                val exactSort = awaitNativeAction(device, "similaritySort:${exactGroup.id}", "Sort group", enabled = true)
                assertTrue(device.click(exactSort.first, exactSort.second))
                requireNotNull(device.wait(Until.findObject(By.res("compareSortMode:$pairId").enabled(true)), 30_000)).click()
                requireNotNull(device.wait(Until.findObject(By.textStartsWith("Exact files · 2 remaining")), 30_000))
                enterCompare()
                val first = shownPhoto(listOf(a, b), "A · current")
                assertFalse("No extra reference selector for two photos",
                    device.hasObject(By.res("compareNextReference")))
                capture("similarity-compare-a")
                holdReference {
                    node("B · reference 1/1")
                    val second = shownPhoto(listOf(a, b), "B · reference 1/1")
                    assertNotEquals(first, second)
                    capture("similarity-compare-b")
                }
                node("A · current")
                assertEquals(first, shownPhoto(listOf(a, b), "A · current"))
                // The identical-byte fixtures make the *rendered pixels* an
                // independent oracle for shared zoom/pan, not only state.
                val fitPixels = imageSamples(first)
                doubleTapPhoto(first)
                val zoomPixels = imageSamples(first)
                assertTrue("Double tap must change the actual fitted pixels",
                    viewportDistance(fitPixels, zoomPixels) > 8.0)
                val viewport = photoBounds(first)
                assertTrue(device.swipe(viewport.centerX(), viewport.centerY(),
                    viewport.centerX() - viewport.width() / 7, viewport.centerY(), 18))
                val panPixels = imageSamples(first)
                assertTrue("Enlarged photo must actually pan",
                    viewportDistance(zoomPixels, panPixels) > 5.0)
                // Keep a distinct diagnostic frame of each side; they
                // are never counted as passing mandatory screenshot evidence.
                runCatching { capture("similarity-zoom-a-diagnostic") }
                repeat(2) { index ->
                    holdReference(cancel = index == 1) {
                        node("B · reference 1/1")
                        val reference = shownPhoto(listOf(a, b), "B · reference 1/1")
                        assertNotEquals(first, reference)
                        val referenceSample = try { imageSamples(reference) }
                        finally { runCatching { capture("similarity-zoom-b-diagnostic") } }
                        val distance = viewportDistance(panPixels, referenceSample)
                        assertTrue("B must preserve A's actual magnification and focal point (distance=$distance)",
                            distance <= 3.0)
                    }
                    node("A · current")
                    assertEquals(first, shownPhoto(listOf(a, b), "A · current"))
                    val restored = viewportDistance(panPixels, imageSamples(first))
                    assertTrue("Release/cancel must restore A without resetting the transform (distance=$restored)",
                        restored <= 3.0)
                }
                doubleTapPhoto(first)
                val reset = viewportDistance(fitPixels, imageSamples(first))
                assertTrue("Reset zoom must restore the fitted viewport (distance=$reset)", reset <= 3.0)
                // Swipes in comparison cannot classify or advance.
                assertTrue(device.swipe(device.displayWidth / 5, device.displayHeight / 2,
                    device.displayWidth * 4 / 5, device.displayHeight / 2, 20))
                assertEquals(first, shownPhoto(listOf(a, b), "A · current"))
                // System Back returns to the same group, not the Home route.
                device.pressBack()
                requireNotNull(device.wait(Until.findObject(By.textStartsWith("Exact files · 2 remaining")), 15_000))
                assertEquals(beforeExact, dao.progressFor(exactMode))
                clearSortingGroup()
                assertEquals(normalProgress, dao.progressFor(normalMode))
                returnToRetainedComparison()
                verifySimilarityResults()
                val visualCount = result.groups.count { it.kind == SimilarityKind.VISUAL }
                similarityAction("similarityCategory:VISUAL", "Visual duplicates ($visualCount)")
                val visualGroup = result.groups.first { it.kind == SimilarityKind.VISUAL &&
                    it.photos.map { p -> p.uri }.containsAll(visualUris) }
                try {
                    findVisibleListNode(device, "similarityResultsList", By.res("similaritySort:${visualGroup.id}"), "Sort visual group").click()
                    requireNotNull(device.wait(Until.findObject(By.res("compareSortMode:$pairId").enabled(true)), 30_000)).click()
                    requireNotNull(device.wait(Until.findObject(By.textStartsWith("Visual duplicates · 3 remaining")), 30_000))
                } catch (failure: Throwable) {
                    runCatching { capture("similarity-results-transition-diagnostic") }
                    throw failure
                }
                enterCompare()
                val visualA = shownPhoto(visualUris, "A · current")
                val visualAPixels = imageSamples(visualA)
                var visualB: Uri? = null
                holdReference {
                    node("B · reference 1/2")
                    visualB = shownPhoto(visualUris, "B · reference 1/2")
                    assertNotEquals(visualA, visualB)
                }
                node("A · current")
                assertEquals(visualA, shownPhoto(visualUris, "A · current"))
                requireNotNull(device.wait(Until.findObject(By.res("compareNextReference")), 8_000)).click()
                node("A · current")
                var visualC: Uri? = null
                holdReference(cancel = true) {
                    node("B · reference 2/2")
                    visualC = shownPhoto(visualUris, "B · reference 2/2")
                    capture("similarity-compare-multiple")
                }
                node("A · current")
                try {
                    assertEquals(visualUris.toSet(), setOf(visualA, visualB, visualC))
                    assertEquals("Cancel after reference cycling must restore the exact original A",
                        visualA, shownPhoto(visualUris, "A · current"))
                    val restored = viewportDistance(visualAPixels, imageSamples(visualA))
                    assertTrue("Cancel after reference cycling must restore A's actual viewport (distance=$restored)",
                        restored <= 3.0)
                } catch (failure: AssertionError) {
                    runCatching { capture("similarity-identity-diagnostic") }
                    throw failure
                }
                // Preserve the selected reference and actual zoom/focal
                // position through an explicit local action -> Review -> Back.
                doubleTapPhoto(visualA)
                val beforeReviewZoom = imageSamples(visualA)
                node("Side by side").click()
                node("Hold view")
                node("A · Actions").click()
                findVisibleListNode(device, "comparisonDecisionList", By.text("Queue trash"), "Queue local trash").click()
                val handoffConfirm = awaitNativeAction(device, "confirmComparisonDecision", "Confirm 1", enabled = true)
                assertTrue(device.click(handoffConfirm.first, handoffConfirm.second))
                node("Local decision saved")
                val handoff = requireNotNull(dao.latestUndoEvent())
                assertEquals(visualA.toString(), handoff.photoUri)
                node("Review pending").click()
                node("Pending trash")
                device.pressBack()
                node("Hold view").click()
                node("A · current")
                assertEquals(visualA, shownPhoto(visualUris, "A · current"))
                assertTrue("Review return must preserve actual zoom and focal position",
                    viewportDistance(beforeReviewZoom, imageSamples(visualA)) <= 3.0)
                holdReference {
                    node("B · reference 2/2")
                    assertEquals(visualC, shownPhoto(visualUris, "B · reference 2/2"))
                }
                assertEquals(LocalUndoResult.CURSOR_UNCHANGED,
                    dao.undoRecorded(handoff.id, handoff.identity))
                node("A · Actions").click()
                node("Not classified")
                node("Cancel").click()
                clickNavigateBack(device)
                requireNotNull(device.wait(Until.findObject(By.textStartsWith("Visual duplicates · 3 remaining")), 15_000))
                assertEquals(beforeVisual, dao.progressFor(visualMode))
                clearSortingGroup()
                assertEquals(normalProgress, dao.progressFor(normalMode))
                assertEquals(beforeKept, inputs.associate { it.uri to dao.keptFor(it.uri.toString()) })
                phase("sort_similarity_verified")
                returnToRetainedComparison()
                verifyGalleryComparison(instrumentation, scenario, device, dao, directory, inputs,
                    visualGroup, exactGroup, normalMode, exactMode, visualMode, normalProgress, beforeExact,
                    beforeVisual, ::node, ::capture, ::shownPhoto,
                    { block -> holdReference(block = block) }, ::pixelDistance, phase)
                assertEquals(beforeKept, inputs.associate { it.uri to dao.keptFor(it.uri.toString()) })
                assertEquals(beforeQueue, dao.allPending().toSet())
            }
            assertEquals(beforeQueue, dao.allPending().toSet())
        } finally {
            dao.deletePair(pair.copy(id = pairId))
            scopePrefs.edit().remove(folderPreference).commit()
        }
    }

    private suspend fun verifyGalleryComparison(
        instrumentation: android.app.Instrumentation, scenario: ActivityScenario<MainActivity>,
        device: UiDevice, dao: OrganizerDao, directory: String, inputs: List<GalleryPhoto>,
        visualGroup: SimilarityGroup, exactGroup: SimilarityGroup,
        normalMode: String, exactMode: String, visualMode: String,
        normalProgress: SortProgress?, beforeExact: SortProgress?, beforeVisual: SortProgress?,
        node: (String) -> androidx.test.uiautomator.UiObject2, capture: (String) -> Unit,
        shownPhoto: (List<Uri>, String) -> Uri, holdReference: (() -> Unit) -> Unit,
        pixelDistance: (List<Int>, List<Int>) -> Double, phase: (String) -> Unit
    ) {
        // The real Home route admits only scanned visual/similar groups.
        // Existing local classifications and Swipe-excluded sources remain
        // inspectable in independent Compare; the Sort cursor is independent.
        val a = visualGroup.photos[0].uri
        val b = visualGroup.photos[1].uri
        val referenceLabel = "B · reference 1/${visualGroup.photos.size - 1}"
        val aPhoto = inputs.single { it.uri == a }
        // The caller already closed its Compare-origin Sort visit and
        // independently verified the unchanged retained result and generation.
        backFromUnifiedCompare(device)
        node("SwipePhotoCleaner")
        phase("whole_gallery_scan_start")
        findVisibleListNode(device, "homeList", By.res("homeCompare"), "Home Compare photos").click()
        requireNotNull(device.wait(Until.findObject(By.res("galleryCompare")), 15_000))
        selectComparisonAlbum(device, aPhoto)
        startUnifiedCompare(device)
        requireNotNull(device.wait(Until.findObject(By.res("similarityCategory:VISUAL").enabled(true)), 30_000)).click()
        val pendingA = PendingDecision(a.toString(), null, "trash", aPhoto.path,
            aPhoto.volume, aPhoto.name, aPhoto.captureMs, aPhoto.modifiedMs, sourceSize = aPhoto.size, sourceGeneration = aPhoto.generation,
                sourceVersion = aPhoto.databaseVersion, sourceAddedGeneration = aPhoto.addedGeneration)
        val keptB = KeepReview(b.toString())
        val excluded = ExcludedFolder(directory)
        assertNull(dao.pendingFor(a.toString()))
        assertNull(dao.keptFor(b.toString()))
        try {
            dao.savePending(pendingA)
            dao.markKept(keptB)
            dao.addExclusion(excluded)
            node("Related photos only. Compare before choosing.")
            findVisibleListNode(device, "similarityResultsList", By.res("similarityCompare:${visualGroup.id}"), "Swipe-excluded independent group")
            capture("gallery-compare-excluded")
            assertEquals(pendingA, dao.pendingFor(a.toString()))
            assertNull(dao.keptFor(a.toString()))
            assertTrue(excluded in dao.allExclusions())
            node("Related photos only. Compare before choosing.")
            phase("whole_gallery_scan_results")
            val groupTag = "similarityCompare:${visualGroup.id}"
            findVisibleListNode(device, "similarityResultsList", By.res(groupTag), "Scoped visual group")
            assertFalse(device.hasObject(By.res("similarityCompare:${exactGroup.id}")))
            assertFalse(device.hasObject(By.res("galleryCompareGrid")))
            awaitNativeAction(device, "similaritySort:${visualGroup.id}", "Sort group", enabled = false)
            // Opening a real grouped thumbnail is read-only.
            findVisibleListNode(device, "similarityResultsList",
                By.res("similarityPreview:${visualGroup.id}:$a"), "Related photo preview").click()
            requireNotNull(device.wait(Until.findObject(By.res("galleryPhotoPreview")), 15_000))
            node(aPhoto.name)
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            requireNotNull(device.wait(Until.findObject(By.res("galleryPhotoPreview")), 30_000))
            node(aPhoto.name)
            val infoAction = awaitNativeAction(device, "galleryPreviewInfo", "Photo information", enabled = true, minTargetDp = 48)
            assertTrue(device.click(infoAction.first, infoAction.second))
            node("Photo information")
            node("Done").click()
            assertTrue(device.wait(Until.gone(By.text("Photo information")), 8_000) == true)
            clickNavigateBack(device)
            node("Related photos only. Compare before choosing.")
            findVisibleListNode(device, "similarityResultsList", By.res(groupTag), "Retained group")
            capture("gallery-compare-selection")
            findVisibleListNode(device, "similarityResultsList", By.res(groupTag), "Compare related group").click()
            node("A · first photo")
            assertEquals(a, shownPhoto(listOf(a, b), "A · first photo"))
            holdReference {
                node(referenceLabel)
                assertEquals(b, shownPhoto(listOf(a, b), referenceLabel))
                capture("gallery-compare-b")
            }
            node("A · first photo")
            assertEquals(a, shownPhoto(listOf(a, b), "A · first photo"))
            // Both related original URIs must have separate side-by-side
            // viewports with actual decoded pixels, not just labels.
            node("Side by side").click()
            node("Hold view")
            val splitDeadline = SystemClock.uptimeMillis() + 12_000
            var splitRendered = false
            do {
                try {
                    val left = device.findObject(By.res("comparisonSplit:A:$a"))?.visibleBounds
                    val right = device.findObject(By.res("comparisonSplit:B:$b"))?.visibleBounds
                    if (left != null && right != null && left.width() > 0 &&
                        kotlin.math.abs(left.width() - right.width()) <= 2 &&
                        left.right < right.left && left.top == right.top && left.bottom == right.bottom) {
                        val raw = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                        try {
                            val image = if (raw.config == Bitmap.Config.HARDWARE)
                                requireNotNull(raw.copy(Bitmap.Config.ARGB_8888, false)) else raw
                            try {
                                fun panePixels(bounds: Rect): List<Int> {
                                    val fitted = minOf(bounds.width(), bounds.height())
                                    return (-2..2).flatMap { row -> (-2..2).map { col ->
                                        image.getPixel(bounds.centerX() + fitted * col / 7,
                                            bounds.centerY() + fitted * row / 7)
                                    } }
                                }
                                val leftPixels = panePixels(left)
                                val rightPixels = panePixels(right)
                                // Same visual scene encoded separately: many distinct
                                // scene colors and matching normalized
                                // fit samples in both actual panes.
                                splitRendered = leftPixels.distinct().size >= 8 &&
                                    rightPixels.distinct().size >= 8 &&
                                    pixelDistance(leftPixels, rightPixels) <= 12.0
                            } finally { if (image !== raw) image.recycle() }
                        } finally { raw.recycle() }
                    }
                } catch (_: StaleObjectException) { splitRendered = false }
                if (!splitRendered) SystemClock.sleep(200)
            } while (!splitRendered && SystemClock.uptimeMillis() < splitDeadline)
            if (!splitRendered) runCatching { capture("gallery-compare-split-diagnostic") }
            assertTrue("Both distinct side-by-side viewports must contain the decoded related scene", splitRendered)
            phase("gallery_split_pixels_verified")
            capture("gallery-compare-split")
            // Both panes export their own accessibility actions and share the
            // same zoom state; non-touch users can inspect and reset either side.
            awaitComparisonAction(instrumentation, "comparisonSplit:A:$a", "Zoom in", perform = true)
            awaitComparisonAction(instrumentation, "comparisonSplit:B:$b", "Reset zoom", perform = true)
            awaitComparisonAction(instrumentation, "comparisonSplit:A:$a", "Zoom in")
            awaitComparisonAction(instrumentation, "comparisonSplit:B:$b", "Photo information")
            node("Hold view").click()
            node("A · first photo")
            assertEquals(a, shownPhoto(listOf(a, b), "A · first photo"))
            node("A · Actions").click()
            node("Choose photo decisions")
            node("Pending trash · pending")
            node("Unavailable · old Keep; re-review in Sort")
            val confirm = try {
                awaitNativeAction(device, "confirmComparisonDecision", "Confirm 1", enabled = true)
            } catch (failure: AssertionError) {
                runCatching { capture("comparison-confirm-diagnostic") }
                throw failure
            }
            phase("gallery_correction_ready")
            capture("gallery-compare-correction")
            assertTrue("Comparison confirm did not receive physical input", device.click(confirm.first, confirm.second))
            phase("gallery_correction_input_completed")
            node("Local decision saved")
            phase("gallery_correction_saved")
            assertNull(dao.pendingFor(a.toString()))
            assertNotNull(dao.keptFor(a.toString()))
            val correction = requireNotNull(dao.latestUndoEvent())
            assertEquals(a.toString(), correction.photoUri)
            assertEquals("keep", correction.action)
            node("Done").click()
            assertTrue("Confirmation must close before further actions",
                device.wait(Until.gone(By.text("Local decision saved")), 10_000) == true)
            assertEquals(a, shownPhoto(listOf(a, b), "A · first photo"))
            // Undo of the local correction must restore the exact
            // pending row, without modifying any provider bytes.
            assertEquals(LocalUndoResult.CURSOR_UNCHANGED,
                dao.undoRecorded(correction.id, aPhoto.decisionIdentity()))
            assertEquals(pendingA, dao.pendingFor(a.toString()))
            assertNull(dao.keptFor(a.toString()))
            assertEquals(keptB, dao.keptFor(b.toString()))
            phase("gallery_correction_undo_verified")
            // Back from A/B restores the exact scanned group without
            // exposing arbitrary choices or rescanning from the full gallery.
            assertEquals(a, shownPhoto(listOf(a, b), "A · first photo"))
            backTo(device, "Related photos only. Compare before choosing.", "gallery-compare-back-diagnostic") { capture(it) }
            findVisibleListNode(device, "similarityResultsList", By.res(groupTag), "Returned group")
            findVisibleListNode(device, "similarityResultsList", By.res(groupTag), "Reopen group").click()
            node("A · first photo")
            dao.removeExclusion(excluded)
            node("A · first photo")
            dao.addExclusion(excluded)
            node("A · first photo")
            assertEquals(a, shownPhoto(listOf(a, b), "A · first photo"))
            // Swipe rules must not invalidate an independent comparison.
            phase("gallery_recreate_start")
            scenario.recreate()
            // The retained verified A/B is a full-screen Dialog, not a
            // child of the active native root. Do not query the obscured
            // Compare root until the exact restored photo is observed.
            try {
                assertEquals("Recreation must retain the exact A/B anchor", a,
                    shownPhoto(listOf(a, b), "A · first photo"))
                phase("gallery_recreate_anchor_verified")
                backTo(device, "Related photos only. Compare before choosing.",
                    "gallery-compare-back-diagnostic", capture)
                requireNotNull(device.wait(Until.findObject(By.res("galleryCompare")), 30_000))
                findVisibleListNode(device, "similarityResultsList", By.res(groupTag), "Recreated exact group")
                assertFalse(device.hasObject(By.res("galleryCompareGrid")))
            } catch (failure: Throwable) {
                runCatching { capture("gallery-compare-back-diagnostic") }
                throw AssertionError("Recreated Compare state not verified; " +
                    nativeWindowEvidence("comparison", "galleryCompare", "similarity"), failure)
            }
            assertEquals(normalProgress, dao.progressFor(normalMode))
            assertEquals(beforeExact, dao.progressFor(exactMode))
            assertEquals(beforeVisual, dao.progressFor(visualMode))
            assertEquals(pendingA, dao.pendingFor(a.toString()))
            assertEquals(keptB, dao.keptFor(b.toString()))
            assertTrue(excluded in dao.allExclusions())
            phase("gallery_recreate_and_state_verified")
        } finally {
            dao.removePending(listOf(a.toString()))
            dao.removeKept(b.toString())
            dao.removeExclusion(excluded)
        }
    }


    private fun selectComparisonAlbum(device: UiDevice, photo: GalleryPhoto) {
        requireNotNull(device.wait(Until.findObject(By.res("galleryCompareAlbums")), 15_000)).click()
        requireNotNull(device.wait(Until.findObject(By.text("Source albums")), 15_000))
        val field = requireNotNull(device.wait(Until.findObject(By.res("sourceAlbumSearch")), 15_000))
        field.text = photo.path.trimEnd('/').substringAfterLast('/')
        requireNotNull(device.wait(Until.findObject(By.res("sourceAlbumAll")), 15_000)).click()
        val key = SortScope.folderKey(photo.volume, photo.path)
        findVisibleListNode(device, "sourceAlbumList", By.res("sourceAlbum:$key"), "Omit exact source from all").click()
        requireNotNull(device.wait(Until.findObject(By.textStartsWith("All except 1 ·")), 15_000))
        requireNotNull(device.wait(Until.findObject(By.res("applySourceAlbums").enabled(true)), 15_000)).click()
        requireNotNull(device.wait(Until.findObject(By.text("All except 1")), 15_000))
        requireNotNull(device.wait(Until.findObject(By.res("galleryCompareAlbums")), 15_000)).click()
        requireNotNull(device.wait(Until.findObject(By.textStartsWith("All except 1 ·")), 15_000))
        val reopenedField = requireNotNull(device.wait(Until.findObject(By.res("sourceAlbumSearch")), 15_000))
        reopenedField.text = photo.path.trimEnd('/').substringAfterLast('/')
        // An explicit Cancel must discard the draft, even with search active.
        findVisibleListNode(device, "sourceAlbumList", By.res("sourceAlbumNone"), "Clear album selection").click()
        requireNotNull(device.wait(Until.findObject(By.textStartsWith("No albums selected ·")), 15_000))
        requireNotNull(device.wait(Until.findObject(By.res("cancelSourceAlbums")), 15_000)).click()
        requireNotNull(device.wait(Until.findObject(By.text("All except 1")), 15_000))
        requireNotNull(device.wait(Until.findObject(By.res("galleryCompareAlbums")), 15_000)).click()
        requireNotNull(device.wait(Until.findObject(By.textStartsWith("All except 1 ·")), 15_000))
        requireNotNull(device.wait(Until.findObject(By.res("sourceAlbumSearch")), 15_000)).text =
            photo.path.trimEnd('/').substringAfterLast('/')
        // Clear all before positive selection; the same album is no longer omitted.
        findVisibleListNode(device, "sourceAlbumList", By.res("sourceAlbumNone"), "Clear album selection").click()
        requireNotNull(device.wait(Until.findObject(By.textStartsWith("No albums selected ·")), 15_000))
        findVisibleListNode(device, "sourceAlbumList", By.res("sourceAlbum:$key"), "Exact test source album").click()
        requireNotNull(device.wait(Until.findObject(By.res("applySourceAlbums").enabled(true)), 15_000)).click()
        requireNotNull(device.wait(Until.findObject(By.text("1 album")), 15_000))
    }

    private fun auditCompareLandscape() =
        InstrumentationRegistry.getArguments().getString("spc_audit_compare_landscape") == "true"

    private fun auditCompare2x() =
        InstrumentationRegistry.getArguments().getString("spc_audit_compare_2x") == "true" ||
            auditCompareLandscape()

    /** Isolate large-font modal journey from the large grouped-workflow
     * coroutine; fixture setup and cleanup remain owned by its caller. */
    /** Observe the actual large-text list owner and its persisted scroll
     * anchor; don't infer scrolling from a successful injected gesture. */
    private fun revealLargeCompareAction(
        scenario: ActivityScenario<MainActivity>, device: UiDevice, tag: String,
        capture: (String) -> Unit,
        listTag: String = "similarityResultsList", forward: Boolean = true
    ) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val deadline = SystemClock.uptimeMillis() + 40_000L
        var greatestOffset = -1
        var initialOffset: Int? = null
        fun observe(step: String): Boolean {
            var index = -1
            var offset = -1
            scenario.onActivity { activity ->
                val session = ViewModelProvider(activity)[OrganizerViewModel::class.java].compareSession
                index = session.index
                offset = session.offset
            }
            if (initialOffset == null) initialOffset = offset
            val nodes = freshNativeNodes(setOf(listTag, tag))
            val viewport = nodes[listTag]?.bounds
            val target = nodes[tag]
            val visible = viewport != null && target != null &&
                viewport.contains(target.bounds) && target.bounds.height() > 0 &&
                target.enabled && target.clickable
            android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_COMPARE_SCROLL step=$step index=$index offset=$offset " +
                "viewport=$viewport target=${target?.bounds} enabled=${target?.enabled} visible=$visible")
            if (offset > greatestOffset) {
                greatestOffset = offset
                if (offset > (initialOffset ?: 0)) capture("audit-compare-large-scroll")
            }
            return visible
        }
        fun nativeScroll(): Boolean {
            val root = freshNativeRoot(automation) ?: return false
            fun visit(node: AccessibilityNodeInfo): Boolean? {
                if (node.viewIdResourceName == listTag && node.refresh() &&
                    node.viewIdResourceName == listTag && node.isVisibleToUser) {
                    val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                    return node.actionList.any { it.id == action } && node.performAction(action)
                }
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: continue
                    try { visit(child)?.let { return it } } finally { child.recycle() }
                }
                return null
            }
            return try { visit(root) == true } finally { root.recycle() }
        }
        // A page-sized native scroll can overshoot a control in the tall
        // shared header. If its fresh rectangle is clipped, move a smaller
        // distance in the direction required by that rectangle, even when
        // opposite to the initial search direction. This is a real gesture;
        // the same full-containment and enabled/clickable checks still apply.
        fun refineClippedTarget(): Boolean {
            val nodes = freshNativeNodes(setOf(listTag, tag))
            val viewport = nodes[listTag]?.bounds ?: return false
            val target = nodes[tag] ?: return false
            val height = viewport.height()
            val bounds = target.bounds
            if (height < 16 || viewport.width() < 2 || !target.enabled ||
                !target.clickable || bounds.height() <= 0 ||
                bounds.height() > height || viewport.contains(bounds)) return false
            val overflow = when {
                bounds.bottom > viewport.bottom -> bounds.bottom - viewport.bottom
                bounds.top < viewport.top -> viewport.top - bounds.top
                else -> return false
            }
            val downList = bounds.bottom > viewport.bottom
            val distance = (overflow + height / 12).coerceIn(height / 6, height / 2)
            val x = viewport.left + minOf(10, viewport.width() / 2)
            val start = viewport.top + if (downList) height * 3 / 4 else height / 4
            val end = if (downList) start - distance else start + distance
            val injected = device.swipe(x, start, x, end, 24)
            android.util.Log.i("SPC_AUDIT_A11Y",
                "AUDIT_COMPARE_REFINE owner=$listTag tag=$tag forward=$downList " +
                    "viewport=$viewport target=$bounds distance=$distance injected=$injected")
            return true
        }
        if (observe("initial")) return
        // Use the requested search direction until a fresh target rectangle
        // provides better evidence. Keep the existing bounded search budget.
        for (i in 0 until 16) {
            if (SystemClock.uptimeMillis() >= deadline) break
            if (refineClippedTarget()) {
                SystemClock.sleep(300)
                if (observe("refine-$i")) return
                continue
            }
            val moved = nativeScroll()
            SystemClock.sleep(300)
            if (observe("native-$i-$moved")) return
            val viewport = freshNativeNodes(setOf(listTag))[listTag]?.bounds
            if (viewport != null && viewport.height() > 8) {
                // Use the actual owner's edge, not its clickable image strip.
                val x = viewport.left + minOf(10, viewport.width()/2)
                val start = if (forward) viewport.bottom - viewport.height()/8 else viewport.top + viewport.height()/8
                val end = if (forward) viewport.top + viewport.height()/8 else viewport.bottom - viewport.height()/8
                device.swipe(x, start, x, end, 24)
                SystemClock.sleep(300)
                if (observe("touch-$i")) return
            }
        }
        throw AssertionError("Exact action $tag not visible after bounded scroll forward=$forward owner=$listTag; " +
            "initial_offset=$initialOffset max_offset=$greatestOffset " +
            nativeWindowEvidence("similarityResultsList", "comparisonGroupActions", "similarityGroup"))
    }

    /** Real post-scan configuration change, not a nested artificial Box.
     * Observe keyboard input focus separately from screen-reader focus. */
    private fun verifyCompareLandscape(
        scenario: ActivityScenario<MainActivity>, device: UiDevice, groupTag: String,
        retained: ComparisonAnalysisResult?, generation: Long, capture: (String) -> Unit
    ) {
        var oldOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        scenario.onActivity { oldOrientation = it.requestedOrientation }
        fun awaitOrientation(orientation: Int, landscape: Boolean) {
            val deadline = SystemClock.uptimeMillis() + 15_000L
            var actual = 0
            do {
                scenario.onActivity { activity -> actual = activity.resources.configuration.orientation }
                if (actual == orientation && (device.displayWidth > device.displayHeight) == landscape) break
                SystemClock.sleep(150)
            } while (SystemClock.uptimeMillis() < deadline)
            assertEquals(orientation, actual)
            assertEquals(landscape, device.displayWidth > device.displayHeight)
        }
        fun safeBounds(): Rect {
            var safe: Rect? = null
            scenario.onActivity { activity ->
                val view = activity.window.decorView
                val insets = requireNotNull(view.rootWindowInsets).getInsets(
                    android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                val xy = IntArray(2)
                view.getLocationOnScreen(xy)
                val navId = activity.resources.getIdentifier("config_navBarInteractionMode", "integer", "android")
                val nav = if (navId == 0) -1 else activity.resources.getInteger(navId)
                if (InstrumentationRegistry.getArguments().getString("spc_audit_three_button") == "true") {
                    assertEquals("Actual three-button navigation resource", 0, nav)
                }
                safe = Rect(xy[0]+insets.left, xy[1]+insets.top,
                    xy[0]+view.width-insets.right, xy[1]+view.height-insets.bottom)
                assertEquals(2f, activity.resources.configuration.fontScale, .01f)
                android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_COMPARE_LANDSCAPE_WINDOW display=${device.displayWidth}x${device.displayHeight} safe=$safe nav_mode=$nav")
            }
            return requireNotNull(safe)
        }
        fun retainedResult() {
            scenario.onActivity { activity ->
                val scan = ViewModelProvider(activity)[OrganizerViewModel::class.java].compareSession.combined
                assertSame(retained, scan.result)
                assertEquals(generation, scan.attemptGeneration)
            }
        }
        fun action(tag: String, label: String, enabled: Boolean = true, click: Boolean = false,
            minTargetDp: Int? = 48) {
            val point = awaitNativeAction(device, tag, label, enabled = enabled,
                stableForMs = 300L, minTargetDp = minTargetDp)
            val bounds = requireNotNull(freshNativeNodes(setOf(tag))[tag]) { "Missing exact action $tag" }.bounds
            val safe = safeBounds()
            assertTrue("Action outside safe area: $tag $bounds vs $safe", !bounds.isEmpty && safe.contains(bounds))
            android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_COMPARE_LANDSCAPE_ACTION tag=$tag enabled=$enabled bounds=$bounds safe=$safe")
            if (click) assertTrue(device.click(point.first, point.second))
        }
        fun focusSample(stage: String): String? {
            val root = freshNativeRoot(InstrumentationRegistry.getInstrumentation().uiAutomation)
                ?: return null
            try {
                val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return null
                try {
                    val bounds = Rect().also { focused.getBoundsInScreen(it) }
                    val tag = focused.viewIdResourceName.orEmpty()
                    val actionable = (focused.isClickable || focused.isCheckable) && focused.isEnabled
                    val visible = focused.isVisibleToUser && !bounds.isEmpty && safeBounds().contains(bounds)
                    android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_COMPARE_LANDSCAPE_FOCUS stage=$stage tag=$tag role=${focused.className} " +
                        "actionable=$actionable visible=$visible bounds=$bounds")
                    return tag.takeIf { it.isNotBlank() && actionable && visible }
                } finally { focused.recycle() }
            } finally { root.recycle() }
        }
        try {
            scenario.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            awaitOrientation(android.content.res.Configuration.ORIENTATION_LANDSCAPE, true)
            requireNotNull(device.wait(Until.findObject(By.res("similarityResults")), 15_000))
            retainedResult()
            val safe = safeBounds()
            assertTrue(!safe.isEmpty)
            capture("audit-compare-landscape-initial")
            revealLargeCompareAction(scenario, device, groupTag, capture)
            capture("audit-compare-landscape-results")
            action(groupTag, "Actions", click = true)
            action("confirmComparisonDecision", "Confirm 0", enabled = false)
            action("comparisonSelectEligible", "Select eligible", click = true)
            requireNotNull(device.wait(Until.findObject(By.res("comparisonSelectedCount")
                .text("3 selected")), 15_000))
            action("confirmComparisonDecision", "Confirm 3")
            action("comparisonCancelDecision", "Cancel")
            capture("audit-compare-landscape-modal")
            // No activation or media mutation: bounded actual key traversal.
            // A missing virtual focus observation is recorded, never a PASS.
            val focusTags = linkedSetOf<String>()
            repeat(8) { i ->
                if (device.pressKeyCode(KeyEvent.KEYCODE_TAB)) {
                    device.waitForIdle()
                    focusSample("modal-tab-$i")?.let { tag ->
                        if (focusTags.add(tag) && focusTags.size == 1) capture("audit-compare-landscape-focus")
                    }
                }
            }
            if (InstrumentationRegistry.getArguments().getString("spc_audit_three_button") == "true") {
                repeat(4) { i ->
                    if (device.pressKeyCode(KeyEvent.KEYCODE_TAB, KeyEvent.META_SHIFT_ON)) {
                        device.waitForIdle()
                        focusSample("modal-reverse-tab-$i")?.let { focusTags.add(it) }
                    }
                }
            }
            action("comparisonCancelDecision", "Cancel", click = true)
            requireNotNull(device.wait(Until.findObject(By.res("similarityResults")), 15_000))
            retainedResult()
            focusSample("modal-return")
            // The scrollable header must remain reachable, not merely removed
            // to give results more space. Check each exact control owner.
            revealLargeCompareAction(scenario, device, "galleryCompareDates", capture, forward = false)
            revealLargeCompareAction(scenario, device, "galleryCompareAlbums", capture, forward = false)
            revealLargeCompareAction(scenario, device, "comparisonTools", capture, forward = false)
            capture("audit-compare-landscape-header")
            // The other active lazy branches share the same header.
            revealLargeCompareAction(scenario, device, "similarityCategory:DUPLICATE_FOLDERS", capture, forward = false)
            action("similarityCategory:DUPLICATE_FOLDERS", "Exact duplicates (2)", click = true, minTargetDp = null)
            val exactCover = exactDuplicateSets(requireNotNull(retained?.exactScan).groups).first().cover
            revealLargeCompareAction(scenario, device, "duplicateFileDetails:${exactCover.uri}", capture,
                listTag = "duplicateFileList")
            capture("audit-compare-landscape-exact-file")
            revealLargeCompareAction(scenario, device, "duplicateByFolder", capture,
                listTag = "duplicateFileList", forward = false)
            action("duplicateByFolder", "By folder", click = true, minTargetDp = null)
            revealLargeCompareAction(scenario, device, "manageDuplicateFolders", capture,
                listTag = "duplicateFolderPairs")
            action("manageDuplicateFolders", "Choose folders to keep")
            capture("audit-compare-landscape-exact-folder")
            revealLargeCompareAction(scenario, device, "duplicateByFile", capture,
                listTag = "duplicateFolderPairs", forward = false)
            action("duplicateByFile", "By file", click = true, minTargetDp = null)
            revealLargeCompareAction(scenario, device, "similarityCategory:BURST", capture,
                listTag = "duplicateFileList", forward = false)
            action("similarityCategory:BURST", "Burst shots (1)", click = true, minTargetDp = null)
            revealLargeCompareAction(scenario, device, groupTag, capture)
            retainedResult()
            android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_COMPARE_SHORT_HEADER_PASS scope=true categories=true exact_file=true exact_folder=true burst=true retained=true")
            scenario.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
            awaitOrientation(android.content.res.Configuration.ORIENTATION_PORTRAIT, false)
            requireNotNull(device.wait(Until.findObject(By.res("similarityResults")), 15_000))
            retainedResult()
            capture("audit-compare-landscape-return")
            android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_COMPARE_LANDSCAPE_OBSERVED rotation=true modal=true retained=true " +
                "focus_distinct=${focusTags.size} focus_tags=$focusTags")
        } catch (failure: Throwable) {
            runCatching { capture("audit-compare-landscape-failure") }
            throw failure
        } finally {
            scenario.onActivity { it.requestedOrientation = oldOrientation }
        }
    }

    private suspend fun verifyCompareLargeText(context: android.content.Context,
        photos: List<GalleryPhoto>, originals: Map<Uri, ByteArray>) {
        val dao = AppDatabase.get(context).dao()
        val before = dao.allPending().toSet()
        val allUris = photos.map { it.uri.toString() }.toSet()
        val sourceKeys = photos.map { SortScope.folderKey(it.volume, it.path) }.toSet()
        val burst = burstGroups(photos).single()
        assertEquals(3, burst.photos.size)
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        fun stage(name: String) {
            android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_COMPARE_2X_STAGE $name")
        }
        fun tap(tag: String, label: String, minTargetDp: Int? = null) {
            val (x,y) = awaitNativeAction(device, tag, label, enabled = true,
                timeoutMs = 30_000, stableForMs = 300, minTargetDp = minTargetDp)
            assertTrue(device.click(x,y))
        }
        fun capture(label: String) {
            device.waitForIdle()
            val dir = "/data/local/tmp/SwipePhotoCleanerM07"
            device.executeShellCommand("mkdir -p $dir")
            device.executeShellCommand("screencap -p $dir/$label.png")
            assertTrue(device.executeShellCommand("ls -l $dir/$label.png").contains("$label.png"))
        }
        fun count(n: Int) {
            requireNotNull(device.wait(Until.findObject(By.res("comparisonSelectedCount")
                .text("$n selected")), 15_000))
        }
        stage("fixture_ready")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            try {
                scenario.onActivity { assertEquals(2f, it.resources.configuration.fontScale, .01f) }
                openUnifiedCompareScope(device, sourceKeys)
                stage("scope_ready")
                startUnifiedCompare(device, requireExplicitStart = true)
                var retained: ComparisonAnalysisResult? = null
                var generation = -1L
                scenario.onActivity { activity ->
                    val session = ViewModelProvider(activity)[OrganizerViewModel::class.java].compareSession
                    val result = requireNotNull(session.combined.result)
                    assertEquals(allUris, result.snapshot.media.map { it.uri.toString() }.toSet())
                    assertEquals(ComparisonRequest.ALL, session.combinedRequest)
                    val actualBurst = result.burst.groups.single()
                    assertEquals(burst.photos.map { it.uri }.toSet(), actualBurst.photos.map { it.uri }.toSet())
                    assertEquals(burst.id, actualBurst.id)
                    retained = result
                    generation = session.combined.attemptGeneration
                }
                stage("result_ready")
                tap("similarityCategory:BURST", "Burst shots (1)")
                if (auditCompareLandscape()) {
                    verifyCompareLandscape(scenario, device, "comparisonGroupActions:${burst.id}", retained, generation, ::capture)
                    assertEquals(before, dao.allPending().toSet())
                    originals.forEach { (uri, bytes) ->
                        assertArrayEquals(bytes, requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() })
                    }
                    android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_COMPARE_LANDSCAPE_PASS rotation=true modal=true retained=true originals_unchanged=true queue_unchanged=true")
                    return@use
                }
                revealLargeCompareAction(scenario, device, "comparisonGroupActions:${burst.id}", ::capture)
                tap("comparisonGroupActions:${burst.id}", "Actions", minTargetDp = 48)
                count(0)
                awaitNativeAction(device, "confirmComparisonDecision", "Confirm 0", enabled = false)
                stage("modal_ready")
                val photo = burst.photos.first()
                val tag = "comparisonDecision:${photo.uri}"
                val label = "Select ${photo.name} · ${photo.path} · ${photo.volume}"
                val locked = PendingDecision(photo.uri.toString(), null, "trash", photo.path,
                    photo.volume, photo.name, photo.captureMs, photo.modifiedMs,
                    sourceSize = photo.size, operationState = "quarantined",
                    sourceGeneration = photo.generation, sourceVersion = photo.databaseVersion,
                    sourceAddedGeneration = photo.addedGeneration)
                assertNull(dao.pendingFor(locked.photoUri))
                try {
                    dao.savePending(locked)
                    findVisibleListNode(device, "comparisonDecisionList", By.res(tag), "Unavailable comparison checkbox")
                    assertAuditCheckbox("comparison-disabled", tag, label, false, enabled = false)
                    awaitNativeAction(device, "confirmComparisonDecision", "Confirm 0", enabled = false)
                    assertEquals(before + locked, dao.allPending().toSet())
                } finally { dao.removePendingChunk(listOf(locked.photoUri)) }
                assertEquals(before, dao.allPending().toSet())
                assertAuditCheckbox("comparison-restored", tag, label, false)
                tap("comparisonSelectEligible", "Select eligible")
                count(3)
                findVisibleListNode(device, "comparisonDecisionList", By.res(tag), "Comparison photo label")
                assertAuditCheckbox("comparison", tag, label, true, perform = true)
                count(2)
                assertAuditCheckbox("comparison", tag, label, false, perform = true)
                count(3)
                assertAuditCheckbox("comparison", tag, label, true)
                awaitNativeAction(device, "confirmComparisonDecision", "Confirm 3", enabled = true, minTargetDp = 48)
                val cancel = awaitNativeAction(device, "comparisonCancelDecision", "Cancel", enabled = true, minTargetDp = 48)
                capture("audit-compare-large-actions")
                assertTrue(device.click(cancel.first, cancel.second))
                requireNotNull(device.wait(Until.findObject(By.res("similarityResults")), 15_000))
                assertEquals(before, dao.allPending().toSet())
                originals.forEach { (uri, bytes) ->
                    assertArrayEquals(bytes, requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() })
                }
                scenario.onActivity { activity ->
                    val scan = ViewModelProvider(activity)[OrganizerViewModel::class.java].compareSession.combined
                    assertSame(retained, scan.result)
                    assertEquals(generation, scan.attemptGeneration)
                }
                android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_COMPARE_2X_PASS font=2.0 selected=3 " +
                    "exact_checkbox=true confirm_cancel=true retained=true originals_unchanged=true queue_unchanged=true")
            } catch (failure: Throwable) {
                runCatching { capture("audit-compare-large-failure") }
                throw failure
            }
        }
    }

    private fun auditCheckboxProbe() =
        InstrumentationRegistry.getArguments().getString("spc_audit_checkbox") == "true"

    private fun auditBurstProbe() =
        InstrumentationRegistry.getArguments().getString("spc_audit_burst") == "true"

    /** Poll fresh native trees for exact checkbox name/state, not speech.
     * Perform at most one accessibility click, never retry a toggle. */
    private fun assertAuditCheckbox(context: String, tag: String, label: String, checked: Boolean,
        perform: Boolean = false, enabled: Boolean = true) {
        require(!perform || enabled)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.uiAutomation
        val app = instrumentation.targetContext.packageName
        val deadline = SystemClock.uptimeMillis() + 15_000L
        var diagnostic = "No matching native node"
        do {
            var visited = 0
            var capped = false
            var matching = 0
            var candidate: AccessibilityNodeInfo? = null
            fun visit(node: AccessibilityNodeInfo) {
                if (++visited > 300) { capped = true; return }
                if (node.isVisibleToUser && node.viewIdResourceName == tag) {
                    matching++
                    if (candidate == null) candidate = AccessibilityNodeInfo.obtain(node)
                }
                for (i in 0 until node.childCount) {
                    if (capped) break
                    val child = node.getChild(i) ?: continue
                    try { visit(child) } finally { child.recycle() }
                }
            }
            val root = freshNativeRoot(automation)
            if (root != null) try {
                if (root.packageName?.toString() == app) visit(root)
            } finally { root.recycle() }
            val node = candidate
            if (node != null) try {
                val clicks = node.actionList.count { it.id == AccessibilityNodeInfo.ACTION_CLICK }
                val named = node.contentDescription?.toString() == label
                val role = node.className?.toString() == "android.widget.CheckBox"
                val bounds = Rect().also { node.getBoundsInScreen(it) }
                diagnostic = "matches=$matching capped=$capped named=$named role=$role checkable=${node.isCheckable} " +
                    "enabled=${node.isEnabled} checked=${node.isChecked} expected=$checked clicks=$clicks bounds=$bounds"
                if (!capped && matching == 1 && named && role && node.isCheckable && node.isEnabled == enabled &&
                    node.isChecked == checked && (if (enabled) clicks == 1 else clicks <= 1) && !bounds.isEmpty) {
                    if (perform) assertTrue("Single accessibility toggle: $context",
                        node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                    return
                }
            } finally { node.recycle() }
            SystemClock.sleep(100)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("G-UX-04 $context: $diagnostic")
    }

    /** One actual enabled/clickable rank button, in the same list and row
     * as the exact checkbox. A non-actionable icon cannot be the target. */
    private fun performAuditRankAction(rowTag: String, label: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.uiAutomation
        val deadline = SystemClock.uptimeMillis() + 15_000L
        var diagnostic = "No coherent native row"
        do {
            val root = freshNativeRoot(automation)
            if (root != null) {
                val rows = mutableListOf<Rect>()
                val buttons = mutableListOf<Pair<Rect, AccessibilityNodeInfo>>()
                var visited = 0
                var capped = false
                fun associated(n: AccessibilityNodeInfo, bounds: Rect): Boolean {
                    if (n.text?.toString() == label || n.contentDescription?.toString() == label) return true
                    for (i in 0 until n.childCount) {
                        val child = n.getChild(i) ?: continue
                        try {
                            val b = Rect().also { child.getBoundsInScreen(it) }
                            if (!child.isClickable && child.isVisibleToUser && !b.isEmpty &&
                                bounds.contains(b) && associated(child, bounds)) return true
                        } finally { child.recycle() }
                    }
                    return false
                }
                fun visit(n: AccessibilityNodeInfo, list: Rect?) {
                    if (++visited > 300) { capped = true; return }
                    val b = Rect().also { n.getBoundsInScreen(it) }
                    val viewport = if (n.viewIdResourceName == "exactPlanList") b else list
                    if (viewport != null && !b.isEmpty && n.isVisibleToUser &&
                        viewport.contains(b.centerX(), b.centerY())) {
                        if (n.viewIdResourceName == rowTag && n.isCheckable && n.isChecked && n.isEnabled)
                            rows += b
                        if (n.isEnabled && n.isClickable && !n.isCheckable &&
                            n.actionList.count { it.id == AccessibilityNodeInfo.ACTION_CLICK } == 1 &&
                            associated(n, b)) buttons += b to AccessibilityNodeInfo.obtain(n)
                    }
                    for (i in 0 until n.childCount) {
                        if (capped) break
                        val child = n.getChild(i) ?: continue
                        try { visit(child, viewport) } finally { child.recycle() }
                    }
                }
                try {
                    if (root.packageName?.toString() == instrumentation.targetContext.packageName)
                        visit(root, null)
                    val row = rows.singleOrNull()
                    val matches = if (row == null) emptyList() else buttons.filter { (bounds, _) ->
                        bounds.centerX() > row.centerX() &&
                            bounds.centerY() >= row.top && bounds.centerY() < row.bottom
                    }
                    diagnostic = "rows=$rows actions=${buttons.map { it.first }} matched=${matches.size} capped=$capped"
                    if (!capped && matches.size == 1) {
                        val button = matches.single().second
                        assertTrue("Independent enabled rank action $label: $diagnostic",
                            button.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                        android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_CHECKBOX_STAGE rank-action $label $diagnostic")
                        return
                    }
                } finally {
                    buttons.forEach { it.second.recycle() }
                    root.recycle()
                }
            }
            SystemClock.sleep(150)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Missing exact row action $label: $diagnostic")
    }

    private fun awaitComparisonAction(
        instrumentation: android.app.Instrumentation, tag: String, label: String, perform: Boolean = false
    ) {
        val automation = instrumentation.uiAutomation
        val deadline = SystemClock.uptimeMillis() + 10_000
        fun inspect(node: AccessibilityNodeInfo): Boolean {
            if (node.viewIdResourceName == tag && node.refresh() && node.isVisibleToUser) {
                val action = node.actionList.firstOrNull { it.label?.toString() == label }
                if (action != null) {
                    if (perform) assertTrue("Accessibility action $label on $tag", node.performAction(action.id))
                    return true
                }
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                try { if (inspect(child)) return true } finally { child.recycle() }
            }
            return false
        }
        do {
            val root = freshNativeRoot(automation)
            if (root != null) try { if (inspect(root)) return } finally { root.recycle() }
            SystemClock.sleep(150)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Missing visible accessibility action $label on $tag")
    }

}
