package com.marios.swipephotocleaner.ui

import android.graphics.Bitmap
import android.net.Uri
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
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
    scale: ContentScale = ContentScale.Fit
) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(initialValue = null, uri, thumbnailPx) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.loadThumbnail(
                    uri, Size(thumbnailPx, thumbnailPx), null
                )
            }.getOrNull()
        }
    }
    Box(modifier.background(Color(0xFF161616)), contentAlignment = Alignment.Center) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap!!.asImageBitmap(),
                contentDescription = "Photo",
                modifier = Modifier.fillMaxSize(),
                contentScale = scale
            )
        } else {
            Text("Image unavailable", color = Color.White)
        }
    }
}

@Composable
fun SwipePhoto(
    photo: GalleryPhoto,
    nextPhoto: GalleryPhoto?,
    leftName: String,
    rightName: String,
    onLeft: () -> Boolean,
    onRight: () -> Boolean,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    // The decision is submitted on pointer release, before the animation can be
    // cancelled by navigation/lifecycle. Keep the outgoing frame visible while
    // Compose re-renders the next database-backed photo.
    val newestPhoto by rememberUpdatedState(photo)
    val newestNext by rememberUpdatedState(nextPhoto)
    val latestLeft by rememberUpdatedState(onLeft)
    val latestRight by rememberUpdatedState(onRight)
    val latestNextBrowse by rememberUpdatedState(onNext)
    val latestPreviousBrowse by rememberUpdatedState(onPrevious)
    var visiblePhoto by remember { mutableStateOf(photo) }
    var visibleNext by remember { mutableStateOf(nextPhoto) }
    var visibleLeftName by remember { mutableStateOf(leftName) }
    var visibleRightName by remember { mutableStateOf(rightName) }
    var departing by remember { mutableStateOf(false) }
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }
    val release = remember { Animatable(0f) }

    LaunchedEffect(photo.uri, nextPhoto?.uri, leftName, rightName, departing) {
        if (!departing) {
            visiblePhoto = photo
            visibleNext = nextPhoto
            visibleLeftName = leftName
            visibleRightName = rightName
        }
    }

    Box(modifier.background(Color.Black)) {
        val behind = visibleNext
        if (behind != null) GalleryImage(behind.uri, Modifier.fillMaxSize())
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer {
                    translationX = dragX + release.value
                    alpha = 1f - (abs(release.value) / size.width.coerceAtLeast(1f)) * 0.65f
                }
                .pointerInput(visiblePhoto.uri) {
                    detectDragGestures(
                        onDragEnd = {
                            if (!departing) {
                                val action = SwipeGesturePolicy.classify(
                                    dragX, dragY, size.width.toFloat(), size.height.toFloat()
                                )
                                when (action) {
                                    SwipeRelease.LEFT, SwipeRelease.RIGHT -> {
                                        val right = action == SwipeRelease.RIGHT
                                        val startX = dragX
                                        val targetX = if (right) size.width.toFloat()
                                            else -size.width.toFloat()
                                        val accepted = if (right) latestRight() else latestLeft()
                                        if (accepted) {
                                            departing = true
                                            scope.launch {
                                                release.snapTo(startX)
                                                dragX = 0f
                                                dragY = 0f
                                                release.animateTo(targetX, animationSpec = tween(190))
                                                visiblePhoto = newestPhoto
                                                visibleNext = newestNext
                                                release.snapTo(0f)
                                                departing = false
                                            }
                                        } else {
                                            dragX = 0f
                                            dragY = 0f
                                        }
                                    }
                                    SwipeRelease.NEXT -> {
                                        latestNextBrowse()
                                        dragX = 0f
                                        dragY = 0f
                                    }
                                    SwipeRelease.PREVIOUS -> {
                                        latestPreviousBrowse()
                                        dragX = 0f
                                        dragY = 0f
                                    }
                                    SwipeRelease.CANCEL -> {
                                        dragX = 0f
                                        dragY = 0f
                                    }
                                }
                            }
                        },
                        onDragCancel = {
                            dragX = 0f
                            dragY = 0f
                        },
                        onDrag = { change, amount ->
                            change.consume()
                            if (!departing) {
                                dragX += amount.x
                                dragY += amount.y
                            }
                        }
                    )
                }
        ) {
            GalleryImage(visiblePhoto.uri, Modifier.fillMaxSize())
            val effectiveX = dragX + release.value
            if (abs(effectiveX) > 12f) {
                val isRight = effectiveX > 0f
                Box(
                    Modifier.fillMaxSize().background(
                        (if (isRight) Color(0xFF145C99) else Color(0xFF943F45))
                            .copy(alpha = (abs(effectiveX) / 800f).coerceIn(0.10f, 0.43f))
                    ),
                    // The whole photo translates while dragged. Anchor the label on the
                    // *remaining visible* edge, not the departing screen edge.
                    contentAlignment = if (isRight) Alignment.CenterStart else Alignment.CenterEnd
                ) {
                    Column(
                        Modifier.padding(26.dp).widthIn(max = 180.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(if (isRight) "→" else "←", color = Color.White,
                            style = MaterialTheme.typography.headlineLarge)
                        Text(if (isRight) visibleRightName else visibleLeftName,
                            color = Color.White,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
fun ZoomablePreview(uri: Uri, modifier: Modifier = Modifier) {
    var zoom by remember(uri) { mutableFloatStateOf(1f) }
    var pan by remember(uri) { mutableStateOf(Offset.Zero) }
    val transform = rememberTransformableState { deltaZoom, deltaPan, _ ->
        zoom = (zoom * deltaZoom).coerceIn(1f, 5f)
        pan = if (zoom > 1f) pan + deltaPan else Offset.Zero
    }
    Box(modifier.background(Color.Black).transformable(transform), contentAlignment = Alignment.Center) {
        GalleryImage(
            uri,
            Modifier.fillMaxSize().graphicsLayer {
                scaleX = zoom
                scaleY = zoom
                translationX = pan.x
                translationY = pan.y
            },
            thumbnailPx = 2048
        )
    }
}
