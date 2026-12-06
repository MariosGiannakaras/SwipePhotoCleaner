package com.marios.swipephotocleaner.ui

import android.graphics.Bitmap
import android.net.Uri
import android.os.CancellationSignal
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.stateDescription
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.delay
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size as DrawSize
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import com.marios.swipephotocleaner.core.SwipeAxis
import com.marios.swipephotocleaner.core.SwipeGesturePolicy
import com.marios.swipephotocleaner.core.SwipeRelease
import com.marios.swipephotocleaner.core.swipeChoiceOpacity
import com.marios.swipephotocleaner.core.swipeDepartureOpacity
import com.marios.swipephotocleaner.core.swipeNeighborDefocus
import com.marios.swipephotocleaner.core.swipeImageBounds
import com.marios.swipephotocleaner.core.swipeReleaseSlope
import com.marios.swipephotocleaner.core.SWIPE_NEXT_BLUR_DP
import com.marios.swipephotocleaner.core.swipeDefocusRasterExtent
import com.marios.swipephotocleaner.core.swipeDefocusRasterRadius
import com.marios.swipephotocleaner.core.swipeReleaseDefocusOpacity
import com.marios.swipephotocleaner.core.swipeReleaseTravel
import com.marios.swipephotocleaner.core.SWIPE_RELEASE_MS
import com.marios.swipephotocleaner.core.swipeCardExitDistance
import com.marios.swipephotocleaner.core.SWIPE_CARD_MAX_TILT_DEGREES
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.data.GalleryPhoto
import com.marios.swipephotocleaner.data.decodeStillPreview
import com.marios.swipephotocleaner.data.decodeVideoPreview
import com.marios.swipephotocleaner.data.isSvgName
import com.marios.swipephotocleaner.data.mediaKindForUri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import com.marios.swipephotocleaner.data.PairDifferences
import com.marios.swipephotocleaner.data.readPairDifferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** Decode scoped MediaStore thumbnails off the main thread; no raw file paths or EXIF leaks. */
@Composable
fun GalleryImage(
    uri: Uri,
    modifier: Modifier = Modifier,
    thumbnailPx: Int = 1024,
    scale: ContentScale = ContentScale.Fit,
    photoRevision: GalleryPhoto? = null,
    placeholder: (@Composable () -> Unit)? = null
) {
    val decoded = rememberGalleryBitmap(uri, thumbnailPx, photoRevision)
    GalleryBitmap(decoded, modifier, scale, placeholder, photoRevision?.kind ?: MediaKind.PHOTO)
}

// Key the state object itself, not just the producer coroutine. A new URI must
// never inherit the old decoded bitmap while its own load is outstanding.
// A changed catalog record for the same URI must also invalidate the bitmap;
// URI equality alone does not establish unchanged image content.
private data class GalleryBitmapState(val bitmap: Bitmap? = null, val loading: Boolean = true)

// Only fallback work shares this bounded pool; provider thumbnails retain their fast path.
private val previewFallbackSlots = Semaphore(2)

@Composable
private fun rememberGalleryBitmap(uri: Uri, thumbnailPx: Int, photoRevision: GalleryPhoto?): GalleryBitmapState {
    val context = LocalContext.current
    return key(context, uri, thumbnailPx, photoRevision) {
        val decoded by produceState(initialValue = GalleryBitmapState()) {
            val bitmap = withContext(Dispatchers.IO) {
                // A rapid swipe/scroll or permission-key change cancels the old
                // provider decode rather than leaving unused reads queued.
                val kind = photoRevision?.kind ?: mediaKindForUri(uri) ?: MediaKind.PHOTO
                val name = photoRevision?.name
                val provider = if (kind == MediaKind.PHOTO && isSvgName(name)) null
                    else suspendCancellableCoroutine<Bitmap?> { continuation ->
                        val signal = CancellationSignal()
                        continuation.invokeOnCancellation { runCatching { signal.cancel() } }
                        try {
                            if (continuation.isActive) {
                                val thumbnail = context.contentResolver.loadThumbnail(
                                    uri, Size(thumbnailPx, thumbnailPx), signal
                                )
                                if (continuation.isActive) continuation.resume(thumbnail)
                                else thumbnail.recycle()
                            }
                        } catch (cancelled: CancellationException) {
                            continuation.cancel(cancelled)
                        } catch (_: Exception) {
                            if (continuation.isActive) continuation.resume(null)
                        } catch (_: OutOfMemoryError) {
                            if (continuation.isActive) continuation.resume(null)
                        }
                    }
                provider ?: previewFallbackSlots.withPermit {
                    val job = currentCoroutineContext()
                    job.ensureActive()
                    if (com.marios.swipephotocleaner.data.mediaReadAccess(context, kind) ==
                        com.marios.swipephotocleaner.data.MediaAccess.DENIED) return@withPermit null
                    try {
                        val frame = if (kind == MediaKind.VIDEO) decodeVideoPreview(context, uri, thumbnailPx)
                            else decodeStillPreview(context.contentResolver, uri, name, thumbnailPx,
                                checkActive = { job.ensureActive() })
                        try { job.ensureActive(); frame }
                        catch (cancelled: CancellationException) { frame?.recycle(); throw cancelled }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                    catch (_: OutOfMemoryError) { null }
                    catch (_: StackOverflowError) { null }
                }
            }
            value = GalleryBitmapState(bitmap, loading = false)
        }
        decoded
    }
}

@Composable
private fun GalleryBitmap(
    decoded: GalleryBitmapState, modifier: Modifier, scale: ContentScale,
    placeholder: (@Composable () -> Unit)? = null,
    kind: MediaKind = MediaKind.PHOTO
) {
    Box(modifier.background(PhotoStage), contentAlignment = Alignment.Center) {
        val bitmap = decoded.bitmap
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = if (kind == MediaKind.VIDEO) "Video thumbnail" else "Photo",
                modifier = Modifier.fillMaxSize(),
                contentScale = scale
            )
        } else {
            if (placeholder != null) placeholder()
            else if (decoded.loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(24.dp),
                    color = Color.White.copy(alpha = 0.75f), strokeWidth = 2.dp
                )
            } else Text(if (kind == MediaKind.VIDEO) "Video preview unavailable" else "Image unavailable", color = Color.White)
        }
    }
}

/** Exact current anchor owns durable-in-route viewing context. Input presses,
 * decoder state and actionable dialog selections are intentionally transient. */
internal class ComparisonViewState {
    private var anchor: GalleryPhoto? = null
    private var viewing = Viewing()
    internal class Viewing {
        var reference by mutableStateOf<GalleryPhoto?>(null)
        var transform by mutableStateOf(ComparisonTransform())
        var sideBySide by mutableStateOf(false)
        var showDifferences by mutableStateOf(false)
    }
    fun forAnchor(photo: GalleryPhoto): Viewing {
        if (anchor != photo) { anchor = photo; viewing = Viewing() }
        return viewing
    }
    fun clear() { anchor = null; viewing = Viewing() }
}

