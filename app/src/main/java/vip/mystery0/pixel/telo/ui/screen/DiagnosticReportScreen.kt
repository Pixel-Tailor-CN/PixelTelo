package vip.mystery0.pixel.telo.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import vip.mystery0.pixel.telo.R
import vip.mystery0.pixel.telo.data.diagnostics.UploadResult
import vip.mystery0.pixel.telo.viewmodel.DiagnosticReportViewModel
import java.text.DateFormat
import java.time.Instant
import java.util.Date

@Composable
fun DiagnosticReportScreen(
    viewModel: DiagnosticReportViewModel,
    actions: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current
    val outcome = viewModel.result
    val enabled = !viewModel.busy && !viewModel.loading
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }
    Column(
        Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        viewModel.crash?.let { crash ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(if (actions != null) R.string.diag_crashed else R.string.diag_pending),
                        style = MaterialTheme.typography.titleLarge)
                    Text(DateFormat.getDateTimeInstance().format(Date(crash.createdAtMillis)))
                    Text(crash.exceptionType + "\n" + crash.exceptionSummary, fontFamily = FontFamily.Monospace)
                    val errorActions = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    if (actions == null) {
                        TextButton(onClick = viewModel::dismiss, enabled = enabled, colors = errorActions) {
                            Text(stringResource(R.string.diag_ignore))
                        }
                    }
                    viewModel.stack?.let { stack ->
                        var expanded by remember { mutableStateOf(false) }
                        TextButton(onClick = { expanded = !expanded }, colors = errorActions) {
                            Text(stringResource(if (expanded) R.string.diag_collapse else R.string.diag_expand))
                        }
                        if (expanded) Text(stack,
                            style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.diag_privacy), Modifier.padding(16.dp))
        }
        if (outcome is UploadResult.Success) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.diag_success), style = MaterialTheme.typography.titleMedium)
                    FeedbackCode(outcome.receipt.feedbackCode, outcome.receipt.expiresAt, true)
                    Text(stringResource(R.string.diag_size, Formatter.formatFileSize(context, outcome.receipt.sizeBytes),
                        outcome.replacements))
                    if (!outcome.saved) Text(stringResource(R.string.diag_unsaved))
                    if (actions == null) {
                        TextButton(
                            onClick = { viewModel.editNote("") },
                            enabled = enabled,
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onPrimaryContainer),
                        ) {
                            Text(stringResource(R.string.diag_new))
                        }
                    }
                }
            }
        }
        if (outcome !is UploadResult.Success) {
            OutlinedTextField(
                value = viewModel.note, onValueChange = viewModel::editNote,
                enabled = enabled, modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 8,
                label = { Text(stringResource(R.string.diag_note)) },
                supportingText = { Text(viewModel.note.length.toString()+"/1000") },
            )
            if (outcome is UploadResult.Failure) {
                Text(failureMessage(outcome), color = MaterialTheme.colorScheme.error)
            }
            if (viewModel.busy || viewModel.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            Button(onClick = viewModel::submit, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if (viewModel.crash == null) R.string.diag_title else R.string.diag_send_crash))
            }
        }
        actions?.invoke()
        if (actions == null && viewModel.history.isNotEmpty()) {
            Text(stringResource(R.string.diag_history), style = MaterialTheme.typography.titleMedium)
            viewModel.history.forEach { item ->
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(DateFormat.getDateTimeInstance().format(Date(item.createdAtMillis)))
                        if (item.exceptionType.isNotBlank()) Text(item.exceptionType)
                        if (item.userNote.isNotBlank()) {
                            Text(item.userNote, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                        FeedbackCode(item.feedbackCode, item.expiresAt, false)
                    }
                }
            }
        }
    }
}

@Composable
private fun FeedbackCode(code: String, expiresAt: String, large: Boolean) {
    val context = LocalContext.current
    Text(code, fontFamily = FontFamily.Monospace,
        style = if (large) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.titleLarge)
    val expires = remember(expiresAt) {
        runCatching { Date.from(Instant.parse(expiresAt)) }.getOrNull()
    }
    if (expires != null) {
        Text(stringResource(R.string.diag_expiry, DateFormat.getDateInstance().format(expires)),
            style = MaterialTheme.typography.bodySmall)
    }
    TextButton(
        colors = ButtonDefaults.textButtonColors(
            contentColor = if (large) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary,
        ),
        onClick = {
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Pixel Telo", code))
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                Toast.makeText(context, R.string.diag_copied, Toast.LENGTH_SHORT).show()
            }
        },
    ) { Text(stringResource(R.string.diag_copy)) }
}

@Composable
private fun failureMessage(error: UploadResult.Failure): String = when (error.code) {
    "RATE_LIMITED" -> error.retrySeconds?.let { stringResource(R.string.diag_wait, it) }
        ?: stringResource(R.string.diag_limited)
    "SERVICE_BUSY" -> error.retrySeconds?.let { stringResource(R.string.diag_busy_wait, it) }
        ?: stringResource(R.string.diag_busy)
    "PAYLOAD_TOO_LARGE" -> stringResource(R.string.diag_large)
    "STORAGE_UNAVAILABLE" -> stringResource(R.string.diag_storage)
    "DIAGNOSTIC_LOGS_DISABLED" -> stringResource(R.string.diag_disabled)
    "INVALID_REQUEST", "INVALID_ARCHIVE" -> stringResource(R.string.diag_invalid)
    "NETWORK" -> stringResource(R.string.diag_network)
    "COLLECTION" -> stringResource(R.string.diag_local)
    else -> stringResource(R.string.diag_error)
}
