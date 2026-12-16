package com.marios.swipephotocleaner.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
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

private fun countLabel(count: Int, singular: String, plural: String = singular + "s"): String =
    "$count ${if (count == 1) singular else plural}"

/** Room merge and preference persistence have different storage owners. */
internal data class ConfigImportCompletion(val rows: ConfigImportResult, val appearanceSaved: Boolean) {
    val notificationSummary: String get() = if (appearanceSaved) "Configuration imported"
        else "Folder settings imported · appearance not confirmed"
    val message: String get() = "Added ${countLabel(rows.pairs, "pair")}, ${countLabel(rows.exclusions, "rule")} and ${countLabel(rows.aliases, "alias", "aliases")}." +
        (if (rows.duplicatePairs > 0) " Skipped ${countLabel(rows.duplicatePairs, "identical setup")}." else "") +
        (if (rows.conflictingPairs + rows.conflictingRules + rows.conflictingAliases > 0)
            " Preserved existing settings instead of replacing ${rows.conflictingPairs} conflicting setups, ${rows.conflictingRules} rules and ${rows.conflictingAliases} aliases." else "") +
        if (appearanceSaved) "" else " Appearance could not be confirmed as saved. Check Settings."
}

/** Main-thread session owned by the Activity ViewModel. Rotation and a
 * transiently unmounted Settings surface must not cancel document I/O or
 * discard a reviewed import. No URI/grant or preview is persisted on disk. */
internal class ConfigTransferSession(private val context: android.content.Context,
    private val scope: kotlinx.coroutines.CoroutineScope) {
    var visible by mutableStateOf(false)
        private set
    var running by mutableStateOf(false)
        private set
    private enum class Picker { IMPORT, EXPORT }
    private var pickerPending by mutableStateOf<Picker?>(null)
    private var exportSnapshot: OrganizerConfig? = null
    val busy: Boolean get() = running || pickerPending != null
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

    fun launchImportPicker(launch: () -> Unit) = launchPicker(Picker.IMPORT, launch)

    fun launchExportPicker(config: OrganizerConfig, launch: () -> Unit) {
        if (busy || !visible) return
        // Capture the complete verified configuration at explicit initiation,
        // never reconstruct it from a possibly unavailable Room UI on return.
        exportSnapshot = config
        launchPicker(Picker.EXPORT, launch)
    }

    private fun launchPicker(picker: Picker, launch: () -> Unit) {
        if (busy || !visible) return
        pickerPending = picker
        message = null
        try { launch() }
        catch (_: Exception) {
            pickerPending = null
            exportSnapshot = null
            message = "File picker unavailable."
        }
    }

    fun receiveExport(uri: android.net.Uri?) {
        if (pickerPending != Picker.EXPORT) return
        pickerPending = null
        val config = exportSnapshot
        exportSnapshot = null
        if (!visible || running || uri == null || config == null) return
        running = true
        message = null
        scope.launch {
            try {
                val bytes = try {
                    withContext(Dispatchers.IO) { config.encodeForBackup() }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    message = "Backup not written: saved configuration is incompatible with the backup limits. Review saved setups, folder names and rules; no settings were changed. The selected document may be empty."
                    return@launch
                }
                notifiedOperation(context, "Exporting configuration", { _: Unit -> "Configuration exported" }) {
                    withContext(Dispatchers.IO) {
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
        if (pickerPending != Picker.IMPORT) return
        pickerPending = null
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

    private var importGeneration = 0L

    fun importReviewed(onImport: (OrganizerConfig, (ConfigImportCompletion?) -> Unit) -> Unit) {
        if (busy || !visible) return
        val incoming = preview ?: return
        val token = ++importGeneration
        running = true
        message = null
        try {
            onImport(incoming) result@{ result ->
                if (token != importGeneration || !running || preview !== incoming) return@result
                running = false
                if (result != null) {
                    message = result.message
                    preview = null
                } else message = "Import not saved."
            }
        } catch (cancelled: CancellationException) {
            if (token == importGeneration) running = false
            throw cancelled
        } catch (_: Exception) {
            if (token == importGeneration && running) {
                running = false
                message = "Unable to start import. Check Settings before retrying."
            }
        }
    }
}

/** SAF grants are used only for explicitly selected configuration documents. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun ConfigTransferDialog(session: ConfigTransferSession,
    onExport: () -> Unit, onRead: () -> Unit,
    onImport: (OrganizerConfig, (ConfigImportCompletion?) -> Unit) -> Unit) {
    val busy = session.busy
    val preview = session.preview
    AlertDialog(onDismissRequest = session::close,
        modifier = Modifier.semantics { testTagsAsResourceId = true }.testTag("configTransferDialog"),
        title = { Text(if (preview == null) "Configuration backup" else "Review configuration import") },
        text = { Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (preview == null) {
                Text("Export folder pairs, folder aliases, exclusions and appearance. No photos, videos, pending decisions, credentials or record IDs are included.")
                OutlinedButton(enabled = !busy, onClick = onExport) { Text("Export configuration") }
                OutlinedButton(enabled = !busy, onClick = onRead) { Text("Import configuration") }
            } else preview?.let { incoming ->
                Text("${countLabel(incoming.pairs.size, "pair")} · " +
                    "${countLabel(incoming.exclusions.size, "exclusion setting")} · " +
                    countLabel(incoming.aliases.size, "alias", "aliases"))
                Text("Appearance: ${incoming.appearance.lowercase()}. Identical setups are skipped. Existing destination setups, aliases and explicit folder rules will not be replaced; conflicting settings will be counted after import.")
                incoming.aliases.take(50).forEach {
                    Text("Alias: ${it.name} · ${it.pathKey}", style = MaterialTheme.typography.bodySmall)
                }
                incoming.pairs.take(50).forEach { pair ->
                    val destinations = if (pair.isSingleDestination()) "${pair.leftPath} · Both swipes"
                        else "${pair.leftPath} ↔ ${pair.rightPath}"
                    val sources = when {
                        pair.showLeftSource && pair.showRightSource -> if (pair.isSingleDestination()) "Include destination as source" else "Include both destinations as sources"
                        pair.showLeftSource -> "Include left destination as source"
                        pair.showRightSource -> "Include right destination as source"
                        else -> "Exclude destinations as sources"
                    }
                    val name = pair.name?.takeIf { it.isNotBlank() }?.let { "$it · " }.orEmpty()
                    Text("$name$destinations\n$sources", style = MaterialTheme.typography.bodySmall)
                }
                incoming.exclusions.take(50).forEach { Text("${if (it.excluded) "Exclude" else "Include"}: ${it.path}", style = MaterialTheme.typography.bodySmall) }
                if (incoming.pairs.size > 50 || incoming.exclusions.size > 50 || incoming.aliases.size > 50)
                    Text("At most 50 entries per category shown; import includes all entries.")
            }
            session.message?.let { Text(it) }
            if (session.running) LinearProgressIndicator(Modifier.fillMaxWidth())
        } },
        confirmButton = {
            if (preview == null) TextButton(enabled = !busy, onClick = session::close,
                modifier = Modifier.testTag("configTransferDone")) { Text("Done") }
            else TextButton(enabled = !busy, onClick = {
                session.importReviewed(onImport)
            }, modifier = Modifier.testTag("configTransferImport")) { Text("Import") }
        },
        dismissButton = { if (preview != null) TextButton(enabled = !busy, onClick = session::cancelPreview,
            modifier = Modifier.testTag("configTransferCancel")) { Text("Cancel") } })
}
