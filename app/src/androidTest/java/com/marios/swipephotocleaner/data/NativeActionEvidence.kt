package com.marios.swipephotocleaner.data

import android.app.UiAutomation
import android.accessibilityservice.AccessibilityServiceInfo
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

/** Hold one interactive-window subscription for a complete popup interaction.
 * Avoid reconfiguring UiAutomation between menu observations. Restore the
 * previous flag on success or failure, without changing application state. */
internal fun <T> withNativePopupWindows(block: () -> T): T {
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    val flag = AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
    val info = automation.serviceInfo
    val added = (info.flags and flag) == 0
    if (added) {
        info.flags = info.flags or flag
        automation.serviceInfo = info
    }
    try { return block() }
    finally {
        if (added) {
            val current = automation.serviceInfo
            current.flags = current.flags and flag.inv()
            automation.serviceInfo = current
        }
    }
}

private data class NativeActionObservation(val windowId: Int, val bounds: Map<String, Rect>)

/** Read the freshly exported action itself and its associated visible label,
 * not an unrelated or separately enabled text node from the active window.
 * Optional companion actions must be present in the same actual popup
 * subtree and all have stable geometry before any input. */
internal fun awaitNativeAction(
    device: UiDevice, tag: String, label: String, enabled: Boolean,
    timeoutMs: Long = 15_000L, stableForMs: Long = 0L,
    expectedState: String? = null, minTargetDp: Int? = null,
    popupScopeTag: String? = null,
    popupCompanions: Map<String, String> = emptyMap()
): Pair<Int, Int> {
    require(popupCompanions.isEmpty() || popupScopeTag != null)
    require(tag !in popupCompanions)
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    val deadline = SystemClock.uptimeMillis() + timeoutMs
    var diagnostic = "node not found"
    var scopeSeen = false
    var inspectedWindows = 0
    var validSamples = 0
    var maxStableMs = 0L
    val rejected = linkedMapOf<String, Int>()
    fun reject(reason: String) {
        rejected[reason] = (rejected[reason] ?: 0) + 1
    }
    fun inspect(node: AccessibilityNodeInfo, inScope: Boolean = popupScopeTag == null,
        actionTag: String = tag, actionLabel: String = label): Rect? {
        val scoped = inScope || node.viewIdResourceName == popupScopeTag
        if (!inScope && scoped) scopeSeen = true
        if (scoped && node.viewIdResourceName == actionTag) {
            if (!node.refresh() || node.viewIdResourceName != actionTag) {
                diagnostic = "$actionTag virtual node replaced during refresh"
                reject("refresh")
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
                            if (child.text?.toString() == actionLabel ||
                                child.contentDescription?.toString() == actionLabel ||
                                containsAssociatedLabel(child)) return true
                        }
                    } finally { child.recycle() }
                }
                return false
            }
            val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
            val minPixels = minTargetDp?.let { (it * density).toInt() - 1 } ?: 0
            val hasLabel = node.text?.toString() == actionLabel ||
                node.contentDescription?.toString() == actionLabel || containsAssociatedLabel(node)
            val width = device.displayWidth
            val height = device.displayHeight
            val failures = buildList {
                if (!hasLabel) add("label")
                if (node.isEnabled != enabled) add("enabled")
                if (expectedState != null && node.stateDescription?.toString() != expectedState) add("state")
                if (bounds.width() < minPixels || bounds.height() < minPixels) add("target-size")
                if (enabled && !node.isClickable) add("clickable")
                if (!node.isVisibleToUser) add("visible")
                if (bounds.isEmpty || bounds.left < 0 || bounds.top < 0 ||
                    bounds.right > width || bounds.bottom > height) add("display-bounds")
            }
            diagnostic = "tag=$actionTag, text=${node.text}, desc=${node.contentDescription}, " +
                "enabled=${node.isEnabled}, clickable=${node.isClickable}, state=${node.stateDescription}, " +
                "visible=${node.isVisibleToUser}, bounds=$bounds, display=${width}x$height, " +
                "density=$density, requiredPx=$minPixels, rejected=$failures; children=$children"
            if (failures.isEmpty()) return bounds
            failures.forEach(::reject)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try { inspect(child, scoped, actionTag, actionLabel)?.let { return it } }
            finally { child.recycle() }
        }
        return null
    }
    val targetPackage = InstrumentationRegistry.getInstrumentation().targetContext.packageName
    fun inspectRoot(root: AccessibilityNodeInfo): NativeActionObservation? {
        if (popupScopeTag != null && root.packageName?.toString() != targetPackage) return null
        if (popupCompanions.isEmpty()) return inspect(root)?.let {
            NativeActionObservation(if (popupScopeTag == null) 0 else root.windowId, mapOf(tag to it))
        }
        // All menu witnesses belong to one refreshed scope node in one
        // actual application window, not three independently found labels.
        fun inspectPopup(node: AccessibilityNodeInfo): Map<String, Rect>? {
            if (node.viewIdResourceName == popupScopeTag) {
                scopeSeen = true
                if (!node.refresh() || node.viewIdResourceName != popupScopeTag) {
                    reject("scope-refresh")
                    return null
                }
                val result = linkedMapOf<String, Rect>()
                for ((action, text) in popupCompanions + (tag to label)) {
                    val bounds = inspect(node, true, action, text)
                    if (bounds == null) {
                        reject("missing:$action")
                        return null
                    }
                    result[action] = bounds
                }
                if (result.values.toSet().size != result.size) {
                    reject("shared-action-bounds")
                    return null
                }
                return result
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                try { inspectPopup(child)?.let { return it } } finally { child.recycle() }
            }
            return null
        }
        return inspectPopup(root)?.let { NativeActionObservation(root.windowId, it) }
    }
    // A Compose popup can be in a separate application window rather than
    // rootInActiveWindow. Search those real roots only for an explicitly
    // requested popup scope; the same exact action/label/geometry gates apply.
    val windowFlag = AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
    val info = if (popupScopeTag != null) automation.serviceInfo else null
    val addedWindowFlag = info != null && (info.flags and windowFlag) == 0
    if (addedWindowFlag && info != null) {
        info.flags = info.flags or windowFlag
        automation.serviceInfo = info
    }
    try {
        var previous: NativeActionObservation? = null
        var stableSince = 0L
        do {
            val root = freshNativeRoot(automation)
            var observed = if (root != null) try { inspectRoot(root) }
                finally { root.recycle() } else null
            if (observed == null && popupScopeTag != null) {
                val windows = automation.windows
                inspectedWindows = windows.size
                try {
                    for (window in windows) {
                        val popupRoot = window.root ?: continue
                        try {
                            if (popupRoot.refresh()) observed = inspectRoot(popupRoot)
                            if (observed != null) break
                        } finally { popupRoot.recycle() }
                    }
                } finally { windows.forEach { it.recycle() } }
            }
            val now = SystemClock.uptimeMillis()
            if (observed != null) {
                validSamples++
                if (observed != previous) {
                    previous = observed
                    stableSince = now
                }
                maxStableMs = maxOf(maxStableMs, now - stableSince)
                if (now - stableSince >= stableForMs) {
                    val bounds = observed.bounds.getValue(tag)
                    return bounds.centerX() to bounds.centerY()
                }
            } else {
                reject("no-coherent-sample")
                previous = null
            }
            SystemClock.sleep(150)
        } while (SystemClock.uptimeMillis() < deadline)
        val popupEvidence = if (popupScopeTag == null) "" else
            "popupScope=$popupScopeTag observed=$scopeSeen windows=$inspectedWindows; "
        throw AssertionError("Expected actual $tag with label $label enabled=$enabled; $diagnostic; " +
            "validSamples=$validSamples maxStableMs=$maxStableMs rejectedCounts=$rejected; " +
            popupEvidence + nativeWindowEvidence(tag, popupScopeTag ?: if (tag.startsWith("review")) "review" else tag))
    } finally {
        if (addedWindowFlag) {
            val current = automation.serviceInfo
            current.flags = current.flags and windowFlag.inv()
            automation.serviceInfo = current
        }
    }
}

/** Verify the actual icon action, not the former visual text or Android Back. */
internal fun clickNavigateBack(device: UiDevice) {
    val (x, y) = awaitNativeAction(device, "navigateBack", "Back", enabled = true, stableForMs = 300L, minTargetDp = 48)
    org.junit.Assert.assertTrue("Back icon did not receive physical input", device.click(x, y))
}