/**
 * Rapid A/B comparison without the sorting deck, gesture dispatcher or writes.
 * Decode only the current photo and one reference, at the same fit viewport;
 * switching between ready bitmaps does not start another provider read.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun SimilarityComparison(
    current: GalleryPhoto,
    references: List<GalleryPhoto>,
    isCurrent: (GalleryPhoto) -> Boolean,
    onClose: () -> Unit,
    currentLabel: String = "A · current",
    actions: ComparisonActions? = null,
    handleSystemBack: Boolean = true,
    viewState: ComparisonViewState? = null
) {
    BackHandler(enabled = handleSystemBack, onBack = onClose)
    val localState = remember { ComparisonViewState() }
    val viewing = (viewState ?: localState).forAnchor(current)
    val referenceIndex = references.indexOfFirst { it == viewing.reference }.coerceAtLeast(0)
    var held by remember(current, references, referenceIndex) { mutableStateOf(false) }
    var keyboardHeld by remember(current, references, referenceIndex) { mutableStateOf(false) }
    var holdFocused by remember { mutableStateOf(false) }
    var accessiblePreview by remember(current, references, referenceIndex) { mutableIntStateOf(0) }
    var transform by viewing::transform
    var sideBySide by viewing::sideBySide
    var showDifferences by viewing::showDifferences
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active = windowFocused && lifecycleState == Lifecycle.State.RESUMED
    val latestIsCurrent by rememberUpdatedState(isCurrent)
    val latestClose by rememberUpdatedState(onClose)
    val reference = references.getOrNull(referenceIndex)
    if (reference == null || !isCurrent(current) || !isCurrent(reference)) {
        // Avoid retaining either decoded image across an invalidated snapshot.
        LaunchedEffect(current, reference) { onClose() }
        return
    }
    SideEffect { if (viewing.reference != reference) viewing.reference = reference }
    var actionSelection by remember(current, reference) { mutableStateOf<Set<String>?>(null) }
    var retry by remember(current, reference) { mutableIntStateOf(0) }
    var infoPhoto by remember(current, reference) { mutableStateOf<GalleryPhoto?>(null) }
    var showInfoMenu by remember(current, reference) { mutableStateOf(false) }
    val firstThumb = rememberGalleryBitmap(current.uri, 1024, current)
    val secondThumb = rememberGalleryBitmap(reference.uri, 1024, reference)
    val singleViewport = if (sideBySide) IntSize.Zero else viewport
    val firstOriginal = rememberOriginalFrame(current, singleViewport, retry = retry)
    val secondOriginal = rememberOriginalFrame(reference, singleViewport, retry = retry)
    val first = firstOriginal.frame?.let { GalleryBitmapState(it.bitmap, false) } ?: firstThumb
    val second = secondOriginal.frame?.let { GalleryBitmapState(it.bitmap, false) } ?: secondThumb
    var splitAStatus by remember(current, reference, sideBySide) { mutableStateOf(ComparisonOriginalStatus.LOADING) }
    var splitBStatus by remember(current, reference, sideBySide) { mutableStateOf(ComparisonOriginalStatus.LOADING) }
    val originalsReady = if (sideBySide) splitAStatus == ComparisonOriginalStatus.READY && splitBStatus == ComparisonOriginalStatus.READY
        else firstOriginal.frame != null && secondOriginal.frame != null
    val originalFailed = if (sideBySide) splitAStatus == ComparisonOriginalStatus.FAILED || splitBStatus == ComparisonOriginalStatus.FAILED
        else firstOriginal.failed || secondOriginal.failed
    val ready = first.bitmap != null && second.bitmap != null && active
    val showingReference = ready && (held || keyboardHeld || accessiblePreview != 0)
    LaunchedEffect(ready) {
        if (!ready) { held = false; keyboardHeld = false; accessiblePreview = 0 }
    }
    LaunchedEffect(accessiblePreview) {
        if (accessiblePreview != 0) { delay(1200); accessiblePreview = 0 }
    }
    val displayed = if (showingReference) reference else current
    val decoded = if (showingReference) second else first
    val bitmap = decoded.bitmap
    val latestBitmap by rememberUpdatedState(bitmap)
    val difference = rememberPairDifferences(current, reference, showDifferences && active,
        if (transform.zoom >= 2.5f) 768 else 384)
    val firstPan = first.bitmap?.let { transform.pan(it.width, it.height, viewport) } ?: Offset.Zero
    val secondPan = second.bitmap?.let { transform.pan(it.width, it.height, viewport) } ?: Offset.Zero
    val firstDetail = rememberOriginalFrame(current, singleViewport, transform.zoom, firstPan, detail = true, retry = retry)
    val secondDetail = rememberOriginalFrame(reference, singleViewport, transform.zoom, secondPan, detail = true, retry = retry)

    fun applyTransform(centroid: Offset, ratio: Float, movement: Offset) {
        val image = latestBitmap ?: return
        transform = transform.apply(image.width, image.height, viewport, centroid, ratio, movement)
    }
    fun toggleZoom(point: Offset) =
        applyTransform(point, (if (transform.zoom > 1f) 1f else 2.5f) / transform.zoom, Offset.Zero)
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()
        .semantics { testTagsAsResourceId = true }
        .testTag("similarityComparison")) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            NavigateBackButton(onClose, onDarkSurface = false)
            Column(Modifier.weight(1f)) {
                Text("Compare photos", style = MaterialTheme.typography.titleMedium)
                Text(if (showingReference) "B · reference ${referenceIndex + 1}/${references.size}" else currentLabel,
                    color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelMedium)
                Text(displayed.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            Box {
                IconButton(onClick = { showInfoMenu = true }) {
                    Icon(Icons.Default.Info, contentDescription = "A/B photo information")
                }
                DropdownMenu(showInfoMenu, onDismissRequest = { showInfoMenu = false }) {
                    DropdownMenuItem(text = { Text("A info") },
                        onClick = { showInfoMenu = false; infoPhoto = current })
                    DropdownMenuItem(text = { Text("B info") },
                        onClick = { showInfoMenu = false; infoPhoto = reference })
                }
            }
        }
        if (sideBySide) {
            Row(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                ComparisonSidePane(current, "A", transform, { transform = it },
                    { infoPhoto = current }, Modifier.weight(1f).fillMaxHeight(),
                    difference.maps?.first?.takeIf { originalsReady }, { splitAStatus = it })
                ComparisonSidePane(reference, "B", transform, { transform = it },
                    { infoPhoto = reference }, Modifier.weight(1f).fillMaxHeight(),
                    difference.maps?.second?.takeIf { originalsReady }, { splitBStatus = it })
            }
        } else Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp)
            .clipToBounds().background(PhotoStage)
            .onSizeChanged { viewport = it }
            .testTag("comparisonPhoto:${displayed.uri}")
            .semantics {
                customActions = listOf(CustomAccessibilityAction(
                    if (transform.zoom > 1f) "Reset zoom" else "Zoom in"
                ) {
                    if (bitmap == null) false else {
                        toggleZoom(Offset(viewport.width / 2f, viewport.height / 2f)); true
                    }
                })
            }
            .pointerInput(current, reference, displayed, viewport, active) {
                detectPhotoGestures(
                    canStart = { active && latestBitmap != null },
                    isZoomed = { transform.zoom > 1f },
                    delegateFitDrag = true, onTransform = ::applyTransform,
                    onDoubleTap = ::toggleZoom, onHold = { infoPhoto = displayed }
                )
            }) {
            GalleryBitmap(decoded, Modifier.fillMaxSize().graphicsLayer {
                // Read the shared transform once during the layer update. Pan
                // must not be a composition-time value paired with a newer
                // draw-time zoom while a gesture or A/B switch is in flight.
                val applied = transform
                val pan = bitmap?.let { applied.pan(it.width, it.height, viewport) } ?: Offset.Zero
                scaleX = applied.zoom; scaleY = applied.zoom
                translationX = pan.x; translationY = pan.y
            }, ContentScale.Fit)
            OriginalDetailOverlay(
                (if (showingReference) secondDetail else firstDetail).frame, transform.zoom,
                if (showingReference) secondPan else firstPan, Modifier.fillMaxSize()
            )
            DifferenceOverlay((if (showingReference) difference.maps?.second else difference.maps?.first)
                ?.takeIf { originalsReady },
                (if (showingReference) secondOriginal else firstOriginal).frame?.bitmap, transform, viewport)
            OriginalDecodeRetry(
                (if (showingReference) secondOriginal else firstOriginal).failed ||
                    (if (showingReference) secondDetail else firstDetail).failed,
                { retry++ }, Modifier.align(Alignment.BottomCenter)
            )
        }
        val failedDecode = !first.loading && first.bitmap == null || !second.loading && second.bitmap == null
        val mapsReady = showDifferences && active && originalsReady && difference.maps != null && !difference.loading
        val differenceStatus = when {
            failedDecode -> "One photo is unavailable"
            !showDifferences -> if (actions == null) "Compare only" else "Local decisions only"
            originalFailed -> "Original unavailable · retry photo"
            !originalsReady -> "Loading original photos…"
            !active || difference.loading -> "Comparing…"
            difference.failed -> "Unable to compare · switch Differences off and on to retry"
            difference.maps == null -> "Reliable alignment unavailable"
            !difference.maps.hasChanges -> if (difference.maps.overlap < .999)
                "No visible differences in aligned area" else "No visible differences"
            difference.maps.overlap < .999 -> "Aligned area only · yellow to red"
            else -> "Yellow to red · increasing difference"
        }
        // Keep the two viewing controls together and let status wrap below them.
        // Requested is distinct from active: no selected chip for a failed map.
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = {
                sideBySide = !sideBySide
                held = false
                keyboardHeld = false
                accessiblePreview = 0
            }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text(if (sideBySide) "Hold view" else "Side by side")
            }
            FilterChip(selected = mapsReady, onClick = { showDifferences = !showDifferences },
                enabled = !failedDecode || showDifferences, label = { Text("Differences") },
                modifier = Modifier.testTag("comparisonDifferences").semantics {
                    stateDescription = when {
                        mapsReady -> "Active"
                        showDifferences -> "Requested · $differenceStatus"
                        else -> "Off"
                    }
                })
        }
        Text(differenceStatus, style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            color = if (failedDecode || originalFailed || difference.failed ||
                (showDifferences && originalsReady && active && !difference.loading && difference.maps == null))
                MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        if (actions != null) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { actionSelection = setOf(current.uri.toString()) }) {
                Text("A · Actions")
            }
            TextButton(onClick = { actionSelection = setOf(reference.uri.toString()) }) {
                Text("B · Actions")
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            // Direct pointer-down/up, not a click or long-press timeout.
            // Keyboard holds mirror touch; a screen reader's click is a short
            // timed preview because its activation has no down/up pair.
            if (!sideBySide) Surface(
                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    .testTag("compareToggle")
                    .semantics {
                        role = Role.Button
                        stateDescription = if (showingReference) "Showing B" else "Showing A"
                        if (!ready) disabled()
                        else onClick(label = "Preview B briefly") {
                            if (isCurrent(current) && isCurrent(reference)) {
                                accessiblePreview++; true
                            } else { onClose(); false }
                        }
                    }
                    .onFocusChanged { holdFocused = it.isFocused; if (!it.isFocused) keyboardHeld = false }
                    .onKeyEvent { event ->
                        if (!ready || event.key !in listOf(Key.Spacebar, Key.Enter, Key.DirectionCenter)) false
                        else {
                            keyboardHeld = event.type == KeyEventType.KeyDown
                            true
                        }
                    }
                    .focusable(enabled = ready)
                    .pointerInput(current, reference, ready) {
                        if (ready) awaitEachGesture {
                            val down = awaitFirstDown()
                            if (!latestIsCurrent(current) || !latestIsCurrent(reference)) {
                                latestClose(); return@awaitEachGesture
                            }
                            down.consume()
                            accessiblePreview = 0
                            held = true
                            try { waitForUpOrCancellation()?.consume() }
                            finally { held = false }
                        }
                    },
                shape = RoundedCornerShape(24.dp),
                color = when {
                    !ready -> MaterialTheme.colorScheme.surfaceContainerHigh
                    showingReference -> MaterialTheme.colorScheme.primaryContainer
                    else -> MaterialTheme.colorScheme.primary
                },
                contentColor = when {
                    !ready -> MaterialTheme.colorScheme.onSurface.copy(alpha = .38f)
                    showingReference -> MaterialTheme.colorScheme.onPrimaryContainer
                    else -> MaterialTheme.colorScheme.onPrimary
                },
                border = if (ready && holdFocused) BorderStroke(2.dp, if (showingReference)
                    MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onPrimary) else null
            ) {
                Box(Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center) {
                    Text(if (showingReference) "Showing B" else "Hold to view B", textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelLarge)
                }
            }
            if (references.size > 1) {
                OutlinedButton(
                    onClick = {
                        val next = (referenceIndex + 1) % references.size
                        if (isCurrent(current) && isCurrent(references[next])) {
                            viewing.reference = references[next]
                            held = false
                            keyboardHeld = false
                            accessiblePreview = 0
                        } else onClose()
                    },
                    modifier = Modifier.weight(1f).testTag("compareNextReference"),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
                ) { Text("Next reference · ${referenceIndex + 1}/${references.size}") }
            }
        }
    }
    if (actions != null) actionSelection?.let { selection ->
        ComparisonActionDialog(listOf(current, reference), actions, selection,
            onClose = { actionSelection = null })
    }
    infoPhoto?.takeIf(isCurrent)?.let { item -> PhotoInfoSheet(item) { infoPhoto = null } }
}

private enum class ComparisonOriginalStatus { LOADING, READY, FAILED }

private data class DifferenceState(val maps: PairDifferences? = null, val loading: Boolean = false,
                                   val failed: Boolean = false)

@Composable
private fun rememberPairDifferences(a: GalleryPhoto, b: GalleryPhoto, enabled: Boolean, maxSide: Int): DifferenceState {
    val context = LocalContext.current
    return key(a, b, enabled, maxSide) {
        val state by produceState(DifferenceState(loading = enabled)) {
            if (enabled) {
                value = try {
                    DifferenceState(readPairDifferences(context.applicationContext, a, b, maxSide))
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { DifferenceState(failed = true) }
                catch (_: OutOfMemoryError) { DifferenceState(failed = true) }
            }
        }
        state
    }
}

@Composable
private fun DifferenceOverlay(mask: Bitmap?, photo: Bitmap?, transform: ComparisonTransform, viewport: IntSize) {
    if (mask == null || photo == null) return
    Image(mask.asImageBitmap(), contentDescription = null,
        modifier = Modifier.fillMaxSize().graphicsLayer {
            val pan = transform.pan(photo.width, photo.height, viewport)
            scaleX = transform.zoom; scaleY = transform.zoom
            translationX = pan.x; translationY = pan.y
        }, contentScale = ContentScale.Fit)
}

/** Both split panes share the same normalized focal transform. Each pane
 * maps that transform to its actual measured size, including mixed aspects. */
