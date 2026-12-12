package com.marios.swipephotocleaner.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import com.marios.swipephotocleaner.core.RepairFileEvidence
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal enum class TimestampAttempt { REFUSED, DESCRIPTOR_UNAVAILABLE, STALE, WRITE_REJECTED, UNVERIFIED, VERIFIED }

/** Candidate descriptor-bound timestamp path. Linux /proc/self/fd magic
 * links address a held descriptor, not the mutable gallery pathname.
 * Android SELinux/FUSE/provider support is unverified until real native
 * characterization. Never fall back to writing the gallery path, and never
 * truncate or write image bytes. Not enabled by the production UI. */
internal class RepairDescriptorTimestampWriter(
    private val context: Context,
    private val diagnostic: ((String, String, Int?) -> Unit)? = null
) {
    private val reader = RepairEvidenceReader(context)
    private val resolver = context.contentResolver

    private fun granted(uri: Uri): Boolean =
        context.checkUriPermission(uri, Process.myPid(), Process.myUid(),
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED

    suspend fun attempt(expected: RepairFileEvidence, millis: Long): TimestampAttempt =
        withContext(Dispatchers.IO) {
            val uri = Uri.parse(expected.uri)
            if (!expected.valid() || millis <= 0L || millis == expected.mtimeMs ||
                !granted(uri)) return@withContext TimestampAttempt.REFUSED
            var writeStarted = false
            var stage = "REVIEW_READ"
            try {
                if (reader.read(uri) != expected || !granted(uri))
                    return@withContext TimestampAttempt.STALE
                // Open exactly the URI approved by createWriteRequest. Adding
                // requireOriginal changes the grant identity on some providers.
                // The independent reader still requires original bytes, and
                // the held RW descriptor must match its complete SHA and inode
                // before any timestamp operation. Never use a truncating mode.
                stage = "OPEN_GRANTED_RW"
                val descriptor = resolver.openFileDescriptor(uri, "rw")
                    ?: run {
                        diagnostic?.invoke(stage, "NULL_DESCRIPTOR", null)
                        return@withContext TimestampAttempt.DESCRIPTOR_UNAVAILABLE
                    }
                descriptor.use { held ->
                    stage = "HELD_FSTAT"
                    val before = Os.fstat(held.fileDescriptor)
                    val alias = File("/proc/self/fd/" + held.fd)
                    stage = "ALIAS_INITIAL_STAT"
                    if (!OsConstants.S_ISREG(before.st_mode) || before.st_ino != expected.inode ||
                        before.st_size != expected.size || before.st_mtime != expected.mtimeMs / 1000L ||
                        alias.lastModified() != expected.mtimeMs || !same(before, Os.stat(alias.path)))
                        return@withContext TimestampAttempt.STALE
                    stage = "HELD_HASH_AND_REVIEW"
                    if (hashDescriptor(held, before) != expected.sha256 ||
                        reader.read(uri) != expected || !granted(uri) ||
                        !same(before, Os.fstat(held.fileDescriptor)) ||
                        !same(before, Os.stat(alias.path)) || alias.lastModified() != expected.mtimeMs)
                        return@withContext TimestampAttempt.STALE
                    currentCoroutineContext().ensureActive()
                    if (!granted(uri)) return@withContext TimestampAttempt.REFUSED
                    // NIO sets only modification time; leave access/creation
                    // time unspecified. Keep descriptor open through readback.
                    stage = "ALIAS_ATTRIBUTE_VIEW"
                    val attributes = Files.getFileAttributeView(alias.toPath(), BasicFileAttributeView::class.java)
                        ?: run {
                            diagnostic?.invoke(stage, "NULL_ATTRIBUTE_VIEW", null)
                            return@withContext TimestampAttempt.DESCRIPTOR_UNAVAILABLE
                        }
                    stage = "SET_MTIME"
                    writeStarted = true
                    attributes.setTimes(FileTime.fromMillis(millis), null, null)
                    stage = "HELD_READBACK"
                    val after = Os.fstat(held.fileDescriptor)
                    if (!sameIdentity(before, after) || after.st_mtime != millis / 1000L ||
                        alias.lastModified() != millis || !same(after, Os.stat(alias.path)) ||
                        hashDescriptor(held, after) != expected.sha256)
                        return@withContext TimestampAttempt.UNVERIFIED
                    stage = "DESCRIPTOR_CLOSE"
                }
                stage = "PROVIDER_READBACK"
                val after = reader.read(uri)
                if (after != null && expected.sameIncarnation(after) && after.name == expected.name &&
                    after.absolutePath == expected.absolutePath && after.mtimeMs == millis)
                    TimestampAttempt.VERIFIED else TimestampAttempt.UNVERIFIED
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // Test-only structured diagnostics: never emit URI, path, exception message or photo metadata.
                diagnostic?.invoke(stage, failure.javaClass.simpleName, (failure as? ErrnoException)?.errno)
                if (writeStarted) TimestampAttempt.WRITE_REJECTED else TimestampAttempt.DESCRIPTOR_UNAVAILABLE
            }
        }

    private fun sameIdentity(a: StructStat, b: StructStat): Boolean =
        a.st_dev == b.st_dev && a.st_ino == b.st_ino && a.st_size == b.st_size && a.st_mode == b.st_mode

    private fun same(a: StructStat, b: StructStat): Boolean =
        sameIdentity(a, b) && a.st_mtime == b.st_mtime && a.st_ctime == b.st_ctime

    private suspend fun hashDescriptor(held: ParcelFileDescriptor, expected: StructStat): String? {
        val copy = ParcelFileDescriptor.dup(held.fileDescriptor)
        return ParcelFileDescriptor.AutoCloseInputStream(copy).use { stream ->
            if (!same(expected, Os.fstat(copy.fileDescriptor))) return@use null
            Os.lseek(copy.fileDescriptor, 0L, OsConstants.SEEK_SET)
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = stream.read(buffer)
                if (count < 0) break
                if (count == 0 || count.toLong() > expected.st_size - total) return@use null
                total += count
                digest.update(buffer, 0, count)
            }
            if (total != expected.st_size || !same(expected, Os.fstat(copy.fileDescriptor))) return@use null
            digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        }
    }
}
