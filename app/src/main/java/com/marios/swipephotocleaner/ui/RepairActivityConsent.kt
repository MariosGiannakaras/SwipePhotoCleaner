package com.marios.swipephotocleaner.ui

import android.app.PendingIntent
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Build
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

private const val OWNER_METADATA_PERMISSION =
    "com.android.providers.media.permission.ACCESS_MEDIA_OWNER_PACKAGE_NAME"

/** D24-97 opt-in debug source only. Normal debug and production manifests
 * do not declare this permission; a release must never enable this gate.
 * This is availability, not a read/write grant or eligibility of any file. */
internal fun repairUiCapability(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < 36 ||
        context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0 ||
        context.checkSelfPermission(OWNER_METADATA_PERMISSION) != PackageManager.PERMISSION_GRANTED)
        return false
    return try {
        context.packageManager.getPermissionInfo(OWNER_METADATA_PERMISSION, 0).protection ==
            PermissionInfo.PROTECTION_NORMAL
    } catch (_: Exception) {
        false
    }
}

/** Register a unique, unsaved request key for this Activity instance.
 * A late result after cancellation/recreation has no matching new launcher.
 * The caller runs in the composition's scope and owns coordinator cleanup.
 * Do not persist a grant, PendingIntent, or approval in saved state. */
internal suspend fun awaitRepairActivityConsent(registry: ActivityResultRegistry, lifecycle: Lifecycle,
    intent: PendingIntent): Int = withContext(Dispatchers.Main.immediate) {
    currentCoroutineContext().ensureActive()
    check(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    val answer = CompletableDeferred<Int>()
    val launcher = registry.register("photo-repair:" + UUID.randomUUID(),
        ActivityResultContracts.StartIntentSenderForResult()) { response ->
        answer.complete(response.resultCode)
    }
    val destruction = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_DESTROY)
            answer.cancel(CancellationException("Repair Activity destroyed"))
    }
    try {
        lifecycle.addObserver(destruction)
        currentCoroutineContext().ensureActive()
        launcher.launch(IntentSenderRequest.Builder(intent.intentSender).build())
        val result = answer.await()
        // The native result can be delivered before the Activity resumes.
        // Never start provider work while the granting Activity is stopped.
        while (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            if (lifecycle.currentState == Lifecycle.State.DESTROYED)
                throw CancellationException("Repair Activity destroyed")
            lifecycle.currentStateFlow.first {
                it == Lifecycle.State.DESTROYED || it.isAtLeast(Lifecycle.State.STARTED)
            }
        }
        currentCoroutineContext().ensureActive()
        result
    } finally {
        try {
            lifecycle.removeObserver(destruction)
        } finally {
            launcher.unregister()
            answer.cancel()
        }
    }
}
