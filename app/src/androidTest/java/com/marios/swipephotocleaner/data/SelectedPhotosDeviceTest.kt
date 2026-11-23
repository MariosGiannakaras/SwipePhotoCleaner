package com.marios.swipephotocleaner.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.marios.swipephotocleaner.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Standalone synthetic-only Android 35 selected-photo permission scenario.
 * The CI runner must revoke READ_MEDIA_IMAGES and VISUAL_USER_SELECTED via
 * adb before this test starts. It is excluded from the default Gradle suite.
 */
@RunWith(AndroidJUnit4::class)
class SelectedPhotosDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val resolver = context.contentResolver
    private val fixtureAuthority = "com.marios.swipephotocleaner.m06fixture"
    private val fixture = Uri.parse("content://" + fixtureAuthority)

    private fun foreground(): String {
        // The native permission/photo picker replaces its entire node tree
        // during transitions. An individual UiObject2 can become stale
        // between findObjects and getText. Diagnostics must never abort the
        // actual screenshot/URI assertion.
        fun labels(selector: androidx.test.uiautomator.BySelector): List<String> =
            runCatching { device.findObjects(selector) }.getOrDefault(emptyList())
                .take(25).mapNotNull { node ->
                    runCatching { node.text?.takeIf { it.isNotBlank() } }.getOrNull()
                }
        val pkg = runCatching { device.currentPackageName }.getOrNull()
        return "package=" + pkg +
            " labels=" + labels(By.clazz("android.widget.TextView")) +
            " buttons=" + labels(By.clazz("android.widget.Button"))
    }

    private fun greenThumbnail(): Pair<Int, Int>? {
        val png = File(context.cacheDir, "m06-selected-synthetic-picker.png")
        try {
            val deadline = SystemClock.uptimeMillis() + 20_000
            while (SystemClock.uptimeMillis() < deadline) {
                if (device.takeScreenshot(png)) {
                    val bitmap = BitmapFactory.decodeFile(png.absolutePath)
                    if (bitmap != null) {
                        try {
                            fun green(x: Int, y: Int): Boolean {
                                val p = bitmap.getPixel(x, y)
                                return Color.green(p) > 140 &&
                                    Color.red(p) < 100 && Color.blue(p) < 100
                            }
                            // Native permission/photo picker may render as a
                            // low bottom sheet; scan all but system-bar edges.
                            for (y in 60 until bitmap.height - 60 step 12) {
                                for (x in bitmap.width / 20 until bitmap.width * 19 / 20 step 12) {
                                    if (x < 18 || y < 18 || x + 18 >= bitmap.width ||
                                        y + 18 >= bitmap.height) continue
                                    if (green(x, y) && green(x - 12, y) &&
                                        green(x + 12, y) && green(x, y - 12) &&
                                        green(x, y + 12)) return Pair(x, y)
                                }
                            }
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
                SystemClock.sleep(300)
            }
            // This is a disposable emulator with only test-created foreign
            // JPEGs. Record the actual native sheet, rather than guessing a
            // widget label or treating missing green pixels as a product bug.
            if (png.exists()) {
                Log.i("M06_PARTIAL", "M06_SELECTED_PICKER_PNG_BASE64_BEGIN")
                Base64.encodeToString(png.readBytes(), Base64.NO_WRAP)
                    .chunked(480).forEach { Log.i("M06_PARTIAL", "PNG_CHUNK:" + it) }
                Log.i("M06_PARTIAL", "M06_SELECTED_PICKER_PNG_BASE64_END")
            }
            Log.i("M06_PARTIAL", "M06_SELECTED_PICKER_FOREGROUND: " + foreground())
            return null
        } finally {
            png.delete()
        }
    }

    @Test fun realUserSelectedOnlyOneForeignJpegIsVisible() = runBlocking {
        assertEquals("Must start with full photo access revoked",
            PackageManager.PERMISSION_DENIED,
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES))
        assertEquals("Must start with no previous selection",
            PackageManager.PERMISSION_DENIED,
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
        assertNotNull("Separate-UID synthetic media provider not installed",
            context.packageManager.resolveContentProvider(fixtureAuthority, 0))
        val photos = mutableListOf<Uri>()
        try {
            repeat(2) {
                val result = requireNotNull(resolver.call(fixture, "create", null, null))
                photos += Uri.parse(requireNotNull(result.getString("uri")))
            }
            assertNotEquals("Fixture must create two separate photos", photos[0], photos[1])
            val catalog = MediaCatalog(context)
            assertTrue("Foreign synthetic photos visible before user selection",
                catalog.loadPhotos().none { it.uri in photos })
            ActivityScenario.launch(MainActivity::class.java).use {
                val grant = device.wait(Until.findObject(By.text("Grant photo access")), 20_000)
                assertNotNull("Denied-permission prompt missing: " + foreground(), grant)
                grant!!.click()
                // Android 35 PermissionController (Pixel 7 emulator)
                // labels its actual partial-access button "Allow limited access".
                // Do not confuse this with "Allow all": only the former opens
                // the native one-or-more-photos chooser.
                val partialButton = By.text("Allow limited access")
                assertNotNull("Android partial access action missing: " + foreground(),
                    device.wait(Until.findObject(partialButton), 15_000))
                // UI Automator can report click success while PermissionController
                // is still completing its entrance animation; the prior run
                // captured this exact three-button dialog 20 seconds later.
                // Re-find ONLY "Allow limited access" and require that exact
                // button to disappear. Never select "Allow all" as fallback.
                var pickerOpened = false
                for (attempt in 1..4) {
                    val button = device.findObject(partialButton)
                    if (button == null) {
                        pickerOpened = true
                        break
                    }
                    runCatching { button.click() }.onFailure {
                        Log.i("M06_PARTIAL", "M06_LIMITED_CLICK_RETRY attempt=" + attempt +
                            " error=" + it.javaClass.simpleName)
                    }
                    if (device.wait(Until.gone(partialButton), 4_000) == true) {
                        pickerOpened = true
                        break
                    }
                    Log.i("M06_PARTIAL", "M06_LIMITED_DIALOG_STILL_OPEN attempt=" + attempt +
                        " " + foreground())
                }
                assertTrue("Native limited-photo dialog did not transition: " +
                    foreground(), pickerOpened)
                Log.i("M06_PARTIAL", "M06_SELECTED_AFTER_LIMITED_CLICK: " + foreground())
                val green = greenThumbnail()
                assertNotNull("System selector lacks green synthetic thumbnails: " +
                    foreground(), green)
                device.click(green!!.first, green.second)
                SystemClock.sleep(400)
                if (device.currentPackageName != context.packageName) {
                    val confirmation = device.findObjects(By.clazz("android.widget.Button"))
                        .lastOrNull { btn ->
                            val label = btn.text.orEmpty().lowercase()
                            (label.contains("allow") || label.contains("add") ||
                                label.contains("done") || label.contains("confirm")) &&
                                !label.contains("all photos") && !label.contains("all access")
                        } ?: device.findObject(By.textContains("Allow"))
                          ?: device.findObject(By.textContains("Add"))
                          ?: device.findObject(By.text("Done"))
                    assertNotNull("Cannot confirm selected system image: " +
                        foreground(), confirmation)
                    confirmation!!.click()
                }
                val deadline = SystemClock.uptimeMillis() + 20_000
                var visible = emptyList<Uri>()
                while (SystemClock.uptimeMillis() < deadline) {
                    visible = catalog.loadPhotos().map { it.uri }.filter { it in photos }
                    if (visible.size == 1) break
                    SystemClock.sleep(250)
                }
                assertEquals("Native Android selection must expose precisely " +
                    "one of two foreign JPEGs; " + foreground(), 1, visible.size)
                val hidden = photos.single { it !in visible }
                assertFalse("Unselected foreign image leaked into MediaStore",
                    catalog.loadPhotos().any { it.uri == hidden })
                println("M06_REAL_SELECTED_SCOPE_PASS one of two foreign JPEGs visible")
            }
        } finally {
            device.pressHome()
            photos.forEach { photo ->
                val result = requireNotNull(resolver.call(
                    fixture, "cleanup", photo.toString(), null))
                assertEquals("Separate UID provider must clean its own fixture",
                    1, result.getInt("deleted"))
            }
        }
    }
}