@Composable
private fun ComparisonSidePane(photo: GalleryPhoto, label: String, transform: ComparisonTransform,
    onTransform: (ComparisonTransform) -> Unit, onInfo: () -> Unit, modifier: Modifier,
    overlay: Bitmap? = null, onOriginalStatus: (ComparisonOriginalStatus) -> Unit = {}) {
    val latestTransform by rememberUpdatedState(transform)
    val latestUpdate by rememberUpdatedState(onTransform)
    val latestInfo by rememberUpdatedState(onInfo)
    var viewport by remember(photo) { mutableStateOf(IntSize.Zero) }
    var retry by remember(photo) { mutableIntStateOf(0) }
    val thumbnail = rememberGalleryBitmap(photo.uri, 1024, photo)
    val base = rememberOriginalFrame(photo, viewport, retry = retry)
    val originalStatus = when {
        base.failed -> ComparisonOriginalStatus.FAILED
        base.frame != null -> ComparisonOriginalStatus.READY
        else -> ComparisonOriginalStatus.LOADING
    }
    LaunchedEffect(photo, originalStatus) { onOriginalStatus(originalStatus) }
    val decoded = base.frame?.let { GalleryBitmapState(it.bitmap, false) } ?: thumbnail
    val bitmap = decoded.bitmap
    val latestBitmap by rememberUpdatedState(bitmap)
    val pan = bitmap?.let { transform.pan(it.width, it.height, viewport) } ?: Offset.Zero
    val detail = rememberOriginalFrame(photo, viewport, transform.zoom, pan, true, retry)
    fun change(centroid: Offset, ratio: Float, movement: Offset) {
        val image = latestBitmap ?: return
        latestUpdate(latestTransform.apply(image.width, image.height, viewport,
            centroid, ratio, movement))
    }
    fun toggleZoom(centroid: Offset) = change(centroid,
        (if (latestTransform.zoom > 1f) 1f else 2.5f) / latestTransform.zoom, Offset.Zero)
    Column(modifier) {
        Text("$label · ${photo.name}", modifier = Modifier.padding(4.dp), maxLines = 1,
            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().background(PhotoStage)
            .testTag("comparisonSplit:$label:${photo.uri}")
            .onSizeChanged { viewport = it }
            .semantics {
                contentDescription = "Photo $label: ${photo.name}"
                customActions = listOf(
                    CustomAccessibilityAction(if (transform.zoom > 1f) "Reset zoom" else "Zoom in") {
                        if (bitmap == null || viewport.width <= 0 || viewport.height <= 0) false else {
                            toggleZoom(Offset(viewport.width / 2f, viewport.height / 2f)); true
                        }
                    },
                    CustomAccessibilityAction("Photo information") { latestInfo(); true }
                )
            }
            .pointerInput(photo, viewport) {
                detectPhotoGestures(canStart = { latestBitmap != null }, isZoomed = { latestTransform.zoom > 1f },
                    delegateFitDrag = true, onTransform = ::change,
                    onDoubleTap = ::toggleZoom, onHold = { latestInfo() })
            }) {
            GalleryBitmap(decoded, Modifier.fillMaxSize().graphicsLayer {
                val applied = latestTransform
                val offset = bitmap?.let { applied.pan(it.width, it.height, viewport) } ?: Offset.Zero
                scaleX = applied.zoom; scaleY = applied.zoom
                translationX = offset.x; translationY = offset.y
            }, ContentScale.Fit)
            OriginalDetailOverlay(detail.frame, transform.zoom, pan, Modifier.fillMaxSize())
            DifferenceOverlay(overlay, base.frame?.bitmap, transform, viewport)
            OriginalDecodeRetry(base.failed || detail.failed, { retry++ }, Modifier.align(Alignment.BottomCenter))
        }
    }
}

