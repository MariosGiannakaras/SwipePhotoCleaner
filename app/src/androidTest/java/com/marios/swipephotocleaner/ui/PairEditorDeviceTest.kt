package com.marios.swipephotocleaner.ui

import android.view.View
import android.util.Log
import android.view.WindowInsets
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsProperties
import kotlin.math.pow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.getOrNull
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.marios.swipephotocleaner.PAIR_EDITOR_DRAFT_KEY
import com.marios.swipephotocleaner.RetainedPairEditorRoute
import com.marios.swipephotocleaner.data.FolderPair
import com.marios.swipephotocleaner.data.PendingDecision
import com.marios.swipephotocleaner.data.awaitNativeAction
import com.marios.swipephotocleaner.data.nativeWindowEvidence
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

    @Test fun temporarilyUnmountedEditorRetainsExactDraftButExplicitExitClearsIt() {
        val pair = FolderPair(42, "Pictures/A/", "Pictures/B/")
        val ready = mutableStateOf(true)
        val saving = mutableStateOf(false)
        val excludeLeft = mutableStateOf(false)
        lateinit var holder: SaveableStateHolder
        var saves = 0
        var exits = 0
        compose.setContent {
            holder = rememberSaveableStateHolder()
            OrganizerTheme(Appearance.DARK) {
                if (ready.value) RetainedPairEditorRoute(holder, pair.id, pair, { exits++ }) { resolved ->
                    PairEditorScreen(resolved, emptyList(), emptyList(),
                        if (excludeLeft.value) mapOf("Pictures/Draft/" to true) else emptyMap(),
                        onSave = { _, _, _, _, _, _ -> saves++ }, onBack = { exits++ },
                        saving = saving.value)
                } else Text("Loading saved decisions…")
            }
        }
        val leftPath = compose.onNodeWithTag("pairEditorLeftPath")
        val leftName = compose.onNodeWithTag("pairEditorLeftName")
        val leftSource = compose.onNodeWithTag("pairEditorLeftSource")
        leftPath.performScrollTo().performTextReplacement("Pictures/Draft/")
        leftName.performScrollTo().performTextReplacement("Draft name")
        // G-UX-03: the label and the passive switch visual act on one merged row.
        leftSource.performScrollTo().assertIsOff().assertIsEnabled().assertHasClickAction()
            .assertTextContains("Include as source")
        val switchNode = leftSource.fetchSemanticsNode()
        val labels = compose.onAllNodesWithText("Include as source", useUnmergedTree = true)
        val labelNodes = labels.fetchSemanticsNodes()
        val labelIndex = labelNodes.indices.minByOrNull {
            kotlin.math.abs(labelNodes[it].boundsInRoot.center.y - switchNode.boundsInRoot.center.y)
        } ?: error("Missing physical source label")
        val label = labelNodes[labelIndex]
        val associated = switchNode.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)
            ?.any { it.text == "Include as source" } == true
        val role = switchNode.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Role)
        val before = switchNode.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.ToggleableState)
        assertTrue("Source label must be merged with the actionable row", associated)
        assertEquals(androidx.compose.ui.semantics.Role.Switch, role)
        assertEquals(androidx.compose.ui.state.ToggleableState.Off, before)
        assertTrue("Label must belong to the action",
            switchNode.boundsInRoot.contains(label.boundsInRoot.center))
        labels[labelIndex].performTouchInput { click(center) }
        val after = leftSource.fetchSemanticsNode().config
            .getOrNull(androidx.compose.ui.semantics.SemanticsProperties.ToggleableState)
        leftSource.assertIsOn()
        assertEquals(androidx.compose.ui.state.ToggleableState.On, after)
        Log.i("SPC_AUDIT_A11Y", "D26_SPC09_SWITCH labelTouched=true associated=$associated role=$role labelWithinSwitch=${switchNode.boundsInRoot.contains(label.boundsInRoot.center)} before=$before after=$after bounds=${switchNode.boundsInRoot}")
        val leftVisual = compose.onNodeWithTag("pairEditorLeftSourceVisual", useUnmergedTree = true)
        leftVisual.performTouchInput { click(center) }
        leftSource.assertIsOff()
        leftVisual.performTouchInput { click(center) }
        leftSource.assertIsOn()

        val rightSource = compose.onNodeWithTag("pairEditorRightSource")
        rightSource.performScrollTo().assertIsOff().assertIsEnabled()
            .assertTextContains("Include as source")
        val rightLabels = compose.onAllNodesWithText("Include as source", useUnmergedTree = true)
        val rightNodes = rightLabels.fetchSemanticsNodes()
        val rightCenter = rightSource.fetchSemanticsNode().boundsInRoot.center
        val rightIndex = rightNodes.indices.minByOrNull {
            kotlin.math.abs(rightNodes[it].boundsInRoot.center.y - rightCenter.y)
        } ?: error("Missing right source label")
        assertTrue(rightSource.fetchSemanticsNode().boundsInRoot.contains(rightNodes[rightIndex].boundsInRoot.center))
        rightLabels[rightIndex].performTouchInput { click(center) }
        rightSource.assertIsOn()
        compose.onNodeWithTag("pairEditorRightSourceVisual", useUnmergedTree = true)
            .performTouchInput { click(center) }
        rightSource.assertIsOff()

        compose.runOnIdle { excludeLeft.value = true }
        leftSource.performScrollTo().assertIsNotEnabled().assertIsOff()
            .assertTextContains("Excluded from swipe sources")
        compose.onNodeWithTag("pairEditorLeftSourceVisual", useUnmergedTree = true)
            .performTouchInput { click(center) }
        leftSource.assertIsOff()
        compose.runOnIdle { excludeLeft.value = false; saving.value = true }
        leftSource.assertIsNotEnabled().assertIsOn()
        compose.onNodeWithTag("pairEditorLeftSourceVisual", useUnmergedTree = true)
            .performTouchInput { click(center) }
        leftSource.assertIsOn()
        compose.runOnIdle { saving.value = false }
        leftSource.assertIsEnabled().assertIsOn()
        compose.runOnIdle { assertEquals(0, saves); assertEquals(0, exits) }

        // Actual keyboard traversal, independent of the switch-label observation.
        // Do not save or change the editor draft while verifying input focus.
        leftName.performScrollTo().performClick()
        leftName.assertIsFocused().assertIsDisplayed()
        val nameBounds = leftName.fetchSemanticsNode().boundsInRoot
        leftName.performKeyInput { pressKey(Key.Tab) }
        leftPath.assertIsFocused().assertIsDisplayed()
        val pathBounds = leftPath.fetchSemanticsNode().boundsInRoot
        leftPath.performKeyInput {
            withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) }
        }
        leftName.assertIsFocused().assertIsDisplayed()
        Log.i("SPC_AUDIT_A11Y", "AUDIT_PAIR_FOCUS forward=leftName:leftPath reverse=leftPath:leftName name=$nameBounds path=$pathBounds")
        compose.runOnIdle { assertEquals(0, saves); assertEquals(0, exits) }

        compose.runOnIdle { ready.value = false }
        compose.onNodeWithText("Loading saved decisions…").assertExists()
        leftPath.assertDoesNotExist()
        compose.runOnIdle { ready.value = true }
        leftPath.performScrollTo().assertTextContains("Pictures/Draft/")
        leftName.performScrollTo().assertTextContains("Draft name")
        leftSource.performScrollTo().assertIsOn()
        compose.runOnIdle {
            assertEquals(0, saves)
            assertEquals(0, exits)
            ready.value = false
        }
        compose.onNodeWithText("Loading saved decisions…").assertExists()

        // Equivalent to confirming a leave, then opening the same saved pair.
        compose.runOnIdle {
            holder.removeState(PAIR_EDITOR_DRAFT_KEY)
            ready.value = true
        }
        leftPath.performScrollTo().assertTextContains("Pictures/A/")
        leftName.performScrollTo().assertTextContains("A")
        leftSource.performScrollTo().assertIsOff()
        compose.runOnIdle {
            assertEquals(0, saves)
            assertEquals(0, exits)
        }
    }

    /** Real compact Compose layout and actual IME observation. The Surface
     * uses the same opaque background/content role as MainActivity. Sample
     * original rendered pixels of the visible validation text, not WebP. */
    private fun auditCompactEditor() {
        val appearance = mutableStateOf(Appearance.LIGHT)
        val compact = mutableStateOf(true)
        val mixed = "Mixed Ελληνικά العربية"
        val chosen = "Pictures/Audit Ελληνικά العربية/"
        val pair = FolderPair(42, "Pictures/AuditLeft/", "Pictures/AuditRight/")
        var saves = 0
        var exits = 0
        lateinit var editorView: View
        compose.setContent {
            OrganizerTheme(appearance.value) {
                editorView = LocalView.current
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                    Box(if (compact.value) Modifier.size(320.dp, 400.dp) else Modifier.fillMaxSize()) {
                        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background,
                            contentColor = MaterialTheme.colorScheme.onBackground) {
                            PairEditorScreen(pair, listOf(chosen), emptyList(), emptyMap(),
                                onSave = { _, _, _, _, _, _ -> saves++ }, onBack = { exits++ })
                        }
                    }
                }
            }
        }
        val left = compose.onNodeWithTag("pairEditorLeftPath")
        val leftName = compose.onNodeWithTag("pairEditorLeftName")
        val right = compose.onNodeWithTag("pairEditorRightPath")
        val rightName = compose.onNodeWithTag("pairEditorRightName")
        val save = compose.onNodeWithTag("pairEditorSave")
        val validation = compose.onNodeWithTag("pairEditorValidation")
        val expected = "Use a valid relative folder path."
        fun hideIme() {
            compose.runOnIdle { editorView.windowInsetsController?.hide(WindowInsets.Type.ime()) }
            compose.waitUntil(timeoutMillis = 8_000L) {
                compose.runOnIdle {
                    editorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == false
                }
            }
            compose.waitForIdle()
        }
        fun geometry(stage: String) {
            val (shown, inset, height) = compose.runOnIdle {
                val insets = editorView.rootWindowInsets
                Triple(insets?.isVisible(WindowInsets.Type.ime()),
                    insets?.getInsets(WindowInsets.Type.ime())?.bottom, editorView.height)
            }
            val tags = listOf("pairEditorForm", "pairEditorLeftPath", "pairEditorValidation", "pairEditorSave")
            val bounds = tags.joinToString(";") { tag ->
                val node = runCatching { compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot }.getOrNull()
                "$tag=$node"
            }
            Log.i("SPC_AUDIT_A11Y", "AUDIT_COMPACT_EDITOR_GEOMETRY stage=$stage compact=${compact.value} ime=$shown inset=$inset view_height=$height $bounds")
        }
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        try {
            // Text replacement can open the real OS IME. The artificial
            // 400dp container is not the actual resized Activity window.
            // Observe the combined state, then test compact reflow with IME
            // hidden and real-window IME visibility as separate conditions.
            rightName.performScrollTo().performTextReplacement(mixed)
            hideIme()
            left.performScrollTo().assertIsDisplayed().performTextReplacement("/invalid/")
            geometry("after_invalid")
            hideIme()
            geometry("compact_hidden")
            left.performScrollTo().assertIsDisplayed()
            val error = left.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Error)
            assertEquals("Validation must be associated with the invalid field", expected, error)
            save.assertIsNotEnabled()
            validation.assertIsDisplayed().assertTextContains(expected)
            // Focus/IME check on actual full available window, still 2x.
            compose.runOnIdle { compact.value = false }
            compose.waitForIdle()
            left.performScrollTo().performTouchInput { click(center) }
            left.assertIsFocused()
            val imeShown = runCatching {
                compose.waitUntil(timeoutMillis = 5_000L) {
                    compose.runOnIdle { editorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true }
                }
            }.isSuccess
            geometry("real_window_ime")
            val focusedBounds = left.fetchSemanticsNode().boundsInRoot
            left.assertIsDisplayed()
            hideIme()
            compose.runOnIdle { compact.value = true }
            compose.waitForIdle()
            geometry("compact_restored")
        // Measure only actual fully covered glyph/background pixels of a
        // known opaque text role; antialiased edge pixels are not text colors.
        fun luminance(argb: Int): Double {
            fun linear(v: Int): Double {
                val s = v / 255.0
                return if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
            }
            return 0.2126 * linear((argb ushr 16) and 255) +
                0.7152 * linear((argb ushr 8) and 255) + 0.0722 * linear(argb and 255)
        }
        for (theme in listOf(Appearance.LIGHT, Appearance.DARK)) {
            compose.runOnIdle { appearance.value = theme }
            compose.waitForIdle()
            validation.assertIsDisplayed().assertTextContains(expected)
            val colors = if (theme == Appearance.LIGHT) OrganizerLightColors else OrganizerDarkColors
            val fg = colors.error.toArgb()
            val bg = colors.background.toArgb()
            val pixels = validation.captureToImage().toPixelMap()
            var foreground = 0
            var background = 0
            for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
                when (pixels[x, y].toArgb()) {
                    fg -> foreground++
                    bg -> background++
                }
            }
            val a = luminance(fg)
            val b = luminance(bg)
            val ratio = (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
            Log.i("SPC_AUDIT_A11Y", "AUDIT_EDITOR_CONTRAST theme=" + theme.name +
                " fg=" + fg.toUInt().toString(16) + " bg=" + bg.toUInt().toString(16) +
                " fg_pixels=" + foreground + " bg_pixels=" + background +
                " width=" + pixels.width + " height=" + pixels.height + " ratio=" + ratio)
            assertTrue("Actual opaque foreground and background samples required", foreground > 0 && background > 0)
            assertTrue("Normal validation text must meet 4.5:1 contrast", ratio >= 4.5)
        }
        hideIme()
        rightName.performScrollTo().assertIsDisplayed().assertTextContains(mixed)
        right.performScrollTo().assertIsDisplayed().assertTextContains("Pictures/AuditRight/")
        hideIme()
        compose.onNodeWithTag("pairEditorLeftPicker").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("folderPickerSearch").performTextReplacement("Audit")
        compose.onNodeWithTag("folderPickerPath:" + chosen).assertIsDisplayed().performClick()
        hideIme()
        left.performScrollTo().assertIsDisplayed().assertTextContains(chosen)
        leftName.performScrollTo().performTouchInput { click(center) }
        leftName.assertIsFocused()
        hideIme()
        leftName.performScrollTo().assertIsDisplayed()
        rightName.performScrollTo().assertIsDisplayed().assertTextContains(mixed)
        right.performScrollTo().assertTextContains("Pictures/AuditRight/")
        hideIme()
        save.assertIsDisplayed().assertIsEnabled().assertTextContains("Save pair")
        compose.runOnIdle { assertEquals(0, saves); assertEquals(0, exits) }
        Log.i("SPC_AUDIT_A11Y", "AUDIT_COMPACT_EDITOR_PASS font=2.0 width_dp=320 height_dp=400 " +
            "error_associated=true mixed_retained=true picker_return=true refocused=true ime_visible=" +
            imeShown + " focused_bounds=" + focusedBounds + " saves=0")
        } catch (failure: Throwable) {
            runCatching { geometry("failure") }
            runCatching {
                device.executeShellCommand("mkdir -p /data/local/tmp/SwipePhotoCleanerM07")
                device.executeShellCommand("screencap -p /data/local/tmp/SwipePhotoCleanerM07/audit-editor-failure.png")
            }
            throw failure
        }
    }

    /** G-UX-05 regression: separate name/path owners on both sides,
     * exact boundaries, footer precedence and no incidental Save. */
    private fun auditAliasErrorOwner() {
        val pair = FolderPair(42, "Pictures/AuditLeft/", "Pictures/AuditRight/")
        var saves = 0
        lateinit var editorView: View
        compose.setContent {
            OrganizerTheme(Appearance.LIGHT) {
                editorView = LocalView.current
                PairEditorScreen(pair, emptyList(), emptyList(), emptyMap(),
                    onSave = { _, _, _, _, _, _ -> saves++ }, onBack = {})
            }
        }
        val leftName = compose.onNodeWithTag("pairEditorLeftName")
        val leftPath = compose.onNodeWithTag("pairEditorLeftPath")
        val rightName = compose.onNodeWithTag("pairEditorRightName")
        val rightPath = compose.onNodeWithTag("pairEditorRightPath")
        val save = compose.onNodeWithTag("pairEditorSave")
        val footer = compose.onNodeWithTag("pairEditorValidation")
        val nameMessage = "Folder name must be at most 200 characters."
        val pathMessage = "Use a valid relative folder path."
        val duplicateMessage = "Choose a different folder for the right swipe."
        fun set(node: SemanticsNodeInteraction, value: String) {
            node.performScrollTo().assertIsDisplayed().performTextReplacement(value)
            compose.runOnIdle { editorView.windowInsetsController?.hide(WindowInsets.Type.ime()) }
            compose.waitUntil(8_000L) { compose.runOnIdle {
                editorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == false
            } }
            node.performScrollTo().assertIsDisplayed().assertTextContains(value)
        }
        fun error(node: SemanticsNodeInteraction, expected: String?) {
            node.performScrollTo().assertIsDisplayed()
            assertEquals(expected, node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Error))
        }
        fun disabled(message: String) {
            save.assertIsNotEnabled()
            footer.assertIsDisplayed().assertTextContains(message)
        }
        set(rightName, "Unchanged right")
        for (name in listOf(leftName, rightName)) {
            val path = if (name === leftName) leftPath else rightPath
            val original = if (name === leftName) pair.leftPath else pair.rightPath
            set(name, "A".repeat(200))
            error(name, null); error(path, null); save.assertIsEnabled()
            set(name, "A".repeat(201))
            error(name, nameMessage); error(path, null)
            path.assertTextContains(original)
            disabled(nameMessage)
            set(name, if (name === leftName) "Corrected left" else "Unchanged right")
            error(name, null); error(path, null); save.assertIsEnabled()
        }
        // Independent simultaneous errors, left alias and right path.
        set(leftName, "A".repeat(201))
        set(rightPath, "/invalid/")
        error(leftName, nameMessage); error(leftPath, null)
        error(rightPath, pathMessage); error(rightName, null)
        disabled(nameMessage)
        set(leftName, "Corrected left")
        disabled(pathMessage)
        set(rightPath, pair.leftPath)
        error(rightPath, duplicateMessage); error(rightName, null)
        disabled(duplicateMessage)
        // The name can be invalid even while the right path is duplicate.
        set(rightName, "B".repeat(201))
        error(rightName, nameMessage); error(rightPath, duplicateMessage)
        disabled(nameMessage)
        set(rightName, "Corrected right")
        disabled(duplicateMessage)
        set(rightPath, pair.rightPath)
        set(rightName, "Unchanged right")
        error(leftName, null); error(leftPath, null)
        error(rightName, null); error(rightPath, null)
        leftName.performScrollTo().assertTextContains("Corrected left")
        rightName.performScrollTo().assertTextContains("Unchanged right")
        leftPath.performScrollTo().assertTextContains(pair.leftPath)
        rightPath.performScrollTo().assertTextContains(pair.rightPath)
        save.assertIsEnabled()
        compose.runOnIdle { assertEquals(0, saves) }
        Log.i("SPC_AUDIT_A11Y", "AUDIT_ALIAS_OWNER_COMPLETE both_sides=true boundary_200_201=true " +
            "name_error=true valid_path_clear=true simultaneous=true duplicate=true corrected=true unrelated_retained=true saves=0")
    }

    @Test fun newPairCannotRemoveAnything() {
        if (InstrumentationRegistry.getArguments().getString("spc_audit_alias_owner") == "true") {
            auditAliasErrorOwner()
            return
        }
        if (InstrumentationRegistry.getArguments().getString("spc_audit_compact_editor") == "true") {
            auditCompactEditor()
            return
        }
        var saved: Pair<String, String>? = null
        var saveCalls = 0
        lateinit var editorView: View
        val compact = mutableStateOf(false)
        compose.setContent {
            OrganizerTheme(Appearance.LIGHT) {
                editorView = LocalView.current
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides
                    Density(density.density, if (compact.value) 1.5f else density.fontScale)) {
                    Box(if (compact.value) Modifier.size(320.dp, 400.dp) else Modifier) {
                        PairEditorScreen(null, listOf("Pictures/Long destination name/"), emptyList(), emptyMap(),
                            onSave = { left, right, _, _, _, _ ->
                                saveCalls++
                                saved = left to right
                            }, onBack = {})
                    }
                }
            }
        }
        compose.onAllNodesWithTag("pairEditorRemove").assertCountEquals(0)
        val left = compose.onNodeWithTag("pairEditorLeftPath")
        val right = compose.onNodeWithTag("pairEditorRightPath")
        val save = compose.onNodeWithTag("pairEditorSave")
        save.assertIsNotEnabled()
        left.performScrollTo().performTextReplacement("Pictures/One/")
        save.assertIsEnabled().assertTextContains("Save single")
        compose.onNodeWithTag("pairEditorSingleHint").assertExists()
        right.performScrollTo().performTextReplacement("/invalid/")
        save.assertIsNotEnabled()
        right.performScrollTo().performTextReplacement("Pictures/One/")
        save.assertIsNotEnabled()
        right.performScrollTo().performTextReplacement("Pictures/Two/")
        save.assertIsEnabled().assertTextContains("Save pair")
        left.performScrollTo().performTextClearance()
        save.assertIsEnabled().assertTextContains("Save single")
        // Text input can leave the actual IME/insets transitioning even
        // after the Compose semantics report an enabled Save action.
        // Use the same observed keyboard/physical-action boundary as the
        // real MainActivity editor tests. Never repeat a save input.
        compose.runOnIdle {
            assertEquals(0, saveCalls)
            assertNull(saved)
            editorView.windowInsetsController?.hide(WindowInsets.Type.ime())
        }
        compose.waitUntil(timeoutMillis = 8_000L) {
            compose.runOnIdle {
                editorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == false
            }
        }
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        save.assertIsDisplayed().assertIsEnabled().assertTextContains("Save single")
        val (saveX, saveY) = awaitNativeAction(device, "pairEditorSave", "Save single",
            enabled = true, stableForMs = 300L)
        assertTrue("Save single physical input rejected", device.click(saveX, saveY))
        device.waitForIdle()
        val postInput = nativeWindowEvidence("pairEditorSave", "pairEditorForm")
        compose.runOnIdle {
            assertEquals("One Save callback at ($saveX,$saveY); $postInput", 1, saveCalls)
            assertEquals("" to "Pictures/Two/", saved)
            saved = null
            compact.value = true
        }
        // In single-destination mode, the merged label changes but the action stays singular.
        val bothSource = compose.onNodeWithTag("pairEditorRightSource")
        bothSource.performScrollTo().assertIsOff().assertIsEnabled()
            .assertTextContains("Include subfolders as sources")
        compose.onNodeWithText("Include subfolders as sources", useUnmergedTree = true)
            .performTouchInput { click(center) }
        bothSource.assertIsOn()
        compose.onNodeWithTag("pairEditorRightSourceVisual", useUnmergedTree = true)
            .performTouchInput { click(center) }
        bothSource.assertIsOff()
        compose.onNodeWithTag("pairEditorLeftSource").performScrollTo()
            .assertIsNotEnabled().assertIsOff()
        // Real Compose layout under narrow constraints and larger text.
        // The trailing picker remains a separate reachable action, not an
        // inaccessible decoration or an implicit save.
        compose.onNodeWithTag("pairEditorLeftPicker").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("folderPickerSearch").performTextReplacement("Long destination name")
        compose.onNodeWithTag("folderPickerPath:Pictures/Long destination name/").assertIsDisplayed().performClick()
        left.performScrollTo().assertTextContains("Pictures/Long destination name/")
        right.performScrollTo().assertTextContains("Pictures/Two/")
        save.assertIsDisplayed().assertIsEnabled().assertTextContains("Save pair")
        compose.runOnIdle {
            assertNull(saved)
            assertEquals("Folder picker must not trigger another Save", 1, saveCalls)
        }
    }
}
