package com.marios.swipephotocleaner.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.marios.swipephotocleaner.data.FolderPair
import com.marios.swipephotocleaner.data.PendingDecision
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PairEditorDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun removalWarnsAboutSavedPendingDestinationsAndRequiresConfirmation() {
        val pair = FolderPair(42, "Pictures/A/", "Pictures/B/")
        val item = PendingDecision("synthetic:1", pair.leftPath, "folder", "DCIM/Camera/",
            "external_primary", "a.jpg", null, null)
        var removed: Triple<FolderPair, Int, Int>? = null
        compose.setContent {
            OrganizerTheme(Appearance.DARK) {
                PairEditorScreen(pair, emptyList(), emptyList(), emptyMap(),
                    onSave = { _, _, _, _, _, _ -> fail("Removal is not Save") },
                    onBack = {}, pending = listOf(item), aliases = mapOf("pictures/a/" to "Shared A"),
                    onRemove = { saved, left, right -> removed = Triple(saved, left, right) })
            }
        }
        compose.onNodeWithTag("pairEditorRemove").performScrollTo().performClick()
        compose.onNodeWithText("Remove pair?").assertExists()
        compose.onNodeWithText("Shared A · 1 pending", substring = true).assertExists()
        compose.onNodeWithText("All pending photos stay queued.", substring = true).assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertNull(removed) }
        compose.onNodeWithTag("pairEditorRemove").performScrollTo().performClick()
        compose.onNodeWithTag("confirmRemovePair").performClick()
        compose.runOnIdle { assertEquals(Triple(pair, 1, 0), removed) }
    }

    @Test fun newPairCannotRemoveAnything() {
        compose.setContent {
            OrganizerTheme(Appearance.LIGHT) {
                PairEditorScreen(null, emptyList(), emptyList(), emptyMap(),
                    onSave = { _, _, _, _, _, _ -> }, onBack = {})
            }
        }
        compose.onAllNodesWithTag("pairEditorRemove").assertCountEquals(0)
    }
}
