package vip.mystery0.pixel.telo.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import vip.mystery0.pixel.telo.R
import vip.mystery0.pixel.telo.data.model.CommunityVoteKind
import vip.mystery0.pixel.telo.data.model.ReportFailureKind
import vip.mystery0.pixel.telo.data.model.SubmittedReportKind
import vip.mystery0.pixel.telo.util.detailEligibilityText
import vip.mystery0.pixel.telo.util.displayText
import vip.mystery0.pixel.telo.viewmodel.CallReportUiState

/** 按社区上报与误报正常纠错资格精简显示动作，并为离线兜底记录提供联网重查补领凭据引导。 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
fun CommunityReportSection(
    state: CallReportUiState,
    onViewReports: () -> Unit,
    onRetryForToken: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    if (!state.loading && !state.submitting && !state.accepted && state.eligibility == null && state.failure == null) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when {
            state.loading -> ReportProgress(R.string.community_report_checking)
            state.submitting -> ReportProgress(R.string.community_report_pending)
            state.accepted -> FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Default.CheckCircle,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        stringResource(
                            if (state.submittedKind == SubmittedReportKind.NORMAL) {
                                R.string.detail_report_normal_submitted
                            } else {
                                R.string.detail_report_submitted
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onViewReports) {
                    Text(stringResource(R.string.detail_view_reports))
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.Default.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp))
                }
            }

            state.eligibility != null -> {
                val showTokenRetry = state.eligibility.kind == ReportFailureKind.INVALID_TOKEN &&
                    state.canRetryForToken &&
                    onRetryForToken != null
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            Icons.Default.Info,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = when {
                                showTokenRetry -> stringResource(
                                    when {
                                        state.offlineFallbackApplied -> R.string.detail_report_fallback_retry_hint
                                        state.isLegacyOrRestoredRecord -> R.string.detail_report_legacy_retry_hint
                                        else -> R.string.detail_report_local_retry_hint
                                    },
                                )
                                state.eligibility.kind == ReportFailureKind.INVALID_TOKEN && state.isOfficialIdentity ->
                                    stringResource(R.string.detail_report_official_identity_hint)
                                state.eligibility.kind == ReportFailureKind.INVALID_TOKEN && state.isContactNumber ->
                                    stringResource(R.string.detail_report_contact_hint)
                                else -> stringResource(
                                    R.string.detail_report_unavailable_reason,
                                    state.eligibility.detailEligibilityText(context),
                                )
                            },
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (showTokenRetry) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(onClick = onRetryForToken) {
                                Text(stringResource(R.string.action_retry_online_for_token))
                            }
                        }
                    }
                }
            }

            else -> {
                state.failure?.let { failure ->
                    Text(
                        text = failure.displayText(context),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

/** 社区双向投票动作放在处理结果右侧，确认弹窗按实际投票方向展示隐私与规则说明。 */
@Composable
fun CommunityReportAction(
    state: CallReportUiState,
    onSubmit: (CommunityVoteKind) -> Unit,
) {
    var confirmingKind by remember(state.callId) { mutableStateOf<CommunityVoteKind?>(null) }
    if (state.loading || state.submitting || state.accepted || state.eligibility != null || state.callId == null) return
    if (!state.canVoteNormal && !state.canVoteSpam) return

    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (state.canVoteNormal) {
            TextButton(onClick = { confirmingKind = CommunityVoteKind.NORMAL }) {
                Text(
                    stringResource(
                        if (state.failure == null) R.string.community_report_normal
                        else R.string.community_report_normal_retry,
                    ),
                )
            }
        }
        if (state.canVoteSpam) {
            TextButton(onClick = { confirmingKind = CommunityVoteKind.SPAM }) {
                Text(
                    stringResource(
                        if (state.failure == null) R.string.community_report_spam
                        else R.string.community_report_retry,
                    ),
                )
            }
        }
    }

    confirmingKind?.let { targetKind ->
        val isNormal = targetKind == CommunityVoteKind.NORMAL
        AlertDialog(
            onDismissRequest = { confirmingKind = null },
            title = {
                Text(
                    stringResource(
                        if (isNormal) R.string.community_report_normal else R.string.community_report_spam,
                    ),
                )
            },
            text = {
                Text(
                    stringResource(
                        if (isNormal) R.string.community_report_normal_confirm else R.string.community_report_confirm,
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmingKind = null
                    onSubmit(targetKind)
                }) {
                    Text(stringResource(R.string.action_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingKind = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

@Composable
private fun ReportProgress(message: Int) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(modifier = Modifier.size(20.dp))
        Text(stringResource(message), style = MaterialTheme.typography.bodySmall)
    }
}
