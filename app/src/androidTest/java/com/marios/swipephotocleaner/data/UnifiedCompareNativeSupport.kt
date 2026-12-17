package com.marios.swipephotocleaner.data

import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertTrue
import com.marios.swipephotocleaner.core.SortScope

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
    // input was invalidated, a fresh explicit action is required.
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
        android.os.SystemClock.sleep(100)
    } while (android.os.SystemClock.uptimeMillis() < deadline)
    error("Unified Compare did not expose a settled result or explicit start")
}
