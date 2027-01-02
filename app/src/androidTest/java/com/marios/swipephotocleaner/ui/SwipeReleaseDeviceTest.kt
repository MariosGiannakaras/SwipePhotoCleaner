package com.marios.swipephotocleaner.ui

import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.assertTrue
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.longClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.marios.swipephotocleaner.data.GalleryPhoto
import com.marios.swipephotocleaner.data.MediaCatalog
import com.marios.swipephotocleaner.data.decisionIdentity
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import com.marios.swipephotocleaner.data.PendingDecision
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Frame-clock regression for the actual production swipe component. This test
 * uses disposable test-owned MediaStore images for card lifetime and
 * destination-overlay timing. Unreadable URIs are covered separately.
 * The existing MediaStoreDeviceTest covers durable decisions and Undo.
 */
@RunWith(AndroidJUnit4::class)
class SwipeReleaseDeviceTest {
    @get:Rule val compose = createComposeRule()

    private val ownedFixtures = mutableListOf<Uri>()

    @After fun removeOwnedFixtures() {
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        ownedFixtures.forEach { runCatching { resolver.delete(it, null, null) } }
    }

    private fun decodedFixture(name: String, shade: Int, imageWidth: Int = 320, imageHeight: Int = 560, patterned: Boolean = false): GalleryPhoto {
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        val path = "Pictures/SwipePhotoCleanerIdentity/"
        val uri = requireNotNull(resolver.insert(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, path)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        ))
        ownedFixtures += uri
        val bitmap = Bitmap.createBitmap(imageWidth, imageHeight, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(shade)
            if (patterned) {
                val canvas = android.graphics.Canvas(bitmap)
                val paint = android.graphics.Paint().apply { color = android.graphics.Color.BLACK }
                for (y in 0 until imageHeight step 24) for (x in 0 until imageWidth step 24) {
                    if ((x / 24 + y / 24) % 2 == 0)
                        canvas.drawRect(x.toFloat(), y.toFloat(), (x + 24).toFloat(),
                            (y + 24).toFloat(), paint)
                }
            }
            resolver.openOutputStream(uri, "w")!!.use {
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it))
            }
        } finally {
            bitmap.recycle()
        }
        check(resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, null, null) == 1)
        return runBlocking {
            MediaCatalog(InstrumentationRegistry.getInstrumentation().targetContext).loadPhotos()
                .single { it.uri == uri }
        }
    }

    private fun waitForDecoded(count: Int) {
        compose.waitUntil(timeoutMillis = 12_000) {
            compose.onAllNodesWithContentDescription("Photo").fetchSemanticsNodes().size == count
        }
    }

    private fun photo(id: Long) = GalleryPhoto(
        id, ContentUris.withAppendedId(Uri.parse("content://invalid.swipe.fixture/images"), id),
        "external_primary", "Pictures/Synthetic/", "fixture-$id.jpg", id, id, 0L
    )

    /** Measure actual rendered white glyphs against their local backing.
     * Sample only the exact tagged label's raster; distinguish opaque backing
     * plateaus from antialiasing and the underlying image. */
    private fun auditPhotoChoiceContrast() {
        val fixtures = listOf(
            "white" to decodedFixture("audit-contrast-white.jpg", android.graphics.Color.WHITE),
            "black" to decodedFixture("audit-contrast-black.jpg", android.graphics.Color.BLACK),
            "yellow" to decodedFixture("audit-contrast-yellow.jpg", android.graphics.Color.YELLOW),
            "pattern" to decodedFixture("audit-contrast-pattern.jpg", android.graphics.Color.WHITE, patterned = true)
        )
        val current = mutableStateOf(fixtures.first().second)
        val label = mutableStateOf("Destination")
        val appearance = mutableStateOf(Appearance.LIGHT)
        val pairMode = mutableStateOf(false)
        var attempted = 0
        compose.setContent {
            OrganizerTheme(appearance.value) {
                SwipePhoto(photo = current.value, nextPhoto = null,
                    leftName = label.value, rightName = label.value,
                    onLeft = { attempted++; false }, onRight = { attempted++; false },
                    onNext = { attempted++; false }, onPrevious = { attempted++; false },
                    keepTrashMode = !pairMode.value,
                    modifier = Modifier.fillMaxSize().testTag("audit-contrast-deck"))
            }
        }
        val deck = compose.onNodeWithTag("audit-contrast-deck")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val directory = "/data/local/tmp/SwipePhotoCleanerM07"
        device.executeShellCommand("mkdir -p $directory")
        fun digest(photo: GalleryPhoto): String {
            val resolver = instrumentation.targetContext.contentResolver
            val md = java.security.MessageDigest.getInstance("SHA-256")
            requireNotNull(resolver.openInputStream(photo.uri)).use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (count > 0) md.update(buffer, 0, count)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        }
        val hashes = fixtures.associate { it.second.uri to digest(it.second) }
        fun lum(c: Color): Double {
            fun linear(v: Float): Double {
                val n = v.toDouble().coerceIn(0.0, 1.0)
                return if (n <= 0.04045) n / 12.92 else Math.pow((n + .055) / 1.055, 2.4)
            }
            return .2126 * linear(c.red) + .7152 * linear(c.green) + .0722 * linear(c.blue)
        }
        fun channelSpread(c: Color) = maxOf(c.red,c.green,c.blue) - minOf(c.red,c.green,c.blue)
        var cases = 0
        for (theme in listOf(Appearance.LIGHT, Appearance.DARK)) {
            compose.runOnIdle { appearance.value = theme }
            for ((shade, photo) in fixtures) for (pair in listOf(false, true)) {
                val name = if (pair) "Destination" else "Keep"
                for (right in listOf(false,true)) for (fraction in listOf(.19f,.34f)) {
                    val title = if (pair) name else if (right) "Keep" else "Trash"
                    compose.runOnIdle {
                        current.value = photo; label.value = title; pairMode.value = pair
                    }
                    waitForDecoded(1)
                    val choice = compose.onNodeWithTag("sortChoice:${photo.uri}")
                    choice.assertDoesNotExist()
                    deck.performTouchInput {
                        val x = width * if (right) .35f else .65f
                        val y = height * .52f
                        down(Offset(x,y))
                        moveTo(Offset(x + width * fraction * if (right) 1f else -1f,y), delayMillis = 180)
                    }
                    try {
                        compose.waitForIdle()
                        compose.onNodeWithText(title).assertExists()
                        val pixels = choice.captureToImage().toPixelMap()
                        assertTrue("Actual label bounds", pixels.width > 20 && pixels.height > 8)
                        val ratios = mutableListOf<Double>()
                        var bright = 0
                        var backing = 0
                        // Interior near-white glyph candidates must have
                        // neighboring flat dark backing on BOTH sides of one
                        // axis. Use the brightest of those plateau samples,
                        // not the darkest shadow pixel anywhere nearby.
                        fun plateau(x: Int, y: Int): Double? {
                            if (x < 1 || y < 1 || x >= pixels.width-1 || y >= pixels.height-1) return null
                            val c = pixels[x,y]
                            if (channelSpread(c) > .09f || lum(c) > .16 || lum(c) < .003) return null
                            val value = lum(c)
                            if (listOf(pixels[x-1,y], pixels[x+1,y], pixels[x,y-1], pixels[x,y+1])
                                    .any { kotlin.math.abs(lum(it)-value) > .008 }) return null
                            return value
                        }
                        val radius = (pixels.height / 3).coerceIn(5,24)
                        for (y in 1 until pixels.height-1) for (x in 1 until pixels.width-1) {
                            val fg = pixels[x,y]
                            val value = lum(fg)
                            if (plateau(x,y) != null) backing++
                            if (value < .72 || channelSpread(fg) > .12f) continue
                            bright++
                            fun side(dx:Int,dy:Int): Double? {
                                for (i in 1..radius) plateau(x+dx*i,y+dy*i)?.let { return it }
                                return null
                            }
                            val left = side(-1,0); val rightBg = side(1,0)
                            val above = side(0,-1); val below = side(0,1)
                            val adjacent = mutableListOf<Double>()
                            if (left != null && rightBg != null) { adjacent += left; adjacent += rightBg }
                            if (above != null && below != null) { adjacent += above; adjacent += below }
                            if (adjacent.isNotEmpty())
                                ratios += (value+.05)/(adjacent.maxOrNull()!!+.05)
                        }
                        assertTrue("Actual local backing pixels: $backing", backing >= 50)
                        assertTrue("Actual bright glyphs with adjacent backing: ${ratios.size}/$bright", ratios.size >= 30)
                        ratios.sort()
                        val min = ratios.first()
                        android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_PHOTO_CONTRAST theme=${theme.name} shade=$shade pair=$pair right=$right fraction=$fraction " +
                            "glyph_samples=${ratios.size} backing=$backing bright=$bright width=${pixels.width} height=${pixels.height} " +
                            "adjacent_min=$min adjacent_median=${ratios[ratios.size/2]}")
                        assertTrue("Measured glyph/backing ratio must meet 4.5:1: $min", min >= 4.5)
                        if (theme == Appearance.LIGHT && shade == "white" && !pair && !right && fraction == .19f)
                            device.executeShellCommand("screencap -p $directory/audit-photo-contrast-white.png")
                        if (theme == Appearance.DARK && shade == "pattern" && pair && right && fraction == .34f)
                            device.executeShellCommand("screencap -p $directory/audit-photo-contrast-pattern.png")
                        cases++
                    } finally {
                        deck.performTouchInput { cancel() }
                        compose.waitForIdle()
                        choice.assertDoesNotExist()
                        compose.runOnIdle { assertEquals("Held/cancelled probes must not request a decision", 0, attempted) }
                    }
                }
            }
        }
        assertEquals(64, cases)
        for ((_, photo) in fixtures) assertEquals(hashes.getValue(photo.uri), digest(photo))
        android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_PHOTO_CONTRAST_COMPLETE cases=64 unchanged=4 decisions=0")
    }

    /**
     * Conditional UI contract: a successfully rendered bright preview can
     * coexist with an original/detail decode failure. Inject only the failed
     * state and the underlying raster color; render the real shared retry
     * component. This is not a provider-failure reproduction or a media write.
     */
    private fun auditOriginalRetryContrast() {
        val appearance = mutableStateOf(Appearance.LIGHT)
        val shade = mutableStateOf(Color.White)
        val failed = mutableStateOf(false)
        var retries = 0
        compose.setContent {
            OrganizerTheme(appearance.value) {
                Box(Modifier.fillMaxSize().background(shade.value)) {
                    OriginalDecodeRetry(failed.value, { retries++; failed.value = false },
                        Modifier.align(Alignment.BottomCenter).testTag("audit-original-retry"))
                }
            }
        }
        val row = compose.onNodeWithTag("audit-original-retry")
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val dir = "/data/local/tmp/SwipePhotoCleanerM07"
        device.executeShellCommand("mkdir -p $dir")
        fun luminance(c: Color): Double {
            fun lin(v: Float): Double {
                val n = v.toDouble().coerceIn(0.0,1.0)
                return if (n <= .04045) n / 12.92 else Math.pow((n+.055)/1.055,2.4)
            }
            return .2126*lin(c.red)+.7152*lin(c.green)+.0722*lin(c.blue)
        }
        val insufficient = mutableListOf<String>()
        var cases = 0
        for (theme in listOf(Appearance.LIGHT, Appearance.DARK)) {
            for ((name, color) in listOf("white" to Color.White, "black" to Color.Black, "yellow" to Color.Yellow)) {
                compose.runOnIdle { appearance.value = theme; shade.value = color; failed.value = false }
                row.assertDoesNotExist()
                compose.runOnIdle { failed.value = true }
                row.assertExists()
                for (label in listOf("Original unavailable","Retry")) {
                    val node = compose.onNodeWithText(label, useUnmergedTree = true)
                    node.assertExists()
                    val pixels = node.captureToImage().toPixelMap()
                    val ratios = mutableListOf<Double>()
                    // White glyph cores require adjacent flat darker backing.
                    // A plain white photo alone cannot provide such witnesses.
                    fun plateau(x: Int, y: Int): Double? {
                        if (x < 1 || y < 1 || x >= pixels.width-1 || y >= pixels.height-1) return null
                        val v = luminance(pixels[x,y])
                        if (v > .16) return null
                        if (listOf(pixels[x-1,y], pixels[x+1,y], pixels[x,y-1], pixels[x,y+1])
                                .any { kotlin.math.abs(luminance(it)-v) > .008 }) return null
                        return v
                    }
                    val radius = (pixels.height/3).coerceIn(5,24)
                    for (y in 1 until pixels.height-1) for (x in 1 until pixels.width-1) {
                        val fg = pixels[x,y]
                        val value = luminance(fg)
                        if (value < .72 || maxOf(fg.red,fg.green,fg.blue)-minOf(fg.red,fg.green,fg.blue) > .12f) continue
                        fun side(dx: Int, dy: Int): Double? {
                            for (i in 1..radius) plateau(x+dx*i,y+dy*i)?.let { return it }
                            return null
                        }
                        val left = side(-1,0); val right = side(1,0)
                        val above = side(0,-1); val below = side(0,1)
                        val adjacent = mutableListOf<Double>()
                        if (left != null && right != null) { adjacent += left; adjacent += right }
                        if (above != null && below != null) { adjacent += above; adjacent += below }
                        if (adjacent.isNotEmpty()) ratios += (value+.05)/(adjacent.maxOrNull()!!+.05)
                    }
                    val minimum = ratios.minOrNull() ?: 0.0
                    android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_ORIGINAL_RETRY_CONTRAST theme=${theme.name} shade=$name label=$label " +
                        "samples=${ratios.size} min=$minimum bounds=${pixels.width}x${pixels.height}")
                    if (ratios.size < 10 || minimum < 4.5) insufficient += "${theme.name}/$name/$label"
                    cases++
                }
                if (name == "white") device.executeShellCommand("screencap -p $dir/audit-original-retry-${theme.name.lowercase()}.png")
                compose.onNodeWithText("Retry").performClick()
                compose.runOnIdle { assertEquals(cases / 2, retries) }
                row.assertDoesNotExist()
            }
        }
        assertEquals(12, cases)
        assertTrue("Missing visible white glyph/backing contrast: $insufficient", insufficient.isEmpty())
        android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_ORIGINAL_RETRY_PASS cases=12 retries=6 hidden_when_ready=true")
    }

    @Test fun acceptedSwipeRetainsOverlayUntilReleaseEndsIncludingLastPhoto() {
        if (InstrumentationRegistry.getArguments().getString("spc_audit_original_retry") == "true") {
            auditOriginalRetryContrast()
            return
        }
        if (InstrumentationRegistry.getArguments().getString("spc_audit_photo_contrast") == "true") {
            auditPhotoChoiceContrast()
            return
        }
        val first = decodedFixture("animation-blue.jpg", android.graphics.Color.BLUE)
        val second = decodedFixture("animation-yellow.jpg", android.graphics.Color.YELLOW, 560, 320)
        val current = mutableStateOf<GalleryPhoto?>(first)
        val next = mutableStateOf<GalleryPhoto?>(second)
        var accepted = 0
        var retiring: GalleryPhoto? = null
        fun accept(): Boolean {
            accepted++
            current.value = next.value
            next.value = null
            return true
        }
        compose.setContent {
            MaterialTheme {
                SwipePhoto(
                    photo = current.value,
                    nextPhoto = next.value,
                    leftName = "Left destination",
                    rightName = "Right destination",
                    onLeft = { accept() },
                    onRight = { accept() },
                    onNext = { false },
                    onPrevious = { false },
                    modifier = Modifier.fillMaxSize().testTag("release-deck"),
                    onRetiringPhoto = { retiring = it },
                    emptyContent = {
                        Text("No photos to sort", Modifier.align(Alignment.Center), color = Color.White)
                    }
                )
            }
        }
        waitForDecoded(2)
        fun release(right: Boolean, label: String, emptyAfter: Boolean) {
            val outgoing = current.value
            compose.mainClock.autoAdvance = false
            try {
                compose.onNodeWithTag("release-deck").performTouchInput {
                    val from = Offset(width * (if (right) 0.2f else 0.8f), height * 0.52f)
                    val to = Offset(width * (if (right) 0.8f else 0.2f), height * 0.52f)
                    swipe(from, to, durationMillis = 200)
                }
                // Advance only a few animation frames, not the complete exit.
                compose.mainClock.advanceTimeBy(48)
                compose.onNodeWithText(label).assertExists()
                compose.runOnIdle { assertEquals(outgoing, retiring) }
                compose.mainClock.advanceTimeBy(400)
                compose.onAllNodesWithText(label).assertCountEquals(0)
                compose.onAllNodesWithText("No photos to sort")
                    .assertCountEquals(if (emptyAfter) 1 else 0)
            } finally {
                compose.mainClock.autoAdvance = true
            }
            compose.waitForIdle()
            compose.runOnIdle { assertEquals(null, retiring) }
        }
        release(right = true, label = "Right destination", emptyAfter = false)
        compose.runOnIdle { assertEquals(1, accepted) }
        waitForDecoded(1)
        // Actual held landscape: directional tint must not stain the top letterbox.
        val deck = compose.onNodeWithTag("release-deck")
        deck.performTouchInput {
            down(Offset(width * .78f, height * .52f))
            moveTo(Offset(width * .45f, height * .52f), delayMillis = 180)
        }
        compose.waitForIdle()
        val pixels = deck.captureToImage().toPixelMap()
        val neutral = pixels[(pixels.width * .20f).toInt(), (pixels.height * .12f).toInt()]
        assertTrue("Landscape letterbox must stay neutral: $neutral", neutral.red < .15f && neutral.green < .15f && neutral.blue < .15f)
        // Sample near the top of the fitted landscape image, away from title/edges.
        val fit = requireNotNull(com.marios.swipephotocleaner.core.swipeImageBounds(
            pixels.width.toFloat(), pixels.height.toFloat(), 560, 320))
        val tinted = pixels[(pixels.width * .20f).toInt(), (fit.top + fit.height * .20f).toInt()]
        assertTrue("Landscape photo should still show the direction tint: $tinted", tinted.red > .45f && tinted.red - tinted.green > .10f)
        deck.performTouchInput {
            moveTo(Offset(width * .78f, height * .52f), delayMillis = 180)
            up()
        }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, accepted); assertEquals(null, retiring) }
        release(right = false, label = "Left destination", emptyAfter = true)
        compose.runOnIdle {
            assertEquals(2, accepted)
            current.value = first
        }
        waitForDecoded(1)
        // An explicit action must have the same retiring identity and moving
        // overlay as a finger release, not jump directly to the empty state.
        compose.mainClock.autoAdvance = false
        try {
            val rightAction = compose.onNodeWithTag("sortPhoto:${first.uri}")
                .fetchSemanticsNode().config[SemanticsActions.CustomActions]
                .single { it.label == "Swipe right: Right destination" }
            compose.runOnIdle { assertTrue(rightAction.action()) }
            compose.mainClock.advanceTimeBy(48)
            compose.onNodeWithText("Right destination").assertExists()
            compose.runOnIdle { assertEquals(first, retiring); assertEquals(3, accepted) }
            compose.mainClock.advanceTimeBy(400)
            compose.onAllNodesWithText("Right destination").assertCountEquals(0)
            compose.onNodeWithText("No photos to sort").assertExists()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.runOnIdle { assertEquals(null, retiring); assertEquals(3, accepted) }
    }

    @Test fun verticalPagingShowsBothAdjacentPhotosAndCancelsWithoutDecisions() {
        val first = decodedFixture("vertical-blue.jpg", android.graphics.Color.BLUE)
        val second = decodedFixture("vertical-yellow.jpg", android.graphics.Color.YELLOW)
        val third = decodedFixture("vertical-red.jpg", android.graphics.Color.RED)
        val photos = listOf(first, second, third)
        val page = mutableStateOf(1)
        var decisions = 0
        var browses = 0
        fun browse(delta: Int): Boolean {
            val target = page.value + delta
            if (target !in photos.indices) return false
            page.value = target
            browses++
            return true
        }
        compose.setContent {
            MaterialTheme {
                SwipePhoto(
                    photo = photos[page.value],
                    nextPhoto = photos.getOrNull(page.value + 1),
                    previousPhoto = photos.getOrNull(page.value - 1),
                    leftName = "Left destination",
                    rightName = "Right destination",
                    onLeft = { decisions++; true },
                    onRight = { decisions++; true },
                    onNext = { browse(1) },
                    onPrevious = { browse(-1) },
                    modifier = Modifier.fillMaxSize().testTag("vertical-deck")
                )
            }
        }
        waitForDecoded(2)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val directory = "/data/local/tmp/SwipePhotoCleanerM07"
        // Sample the actual screen while a vertical pointer is still down.
        // Both decoded colors must be visible at once, not just semantics.
        fun captureHeld(name: String, incoming: Int) {
            val deadline = android.os.SystemClock.uptimeMillis() + 12_000L
            device.executeShellCommand("mkdir -p $directory")
            var diagnostic = ""
            do {
                compose.waitForIdle()
                device.executeShellCommand("screencap -p $directory/$name.png")
                val bitmap = ParcelFileDescriptor.AutoCloseInputStream(
                    instrumentation.uiAutomation.executeShellCommand("cat $directory/$name.png")
                ).use { requireNotNull(BitmapFactory.decodeStream(it)) }
                try {
                    var yellow = 0
                    var adjacent = 0
                    var samples = 0
                    for (y in bitmap.height / 8 until bitmap.height * 7 / 8 step 8) {
                        for (x in bitmap.width / 5 until bitmap.width * 4 / 5 step 8) {
                            val pixel = bitmap.getPixel(x, y)
                            val r = android.graphics.Color.red(pixel)
                            val g = android.graphics.Color.green(pixel)
                            val b = android.graphics.Color.blue(pixel)
                            if (r > 180 && g > 180 && b < 80) yellow++
                            if (incoming == android.graphics.Color.RED && r > 180 && g < 80 && b < 80) adjacent++
                            if (incoming == android.graphics.Color.BLUE && b > 180 && r < 80 && g < 80) adjacent++
                            samples++
                        }
                    }
                    diagnostic = "yellow=$yellow adjacent=$adjacent samples=$samples"
                    if (yellow > samples / 20 && adjacent > samples / 20) return
                } finally { bitmap.recycle() }
                android.os.SystemClock.sleep(100)
            } while (android.os.SystemClock.uptimeMillis() < deadline)
            throw AssertionError("Both decoded vertical pages required in $name: $diagnostic")
        }
        fun hold(downward: Boolean) {
            compose.onNodeWithTag("vertical-deck").performTouchInput {
                down(Offset(width * .5f, height * (if (downward) .25f else .75f)))
                moveTo(Offset(width * .5f, height * (if (downward) .70f else .30f)), delayMillis = 200)
            }
        }
        fun release() {
            compose.onNodeWithTag("vertical-deck").performTouchInput { up() }
            compose.waitForIdle()
        }
        fun swipeVertical(downward: Boolean) {
            compose.onNodeWithTag("vertical-deck").performTouchInput {
                swipe(
                    Offset(width * .5f, height * (if (downward) .25f else .75f)),
                    Offset(width * .5f, height * (if (downward) .75f else .25f)),
                    durationMillis = 200
                )
            }
            compose.waitForIdle()
        }

        hold(false)
        captureHeld("sort-vertical-held-up", android.graphics.Color.RED)
        compose.runOnIdle { assertEquals(1, page.value); assertEquals(0, browses) }
        release()
        compose.runOnIdle { assertEquals(2, page.value); assertEquals(1, browses) }
        swipeVertical(false) // Last-page boundary must not advance or classify.
        compose.runOnIdle { assertEquals(2, page.value); assertEquals(1, browses) }
        swipeVertical(true)
        compose.runOnIdle { assertEquals(1, page.value); assertEquals(2, browses) }
        hold(true)
        captureHeld("sort-vertical-held-down", android.graphics.Color.BLUE)
        compose.onNodeWithTag("vertical-deck").performTouchInput {
            moveTo(Offset(width * .5f, height * .25f), delayMillis = 200)
            up()
        }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, page.value); assertEquals(2, browses); assertEquals(0, decisions) }
        swipeVertical(true)
        compose.runOnIdle { assertEquals(0, page.value); assertEquals(3, browses); assertEquals(0, decisions) }
    }

    @Test fun unreadableReplacementCannotInheritThumbnailOrAcceptDecision() {
        // This isolated regression starts with a newly installed APK, unlike
        // the connected-extra lane where earlier fixture methods grant access.
        // Owned JPEG thumbnails can succeed without broad read permission;
        // the production SVG fallback explicitly requires scoped photo access.
        if (InstrumentationRegistry.getArguments().getString("spc_audit_retry_regression") == "true") {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val context = instrumentation.targetContext
            val before = com.marios.swipephotocleaner.data.mediaReadAccess(context,
                com.marios.swipephotocleaner.core.MediaKind.PHOTO)
            val permission = if (android.os.Build.VERSION.SDK_INT >= 33)
                android.Manifest.permission.READ_MEDIA_IMAGES else android.Manifest.permission.READ_EXTERNAL_STORAGE
            if (before != com.marios.swipephotocleaner.data.MediaAccess.FULL)
                instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
            val after = com.marios.swipephotocleaner.data.mediaReadAccess(context,
                com.marios.swipephotocleaner.core.MediaKind.PHOTO)
            assertEquals("Isolated authorized photo regression prerequisite",
                com.marios.swipephotocleaner.data.MediaAccess.FULL, after)
            android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_RETRY_MEDIA_ACCESS before=$before after=$after")
        }
        val first = decodedFixture("identity-blue.jpg", android.graphics.Color.BLUE)
        val unreadable = photo(999)
        val current = mutableStateOf<GalleryPhoto?>(first)
        val info = mutableStateOf<GalleryPhoto?>(null)
        var accepted = 0
        compose.setContent {
            MaterialTheme {
                SwipePhoto(
                    photo = current.value,
                    nextPhoto = if (current.value == first) unreadable else null,
                    previousPhoto = if (current.value == unreadable) first else null,
                    leftName = "Left destination",
                    rightName = "Right destination",
                    onLeft = { accepted++; true },
                    onRight = { accepted++; true },
                    onNext = { current.value = unreadable; true },
                    onPrevious = { current.value = first; true },
                    onInfo = { info.value = it },
                    modifier = Modifier.fillMaxSize().testTag("identity-deck")
                )
                info.value?.let { PhotoInfoSheet(it, onClose = { info.value = null }) }
            }
        }
        // Sample actual rendered pixels, not the accessibility export of a
        // graphicsLayer. Other release tests retain their exact PNG assertions.
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val w = device.displayWidth
        val h = device.displayHeight
        fun swipeDevice(x1: Float, y1: Float, x2: Float, y2: Float) {
            assertTrue(device.swipe(
                (w * x1).toInt(), (h * y1).toInt(),
                (w * x2).toInt(), (h * y2).toInt(), 40
            ))
            compose.waitForIdle()
        }
        fun awaitFrame(label: String, decoded: Boolean, expectYellow: Boolean = false) {
            val deadline = android.os.SystemClock.uptimeMillis() + 15_000L
            var diagnostic = ""
            do {
                compose.waitForIdle()
                val raw = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                try {
                    val bitmap = if (raw.config == Bitmap.Config.HARDWARE)
                        requireNotNull(raw.copy(Bitmap.Config.ARGB_8888, false)) else raw
                    try {
                        var blue = 0
                        var yellow = 0
                        var dark = 0
                        var light = 0
                        var samples = 0
                        for (y in bitmap.height * 40 / 100 until bitmap.height * 60 / 100 step 4) {
                            for (x in bitmap.width / 5 until bitmap.width * 4 / 5 step 4) {
                                val pixel = bitmap.getPixel(x, y)
                                val red = android.graphics.Color.red(pixel)
                                val green = android.graphics.Color.green(pixel)
                                val b = android.graphics.Color.blue(pixel)
                                if (b > red + 80 && b > green + 80) blue++
                                if (red > 180 && green > 180 && b < 80) yellow++
                                if (maxOf(red, green, b) < 50) dark++
                                if (minOf(red, green, b) > 180) light++
                                samples++
                            }
                        }
                        diagnostic = "blue=$blue yellow=$yellow dark=$dark light=$light samples=$samples"
                        // The unreadable card is dark with centered white text,
                        // not an empty frame or the previous blue bitmap.
                        if (decoded && !expectYellow && blue > samples * 9 / 10) return
                        if (decoded && expectYellow && yellow > samples * 9 / 10 && blue == 0) return
                        if (!decoded && blue == 0 && dark > samples * 8 / 10 && light > 0) return
                    } finally { if (bitmap !== raw) bitmap.recycle() }
                } finally { raw.recycle() }
                android.os.SystemClock.sleep(150)
            } while (android.os.SystemClock.uptimeMillis() < deadline)
            throw AssertionError("$label: $diagnostic")
        }
        awaitFrame("Initial photo decoded", decoded = true)
        swipeDevice(.5f, .8f, .5f, .2f)
        compose.runOnIdle { assertEquals(unreadable, current.value) }
        awaitFrame("Replacement unreadable without inherited photo", decoded = false)
        swipeDevice(.2f, .5f, .8f, .5f)
        compose.runOnIdle {
            assertEquals(unreadable, current.value)
            assertEquals(0, accepted)
        }
        awaitFrame("Rejected gesture retains unreadable card", decoded = false)
        swipeDevice(.5f, .2f, .5f, .8f)
        compose.runOnIdle { assertEquals(first, current.value) }
        awaitFrame("Original photo decoded again", decoded = true)

        // Replace actual bytes at the same MediaStore URI. A fresh catalog record
        // must invalidate the remembered thumbnail even though its URI is unchanged.
        val resolver = instrumentation.targetContext.contentResolver
        // Different dimensions guarantee a distinct encoded size without
        // relying on second-resolution DATE_MODIFIED or JPEG color-dependent
        // compression. Retain the aspect ratio and same provider row/URI.
        val replacement = Bitmap.createBitmap(640, 1120, Bitmap.Config.ARGB_8888)
        val replacementBytes = try {
            replacement.eraseColor(android.graphics.Color.YELLOW)
            java.io.ByteArrayOutputStream().use { output ->
                check(replacement.compress(Bitmap.CompressFormat.JPEG, 95, output))
                output.toByteArray()
            }
        } finally { replacement.recycle() }
        val originalBytes = requireNotNull(resolver.openInputStream(first.uri)).use { it.readBytes() }
        assertEquals(first.size, originalBytes.size.toLong())
        assertTrue("Replacement fixture must have a different encoded size",
            originalBytes.size != replacementBytes.size)
        requireNotNull(resolver.openOutputStream(first.uri, "wt")).use { it.write(replacementBytes) }
        assertTrue("Same URI must contain the actual replacement bytes",
            requireNotNull(resolver.openInputStream(first.uri)).use { it.readBytes() }
                .contentEquals(replacementBytes))
        // MediaStore's close/scan can publish metadata asynchronously. Observe
        // its authoritative catalog (including generation/version), not a
        // fabricated copy or an immediate two-column query.
        val changed = runBlocking {
            val catalog = MediaCatalog(instrumentation.targetContext)
            withTimeout(15_000L) {
                var observed = catalog.loadPhotos().singleOrNull { it.uri == first.uri }
                while (observed == null || !observed.sizeKnown ||
                    observed.size != replacementBytes.size.toLong()) {
                    delay(200)
                    observed = catalog.loadPhotos().singleOrNull { it.uri == first.uri }
                }
                requireNotNull(observed)
            }
        }
        assertEquals(first.uri, changed.uri)
        assertEquals(first.databaseVersion, changed.databaseVersion)
        assertEquals(first.addedGeneration, changed.addedGeneration)
        assertTrue("The authoritative replacement must invalidate exact identity",
            changed.decisionIdentity() != first.decisionIdentity())
        compose.runOnIdle { current.value = changed }
        awaitFrame("Changed same-URI photo decoded without old pixels", decoded = true, expectYellow = true)
        swipeDevice(.2f, .5f, .8f, .5f)
        compose.runOnIdle { assertEquals(1, accepted) }

        // A genuine vector row must be visible to the same full-size swipe
        // deck, not simply indexed by MediaStore with an unavailable preview.
        val vectorBytes = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 640 1120"><defs><filter id="shadow"><feDropShadow dx="1" dy="2" stdDeviation="2" flood-opacity=".25"/></filter></defs><rect width="640" height="1120" fill="#ffff00" filter="url(#shadow)"/></svg>""".toByteArray()
        val vectorUri = requireNotNull(resolver.insert(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "identity-vector.svg")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/svg+xml")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/SwipePhotoCleanerIdentity/")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
        ownedFixtures += vectorUri
        requireNotNull(resolver.openOutputStream(vectorUri, "w")).use { it.write(vectorBytes) }
        assertEquals(1, resolver.update(vectorUri, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, null, null))
        val vector = runBlocking {
            val catalog = MediaCatalog(instrumentation.targetContext)
            withTimeout(15_000L) {
                var item = catalog.loadPhotos().singleOrNull { it.uri == vectorUri }
                while (item == null || item.size != vectorBytes.size.toLong()) {
                    delay(200)
                    item = catalog.loadPhotos().singleOrNull { it.uri == vectorUri }
                }
                requireNotNull(item)
            }
        }
        compose.runOnIdle { current.value = vector }
        awaitFrame("SVG source decoded as full-size card", decoded = true, expectYellow = true)
        val directory = "/data/local/tmp/SwipePhotoCleanerM07"
        device.executeShellCommand("mkdir -p $directory")
        device.executeShellCommand("screencap -p $directory/sort-svg-preview.png")
        val evidence = ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand("cat $directory/sort-svg-preview.png")
        ).use { requireNotNull(BitmapFactory.decodeStream(it)) }
        try {
            val center = evidence.getPixel(evidence.width / 2, evidence.height / 2)
            assertTrue("Exact captured SVG card must contain rendered yellow", android.graphics.Color.red(center) > 180 &&
                android.graphics.Color.green(center) > 180 && android.graphics.Color.blue(center) < 80)
        } finally { evidence.recycle() }
        compose.onNodeWithTag("identity-deck").performTouchInput { longClick(center) }
        compose.waitUntil(timeoutMillis = 12_000) {
            compose.onAllNodesWithText("Vector · 640 × 1120").fetchSemanticsNodes().size == 1 &&
                compose.onAllNodesWithText("image/svg+xml").fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithText("identity-vector.svg").assertExists()
        compose.runOnIdle { assertEquals(1, accepted); assertEquals(vector, info.value) }
        compose.onNodeWithText("Done").performClick()
        compose.waitUntil(timeoutMillis = 12_000) {
            compose.onAllNodesWithText("Photo information").fetchSemanticsNodes().isEmpty()
        }
        awaitFrame("SVG returns from read-only information", decoded = true, expectYellow = true)
        swipeDevice(.2f, .5f, .8f, .5f)
        compose.runOnIdle { assertEquals(2, accepted) }
        assertTrue(requireNotNull(resolver.openInputStream(vectorUri)).use { it.readBytes() }.contentEquals(vectorBytes))
        if (InstrumentationRegistry.getArguments().getString("spc_audit_retry_regression") == "true")
            android.util.Log.i("SPC_AUDIT_A11Y", "AUDIT_RETRY_REGRESSION_PASS unreadable_rejected=true replacement=true svg=true info_return=true original_bytes=true accepted=2")

    }

    /**
     * Actual decoded synthetic MediaStore thumbnails, with a paused Compose
     * clock so Android screencap samples repeatable early/mid release frames.
     * No production decisions or personal images are involved.
     */
    @Test fun sortZoomPinchAndHoldAreNeverClassificationOrBrowsing() {
        val first = decodedFixture("sort-inspection-blue.jpg", android.graphics.Color.BLUE)
        val second = decodedFixture("sort-inspection-yellow.jpg", android.graphics.Color.YELLOW)
        var decisions = 0
        var browses = 0
        var details: GalleryPhoto? = null
        compose.setContent {
            MaterialTheme {
                SwipePhoto(first, second, "Left", "Right",
                    onLeft = { decisions++; true }, onRight = { decisions++; true },
                    onNext = { browses++; true }, onPrevious = { browses++; true },
                    onInfo = { details = it }, modifier = Modifier.fillMaxSize().testTag("sort-inspection"))
            }
        }
        waitForDecoded(2)
        fun doubleTap() = compose.onNodeWithTag("sort-inspection").performTouchInput { doubleClick(center) }
        fun horizontal() = compose.onNodeWithTag("sort-inspection").performTouchInput {
            swipe(Offset(width * .2f, height * .5f), Offset(width * .8f, height * .5f), durationMillis = 250)
        }
        fun vertical() = compose.onNodeWithTag("sort-inspection").performTouchInput {
            swipe(Offset(width * .5f, height * .7f), Offset(width * .5f, height * .3f), durationMillis = 250)
        }
        doubleTap()
        compose.waitForIdle()
        horizontal()
        vertical()
        compose.runOnIdle { assertEquals(0, decisions); assertEquals(0, browses) }
        doubleTap()
        compose.waitForIdle()
        compose.onNodeWithTag("sort-inspection").performTouchInput {
            down(0, Offset(width * .4f, height * .5f))
            down(1, Offset(width * .6f, height * .5f))
            moveTo(0, Offset(width * .2f, height * .5f), delayMillis = 100)
            moveTo(1, Offset(width * .8f, height * .5f), delayMillis = 100)
            up(1)
            up(0)
        }
        compose.waitForIdle()
        horizontal()
        compose.runOnIdle { assertEquals(0, decisions); assertEquals(0, browses) }
        doubleTap() // reset enlarged image to fit
        compose.waitForIdle()
        compose.onNodeWithTag("sort-inspection").performTouchInput { longClick(center) }
        compose.runOnIdle { assertEquals(first, details); assertEquals(0, decisions); assertEquals(0, browses) }
        horizontal()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, decisions); assertEquals(0, browses) }
    }

    @Test fun albumDoubleTapZoomKeepsHorizontalPanSeparateFromPaging() {
        val first = decodedFixture("album-doubletap-blue.jpg", android.graphics.Color.BLUE)
        val second = decodedFixture("album-doubletap-yellow.jpg", android.graphics.Color.YELLOW)
        val images = listOf(first, second)
        val queue = images.mapIndexed { index, photo ->
            PendingDecision(photo.uri.toString(), "Pictures/Album/", "folder", photo.path,
                photo.volume, photo.name, photo.captureMs, photo.modifiedMs, sourceSize = photo.size,
                queuedAt = index.toLong(), sourceGeneration = photo.generation,
                sourceVersion = photo.databaseVersion, sourceAddedGeneration = photo.addedGeneration)
        }
        val opened = mutableStateOf(first.uri.toString())
        compose.setContent {
            MaterialTheme {
                AlbumPreviewScreen(
                    "Album", queue, images, opened.value,
                    onPageChanged = { uri, _ -> opened.value = uri }, onBack = {}
                )
            }
        }
        compose.waitUntil(timeoutMillis = 12_000) {
            compose.onAllNodesWithContentDescription("Photo").fetchSemanticsNodes().isNotEmpty()
        }
        fun doubleTap() = compose.onNodeWithTag("albumPreview").performTouchInput { doubleClick(center) }
        fun pageLeft() = compose.onNodeWithTag("albumPreview").performTouchInput {
            swipe(Offset(width * .8f, height * .55f), Offset(width * .2f, height * .55f),
                durationMillis = 250)
        }
        compose.onNodeWithText("1/2").assertExists()
        doubleTap()
        compose.waitForIdle()
        pageLeft()
        compose.waitForIdle()
        compose.onNodeWithText("1/2").assertExists()
        compose.runOnIdle { assertEquals(first.uri.toString(), opened.value) }
        doubleTap()
        compose.waitForIdle()
        pageLeft()
        compose.waitForIdle()
        compose.onNodeWithText("2/2").assertExists()
        compose.runOnIdle { assertEquals(second.uri.toString(), opened.value) }
    }

    @Test fun sortScopeAccountingDoesNotRebuildForCursorOnlyRecomposition() {
        val count = 10_000
        val photos = (1..count).map { i ->
            GalleryPhoto(i.toLong(), Uri.parse("content://media/external_primary/images/media/$i"),
                "external_primary", "Pictures/Test/", "$i.jpg", 1L, 1L, 100L,
                databaseVersion = "test-db", addedGeneration = i.toLong())
        }
        val visits = java.util.concurrent.atomic.AtomicInteger()
        val measured = object : AbstractList<GalleryPhoto>() {
            override val size: Int get() = photos.size
            override fun get(index: Int): GalleryPhoto {
                visits.incrementAndGet()
                return photos[index]
            }
        }
        val cursor = mutableStateOf(0)
        val pending = mutableStateOf(emptyMap<String, PendingDecision>())
        compose.setContent {
            MaterialTheme {
                val counts = rememberSortScopeCounts(measured, pending.value, emptySet(), emptySet(), emptyMap())
                Text("Cursor ${cursor.value} · ${counts.pending} pending")
            }
        }
        compose.onNodeWithText("Cursor 0 · 0 pending").assertExists()
        assertEquals(count, visits.get())
        repeat(8) { i ->
            compose.runOnIdle { cursor.value = i + 1 }
            compose.onNodeWithText("Cursor ${i + 1} · 0 pending").assertExists()
            assertEquals("Cursor changes must not traverse scope", count, visits.get())
        }
        val photo = photos.first()
        val row = PendingDecision(photo.uri.toString(), "Pictures/Sorted/", "folder",
            photo.path, photo.volume, photo.name, photo.captureMs, photo.modifiedMs,
            sourceSize = photo.size, sourceVersion = photo.databaseVersion, sourceAddedGeneration = photo.addedGeneration)
        compose.runOnIdle { pending.value = mapOf(row.photoUri to row) }
        compose.onNodeWithText("Cursor 8 · 1 pending").assertExists()
        assertEquals("Changed decision must cause exactly one coherent pass", count * 2, visits.get())
        println("SPC_SCOPE_ACCOUNTING_PASS items=$count cursor_changes=8 cursor_visits=0 decision_visits=$count")
    }

    @Test fun captureDecodedSyntheticReleaseFrames() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val resolver = instrumentation.targetContext.contentResolver
        val device = UiDevice.getInstance(instrumentation)
        val directory = "/data/local/tmp/SwipePhotoCleanerM07"
        val fixtures = mutableListOf<Uri>()
        fun fixture(name: String, shade: Int): GalleryPhoto {
            val relativePath = "Pictures/SwipePhotoCleanerM07Release/"
            val uri = requireNotNull(resolver.insert(
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            ))
            fixtures += uri
            val bitmap = Bitmap.createBitmap(320, 560, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(shade)
                // A contrasting edge pattern on the neighbor makes the
                // short defocus-to-sharp progression visible in real frames.
                if (shade == android.graphics.Color.YELLOW) {
                    val canvas = android.graphics.Canvas(bitmap)
                    val paint = android.graphics.Paint().apply { color = android.graphics.Color.BLACK }
                    for (x in 0 until 72 step 16)
                        canvas.drawRect(x.toFloat(), 300f, (x + 8).toFloat(), 500f, paint)
                }
                resolver.openOutputStream(uri, "w")!!.use {
                    check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it))
                }
            } finally {
                bitmap.recycle()
            }
            check(resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null) == 1)
            val id = ContentUris.parseId(uri)
            return GalleryPhoto(id, uri, "external_primary", relativePath, name, id, id, 0L)
        }
        // Check the exact PNG emitted to CI, not a separate screenshot. Sampling
        // the lower middle region avoids text, system bars and strong top tint.
        fun capture(label: String, blue: Boolean = false, yellow: Boolean = false,
                    requireVisibleLabel: Boolean = false, labelOnRight: Boolean = true,
                    prior: List<Int>? = null, midBlend: Boolean = false, fadeYellow: Boolean = false): List<Int> {
            require(label.matches(Regex("[a-z-]+")))
            compose.waitForIdle()
            device.executeShellCommand("mkdir -p $directory")
            var valid = false
            var diagnostics = ""
            var captured = emptyList<Int>()
            // Resting frames may lag semantics or the animation clock. Keep
            // exact persisted-PNG color assertions and a bounded wait. Paused
            // early/mid animation frames retain the existing fixed retry count.
            val settled = compose.mainClock.autoAdvance && (blue || yellow)
            val deadline = android.os.SystemClock.uptimeMillis() + 12_000L
            repeat(if (settled) 60 else 12) {
                if (!valid && (!settled || android.os.SystemClock.uptimeMillis() < deadline)) {
                    device.executeShellCommand("screencap -p $directory/$label.png")
                    val bitmap = ParcelFileDescriptor.AutoCloseInputStream(
                        instrumentation.uiAutomation.executeShellCommand("cat $directory/$label.png")
                    ).use { requireNotNull(BitmapFactory.decodeStream(it)) }
                    try {
                        var blueCount = 0
                        var yellowCount = 0
                        var opaqueBlueCount = 0
                        var opaqueYellowCount = 0
                        var blendedCount = 0
                        var midBlendCount = 0
                        val pixels = mutableListOf<Int>()
                        var samples = 0
                        for (y in bitmap.height * 55 / 100 until bitmap.height * 80 / 100 step 8) {
                            for (x in bitmap.width / 10 until bitmap.width * 9 / 10 step 8) {
                                val pixel = bitmap.getPixel(x, y)
                                pixels += pixel
                                val r = android.graphics.Color.red(pixel)
                                val g = android.graphics.Color.green(pixel)
                                val b = android.graphics.Color.blue(pixel)
                                if (b > r + 35 && b > g + 25) blueCount++
                                if (r > 100 && g > 100 && b < 100) yellowCount++
                                if (b >= 220 && r <= 40 && g <= 40) opaqueBlueCount++
                                if (r >= 220 && g >= 220 && b <= 40) opaqueYellowCount++
                                // Blue over yellow: both layers contribute in
                                // the overlapping lower region, away from tint.
                                if (r in 9..155 && g in 9..155 && b > 100 && kotlin.math.abs(r - g) < 30)
                                    blendedCount++
                                if (r in 25..235 && g in 25..235 && b in 25..235 &&
                                    kotlin.math.abs(r - g) < 30 && r + b in 215..290)
                                    midBlendCount++
                                samples++
                            }
                        }
                        // White source glyphs are composited with the neighbor:
                        // e.g. pale yellow over a green-tinted card, not neutral
                        // white. Verify actual local glyph contrast on the trailing
                        // visible half, away from bars; both vertical neighbors
                        // must be darker in the same channel (not a single edge).
                        var lightLabelPixels = 0
                        if (requireVisibleLabel) {
                            val radius = (bitmap.width / 160).coerceAtLeast(2)
                            val fromX = bitmap.width * (if (labelOnRight) 50 else 5) / 100
                            val toX = bitmap.width * (if (labelOnRight) 95 else 50) / 100
                            for (y in bitmap.height * 8 / 100 until bitmap.height * 30 / 100 step 3) {
                                for (x in fromX until toX step 3) {
                                    val pixel = bitmap.getPixel(x, y)
                                    val above = bitmap.getPixel(x, y - radius)
                                    val below = bitmap.getPixel(x, y + radius)
                                    val r = android.graphics.Color.red(pixel) -
                                        maxOf(android.graphics.Color.red(above), android.graphics.Color.red(below))
                                    val g = android.graphics.Color.green(pixel) -
                                        maxOf(android.graphics.Color.green(above), android.graphics.Color.green(below))
                                    val b = android.graphics.Color.blue(pixel) -
                                        maxOf(android.graphics.Color.blue(above), android.graphics.Color.blue(below))
                                    if (maxOf(r, g, b) >= 35) lightLabelPixels++
                                }
                            }
                        }
                        fun channel(pixel: Int): Int = if (fadeYellow)
                            minOf(android.graphics.Color.red(pixel), android.graphics.Color.green(pixel))
                            else android.graphics.Color.blue(pixel)
                        val decline = if (prior == null) 0.0 else {
                            check(prior.size == pixels.size)
                            (prior.sumOf(::channel) - pixels.sumOf(::channel)).toDouble() / samples
                        }
                        val change = if (prior == null) 0.0 else pixels.indices.sumOf { i ->
                            kotlin.math.abs(android.graphics.Color.red(pixels[i]) - android.graphics.Color.red(prior[i])) +
                                kotlin.math.abs(android.graphics.Color.green(pixels[i]) - android.graphics.Color.green(prior[i])) +
                                kotlin.math.abs(android.graphics.Color.blue(pixels[i]) - android.graphics.Color.blue(prior[i]))
                        }.toDouble() / (samples * 3)
                        diagnostics = "blue=$blueCount yellow=$yellowCount opaqueBlue=$opaqueBlueCount " +
                            "opaqueYellow=$opaqueYellowCount blended=$blendedCount midBlend=$midBlendCount " +
                            "samples=$samples labelPixels=$lightLabelPixels change=$change decline=$decline"
                        valid = (prior == null || change > 3.0 && decline > 2.0) &&
                            (!midBlend || midBlendCount > samples / 100) && (!blue || blueCount > samples / 40) &&
                            (!yellow || yellowCount > samples / 40) &&
                            // User-approved change: the accepted outgoing layer
                            // must actually blend over a clearly visible neighbor.
                            (!(blue && yellow && requireVisibleLabel) ||
                                blendedCount > samples / 40 && opaqueYellowCount > samples / 40) &&
                            (!requireVisibleLabel || lightLabelPixels >= 20)
                        if (valid) captured = pixels
                    } finally {
                        bitmap.recycle()
                    }
                    if (!valid) android.os.SystemClock.sleep(100)
                }
            }
            assertTrue("Expected decoded colors in $label: $diagnostics", valid)
            println("SPC_RELEASE_PIXELS $label $diagnostics")
            return captured
        }
        try {
            val first = fixture("release-blue.jpg", android.graphics.Color.BLUE)
            val second = fixture("release-yellow.jpg", android.graphics.Color.YELLOW)
            val current = mutableStateOf<GalleryPhoto?>(first)
            val next = mutableStateOf<GalleryPhoto?>(second)
            var accepted = 0
            fun accept(): Boolean {
                accepted++
                current.value = next.value
                next.value = null
                return true
            }
            compose.setContent {
                MaterialTheme {
                    SwipePhoto(
                        photo = current.value,
                        nextPhoto = next.value,
                        leftName = "Left destination",
                        rightName = "Right destination",
                        onLeft = { accept() },
                        onRight = { accept() },
                        onNext = { false },
                        onPrevious = { false },
                        modifier = Modifier.fillMaxSize().testTag("release-deck"),
                        emptyContent = {
                            Text("No photos to sort", Modifier.align(Alignment.Center), color = Color.White)
                        }
                    )
                }
            }
            compose.waitUntil(timeoutMillis = 12_000) {
                compose.onAllNodesWithContentDescription("Photo").fetchSemanticsNodes().size == 2
            }
            capture("release-before", blue = true)
            fun release(right: Boolean, label: String, prefix: String, final: Boolean,
                        blue: Boolean = false, yellow: Boolean = false) {
                compose.mainClock.autoAdvance = false
                try {
                    compose.onNodeWithTag("release-deck").performTouchInput {
                        val from = Offset(width * (if (right) 0.30f else 0.70f), height * 0.52f)
                        val to = Offset(width * (if (right) 0.70f else 0.30f), height * 0.52f)
                        swipe(from, to, durationMillis = 200)
                    }
                    compose.mainClock.advanceTimeBy(if (blue && yellow) 64 else 48)
                    compose.onNodeWithText(label).assertExists()
                    val early = capture("$prefix-early", blue = blue, yellow = yellow,
                        requireVisibleLabel = true, labelOnRight = right)
                    compose.mainClock.advanceTimeBy(80)
                    // Require a genuine later pixel state, not the same stale PNG.
                    // The title can already be geometrically offscreen by mid-exit.
                    capture("$prefix-mid", prior = early, midBlend = blue && yellow,
                        fadeYellow = yellow && !blue)
                    compose.mainClock.advanceTimeBy(400)
                    compose.onAllNodesWithText(label).assertCountEquals(0)
                    compose.onAllNodesWithText("No photos to sort")
                        .assertCountEquals(if (final) 1 else 0)
                } finally {
                    compose.mainClock.autoAdvance = true
                }
                compose.waitForIdle()
            }
            release(true, "Right destination", "release-right-next", false, blue = true, yellow = true)
            capture("release-next-rest", yellow = true)
            release(false, "Left destination", "release-left-final", true, yellow = true)
            capture("release-final-empty")
            compose.runOnIdle {
                assertEquals(2, accepted)
                current.value = first
            }
            compose.waitUntil(timeoutMillis = 12_000) {
                compose.onAllNodesWithContentDescription("Photo").fetchSemanticsNodes().size == 1
            }
            release(true, "Right destination", "release-right-final", true, blue = true)
            compose.runOnIdle { assertEquals(3, accepted) }
        } finally {
            compose.mainClock.autoAdvance = true
            // Only disposable test-owned rows, never production deletion.
            fixtures.forEach { runCatching { resolver.delete(it, null, null) } }
        }
    }
}