/**
 * Keep the exact sharp neighbor below this purely decorative GPU layer.
 * Match the decorative raster to the physical blur radius, then expand it
 * to the same bounds. At a full swipe defocus this uses 1/16 of the viewport
 * pixels, with per-axis radius correction. Keep the inner effect layer static
 * during release: animate opacity on the existing outer placement layer,
 * which owns scaling, not on the RenderEffect node. The sharp neighbor and
 * outgoing photo stay at full resolution; no extra decode, bitmap, hit target
 * or accessibility node. The caller gates API 31+.
 */
@Composable
private fun SwipeDefocusedCopy(bitmap: Bitmap, radiusPx: Float, viewport: IntSize,
                               opacity: () -> Float) {
    if (viewport.width <= 0 || viewport.height <= 0) return
    val radiusX = swipeDefocusRasterRadius(radiusPx, viewport.width)
    val radiusY = swipeDefocusRasterRadius(radiusPx, viewport.height)
    val effect = remember(radiusX, radiusY) {
        BlurEffect(radiusX, radiusY, TileMode.Decal)
    }
    Layout(
        modifier = Modifier.fillMaxSize(),
        content = {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.graphicsLayer {
                    renderEffect = effect
                    clip = true
                }.background(PhotoStage),
                contentScale = ContentScale.Fit
            )
        }
    ) { measurables, constraints ->
        // The parent is the bounded full-size photo viewport. A zero-sized
        // layout contains no visible decorative layer.
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val child = measurables.single().measure(Constraints.fixed(
            swipeDefocusRasterExtent(w, radiusPx), swipeDefocusRasterExtent(h, radiusPx)
        ))
        layout(w, h) {
            if (w > 0 && h > 0) {
                child.placeWithLayer(0, 0) {
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = w.toFloat() / child.width
                    scaleY = h.toFloat() / child.height
                    alpha = opacity()
                }
            }
        }
    }
}

