package com.marios.swipephotocleaner.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.marios.swipephotocleaner.MainActivity
import com.marios.swipephotocleaner.R
import com.marios.swipephotocleaner.core.ConsentBatch
import com.marios.swipephotocleaner.core.ConsentRow
import com.marios.swipephotocleaner.core.trashNotificationPresentation
import com.marios.swipephotocleaner.core.stoppedMoveSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Only the already approved, exact in-memory batch can run. No sticky
 * restart, no exported command, no file deletion or reusable grant. */
class MediaBatchService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private val notifications get() = requireNotNull(getSystemService(NotificationManager::class.java))

    companion object {
        internal const val CHANNEL = "media_operations"
        internal const val NOTIFICATION = 710
        // Never update a promoted foreground record into a terminal record.
        // Android may retain/drop same-ID updates; the final receipt is an
        // independent ordinary notification, not another progress update.
        internal const val RESULT_NOTIFICATION = 711
        // Reserve prominent system surfaces for a substantial, user-approved batch.
        internal const val LIVE_UPDATE_MIN_ITEMS = 10
        // Android may shed rapid updates of the same notification. Leave
        // capacity for the terminal summary, especially after a fast batch.
        internal const val PROGRESS_UPDATE_INTERVAL_MS = 1_000L
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifications.createNotificationChannel(NotificationChannel(CHANNEL,
            "Photo operations", NotificationManager.IMPORTANCE_LOW))
    }

    private fun notification(receipt: BatchReceipt): Notification {
        val ongoing = receipt.status == "running"
        val stopping = ongoing && !receipt.isTrash && MediaBatchRuntime.isMoveStopRequested(receipt.batchId)
        val trashPresentation = if (receipt.isTrash) trashNotificationPresentation(
            receipt.total, receipt.processed, receipt.verified, receipt.status) else null
        val title = trashPresentation?.title ?: when {
            receipt.status == "interrupted" -> "Photo operation interrupted"
            receipt.status == "stopped" -> "Move stopped"
            stopping -> "Stopping after current item"
            !ongoing && receipt.verified < receipt.total -> "Photo operation needs review"
            !ongoing -> "Photo operation completed"
            else -> "Moving photos"
        }
        val checked = trashPresentation?.checked ?: receipt.processed.coerceIn(0, receipt.total)
        val verified = receipt.verified
        val summary = "$checked/${receipt.total} checked · $verified verified · " +
            "${receipt.total - verified} not yet verified"
        val finalSummary = "$verified of ${receipt.total} verified · ${receipt.total - verified} need review"
        val text = trashPresentation?.text ?: when {
            ongoing -> summary
            receipt.status == "stopped" -> stoppedMoveSummary(receipt.total, receipt.processed, receipt.verified)
            else -> finalSummary
        }
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setShowWhen(!ongoing)
            .setProgress(if (ongoing) receipt.total else 0, if (ongoing) checked else 0, false)
        if (ongoing) {
            builder.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            if (!receipt.isTrash && !stopping && checked < receipt.total &&
                MediaBatchRuntime.moveStop.value?.batchId == receipt.batchId) {
                builder.addAction(R.drawable.ic_launcher_monochrome, "Stop after current",
                    OperationActionReceiver.stopMoveIntent(this, receipt.batchId))
            }
        }
        if (ongoing && receipt.total > 0 && Build.VERSION.SDK_INT >= 36) {
            // Android 16+ native progress UI. The ordinary progress extras are
            // still set for compatible listeners. A Live Update is a request,
            // never a guarantee: system/user/OEM policy may keep it ordinary.
            builder.setStyle(NotificationCompat.ProgressStyle()
                .setProgressSegments(listOf(NotificationCompat.ProgressStyle.Segment(receipt.total)))
                .setProgress(checked))
            if (receipt.total >= LIVE_UPDATE_MIN_ITEMS && checked < receipt.total) {
                builder.setRequestPromotedOngoing(true)
                    .setShortCriticalText("${checked * 100L / receipt.total}%")
            }
        } else {
            builder.setStyle(NotificationCompat.BigTextStyle()
                .bigText(text))
        }
        return builder.build()
    }

    private fun publish(receipt: BatchReceipt) {
        // A denied/disabled notification permission must not alter media outcome.
        runCatching {
            // Do not recreate a progress notification the user dismissed.
            // The durable receipt still advances and final status is ordinary.
            if (receipt.status != "running" || notifications.activeNotifications.any {
                    it.id == NOTIFICATION
                }) {
                notifications.notify(if (receipt.status == "running") NOTIFICATION else RESULT_NOTIFICATION,
                    notification(receipt))
                if (receipt.status != "running") android.util.Log.i(
                    "SPC_BATCH_NOTIFICATION", "terminal status=${receipt.status} checked=${receipt.processed} verified=${receipt.verified} total=${receipt.total}")
            }
        }.onFailure {
            android.util.Log.w("SPC_BATCH_NOTIFICATION", "publication rejected: ${it.javaClass.simpleName}")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (job?.isActive == true) return START_NOT_STICKY
        val ticket = MediaBatchRuntime.consume(intent)
        if (ticket == null) {
            // No live authorization is available (e.g. process was killed
            // before the start arrived). Satisfy the foreground start contract
            // without touching the MediaStore or accepting a stale intent.
            try {
                val rejected = BatchReceipt(batchId = "interrupted", isTrash = false, total = 0,
                    status = "interrupted")
                ServiceCompat.startForeground(this, NOTIFICATION, notification(rejected),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } catch (_: Exception) { }
            MediaBatchRuntime.abandonUnconsumed(intent?.getStringExtra("batchId"))
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        var receipt = BatchReceipt(batchId = ticket.id, isTrash = ticket.trash, total = ticket.uris.size)
        try {
            ServiceCompat.startForeground(this, NOTIFICATION, notification(receipt),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            // Only a genuinely accepted foreground batch supersedes an older
            // result; never clear the prior result on a rejected intent.
            runCatching { notifications.cancel(RESULT_NOTIFICATION) }
        } catch (_: Exception) {
            MediaBatchRuntime.finish(ticket.id, "Unable to start background operation. Review pending photos and reconfirm.")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        job = scope.launch {
            var dao: OrganizerDao? = null
            var message = "Operation interrupted; inspect pending photos before retrying."
            var persisted = false
            try {
                val database = AppDatabase.get(applicationContext).dao()
                dao = database
                MediaBatchRuntime.queueLock.withLock {
                    database.saveBatchReceiptWithDestination(receipt, ticket.destination)
                    persisted = true
                    val queue = database.allPending().filter { it.photoUri in ticket.uris }
                    val unchanged = ConsentBatch.isUnchanged(ticket.uris, ticket.trash, ticket.destination,
                        queue.map { ConsentRow(it.photoUri, it.target, it.destinationPath, it.operationState) })
                    if (!unchanged || !ConsentBatch.sameSnapshots(ticket.fingerprints,
                            queue.associate { it.photoUri to it.decisionFingerprint() })) {
                        message = "Pending selection changed during Android confirmation. Review it again."
                        receipt = receipt.copy(status = "interrupted")
                    } else {
                        var lastUpdate = SystemClock.elapsedRealtime()
                        val outcome = MediaOperations(applicationContext, database)
                            .executeAfterConsent(queue, ticket.trash,
                                trashReceipt = receipt.takeIf { ticket.trash },
                                stopBeforeNextMove = { MediaBatchRuntime.isMoveStopRequested(ticket.id) }) { processed, verified ->
                                receipt = receipt.copy(processed = processed, verified = verified,
                                    updatedAt = System.currentTimeMillis())
                                // Trash rows atomically committed both the media
                                // journal and receipt before this callback.
                                if (!ticket.trash) database.saveBatchReceipt(receipt)
                                val now = SystemClock.elapsedRealtime()
                                // Record every row durably but never enqueue a 100%
                                // running update immediately before the final summary.
                                if (processed < receipt.total && now - lastUpdate >= PROGRESS_UPDATE_INTERVAL_MS) {
                                    publish(receipt)
                                    lastUpdate = now
                                }
                            }
                        message = (if (outcome.stopped) "Stopped after ${receipt.processed} checked. ${outcome.completed} of ${outcome.total} verified. "
                            else "Completed ${outcome.completed} of ${outcome.total} selected. ") +
                            "${outcome.total - outcome.completed} of this batch remain pending." +
                            (outcome.lastError?.let { " $it" } ?: "") +
                            (if (outcome.dateDiscrepancies > 0) " ${outcome.dateDiscrepancies} moved items have changed indexed dates. Review in Date Repair." else "")
                        receipt = receipt.copy(status = if (outcome.stopped) "stopped" else "completed")
                    }
                    database.saveBatchReceipt(receipt.copy(updatedAt = System.currentTimeMillis()))
                }
            } catch (cancelled: CancellationException) {
                receipt = receipt.copy(status = "interrupted")
                message = "Operation interrupted; inspect pending photos before retrying."
                throw cancelled
            } catch (_: Exception) {
                receipt = receipt.copy(status = "interrupted")
                message = "Operation interrupted; queue retained. Inspect pending photos before retrying."
            } finally {
                // Best-effort receipt only; if the process is killed, the next
                // launch marks a running receipt interrupted. Never auto-resume.
                if (persisted && receipt.status == "interrupted") withContext(NonCancellable + Dispatchers.IO) {
                    runCatching {
                        // Cancellation may arrive after an atomic trash row
                        // commits but before its presentation callback runs.
                        if (ticket.trash) {
                            val durable = dao?.lastBatchReceipt()?.takeIf { it.batchId == ticket.id }
                            if (durable != null && durable.processed > receipt.processed)
                                receipt = durable.copy(status = "interrupted")
                        }
                        dao?.saveBatchReceipt(receipt.copy(updatedAt = System.currentTimeMillis()))
                    }
                }
                try {
                    // Retire the promoted progress record entirely. Posting a new
                    // ordinary record cannot inherit its ongoing/foreground flags.
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    publish(receipt)
                    stopSelf(startId)
                } finally {
                    MediaBatchRuntime.finish(ticket.id, message,
                        success = persisted && receipt.status == "completed" && receipt.verified == receipt.total)
                }
            }
        }.also { running ->
            running.invokeOnCompletion {
                MediaBatchRuntime.finish(ticket.id, "Operation interrupted; inspect pending photos before retrying.")
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        job?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
