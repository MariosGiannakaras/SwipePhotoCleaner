package com.marios.swipephotocleaner.ui

import android.content.ContentUris
import android.net.Uri
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.marios.swipephotocleaner.data.GalleryPhoto
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Frame-clock regression for the actual production swipe component. This test
 * uses deliberately unresolvable synthetic URIs: it verifies card lifetime and
 * destination-overlay timing, not thumbnail loading or real media operations.
 * The existing MediaStoreDeviceTest covers actual media, drag and durable Undo.
 */
@RunWith(AndroidJUnit4::class)
class SwipeReleaseDeviceTest {
    @get:Rule val compose = createComposeRule()

    private fun photo(id: Long) = GalleryPhoto(
        id, ContentUris.withAppendedId(Uri.parse("content://invalid.swipe.fixture/images"), id),
        "external_primary", "Pictures/Synthetic/", "fixture-$id.jpg", id, id, 0L
    )

    @Test fun acceptedSwipeRetainsOverlayUntilReleaseEndsIncludingLastPhoto() {
        val first = photo(1)
        val second = photo(2)
        val current = mutableStateOf<GalleryPhoto?>(first)
        val next = mutableStateOf<GalleryPhoto?>(second)
        var accepted = 0
        fun accept(): Boolean {
            accepted++
            current.value = next.value
            next.value = null
            return true
        }
        compose.setContent {
            MaterialTheme {
                SwipePhoto(
                    photo = current.value,
                    nextPhoto = next.value,
                    leftName = "Left destination",
                    rightName = "Right destination",
                    onLeft = { accept() },
                    onRight = { accept() },
                    onNext = {},
                    onPrevious = {},
                    modifier = Modifier.fillMaxSize().testTag("release-deck"),
                    emptyContent = {
                        Text("No photos to sort", Modifier.align(Alignment.Center), color = Color.White)
                    }
                )
            }
        }
        compose.waitForIdle()
        fun release(right: Boolean, label: String, emptyAfter: Boolean) {
            compose.mainClock.autoAdvance = false
            try {
                compose.onNodeWithTag("release-deck").performTouchInput {
                    val from = Offset(width * (if (right) 0.2f else 0.8f), height * 0.52f)
                    val to = Offset(width * (if (right) 0.8f else 0.2f), height * 0.52f)
                    swipe(from, to, durationMillis = 200)
                }
                // Advance only a few animation frames, not the 220 ms exit.
                compose.mainClock.advanceTimeBy(48)
                compose.onNodeWithText(label).assertExists()
                compose.mainClock.advanceTimeBy(400)
                compose.onAllNodesWithText(label).assertCountEquals(0)
                compose.onAllNodesWithText("No photos to sort")
                    .assertCountEquals(if (emptyAfter) 1 else 0)
            } finally {
                compose.mainClock.autoAdvance = true
            }
            compose.waitForIdle()
        }
        release(right = true, label = "Right destination", emptyAfter = false)
        compose.runOnIdle { assertEquals(1, accepted) }
        release(right = false, label = "Left destination", emptyAfter = true)
        compose.runOnIdle {
            assertEquals(2, accepted)
            current.value = first
        }
        compose.waitForIdle()
        release(right = true, label = "Right destination", emptyAfter = true)
        compose.runOnIdle { assertEquals(3, accepted) }
    }
}
