package com.marios.swipephotocleaner.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.BroadcastReceiver
import android.net.Uri
import android.content.Intent
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.marios.swipephotocleaner.MainActivity
import com.marios.swipephotocleaner.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/** Treat absent channels as available for first use, but never override a
 * user's blocked channel. The foreground-service contract is separate. */
internal data class OperationNotificationAvailability(val analysis: Boolean, val media: Boolean) {
    val label: String get() = when {
        analysis && media -> "Enabled"
        analysis -> "Analysis only — photo operation notifications disabled."
        media -> "Photo operations only — analysis notifications disabled."
        else -> "Disabled — progress remains available inside the app."
    }
}

internal fun operationNotificationAvailability(context: Context): OperationNotificationAvailability =
    runCatching {
        val manager = context.getSystemService(NotificationManager::class.java)
            ?: return@runCatching OperationNotificationAvailability(false, false)
        val enabled = manager.areNotificationsEnabled()
        fun available(channel: String) = enabled &&
            manager.getNotificationChannel(channel)?.importance != NotificationManager.IMPORTANCE_NONE
        OperationNotificationAvailability(available(OperationNotification.CHANNEL),
            available(MediaBatchService.CHANNEL))
    }.getOrDefault(OperationNotificationAvailability(false, false))

/** Ordinary task notifications, not a foreground-service or process-survival
 * promise. Only a genuinely slow operation posts; each invocation has its
 * own identity. All notification state is confined to Main. */
