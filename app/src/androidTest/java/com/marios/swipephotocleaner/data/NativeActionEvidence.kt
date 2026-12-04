package com.marios.swipephotocleaner.data

import android.app.UiAutomation
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice

/** A refreshed root alone can still have cached descendants after Compose
 * replaces a subtree. Clear the Android client cache before observing a new
 * native snapshot, never change the app state or replay an interaction. */
internal fun freshNativeRoot(automation: UiAutomation): AccessibilityNodeInfo? {
    if (Build.VERSION.SDK_INT >= 34) automation.clearCache()
    val root = automation.rootInActiveWindow ?: return null
    if (!root.refresh()) {
        root.recycle()
        return null
    }
    return root
}

/** Bounded diagnostic only: record all relevant IDs, states and bounds from
 * a newly fetched tree, including alternatives when the expected tag is absent. */
internal fun nativeWindowEvidence(vararg prefixes: String): String =
    runCatching { nativeWindowEvidenceImpl(prefixes) }.getOrElse {
        "native diagnostic unavailable: ${it.javaClass.simpleName}"
    }

private fun nativeWindowEvidenceImpl(prefixes: Array<out String>): String {
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    val root = freshNativeRoot(automation) ?: return "no active refreshed root"
    val matching = mutableListOf<String>()
    var visited = 0
    fun visit(node: AccessibilityNodeInfo) {
        if (visited >= 300) return
        visited++
        val id = node.viewIdResourceName.orEmpty()
        if (matching.size < 18 && prefixes.any { id.startsWith(it) } && id.isNotEmpty()) {
            val bounds = Rect().also { node.getBoundsInScreen(it) }
            matching.add("id=$id, state=${node.stateDescription}, enabled=${node.isEnabled}, " +
                "visible=${node.isVisibleToUser}, bounds=$bounds")
        }
        for (i in 0 until node.childCount) {
            if (visited >= 300) break
            val child = node.getChild(i) ?: continue
            try { visit(child) } finally { child.recycle() }
        }
    }
    return try {
        visit(root)
        "package=${root.packageName}, visited=$visited, tags=$matching"
    } finally { root.recycle() }
}

/** Read the freshly exported action itself and its associated visible label,
 * not an unrelated or separately enabled text node from the active window. */
internal fun awaitNativeAction(
    device: UiDevice, tag: String, label: String, enabled: Boolean,
    timeoutMs: Long = 15_000L, stableForMs: Long = 0L,
    expectedState: String? = null, minTargetDp: Int? = null
): Pair<Int, Int> {
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    val deadline = SystemClock.uptimeMillis() + timeoutMs
    var diagnostic = "node not found"
    fun inspect(node: AccessibilityNodeInfo): Rect? {
        if (node.viewIdResourceName == tag) {
            if (!node.refresh() || node.viewIdResourceName != tag) {
                diagnostic = "Action virtual node replaced during refresh"
                return null
            }
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            val children = mutableListOf<String>()
            // Compose exports the unmerged native tree for accessibility:
            // an action's visible Text (or a synthetic description node) can
            // be a child, rather than a property of its tagged parent.
            // Never search the window for an unrelated matching label.
            fun containsAssociatedLabel(current: AccessibilityNodeInfo): Boolean {
                for (i in 0 until current.childCount) {
                    val child = current.getChild(i) ?: continue
                    try {
                        if (!child.refresh()) continue
                        val childBounds = Rect()
                        child.getBoundsInScreen(childBounds)
                        if (children.size < 12) children.add(
                            "id=${child.viewIdResourceName}, text=${child.text}, " +
                                "desc=${child.contentDescription}, bounds=$childBounds, " +
                                "clickable=${child.isClickable}, visible=${child.isVisibleToUser}"
                        )
                        // A separate actionable control cannot supply this
                        // button's name. Require actual visible descendant
                        // geometry inside the exact tagged button's bounds.
                        if (!child.isClickable && child.isVisibleToUser &&
                            !childBounds.isEmpty && bounds.contains(childBounds)) {
                            if (child.text?.toString() == label ||
                                child.contentDescription?.toString() == label ||
                                containsAssociatedLabel(child)) return true
                        }
                    } finally { child.recycle() }
                }
                return false
            }
            val minPixels = minTargetDp?.let {
                (it * InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density).toInt() - 1
            } ?: 0
            val hasLabel = node.text?.toString() == label ||
                node.contentDescription?.toString() == label || containsAssociatedLabel(node)
            diagnostic = "text=${node.text}, desc=${node.contentDescription}, " +
                "enabled=${node.isEnabled}, clickable=${node.isClickable}, state=${node.stateDescription}, " +
                "visible=${node.isVisibleToUser}, bounds=$bounds; children=$children"
            if (hasLabel && node.isEnabled == enabled &&
                (expectedState == null || node.stateDescription?.toString() == expectedState) &&
                bounds.width() >= minPixels && bounds.height() >= minPixels &&
                (!enabled || node.isClickable) && node.isVisibleToUser &&
                !bounds.isEmpty && bounds.left >= 0 && bounds.top >= 0 &&
                bounds.right <= device.displayWidth && bounds.bottom <= device.displayHeight) {
                return bounds
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try { inspect(child)?.let { return it } }
            finally { child.recycle() }
        }
        return null
    }
    var previous: Rect? = null
    var stableSince = 0L
    do {
        val root = freshNativeRoot(automation)
        val bounds = if (root != null) try { inspect(root) }
            finally { root.recycle() } else null
        val now = SystemClock.uptimeMillis()
        if (bounds != null) {
            if (bounds != previous) {
                previous = bounds
                stableSince = now
            }
            if (now - stableSince >= stableForMs) return bounds.centerX() to bounds.centerY()
        } else {
            previous = null
        }
        SystemClock.sleep(150)
    } while (SystemClock.uptimeMillis() < deadline)
    throw AssertionError("Expected actual $tag with label $label enabled=$enabled; $diagnostic; " +
        nativeWindowEvidence(tag, if (tag.startsWith("review")) "review" else tag))
}

/** Verify the actual icon action, not the former visual text or Android Back. */
internal fun clickNavigateBack(device: UiDevice) {
    val (x, y) = awaitNativeAction(device, "navigateBack", "Back", enabled = true, stableForMs = 300L, minTargetDp = 48)
    org.junit.Assert.assertTrue("Back icon did not receive physical input", device.click(x, y))
}
