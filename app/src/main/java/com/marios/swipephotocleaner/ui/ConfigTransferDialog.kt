package com.marios.swipephotocleaner.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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

/** SAF grants are used only for explicitly selected configuration documents. */
@Composable
internal fun ConfigTransferDialog(config: OrganizerConfig, onClose: () -> Unit,
    onImport: (OrganizerConfig, (ConfigImportResult?) -> Unit) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<OrganizerConfig?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val latestConfig by rememberUpdatedState(config)
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                notifiedOperation(context, "Exporting configuration", { _: Unit -> "Configuration exported" }) {
                withContext(Dispatchers.IO) {
                    val bytes = latestConfig.encode().toByteArray(Charsets.UTF_8)
                    require(bytes.size <= OrganizerConfig.MAX_BYTES)
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                }
                }
                message = "Configuration exported. It contains no media or pending decisions."
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = "Unable to write configuration." }
            finally { busy = false }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true; preview = null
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
                message = null
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = "Invalid or unavailable configuration. Nothing imported." }
            finally { busy = false }
        }
    }
    AlertDialog(onDismissRequest = { if (!busy) onClose() },
        title = { Text(if (preview == null) "Configuration backup" else "Review configuration import") },
        text = { Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (preview == null) {
                Text("Export folder pairs, folder aliases, exclusions and appearance. No photos, videos, pending decisions, credentials or record IDs are included.")
                OutlinedButton(enabled = !busy, onClick = {
                    runCatching { export.launch("SwipePhotoCleaner-config.json") }.onFailure { message = "File picker unavailable." }
                }) { Text("Export configuration") }
                OutlinedButton(enabled = !busy, onClick = {
                    runCatching { importLauncher.launch(arrayOf("application/json", "text/plain")) }.onFailure { message = "File picker unavailable." }
                }) { Text("Import configuration") }
            } else preview?.let { incoming ->
                Text("${incoming.pairs.size} pairs · ${incoming.exclusions.size} exclusion settings · ${incoming.aliases.size} aliases")
                Text("Appearance: ${incoming.appearance.lowercase()}. Existing pairs, aliases and explicit folder rules will not be replaced.")
                incoming.pairs.take(50).forEach { Text(if (it.isSingleDestination()) "${it.leftPath} · Both swipes"
                    else "${it.leftPath} ↔ ${it.rightPath}", style = MaterialTheme.typography.bodySmall) }
                incoming.exclusions.take(50).forEach { Text("${if (it.excluded) "Exclude" else "Include"}: ${it.path}", style = MaterialTheme.typography.bodySmall) }
                if (incoming.pairs.size > 50 || incoming.exclusions.size > 50) Text("Additional entries not shown; totals include every entry.")
            }
            message?.let { Text(it) }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        } },
        confirmButton = {
            if (preview == null) TextButton(enabled = !busy, onClick = onClose) { Text("Done") }
            else TextButton(enabled = !busy, onClick = {
                val incoming = preview ?: return@TextButton
                busy = true
                onImport(incoming) { result ->
                    busy = false
                    if (result != null) {
                        message = "Added ${result.pairs} pairs, ${result.exclusions} rules and ${result.aliases} aliases."
                        preview = null
                    } else message = "Import not saved."
                }
            }) { Text("Import") }
        },
        dismissButton = { if (preview != null) TextButton(enabled = !busy, onClick = { preview = null }) { Text("Cancel") } })
}
