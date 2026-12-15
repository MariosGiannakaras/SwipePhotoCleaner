package com.marios.swipephotocleaner.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.marios.swipephotocleaner.core.BurstNames
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.core.RepairFileEvidence
import com.marios.swipephotocleaner.core.RepairInventory
import com.marios.swipephotocleaner.core.RepairSnapshot
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Directory names are checked independently of the visible image index.
 * For a burst, independently hash all same-sequence indexed peers and JPEG
 * collision candidates, including those not selected. No writes or grants. */
internal class RepairInventoryReader(private val context: Context) {
    private val reader = RepairEvidenceReader(context)
    private val resolver = context.contentResolver

    private data class Names(val disk: Set<String>, val indexed: Map<String, String>)

    suspend fun snapshot(uri: Uri, original: RepairFileEvidence? = null,
        protectBurstPeers: Boolean = false): RepairSnapshot? =
        snapshot(uri, original, protectBurstPeers) {}

    internal suspend fun snapshot(uri: Uri, original: RepairFileEvidence? = null,
        protectBurstPeers: Boolean = false, onRefusal: (String) -> Unit): RepairSnapshot? = withContext(Dispatchers.IO) {
        fun refused(reason: String): RepairSnapshot? {
            onRefusal(reason)
            return null
        }
        try {
            val file = reader.read(uri) { onRefusal("file:$it") } ?: return@withContext null
            val baseline = original ?: file
            if (!baseline.valid() || !baseline.sameIncarnation(file)) return@withContext refused("incarnation")
            val before = names(file) ?: return@withContext refused("initial-inventory")
            val peers = linkedMapOf<String, RepairFileEvidence>()
            if (protectBurstPeers) {
                if (BurstNames.parse(baseline.name) == null) return@withContext refused("burst-name")
                fun related(name: String): Boolean = BurstNames.protectedPeerName(baseline.name, name)
                val indexedPeers = before.indexed.filter { (key, name) -> key != baseline.uri && related(name) }
                val diskPeers = before.disk.filter { it != file.name && related(it) }.toSet()
                if (indexedPeers.size > 64 || indexedPeers.values.toSet() != diskPeers) return@withContext refused("burst-inventory")
                for ((key, name) in indexedPeers) {
                    currentCoroutineContext().ensureActive()
                    val peer = reader.read(Uri.parse(key)) { onRefusal("peer:$it") } ?: return@withContext null
                    if (peer.name != name || peer.folder != file.folder || peer.volume != file.volume)
                        return@withContext refused("peer-identity")
                    peers[key] = peer
                }
            }
            val after = reader.read(uri) { onRefusal("final-file:$it") } ?: return@withContext null
            if (after != file) return@withContext refused("file-changed")
            if (names(file) != before) return@withContext refused("inventory-changed")
            val inventory = RepairInventory(before.disk, before.indexed, peers)
            RepairSnapshot(file, inventory).takeIf { inventory.validFor(file) } ?: refused("invalid-inventory")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            refused("exception-" + failure.javaClass.simpleName)
        }
    }

    private fun names(file: RepairFileEvidence): Names? {
        if (mediaReadAccess(context, MediaKind.PHOTO) != MediaAccess.FULL ||
            mediaDatabaseVersion(context, file.volume) != file.version) return null
        val parent = File(file.absolutePath).parentFile ?: return null
        if (!parent.isDirectory || parent.canonicalPath != parent.path) return null
        val disk = parent.list()?.takeIf { it.size in 1..4096 }?.toSet() ?: return null
        val collection = mediaCollection(MediaKind.PHOTO, file.volume)
        val rows = linkedMapOf<String, String>()
        val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.VOLUME_NAME)
        resolver.query(collection, projection, "${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
            arrayOf(file.folder), null)?.use { cursor ->
            while (cursor.moveToNext()) {
                if (rows.size >= 4096 || cursor.isNull(0) || cursor.getLong(0) <= 0 ||
                    cursor.getString(2) != file.folder || cursor.getString(3) != file.volume) return null
                val uri = ContentUris.withAppendedId(collection, cursor.getLong(0)).toString()
                val name = cursor.getString(1) ?: return null
                if (name !in disk || rows.put(uri, name) != null) return null
            }
        } ?: return null
        if (mediaDatabaseVersion(context, file.volume) != file.version ||
            parent.list()?.toSet() != disk || rows[file.uri] != file.name) return null
        return Names(disk, rows)
    }
}
