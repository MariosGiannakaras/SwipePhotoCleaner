package com.marios.swipephotocleaner.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.marios.swipephotocleaner.data.ConfigImportResult
import com.marios.swipephotocleaner.data.OrganizerConfig
import com.marios.swipephotocleaner.data.notifiedOperation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteBuffer
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** Main-thread session owned by the Activity ViewModel. Rotation and a
 * transiently unmounted Settings surface must not cancel document I/O or
 * discard a reviewed import. No URI/grant or preview is persisted on disk. */
internal class ConfigTransferSession(private val context: android.content.Context,
    private val scope: kotlinx.coroutines.CoroutineScope) {
    var visible by mutableStateOf(false)
        private set
    var running by mutableStateOf(false)
        private set
    private var pickerPending by mutableStateOf(false)
    val busy: Boolean get() = running || pickerPending
    var preview by mutableStateOf<OrganizerConfig?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set

    fun open() { visible = true }
    fun close() {
        if (busy) return
        visible = false
        preview = null
        message = null
    }
    fun cancelPreview() {
        if (!busy) { preview = null; message = null }
    }

    fun launchPicker(launch: () -> Unit) {
        if (busy || !visible) return
        pickerPending = true
        message = null
        try { launch() }
        catch (_: Exception) { pickerPending = false; message = "File picker unavailable." }
    }

    fun receiveExport(uri: android.net.Uri?, config: OrganizerConfig) {
        pickerPending = false
        if (!visible || running || uri == null) return
        running = true
        message = null
        scope.launch {
            try {
                notifiedOperation(context, "Exporting configuration", { _: Unit -> "Configuration exported" }) {
                    withContext(Dispatchers.IO) {
                        val bytes = config.encode().toByteArray(Charsets.UTF_8)
                        require(bytes.size <= OrganizerConfig.MAX_BYTES)
                        requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                    }
                }
                message = "Configuration exported. It contains no media or pending decisions."
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = "Unable to write configuration. The selected document may be incomplete." }
            finally { running = false }
        }
    }

    fun receiveImport(uri: android.net.Uri?) {
        pickerPending = false
        if (!visible || running || uri == null) return
        running = true
        preview = null
        message = null
        scope.launch {
            try {
                preview = notifiedOperation(context, "Reading configuration", { _: OrganizerConfig -> "Configuration ready for review" }) {
                    withContext(Dispatchers.IO) {
                        val bytes = ByteArrayOutputStream()
                        requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                            val buffer = ByteArray(8192)
                            val job = currentCoroutineContext()
                            while (true) {
                                job.ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                require(read > 0) { "Configuration provider returned an empty read" }
                                require(bytes.size() + read <= OrganizerConfig.MAX_BYTES)
                                bytes.write(buffer, 0, read)
                            }
                        }
                        OrganizerConfig.decode(Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString())
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = "Invalid or unavailable configuration. Nothing imported." }
            finally { running = false }
        }
    }

    fun importReviewed(onImport: (OrganizerConfig, (ConfigImportResult?) -> Unit) -> Unit) {
        if (busy || !visible) return
        val incoming = preview ?: return
        running = true
        message = null
        onImport(incoming) { result ->
            running = false
            if (result != null) {
                message = "Added ${result.pairs} pairs, ${result.exclusions} rules and ${result.aliases} aliases."
                preview = null
            } else message = "Import not saved."
        }
    }
}

/** SAF grants are used only for explicitly selected configuration documents. */
@Composable
internal fun ConfigTransferDialog(config: OrganizerConfig, session: ConfigTransferSession,
    onImport: (OrganizerConfig, (ConfigImportResult?) -> Unit) -> Unit) {
    val latestConfig by rememberUpdatedState(config)
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        session.receiveExport(uri, latestConfig)
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        session.receiveImport(uri)
    }
    val busy = session.busy
    val preview = session.preview
    AlertDialog(onDismissRequest = session::close,
        title = { Text(if (preview == null) "Configuration backup" else "Review configuration import") },
        text = { Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (preview == null) {
                Text("Export folder pairs, folder aliases, exclusions and appearance. No photos, videos, pending decisions, credentials or record IDs are included.")
                OutlinedButton(enabled = !busy, onClick = {
                    session.launchPicker { export.launch("SwipePhotoCleaner-config.json") }
                }) { Text("Export configuration") }
                OutlinedButton(enabled = !busy, onClick = {
                    session.launchPicker { importLauncher.launch(arrayOf("application/json", "text/plain")) }
                }) { Text("Import configuration") }
            } else preview?.let { incoming ->
                Text("${incoming.pairs.size} pairs · ${incoming.exclusions.size} exclusion settings · ${incoming.aliases.size} aliases")
                Text("Appearance: ${incoming.appearance.lowercase()}. Existing pairs, aliases and explicit folder rules will not be replaced.")
                incoming.pairs.take(50).forEach { Text(if (it.isSingleDestination()) "${it.leftPath} · Both swipes"
                    else "${it.leftPath} ↔ ${it.rightPath}", style = MaterialTheme.typography.bodySmall) }
                incoming.exclusions.take(50).forEach { Text("${if (it.excluded) "Exclude" else "Include"}: ${it.path}", style = MaterialTheme.typography.bodySmall) }
                if (incoming.pairs.size > 50 || incoming.exclusions.size > 50) Text("Additional entries not shown; totals include every entry.")
            }
            session.message?.let { Text(it) }
            if (session.running) LinearProgressIndicator(Modifier.fillMaxWidth())
        } },
        confirmButton = {
            if (preview == null) TextButton(enabled = !busy, onClick = session::close) { Text("Done") }
            else TextButton(enabled = !busy, onClick = {
                session.importReviewed(onImport)
            }) { Text("Import") }
        },
        dismissButton = { if (preview != null) TextButton(enabled = !busy, onClick = session::cancelPreview) { Text("Cancel") } })
}
