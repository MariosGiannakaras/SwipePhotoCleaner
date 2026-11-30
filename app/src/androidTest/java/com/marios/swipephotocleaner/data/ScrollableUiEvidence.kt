package com.marios.swipephotocleaner.data

import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until

/** Find a genuinely visible child, including below the LazyColumn fold.
 * UiObject2.scroll() may return false for a partial scroll while Compose publishes
 * new semantics, so a false return must not terminate the search. Use bounded
 * real touch gestures in the current viewport in both directions instead. */
internal fun findVisibleListNode(
    device: UiDevice,
    listTag: String,
    selector: BySelector,
    label: String,
    diagnostics: () -> String = { "foreground=${device.currentPackageName}" }
): UiObject2 {
    requireNotNull(device.wait(Until.findObject(By.res(listTag)), 15_000)) {
        "List missing: $listTag; ${diagnostics()}"
    }
    fun visible(): UiObject2? = try {
        val node = device.findObject(selector)
        val viewport = device.findObject(By.res(listTag))?.visibleBounds
        val bounds = node?.visibleBounds
        if (node != null && viewport != null && bounds != null &&
            bounds.width() > 0 && bounds.height() > 0 &&
            viewport.contains(bounds.centerX(), bounds.centerY())) node else null
    } catch (_: StaleObjectException) { null }

    visible()?.let { return it }
    // Search below the current viewport first, then above. Re-read bounds
    // for each gesture because asynchronous content may change the list size.
    for (down in listOf(true, false)) {
        repeat(12) {
            try {
                val bounds = device.findObject(By.res(listTag))?.visibleBounds
                if (bounds != null && bounds.height() > 0) {
                    val top = bounds.top + bounds.height() / 5
                    val bottom = bounds.bottom - bounds.height() / 5
                    device.swipe(bounds.centerX(), if (down) bottom else top,
                        bounds.centerX(), if (down) top else bottom, 16)
                }
            } catch (_: StaleObjectException) { /* Retry with fresh bounds. */ }
            SystemClock.sleep(300)
            visible()?.let { return it }
        }
    }
    // If physical scrolling did not expose the exact child, use the native
    // scroll action of the *current tagged list* as an accessibility fallback.
    // This also covers a Home viewport relaid out during an asynchronous scan,
    // rather than retrying a stale coordinate or assuming an offscreen label.
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    fun scrollCurrentList(down: Boolean): Boolean {
        val action = if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        fun findAndScroll(node: AccessibilityNodeInfo): Boolean {
            if (node.viewIdResourceName == listTag && node.refresh() &&
                node.viewIdResourceName == listTag && node.isVisibleToUser &&
                node.actionList.any { it.id == action }) return node.performAction(action)
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                try { if (findAndScroll(child)) return true }
                finally { child.recycle() }
            }
            return false
        }
        val root = automation.rootInActiveWindow ?: return false
        return try { findAndScroll(root) } finally { root.recycle() }
    }
    for (down in listOf(true, false)) {
        repeat(8) {
            // False can mean a partial scroll or a transient tree replacement.
            scrollCurrentList(down)
            SystemClock.sleep(350)
            visible()?.let { return it }
        }
    }
    device.wait(Until.findObject(selector), 5_000)
    return requireNotNull(visible()) {
        "List item missing or clipped: $label ($listTag); ${diagnostics()}"
    }
}
