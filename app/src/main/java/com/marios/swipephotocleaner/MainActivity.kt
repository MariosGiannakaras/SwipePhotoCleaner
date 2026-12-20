package com.marios.swipephotocleaner

import com.marios.swipephotocleaner.data.operationLocked
import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.animation.PathInterpolator
import android.view.Choreographer
import android.content.pm.ApplicationInfo
import android.window.SplashScreenView
import android.app.Activity
import com.marios.swipephotocleaner.data.operationNotificationAvailability
import android.content.Intent
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.result.IntentSenderRequest
import android.net.Uri
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.compose.ui.graphics.graphicsLayer
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.marios.swipephotocleaner.ui.*
import com.marios.swipephotocleaner.core.ConsentBatch
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.core.baseSortMode
import com.marios.swipephotocleaner.data.matches
import com.marios.swipephotocleaner.data.MediaAccess
import com.marios.swipephotocleaner.data.RepairBatchKind
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import com.marios.swipephotocleaner.data.mediaReadAccess
import com.marios.swipephotocleaner.data.mediaKindForUri
import com.marios.swipephotocleaner.data.FolderPair
import com.marios.swipephotocleaner.data.PendingDecision
import com.marios.swipephotocleaner.data.decisionFingerprint
import com.marios.swipephotocleaner.data.selectionFingerprint
import com.marios.swipephotocleaner.data.OrganizerConfig
import com.marios.swipephotocleaner.data.asFolderRules
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect

class MainActivity : ComponentActivity() {
    // Presentation only; native splash may finish its bounded branded motion while
    // permission evaluation, Room, layout and navigation initialize normally.
    private var launchPresentation by mutableStateOf(LaunchPresentation.WAITING_FOR_CALLBACK)
    private var finishSplashExit: (() -> Unit)? = null
    // Last theme actually composed behind the splash. Apply it at native
    // removal as well as on Compose updates, rather than waiting one frame.
    private var composedDarkTheme: Boolean? = null
    private val launchHandler = Handler(Looper.getMainLooper())
    private var launchBarTraceFrame: Choreographer.FrameCallback? = null
    private var launchBarFirstTheme = true
    private val skipMissingSplash = Runnable {
        // Only a safety escape for a focused, first launcher entry where the
        // platform never transfers a splash. Never start a competing clock.
        if (launchPresentation == LaunchPresentation.WAITING_FOR_CALLBACK) {
            launchPresentation = LaunchPresentation.SKIP
            refreshLaunchSystemBars()
            // Keep the listener for an already-in-flight transfer; it will
            // remove any late splash immediately, without starting motion.
        }
    }

