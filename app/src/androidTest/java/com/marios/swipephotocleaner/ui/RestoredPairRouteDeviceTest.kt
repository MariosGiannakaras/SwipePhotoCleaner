package com.marios.swipephotocleaner.ui

import android.os.Bundle
import android.os.Parcel
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.marios.swipephotocleaner.GalleryAccessGate
import com.marios.swipephotocleaner.ResolvedPairRoute
import com.marios.swipephotocleaner.COMPARE_STATE_KEY
import com.marios.swipephotocleaner.TransientCompareState
import com.marios.swipephotocleaner.core.ConsentBatch
import com.marios.swipephotocleaner.data.FolderPair
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RestoredPairRouteDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun deniedAccessActionsRemainReachableInShortLargeFontWindow() {
        val actions = mutableListOf<String>()
        val enabled = mutableStateOf(true)
        val showHome = mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                    Box(Modifier.size(320.dp, if (showHome.value) 400.dp else 240.dp)) {
                        if (showHome.value) HomeScreen(emptyList(), emptyList(), emptyList(),
                            onCreate = { actions += "new setup" }, onEdit = {}, onSort = {},
                            onReview = { _, _ -> }, onSettings = {}, onReorder = { _, done -> done(false) },
                            onReviewMoves = { actions += "review moves" })
                        else GalleryAccessGate(
                            onGrantPhoto = { actions += "photo" },
                            onGrantVideo = { actions += "video" },
                            onOpenSettings = { actions += "settings" },
                            canManagePending = enabled.value,
                            onManagePending = { actions += "pending" }
                        )
                    }
                }
            }
        }
        // Every control, including metadata-only recovery, must be scrollable
        // into the actual bounded viewport and callable without a gallery grant.
        for (label in listOf("Grant photo access", "Grant video access",
            "Open Android settings", "Manage pending and settings")) {
            compose.onNodeWithText(label).performScrollTo().assertIsDisplayed().performClick()
        }
        compose.runOnIdle {
            assertEquals(listOf("photo", "video", "settings", "pending"), actions)
            enabled.value = false
        }
        compose.onNodeWithText("Manage pending and settings").performScrollTo()
            .assertIsDisplayed().assertIsNotEnabled()
        compose.runOnIdle { showHome.value = true }
        val home = compose.onNodeWithTag("homeList")
        home.performScrollToNode(hasTestTag("homeNewPair"))
        compose.onAllNodesWithText("New setup").assertCountEquals(1)
        compose.onAllNodesWithContentDescription("New setup").assertCountEquals(0)
        compose.onNodeWithTag("homeNewPair").assertTextContains("New setup")
            .assertIsDisplayed().assertIsEnabled().performClick()
        home.performScrollToNode(hasTestTag("homePendingMoves"))
        compose.onNodeWithTag("homePendingMoves").assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(listOf("photo", "video", "settings", "pending", "new setup", "review moves"), actions)
        }
    }

    @Test fun compareRouteRetainsOnlyCurrentActivityStateAcrossRepeatedRestoration() {
        val restoration = StateRestorationTester(compose)
        val showCompare = mutableStateOf(true)
        restoration.setContent {
            TransientCompareState { holder ->
                var durableCount by rememberSaveable { mutableStateOf(0) }
                Column {
                    Button(onClick = { durableCount++ }) { Text("Root " + durableCount) }
                    if (showCompare.value) holder.SaveableStateProvider(COMPARE_STATE_KEY) {
                        var count by rememberSaveable { mutableStateOf(0) }
                        Button(onClick = { count++ }) { Text("Compare " + count) }
                    }
                }
            }
        }
        compose.onNodeWithText("Root 0").performClick()
        repeat(3) {
            compose.onNodeWithText("Compare 0").performClick()
            compose.runOnIdle { showCompare.value = false }
            compose.onAllNodesWithText("Compare 1").assertCountEquals(0)
            compose.runOnIdle { showCompare.value = true }
            compose.onNodeWithText("Compare 1").assertExists()
            // Hidden routes must not accumulate Activity restoration entries.
            compose.runOnIdle { showCompare.value = false }
            restoration.emulateSavedInstanceStateRestore()
            compose.onNodeWithText("Root 1").assertExists()
            compose.runOnIdle { showCompare.value = true }
            compose.onNodeWithText("Compare 0").assertExists()
        }
        compose.onNodeWithText("Compare 0").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Root 1").assertExists()
        compose.onNodeWithText("Compare 0").assertExists()
    }

    @Test fun maximumConsentBatchHasBoundedAndroidParcelSizeWithoutDroppingDigests() {
        val count = ConsentBatch.MAX_CONSENT_ITEMS
        val uris = ArrayList(List(count) {
            "content://media/external_primary/images/media/" + (Long.MAX_VALUE - it)
        })
        val execution = List(count) { it.toString(16).padStart(64, '0') }
        val selection = List(count) { (it + count).toString(16).padStart(64, '0') }
        fun parcelSize(bundle: Bundle): Int {
            val parcel = Parcel.obtain()
            return try { parcel.writeBundle(bundle); parcel.dataSize() } finally { parcel.recycle() }
        }
        val legacy = Bundle().apply {
            putStringArrayList("uris", uris)
            putStringArrayList("execution", ArrayList(execution))
            putStringArrayList("selection", ArrayList(selection))
        }
        val packed = Bundle().apply {
            putStringArrayList("uris", uris)
            putByteArray("execution", ConsentBatch.packFingerprints(execution))
            putByteArray("selection", ConsentBatch.packFingerprints(selection))
        }
        val oldBytes = parcelSize(legacy)
        val newBytes = parcelSize(packed)
        android.util.Log.i("SPC_CONSENT_STATE", "oldBytes=$oldBytes newBytes=$newBytes items=$count")
        assertTrue("Legacy payload $oldBytes; packed $newBytes", oldBytes - newBytes >= 350_000)
        assertTrue("Packed payload too large: $newBytes", newBytes < 450_000)
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(packed)
            parcel.setDataPosition(0)
            val restored = requireNotNull(parcel.readBundle(javaClass.classLoader))
            assertEquals(uris, restored.getStringArrayList("uris"))
            assertEquals(execution, ConsentBatch.unpackFingerprints(requireNotNull(restored.getByteArray("execution")), count))
            assertEquals(selection, ConsentBatch.unpackFingerprints(requireNotNull(restored.getByteArray("selection")), count))
        } finally { parcel.recycle() }
    }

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
        compose.onNodeWithContentDescription("Back").performClick()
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
        compose.onNodeWithContentDescription("Back").performClick()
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
