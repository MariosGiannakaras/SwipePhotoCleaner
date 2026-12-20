package com.marios.swipephotocleaner.ui

import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.data.MediaAccess
import com.marios.swipephotocleaner.data.mediaReadAccess
import android.text.format.Formatter
import android.content.Intent
import android.content.ClipData
import android.media.MediaPlayer
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.marios.swipephotocleaner.data.GalleryPhoto
import com.marios.swipephotocleaner.data.isSvgMedia
import com.marios.swipephotocleaner.data.readSvg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.marios.swipephotocleaner.core.indexedMediaDateFields
import com.marios.swipephotocleaner.core.formatIndexedMediaDate
import java.time.ZoneId

private data class PhotoProbe(
    val loading: Boolean = true,
    val dimensions: IntSize? = null,
    val mimeType: String? = null,
    val vector: Boolean = false
)

/** UI-only state owned by the exact authorized preview route; no media handles. */
internal class VideoPreviewSession {
    var position by mutableFloatStateOf(0f)
    var muted by mutableStateOf(false)
    var completed by mutableStateOf(false)
}
internal class PhotoInfoSession {
    var playVideo by mutableStateOf(false)
    var video by mutableStateOf(VideoPreviewSession())
}

/** Read-only media details; an optional route-owned action records a local trash decision only. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalComposeUiApi::class)
@Composable
internal fun PhotoInfoSheet(photo: GalleryPhoto, session: PhotoInfoSession = remember(photo) { PhotoInfoSession() },
    onQueueTrash: (() -> Unit)? = null, onClose: () -> Unit) {
    val context = LocalContext.current
    val isVideo = photo.kind == MediaKind.VIDEO
    var playVideo by session::playVideo
    var viewerError by remember(photo) { mutableStateOf(false) }
    val probe by key(photo) {
        produceState(initialValue = PhotoProbe()) {
            value = withContext(Dispatchers.IO) {
                val mime = runCatching {
                    context.contentResolver.getType(photo.uri)?.takeIf { it.isNotBlank() }
                }.getOrNull()
                val vector = !isVideo && isSvgMedia(context.contentResolver, photo.uri, photo.name)
                val size = runCatching {
                    if (isVideo) {
                        val retriever = MediaMetadataRetriever()
                        try {
                            retriever.setDataSource(context, photo.uri)
                            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                            if (width != null && height != null && width > 0 && height > 0) IntSize(width, height) else null
                        } finally { retriever.release() }
                    } else if (vector) {
                        val document = readSvg(context.contentResolver, photo.uri)
                        IntSize(document.width, document.height)
                    } else {
                        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        context.contentResolver.openInputStream(photo.uri)?.use {
                            BitmapFactory.decodeStream(it, null, options)
                        }
                        if (options.outWidth > 0 && options.outHeight > 0)
                            IntSize(options.outWidth, options.outHeight) else null
                    }
                }.getOrNull()
                PhotoProbe(loading = false, dimensions = size, mimeType = mime, vector = vector)
            }
        }
    }
    val zone = ZoneId.systemDefault()
    val dateFields = indexedMediaDateFields(photo.captureMs, photo.modifiedMs, photo.addedMs)
        .map { (label, value) -> label to formatIndexedMediaDate(value, zone) }
    val fields = listOf(
        "Name" to photo.name,
        "Folder" to photo.path,
        "Storage volume" to photo.volume,
        "File size" to (if (photo.size > 0) Formatter.formatFileSize(context, photo.size) else "Unknown"),
        (if (isVideo) "Video resolution" else "Image resolution") to (if (probe.loading) "Loading…" else
            probe.dimensions?.let { if (probe.vector) "Vector · ${it.width} × ${it.height}" else "${it.width} × ${it.height} px" }
                ?: if (probe.vector) "Vector" else "Unavailable"),
        "Format" to (if (probe.loading) "Loading…" else probe.mimeType ?: "Unknown")
    )
    // Start expanded and keep the dismiss action outside the scroll area.
    // A tall metadata list or large fonts must never hide Done.
    // Reserve the status-bar region above the sheet. Its own window uses
    // contrast appropriate to the dimmed theme chrome behind it.
    ModalBottomSheet(onDismissRequest = onClose,
        modifier = Modifier.statusBarsPadding().semantics { testTagsAsResourceId = true },
        scrimColor = OrganizerPhotoSheetScrim,
        properties = ModalBottomSheetProperties(
            isAppearanceLightStatusBars = !LocalOrganizerDark.current,
            isAppearanceLightNavigationBars = !LocalOrganizerDark.current),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (isVideo) "Video information" else "Photo information", Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = onClose) { Text("Done") }
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                // Keep the destructive-looking local action away from Done.
                if (!isVideo && onQueueTrash != null) {
                    IconButton(onClick = onQueueTrash, modifier = Modifier.size(48.dp)
                        .testTag("photoInfoQueueTrash")) {
                        Icon(Icons.Default.Delete, contentDescription = "Queue for trash",
                            tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
                    }
                }
                if (isVideo) {
                    Text(photo.durationMs?.let { durationLabel(it) } ?: "Duration unknown",
                        Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { playVideo = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Play video") }
                }
                TextButton(onClick = {
                    viewerError = !openExternalViewer(context, photo)
                }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Open in external viewer") }
            }
            if (viewerError) Text("No viewer is available for this media.", color = MaterialTheme.colorScheme.error)
            Column(Modifier.weight(1f, fill = false).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val density = LocalDensity.current
                    val measurer = rememberTextMeasurer()
                    val labelStyle = MaterialTheme.typography.labelMedium
                    val valueStyle = MaterialTheme.typography.bodyMedium
                    fun widthOf(text: String, style: androidx.compose.ui.text.TextStyle) =
                        with(density) { measurer.measure(AnnotatedString(text), style = style,
                            softWrap = false, maxLines = 1).size.width.toDp() }
                    fun fits(group: List<Pair<String, String>>): Boolean {
                        val perField = (maxWidth - 8.dp * (group.size - 1)) / group.size
                        return maxWidth >= 310.dp && group.size > 1 && group.all {
                            maxOf(widthOf(it.first, labelStyle), widthOf(it.second, valueStyle)) <= perField
                        }
                    }
                    @Composable fun Field(value: Pair<String, String>, modifier: Modifier = Modifier) {
                        Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(value.first, style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(value.second, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(fields.take(1), fields.subList(1, 3), fields.subList(3, 6),
                            dateFields).forEachIndexed { index, group ->
                            if (fits(group)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    group.forEach { Field(it, Modifier.weight(1f)) }
                                }
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    group.forEach { Field(it, Modifier.fillMaxWidth()) }
                                }
                            }
                            if (index < 3) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
            }
        }
    }
    if (playVideo) VideoPlaybackDialog(photo, session.video) { playVideo = false; session.video = VideoPreviewSession() }
}

internal fun durationLabel(ms: Long): String {
    val seconds = ms / 1000L
    val minutes = seconds / 60L
    return if (minutes >= 60) "%d:%02d:%02d".format(minutes / 60, minutes % 60, seconds % 60)
        else "%d:%02d".format(minutes, seconds % 60)
}

/** Open only the explicitly selected URI with a read grant. */
private fun openExternalViewer(context: android.content.Context, photo: GalleryPhoto): Boolean {
    if (mediaReadAccess(context, photo.kind) == MediaAccess.DENIED) return false
    return runCatching {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            val fallback = if (photo.kind == MediaKind.VIDEO) "video/*" else "image/*"
            val exact = runCatching { context.contentResolver.getType(photo.uri) }.getOrNull()
                ?.takeIf { it.startsWith(fallback.substringBefore('*'), true) }
            setDataAndType(photo.uri, exact ?: fallback)
            clipData = ClipData.newRawUri("Selected media", photo.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Open media").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        })
        true
    }.getOrDefault(false)
}

/** Full-size, read-only video playback with explicit playback and seeking. */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun VideoPlaybackDialog(photo: GalleryPhoto, session: VideoPreviewSession = remember(photo) { VideoPreviewSession() }, onClose: () -> Unit) {
    val context = LocalContext.current
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    var player by remember(photo) { mutableStateOf<VideoView?>(null) }
    var engine by remember(photo) { mutableStateOf<MediaPlayer?>(null) }
    var ready by remember(photo) { mutableStateOf(false) }
    var playing by remember(photo) { mutableStateOf(false) }
    var completed by session::completed
    var failed by remember(photo) { mutableStateOf(false) }
    var externalFailed by remember(photo) { mutableStateOf(false) }
    var muted by session::muted
    var duration by remember(photo) { mutableIntStateOf(0) }
    var position by session::position
    var seeking by remember(photo) { mutableStateOf(false) }
    var retry by remember(photo) { mutableIntStateOf(0) }
    val resumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val allowed = mediaReadAccess(context, MediaKind.VIDEO) != MediaAccess.DENIED
    val active = resumed && allowed
    // Release the player on background, but retain the read-only route and
    // last position. Never automatically resume playback or bypass access.
    LaunchedEffect(resumed, allowed) { if (resumed && !allowed) onClose() }
    LaunchedEffect(ready, active, player, seeking) {
        if (ready && active && !seeking) while (true) {
            val view = player ?: break
            try {
                position = if (completed) duration.toFloat()
                    else view.currentPosition.toFloat().coerceIn(0f, duration.toFloat().coerceAtLeast(0f))
                playing = !completed && view.isPlaying
            } catch (_: Exception) { failed = true; ready = false; break }
            delay(250)
        }
    }
    if (!active) return
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false)) {
        OrganizerFullscreenDialogBars()
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()
            .semantics { testTagsAsResourceId = true }) {
            Header("Video preview", onClose, subtitle = photo.name)
            Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black).testTag("videoStage"),
                contentAlignment = Alignment.Center) {
                key(photo, retry) {
                    AndroidView(factory = { ctx ->
                        VideoView(ctx).apply {
                            player = this
                            setOnPreparedListener { media ->
                                if (player === this) {
                                    engine = media
                                    runCatching {
                                        duration = media.duration.coerceAtLeast(0)
                                        media.setVolume(if (muted) 0f else 1f, if (muted) 0f else 1f)
                                        // Request the first frame while paused rather than
                                        // leaving a black SurfaceView until Play is tapped.
                                        if (duration > 0) {
                                            val restore = if (completed) duration - 1
                                                else position.toInt().coerceIn(0, duration - 1)
                                            seekTo(restore.coerceAtLeast(1).coerceAtMost(duration - 1))
                                        }
                                        ready = true
                                    }.onFailure { failed = true; ready = false; playing = false }
                                }
                            }
                            setOnCompletionListener {
                                if (player === this) {
                                    completed = true; playing = false; position = duration.toFloat()
                                }
                            }
                            setOnErrorListener { _, _, _ ->
                                if (player === this) { failed = true; ready = false; playing = false }
                                true
                            }
                            runCatching { setVideoURI(photo.uri) }.onFailure { failed = true }
                        }
                    }, modifier = Modifier.fillMaxSize(), onReset = null,
                        onRelease = { view ->
                            if (player === view) {
                                if (ready && !completed && !seeking) {
                                    runCatching { view.currentPosition }.getOrNull()?.let { last ->
                                        // A detached VideoView can report zero after its surface
                                        // has been torn down; retain the last observed position.
                                        if (last > 0 || position == 0f)
                                            position = last.toFloat().coerceIn(0f, duration.toFloat().coerceAtLeast(0f))
                                    }
                                }
                                engine = null; player = null; ready = false; playing = false; seeking = false
                            }
                            runCatching { view.stopPlayback() }
                        },
                        update = {})
                }
                if (failed) Text("Video unavailable with current access.", color = Color.White)
                else if (!ready) CircularProgressIndicator(color = Color.White)
            }
            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                Slider(value = position.coerceIn(0f, duration.coerceAtLeast(1).toFloat()),
                    enabled = ready && duration > 0, valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
                    onValueChange = { seeking = true; position = it },
                    onValueChangeFinished = {
                        completed = false
                        runCatching { player?.seekTo(position.toInt()) }
                            .onFailure { failed = true; ready = false; playing = false }
                        seeking = false
                    })
                Text("${durationLabel(position.toLong())} / ${durationLabel(duration.toLong())}")
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    IconButton(enabled = ready, modifier = Modifier.size(48.dp).testTag("videoPlayPause").semantics {
                        contentDescription = if (playing) "Pause" else "Play"
                    }, onClick = {
                        runCatching {
                            player?.let {
                                if (it.isPlaying) it.pause()
                                else {
                                    if (completed) it.seekTo(0)
                                    completed = false
                                    it.start()
                                }
                                playing = it.isPlaying
                            }
                        }.onFailure { failed = true; ready = false; playing = false }
                    }) { Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = null) }
                    IconButton(enabled = ready, modifier = Modifier.size(48.dp).testTag("videoMute").semantics {
                        contentDescription = if (muted) "Unmute" else "Mute"
                    }, onClick = {
                        muted = !muted
                        val volume = if (muted) 0f else 1f
                        runCatching { engine?.setVolume(volume, volume) }
                            .onFailure { failed = true; ready = false; playing = false }
                    }) { Icon(if (muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = null) }
                    if (failed) TextButton(onClick = {
                        ready = false; failed = false; completed = false; playing = false
                        position = 0f; duration = 0; retry++
                    }) { Text("Retry") }
                    TextButton(onClick = { externalFailed = !openExternalViewer(context, photo) }) { Text("External viewer") }
                }
                if (externalFailed) Text("No external viewer could open this video.",
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