    private companion object {
        // Activity creation is main-thread confined. A warm/new Activity in
        // the same process, an embedded/non-launcher entry or restored state
        // must not reserve a dim initial Home awaiting a nonexistent splash.
        var activityCreated = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val animate = savedInstanceState == null && ValueAnimator.areAnimatorsEnabled()
        val firstLauncherEntry = !activityCreated && isTaskRoot && !isInMultiWindowMode &&
            intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER)
        activityCreated = true
        launchPresentation = initialLaunchPresentation(animate,
            Build.VERSION.SDK_INT >= 31, firstLauncherEntry)
        if (launchPresentation == LaunchPresentation.WAITING_FOR_CALLBACK && Build.VERSION.SDK_INT >= 31) {
            splashScreen.setOnExitAnimationListener { splash ->
                launchHandler.removeCallbacks(skipMissingSplash)
                // Focus can precede actual ownership. Only native removal
                // may start Home; a late callback after SKIP simply removes.
                if (launchPresentation != LaunchPresentation.WAITING_FOR_CALLBACK) {
                    splash.remove()
                    refreshLaunchSystemBars()
                } else {
                    launchPresentation = LaunchPresentation.EXITING
                    animateSplashExit(splash)
                }
            }
        }
        // API 35 enforces edge-to-edge; opt in consistently on older devices.
        enableEdgeToEdge()
        // The transferred native splash is opaque navy, regardless of the
        // system or saved app theme. Match its glyphs from the first draw.
        if (launchPresentation.nativeSplashOwnsSystemBars) {
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        }
        setContent {
            SwipePhotoCleanerRoot(launchPresentation = launchPresentation)
        }
    }

    internal fun updateComposedSystemBarTheme(darkTheme: Boolean) {
        composedDarkTheme = darkTheme
        refreshLaunchSystemBars()
        if (launchBarFirstTheme) {
            launchBarFirstTheme = false
            traceLaunchBars("first_composed_theme")
        }
    }

    // V237-01: read-only, debug-only window-request evidence. These values
    // are not compositor pixels or a claim that SystemUI applied the request.
    internal fun traceLaunchBars(stage: String, frameNanos: Long = -1L) {
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        val theme = composedDarkTheme
        val requested = theme?.let { launchSystemBarsUseDarkIcons(it, launchPresentation) }
        val controller = window.insetsController
        val decor = window.decorView
        android.util.Log.i("SPC_LAUNCH_BARS",
            "stage=$stage phase=$launchPresentation darkTheme=$theme requestedDark=$requested " +
                "appearance=${controller?.systemBarsAppearance ?: -1} " +
                "legacy=${decor.systemUiVisibility} attached=${decor.isAttachedToWindow} " +
                "focused=${decor.hasWindowFocus()} frameNanos=$frameNanos nowNanos=${System.nanoTime()}")
    }

    private fun stopLaunchBarTrace() {
        launchBarTraceFrame?.let { Choreographer.getInstance().removeFrameCallback(it) }
        launchBarTraceFrame = null
    }

    private fun traceLaunchBarFrames() {
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0 ||
            isFinishing || isDestroyed) return
        stopLaunchBarTrace()
        val choreographer = Choreographer.getInstance()
        var frames = 0
        val started = System.nanoTime()
        val callback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (launchBarTraceFrame !== this || isFinishing || isDestroyed) return
                frames++
                if (frames == 1 || frames == 2 || frames == 4 || frames == 8 ||
                    frames == 16 || frames == 32)
                    traceLaunchBars("post_remove_frame_$frames", frameTimeNanos)
                if (frames < 32 && System.nanoTime() - started < 900_000_000L)
                    choreographer.postFrameCallback(this)
                else launchBarTraceFrame = null
            }
        }
        launchBarTraceFrame = callback
        choreographer.postFrameCallback(callback)
    }

    private fun refreshLaunchSystemBars() {
        val darkTheme = composedDarkTheme ?: return
        if (isFinishing || isDestroyed) return
        val darkIcons = launchSystemBarsUseDarkIcons(darkTheme, launchPresentation)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = darkIcons
            isAppearanceLightNavigationBars = darkIcons
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        launchHandler.removeCallbacks(skipMissingSplash)
        if (hasFocus && launchPresentation == LaunchPresentation.WAITING_FOR_CALLBACK) {
            // Bounded fail-open presentation only, not a splash hold, load
            // delay or permission/input gate. Normal callback cancels it.
            launchHandler.postDelayed(skipMissingSplash, OrganizerMotion.MISSING_SPLASH_SKIP_MS)
        }
    }

    @android.annotation.TargetApi(31)
    private fun animateSplashExit(splash: SplashScreenView) {
        if (isFinishing || isDestroyed || !ValueAnimator.areAnimatorsEnabled()) {
            splash.remove()
            launchPresentation = LaunchPresentation.SKIP
            refreshLaunchSystemBars()
            return
        }
        // Keep the system-owned splash; real content initializes behind it.
        // The user approved a longer branded sequence, not a second route,
        // a static sleep or a delay to permission/data initialization.
        // Do not allow a tap to activate an unseen Home action under the
        // longer presentation; no focus or accessibility action is exposed.
        splash.isClickable = true
        splash.isFocusable = false
        splash.importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        val easing = PathInterpolator(0.23f, 1f, 0.32f, 1f)
        val icon = splash.iconView
        icon?.isClickable = false
        icon?.isFocusable = false
        var finished = false
        var pendingExit: Runnable? = null
        val finish: () -> Unit = {
            if (!finished) {
                finished = true
                finishSplashExit = null
                pendingExit?.let(launchHandler::removeCallbacks)
                pendingExit = null
                icon?.animate()?.setListener(null)?.cancel()
                traceLaunchBars("before_remove")
                splash.remove()
                traceLaunchBars("after_remove_before_request")
                android.util.Log.i("SPC_LAUNCH_MOTION", "SPLASH_EXIT_END")
                if (launchPresentation == LaunchPresentation.EXITING) {
                    launchPresentation = LaunchPresentation.READY
                }
                // The native overlay has been removed. Request the exposed
                // app theme's system-bar appearance in the same main-thread
                // callback, without waiting for the next Compose SideEffect.
                refreshLaunchSystemBars()
                traceLaunchBars("after_remove_after_request")
                // Gesture-handle tint is sampled/animated by SystemUI. #245
                // and #246 show that a delayed inset backing only postpones
                // the low-contrast transition. Keep normal theme chrome and
                // observe the real native handoff, without a second UI clock.
                if (launchPresentation == LaunchPresentation.READY) traceLaunchBarFrames()
            }
        }
        finishSplashExit = finish
        android.util.Log.i("SPC_LAUNCH_MOTION", "SPLASH_EXIT_START")
        // The transferred native window stays opaque until removal. Fading
        // its container can expose the app surface before transfer/recompose
        // completes (#197). Only the actual logo rises, scales and fades.
        if (icon == null) {
            finish()
            return
        }
        val beginExit = Runnable {
            pendingExit = null
            if (!finished) {
                if (isFinishing || isDestroyed || !ValueAnimator.areAnimatorsEnabled()) {
                    launchPresentation = LaunchPresentation.SKIP
                    finish()
                } else {
                    icon.animate().scaleX(1.13f).scaleY(1.13f).alpha(0f)
                        .translationY(-12f * resources.displayMetrics.density)
                        .setDuration(OrganizerMotion.SPLASH_EXIT_MS.toLong())
                        .setInterpolator(easing).setListener(object : AnimatorListenerAdapter() {
                            override fun onAnimationEnd(animation: Animator) { finish() }
                            override fun onAnimationCancel(animation: Animator) { finish() }
                        }).start()
                }
            }
        }
        // Android exposes the start and duration of the animation already
        // running on the transferred icon. Reserve only its unfinished time.
        // Cold starts already longer than the icon motion exit immediately.
        val durationScale = if (Build.VERSION.SDK_INT >= 33) ValueAnimator.getDurationScale()
            else runCatching { Settings.Global.getFloat(contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(0f)
        val remaining = remainingSplashMotionMs(splash.iconAnimationStart?.toEpochMilli(),
            splash.iconAnimationDuration?.toMillis(), System.currentTimeMillis(), durationScale)
        android.util.Log.i("SPC_LAUNCH_MOTION", "BRAND_REMAINING_MS=$remaining")
        if (remaining > 0L) {
            pendingExit = beginExit
            launchHandler.postDelayed(beginExit, remaining)
        } else beginExit.run()
    }

    override fun onStop() {
        // Interrupted or restored launches must not retain an overlay or replay motion.
        launchHandler.removeCallbacks(skipMissingSplash)
        launchPresentation = LaunchPresentation.SKIP
        stopLaunchBarTrace()
        finishSplashExit?.invoke()
        if (Build.VERSION.SDK_INT >= 31) splashScreen.clearOnExitAnimationListener()
        super.onStop()
    }

    override fun onDestroy() {
        launchHandler.removeCallbacks(skipMissingSplash)
        launchPresentation = LaunchPresentation.SKIP
        stopLaunchBarTrace()
        finishSplashExit?.invoke()
        if (Build.VERSION.SDK_INT >= 31) splashScreen.clearOnExitAnimationListener()
        super.onDestroy()
    }
}

@Composable
internal fun SwipePhotoCleanerRoot(vm: OrganizerViewModel = viewModel(),
                                   launchPresentation: LaunchPresentation = LaunchPresentation.READY) {
    TransientCompareState { holder -> SwipePhotoCleanerContent(vm, holder, launchPresentation) }
}

internal const val COMPARE_STATE_KEY = "compare"

/** Compare selection belongs to one Activity session. Preserve it across
 * in-app route changes, but never accumulate or restore abandoned sessions in
 * the Activity Bundle. Other routes still use their original parent registry. */
@Composable
internal fun TransientCompareState(content: @Composable (SaveableStateHolder) -> Unit) {
    val parentRegistry = LocalSaveableStateRegistry.current
    CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
        val holder = rememberSaveableStateHolder()
        CompositionLocalProvider(LocalSaveableStateRegistry provides parentRegistry) {
            content(holder)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
private fun SwipePhotoCleanerContent(vm: OrganizerViewModel, compareStateHolder: SaveableStateHolder,
                                   launchPresentation: LaunchPresentation) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val appearance = vm.appearance
    // Keep result registrations outside conditional Settings/dialog content.
    // A transient Room recovery gate must not unregister an in-flight picker.
    val configExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
        vm.configTransfer.receiveExport(it)
    }
    val configRead = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        vm.configTransfer.receiveImport(it)
    }
    val darkTheme = when (appearance) {
        Appearance.SYSTEM -> androidx.compose.foundation.isSystemInDarkTheme()
        Appearance.LIGHT -> false
        Appearance.DARK -> true
    }
    // This token belongs to the retained ViewModel, not an Activity-local
    // counter that can collide with an old full-access snapshot on recreation.
    var permissionRefresh by remember(vm) { mutableIntStateOf(vm.nextPermissionRevision()) }
    fun currentRepairReadAccess(): Boolean =
        mediaReadAccess(context, MediaKind.PHOTO) == MediaAccess.FULL &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
    // Unlike the gallery revision, a normal resume with unchanged access
    // must not invalidate an outstanding native repair confirmation.
    val repairVisitFence = remember { RepairVisitFence(currentRepairReadAccess()) }
    fun renewPermissionRevision() {
        repairVisitFence.observeReadAccess(currentRepairReadAccess())
        val revision = vm.nextPermissionRevision()
        vm.invalidatePhotos(revision)
        permissionRefresh = revision
    }
    fun refreshGalleryForUser() {
        repairVisitFence.observeReadAccess(currentRepairReadAccess())
        val revision = vm.nextPermissionRevision()
        vm.markUserRefresh(revision)
        vm.invalidatePhotos(revision)
        permissionRefresh = revision
    }
    val permissions = remember {
        when {
            Build.VERSION.SDK_INT >= 34 -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            )
            Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }
    fun granted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    val access = remember(permissionRefresh) { mediaReadAccess(context, MediaKind.PHOTO) }
    val videoAccess = remember(permissionRefresh) { mediaReadAccess(context, MediaKind.VIDEO) }
    val anyMediaAccess = access != MediaAccess.DENIED || videoAccess != MediaAccess.DENIED
    var approvedUris by rememberSaveable { mutableStateOf(listOf<String>()) }
    var approvedFingerprints by rememberSaveable { mutableStateOf(byteArrayOf()) }
    var approvedSelectionKeys by rememberSaveable { mutableStateOf(byteArrayOf()) }
    var approvedTrash by rememberSaveable { mutableStateOf(false) }
    var approvedDestination by rememberSaveable { mutableStateOf<String?>(null) }
    // Restore the outstanding exact consent set before gallery reconciliation.
    var preparingConsent by remember { mutableStateOf(emptySet<String>()) }
    SideEffect { vm.markConsentPending(approvedUris.toSet() + preparingConsent) }
    var notificationRevision by remember { mutableIntStateOf(0) }
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { grantedNotification ->
        notificationRevision++
        if (!grantedNotification) vm.report("Notifications are off. Progress is still available inside the app.")
    }
    fun requestOperationNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS) &&
            vm.shouldPromptForOperationNotifications()) {
            runCatching { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
                .onFailure { vm.report("Notification permission unavailable; you can still continue.") }
        }
    }
    var selectedKeys by vm.reviewSelection
    val systemConsent = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { response ->
        // In a recreated process the ViewModel's selection is initially empty.
        // Restore just the explicitly submitted batch from saved consent state,
        // including on cancellation; the authoritative Review later prunes it.
        val uris = approvedUris.toSet()
        val exactUris = uris.size == approvedUris.size && ConsentBatch.isWithinLimit(uris.size)
        val executionKeys = ConsentBatch.unpackFingerprints(approvedFingerprints, approvedUris.size)
        val selectionKeys = ConsentBatch.unpackFingerprints(approvedSelectionKeys, approvedUris.size)
        if (exactUris && selectionKeys != null) selectedKeys = selectedKeys + approvedUris.zip(selectionKeys)
        val unmatchedApproval = response.resultCode == Activity.RESULT_OK && (!exactUris || executionKeys == null)
        if (response.resultCode == Activity.RESULT_OK) {
            if (unmatchedApproval) vm.report("Android result could not be matched to the saved selection. Review pending items.")
            else vm.executeApproved(uris, approvedTrash, approvedDestination,
                approvedUris.zip(requireNotNull(executionKeys)).toMap())
        } else {
            vm.report(if (approvedUris.any { mediaKindForUri(Uri.parse(it)) == MediaKind.VIDEO })
                "Android confirmation cancelled. Selected items remain pending."
                else "Android confirmation cancelled. Selected photos remain pending.")
        }
        approvedUris = emptyList()
        approvedFingerprints = byteArrayOf()
        approvedSelectionKeys = byteArrayOf()
        approvedDestination = null
        vm.clearConsentPending()
        // The OS may already have applied trash despite a lost saved payload.
        // Reconcile visible media, never reconstruct an approval from the queue.
        if (unmatchedApproval) renewPermissionRevision()
    }
    val requestAccess = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { renewPermissionRevision() }
    // Request video access explicitly from Home or a selected video scope.
    val requestVideoAccess = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { renewPermissionRevision() }
    fun allowVideoAccess() {
        if (Build.VERSION.SDK_INT >= 34) requestVideoAccess.launch(
            // Preserve already authorized photo access during a mixed request,
            // but don't request photo access from a video-only entry point.
            if (access != MediaAccess.DENIED) arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            ) else arrayOf(Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        ) else if (Build.VERSION.SDK_INT >= 33) requestVideoAccess.launch(
            arrayOf(Manifest.permission.READ_MEDIA_VIDEO))
        else requestVideoAccess.launch(permissions)
    }
    fun allowPhotoAccess() { requestAccess.launch(permissions) }
    // Register the original-format permission at the stable Activity owner.
    // Granting it invalidates a prior scan; it never submits a date repair.
    val requestDateOriginalAccess = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { renewPermissionRevision() }
    fun allowDateOriginalAccess() {
        runCatching { requestDateOriginalAccess.launch(Manifest.permission.ACCESS_MEDIA_LOCATION) }
            .onFailure { vm.report("Original photo access is unavailable.") }
    }
    fun openAppSettings() {
        // RequestMultiplePermissions immediately succeeds for already-granted
        // access, so it cannot act as the Settings "Manage access" action.
        runCatching {
            context.startActivity(Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + context.packageName)
            ))
        }.onFailure { vm.report("Unable to open app permission settings.") }
    }
    // Android owns the special grant and all operation results.
    val mediaManagementSupported = Build.VERSION.SDK_INT >= 31
    val mediaManagementGranted = remember(permissionRefresh) {
        mediaManagementSupported && runCatching {
            android.provider.MediaStore.canManageMedia(context)
        }.getOrDefault(false)
    }
    fun openMediaManagementSettings() {
        if (!mediaManagementSupported) return
        runCatching {
            context.startActivity(Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA,
                Uri.parse("package:" + context.packageName)))
        }.recoverCatching {
            context.startActivity(Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA))
        }.onFailure { vm.report("Media management settings are unavailable on this device.") }
    }
    // Optional special storage access, separate from the scoped photo/video grants.
    // Always read Android's current state; returning from Settings renews the permission revision.
    val allFilesGranted = remember(permissionRefresh) {
        android.os.Environment.isExternalStorageManager()
    }
    fun openAllFilesSettings() {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:" + context.packageName)))
        }.recoverCatching {
            context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        }.onFailure { vm.report("All files access settings are unavailable on this device.") }
    }
    fun openNotificationSettings() {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        }.onFailure { vm.report("Unable to open notification settings.") }
    }
    val operationNotifications = remember(permissionRefresh, notificationRevision) {
        operationNotificationAvailability(context)
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) renewPermissionRevision()
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(access, videoAccess, permissionRefresh) {
        if (!anyMediaAccess) {
            vm.invalidatePhotos(permissionRefresh)
        } else {
            vm.refreshPhotos(permissionRefresh)
        }
    }

    val pairsState by vm.pairs.collectAsState()
    val decisionState by vm.decisions.collectAsState()
    val progressKeys by vm.progressKeys.collectAsState()
    val pendingState = decisionState?.pending
    val aliasState by vm.destinationAliases.collectAsState()
    val aliases = remember(aliasState) { aliasState.orEmpty().associate { it.pathKey to it.name } }
    val exclusionsState by vm.exclusions.collectAsState()
    val keptState = decisionState?.kept
    val localReviewState = decisionState?.localReviews
    val storageFaults by vm.storageFaults.collectAsState()
    val batchReceipts by vm.batchReceipts.collectAsState()
    val batchReceipt = batchReceipts?.firstOrNull()
    val moveStop by vm.moveStop.collectAsState()
    val canStopMove = batchReceipt?.let { !it.isTrash && it.status == "running" &&
        it.processed < it.total && it.batchId == moveStop?.batchId } == true
    val moveStopRequested = canStopMove && moveStop?.requested == true
    val operationHistory by vm.operationHistory.collectAsState()
    val repairRecoveryPending by vm.repairRecoveryPending.collectAsState()
    val currentOperation = batchReceipt?.let { receipt -> operationHistory.orEmpty().firstOrNull { it.batchId == receipt.batchId } }
    val roomReady = storageFaults.isEmpty() && pairsState != null && decisionState != null &&
        exclusionsState != null && operationHistory != null && batchReceipts != null && aliasState != null &&
        progressKeys != null && repairRecoveryPending != null
    val pairs = pairsState.orEmpty()
    val pending = pendingState.orEmpty()
    val exclusions = exclusionsState.orEmpty()
    val kept = keptState.orEmpty()
    val snapshot by vm.gallerySnapshot.collectAsState()
    val mediaRevision by vm.mediaRevision.collectAsState()
    val galleryCurrent = snapshot.permissionRevision == permissionRefresh &&
        snapshot.batchRevision == mediaRevision
    // A single state publication pairs the exact permission revision with its
    // photos, preventing independent collectors from mixing old/new values.
    val photos = if (anyMediaAccess && galleryCurrent) snapshot.photos else emptyList()
    val galleryByUri = remember(photos) { photos.associateBy { it.uri.toString() } }
    val message by vm.message.collectAsState()
    val successMessage by vm.successMessage.collectAsState()
    // The read survives Home leaving/re-entering; a permission or batch
    // revision still discards the old metadata immediately.
    val storageUsage = rememberStorageUsage(photos, galleryCurrent && anyMediaAccess,
        permissionRefresh, mediaRevision)
    val working by vm.working.collectAsState()
    val indexCompletionPending by vm.indexCompletionPending.collectAsState()
    val pairSaving by vm.pairSaving.collectAsState()
    val reviewEditing by vm.reviewEditing.collectAsState()
    val reviewBusy = working || reviewEditing || vm.repairUiBusy
    var route by rememberSaveable { mutableStateOf("home") }
    // A Review handoff is not a new Sort visit. A delayed cursor/decision
    // completion from a previous visit must not affect a newer Home entry.
    var sortVisitId by rememberSaveable { mutableLongStateOf(0L) }
    var sortReturnRoute by rememberSaveable { mutableStateOf("home") }
    // A group itself is intentionally in-memory, not a replayable saved
    // selection. Retain only its required identity to fail closed if lost.
    var expectedSortGroupId by rememberSaveable { mutableStateOf<String?>(null) }
    var preserveSortTerminalKey by rememberSaveable { mutableStateOf<String?>(null) }
    // A native result belongs to this Activity and this route visit only.
    val repairRegistry = LocalActivityResultRegistryOwner.current?.activityResultRegistry
    fun navigateTo(next: String) {
        repairVisitFence.onRouteChange(route, next)
        route = next
    }
    fun repairVisitCurrent(expectedRoute: String, visit: Any?): Boolean {
        repairVisitFence.observeReadAccess(currentRepairReadAccess())
        return route == expectedRoute && repairVisitFence.matches(visit)
    }
    val routeEntrance = rememberRouteEntrance(route)
    // Save once per Activity state, not per route or gallery revision.
    var homeEntrancePlayed by rememberSaveable { mutableStateOf(false) }
    // A user who navigates before the presentation starts must not get a
    // delayed entrance when they return from that destination.
    LaunchedEffect(route) { if (route != "home") homeEntrancePlayed = true }
    // Observe eligible foreground media routes, including Compare/Duplicates
    // and Sort's exhausted deck. Navigating among these routes does not lose
    // a queued provider event; retain the consent and operation fences.
    val observeHome = route in setOf("home", "sort", "review", "preview", "dateRepair", "compare") && anyMediaAccess && !reviewBusy &&
        approvedUris.isEmpty() && preparingConsent.isEmpty()
    val refreshHome by rememberUpdatedState { renewPermissionRevision() }
    // Refresh on Home re-entry to cover provider changes made while the
    // observer was detached on a non-media route or behind an operation fence.
    var lastObservedRoute by remember { mutableStateOf(route) }
    LaunchedEffect(route, observeHome) {
        if (observeHome && route == "home" && lastObservedRoute != "home") refreshHome()
        if (route != "home" || observeHome) lastObservedRoute = route
    }
    val observerScope = rememberCoroutineScope()
    DisposableEffect(context, lifecycle, observeHome) {
        var queued: Job? = null
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                if (!lifecycle.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
                queued?.cancel()
                queued = observerScope.launch {
                    delay(350)
                    if (lifecycle.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) refreshHome()
                }
            }
        }
        val registered = observeHome && runCatching {
            context.contentResolver.registerContentObserver(
                Uri.parse("content://media"), true, observer)
            true
        }.getOrDefault(false)
        onDispose {
            queued?.cancel()
            if (registered) context.contentResolver.unregisterContentObserver(observer)
        }
    }
    var metadataMode by rememberSaveable { mutableStateOf(false) }
    val editorStateHolder = rememberSaveableStateHolder()
    var editorGateExit by rememberSaveable { mutableStateOf<String?>(null) }
    val showAccessGate = !anyMediaAccess && (!metadataMode || route in setOf("sort", "compare", "preview", "dateRepair"))
    val compareSession = vm.compareSession
    val dateRepairSession = vm.dateRepairSession
    val sortSimilarityRoute = vm.sortSimilarityRoute
    // Access changes invalidate a retained scan even if the corresponding UI
    // is currently hidden by the permission gate. A normal resume does not.
    LaunchedEffect(permissionRefresh, access, videoAccess) {
        val original = granted(Manifest.permission.ACCESS_MEDIA_LOCATION)
        compareSession.invalidateAccess(access, videoAccess, original)
        dateRepairSession.invalidateAccess(access, videoAccess, original)
        sortSimilarityRoute.invalidateAccess(access, videoAccess, original)
    }
    // Keep light glyphs on the opaque navy native splash until removal.
    // Once READY/SKIP, chrome follows the chosen theme; only the fitted
    // image stage stays neutral dark.
    SideEffect {
        val activity = context as? Activity
        if (activity is MainActivity) {
            activity.updateComposedSystemBarTheme(darkTheme)
        } else {
            activity?.window?.let { window ->
                val bars = WindowCompat.getInsetsController(window, window.decorView)
                val darkIcons = launchSystemBarsUseDarkIcons(darkTheme, launchPresentation)
                bars.isAppearanceLightStatusBars = darkIcons
                bars.isAppearanceLightNavigationBars = darkIcons
            }
        }
    }
    var pairId by rememberSaveable { mutableLongStateOf(-1L) }
    var reviewReturnRoute by rememberSaveable { mutableStateOf("home") }
    var reviewPath by rememberSaveable { mutableStateOf<String?>(null) }
    var reviewTrash by rememberSaveable { mutableStateOf(false) }
    var previewUri by rememberSaveable { mutableStateOf<String?>(null) }
    var previewIndex by rememberSaveable { mutableIntStateOf(0) }
    var selectionMode by rememberSaveable { mutableStateOf(false) }
    var reviewScroll by rememberSaveable { mutableIntStateOf(0) }
    var reviewScrollOffset by rememberSaveable { mutableIntStateOf(0) }
    var confirmation by remember { mutableStateOf<Set<String>?>(null) }
    var confirmationRows by remember { mutableStateOf<List<PendingDecision>>(emptyList()) }
    var confirmationTrash by remember { mutableStateOf(false) }
    var confirmationPath by remember { mutableStateOf<String?>(null) }
    var confirmationRemaining by remember { mutableIntStateOf(0) }
    var reviewFilter by rememberSaveable(stateSaver = ReviewFilter.Saver) { mutableStateOf(ReviewFilter()) }
    var reviewOpened by rememberSaveable { mutableStateOf(false) }
    var showUnavailableReview by rememberSaveable { mutableStateOf(false) }
    val metadataReview = remember(pending, reviewPath, reviewTrash, reviewFilter) {
        reviewFilter.apply(reviewQueue(pending, reviewPath, reviewTrash))
    }
    val reviewAssessmentByUri = remember(metadataReview, galleryByUri, galleryCurrent,
        snapshot.photoFailed, snapshot.videoFailed, access, videoAccess) {
        metadataReview.associate { row ->
            val kind = mediaKindForUri(Uri.parse(row.photoUri))
            val permission = when (kind) {
                MediaKind.PHOTO -> access
                MediaKind.VIDEO -> videoAccess
                null -> MediaAccess.DENIED
            }
            row.photoUri to assessReview(row, permission, galleryCurrent,
                if (kind == MediaKind.VIDEO) snapshot.videoFailed else snapshot.photoFailed,
                pendingPhoto(row, galleryByUri) != null, row.photoUri in galleryByUri, kind != null)
        }
    }
    val reviewAvailabilityByUri = remember(reviewAssessmentByUri) {
        reviewAssessmentByUri.mapValues { it.value.availability }
    }
    val unavailableReview = remember(metadataReview, reviewAvailabilityByUri) {
        metadataReview.filter { reviewAvailabilityByUri[it.photoUri] == ReviewAvailability.UNAVAILABLE }
    }
    val filteredReview = remember(metadataReview, reviewAvailabilityByUri, showUnavailableReview) {
        metadataReview.filter {
            when (reviewAvailabilityByUri[it.photoUri]) {
                ReviewAvailability.READY, ReviewAvailability.LOCKED -> true
                ReviewAvailability.UNAVAILABLE -> showUnavailableReview
                else -> false
            }
        }
    }
    val selectionCandidates = remember(metadataReview, reviewAvailabilityByUri) {
        metadataReview.filter { reviewAvailabilityByUri[it.photoUri] == ReviewAvailability.READY }
            .associate { it.photoUri to it.selectionFingerprint() }
    }
    // Preserve exact saved checks during a temporary catalog refresh, but
    // never expose them as executable until the matching snapshot arrives.
    val retainedSelectionCandidates = remember(metadataReview, reviewAvailabilityByUri) {
        metadataReview.filter { reviewAvailabilityByUri[it.photoUri] in
            setOf(ReviewAvailability.READY, ReviewAvailability.UNCHECKED) }
            .associate { it.photoUri to it.selectionFingerprint() }
    }
    val selected = remember(selectionCandidates, selectedKeys) {
        selectedKeys.filter { (uri, fingerprint) -> selectionCandidates[uri] == fingerprint }.keys
    }
    val consentScope = rememberCoroutineScope()
    LaunchedEffect(pendingState, route, retainedSelectionCandidates, metadataReview, approvedUris.isEmpty()) {
        if (route == "review" && pendingState != null) {
            selectedKeys = selectedKeys.filter { (uri, fingerprint) -> retainedSelectionCandidates[uri] == fingerprint }
            if (metadataReview.isEmpty()) selectionMode = false
        }
    }

    fun selectRows(uris: Set<String>) {
        selectedKeys = selectionCandidates.filterKeys { it in uris }
    }
    val pair = pairs.firstOrNull { it.id == pairId }
    val knownPaths = photos.map { it.path }.distinct()
    fun openReview(path: String?, isTrash: Boolean) {
        reviewReturnRoute = if (route == "sort" || route == "compare") route else "home"
        val sameQueue = reviewOpened && reviewPath == path && reviewTrash == isTrash
        reviewOpened = true
        reviewPath = path
        reviewTrash = isTrash
        if (!sameQueue) {
            reviewFilter = ReviewFilter()
            showUnavailableReview = false
            selectedKeys = emptyMap()
            selectionMode = false
            reviewScroll = 0
            reviewScrollOffset = 0
        }
        navigateTo("review")
    }
    fun openHomePending(target: String) {
        openReview(null, false)
        val requested = ReviewFilter(target = target)
        if (reviewFilter != requested) {
            reviewFilter = requested
            showUnavailableReview = false
            selectedKeys = emptyMap()
            selectionMode = false
            reviewScroll = 0
            reviewScrollOffset = 0
        }
    }
    fun enterEditor(id: Long) {
        editorStateHolder.removeState(PAIR_EDITOR_DRAFT_KEY)
        editorGateExit = null
        pairId = id
        navigateTo("editor")
    }
    fun closeEditorToHome() {
        editorStateHolder.removeState(PAIR_EDITOR_DRAFT_KEY)
        editorGateExit = null
        navigateTo("home")
    }
    fun back() {
        if (route == "editor") {
            if (pairSaving) return
            // A temporarily unmounted editor cannot ask about its draft.
            if (showAccessGate || !roomReady) editorGateExit = "back"
            else closeEditorToHome()
            return
        }
        // Back/Home is navigation, never an implicit cancellation of a
        // read-only analysis. Each ViewModel scan retains its exact input,
        // progress and result until explicit Cancel or input/access invalidation.
        // Home retains read-only scans/drafts; current gallery revalidates them.
        // Leaving for Home is not an explicit Clear group / Clear picks.
        // The scope key and exact current identity checks determine whether
        // the saved selection/group is reusable when re-entering.
        navigateTo(when (route) {
            "preview" -> "review"
            "review" -> reviewReturnRoute
            "sort" -> sortReturnRoute
            else -> "home"
        })
    }
    // A cancelled system gesture never changes routes or saves a decision.
    // Root Home is left to the system's own predictive-back animation.
    var backProgress by remember(route) { mutableFloatStateOf(0f) }
    // GalleryCompareScreen owns its internal picker/comparison back stack
    // whenever it is rendered. Access and saved-data gates can both replace
    // the child; the root owns Back until that child is mounted again.
    PredictiveBackHandler(rootBackEnabled(route, anyMediaAccess, roomReady)) { events ->
        try {
            events.collect { event ->
                if (route != "editor" || !pairSaving) backProgress = event.progress.coerceIn(0f, 1f)
            }
            if (route != "editor" || !pairSaving) back()
        } finally {
            backProgress = 0f
        }
    }

    OrganizerTheme(appearance) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground
        ) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
              Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                if (showAccessGate) {
                    GalleryAccessGate(
                        onGrantPhoto = ::allowPhotoAccess,
                        onGrantVideo = ::allowVideoAccess,
                        onOpenSettings = ::openAppSettings,
                        allFilesGranted = allFilesGranted,
                        onManageAllFiles = ::openAllFilesSettings,
                        canManagePending = route != "editor" || !pairSaving,
                        onManagePending = {
                            if (route == "editor") editorGateExit = "metadata"
                            else { metadataMode = true; navigateTo("home") }
                        }
                    )
                } else if (!roomReady) {
                    // Do not mount an actionable deck, editor or empty Review
                    // before persisted exclusions, decisions and Keep state load.
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (storageFaults.isEmpty()) CircularProgressIndicator(Modifier.size(28.dp))
                            Text(if (storageFaults.isEmpty()) "Loading saved decisions…"
                                else "Unable to load saved decisions. Retrying…")
                        }
                    }
                } else {
                    // Keep text-heavy routes readable in expanded windows (DeX,
                    // multi-window, tablet), but let the gallery use its space.
                    Box(
                        (if (route == "home" || route == "editor" || route == "settings")
                            Modifier.widthIn(max = 760.dp) else Modifier)
                            .fillMaxSize().graphicsLayer {
                                val scale = 1f - 0.02f * backProgress
                                scaleX = scale
                                scaleY = scale
                                alpha = routeEntrance.value
                            }
                    ) {
                        when (route) {
                            "home" -> HomeScreen(
                                pairs, pending, photos,
                                onCreate = { enterEditor(-1L) },
                                onEdit = ::enterEditor,
                                onSort = { id ->
                                    pairId = id ?: -1
                                    sortVisitId++
                                    sortReturnRoute = "home"
                                    val selectedPair = id?.let { selected -> pairs.firstOrNull { it.id == selected } }
                                    val base = if (id == null) "keep-trash" else "pair:$id"
                                    expectedSortGroupId = if (id == null || selectedPair != null)
                                        vm.sortScope(base)?.let { scope ->
                                            sortSimilarityRoute.stateFor(base, scope.cursorKey(base), selectedPair).activeGroup?.id
                                        } else null
                                    preserveSortTerminalKey = null
                                    // Home's debounce may be detached before new media is
                                    // published. Refresh on entry through the existing fence.
                                    renewPermissionRevision()
                                    navigateTo("sort")
                                },
                                onReview = ::openReview,
                                onReviewAll = { openHomePending("all") },
                                onReviewMoves = { openHomePending("folder") },
                                onReorder = vm::reorderPairs,
                                onSettings = { navigateTo("settings") },
                                onCompare = { navigateTo("compare") },
                                onDateRepair = { navigateTo("dateRepair") },
                                progressKeys = progressKeys.orEmpty().toSet(),
                                batchReceipt = batchReceipt?.takeIf {
                                    it.status != "completed" || it.verified != it.total
                                },
                                onDismissBatchReceipt = vm::dismissBatchReceipt,
                                canStopMove = canStopMove, moveStopRequested = moveStopRequested,
                                onStopMove = vm::requestMoveStop,
                                aliases = aliases,
                                animateEntrance = !homeEntrancePlayed,
                                entranceReady = launchPresentation == LaunchPresentation.READY,
                                entranceAwaitingCallback = launchPresentation == LaunchPresentation.WAITING_FOR_CALLBACK,
                                entranceSuppressed = launchPresentation == LaunchPresentation.SKIP,
                                animateStorage = access == MediaAccess.FULL && videoAccess == MediaAccess.FULL &&
                                    (storageUsage.disk != null || storageUsage.diskLoading) &&
                                    !(galleryCurrent && (snapshot.photoFailed || snapshot.videoFailed)),
                                onEntranceStarted = {
                                    homeEntrancePlayed = true
                                    android.util.Log.i("SPC_LAUNCH_MOTION", "HOME_ENTRANCE_START")
                                    (context as? MainActivity)?.traceLaunchBars("home_entrance_start")
                                },
                                storageHeader = {
                                    StorageUsageHeader(storageUsage, access, videoAccess,
                                        galleryCurrent && snapshot.photoFailed, galleryCurrent && snapshot.videoFailed,
                                        ::allowPhotoAccess, ::allowVideoAccess, ::refreshGalleryForUser)
                                }
                            )
                            "compare" -> compareStateHolder.SaveableStateProvider(COMPARE_STATE_KEY) {
                                val failed = (access != MediaAccess.DENIED && snapshot.photoFailed) ||
                                    (videoAccess != MediaAccess.DENIED && snapshot.videoFailed) || !anyMediaAccess
                                val rules = exclusions.asFolderRules()
                                val processed = decisionState?.processedEvents.orEmpty().groupBy { it.photoUri }
                                val reviewed = localReviewState.orEmpty().associateBy { it.photoUri }
                                val queued = pending.mapTo(HashSet()) { it.photoUri }
                                val keptUris = kept.mapTo(HashSet()) { it.photoUri }
                                val sortModes = listOf<FolderPair?>(null) + pairs
                                val scopeRevision by vm.scopeRevision.collectAsState()
                                val savingModes by vm.scopeSavingModes.collectAsState()
                                val combined = compareSession.combined.result
                                var sortClock by remember(combined) { mutableStateOf(java.time.Instant.now()) }
                                LaunchedEffect(combined) {
                                    while (combined != null) {
                                        sortClock = java.time.Instant.now()
                                        delay(60_000)
                                    }
                                }
                                fun baseFor(mode: FolderPair?) = mode?.let { "pair:${it.id}" } ?: "keep-trash"
                                fun groupEligible(photo: com.marios.swipephotocleaner.data.GalleryPhoto, mode: FolderPair?,
                                    scope: com.marios.swipephotocleaner.core.SortScope, now: java.time.Instant): Boolean {
                                    val base = baseFor(mode)
                                    val uri = photo.uri.toString()
                                    return photo.kind == MediaKind.PHOTO && vm.isGalleryPhotoCurrent(photo, permissionRefresh) &&
                                        scope.mediaType.includes(photo.kind) && scope.containsFolder(photo.volume, photo.path) &&
                                        scope.matchesTime(photo.captureMs, photo.modifiedMs, now, java.time.ZoneId.systemDefault(), photo.addedMs) &&
                                        (if (mode == null) !com.marios.swipephotocleaner.core.FolderRules.isExcluded(photo.path, rules)
                                         else com.marios.swipephotocleaner.core.FolderRules.isVisibleSource(photo.path, mode.leftPath, mode.rightPath,
                                             mode.showLeftSource, mode.showRightSource, rules)) &&
                                        uri !in queued && reviewed[uri]?.let { it.matches(photo) && (it.action != "keep" || mode == null) } != true &&
                                        processed[uri].orEmpty().none { it.matches(photo) && it.state == "processed" && it.modeKey?.let(::baseSortMode) == base }
                                }
                                var sortGroup by remember { mutableStateOf<com.marios.swipephotocleaner.data.SimilarityGroup?>(null) }
                                val eligibleToSort = remember(combined, photos, pending, localReviewState, decisionState, pairs, rules,
                                    scopeRevision, savingModes, sortClock, reviewBusy, permissionRefresh) {
                                    val members = combined?.let { it.visual.groups + it.similar.groups + it.burst.groups + it.exact.groups }.orEmpty()
                                        .flatMap { it.photos }.toSet()
                                    if (reviewBusy) emptyMap() else sortModes.mapNotNull { mode ->
                                        val base = baseFor(mode)
                                        val scope = vm.sortScope(base)
                                        if (scope == null || base in savingModes) null
                                        else base to members.filterTo(HashSet()) { photo -> groupEligible(photo, mode, scope, sortClock) }.toSet()
                                    }.toMap()
                                }
                                GalleryCompareScreen(
                                    aliases = aliases,
                                    photos = photos,
                                    galleryReady = galleryCurrent && !failed,
                                    galleryFailed = galleryCurrent && failed,
                                    galleryRevision = permissionRefresh,
                                    isCurrent = { vm.isGalleryPhotoCurrent(it, permissionRefresh) },
                                    onRetry = ::refreshGalleryForUser,
                                    onClose = ::back,
                                    session = compareSession,
                                    photoAccess = access, videoAccess = videoAccess,
                                    originalAccess = granted(Manifest.permission.ACCESS_MEDIA_LOCATION),
                                    onRequestOperationNotifications = ::requestOperationNotifications,
                                    onOriginalAccess = ::allowDateOriginalAccess,
                                    repairBusy = vm.repairUiBusy,
                                    physicalRepairBlocked = repairRecoveryPending != false || reviewBusy || approvedUris.isNotEmpty() || preparingConsent.isNotEmpty(),
                                    canRename = { photo ->
                                        val uri = photo.uri.toString()
                                        uri !in queued && uri !in keptUris && uri !in reviewed && uri !in processed &&
                                            vm.isGalleryPhotoCurrent(photo, permissionRefresh)
                                    },
                                    previewBurst = if (repairRegistry != null && repairUiCapability(context)) {
                                        { selected -> vm.previewBurstUngroup(selected, permissionRefresh) }
                                    } else null,
                                    applyBurst = if (repairRegistry != null && repairUiCapability(context)) {
                                        { review, expected, scopeRevision ->
                                            if (compareSession.combined.result === expected && compareSession.scopeRevision == scopeRevision &&
                                                review.photos.all { vm.isGalleryPhotoCurrent(it, permissionRefresh) }) {
                                                repairVisitFence.observeReadAccess(currentRepairReadAccess())
                                                val visit = repairVisitFence.capture()
                                                vm.ungroupSelectedBurst(review, permissionRefresh, consentScope,
                                                    stillOnRoute = {
                                                        repairVisitCurrent("compare", visit) &&
                                                            compareSession.scopeRevision == scopeRevision &&
                                                            lifecycle.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                                                            approvedUris.isEmpty() && preparingConsent.isEmpty()
                                                    },
                                                    requestConsent = { intent -> awaitRepairActivityConsent(repairRegistry, lifecycle.lifecycle, intent) })
                                            }
                                        }
                                    } else null,
                                    sortEligibleByMode = eligibleToSort,
                                    onSortGroup = { group -> if (!reviewBusy && maxEligibleGroupMembers(group.photos, eligibleToSort.values) >= 2) sortGroup = group },
                                    accessNotice = if (access != MediaAccess.FULL || videoAccess != MediaAccess.FULL)
                                        "Only accessible photos and videos are checked." else null,
                                    actions = ComparisonActions(
                                        pending.associateBy { it.photoUri },
                                        localReviewState.orEmpty().associateBy { it.photoUri },
                                        kept.associateBy { it.photoUri }, emptyMap(), knownPaths, photos, aliases,
                                        { vm.isGalleryPhotoCurrent(it, permissionRefresh) },
                                        { items, action, path, rows, reviews, done -> vm.comparisonAction(items, action, path, permissionRefresh, rows, reviews, done, enforceSwipeExclusions = false) },
                                        ::openReview,
                                        { folders, first, second, rows, reviews, done ->
                                            vm.decideDuplicateFolders(folders, first, second, permissionRefresh, rows, reviews, done, enforceSwipeExclusions = false)
                                        },
                                        { plan, rows, reviews, done ->
                                            vm.decideExactDuplicates(plan, permissionRefresh, rows, reviews, done, enforceSwipeExclusions = false)
                                        }
                                    )
                                )
                                sortGroup?.let { group ->
                                    val current = compareSession.combined.result
                                    val valid = current != null && group in
                                        (current.exact.groups + current.visual.groups + current.similar.groups + current.burst.groups)
                                    if (valid && !reviewBusy && galleryCurrent && group.photos.all { vm.isGalleryPhotoCurrent(it, permissionRefresh) }) {
                                        AlertDialog(onDismissRequest = { sortGroup = null },
                                            title = { Text("Sort group") },
                                            text = {
                                                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())
                                                    .semantics { testTagsAsResourceId = true }) {
                                                    Text("Choose a sorting mode. Only eligible frames in its existing source and date filters will be included. No decisions are made.")
                                                    sortModes.forEach { mode ->
                                                        val base = baseFor(mode)
                                                        val eligible = group.photos.filter { it in eligibleToSort[base].orEmpty() }
                                                        TextButton(enabled = eligible.size >= 2, onClick = {
                                                            val scope = vm.sortScope(base)
                                                            val now = java.time.Instant.now()
                                                            val chosen = if (scope == null) emptyList() else group.photos.filter {
                                                                groupEligible(it, mode, scope, now)
                                                            }
                                                            if (scope != null && chosen == eligible && chosen.size >= 2 &&
                                                                !reviewBusy && route == "compare" && vm.scopeRevision.value == scopeRevision &&
                                                                (mode == null || vm.pairs.value.orEmpty().any { it == mode }) &&
                                                                compareSession.combined.result === current && base !in vm.scopeSavingModes.value) {
                                                                val state = sortSimilarityRoute.stateFor(base, scope.cursorKey(base), mode)
                                                                state.closeComparison()
                                                                val selectedGroup = group.copy(photos = chosen)
                                                                state.activeGroup = selectedGroup
                                                                expectedSortGroupId = selectedGroup.id
                                                                pairId = mode?.id ?: -1L
                                                                sortVisitId++
                                                                sortReturnRoute = "compare"
                                                                preserveSortTerminalKey = null
                                                                sortGroup = null
                                                                navigateTo("sort")
                                                            }
                                                        }, modifier = Modifier.fillMaxWidth().testTag("compareSortMode:${mode?.id ?: -1L}")) {
                                                            Text((mode?.let { pairDisplayName(it, aliases) } ?: "Keep / Trash") +
                                                                " · ${eligible.size}/${group.photos.size} eligible")
                                                        }
                                                    }
                                                }
                                            },
                                            confirmButton = { TextButton(onClick = { sortGroup = null }) { Text("Cancel") } })
                                    } else LaunchedEffect(group) { sortGroup = null }
                                }
                                if (!vm.repairUiBusy) vm.burstUngroupOutcome?.let { outcome ->
                                    BurstUngroupResultDialog(outcome, onClose = vm::dismissBurstUngroupOutcome)
                                }
                            }
                            "dateRepair" -> {
                                val failed = (access != MediaAccess.DENIED && snapshot.photoFailed) ||
                                    (videoAccess != MediaAccess.DENIED && snapshot.videoFailed) || !anyMediaAccess
                                DateRepairScreen(photos, galleryCurrent && !failed && anyMediaAccess,
                                    galleryCurrent && failed, permissionRefresh, access, videoAccess,
                                    granted(Manifest.permission.ACCESS_MEDIA_LOCATION), aliases,
                                    dateRepairSession, { vm.isGalleryPhotoCurrent(it, permissionRefresh) },
                                    ::refreshGalleryForUser, ::back, ::requestOperationNotifications,
                                    operationBusy = reviewBusy || approvedUris.isNotEmpty() || preparingConsent.isNotEmpty(),
                                    indexCompletionPending = indexCompletionPending,
                                    onOriginalAccess = ::allowDateOriginalAccess, onManageAccess = ::openAppSettings,
                                    repairEnabled = repairRegistry != null && repairUiCapability(context),
                                    physicalRepairBlocked = repairRecoveryPending != false,
                                    repairProgress = vm.repairProgress, onStopRepair = vm::requestRepairStop,
                                    preparation = vm.datePreparation, onCancelPreparation = vm::cancelDatePreparation,
                                    onRefreshIndex = { approval ->
                                        val registry = repairRegistry
                                        repairVisitFence.observeReadAccess(currentRepairReadAccess())
                                        val visit = repairVisitFence.capture()
                                        if (registry == null) vm.report("Android photo repair confirmation is unavailable.")
                                        else vm.refreshSelectedDates(approval, permissionRefresh, consentScope,
                                            stillOnRoute = {
                                                repairVisitCurrent("dateRepair", visit) &&
                                                    lifecycle.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                                                    approvedUris.isEmpty() && preparingConsent.isEmpty()
                                            },
                                            requestConsent = { intent ->
                                                awaitRepairActivityConsent(registry, lifecycle.lifecycle, intent)
                                            })
                                    })
                            }
                            "editor" -> RetainedPairEditorRoute(editorStateHolder, pairId, pair, ::back) { resolved ->
                                PairEditorScreen(
                                    pair = resolved,
                                    knownPaths = knownPaths,
                                    photos = photos,
                                    exclusions = exclusions.asFolderRules(),
                                    onSave = { l, r, sl, sr, leftName, rightName ->
                                        val editingId = pairId
                                        vm.savePair(resolved?.id ?: 0, l, r, sl, sr, leftName, rightName) {
                                            if (route == "editor" && pairId == editingId) closeEditorToHome()
                                        }
                                    },
                                    saving = pairSaving,
                                    aliases = aliases,
                                    pending = pending,
                                    removalBlocked = reviewBusy,
                                    onRemove = { saved, leftCount, rightCount ->
                                        vm.removePair(saved, leftCount, rightCount) {
                                            if (route == "editor" && pairId == saved.id) closeEditorToHome()
                                        }
                                    },
                                    onBack = { if (!pairSaving) back() }
                                )
                            }
                            "settings" -> SettingsScreen(
                                exclusions = exclusions,
                                knownPaths = knownPaths,
                                    photos = photos,
                                accessDescription = (when (access) {
                                    MediaAccess.FULL -> "Full photo access"
                                    MediaAccess.LIMITED -> "Limited photo access. Only selected photos are visible."
                                    MediaAccess.DENIED -> "No photo access"
                                }) + "\n" + when (videoAccess) {
                                    MediaAccess.FULL -> "Full video access"
                                    MediaAccess.LIMITED -> "Limited video access. Only selected videos are visible."
                                    MediaAccess.DENIED -> "No video access"
                                },
                                onSetExcluded = vm::setFolderExcluded,
                                onManageAccess = ::openAppSettings,
                                mediaManagementSupported = mediaManagementSupported,
                                mediaManagementGranted = mediaManagementGranted,
                                onManageMedia = ::openMediaManagementSettings,
                                allFilesGranted = allFilesGranted,
                                onManageAllFiles = ::openAllFilesSettings,
                                notificationAvailability = operationNotifications,
                                onManageNotifications = ::openNotificationSettings,
                                onRequestOperationNotifications = ::requestOperationNotifications,
                                appearance = appearance,
                                aliases = aliases,
                                configuration = OrganizerConfig(pairs, exclusions, aliasState.orEmpty(), appearance.name),
                                history = operationHistory.orEmpty(),
                                repairHistory = vm.repairHistory,
                                configTransfer = vm.configTransfer,
                                onExportConfiguration = { config ->
                                    vm.configTransfer.launchExportPicker(config) {
                                        configExport.launch("SwipePhotoCleaner-config.json")
                                    }
                                },
                                onReadConfiguration = {
                                    vm.configTransfer.launchImportPicker {
                                        configRead.launch(arrayOf("application/json", "text/plain"))
                                    }
                                },
                                onImportConfiguration = vm::importConfiguration,
                                onAppearanceChange = vm::setAppearance,
                                onBack = ::back
                            )
                            "sort" -> ResolvedPairRoute(pairId, pair, ::back, authoritative = true) { resolved ->
                                val mountedSortVisit = sortVisitId
                                SortDeckScreen(
                                    pair = resolved, photos = photos, pending = pending,
                                    kept = kept, exclusions = exclusions.asFolderRules(),
                                    localReviews = decisionState?.localReviews.orEmpty(),
                                    undoEvents = decisionState?.undoEvents.orEmpty(),
                                    processedEvents = decisionState?.processedEvents.orEmpty(),
                                    viewModel = vm, onClose = ::back,
                                    permissionRevision = permissionRefresh,
                                    galleryReady = galleryCurrent,
                                    galleryFailed = galleryCurrent && snapshot.failed,
                                    photoAccess = access, videoAccess = videoAccess,
                                    photoFailed = galleryCurrent && snapshot.photoFailed,
                                    videoFailed = galleryCurrent && snapshot.videoFailed,
                                    onGrantPhoto = ::allowPhotoAccess, onGrantVideo = ::allowVideoAccess,
                                    onRetryGallery = ::refreshGalleryForUser,
                                    onReviewDestination = ::openReview,
                                    aliases = aliases,
                                    similarityRoute = sortSimilarityRoute,
                                    expectedGroupId = expectedSortGroupId,
                                    onGroupChanged = { id ->
                                        if (sortVisitId == mountedSortVisit) expectedSortGroupId = id
                                    },
                                    preserveTerminalKey = preserveSortTerminalKey,
                                    onPreserveTerminal = { key ->
                                        if (sortVisitId == mountedSortVisit) preserveSortTerminalKey = key
                                    }
                                )
                            }
                            "review" -> ReviewScreen(
                                path = reviewPath,
                                aliases = aliases,
                                isTrash = reviewTrash,
                                pending = pending, photos = photos,
                                filter = reviewFilter,
                                visibleQueue = filteredReview,
                                unavailableRows = unavailableReview,
                                assessments = reviewAssessmentByUri,
                                onManageReviewAccess = ::openAppSettings,
                                showUnavailable = showUnavailableReview,
                                onToggleUnavailable = { showUnavailableReview = !showUnavailableReview },
                                eligibleSelection = selectionCandidates.keys,
                                checkingAvailability = reviewAvailabilityByUri.values.any { it == ReviewAvailability.UNCHECKED },
                                availabilityCheckFailed = galleryCurrent && reviewAvailabilityByUri.values.any { it == ReviewAvailability.UNCHECKED },
                                onRemoveUnavailable = { rows ->
                                    vm.removeUnavailableDecisions(rows, permissionRefresh)
                                },
                                onFilter = { changed ->
                                    if (reviewFilter != changed) {
                                        val destinationChanged = reviewFilter.target != changed.target ||
                                            reviewFilter.destination != changed.destination
                                        reviewFilter = changed
                                        showUnavailableReview = false
                                        selectedKeys = emptyMap()
                                        // Ordinary search/filter edits clear checks but retain
                                        // selection mode; changing queue group exits it.
                                        if (destinationChanged) selectionMode = false
                                        reviewScroll = 0
                                        reviewScrollOffset = 0
                                    }
                                },
                                onScrollChanged = { index, offset -> reviewScroll = index; reviewScrollOffset = offset },
                                onRetryVerification = ::refreshGalleryForUser,
                                onArchiveUnresolved = vm::archiveUnresolvedOperations,
                                selectionMode = selectionMode, selected = selected,
                                busy = reviewBusy || batchReceipt?.status == "running",
                                physicalRepairBlocked = repairRecoveryPending != false,
                                runningReceiptMatchesQueue = batchReceipt?.let { receipt ->
                                    reviewReceiptMatchesQueue(receipt.isTrash, currentOperation?.destinationPath,
                                        reviewTrash, reviewPath, reviewFilter.target, reviewFilter.destination)
                                } ?: false,
                                batchReceipt = batchReceipt?.takeIf { receipt ->
                                    val matchesTarget = reviewReceiptMatchesQueue(receipt.isTrash,
                                        currentOperation?.destinationPath, reviewTrash, reviewPath,
                                        reviewFilter.target, reviewFilter.destination)
                                    val successful = receipt.status == "completed" && receipt.verified == receipt.total
                                    receipt.status == "running" || (matchesTarget && (!successful || successMessage != null))
                                },
                                onDismissBatchReceipt = vm::dismissBatchReceipt,
                                canStopMove = canStopMove, moveStopRequested = moveStopRequested,
                                onStopMove = vm::requestMoveStop,
                                initialScroll = reviewScroll,
                                initialScrollOffset = reviewScrollOffset,
                                onToggleMode = {
                                    selectionMode = !selectionMode
                                    if (!selectionMode) selectedKeys = emptyMap()
                                },
                                onToggle = { uri ->
                                    if (uri !in selectionCandidates) {
                                        vm.report("This entry is not ready to execute. Inspect unavailable entries or operation details.")
                                    } else {
                                        selectionMode = true
                                        selectRows(if (uri in selected) selected - uri else selected + uri)
                                    }
                                },
                                onSelectAll = {
                                    val selectable = selectionCandidates.keys
                                    selectRows(if (selectable.isNotEmpty() && selected.containsAll(selectable))
                                        emptySet() else selectable)
                                },
                                onSetSelection = { requested ->
                                    // Revalidate against the current authoritative Review queue.
                                    val eligible = selectionCandidates.keys
                                    selectionMode = true
                                    selectRows(requested.intersect(eligible))
                                },
                                onPreview = { uri, scroll, offset ->
                                    previewUri = uri
                                    previewIndex = filteredReview.indexOfFirst { it.photoUri == uri }.coerceAtLeast(0)
                                    reviewScroll = scroll
                                    reviewScrollOffset = offset
                                    navigateTo("preview")
                                },
                                onChangeDestination = { rows, path ->
                                    val uris = rows.map { it.photoUri }.toSet()
                                    val currentPath = reviewPath
                                    val currentTrash = reviewTrash
                                    vm.changeDestinations(uris, path, rows) { saved ->
                                        if (saved && route == "review" && reviewPath == currentPath && reviewTrash == currentTrash) {
                                            selectedKeys = selectedKeys - uris
                                            if (selectedKeys.isEmpty()) selectionMode = false
                                        }
                                    }
                                },
                                onRemove = { rows -> vm.removeDecisions(rows.map { it.photoUri }.toSet(), rows) },
                                onQueueTrash = { rows -> val uris = rows.map { it.photoUri }.toSet(); vm.changeToTrash(uris, rows) { saved ->
                                    if (saved) { selectedKeys = selectedKeys - uris; if (selectedKeys.isEmpty()) selectionMode = false }
                                } },
                                onKeep = { rows -> val uris = rows.map { it.photoUri }.toSet(); vm.keepPending(uris, permissionRefresh, rows) { saved ->
                                    if (saved) { selectedKeys = selectedKeys - uris; if (selectedKeys.isEmpty()) selectionMode = false }
                                } },
                                canExecute = { item ->
                                    reviewAvailabilityByUri[item.photoUri] == ReviewAvailability.READY
                                },
                                onExecute = execute@ { uris ->
                                    if (vm.repairRecoveryPending.value != false) {
                                        vm.report("Previous photo repair is unresolved. Verify it before moving or trashing files.")
                                        return@execute
                                    }
                                    val rows = filteredReview.filter { it.photoUri in uris && it.photoUri in selectionCandidates }
                                    val groups = rows.groupBy { it.target to it.destinationPath }
                                    if (rows.size != uris.size || groups.size != 1) {
                                        vm.report("Select one destination or the trash queue at a time for system consent.")
                                    } else {
                                    val (target, destination) = groups.keys.single()
                                    confirmationTrash = target == "trash"
                                    confirmationPath = destination
                                    confirmationRemaining = (rows.size - ConsentBatch.MAX_CONSENT_ITEMS).coerceAtLeast(0)
                                    confirmationRows = rows.take(ConsentBatch.MAX_CONSENT_ITEMS)
                                    confirmation = confirmationRows.map { it.photoUri }.toSet()
                                    requestOperationNotifications()
                                    }
                                },
                                onBack = ::back
                            )
                            "preview" -> {
                                val queue = filteredReview
                                val queueContext = reviewQueueContext(reviewPath, reviewTrash, reviewFilter, aliases)
                                AlbumPreviewScreen(
                                    title = queueContext.title,
                                    path = queueContext.path,
                                    queue = queue,
                                    photos = photos,
                                    openedUri = previewUri,
                                    onPageChanged = { uri, index -> previewUri = uri; previewIndex = index },
                                    openedIndex = previewIndex,
                                    aliases = aliases,
                                    busy = reviewBusy,
                                    galleryReady = galleryCurrent,
                                    showDecisionContext = reviewPath == null && !reviewTrash,
                                    onBack = ::back,
                                    onCorrection = { row, action, path ->
                                        val uri = row.photoUri
                                        val expected = listOf(row)
                                        if (row in queue) when (action) {
                                            "keep" -> vm.keepPending(setOf(uri), permissionRefresh, expected)
                                            "trash" -> vm.changeToTrash(setOf(uri), expected)
                                            "folder" -> path?.let { vm.changeDestinations(setOf(uri), it, expected) }
                                            "remove" -> vm.removeDecisions(setOf(uri), expected)
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
              }
                // Temporary repair status occupies the existing feedback region
                // only while ordinary Sort controls are disabled by a repair.
                // Never shrink the normal swipe viewport or add a new route.
                vm.repairProgress?.takeIf { it.kind == RepairBatchKind.BURST && route == "compare" }?.let { progress ->
                    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Renaming burst frames · ${progress.verified}/${progress.total} checked",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                            LinearProgressIndicator(progress = { progress.verified.toFloat() / progress.total },
                                modifier = Modifier.fillMaxWidth())
                            Text("Stop affects only later frames. Progress is provisional until final verification.",
                                style = MaterialTheme.typography.bodySmall)
                            CompactScanAction(if (progress.stopRequested) "Stopping after current" else "Stop after current",
                                Icons.Default.Close, onClick = { vm.requestRepairStop(progress.attemptId) },
                                enabled = progress.canStop,
                                modifier = Modifier.semantics { testTagsAsResourceId = true }.testTag("burstRepairStop"))
                        }
                    }
                }
                // Feedback participates in layout instead of overlaying the deck,
                // Undo, source selector or review confirmation. Successful batch
                // feedback expires, but the receipt remains in Home and Review.
                val galleryFailed = anyMediaAccess && galleryCurrent && snapshot.failed
                // Keep the durable fence visible on Home and Review even after
                // transient feedback is dismissed. Never take space from the
                // Sort photo stage or offer an override/replay of a repair.
                val recoveryNotice = message == null && !galleryFailed && roomReady &&
                    repairRecoveryPending == true && !reviewBusy &&
                    route in setOf("home", "review")
                val feedback = message ?: when {
                    galleryFailed -> "Gallery unavailable."
                    recoveryNotice -> "Previous photo repair unresolved. File changes are paused."
                    else -> successMessage
                }
                if (feedback != null) {
                    val colors = MaterialTheme.colorScheme
                    val isFailure = message == null && (galleryFailed || recoveryNotice)
                    val isSuccess = message == null && !galleryFailed && !recoveryNotice && successMessage != null
                    val container = when {
                        isFailure -> colors.errorContainer
                        isSuccess -> colors.tertiaryContainer
                        else -> colors.surfaceContainerHigh
                    }
                    val foreground = when {
                        isFailure -> colors.onErrorContainer
                        isSuccess -> colors.onTertiaryContainer
                        else -> colors.onSurface
                    }
                    Surface(Modifier.fillMaxWidth().then(if (recoveryNotice)
                        Modifier.semantics { testTagsAsResourceId = true }.testTag("repairRecoveryStatus")
                        else Modifier), color = container, contentColor = foreground) {
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(feedback, Modifier.weight(1f).heightIn(max = 96.dp)
                                .verticalScroll(rememberScrollState()).semantics { liveRegion = LiveRegionMode.Polite }
                                .organizerEntrance(feedback), style = MaterialTheme.typography.bodySmall,
                                color = foreground)
                            if (galleryFailed) TextButton(onClick = {
                                vm.clearMessage()
                                renewPermissionRevision()
                            }) { Text("Retry") }
                            else if (recoveryNotice) {
                                val originalGranted = granted(Manifest.permission.ACCESS_MEDIA_LOCATION)
                                val canVerify = access == MediaAccess.FULL && originalGranted
                                TextButton(
                                    enabled = approvedUris.isEmpty() && preparingConsent.isEmpty() && !pairSaving,
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("repairRecoveryVerify"),
                                    onClick = {
                                        when {
                                            mediaReadAccess(context, MediaKind.PHOTO) != MediaAccess.FULL -> openAppSettings()
                                            !granted(Manifest.permission.ACCESS_MEDIA_LOCATION) -> allowDateOriginalAccess()
                                            else -> refreshGalleryForUser()
                                        }
                                    }) { Text(if (canVerify) "Verify repair"
                                        else if (access != MediaAccess.FULL) "Manage access" else "Allow originals") }
                            } else TextButton(onClick = {
                                if (message != null) vm.clearMessage() else vm.clearSuccess()
                            }) { Text("Dismiss") }
                        }
                    }
                }
            }
        }
        if (route == "editor" && editorGateExit != null) {
            AlertDialog(
                onDismissRequest = { editorGateExit = null },
                title = { Text("Leave pair editor?") },
                text = { Text("Any unsaved changes will be discarded. Your saved pair and pending decisions will not change.") },
                confirmButton = { TextButton(enabled = !pairSaving, onClick = {
                    if (editorGateExit == "metadata") metadataMode = true
                    closeEditorToHome()
                }) { Text("Discard and leave") } },
                dismissButton = { TextButton(onClick = { editorGateExit = null }) { Text("Cancel") } }
            )
        }
        if (confirmation != null) {
            val chosen = confirmation.orEmpty()
            val confirmationReady = reviewConfirmationReady(chosen, reviewAvailabilityByUri)
            val checkingConfirmation = chosen.any { reviewAvailabilityByUri[it] == ReviewAvailability.UNCHECKED }
            val includesVideo = chosen.any { mediaKindForUri(Uri.parse(it)) == MediaKind.VIDEO }
            val singular = if (includesVideo) "item" else "photo"
            val plural = if (includesVideo) "items" else "photos"
            AlertDialog(
                onDismissRequest = { if (!working) confirmation = null },
                modifier = Modifier.semantics { testTagsAsResourceId = true },
                title = { Text(if (confirmationTrash) "Move to system trash?" else "Move $plural?") },
                text = {
                    Text((if (chosen.size == 1) "1 selected $singular. "
                        else "${chosen.size} selected $plural. ") +
                        (if (confirmationTrash) "Move these files to system trash. Space may not be freed until trash is emptied."
                        else "Move to: " + (confirmationPath ?: "Unknown") + ".") +
                        (if (mediaManagementGranted) " Android may still ask for confirmation if access changes or the device requires it."
                        else " Android will request permission before the operation.") +
                        (if (confirmationRemaining > 0) " The remaining $confirmationRemaining items stay pending for a separate explicit consent." else "") +
                        (if (confirmationReady) "" else if (checkingConfirmation)
                            "\n\nChecking media availability…" else
                            "\n\nSelection changed. Cancel and review the available items again.") +
                        (if (repairRecoveryPending != false)
                            "\n\nA previous photo repair is unresolved. Close this review and verify it first." else ""))
                },
                confirmButton = {
                    TextButton(
                        enabled = roomReady && !reviewBusy && repairRecoveryPending == false &&
                            approvedUris.isEmpty() && preparingConsent.isEmpty() && confirmationReady,
                        modifier = Modifier.testTag("reviewConfirmContinue"),
                        onClick = {
                            if (vm.repairRecoveryPending.value != false || preparingConsent.isNotEmpty() ||
                                approvedUris.isNotEmpty() ||
                                !reviewConfirmationReady(chosen, reviewAvailabilityByUri)) return@TextButton
                            val entries = pending.filter { it.photoUri in chosen &&
                                (if (confirmationTrash) it.target == "trash"
                                    else it.target == "folder" && it.destinationPath == confirmationPath) }
                            if (entries.size != chosen.size || entries.isEmpty() || entries.toSet() != confirmationRows.toSet()) {
                                confirmation = null
                                vm.report("Selection changed. Review the pending list before retrying.")
                            } else if (entries.any { it.operationLocked }) {
                                confirmation = null
                                vm.report("Unverified in-flight photos cannot be submitted again. Check Review details.")
                            } else if (!reviewConfirmationReady(chosen, reviewAvailabilityByUri)) {
                                confirmation = null
                                vm.report("Media availability changed. Select the remaining available entries again.")
                            } else if (!confirmationTrash && entries.any {
                                val kind = mediaKindForUri(Uri.parse(it.photoUri))
                                kind == null || mediaReadAccess(context, kind) != MediaAccess.FULL
                            }) {
                                vm.report(if (includesVideo)
                                    "Full access for every selected media type is required to check destination name collisions."
                                    else "Full photo access is required to check destination name collisions.")
                            } else if (!ConsentBatch.isWithinLimit(entries.size)) {
                                confirmation = null
                                vm.report("Android limits consent batches. Select up to 2000 $plural.")
                            } else {
                                val trash = confirmationTrash
                                val destination = confirmationPath
                                preparingConsent = chosen
                                vm.markConsentPending(chosen)
                                consentScope.launch {
                                    val request = try {
                                        vm.prepareConsent(chosen, trash, destination, entries.associate { it.photoUri to it.decisionFingerprint() })
                                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                        vm.clearConsentPending()
                                        throw cancelled
                                    } finally {
                                        preparingConsent = emptySet()
                                    }
                                    if (confirmation != chosen || request == null) {
                                        vm.clearConsentPending()
                                        confirmation = null
                                        return@launch
                                    }
                                    confirmation = null
                                    if (entries.any {
                                        val kind = mediaKindForUri(Uri.parse(it.photoUri))
                                        kind == null || (if (trash) mediaReadAccess(context, kind) == MediaAccess.DENIED
                                            else mediaReadAccess(context, kind) != MediaAccess.FULL)
                                    }) {
                                        vm.clearConsentPending()
                                        vm.report("Media access changed. Selected items remain pending.")
                                        return@launch
                                    }
                                    try {
                                        approvedUris = entries.map { it.photoUri }
                                        approvedFingerprints = ConsentBatch.packFingerprints(entries.map { it.decisionFingerprint() })
                                        approvedSelectionKeys = ConsentBatch.packFingerprints(entries.map { it.selectionFingerprint() })
                                        vm.markConsentPending(approvedUris.toSet())
                                        approvedTrash = trash
                                        approvedDestination = destination
                                        systemConsent.launch(IntentSenderRequest.Builder(request.intentSender).build())
                                    } catch (error: Exception) {
                                        approvedUris = emptyList()
                                        approvedFingerprints = byteArrayOf()
                                        approvedSelectionKeys = byteArrayOf()
                                        approvedDestination = null
                                        vm.clearConsentPending()
                                        vm.report("Unable to request Android permission: " +
                                            (error.message ?: "unknown error"))
                                    }
                                }
                            }
                        }
                    ) { Text("Continue") }
                },
                dismissButton = {
                    TextButton(enabled = !working, modifier = Modifier.testTag("reviewConfirmCancel"),
                        onClick = { confirmation = null }) { Text("Cancel") }
                }
            )
        }
    }
}

