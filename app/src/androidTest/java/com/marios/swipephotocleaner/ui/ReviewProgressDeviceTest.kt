package com.marios.swipephotocleaner.ui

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
                    onFilter = { filter.value = it; filterApplies++ })
            }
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
        compose.runOnIdle {
            pending.value = (1..142).map { row(it, if (it == 1) "in_flight" else "pending") }
            selected.value = pending.value.map { it.photoUri }.toSet()
        }
        assertRunning(1143, 1143)
        compose.runOnIdle { receipt.value = receipt.value.copy(processed = 1346, verified = 1346) }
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
        compose.runOnIdle {
            assertEquals(0, calls)
            reviewPath.value = null
            reviewTrash.value = true
            pending.value = listOf(row(1, "failed", "System verification failed"))
            selected.value = setOf(pending.value.single().photoUri)
            receipt.value = receipt.value.copy(processed = 1488, verified = 1487, status = "completed")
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
        compose.onNodeWithTag("reviewFilters").performClick()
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
        }
    }
}
