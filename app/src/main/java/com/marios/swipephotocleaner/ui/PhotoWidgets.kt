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
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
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
    onLeft: () -> Unit,
    onRight: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    var dragX by remember(photo.uri) { mutableFloatStateOf(0f) }
    var dragY by remember(photo.uri) { mutableFloatStateOf(0f) }
    val release = remember(photo.uri) { Animatable(0f) }
    Box(modifier.background(Color.Black)) {
        if (nextPhoto != null) {
            GalleryImage(nextPhoto.uri, Modifier.fillMaxSize())
        }
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer {
                    translationX = dragX + release.value
                    alpha = 1f - (abs(release.value) / size.width.coerceAtLeast(1f)) * 0.65f
                }
                .pointerInput(photo.uri) {
                    detectDragGestures(
                        onDragEnd = {
                            val horizontal = abs(dragX) > size.width * 0.22f &&
                                abs(dragX) > abs(dragY)
                            if (horizontal) {
                                val right = dragX > 0f
                                val departure = if (right) size.width.toFloat() else -size.width.toFloat()
                                val startingX = dragX
                                scope.launch {
                                    release.snapTo(startingX)
                                    dragX = 0f
                                    dragY = 0f
                                    release.animateTo(departure, animationSpec = tween(190))
                                    if (right) onRight() else onLeft()
                                    release.snapTo(0f)
                                }
                            } else {
                                if (abs(dragY) > size.height * 0.12f) {
                                    if (dragY < 0f) onNext() else onPrevious()
                                }
                                dragX = 0f
                                dragY = 0f
                            }
                        },
                        onDragCancel = { dragX = 0f; dragY = 0f },
                        onDrag = { change, amount ->
                            change.consume()
                            dragX += amount.x
                            dragY += amount.y
                        }
                    )
                }
        ) {
            GalleryImage(photo.uri, Modifier.fillMaxSize())
            val effectiveX = dragX + release.value
            if (abs(effectiveX) > 12f) {
                val isRight = effectiveX > 0f
                Box(
                    Modifier.fillMaxSize().background(
                        (if (isRight) Color(0xFF145C99) else Color(0xFF943F45))
                            .copy(alpha = (abs(effectiveX) / 800f).coerceIn(0.10f, 0.43f))
                    ),
                    contentAlignment = if (isRight) Alignment.CenterEnd else Alignment.CenterStart
                ) {
                    Column(
                        Modifier.padding(26.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(if (isRight) "→" else "←", color = Color.White,
                            style = MaterialTheme.typography.headlineLarge)
                        Text(if (isRight) rightName else leftName,
                            color = Color.White, style = MaterialTheme.typography.titleMedium)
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
