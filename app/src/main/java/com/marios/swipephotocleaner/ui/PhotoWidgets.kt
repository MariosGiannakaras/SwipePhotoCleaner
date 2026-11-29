package com.marios.swipephotocleaner.ui

import android.graphics.Bitmap
import android.net.Uri
import android.os.CancellationSignal
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import com.marios.swipephotocleaner.core.SwipeAxis
import com.marios.swipephotocleaner.core.SwipeGesturePolicy
import com.marios.swipephotocleaner.core.SwipeRelease
import com.marios.swipephotocleaner.data.GalleryPhoto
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
    GalleryBitmap(decoded, modifier, scale, placeholder)
}

// Key the state object itself, not just the producer coroutine. A new URI must
// never inherit the old decoded bitmap while its own load is outstanding.
// A changed catalog record for the same URI must also invalidate the bitmap;
// URI equality alone does not establish unchanged image content.
private data class GalleryBitmapState(val bitmap: Bitmap? = null, val loading: Boolean = true)

@Composable
private fun rememberGalleryBitmap(uri: Uri, thumbnailPx: Int, photoRevision: GalleryPhoto?): GalleryBitmapState {
    val context = LocalContext.current
    return key(context, uri, thumbnailPx, photoRevision) {
        val decoded by produceState(initialValue = GalleryBitmapState()) {
            val bitmap = withContext(Dispatchers.IO) {
                // A rapid swipe/scroll or permission-key change cancels the old
                // provider decode rather than leaving unused reads queued.
                suspendCancellableCoroutine<Bitmap?> { continuation ->
                    val signal = CancellationSignal()
                    continuation.invokeOnCancellation { runCatching { signal.cancel() } }
                    try {
                        if (continuation.isActive) {
                            val thumbnail = context.contentResolver.loadThumbnail(
                                uri, Size(thumbnailPx, thumbnailPx), signal
                            )
                            if (continuation.isActive) continuation.resume(thumbnail)
                        }
                    } catch (cancelled: CancellationException) {
                        continuation.cancel(cancelled)
                    } catch (_: Exception) {
                        if (continuation.isActive) continuation.resume(null)
                    } catch (_: OutOfMemoryError) {
                        if (continuation.isActive) continuation.resume(null)
                    }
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
    placeholder: (@Composable () -> Unit)? = null
) {
    Box(modifier.background(Color(0xFF161616)), contentAlignment = Alignment.Center) {
        val bitmap = decoded.bitmap
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "Photo",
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
            } else Text("Image unavailable", color = Color.White)
        }
    }
}

/**
 * Rapid A/B comparison without the sorting deck, gesture dispatcher or writes.
 * Decode only the current photo and one reference, at the same fit viewport;
 * switching between ready bitmaps does not start another provider read.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun SimilarityComparison(
    current: GalleryPhoto,
    references: List<GalleryPhoto>,
    isCurrent: (GalleryPhoto) -> Boolean,
    onClose: () -> Unit,
    currentLabel: String = "A · current"
) {
    BackHandler(onBack = onClose)
    var referenceIndex by remember(current, references) { mutableIntStateOf(0) }
    var showingReference by remember(current, references) { mutableStateOf(false) }
    val reference = references.getOrNull(referenceIndex)
    if (reference == null || !isCurrent(current) || !isCurrent(reference)) {
        // Avoid retaining either decoded image across an invalidated snapshot.
        LaunchedEffect(current, reference) { onClose() }
        return
    }
    val first = rememberGalleryBitmap(current.uri, 2048, current)
    val second = rememberGalleryBitmap(reference.uri, 2048, reference)
    val displayed = if (showingReference) reference else current
    val ready = !first.loading && !second.loading
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()
        .semantics { testTagsAsResourceId = true }
        .testTag("similarityComparison")) {
        Header("Compare photos", onBack = onClose, onDarkSurface = false)
        Text(if (showingReference) "B · reference ${referenceIndex + 1}/${references.size}"
            else currentLabel, Modifier.padding(horizontal = 16.dp),
            color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleMedium)
        Text(displayed.name, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        GalleryBitmap(if (showingReference) second else first,
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp)
                .clipToBounds().testTag("comparisonPhoto:${displayed.uri}"), ContentScale.Fit)
        Text("Compare only · nothing is sorted", Modifier.fillMaxWidth().padding(top = 8.dp),
            textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Button(
                enabled = ready,
                onClick = {
                    if (isCurrent(current) && isCurrent(reference)) showingReference = !showingReference
                    else onClose()
                },
                modifier = Modifier.weight(1f).testTag("compareToggle"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary,
                    disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                )
            ) { Text(if (showingReference) "Show A" else "Show B") }
            if (references.size > 1) {
                OutlinedButton(
                    onClick = {
                        val next = (referenceIndex + 1) % references.size
                        if (isCurrent(current) && isCurrent(references[next])) {
                            referenceIndex = next
                            showingReference = true
                        } else onClose()
                    },
                    modifier = Modifier.weight(1f).testTag("compareNextReference"),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
                ) { Text("Next reference") }
            }
        }
    }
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
    emptyContent: @Composable BoxScope.() -> Unit = {}
) {
    val scope = rememberCoroutineScope()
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
    var visiblePhoto by remember { mutableStateOf(photo) }
    var visibleNext by remember { mutableStateOf(nextPhoto) }
    var visiblePrevious by remember { mutableStateOf(previousPhoto) }
    var visibleLeftName by remember { mutableStateOf(leftName) }
    var visibleRightName by remember { mutableStateOf(rightName) }
    var departing by remember { mutableStateOf(false) }
    var returning by remember { mutableStateOf(false) }
    var cardWidthPx by remember { mutableFloatStateOf(1f) }
    var cardHeightPx by remember { mutableFloatStateOf(1f) }
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }
    var dragAxis by remember { mutableStateOf<SwipeAxis?>(null) }
    val release = remember { Animatable(0f) }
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
    fun settleBack() {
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
                animation.animateTo(
                    0f,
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
    val latestBitmap by rememberUpdatedState(foregroundDecoded.bitmap)
    var zoom by remember(foreground) { mutableFloatStateOf(1f) }
    var pan by remember(foreground) { mutableStateOf(Offset.Zero) }
    val detailed = if (zoom > 1f && foreground != null)
        rememberGalleryBitmap(foreground.uri, 2048, foreground) else null
    val displayDecoded = detailed?.takeIf { it.bitmap != null } ?: foregroundDecoded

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

    Box(modifier.background(Color.Black).clipToBounds()) {
        // Keep this deck mounted when the last decision changes photo to null.
        // The empty state may appear behind the outgoing card, never replace it mid-flight.
        if (photo == null) emptyContent()
        val neighbor = if (offsetY > 0f) previous else behind
        if (neighbor != null) {
            GalleryBitmap(
                decodedDeck.getValue(neighbor),
                Modifier.fillMaxSize().graphicsLayer {
                    translationY = when {
                        offsetY < 0f -> offsetY + size.height
                        offsetY > 0f -> offsetY - size.height
                        else -> 0f
                    }
                },
                ContentScale.Fit
            )
        }
        if (foreground != null) Box(
            Modifier.fillMaxSize()
                .onSizeChanged {
                    cardWidthPx = it.width.toFloat().coerceAtLeast(1f)
                    cardHeightPx = it.height.toFloat().coerceAtLeast(1f)
                    pan = bound(pan, zoom)
                }
                .semantics {
                    onLongClick(label = "Photo information") {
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
                                dragX = 0f
                                dragY = 0f
                                dragAxis = null
                            }
                        },
                        onSwipeRelease = {
                            if (!gestureStarted) {
                                // A new pointer may arrive during an earlier release.
                            } else if (!departing && !returning && !matchesCurrent()) {
                                settleBack()
                            } else if (!departing && !returning) {
                                val action = SwipeGesturePolicy.classify(
                                    dragX, dragY, size.width.toFloat(), size.height.toFloat(), dragAxis
                                )
                                when (action) {
                                    SwipeRelease.LEFT, SwipeRelease.RIGHT -> {
                                        val right = action == SwipeRelease.RIGHT
                                        val startX = dragX
                                        val targetX = if (right) size.width.toFloat()
                                            else -size.width.toFloat()
                                        // Never queue an image the user could not see at gesture start.
                                        val accepted = decodedAtStart && latestBitmap != null &&
                                            if (right) latestRight() else latestLeft()
                                        if (accepted) {
                                            visiblePhoto = foreground
                                            visibleNext = latestNext
                                            visiblePrevious = latestPrevious
                                            visibleLeftName = displayLeftName
                                            visibleRightName = displayRightName
                                            departing = true
                                            scope.launch {
                                                release.snapTo(startX)
                                                dragX = 0f
                                                dragY = 0f
                                                dragAxis = null
                                                release.animateTo(targetX, animationSpec = tween(220))
                                                release.snapTo(0f)
                                                departing = false
                                            }
                                        } else {
                                            settleBack()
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
                                            departing = true
                                            scope.launch {
                                                releaseY.snapTo(startY)
                                                dragX = 0f
                                                dragY = 0f
                                                dragAxis = null
                                                releaseY.animateTo(if (forward) -height else height, animationSpec = tween(220))
                                                releaseY.snapTo(0f)
                                                departing = false
                                            }
                                        } else settleBack()
                                    }
                                    SwipeRelease.CANCEL -> settleBack()
                                }
                            }
                        },
                        onSwipeCancel = { settleBack() },
                        onSwipeInterrupted = {
                            gestureStarted = false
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
                        val offset = (if (dragAxis == SwipeAxis.HORIZONTAL) dragX else 0f) + release.value
                        translationX = offset
                        translationY = offsetY
                        rotationZ = (offset / size.width.coerceAtLeast(1f) * 11f)
                            .coerceIn(-11f, 11f)
                        // Reveal the next image as the outgoing card exits.
                        alpha = 1f - (abs(release.value) / size.width.coerceAtLeast(1f)) * 0.45f
                        shape = RoundedCornerShape(18.dp)
                        clip = abs(offset) > 8f
                    }
            ) {
                GalleryBitmap(displayDecoded, Modifier.fillMaxSize().graphicsLayer {
                    scaleX = zoom
                    scaleY = zoom
                    translationX = pan.x
                    translationY = pan.y
                }, ContentScale.Fit)
                val effectiveX = (if (dragAxis == SwipeAxis.HORIZONTAL) dragX else 0f) + release.value
                // Vertical browsing remains visually neutral and never selects a destination.
                if (abs(effectiveX) > 12f && (departing || returning || dragAxis == SwipeAxis.HORIZONTAL)) {
                    val isRight = effectiveX > 0f
                    val tint = if (isRight) Color(0xFF188A4F) else Color(0xFFB32632)
                    val strength = (abs(effectiveX) / (cardWidthPx * 0.30f))
                        .coerceIn(0f, 1f)
                    Box(
                        Modifier.fillMaxSize().background(
                            Brush.verticalGradient(
                                0f to tint.copy(alpha = 0.65f * strength),
                                0.38f to tint.copy(alpha = 0.36f * strength),
                                0.72f to tint.copy(alpha = 0.13f * strength),
                                1f to tint.copy(alpha = 0.05f * strength)
                            )
                        ),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        // Fit the label to the remaining visible strip rather than
                        // translating a full-width row through the card's own clip.
                        // Reserve extra space for rotation near the top of the card.
                        val visibleFraction = (1f - abs(effectiveX) / cardWidthPx * 1.35f)
                            .coerceIn(0.30f, 1f)
                        val maxLabelShift = cardWidthPx * (1f - visibleFraction) / 2f
                        val labelShift = (-effectiveX * 0.65f)
                            .coerceIn(-maxLabelShift, maxLabelShift)
                        val labelScale = 0.65f + 0.35f * visibleFraction
                        Row(
                            Modifier.fillMaxWidth(visibleFraction).statusBarsPadding()
                                .padding(start = 8.dp, end = 8.dp, top = 64.dp)
                                .graphicsLayer { translationX = labelShift },
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                if (isRight) displayRightName else displayLeftName,
                                color = Color.White,
                                style = MaterialTheme.typography.headlineLarge.copy(
                                    fontSize = MaterialTheme.typography.headlineLarge.fontSize * labelScale,
                                    lineHeight = MaterialTheme.typography.headlineLarge.lineHeight * labelScale,
                                    fontWeight = FontWeight.ExtraBold,
                                    shadow = Shadow(
                                        color = Color.Black.copy(alpha = 0.65f),
                                        offset = Offset(0f, 2f),
                                        blurRadius = 7f
                                    )
                                ),
                                textAlign = TextAlign.Center,
                                modifier = Modifier.widthIn(max = 260.dp),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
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
    val decoded = rememberGalleryBitmap(uri, 2048, photoRevision)
    val bitmap = decoded.bitmap
    var zoom by remember(uri, photoRevision) { mutableFloatStateOf(1f) }
    var pan by remember(uri, photoRevision) { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val latestOnZoomChanged by rememberUpdatedState(onZoomChanged)
    val latestInfo by rememberUpdatedState(onInfo)

    fun bound(candidate: Offset, scale: Float): Offset {
        val image = bitmap ?: return Offset.Zero
        return boundedPhotoPan(candidate, scale, image.width, image.height,
            viewport.width.toFloat(), viewport.height.toFloat())
    }
    fun transform(centroid: Offset, ratio: Float, movement: Offset) {
        if (bitmap == null) return
        val previous = zoom
        val nextZoom = (previous * ratio).coerceIn(1f, 5f)
        pan = bound(focalPan(pan, centroid, Offset(viewport.width / 2f, viewport.height / 2f),
            nextZoom / previous, movement), nextZoom)
        zoom = nextZoom
        latestOnZoomChanged(zoom > 1f)
    }
    fun doubleTap(point: Offset) {
        if (bitmap == null) return
        val target = if (zoom > 1f) 1f else 2.5f
        transform(point, target / zoom, Offset.Zero)
    }

    // Fit-scale one-finger drags explicitly belong to the parent pager.
    // No transformable child competes with the pager for that same swipe.
    Box(
        modifier.clipToBounds().background(Color.Black)
            .onSizeChanged { viewport = it; pan = bound(pan, zoom) }
            .semantics {
                onLongClick(label = "Photo information") { latestInfo(); true }
                customActions = listOf(CustomAccessibilityAction(
                    if (zoom > 1f) "Reset zoom" else "Zoom in"
                ) {
                    if (bitmap == null) false else {
                        doubleTap(Offset(viewport.width / 2f, viewport.height / 2f))
                        true
                    }
                })
            }
            .pointerInput(uri, photoRevision, bitmap, viewport) {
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
            ContentScale.Fit
        )
    }
}
