package com.marios.swipephotocleaner.data

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat
import com.marios.swipephotocleaner.core.ConsentBatch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/** Process-local, one-shot authorization; never persisted or restarted. */
internal object MediaBatchRuntime {
    data class Ticket(val id: String, val uris: Set<String>, val trash: Boolean, val destination: String?, val fingerprints: Map<String, String>)
    data class Result(val id: String, val message: String, val success: Boolean = false)
    data class MoveStop(val batchId: String, val requested: Boolean = false)
    private val _moveStop = MutableStateFlow<MoveStop?>(null)
    val moveStop = _moveStop.asStateFlow()
    val queueLock = Mutex()
    val busy = MutableStateFlow(false)
    val awaitingConsent = MutableStateFlow<Set<String>>(emptySet())
    private val _mediaRevision = MutableStateFlow(0L)
    val mediaRevision = _mediaRevision.asStateFlow()
    private val _result = MutableStateFlow<Result?>(null)
    val result = _result.asStateFlow()
    private var ticket: Ticket? = null
    private var activeId: String? = null
    private var indexOwner: String? = null
    private var indexRequest: String? = null
    private val _indexCompletionPending = MutableStateFlow(false)
    val indexCompletionPending = _indexCompletionPending.asStateFlow()

    @Synchronized private fun reserve(uris: Set<String>, trash: Boolean, destination: String?, fingerprints: Map<String, String>): Ticket? {
        if (!ConsentBatch.isWithinLimit(uris.size) || fingerprints.keys != uris ||
            !ConsentBatch.sameSnapshots(fingerprints, fingerprints) || (trash != (destination == null)) ||
            !busy.compareAndSet(false, true)) return null
        return Ticket(UUID.randomUUID().toString(), uris.toSet(), trash, destination, fingerprints.toMap()).also {
            ticket = it
            activeId = it.id
            _moveStop.value = if (trash) null else MoveStop(it.id)
        }
    }

    /** Only the matching live app-controlled move may stop. The executor
     * checks the flag before entering each new row; never cancel its job or
     * change an in-flight journal. Android-owned trash is never stoppable here. */
    @Synchronized fun requestMoveStop(batchId: String): Boolean {
        val state = _moveStop.value ?: return false
        if (!busy.value || activeId != batchId || state.batchId != batchId) return false
        _moveStop.value = state.copy(requested = true)
        return true
    }

    fun isMoveStopRequested(batchId: String): Boolean =
        _moveStop.value?.let { it.batchId == batchId && it.requested } == true

    /** Separate, non-transferable reservation for explicitly reviewed
     * index-only work. No service ticket or media write grant is created. */
    @Synchronized fun reserveIndexRefresh(): String? {
        if (awaitingConsent.value.isNotEmpty() || !busy.compareAndSet(false, true)) return null
        return UUID.randomUUID().toString().also {
            activeId = it
            indexOwner = it
        }
    }

    /** Register each scanner request before dispatch. The callback owns its
     * independent completion token even after the awaiting coroutine expires.
     * No other provider operation may start while the outcome is unresolved. */
    @Synchronized fun ownsIndexReservation(owner: String): Boolean =
        activeId == owner && indexOwner == owner && busy.value &&
            !_indexCompletionPending.value && indexRequest == null && awaitingConsent.value.isEmpty()

    @Synchronized fun beginIndexRequest(owner: String): String? {
        if (activeId != owner || indexOwner != owner || !busy.value ||
            _indexCompletionPending.value || indexRequest != null ||
            awaitingConsent.value.isNotEmpty()) return null
        return UUID.randomUUID().toString().also { indexRequest = it }
    }

    @Synchronized fun completeIndexRequest(owner: String, request: String) {
        if (activeId != owner || indexOwner != owner || indexRequest != request) return
        indexRequest = null
        if (_indexCompletionPending.value) {
            // A late callback acknowledges completion, never a verified repair.
            release(owner + ":scanner-completed",
                "Android returned the delayed scan result. Refresh and review dates before any new attempt.", false)
        }
    }

    /** Called synchronously only after Activity.RESULT_OK. Transfer the exact
     * write grants using ClipData so finishing the Activity does not lose them. */
    fun launch(context: Context, uris: Set<String>, trash: Boolean, destination: String?, fingerprints: Map<String, String>): String? {
        val request = reserve(uris, trash, destination, fingerprints) ?: return null
        try {
            val parsed = request.uris.map(Uri::parse)
            check(parsed.all { it.scheme == "content" && it.authority == "media" })
            val clips = ClipData.newRawUri("Approved photos", parsed.first())
            parsed.drop(1).forEach { clips.addItem(ClipData.Item(it)) }
            val intent = Intent(context, MediaBatchService::class.java).apply {
                putExtra("batchId", request.id)
                clipData = clips
                if (!trash) addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            ContextCompat.startForegroundService(context, intent)
            return request.id
        } catch (failure: Exception) {
            finish(request.id, "Unable to start operation. No new move was requested; review pending photos and reconfirm.")
            return null
        }
    }

    @Synchronized fun consume(intent: Intent?): Ticket? {
        val pending = ticket ?: return null
        val command = intent ?: return null
        val clip = command.clipData ?: return null
        val uris = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri?.toString() }
        if (command.getStringExtra("batchId") != pending.id ||
            uris.size != pending.uris.size || uris.toSet() != pending.uris) return null
        ticket = null
        return pending
    }

    @Synchronized fun finish(id: String, message: String, success: Boolean = false) {
        if (activeId != id || _indexCompletionPending.value) return
        if (indexOwner == id && indexRequest != null) {
            // Timeout/cancellation only ends the app's wait. Keep the existing
            // process-wide mutation guard until Android actually responds.
            _indexCompletionPending.value = true
            _mediaRevision.value = _mediaRevision.value + 1
            _result.value = Result(id, "$message · Android scan response still pending. Photo changes paused.", false)
            return
        }
        release(id, message, success)
    }

    // Only called inside a synchronized owner transition.
    private fun release(resultId: String, message: String, success: Boolean) {
        ticket = null
        activeId = null
        _moveStop.value = null
        indexOwner = null
        indexRequest = null
        _indexCompletionPending.value = false
        _mediaRevision.value = _mediaRevision.value + 1
        _result.value = Result(resultId, message, success)
        busy.value = false
    }

    @Synchronized fun abandonUnconsumed(id: String?) {
        if (id != null && ticket?.id == id)
            finish(id, "Operation interrupted before starting. Review pending photos and reconfirm.")
    }

    /** No approval survives a process kill. Receipt counts are last recorded,
     * while per-photo journal reconciliation remains authoritative. */
    suspend fun markInterruptedIfIdle(dao: OrganizerDao) = queueLock.withLock {
        if (!busy.value) {
            val receipt = dao.lastBatchReceipt()
            if (receipt?.status == "running") dao.saveBatchReceipt(
                receipt.copy(status = "interrupted", updatedAt = System.currentTimeMillis()))
        }
    }
}