internal class OperationNotification(context: Context, private val title: String,
    private val onCancel: (() -> Unit)? = null,
    private val actionLabel: String = "Cancel",
    private val actionAvailable: () -> Boolean = { true }) {
    companion object {
        internal const val CHANNEL = "long_operations"
        private val processPrefix = "operation:" + UUID.randomUUID() + ":"
        /** A killed process cannot finish its ordinary progress record. Only
         * retire old-process ongoing records, never completed results or the
         * separate physical-operation foreground service. */
        fun clearInterrupted(context: Context) {
            runCatching {
                val manager = context.getSystemService(NotificationManager::class.java) ?: return
                manager.activeNotifications.filter {
                    it.tag?.startsWith("operation:") == true && !it.tag.startsWith(processPrefix) &&
                        it.notification.flags and android.app.Notification.FLAG_ONGOING_EVENT != 0
                }.forEach { manager.cancel(it.tag, it.id) }
            }
        }
    }
    private val app = context.applicationContext
    private val tag = processPrefix + UUID.randomUUID()
    private val manager get() = app.getSystemService(NotificationManager::class.java)
    private var visible = false
    private var finished = false
    private var cancellationRequested = false
    private var lastUpdate = 0L
    private var stage = "Working…"
    private var done = 0
    private var total = 0

    private fun publish(terminal: String? = null): Boolean = runCatching {
        val notificationManager = manager ?: return@runCatching false
        if (!notificationManager.areNotificationsEnabled()) return@runCatching false
        notificationManager.createNotificationChannel(NotificationChannel(
            CHANNEL, "Analysis and other operations", NotificationManager.IMPORTANCE_LOW))
        // App-wide permission can be enabled while this individual channel
        // is disabled. Never treat a blocked channel as a published record.
        if (notificationManager.getNotificationChannel(CHANNEL)?.importance ==
            NotificationManager.IMPORTANCE_NONE) return@runCatching false
        val open = PendingIntent.getActivity(app, 0,
            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val determinate = total > 0 && done < total
        val builder = NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentText(terminal ?: if (determinate) "$stage · $done/$total" else stage)
            .setContentIntent(open)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            .setOngoing(terminal == null)
            .setAutoCancel(terminal != null)
            .setShowWhen(terminal != null)
            .setProgress(if (terminal == null && determinate) total else 0,
                if (terminal == null && determinate) done else 0, terminal == null && !determinate)
        if (terminal == null && !cancellationRequested && onCancel != null && actionAvailable()) {
            OperationActionReceiver.register(tag) {
                if (!finished && !cancellationRequested && actionAvailable()) {
                    cancellationRequested = true
                    onCancel.invoke()
                }
            }
            builder.addAction(R.drawable.ic_launcher_monochrome, actionLabel,
                OperationActionReceiver.cancelIntent(app, tag))
        } else {
            OperationActionReceiver.retire(tag)
        }
        notificationManager.notify(tag, 720, builder.build())
        true
    }.getOrDefault(false)

    internal fun show() {
        if (finished || visible) return
        visible = publish()
        lastUpdate = SystemClock.elapsedRealtime()
    }

    suspend fun progress(stage: String, done: Int = 0, total: Int = 0) = withContext(Dispatchers.Main.immediate) {
        if (finished) return@withContext
        this@OperationNotification.stage = stage
        this@OperationNotification.total = total.coerceAtLeast(0)
        this@OperationNotification.done = done.coerceIn(0, this@OperationNotification.total)
        val now = SystemClock.elapsedRealtime()
        if (visible && now - lastUpdate >= 1_000L) {
            // If dismissed, do not resurrect an ordinary progress record.
            val active = runCatching { manager?.activeNotifications?.any {
                it.tag == tag && it.id == 720
            } == true }.getOrDefault(false)
            if (active) publish()
            lastUpdate = now
        }
    }

    internal fun finish(summary: String) {
        if (finished) return
        finished = true
        OperationActionReceiver.retire(tag)
        if (visible) {
            if (!publish(summary)) runCatching { manager?.cancel(tag, 720) }
        }
    }
}

/** Delayed progress, throttled updates, truthful result-specific terminal.
 * Cancellation always retires the running notification. Does not swallow
 * operation failure or change the caller's existing transaction/guards. */
internal suspend fun <T> notifiedOperation(context: Context, title: String,
    completion: (T) -> String, enabled: Boolean = true,
    onCancel: (() -> Unit)? = null, actionLabel: String = "Cancel",
    actionAvailable: () -> Boolean = { true }, work: suspend (OperationNotification) -> T): T =
    withContext(Dispatchers.Main.immediate) {
        coroutineScope {
            val notice = OperationNotification(context, title, onCancel, actionLabel, actionAvailable)
            val timer = if (enabled) launch { delay(1_500L); notice.show() } else null
            var terminal = "Operation failed"
            try {
                val value = work(notice)
                terminal = completion(value)
                value
            } catch (cancelled: CancellationException) {
                terminal = "Operation cancelled"
                throw cancelled
            } finally {
                timer?.cancel()
                withContext(NonCancellable + Dispatchers.Main.immediate) { notice.finish(terminal) }
            }
        }
    }

internal fun localOperationResult(saved: Boolean): String =
    if (saved) "Local decisions saved" else "Not saved · review required"

/** Non-exported, explicit immutable per-attempt notification action. The
 * registry is main-thread confined and process-local; old actions cannot
 * cancel a replacement attempt or authorize a media write. */
class OperationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.data?.scheme != "spc-operation") return
        val token = intent.data?.schemeSpecificPart ?: return
        when (intent.action) {
            CANCEL_ANALYSIS -> callbacks.remove(token)?.invoke()
            STOP_MOVE -> MediaBatchRuntime.requestMoveStop(token)
        }
    }

    companion object {
        private const val CANCEL_ANALYSIS = "com.marios.swipephotocleaner.CANCEL_ANALYSIS"
        private const val STOP_MOVE = "com.marios.swipephotocleaner.STOP_MOVE"
        private val callbacks = mutableMapOf<String, () -> Unit>()

        internal fun register(token: String, cancel: () -> Unit) {
            callbacks[token] = cancel
        }

        internal fun retire(token: String) { callbacks.remove(token) }

        internal fun cancelIntent(context: Context, token: String): PendingIntent =
            controlIntent(context, CANCEL_ANALYSIS, token)

        internal fun stopMoveIntent(context: Context, batchId: String): PendingIntent =
            controlIntent(context, STOP_MOVE, batchId)

        private fun controlIntent(context: Context, action: String, token: String): PendingIntent =
            PendingIntent.getBroadcast(context, 0,
                Intent(context, OperationActionReceiver::class.java).setAction(action)
                    .setData(Uri.fromParts("spc-operation", token, null)),
                PendingIntent.FLAG_IMMUTABLE)
    }
}
