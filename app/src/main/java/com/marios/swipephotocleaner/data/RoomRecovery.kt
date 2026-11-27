package com.marios.swipephotocleaner.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen

/** null means unknown/failed, not a successful empty database query. */
internal fun <T> recoverableRoomRows(
    source: Flow<List<T>>,
    onFault: (Boolean) -> Unit,
    backoff: suspend (Long) -> Unit = { attempt ->
        delay((1_000L * (attempt.coerceAtMost(9L) + 1L)).coerceAtMost(10_000L))
    }
): Flow<List<T>?> = source.map<List<T>, List<T>?> { rows ->
    onFault(false)
    rows
}.retryWhen { cause, attempt ->
    if (cause is CancellationException || cause !is Exception) throw cause
    onFault(true)
    emit(null)
    backoff(attempt)
    true
}
