package com.marios.swipephotocleaner.ui

import android.graphics.Bitmap
import android.net.Uri
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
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
    val bitmap = rememberGalleryBitmap(uri, thumbnailPx, photoRevision)
    GalleryBitmap(bitmap, modifier, scale, placeholder)
}

// Key the state object itself, not just the producer coroutine. A new URI must
// never inherit the old decoded bitmap while its own load is outstanding.
// A changed catalog record for the same URI must also invalidate the bitmap;
// URI equality alone does not establish unchanged image content.
@Composable
private fun rememberGalleryBitmap(uri: Uri, thumbnailPx: Int, photoRevision: GalleryPhoto?): Bitmap? {
    val context = LocalContext.current
    return key(context, uri, thumbnailPx, photoRevision) {
        val bitmap by produceState<Bitmap?>(initialValue = null) {
            value = withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.loadThumbnail(
                    uri, Size(thumbnailPx, thumbnailPx), null
                )
                }.getOrNull()
            }
        }
        bitmap
    }
}

@Composable
private fun GalleryBitmap(
    bitmap: Bitmap?, modifier: Modifier, scale: ContentScale,
    placeholder: (@Composable () -> Unit)? = null
) {
    Box(modifier.background(Color(0xFF161616)), contentAlignment = Alignment.Center) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap!!.asImageBitmap(),
                contentDescription = "Photo",
                modifier = Modifier.fillMaxSize(),
                contentScale = scale
            )
        } else {
            if (placeholder != null) placeholder()
            else Text("Image unavailable", color = Color.White)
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
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    modifier: Modifier = Modifier,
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
    var visiblePhoto by remember { mutableStateOf(photo) }
    var visibleNext by remember { mutableStateOf(nextPhoto) }
    var visibleLeftName by remember { mutableStateOf(leftName) }
    var visibleRightName by remember { mutableStateOf(rightName) }
    var departing by remember { mutableStateOf(false) }
    var returning by remember { mutableStateOf(false) }
    var cardWidthPx by remember { mutableFloatStateOf(1f) }
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }
    var dragAxis by remember { mutableStateOf<SwipeAxis?>(null) }
    val release = remember { Animatable(0f) }

    // Uncommitted gestures settle back without changing a photo or its queue.
    fun settleBack() {
        if (departing || returning) return
        val startX = (if (dragAxis == SwipeAxis.HORIZONTAL) dragX else 0f) + release.value
        if (abs(startX) < 1f) {
            dragX = 0f
            dragY = 0f
            dragAxis = null
            return
        }
        returning = true
        scope.launch {
            try {
                release.snapTo(startX)
                dragX = 0f
                dragY = 0f
                dragAxis = null
                release.animateTo(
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
    val displayLeftName = if (departing) visibleLeftName else leftName
    val displayRightName = if (departing) visibleRightName else rightName
    val foregroundBitmap = if (foreground != null) rememberGalleryBitmap(foreground.uri, 1024, foreground) else null
    val latestBitmap by rememberUpdatedState(foregroundBitmap)
    val latestNext by rememberUpdatedState(nextPhoto)

    Box(modifier.background(Color.Black)) {
        // Keep this deck mounted when the last decision changes photo to null.
        // The empty state may appear behind the outgoing card, never replace it mid-flight.
        if (photo == null) emptyContent()
        if (behind != null) GalleryImage(behind.uri, Modifier.fillMaxSize(), photoRevision = behind)
        if (foreground != null) Box(
            Modifier.fillMaxSize()
                .onSizeChanged { cardWidthPx = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(foreground, displayLeftName, displayRightName) {
                    var gestureStarted = false
                    var decodedAtStart = false
                    fun matchesCurrent() = newestPhoto == foreground &&
                        newestLeftName == displayLeftName && newestRightName == displayRightName
                    detectDragGestures(
                        onDragStart = {
                            gestureStarted = !departing && !returning && matchesCurrent()
                            decodedAtStart = gestureStarted && latestBitmap != null
                            if (gestureStarted) {
                                dragX = 0f
                                dragY = 0f
                                dragAxis = null
                            }
                        },
                        onDragEnd = {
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
                                    SwipeRelease.NEXT -> {
                                        latestNextBrowse()
                                        dragX = 0f
                                        dragY = 0f
                                        dragAxis = null
                                    }
                                    SwipeRelease.PREVIOUS -> {
                                        latestPreviousBrowse()
                                        dragX = 0f
                                        dragY = 0f
                                        dragAxis = null
                                    }
                                    SwipeRelease.CANCEL -> settleBack()
                                }
                            }
                        },
                        onDragCancel = { settleBack() },
                        onDrag = { change, amount ->
                            change.consume()
                            if (gestureStarted && !departing && !returning) {
                                dragX += amount.x
                                dragY += amount.y
                                if (dragAxis == null) {
                                    dragAxis = SwipeGesturePolicy.axis(
                                        dragX, dragY, size.width.toFloat(), size.height.toFloat()
                                    )
                                }
                            }
                        }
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
                        rotationZ = (offset / size.width.coerceAtLeast(1f) * 11f)
                            .coerceIn(-11f, 11f)
                        // Reveal the next image as the outgoing card exits.
                        alpha = 1f - (abs(release.value) / size.width.coerceAtLeast(1f)) * 0.45f
                        shape = RoundedCornerShape(18.dp)
                        clip = abs(offset) > 8f
                    }
            ) {
                GalleryBitmap(foregroundBitmap, Modifier.fillMaxSize(), ContentScale.Fit)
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
                                if (isRight) "→" else "←",
                                color = Color.White,
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontSize = MaterialTheme.typography.titleLarge.fontSize * labelScale
                                ),
                                modifier = Modifier.padding(end = 6.dp)
                            )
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
    onZoomChanged: (Boolean) -> Unit = {}
) {
    val bitmap = rememberGalleryBitmap(uri, 2048, photoRevision)
    var zoom by remember(uri, photoRevision) { mutableFloatStateOf(1f) }
    var pan by remember(uri, photoRevision) { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val latestOnZoomChanged by rememberUpdatedState(onZoomChanged)

    fun boundedPan(candidate: Offset, scale: Float): Offset {
        val image = bitmap ?: return Offset.Zero
        if (viewport.width <= 0 || viewport.height <= 0 || scale <= 1f) return Offset.Zero
        val fit = minOf(viewport.width.toFloat() / image.width, viewport.height.toFloat() / image.height)
        val limitX = ((image.width * fit * scale - viewport.width) / 2f).coerceAtLeast(0f)
        val limitY = ((image.height * fit * scale - viewport.height) / 2f).coerceAtLeast(0f)
        return Offset(candidate.x.coerceIn(-limitX, limitX), candidate.y.coerceIn(-limitY, limitY))
    }

    // The pager owns one-finger horizontal navigation at fit scale. Pinch
    // remains available there; after zoom, one-finger movement pans only.
    val transform = rememberTransformableState { deltaZoom, deltaPan, _ ->
        zoom = (zoom * deltaZoom).coerceIn(1f, 5f)
        pan = boundedPan(pan + deltaPan, zoom)
        latestOnZoomChanged(zoom > 1f)
    }
    Box(
        modifier.clipToBounds().background(Color.Black)
            .onSizeChanged { viewport = it; pan = boundedPan(pan, zoom) }
            .transformable(transform, canPan = { zoom > 1f })
            .pointerInput(uri, photoRevision, bitmap, viewport) {
                detectTapGestures(onDoubleTap = { point ->
                    zoom = if (zoom > 1f) 1f else 2.5f
                    val center = Offset(viewport.width / 2f, viewport.height / 2f)
                    pan = boundedPan((center - point) * (zoom - 1f), zoom)
                    latestOnZoomChanged(zoom > 1f)
                })
            },
        contentAlignment = Alignment.Center
    ) {
        GalleryBitmap(
            bitmap,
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
