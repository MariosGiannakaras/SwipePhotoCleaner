package com.marios.swipephotocleaner.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.currentCoroutineContext

/** One vocabulary for the few application-owned animations. Native Material
 * sheets, dialogs, and the continuous photo gestures keep their own physics.
 * Compose animation APIs respect the system MotionDurationScale. */
internal object OrganizerMotion {
    val exit = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
    val placement = CubicBezierEasing(0.77f, 0f, 0.175f, 1f)
    const val PRESS_MS = 160
    const val CHANGE_MS = 180
    const val SPLASH_ICON_MS = 1700L
    const val SPLASH_EXIT_MS = 300
    const val MISSING_SPLASH_SKIP_MS = 5000L
    // Bar backing only: independent of the native and Home animation clocks.
    // #245: a 900ms clear preceded seven low-contrast recorded frames.
    // Keep a bounded additional 600ms for delayed SystemUI glyph rendering.
    const val LAUNCH_BAR_HANDOFF_MS = 1500L
    const val HOME_GROUP_MS = 300
    const val HOME_STAGGER_MS = 70
    const val HOME_ENTRANCE_MS = HOME_GROUP_MS + 3 * HOME_STAGGER_MS
    const val HOME_OFFSET_DP = 8
    const val HOME_START_ALPHA = 0.20f
}

/**
 * Passive touch tracking: never consume events or delay the component's click.
 * Keyboard/a11y activation keeps native state feedback without a scale effect.
 */
@Composable
internal fun Modifier.organizerPressScale(
    source: MutableInteractionSource,
    enabled: Boolean = true
): Modifier {
    var touched by remember { mutableStateOf(false) }
    val pressed by source.collectIsPressedAsState()
    val scale = animateFloatAsState(
        if (enabled && touched && pressed) 0.97f else 1f,
        tween(OrganizerMotion.PRESS_MS, easing = OrganizerMotion.exit), label = "touch press"
    )
    return pointerInput(enabled) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            try {
                touched = down.type == PointerType.Touch
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                    if (event.changes.none { it.id == down.id && it.pressed } ||
                        event.changes.count { it.pressed } > 1) break
                }
            } finally { touched = false }
        }
    }.graphicsLayer { scaleX = scale.value; scaleY = scale.value }
}

/** A single bounded state layer for application-owned clickable surfaces.
 * Ordinary Material Buttons retain their native ripple, so never stack two
 * indications. The semantic click remains foundation's accessible click. */
@Composable
internal fun Modifier.organizerClickable(
    enabled: Boolean = true,
    role: Role? = null,
    label: String? = null,
    scaleOnTouch: Boolean = false,
    onClick: () -> Unit
): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    var touchDown by remember { mutableStateOf(false) }
    val active = enabled && (pressed || touchDown)
    val tint = MaterialTheme.colorScheme.primary
    val amount = animateFloatAsState(
        if (active) 0.15f else 0f,
        if (active) snap() else tween(120, easing = OrganizerMotion.exit), label = "press state layer"
    )
    val scale = if (scaleOnTouch) Modifier.organizerPressScale(source, enabled) else Modifier
    // Foundation defers PressInteraction in scrollable containers while
    // distinguishing a scroll from a tap. This passive layer is immediate,
    // clears at touch slop and never consumes a pointer event.
    return pointerInput(enabled) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (down.type != PointerType.Touch || down.isConsumed) return@awaitEachGesture
            touchDown = true
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed || event.changes.count { it.pressed } > 1 ||
                        (change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                    if (change.position != change.previousPosition && change.isConsumed) break
                }
            } finally { touchDown = false }
        }
    }.then(scale).drawWithContent {
        drawContent()
        if (amount.value > 0f) drawRect(tint.copy(alpha = amount.value))
        if (enabled && focused) drawRect(tint, style = Stroke(2.dp.toPx()))
    }.clickable(
        interactionSource = source, indication = null, enabled = enabled,
        onClickLabel = label, role = role, onClick = onClick
    )
}

/** Destination/receipt entrance updates a single composition, never holds the
 * outgoing route alive. A key change interrupts previous opacity work. */