// Each accepted decision owns its own layer clock. A retired composition
// retains its terminal transparent state until the live deck is rebound.
private class HorizontalSwipeExit(val start: Float, val end: Float, val initialSlope: Float) {
    var progress by mutableFloatStateOf(0f)
}

@Composable
fun SwipePhoto(
    photo: GalleryPhoto?,
    nextPhoto: GalleryPhoto?,
    leftName: String,
    rightName: String,
    onLeft: () -> Boolean,
    onRight: () -> Boolean,
    onNext: () -> Boolean,
    onPrevious: () -> Boolean,
    modifier: Modifier = Modifier,
    previousPhoto: GalleryPhoto? = null,
    onInfo: (GalleryPhoto) -> Unit = {},
    keepTrashMode: Boolean = true,
    onRetiringPhoto: (GalleryPhoto?) -> Unit = {},
    emptyContent: @Composable BoxScope.() -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    val debugMotion = (LocalContext.current.applicationInfo.flags and
        android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

    // The decision is submitted on pointer release, before the animation can be
    // cancelled by navigation/lifecycle. Keep the outgoing frame visible while
    // Compose re-renders the next database-backed photo.
    val newestPhoto by rememberUpdatedState(photo)
    val newestLeftName by rememberUpdatedState(leftName)
    val newestRightName by rememberUpdatedState(rightName)
    val latestLeft by rememberUpdatedState(onLeft)
    val latestRight by rememberUpdatedState(onRight)
    val latestNextBrowse by rememberUpdatedState(onNext)
    val latestPreviousBrowse by rememberUpdatedState(onPrevious)
    val latestInfo by rememberUpdatedState(onInfo)
    val latestRetiring by rememberUpdatedState(onRetiringPhoto)
    DisposableEffect(Unit) { onDispose { latestRetiring(null) } }
    var visiblePhoto by remember { mutableStateOf(photo) }
    var visibleNext by remember { mutableStateOf(nextPhoto) }
    var visiblePrevious by remember { mutableStateOf(previousPhoto) }
    var visibleLeftName by remember { mutableStateOf(leftName) }
    var visibleRightName by remember { mutableStateOf(rightName) }
    var departing by remember { mutableStateOf(false) }
    var retiringBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var returning by remember { mutableStateOf(false) }
    var cardWidthPx by remember { mutableFloatStateOf(1f) }
    var cardHeightPx by remember { mutableFloatStateOf(1f) }
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }
    var dragAxis by remember { mutableStateOf<SwipeAxis?>(null) }
    // Visual identity only: a stale drag cannot label a replacement photo or pair.
    var choiceOwner by remember { mutableStateOf<Triple<GalleryPhoto, String, String>?>(null) }
    val release = remember { Animatable(0f) }
    // A single horizontal clock controls travel, opacity and neighbor focus.
    // Even a drag already past the exit distance can finish the fade.
    var horizontalExit by remember { mutableStateOf<HorizontalSwipeExit?>(null) }
    val releaseY = remember { Animatable(0f) }
    val latestNext by rememberUpdatedState(nextPhoto)
    val latestPrevious by rememberUpdatedState(previousPhoto)

    fun boundedVertical(raw: Float, height: Float): Float {
        val neighbor = if (raw < 0) latestNext else latestPrevious
        val limit = if (neighbor != null) height else height * 0.12f
        val resistance = if (neighbor != null) 1f else 0.25f
        return (raw * resistance).coerceIn(-limit, limit)
    }

    // Uncommitted gestures settle back without changing a photo or its queue.
    fun settleBack(velocity: Offset = Offset.Zero) {
        if (departing || returning) return
        val vertical = dragAxis == SwipeAxis.VERTICAL
        val animation = if (vertical) releaseY else release
        val start = if (vertical) boundedVertical(dragY, cardHeightPx) else
            if (dragAxis == SwipeAxis.HORIZONTAL) dragX else 0f
        if (abs(start) < 1f) {
            dragX = 0f
            dragY = 0f
            dragAxis = null
            return
        }
        returning = true
        scope.launch {
            try {
                animation.snapTo(start)
                dragX = 0f
                dragY = 0f
                dragAxis = null
                val axisVelocity = if (vertical) velocity.y else velocity.x
                // A reversed/released drag may naturally carry its inward velocity;
                // never let an unaccepted gesture coast farther out of view.
                val inwardVelocity = if (axisVelocity.isFinite() && start * axisVelocity < 0f)
                    axisVelocity.coerceIn(-abs(start) * 8f, abs(start) * 8f) else 0f
                animation.animateTo(
                    0f, initialVelocity = inwardVelocity,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMedium
                    )
                )
            } finally {
                returning = false
            }
        }
    }

    // Live cards follow the same composition as the callbacks. Only an accepted
    // departure is allowed to retain an earlier visual snapshot.
    val foreground = if (departing) visiblePhoto else photo
    val behind = if (departing) visibleNext else nextPhoto
    val previous = if (departing) visiblePrevious else previousPhoto
    val displayLeftName = if (departing) visibleLeftName else leftName
    val displayRightName = if (departing) visibleRightName else rightName

    // A small keyed deck preloads at most current/previous/next, and retains
    // the exact decoded neighbor as it becomes current. Catalog-record changes
    // invalidate the key, and SortDeckScreen keys the entire deck by permission.
    val decodedDeck = mutableMapOf<GalleryPhoto, GalleryBitmapState>()
    for (item in listOfNotNull(foreground, behind, previous).distinct()) {
        key(item) {
            decodedDeck[item] = rememberGalleryBitmap(item.uri, 1024, item)
        }
    }
    val foregroundDecoded = foreground?.let { decodedDeck[it] } ?: GalleryBitmapState()
    var zoom by remember(foreground) { mutableFloatStateOf(1f) }
    var pan by remember(foreground) { mutableStateOf(Offset.Zero) }
    var retry by remember(foreground) { mutableIntStateOf(0) }
    val viewport = IntSize(cardWidthPx.toInt(), cardHeightPx.toInt())
    val original = rememberOriginalFrame(foreground, viewport, retry = retry)
    val detailed = rememberOriginalFrame(foreground, viewport, zoom, pan, detail = true, retry = retry)
    val displayDecoded = if (departing && retiringBitmap != null) GalleryBitmapState(retiringBitmap, false)
        else original.frame?.let { GalleryBitmapState(it.bitmap, false) } ?: foregroundDecoded
    val latestBitmap by rememberUpdatedState(displayDecoded.bitmap)

    fun bound(candidate: Offset, scale: Float): Offset {
        val bitmap = latestBitmap ?: return Offset.Zero
        return boundedPhotoPan(candidate, scale, bitmap.width, bitmap.height, cardWidthPx, cardHeightPx)
    }
    fun transform(centroid: Offset, ratio: Float, movement: Offset) {
        if (latestBitmap == null) return
        val previous = zoom
        val nextZoom = (previous * ratio).coerceIn(1f, 5f)
        pan = bound(focalPan(pan, centroid, Offset(cardWidthPx / 2f, cardHeightPx / 2f),
            nextZoom / previous, movement), nextZoom)
        zoom = nextZoom
    }
    fun doubleTap(point: Offset) {
        if (latestBitmap == null) return
        val target = if (zoom > 1f) 1f else 2.5f
        transform(point, target / zoom, Offset.Zero)
    }
    val offsetY = (if (dragAxis == SwipeAxis.VERTICAL) boundedVertical(dragY, cardHeightPx) else 0f) + releaseY.value
    // The title and tint retain the release-start appearance. Only the two
    // graphics layers observe the frame clock, avoiding a deck recomposition,
    // gradient rebuild and blur modifier replacement for each release frame.
    val activeExit = horizontalExit
    val effectiveX = activeExit?.start
        ?: ((if (dragAxis == SwipeAxis.HORIZONTAL) dragX else 0f) + release.value)
    val cornerShape = remember(effectiveX, cardWidthPx) {
        RoundedCornerShape((18f * (abs(effectiveX) / (cardWidthPx.coerceAtLeast(1f) * .10f)).coerceIn(0f, 1f)).dp)
    }
    val horizontalFeedback = abs(effectiveX) > 12f &&
        (departing || returning || dragAxis == SwipeAxis.HORIZONTAL)
    val neighborDefocus = if (offsetY == 0f && zoom <= 1f && horizontalFeedback)
        swipeNeighborDefocus(effectiveX, cardWidthPx) else 0f


    var viewportTop by remember { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    val safeTop = WindowInsets.statusBars.getTop(density).toFloat()
    // The trailing upper corner rises as the card turns. Keep its title clear
    // of system UI even when a caller supplies a full-screen viewport.
    val risePx = cardWidthPx * .5f * kotlin.math.sin(
        Math.toRadians(SWIPE_CARD_MAX_TILT_DEGREES.toDouble())).toFloat()
    val titleTop = with(density) {
        val overlap = (safeTop - viewportTop).coerceAtLeast(0f)
        val base = if (overlap > 0f) maxOf(24.dp.toPx() + overlap, cardHeightPx * .10f)
            else 24.dp.toPx()
        (base + risePx).toDp()
    }
    Box(modifier.background(PhotoStage).clipToBounds().onGloballyPositioned {
        viewportTop = it.positionInWindow().y
    }) {
        // Keep this deck mounted when the last decision changes photo to null.
        // The empty state may appear behind the outgoing card, never replace it mid-flight.
        if (photo == null) emptyContent()
        val neighbor = if (offsetY > 0f) previous else behind
        if (neighbor != null) {
            val neighborDecoded = decodedDeck.getValue(neighbor)
            // Keep the decoded sharp neighbor mounted once. During a
            // horizontal drag/release reuse a single fixed-radius GPU effect
            // and dissolve its decorative copy rather than allocate a new
            // RenderEffect and rebuild the full-screen blur on every frame.
            val neighborBitmap = neighborDecoded.bitmap
            val radiusPx = with(density) { SWIPE_NEXT_BLUR_DP.dp.toPx() }
            val defocus = neighborDefocus > 0f && android.os.Build.VERSION.SDK_INT >= 31
            Box(Modifier.fillMaxSize().graphicsLayer {
                translationY = when {
                    offsetY < 0f -> offsetY + size.height
                    offsetY > 0f -> offsetY - size.height
                    else -> 0f
                }
            }) {
                GalleryBitmap(neighborDecoded, Modifier.fillMaxSize(),
                    ContentScale.Fit, kind = neighbor.kind)
                if (defocus && neighborBitmap != null) {
                    SwipeDefocusedCopy(neighborBitmap, radiusPx, viewport) {
                        neighborDefocus * (activeExit?.let { swipeReleaseDefocusOpacity(it.progress) } ?: 1f)
                    }
                }
            }
        }
        // Derive the visible title and the stable viewport's accessible drag
        // state from one owner-checked value. The moving Text may be omitted
        // from Android's clipped/rotated virtual accessibility subtree.
        val isRight = effectiveX > 0f
        val tint = if (!keepTrashMode) PairDestinationTint else if (isRight) Color(0xFF126E40) else Color(0xFFB32632)
        val ownerMatches = choiceOwner?.let {
            it.first == foreground && it.second == displayLeftName && it.third == displayRightName
        } == true
        val choiceAlpha = if (horizontalFeedback && offsetY == 0f && zoom <= 1f &&
            latestBitmap != null && ownerMatches) {
            swipeChoiceOpacity(effectiveX, cardWidthPx)
        } else 0f
        val activeChoiceName = if (choiceAlpha > 0f) {
            if (isRight) displayRightName else displayLeftName
        } else null
        if (foreground != null) Box(
            Modifier.fillMaxSize()
                .onSizeChanged {
                    cardWidthPx = it.width.toFloat().coerceAtLeast(1f)
                    cardHeightPx = it.height.toFloat().coerceAtLeast(1f)
                    pan = bound(pan, zoom)
                }
                .testTag("sortPhoto:${foreground.uri}")
                .semantics {
                    // Report the actual viewport state, not the queued next
                    // photo visible behind an outgoing or returning card.
                    stateDescription = when {
                        departing || returning || newestPhoto != foreground ||
                            newestLeftName != displayLeftName || newestRightName != displayRightName -> "Settling"
                        dragAxis != null || dragX != 0f || dragY != 0f ->
                            activeChoiceName?.let { "Dragging: $it" } ?: "Dragging"
                        zoom > 1f -> "Zoomed"
                        latestBitmap == null -> "Photo loading"
                        else -> "Ready to swipe"
                    }
                    onLongClick(label = if (foreground.kind == MediaKind.VIDEO) "Video information" else "Photo information") {
                        if (newestPhoto == foreground && !departing && !returning) { latestInfo(foreground); true }
                        else false
                    }
                    fun actionable() = newestPhoto == foreground && !departing && !returning
                    customActions = buildList {
                        add(CustomAccessibilityAction(if (zoom > 1f) "Reset zoom" else "Zoom in") {
                            if (!actionable() || latestBitmap == null) false else {
                                doubleTap(Offset(cardWidthPx / 2f, cardHeightPx / 2f))
                                true
                            }
                        })
                        if (zoom <= 1f) {
                            add(CustomAccessibilityAction("Swipe left: $displayLeftName") {
                                actionable() && latestBitmap != null && latestLeft()
                            })
                            add(CustomAccessibilityAction("Swipe right: $displayRightName") {
                                actionable() && latestBitmap != null && latestRight()
                            })
                            if (latestNext != null) add(CustomAccessibilityAction("Next photo") {
                                actionable() && latestNextBrowse()
                            })
                            if (latestPrevious != null) add(CustomAccessibilityAction("Previous photo") {
                                actionable() && latestPreviousBrowse()
                            })
                        }
                    }
                }
                .pointerInput(foreground, displayLeftName, displayRightName) {
                    var gestureStarted = false
                    var decodedAtStart = false
                    fun matchesCurrent() = newestPhoto == foreground &&
                        newestLeftName == displayLeftName && newestRightName == displayRightName
                    detectPhotoGestures(
                        canStart = { !departing && !returning && matchesCurrent() },
                        isZoomed = { zoom > 1f },
                        delegateFitDrag = false,
                        onSwipeStart = {
                            gestureStarted = !departing && !returning && matchesCurrent()
                            decodedAtStart = gestureStarted && latestBitmap != null
                            if (gestureStarted) {
                                choiceOwner = if (decodedAtStart) Triple(foreground, displayLeftName, displayRightName) else null
                                dragX = 0f
                                dragY = 0f
                                dragAxis = null
                            }
                        },
                        onSwipeRelease = { velocity ->
                            if (!gestureStarted) {
                                // A new pointer may arrive during an earlier release.
                            } else if (!departing && !returning && !matchesCurrent()) {
                                settleBack(velocity)
                            } else if (!departing && !returning) {
                                val action = SwipeGesturePolicy.classify(
                                    dragX, dragY, size.width.toFloat(), size.height.toFloat(), dragAxis
                                )
                                when (action) {
                                    SwipeRelease.LEFT, SwipeRelease.RIGHT -> {
                                        val right = action == SwipeRelease.RIGHT
                                        val startX = dragX
                                        val exitDistance = maxOf(abs(startX), swipeCardExitDistance(
                                            size.width.toFloat(), size.height.toFloat()
                                        ))
                                        val targetX = if (right) exitDistance else -exitDistance
                                        // Never queue an image the user could not see at gesture start.
                                        val accepted = decodedAtStart && latestBitmap != null &&
                                            if (right) latestRight() else latestLeft()
                                        if (accepted) {
                                            visiblePhoto = foreground
                                            visibleNext = latestNext
                                            visiblePrevious = latestPrevious
                                            visibleLeftName = displayLeftName
                                            visibleRightName = displayRightName
                                            val exit = HorizontalSwipeExit(startX, targetX, swipeReleaseSlope(startX, targetX, velocity.x))
                                            horizontalExit = exit
                                            retiringBitmap = latestBitmap
                                            departing = true
                                            latestRetiring(foreground)
                                            dragX = 0f
                                            dragY = 0f
                                            dragAxis = null
                                            scope.launch {
                                                val started = android.os.SystemClock.uptimeMillis()
                                                var samples = 0
                                                var firstMs = -1L
                                                var middleMs = -1L
                                                val sampleTimes = if (debugMotion) LongArray(16) else null
                                                val sampleProgress = if (debugMotion) FloatArray(16) else null
                                                try {
                                                    animateVisibleProgress(SWIPE_RELEASE_MS) {
                                                        exit.progress = it
                                                        if (debugMotion) {
                                                            val elapsed = android.os.SystemClock.uptimeMillis() - started
                                                            if (samples < 16) {
                                                                sampleTimes!![samples] = elapsed
                                                                sampleProgress!![samples] = it
                                                            }
                                                            samples++
                                                            if (firstMs < 0 && it > 0f) firstMs = elapsed
                                                            if (middleMs < 0 && it >= .5f) middleMs = elapsed
                                                        }
                                                    }
                                                } finally {
                                                    if (debugMotion) android.util.Log.i("SPC_M07_GESTURE",
                                                        "real-release clock right=$right frames=$samples firstMs=$firstMs " +
                                                            "middleMs=$middleMs elapsedMs=" +
                                                            (android.os.SystemClock.uptimeMillis() - started) +
                                                            " completed=" + (exit.progress >= 1f) +
                                                            " timeline=" + (0 until minOf(samples, 16)).joinToString(",") {
                                                                "${sampleTimes!![it]}:${sampleProgress!![it]}"
                                                            })
                                                    // Rebind the live photo and clear the whole visual
                                                    // transaction together, with no opaque reset frame.
                                                    exit.progress = 1f
                                                    departing = false
                                                    horizontalExit = null
                                                    retiringBitmap = null
                                                    latestRetiring(null)
                                                }
                                            }
                                        } else {
                                            settleBack(velocity)
                                        }
                                    }
                                    SwipeRelease.NEXT, SwipeRelease.PREVIOUS -> {
                                        val forward = action == SwipeRelease.NEXT
                                        val neighbor = if (forward) latestNext else latestPrevious
                                        val height = size.height.toFloat()
                                        val startY = boundedVertical(dragY, height)
                                        if (neighbor != null && (if (forward) latestNextBrowse() else latestPreviousBrowse())) {
                                            visiblePhoto = foreground
                                            visibleNext = latestNext
                                            visiblePrevious = latestPrevious
                                            visibleLeftName = displayLeftName
                                            visibleRightName = displayRightName
                                            retiringBitmap = latestBitmap
                                            departing = true
                                            latestRetiring(foreground)
                                            scope.launch {
                                                try {
                                                    releaseY.snapTo(startY)
                                                    dragX = 0f
                                                    dragY = 0f
                                                    dragAxis = null
                                                    releaseY.animateTo(if (forward) -height else height,
                                                        animationSpec = tween(220, easing = OrganizerMotion.exit))
                                                    releaseY.snapTo(0f)
                                                } finally {
                                                    departing = false
                                                    retiringBitmap = null
                                                    latestRetiring(null)
                                                }
                                            }
                                        } else settleBack(velocity)
                                    }
                                    SwipeRelease.CANCEL -> settleBack(velocity)
                                }
                            }
                        },
                        onSwipeCancel = { settleBack() },
                        onSwipeInterrupted = {
                            gestureStarted = false
                            choiceOwner = null
                            dragX = 0f
                            dragY = 0f
                            dragAxis = null
                        },
                        onSwipeMotion = { amount ->
                            if (gestureStarted && !departing && !returning) {
                                dragX += amount.x
                                dragY += amount.y
                                if (dragAxis == null) {
                                    dragAxis = SwipeGesturePolicy.axis(
                                        dragX, dragY, size.width.toFloat(), size.height.toFloat()
                                    )
                                }
                            }
                        },
                        onTransform = ::transform,
                        onDoubleTap = ::doubleTap,
                        onHold = { if (matchesCurrent()) latestInfo(foreground) }
                    )
                }
        ) {
            // Pointer coordinates belong to the fixed viewport above, never to
            // the translating/rotating card below.
            Box(
                Modifier.fillMaxSize()
                    .graphicsLayer {
                        val offset = activeExit?.let {
                            it.start + (it.end - it.start) * swipeReleaseTravel(it.progress, it.initialSlope)
                        } ?: effectiveX
                        translationX = offset
                        translationY = offsetY
                        rotationZ = (offset / size.width.coerceAtLeast(1f) * SWIPE_CARD_MAX_TILT_DEGREES)
                            .coerceIn(-SWIPE_CARD_MAX_TILT_DEGREES, SWIPE_CARD_MAX_TILT_DEGREES)
                        // One composited layer fades image, letterbox, tint and
                        // label together only after the classification was accepted.
                        alpha = activeExit?.let { swipeDepartureOpacity(it.progress) } ?: 1f
                        clip = effectiveX != 0f
                        // Radius grows from zero rather than snapping at the first pixel.
                        shape = cornerShape
                    }
                    .background(PhotoStage)
            ) {
                GalleryBitmap(displayDecoded, Modifier.fillMaxSize().graphicsLayer {
                    scaleX = zoom
                    scaleY = zoom
                    translationX = pan.x
                    translationY = pan.y
                }, ContentScale.Fit, kind = foreground.kind)
                OriginalDetailOverlay(detailed.frame, zoom, pan, Modifier.fillMaxSize())
                if (!departing && !returning && dragAxis == null) {
                    OriginalDecodeRetry(original.failed || detailed.failed, { retry++ },
                        Modifier.align(Alignment.BottomCenter))
                }
                val image = displayDecoded.bitmap
                if (choiceAlpha > 0f && image != null) {
                    val strength = choiceAlpha * (abs(effectiveX) / (cardWidthPx * .30f)).coerceIn(0f, 1f)
                    Box(Modifier.fillMaxSize().drawBehind {
                        val fit = swipeImageBounds(size.width, size.height, image.width, image.height)
                            ?: return@drawBehind
                        val top = Offset(fit.left, fit.top)
                        val extent = DrawSize(fit.width, fit.height)
                        val end = fit.top + fit.height
                        drawRect(Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = .26f * strength),
                            .30f to Color.Black.copy(alpha = .05f * strength),
                            .55f to Color.Transparent, startY = fit.top, endY = end
                        ), topLeft = top, size = extent)
                        drawRect(Brush.verticalGradient(
                            0f to tint.copy(alpha = .65f * strength),
                            .20f to tint.copy(alpha = .42f * strength),
                            .48f to tint.copy(alpha = .10f * strength),
                            .65f to Color.Transparent, startY = fit.top, endY = end
                        ), topLeft = top, size = extent)
                    })
                }
                // The exact name is painted ON the card. Its width/type do not
                // depend on drag distance. The trailing upper corner stays in
                // view longer; text, tint and photo share the same transform.
                if (activeChoiceName != null) {
                    val name = activeChoiceName
                    val ltr = LocalLayoutDirection.current == LayoutDirection.Ltr
                    val corner = if (isRight == ltr) Alignment.TopStart else Alignment.TopEnd
                    val maxWidth = with(LocalDensity.current) { (cardWidthPx * 0.52f).toDp() }
                    val labelTop = with(density) {
                        val fit = latestBitmap?.let { swipeImageBounds(cardWidthPx, cardHeightPx, it.width, it.height) }
                        // Keep the name near the image for wide photos, while retaining
                        // the trailing card corner and the status-bar-safe lower bound.
                        maxOf(titleTop, (fit?.top ?: 0f).toDp() - 36.dp)
                    }
                    Text(
                        name,
                        color = Color.White,
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                            shadow = Shadow(Color.Black.copy(alpha = 0.8f), Offset(0f, 1f), 5f)
                        ),
                        textAlign = if (isRight) TextAlign.Left else TextAlign.Right,
                        modifier = Modifier.align(corner)
                            .padding(top = labelTop, start = 16.dp, end = 16.dp)
                            .widthIn(max = minOf(280.dp, maxWidth))
                            .graphicsLayer { alpha = choiceAlpha }
                            .testTag("sortChoice:${foreground.uri}"),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
fun ZoomablePreview(
    uri: Uri,
    modifier: Modifier = Modifier,
    photoRevision: GalleryPhoto? = null,
    onInfo: () -> Unit = {},
    onZoomChanged: (Boolean) -> Unit = {}
) {
    val thumbnail = rememberGalleryBitmap(uri, 1024, photoRevision)
    var zoom by remember(uri, photoRevision) { mutableFloatStateOf(1f) }
    var pan by remember(uri, photoRevision) { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var retry by remember(uri, photoRevision) { mutableIntStateOf(0) }
    val original = rememberOriginalFrame(photoRevision, viewport, retry = retry)
    val detail = rememberOriginalFrame(photoRevision, viewport, zoom, pan, detail = true, retry = retry)
    val decoded = original.frame?.let { GalleryBitmapState(it.bitmap, false) } ?: thumbnail
    val bitmap = decoded.bitmap
    val latestBitmap by rememberUpdatedState(bitmap)
    val latestOnZoomChanged by rememberUpdatedState(onZoomChanged)
    val latestInfo by rememberUpdatedState(onInfo)

    fun bound(candidate: Offset, scale: Float): Offset {
        val image = latestBitmap ?: return Offset.Zero
        return boundedPhotoPan(candidate, scale, image.width, image.height,
            viewport.width.toFloat(), viewport.height.toFloat())
    }
    fun transform(centroid: Offset, ratio: Float, movement: Offset) {
        if (latestBitmap == null) return
        val previous = zoom
        val nextZoom = (previous * ratio).coerceIn(1f, 5f)
        pan = bound(focalPan(pan, centroid, Offset(viewport.width / 2f, viewport.height / 2f),
            nextZoom / previous, movement), nextZoom)
        zoom = nextZoom
        latestOnZoomChanged(zoom > 1f)
    }
    fun doubleTap(point: Offset) {
        if (latestBitmap == null) return
        val target = if (zoom > 1f) 1f else 2.5f
        transform(point, target / zoom, Offset.Zero)
    }

    // Fit-scale one-finger drags explicitly belong to the parent pager.
    // No transformable child competes with the pager for that same swipe.
    Box(
        modifier.clipToBounds().background(PhotoStage)
            .onSizeChanged { viewport = it; pan = bound(pan, zoom) }
            .semantics {
                onLongClick(label = if (photoRevision?.kind == MediaKind.VIDEO) "Video information" else "Photo information") { latestInfo(); true }
                customActions = listOf(CustomAccessibilityAction(
                    if (zoom > 1f) "Reset zoom" else "Zoom in"
                ) {
                    if (bitmap == null) false else {
                        doubleTap(Offset(viewport.width / 2f, viewport.height / 2f))
                        true
                    }
                })
            }
            .pointerInput(uri, photoRevision, viewport) {
                detectPhotoGestures(
                    canStart = { true },
                    isZoomed = { zoom > 1f },
                    delegateFitDrag = true,
                    onTransform = ::transform,
                    onDoubleTap = ::doubleTap,
                    onHold = { latestInfo() }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        GalleryBitmap(
            decoded,
            Modifier.fillMaxSize().graphicsLayer {
                scaleX = zoom
                scaleY = zoom
                translationX = pan.x
                translationY = pan.y
            },
            ContentScale.Fit, kind = photoRevision?.kind ?: MediaKind.PHOTO
        )
        OriginalDetailOverlay(detail.frame, zoom, pan, Modifier.fillMaxSize())
        OriginalDecodeRetry(original.failed || detail.failed, { retry++ },
            Modifier.align(Alignment.BottomCenter))
    }
}
