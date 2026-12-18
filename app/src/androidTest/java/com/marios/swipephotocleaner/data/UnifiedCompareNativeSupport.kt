package com.marios.swipephotocleaner.data

import android.view.KeyEvent
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import com.marios.swipephotocleaner.core.SortScope

/** Ordinary Swipe retains natural burst/group review, never a scan entry. */
internal fun assertOrdinarySwipeHasNoComparisonSearch(device: UiDevice) {
    assertTrue(device.wait(Until.hasObject(By.desc("Close sorting")), 15_000L) == true)
    assertFalse(device.hasObject(By.res("sortSimilarPhotos")))
    assertFalse(device.hasObject(By.text("Find similar")))
}

/** Close a known Sort visit exactly once and observe its declared origin.
 * A transient absence of Compare is not evidence that Home is active. */
internal fun closeSortingAndAwaitRoot(device: UiDevice, expectedRoot: String) {
    require(expectedRoot == "homeList" || expectedRoot == "galleryCompare")
    val close = requireNotNull(device.wait(
        Until.findObject(By.desc("Close sorting").enabled(true)), 30_000L)) {
        "Missing Close sorting; " + nativeWindowEvidence("sortPhotoStage", "galleryCompare", "homeList")
    }
    val bounds = close.visibleBounds
    assertTrue("Close sorting must have visible bounds", !bounds.isEmpty)
    assertTrue("Close sorting must receive one physical input", device.click(bounds.centerX(), bounds.centerY()))
    if (device.wait(Until.hasObject(By.res(expectedRoot)), 30_000L) != true) {
        throw AssertionError("Closing Sort must reach $expectedRoot; " +
            nativeWindowEvidence("sortPhotoStage", "galleryCompare", "homeList"))
    }
}

/** Real Home and album picker input; no ViewModel injection of a scan result. */
internal fun openUnifiedCompareScope(device: UiDevice, folders: Set<String>,
    afterPickerOpened: () -> Unit = {}) {
    require(folders.isNotEmpty())
    findVisibleListNode(device, "homeList", By.res("homeCompare"), "Home Compare").click()
    requireNotNull(device.wait(Until.findObject(By.res("galleryCompareAlbums").enabled(true)), 30_000)).click()
    requireNotNull(device.wait(Until.findObject(By.text("Source albums")), 30_000))
    afterPickerOpened()
    requireNotNull(device.wait(Until.findObject(By.res("sourceAlbumSearch")), 15_000))
    findVisibleListNode(device, "sourceAlbumList", By.res("sourceAlbumNone"), "Clear album selection").click()
    for (key in folders.sorted()) {
        // The folder key is URL-safe Base64, not a path. Decode the
        // canonical identity for the search; the exact key still owns the row.
        val (_, path) = requireNotNull(SortScope.decodeFolderKey(key)) { "Invalid comparison source identity" }
        requireNotNull(device.wait(Until.findObject(By.res("sourceAlbumSearch")), 15_000)).text =
            path.trimEnd('/').substringAfterLast('/')
        findVisibleListNode(device, "sourceAlbumList", By.res("sourceAlbum:$key"), "Exact comparison source").click()
    }
    requireNotNull(device.wait(Until.findObject(By.res("applySourceAlbums").enabled(true)), 30_000)).click()
    requireNotNull(device.wait(Until.findObject(By.text(if (folders.size == 1) "1 album" else "${folders.size} albums")), 30_000))
}

internal fun startUnifiedCompare(device: UiDevice, requireExplicitStart: Boolean = false) {
    // Re-entering results never starts a new scan. If the previous exact
    // input was invalidated, a fresh explicit action is required. An idle
    // prior attempt uses the shared Rescan menu (including after repair).
    requireNotNull(device.wait(Until.findObject(By.res("galleryCompare")), 30_000))
    val deadline = android.os.SystemClock.uptimeMillis() + 60_000L
    do {
        if (!requireExplicitStart && device.hasObject(By.res("similarityResults"))) return
        val start = device.findObject(By.res("galleryCompareStart").enabled(true))
        if (start != null) {
            start.click()
            assertTrue(device.wait(Until.hasObject(By.res("similarityResults")), 60_000L) == true)
            return
        }
        if (device.hasObject(By.text("Rescan to update matches.")) &&
            device.hasObject(By.res("comparisonRescan").enabled(true))) {
            withNativePopupWindows {
                val (x, y) = awaitNativeAction(device, "comparisonRescan", "Rescan", enabled = true, stableForMs = 300)
                assertTrue(device.click(x, y))
                val (mx, my) = awaitNativeAction(device, "comparisonRescan:reuse", "Rescan",
                    enabled = true, stableForMs = 300, minTargetDp = 48, popupScopeTag = "comparisonRescan:menu")
                assertTrue(device.click(mx, my))
            }
            assertTrue(device.wait(Until.hasObject(By.res("similarityResults")), 60_000L) == true)
            return
        }
        android.os.SystemClock.sleep(100)
    } while (android.os.SystemClock.uptimeMillis() < deadline)
    error("Unified Compare did not expose a settled result or explicit start")
}


/** Deliver one system Back to the actual Compare root, not to an exiting
 * duplicate-decision dialog or a stale virtual node. Observe a coherent,
 * active native root before input; the caller independently asserts Home. */
internal fun backFromUnifiedCompare(device: UiDevice) {
    val tags = setOf("galleryCompare", "navigateBack")
    val deadline = android.os.SystemClock.uptimeMillis() + 15_000L
    var previous = emptyMap<String, NativeNodeSnapshot>()
    var stableSince = 0L
    do {
        val current = freshNativeNodes(tags)
        val root = current["galleryCompare"]
        val back = current["navigateBack"]
        val ready = root != null && back != null && back.enabled && back.clickable &&
            back.description == "Back" && root.bounds.contains(back.bounds)
        val now = android.os.SystemClock.uptimeMillis()
        if (ready) {
            if (current != previous) stableSince = now
            if (current == previous && now - stableSince >= 500L) {
                // pressBack() also waits for an accessibility content-change event;
                // its false result does not distinguish injection from event timeout.
                // Send the same physical key once, then independently verify Home.
                if (!device.pressKeyCode(KeyEvent.KEYCODE_BACK)) {
                    throw AssertionError("System Back injection failed; " +
                        nativeWindowEvidence("galleryCompare", "navigateBack", "homeList", "exactDuplicatePlan"))
                }
                if (device.wait(Until.hasObject(By.res("homeList")), 15_000L) != true) {
                    throw AssertionError("Single system Back did not reach Home; " +
                        nativeWindowEvidence("galleryCompare", "navigateBack", "homeList", "exactDuplicatePlan"))
                }
                return
            }
            previous = current
        } else previous = emptyMap()
        android.os.SystemClock.sleep(150)
    } while (android.os.SystemClock.uptimeMillis() < deadline)
    error("Compare root did not settle before Back; " + nativeWindowEvidence("galleryCompare", "navigateBack", "exactDuplicatePlan", "similarity"))
}