@Composable
internal fun rememberOrganizerEntrance(key: Any?, animate: Boolean = true): State<Float> {
    val alpha = remember(key) { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(alpha) {
        if (animate) alpha.animateTo(1f, tween(OrganizerMotion.CHANGE_MS, easing = OrganizerMotion.exit))
    }
    return alpha.asState()
}

@Composable
internal fun Modifier.organizerEntrance(key: Any?, animate: Boolean = true): Modifier {
    val alpha = rememberOrganizerEntrance(key, animate)
    return graphicsLayer { this.alpha = alpha.value }
}

/** Only explicit, occasional Home forward navigation animates. Fast sorting,
 * viewer, Back and in-route A/B interactions remain immediate. */
@Composable
internal fun rememberRouteEntrance(route: String): State<Float> {
    var previous by remember { mutableStateOf(route) }
    val animate = previous == "home" && route in setOf("editor", "settings", "review", "compare")
    val alpha = rememberOrganizerEntrance(route, animate)
    SideEffect { previous = route }
    return alpha
}

// A delayed UI frame must not spend an entire visible transition at once.
// Normal frame intervals retain the existing duration; cap only missed-frame
// catch-up. No timer, additional hold or motion at system animation scale zero.
internal fun visibleProgressStep(progress: Float, elapsedNanos: Long,
                                 durationMs: Int, motionScale: Float): Float {
    if (motionScale == 0f) return 1f
    val scale = if (motionScale.isFinite() && motionScale > 0f) motionScale else 1f
    val elapsed = elapsedNanos.coerceIn(0L, 48_000_000L).toDouble()
    return (progress + elapsed / (durationMs * 1_000_000.0 * scale)).toFloat().coerceIn(0f, 1f)
}

internal suspend fun animateVisibleProgress(durationMs: Int, update: (Float) -> Unit) {
    require(durationMs > 0)
    val motion = currentCoroutineContext()[MotionDurationScale]
    if (motion?.scaleFactor == 0f) {
        update(1f)
        return
    }
    var previous = withFrameNanos { it }
    var progress = 0f
    while (progress < 1f) {
        withFrameNanos { frame ->
            progress = visibleProgressStep(progress, frame - previous, durationMs, motion?.scaleFactor ?: 1f)
            previous = frame
            update(progress)
        }
    }
}

/** One linear clock with explicit 70 ms stagger and equal 300 ms ease-out
 * phases. Layout stays fixed; the small layer translation moves drawing and
 * touch coordinates together, without changing list placement or state. */
internal fun homeEntranceFraction(progress: Float, group: Int): Float {
    val elapsed = progress.coerceIn(0f, 1f) * OrganizerMotion.HOME_ENTRANCE_MS
    val phase = ((elapsed - group.coerceIn(0, 3) * OrganizerMotion.HOME_STAGGER_MS) /
        OrganizerMotion.HOME_GROUP_MS).coerceIn(0f, 1f)
    return OrganizerMotion.exit.transform(phase)
}

internal fun homeEntranceAlpha(progress: Float, group: Int): Float =
    OrganizerMotion.HOME_START_ALPHA + (1f - OrganizerMotion.HOME_START_ALPHA) *
        homeEntranceFraction(progress, group)

/** Reserve the initial frame before the platform transfers its splash on a
 * first launcher entry. No clock runs until actual removal; SKIP is immediate
 * for warm, embedded, restored, interrupted and disabled-motion entries. */
internal enum class LaunchPresentation {
    WAITING_FOR_CALLBACK, EXITING, READY, SKIP;

    val nativeSplashOwnsSystemBars: Boolean
        get() = this == WAITING_FOR_CALLBACK || this == EXITING
}

internal fun launchSystemBarsUseDarkIcons(darkTheme: Boolean, launch: LaunchPresentation): Boolean =
    !darkTheme && !launch.nativeSplashOwnsSystemBars

internal fun launchSystemBarsUseHandoffBacking(darkTheme: Boolean, handoffActive: Boolean): Boolean =
    !darkTheme && handoffActive

internal fun initialLaunchPresentation(animate: Boolean, hasNativeSplash: Boolean,
                                       firstLauncherEntry: Boolean): LaunchPresentation = when {
    !animate -> LaunchPresentation.SKIP
    !hasNativeSplash -> LaunchPresentation.READY
    firstLauncherEntry -> LaunchPresentation.WAITING_FOR_CALLBACK
    else -> LaunchPresentation.SKIP
}

/** Finish only the remaining native icon animation, never restart it at handoff.
 * Missing metadata, a future/invalid clock or disabled motion fails open.
 * Deliberately cap the branded reservation even for an extended system scale. */
internal fun remainingSplashMotionMs(startMillis: Long?, durationMillis: Long?,
                                     nowMillis: Long, scale: Float): Long {
    if (startMillis == null || startMillis <= 0L || startMillis > nowMillis ||
        durationMillis == null || durationMillis <= 0L || !scale.isFinite() || scale <= 0f) return 0L
    val nominal = minOf(durationMillis, OrganizerMotion.SPLASH_ICON_MS)
    val scaled = (nominal * minOf(scale, 1f)).toLong()
    return (scaled - (nowMillis - startMillis)).coerceAtLeast(0L)
}

@Composable
internal fun rememberHomeEntrance(animate: Boolean, ready: Boolean, onStarted: () -> Unit,
                                  awaitingCallback: Boolean = false, suppressed: Boolean = false): State<Float> {
    val shouldAnimate = remember { animate }
    val progress = remember { mutableFloatStateOf(if (shouldAnimate && !suppressed) 0f else 1f) }
    val latestOnStarted by rememberUpdatedState(onStarted)
    val latestSuppressed by rememberUpdatedState(suppressed)
    // SKIP must be visible in the very first draw, not one effect later.
    val visibleProgress = remember(progress) {
        derivedStateOf { if (!shouldAnimate || latestSuppressed) 1f else progress.value }
    }
    LaunchedEffect(progress, ready, awaitingCallback, suppressed) {
        when {
            !shouldAnimate || suppressed -> progress.floatValue = 1f
            awaitingCallback || !ready -> progress.floatValue = 0f
            else -> {
                // The initial frame was already staged, including if native
                // ownership and removal were coalesced into one composition.
                progress.floatValue = 0f
                latestOnStarted()
                animateVisibleProgress(OrganizerMotion.HOME_ENTRANCE_MS) { progress.floatValue = it }
                android.util.Log.i("SPC_LAUNCH_MOTION", "HOME_ENTRANCE_END")
            }
        }
    }
    return visibleProgress
}

internal fun Modifier.homeEntrance(progress: State<Float>, group: Int): Modifier = graphicsLayer {
    val fraction = homeEntranceFraction(progress.value, group)
    alpha = homeEntranceAlpha(progress.value, group)
    translationY = OrganizerMotion.HOME_OFFSET_DP.dp.toPx() * (1f - fraction)
}

/** Reveal genuine loading-to-ready data once per availability transition. Never
 * fade an error or permission warning; changed numbers remain exact and immediate. */
@Composable
internal fun Modifier.loadedValueEntrance(ready: Boolean): Modifier {
    var previous by remember { mutableStateOf(ready) }
    val progress = rememberOrganizerEntrance(ready, animate = ready && !previous)
    SideEffect { previous = ready }
    return graphicsLayer { alpha = 0.50f + 0.50f * progress.value }
}
