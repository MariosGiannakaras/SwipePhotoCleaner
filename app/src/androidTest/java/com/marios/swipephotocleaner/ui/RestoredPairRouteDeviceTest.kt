package com.marios.swipephotocleaner.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.marios.swipephotocleaner.ResolvedPairRoute
import com.marios.swipephotocleaner.data.FolderPair
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RestoredPairRouteDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun restoredPairRouteWaitsForMatchingRoomRowRatherThanMountingNullMode() {
        val requested = mutableStateOf(42L)
        val loaded = mutableStateOf<FolderPair?>(null)
        val authoritative = mutableStateOf(false)
        var backCount = 0
        compose.setContent {
            MaterialTheme {
                ResolvedPairRoute(requested.value, loaded.value, { backCount++ }, authoritative.value) { pair ->
                    Text(if (pair == null) "Null mode" else "Pair " + pair.id)
                }
            }
        }

        compose.onNodeWithText("Loading folder pair…").assertExists()
        compose.onAllNodesWithText("Null mode").assertCountEquals(0)
        compose.onNodeWithText("Back").performClick()
        compose.runOnIdle {
            assertEquals(1, backCount)
            loaded.value = FolderPair(43, "Pictures/OtherLeft/", "Pictures/OtherRight/")
        }
        compose.onNodeWithText("Loading folder pair…").assertExists()
        compose.onAllNodesWithText("Null mode").assertCountEquals(0)
        compose.onAllNodesWithText("Pair 43").assertCountEquals(0)

        compose.runOnIdle {
            loaded.value = FolderPair(42, "Pictures/Left/", "Pictures/Right/")
        }
        compose.onNodeWithText("Pair 42").assertExists()
        compose.onAllNodesWithText("Loading folder pair…").assertCountEquals(0)
        compose.onAllNodesWithText("Null mode").assertCountEquals(0)

        // A deleted configuration in an already loaded Room snapshot is
        // not an indefinite loading state and must not mount a null Sort mode.
        compose.runOnIdle {
            loaded.value = null
            authoritative.value = true
        }
        compose.onNodeWithText("This folder pair no longer exists.").assertExists()
        compose.onAllNodesWithText("Null mode").assertCountEquals(0)
        compose.onNodeWithText("Back").performClick()
        compose.runOnIdle { assertEquals(2, backCount) }

        compose.runOnIdle {
            requested.value = -1L
            loaded.value = null
        }
        compose.onNodeWithText("Null mode").assertExists()
        compose.onAllNodesWithText("Loading folder pair…").assertCountEquals(0)
        compose.onAllNodesWithText("Pair 42").assertCountEquals(0)
    }
}
