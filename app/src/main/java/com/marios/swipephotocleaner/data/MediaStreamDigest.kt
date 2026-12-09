package com.marios.swipephotocleaner.data

import android.content.ContentResolver
import android.net.Uri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.security.MessageDigest

/** Digest the same readable provider stream used by the physical-move journal.
 * This is not a claim of unredacted original bytes. Never use as sole original-date evidence. */
internal suspend fun hashReadableMediaView(resolver: ContentResolver, uri: Uri): String {
    val operation = currentCoroutineContext()
    val digest = MessageDigest.getInstance("SHA-256")
    val stream = resolver.openInputStream(uri) ?: error("Cannot read the media.")
    stream.use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            operation.ensureActive()
            val n = input.read(buffer)
            if (n < 0) break
            check(n > 0) { "Media stream made no progress." }
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