/** Keep every permission/recovery action reachable in short windows and at
 * large font scales, while centering the same content when it fits. */
@Composable
internal fun GalleryAccessGate(
    onGrantPhoto: () -> Unit,
    onGrantVideo: () -> Unit,
    onOpenSettings: () -> Unit,
    canManagePending: Boolean,
    onManagePending: () -> Unit,
    allFilesGranted: Boolean = false,
    onManageAllFiles: () -> Unit = {}
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight).padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("Gallery access", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(8.dp))
            Text("Photo or video access is required to browse your accessible gallery.")
            Text("You can manage saved pending items without granting access.",
                style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(16.dp))
            Button(onClick = onGrantPhoto) { Text("Grant photo access") }
            OutlinedButton(onClick = onGrantVideo) { Text("Grant video access") }
            OutlinedButton(onClick = onOpenSettings) { Text("Open Android settings") }
            if (allFilesGranted) {
                Text("For selected-only gallery access, turn off All files access first.",
                    style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = onManageAllFiles) { Text("Manage all files access") }
            }
            TextButton(enabled = canManagePending, onClick = onManagePending) {
                Text("Manage pending and settings")
            }
        }
    }
}

internal const val PAIR_EDITOR_DRAFT_KEY = "pair-editor"

/** Preserve only the active editor's saveable draft when a readiness gate
 * temporarily replaces its content. Explicit entry/exit clears the key. */
@Composable
internal fun RetainedPairEditorRoute(
    stateHolder: SaveableStateHolder,
    pairId: Long,
    pair: FolderPair?,
    onBack: () -> Unit,
    content: @Composable (FolderPair?) -> Unit
) = stateHolder.SaveableStateProvider(PAIR_EDITOR_DRAFT_KEY) {
    ResolvedPairRoute(pairId, pair, onBack, authoritative = true, content = content)
}

/**
 * A restored positive pair ID is not the null-pair sentinel. Room may still
 * be loading after a new activity/process; do not mount an actionable
 * Keep/Trash deck or New pair editor for that interval.
 */
@Composable
internal fun ResolvedPairRoute(
    pairId: Long,
    pair: FolderPair?,
    onBack: () -> Unit,
    authoritative: Boolean = false,
    content: @Composable (FolderPair?) -> Unit
) {
    if (pairId == -1L) {
        content(null)
    } else if (pair != null && pair.id == pairId) {
        content(pair)
    } else {
        Column(
            modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(if (authoritative) "This folder pair no longer exists." else "Loading folder pair…")
            NavigateBackButton(onBack)
        }
    }
}
