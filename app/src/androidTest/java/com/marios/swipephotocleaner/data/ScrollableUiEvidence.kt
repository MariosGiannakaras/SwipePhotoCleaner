package com.marios.swipephotocleaner.data

import android.graphics.Rect
import android.os.Build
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
                    // In the editor, a centered gesture crosses editable text
                    // fields and can be consumed by text selection. Use the
                    // scroll container's own leading padding instead.
                    val x = if (listTag == "pairEditorForm")
                        bounds.left + minOf(8, bounds.width() / 2) else bounds.centerX()
                    device.swipe(x, if (down) bottom else top,
                        x, if (down) top else bottom, 16)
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

/** Observe exact native tag identities from one refreshed accessibility tree.
 * Compose can replace virtual nodes between separate UiObject2 queries. Keep
 * only visible refreshed snapshots; ambiguous duplicate tags are not evidence.
 * Android exposes checkbox-style selection through checked, not selected. */
internal data class NativeNodeSnapshot(
    val bounds: Rect,
    val description: String?,
    val text: String?,
    val stateDescription: String?,
    val enabled: Boolean,
    val clickable: Boolean,
    val checkable: Boolean,
    val checked: Boolean,
    val selected: Boolean
) {
    val active: Boolean get() = if (checkable) checked else selected
}

internal fun freshNativeNodes(tags: Set<String>): Map<String, NativeNodeSnapshot> {
    val root = freshNativeRoot(InstrumentationRegistry.getInstrumentation().uiAutomation)
        ?: return emptyMap()
    val found = mutableMapOf<String, NativeNodeSnapshot>()
    val duplicates = mutableSetOf<String>()
    fun visit(node: AccessibilityNodeInfo) {
        val tag = node.viewIdResourceName
        if (tag != null && tag in tags) {
            if (!node.refresh() || node.viewIdResourceName != tag) return
            val bounds = Rect().also { node.getBoundsInScreen(it) }
            if (node.isVisibleToUser && !bounds.isEmpty) {
                val checked = if (Build.VERSION.SDK_INT >= 36)
                    node.checked == AccessibilityNodeInfo.CHECKED_STATE_TRUE else node.isChecked
                val snapshot = NativeNodeSnapshot(bounds, node.contentDescription?.toString(),
                    node.text?.toString(), node.stateDescription?.toString(), node.isEnabled, node.isClickable,
                    node.isCheckable, checked, node.isSelected)
                if (found.put(tag, snapshot) != null) duplicates.add(tag)
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try { visit(child) } finally { child.recycle() }
        }
    }
    try { visit(root) } finally { root.recycle() }
    duplicates.forEach { found.remove(it) }
    return found
}
