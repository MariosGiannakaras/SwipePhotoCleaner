package com.marios.swipephotocleaner.ui

import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.marios.swipephotocleaner.data.freshNativeRoot
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.marios.swipephotocleaner.data.BatchReceipt
import com.marios.swipephotocleaner.data.PendingDecision
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real Compose presentation with deliberately reordered receipt/queue emissions.
 * No provider mutations: the real consent/operation tests cover the journal. */
@RunWith(AndroidJUnit4::class)
class ReviewProgressDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun runningReceiptSuppressesTransientGridAndRestoresActualPartialResult() {
        fun row(id: Int, state: String = "pending", error: String? = null) =
            PendingDecision("content://media/external_primary/images/media/$id", null,
                "trash", "Pictures/Test/", "external_primary", "fixture-$id.jpg",
                null, null, sourceSize = 100L, operationState = state, errorMessage = error)
        val pending = mutableStateOf((1..345).map { row(it) })
        val receipt = mutableStateOf(BatchReceipt(batchId = "synthetic-progress", isTrash = true,
            total = 1488, processed = 1143, verified = 1143))
        val selected = mutableStateOf(pending.value.map { it.photoUri }.toSet())
        var calls = 0
        val filter = mutableStateOf(ReviewFilter())
        val reviewPath = mutableStateOf<String?>(null)
        val reviewTrash = mutableStateOf(true)
        var filterApplies = 0
        val stopRequested = mutableStateOf(false)
        val stopCalls = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                ReviewScreen(path = reviewPath.value, isTrash = reviewTrash.value, pending = pending.value,
                    photos = emptyList(), selectionMode = true, selected = selected.value,
                    initialScroll = 0, initialScrollOffset = 0,
                    onToggleMode = { calls++ }, onToggle = { calls++ }, onSelectAll = { calls++ },
                    onSetSelection = { calls++ }, onPreview = { _, _, _ -> calls++ },
                    onChangeDestination = { _, _ -> calls++ }, onRemove = { calls++ },
                    onExecute = { calls++ }, onBack = {}, busy = receipt.value.status == "running",
                    batchReceipt = receipt.value, canExecute = { !reviewTrash.value }, filter = filter.value,
                    runningReceiptMatchesQueue = reviewReceiptMatchesQueue(receipt.value.isTrash, null,
                        reviewTrash.value, reviewPath.value, filter.value.target, filter.value.destination),
                    onFilter = { filter.value = it; filterApplies++ },
                    canStopMove = receipt.value.status == "running" && !receipt.value.isTrash,
                    moveStopRequested = stopRequested.value,
                    onStopMove = { id -> stopCalls += id; stopRequested.value = true })
            }
        }
        // Native accessibility observations, not a TalkBack speech oracle.
        // Observe a bounded event window without replacing the global listener
        // or changing enabled accessibility services. Keep only synthetic counts.
        val observations = mutableListOf<String>()
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val appPackage = InstrumentationRegistry.getInstrumentation().targetContext.packageName
        fun observeStatus(step: String, label: String, change: () -> Unit) {
            var events = 0
            var contentChanges = 0
            var explicitAnnouncements = 0
            var labelEvents = 0
            var liveSourceEvents = 0
            var sourceUnavailable = 0
            var capped = false
            compose.waitForIdle()
            try {
                automation.executeAndWaitForEvent(Runnable { change() }, { event ->
                    if (event.packageName?.toString() == appPackage) {
                        events++
                        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) contentChanges++
                        if (event.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT) explicitAnnouncements++
                        var related = event.text.any { it?.toString() == label } ||
                            event.contentDescription?.toString() == label
                        val source = runCatching { event.source }.getOrNull()
                        if (source == null) sourceUnavailable++ else try {
                            related = related || source.text?.toString() == label ||
                                source.contentDescription?.toString() == label
                            if (related && source.liveRegion != View.ACCESSIBILITY_LIVE_REGION_NONE)
                                liveSourceEvents++
                        } finally { source.recycle() }
                        if (related) labelEvents++
                    }
                    capped = events >= 128
                    capped
                }, 1800L).recycle()
            } catch (_: java.util.concurrent.TimeoutException) {
                // A fixed observation window expiring is expected. Zero events
                // is evidence to interpret, never a successful announcement.
            }
            compose.waitForIdle()
            compose.onNodeWithText(label).assertExists()
            val root = freshNativeRoot(automation)
            var visited = 0
            var matches = 0
            var directLive = 0
            var ancestorLive = 0
            fun visit(node: AccessibilityNodeInfo, inherited: Boolean) {
                if (visited++ >= 300) return
                val live = node.liveRegion != View.ACCESSIBILITY_LIVE_REGION_NONE
                if (node.isVisibleToUser && (node.text?.toString() == label ||
                        node.contentDescription?.toString() == label)) {
                    matches++
                    if (live) directLive++
                    if (inherited) ancestorLive++
                }
                for (i in 0 until node.childCount) {
                    if (visited >= 300) break
                    val child = node.getChild(i) ?: continue
                    try { visit(child, inherited || live) } finally { child.recycle() }
                }
            }
            val rootPresent = root?.packageName?.toString() == appPackage
            if (root != null) try {
                if (rootPresent) visit(root, false)
            } finally { root.recycle() }
            observations += "$step:$rootPresent:$matches:$directLive:$ancestorLive:$events:" +
                "$contentChanges:$explicitAnnouncements:$labelEvents:$liveSourceEvents:$sourceUnavailable:$capped"
        }

        compose.onNodeWithTag("reviewBatchProgress").assertExists()
        val bounds = compose.onNodeWithTag("reviewBatchProgress").fetchSemanticsNode().boundsInRoot
        fun assertRunning(checked: Int, verified: Int) {
            compose.onNodeWithText("$checked of 1488 checked · $verified verified").assertExists()
            compose.onNodeWithText("${1488 - checked} remaining to check").assertExists()
            compose.onNodeWithTag("reviewGrid").assertDoesNotExist()
            compose.onNodeWithTag("reviewBlockedSelection").assertDoesNotExist()
            compose.onNodeWithTag("reviewExecute:trash").assertDoesNotExist()
            compose.onAllNodesWithText("Unavailable").assertCountEquals(0)
            compose.onAllNodesWithText("1 needs attention").assertCountEquals(0)
            assertEquals(bounds, compose.onNodeWithTag("reviewBatchProgress").fetchSemanticsNode().boundsInRoot)
        }
        assertRunning(1143, 1143)
        compose.onNodeWithTag("reviewMoveStop").assertDoesNotExist()
        compose.onNodeWithText("Android's approved trash request cannot be recalled here. Verification continues.").assertExists()
        compose.runOnIdle {
            pending.value = (1..142).map { row(it, if (it == 1) "in_flight" else "pending") }
            selected.value = pending.value.map { it.photoUri }.toSet()
        }
        assertRunning(1143, 1143)
        observeStatus("progress", "90%") {
            compose.runOnIdle { receipt.value = receipt.value.copy(processed = 1346, verified = 1346) }
        }
        assertRunning(1346, 1346)
        compose.onNodeWithText("90%").assertExists()
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val dir = "/data/local/tmp/SwipePhotoCleanerM07"
        device.executeShellCommand("mkdir -p $dir")
        device.executeShellCommand("screencap -p $dir/review-batch-progress.png")
        // Another destination stays visible, but cannot execute concurrently.
        compose.runOnIdle {
            reviewPath.value = "Pictures/Other/"
            reviewTrash.value = false
            pending.value = listOf(row(999).copy(target = "folder", destinationPath = "Pictures/Other/"))
            selected.value = setOf(pending.value.single().photoUri)
        }
        compose.onNodeWithTag("reviewBatchProgress").assertDoesNotExist()
        compose.onNodeWithTag("reviewGrid").assertExists()
        compose.onNodeWithText("Other operation · Verifying system trash").assertExists()
        compose.onNodeWithText("1346/1488 checked · 1346 verified").assertExists()
        compose.onNodeWithText("1 selected").assertExists()
        compose.onNodeWithTag("reviewExecute:move").assertIsNotEnabled()
        compose.waitForIdle()
        device.executeShellCommand("screencap -p $dir/review-other-batch-progress.png")
        observeStatus("partial", "Last operation needs review") {
            compose.runOnIdle {
                assertEquals(0, calls)
                reviewPath.value = null
                reviewTrash.value = true
                pending.value = listOf(row(1, "failed", "System verification failed"))
                selected.value = setOf(pending.value.single().photoUri)
                receipt.value = receipt.value.copy(processed = 1488, verified = 1487, status = "completed")
            }
        }
        compose.onNodeWithTag("reviewBatchProgress").assertDoesNotExist()
        compose.onNodeWithTag("reviewGrid").assertExists()
        compose.onNodeWithText("Last operation needs review").assertExists()
        compose.onNodeWithText("1 needs attention").assertExists()
        compose.onNodeWithText("Needs review").assertExists()
        compose.onNodeWithTag("reviewBlockedSelection").assertExists()
        compose.runOnIdle { assertEquals(0, calls) }

        // The compact filter sections are disclosure only. Neither selecting
        // a draft option nor cancelling may apply or change the selection.
        if (InstrumentationRegistry.getArguments().getString("spc_audit_status_control") == "true") {
            // Positive control for the same event transport: opening an actual
            // Compose dialog. Missing events do not prove absent announcements.
            val info = automation.serviceInfo
            var received = false
            var eventType = 0
            try {
                val event = automation.executeAndWaitForEvent(Runnable {
                    compose.onNodeWithTag("reviewFilters").performClick()
                }, { it.packageName?.toString() == appPackage }, 1800L)
                try { received = true; eventType = event.eventType } finally { event.recycle() }
            } catch (_: java.util.concurrent.TimeoutException) { }
            compose.waitForIdle()
            android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_STATUS_CONTROL received=$received type=$eventType " +
                "eventMask=${info.eventTypes} flags=${info.flags}")
        } else compose.onNodeWithTag("reviewFilters").performClick()
        compose.onNodeWithTag("reviewFilterOption:Media:photo").assertDoesNotExist()
        compose.onNodeWithTag("reviewFilterSection:Media").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("reviewFilterOption:Media:photo").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(ReviewFilter(), filter.value)
            assertEquals(0, filterApplies)
            assertEquals(setOf(pending.value.single().photoUri), selected.value)
        }
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithTag("reviewFilters").performClick()
        compose.onNodeWithTag("reviewFilterSection:Media").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("reviewFilterOption:Media:photo").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("reviewFilterSection:Media").performScrollTo().performClick()
        compose.onNodeWithTag("reviewFilterOption:Media:photo").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("reviewApplyFilters").performClick()
        compose.runOnIdle {
            assertEquals(ReviewFilter(media = "photo"), filter.value)
            assertEquals(1, filterApplies)
        }
        compose.onNodeWithTag("reviewFilters").performClick()
        compose.onNodeWithText("Reset filters").performClick()
        compose.onNodeWithTag("reviewApplyFilters").performClick()
        compose.runOnIdle {
            assertEquals(ReviewFilter(), filter.value)
            assertEquals(2, filterApplies)
            assertEquals(0, calls)
        }

        // A terminal partial batch may expose many actionable errors. Keep
        // every explanation accessible without composing the entire history.
        compose.runOnIdle {
            pending.value = (1..1488).map { row(it, "failed", "Verification failed for fixture $it") }
            selected.value = emptySet()
        }
        compose.onNodeWithText("1488 need attention").assertExists()
        compose.onNodeWithText("Details").performClick()
        compose.onNodeWithText("Pending operation details").assertExists()
        compose.onNodeWithText("Verification failed for fixture 1").assertExists()
        compose.onNodeWithText("Verification failed for fixture 1488").assertDoesNotExist()
        compose.onNodeWithTag("reviewErrorList").performScrollToIndex(1487)
        compose.onNodeWithText("Verification failed for fixture 1488").assertExists()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithTag("reviewErrorList").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1488, pending.value.size)
            assertEquals(0, calls)
            assertEquals(emptyList<String>(), stopCalls)
            reviewTrash.value = false
            reviewPath.value = null
            pending.value = (1..3).map { id ->
                row(id, if (id == 1) "failed" else "pending",
                    if (id == 1) "Move not verified" else null)
                    .copy(target = "folder", destinationPath = "Pictures/Other/")
            }
            selected.value = emptySet()
            receipt.value = BatchReceipt(batchId = "synthetic-stop", isTrash = false,
                total = 4, processed = 2, verified = 1)
        }
        // Synthetic presentation/callback evidence, not physical-provider Stop.
        compose.onNodeWithTag("reviewMoveStop").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(listOf("synthetic-stop"), stopCalls)
            assertEquals(3, pending.value.size)
        }
        compose.onNodeWithTag("reviewMoveStop").assertIsNotEnabled()
        compose.onNodeWithText("Stopping after current item…").assertExists()
        compose.waitForIdle()
        device.executeShellCommand("screencap -p $dir/review-move-stopping.png")
        observeStatus("stopped", "Last move stopped") {
            compose.runOnIdle {
                receipt.value = receipt.value.copy(status = "stopped")
                stopRequested.value = false
            }
        }
        compose.onNodeWithTag("reviewMoveStop").assertDoesNotExist()
        compose.onNodeWithTag("reviewGrid").assertExists()
        compose.onNodeWithText("Last move stopped").assertExists()
        compose.onNodeWithText("1 of 4 verified · 1 checked, not verified · 2 not started").assertExists()
        compose.runOnIdle {
            assertEquals(3, pending.value.size)
            assertEquals(listOf("synthetic-stop"), stopCalls)
            assertEquals(0, calls)
        }
        compose.waitForIdle()
        device.executeShellCommand("screencap -p $dir/review-move-stopped.png")
        observeStatus("interrupted", "Last operation interrupted") {
            compose.runOnIdle { receipt.value = receipt.value.copy(status = "interrupted") }
        }
        observeStatus("completed", "Last operation completed") {
            compose.runOnIdle {
                pending.value = emptyList()
                receipt.value = receipt.value.copy(status = "completed", processed = 4, verified = 4)
            }
        }
        compose.runOnIdle {
            assertEquals(0, calls)
            assertEquals(listOf("synthetic-stop"), stopCalls)
        }
        assertEquals(5, observations.size)
        android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_BATCH_STATUS_OBSERVED " +
            "fields=step:root:matches:directLive:ancestorLive:events:content:announcements:label:liveSource:noSource:capped " +
            "observations=${observations.joinToString(",")}")
    }
}
