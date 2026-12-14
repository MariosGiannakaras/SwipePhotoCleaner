package com.marios.swipephotocleaner.data

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.marios.swipephotocleaner.testsupport.ConsentProbeActivity
import com.marios.swipephotocleaner.ui.awaitRepairActivityConsent
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*

/** AndroidX registry/lifecycle test with a controlled result source. No media
 * grant or provider write is simulated. The separate-UID batch probes use
 * the same production bridge with actual Android consent dialogs. */
internal suspend fun verifyRepairActivityConsentLifecycle(context: Context) =
    withContext(Dispatchers.Main.immediate) {
        withTimeout(10_000) {
            supervisorScope {
                val intent = PendingIntent.getActivity(context, 0,
                    Intent(context, ConsentProbeActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
                try {
                    val registry = ProbeRegistry()
                    val owner = ProbeOwner()
                    val stopped = async(start = CoroutineStart.UNDISPATCHED) {
                        awaitRepairActivityConsent(registry, owner.lifecycle, intent)
                    }
                    val stoppedCode = registry.codes.single()
                    owner.lifecycle.currentState = Lifecycle.State.CREATED
                    assertTrue(registry.dispatchResult(stoppedCode, Activity.RESULT_OK, null))
                    yield()
                    assertFalse("Stopped Activity must not consume approval", stopped.isCompleted)
                    owner.lifecycle.currentState = Lifecycle.State.STARTED
                    assertEquals(Activity.RESULT_OK, stopped.await())

                    val cancelled = async(start = CoroutineStart.UNDISPATCHED) {
                        awaitRepairActivityConsent(registry, owner.lifecycle, intent)
                    }
                    val cancelledCode = registry.codes.last()
                    cancelled.cancelAndJoin()
                    val fresh = async(start = CoroutineStart.UNDISPATCHED) {
                        awaitRepairActivityConsent(registry, owner.lifecycle, intent)
                    }
                    val freshCode = registry.codes.last()
                    assertNotEquals(cancelledCode, freshCode)
                    registry.dispatchResult(cancelledCode, Activity.RESULT_OK, null)
                    yield()
                    assertFalse("Late approval must not complete a new request", fresh.isCompleted)
                    assertTrue(registry.dispatchResult(freshCode, Activity.RESULT_CANCELED, null))
                    assertEquals(Activity.RESULT_CANCELED, fresh.await())

                    val destroyed = async(start = CoroutineStart.UNDISPATCHED) {
                        awaitRepairActivityConsent(registry, owner.lifecycle, intent)
                    }
                    val destroyedCode = registry.codes.last()
                    owner.lifecycle.currentState = Lifecycle.State.DESTROYED
                    destroyed.join()
                    assertTrue("Destroy before result must cancel without caller cancellation", destroyed.isCancelled)

                    val replacement = ProbeOwner()
                    val recreated = async(start = CoroutineStart.UNDISPATCHED) {
                        awaitRepairActivityConsent(registry, replacement.lifecycle, intent)
                    }
                    val recreatedCode = registry.codes.last()
                    assertNotEquals(destroyedCode, recreatedCode)
                    registry.dispatchResult(destroyedCode, Activity.RESULT_OK, null)
                    yield()
                    assertFalse("Old Activity approval must not cross the replacement boundary", recreated.isCompleted)
                    replacement.lifecycle.currentState = Lifecycle.State.CREATED
                    assertTrue(registry.dispatchResult(recreatedCode, Activity.RESULT_OK, null))
                    yield()
                    assertFalse(recreated.isCompleted)
                    replacement.lifecycle.currentState = Lifecycle.State.DESTROYED
                    recreated.join()
                    assertTrue("Destroy after delivery but before STARTED must cancel", recreated.isCancelled)
                } finally {
                    intent.cancel()
                }
            }
        }
    }

private class ProbeOwner : LifecycleOwner {
    override val lifecycle = LifecycleRegistry(this)
    init { lifecycle.currentState = Lifecycle.State.STARTED }
}

private class ProbeRegistry : ActivityResultRegistry() {
    val codes = mutableListOf<Int>()
    override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
        input: I, options: ActivityOptionsCompat?) {
        assertTrue(input is IntentSenderRequest)
        codes.add(requestCode)
    }
}
