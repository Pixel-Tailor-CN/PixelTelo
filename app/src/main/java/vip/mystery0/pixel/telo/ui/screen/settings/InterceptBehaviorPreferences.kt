package vip.mystery0.pixel.telo.ui.screen.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FactCheck
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.NotificationsNone
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Science
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.KeyboardType
import kotlin.math.roundToInt
import vip.mystery0.pixel.telo.R
import vip.mystery0.pixel.telo.data.preferences.CallHandlingStrategy
import vip.mystery0.pixel.telo.data.preferences.CommunityReportPreferences
import vip.mystery0.pixel.telo.data.preferences.DEFAULT_REPEAT_CALL_WINDOW_MINUTES
import vip.mystery0.pixel.telo.data.preferences.MAX_REPEAT_CALL_WINDOW_MINUTES
import vip.mystery0.pixel.telo.data.preferences.MIN_REPEAT_CALL_WINDOW_MINUTES
import vip.mystery0.pixel.telo.data.query.QueryBackendState
import vip.mystery0.pixel.telo.data.query.QueryBackendType
import vip.mystery0.pixel.telo.viewmodel.RepeatCallStrategy
import vip.mystery0.pixel.telo.viewmodel.SettingViewModel

/** 来电识别与拦截分组；只组合现有设置状态和事件。 */
@Composable
fun InterceptBehaviorPreferences(
    viewModel: SettingViewModel,
    backendState: QueryBackendState,
    contactsPermissionGranted: Boolean,
    onRequestContactsPermission: () -> Unit,
    onOpenFlowGuide: () -> Unit = {},
) {
    // 弹窗固定打开时的模式，防止保存到另一套策略。
    var repeatWindowMode by remember { mutableStateOf<Boolean?>(null) }
    var showRequireLocationDbDialog by remember { mutableStateOf(false) }
    var thresholdDialog by remember { mutableStateOf<CommunityThresholdKind?>(null) }
    val strangerMode = viewModel.strangerCallsEnabled
    val strangerAllowLocationWhitelist =
        viewModel.strangerCallPolicy.allowLocationWhitelist && viewModel.isLocationDbReady
    val firstStrategy = if (strangerMode) viewModel.strangerCallPolicy.firstCall else viewModel.callHandlingStrategy
    val windowMinutes = if (strangerMode) viewModel.strangerCallPolicy.windowMinutes else viewModel.repeatCallWindowMinutes
    val blockCommunity by viewModel.blockCommunityReports.collectAsState()
    val trustCommunityNormal by viewModel.trustCommunityNormal.collectAsState()
    val communitySpamThreshold by viewModel.communitySpamThreshold.collectAsState()
    val communityNormalThreshold by viewModel.communityNormalThreshold.collectAsState()
    val selfHostedSelected = when (backendState) {
        is QueryBackendState.Ready -> backendState.type == QueryBackendType.SELF_HOSTED
        is QueryBackendState.Blocked -> true
    }
    val onlineQueryEnabled = !viewModel.noNetworkQuery
    val communityBlockEnabled = onlineQueryEnabled && !selfHostedSelected
    val communitySummary = stringResource(
        if (communityBlockEnabled) {
            R.string.community_block_summary
        } else {
            R.string.community_block_disabled_summary
        }
    )
    val communityNormalSummary = stringResource(
        if (communityBlockEnabled) {
            R.string.community_trust_normal_summary
        } else {
            R.string.community_trust_normal_disabled_summary
        }
    )

    SettingsSection(title = stringResource(R.string.setting_group_intercept_behavior)) {
        InterceptFlowGuideBannerCard(onClick = onOpenFlowGuide)
        Text(
            stringResource(
                when {
                    strangerMode && strangerAllowLocationWhitelist ->
                        R.string.stranger_rule_priority_with_location_explanation
                    strangerMode -> R.string.stranger_rule_priority_explanation
                    else -> R.string.rule_priority_explanation
                }
            ),
            style = MaterialTheme.typography.bodySmall,
        )
        SettingsGroup(
            rows = buildList {
                add(
                    SettingsRowItem("stranger-calls-enabled") { modifier ->
                        SettingsSwitchRow(
                            modifier = modifier,
                            title = stringResource(R.string.setting_stranger_calls),
                            summary = stringResource(
                                if (contactsPermissionGranted) R.string.setting_stranger_calls_summary
                                else R.string.setting_stranger_permission_required
                            ),
                            checked = strangerMode,
                            icon = Icons.Default.Block,
                            onCheckedChange = { enabled ->
                                if (enabled && !contactsPermissionGranted) onRequestContactsPermission()
                                else viewModel.updateStrangerCallsEnabled(enabled)
                            },
                        )
                    }
                )
                if (strangerMode) {
                    add(
                        SettingsRowItem("stranger-allow-location-whitelist") { modifier ->
                            SettingsSwitchRow(
                                modifier = modifier,
                                title = stringResource(R.string.setting_stranger_allow_location_whitelist),
                                summary = stringResource(
                                    if (viewModel.isLocationDbReady) {
                                        R.string.setting_stranger_allow_location_whitelist_summary
                                    } else {
                                        R.string.setting_stranger_allow_location_whitelist_requires_db
                                    }
                                ),
                                checked = strangerAllowLocationWhitelist,
                                icon = Icons.Default.Map,
                                onCheckedChange = { enabled ->
                                    if (enabled && !viewModel.isLocationDbReady) {
                                        showRequireLocationDbDialog = true
                                    } else {
                                        viewModel.updateStrangerAllowLocationWhitelist(enabled)
                                    }
                                },
                            )
                        }
                    )
                }
                add(
                    SettingsRowItem("call-handling-strategy") { modifier ->
                        SettingsChoiceRow(
                            modifier = modifier,
                            value = firstStrategy,
                            options = CallHandlingStrategy.entries,
                            onValueChange = { strategy ->
                                if (strangerMode) viewModel.updateStrangerFirstCallStrategy(strategy)
                                else viewModel.updateCallHandlingStrategy(strategy)
                            },
                            title = stringResource(
                                if (strangerMode) R.string.setting_stranger_first_call else R.string.setting_call_handling_strategy
                            ),
                            summary = stringResource(
                                if (strangerMode) R.string.setting_stranger_first_summary else R.string.setting_call_handling_summary,
                                stringResource(firstStrategy.labelRes()),
                            ),
                            icon = Icons.Default.NotificationsNone,
                            optionContent = { strategy ->
                                Text(stringResource(strategy.labelRes()))
                            },
                        )
                    }
                )
                add(
                    SettingsRowItem("community-block") { modifier ->
                        SettingsSwitchRow(
                            modifier = modifier,
                            title = stringResource(R.string.community_block_setting),
                            summary = if (strangerMode) stringResource(R.string.stranger_community_inactive) else communitySummary,
                            checked = blockCommunity,
                            icon = Icons.Default.Block,
                            enabled = communityBlockEnabled && !strangerMode,
                            onCheckedChange = viewModel::updateBlockCommunityReports,
                        )
                    }
                )
                add(
                    SettingsRowItem("community-trust-normal") { modifier ->
                        SettingsSwitchRow(
                            modifier = modifier,
                            title = stringResource(R.string.community_trust_normal_setting),
                            summary = if (strangerMode) stringResource(R.string.stranger_community_inactive) else communityNormalSummary,
                            checked = trustCommunityNormal,
                            icon = Icons.AutoMirrored.Filled.FactCheck,
                            enabled = communityBlockEnabled && !strangerMode,
                            onCheckedChange = viewModel::updateTrustCommunityNormal,
                        )
                    }
                )
                add(
                    SettingsRowItem("community-spam-threshold") { modifier ->
                        CommunityThresholdRow(
                            modifier = modifier,
                            kind = CommunityThresholdKind.SPAM,
                            threshold = communitySpamThreshold,
                            enabled = communityBlockEnabled && !strangerMode,
                            strangerMode = strangerMode,
                            communityEnabled = communityBlockEnabled,
                            onClick = { thresholdDialog = CommunityThresholdKind.SPAM },
                        )
                    }
                )
                add(
                    SettingsRowItem("community-normal-threshold") { modifier ->
                        CommunityThresholdRow(
                            modifier = modifier,
                            kind = CommunityThresholdKind.NORMAL,
                            threshold = communityNormalThreshold,
                            enabled = communityBlockEnabled && !strangerMode,
                            strangerMode = strangerMode,
                            communityEnabled = communityBlockEnabled,
                            onClick = { thresholdDialog = CommunityThresholdKind.NORMAL },
                        )
                    }
                )
            },
        )
    }

    SettingsSection(title = stringResource(R.string.setting_group_repeat_calls)) {
        SettingsGroup(
            rows = listOf(
                SettingsRowItem("repeat-strategy") { modifier ->
                    if (strangerMode) {
                        SettingsChoiceRow(
                            modifier = modifier,
                            value = viewModel.strangerCallPolicy.repeatCall,
                            options = CallHandlingStrategy.entries,
                            onValueChange = viewModel::updateStrangerRepeatCallStrategy,
                            title = stringResource(R.string.setting_stranger_repeat_call),
                            summary = stringResource(viewModel.strangerCallPolicy.repeatCall.labelRes()),
                            icon = Icons.Default.Repeat,
                            optionContent = { Text(stringResource(it.labelRes())) },
                        )
                    } else SettingsChoiceRow(
                        modifier = modifier,
                        value = viewModel.repeatCallStrategy,
                        options = RepeatCallStrategy.entries,
                        onValueChange = viewModel::updateRepeatCallStrategy,
                        title = stringResource(R.string.setting_repeat_call_strategy),
                        summary = stringResource(viewModel.repeatCallStrategy.labelRes()),
                        icon = Icons.Default.Repeat,
                        optionContent = { strategy ->
                            Text(stringResource(strategy.labelRes()))
                        },
                    )
                },
                SettingsRowItem("repeat-window") { modifier ->
                    SettingsItemRow(
                        modifier = modifier,
                        title = stringResource(R.string.setting_repeat_call_window),
                        summary = repeatWindowLabel(windowMinutes),
                        icon = Icons.Default.Schedule,
                        onClick = { repeatWindowMode = strangerMode },
                    )
                },
            ),
        )
    }

    SettingsSection(title = stringResource(R.string.setting_group_records_and_checks)) {
        SettingsGroup(
            rows = listOf(
                SettingsRowItem("always-record") { modifier ->
                    SettingsSwitchRow(
                        modifier = modifier,
                        title = stringResource(R.string.setting_always_record),
                        summary = stringResource(R.string.setting_always_record_summary),
                        checked = viewModel.alwaysRecord,
                        icon = Icons.AutoMirrored.Filled.FactCheck,
                        onCheckedChange = viewModel::updateAlwaysRecord,
                    )
                },
                SettingsRowItem("test-intercept") { modifier ->
                    SettingsItemRow(
                        modifier = modifier,
                        title = stringResource(R.string.title_test_intercept),
                        summary = stringResource(R.string.summary_test_intercept),
                        icon = Icons.Default.Science,
                        onClick = viewModel::showTestDialog,
                    )
                },
            ),
        )
    }

    if (showRequireLocationDbDialog) {
        AlertDialog(
            onDismissRequest = { showRequireLocationDbDialog = false },
            title = { Text(stringResource(R.string.title_stranger_require_location_db)) },
            text = { Text(stringResource(R.string.msg_stranger_require_location_db)) },
            confirmButton = {
                Button(
                    onClick = {
                        showRequireLocationDbDialog = false
                        viewModel.checkLocationUpdate(enableStrangerLocationWhitelistAfterInstall = true)
                    }
                ) {
                    Text(stringResource(R.string.action_download_now))
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showRequireLocationDbDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    repeatWindowMode?.let { forStrangers ->
        RepeatWindowDialog(
            initialMinutes = if (forStrangers) viewModel.strangerCallPolicy.windowMinutes
                else viewModel.repeatCallWindowMinutes,
            onDismiss = { repeatWindowMode = null },
            onConfirm = { minutes ->
                if (forStrangers) viewModel.updateStrangerRepeatWindow(minutes)
                else viewModel.updateRepeatCallWindowMinutes(minutes)
                repeatWindowMode = null
            },
        )
    }

    thresholdDialog?.let { kind ->
        CommunityThresholdDialog(
            kind = kind,
            current = if (kind == CommunityThresholdKind.SPAM) communitySpamThreshold else communityNormalThreshold,
            onDismiss = { thresholdDialog = null },
            onSave = { value ->
                if (kind == CommunityThresholdKind.SPAM) viewModel.updateCommunitySpamThreshold(value)
                else viewModel.updateCommunityNormalThreshold(value)
                thresholdDialog = null
            },
        )
    }
}

@Composable
private fun repeatWindowLabel(minutes: Int): String {
    val hours = minutes / 60
    return when {
        hours == 0 -> pluralStringResource(R.plurals.repeat_window_minutes, minutes, minutes)
        minutes % 60 == 0 -> pluralStringResource(R.plurals.repeat_window_hours, hours, hours)
        else -> stringResource(R.string.repeat_window_mixed, hours, minutes % 60)
    }
}

@Composable
private fun RepeatWindowDialog(
    initialMinutes: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    var useHours by remember { mutableStateOf(initialMinutes >= 60) }
    // 两个单位分别保留上次选择。非整小时的存量值在用户实际修改前原样展示和保存。
    var keepMixed by remember { mutableStateOf(initialMinutes > 60 && initialMinutes % 60 != 0) }
    val maxHours = MAX_REPEAT_CALL_WINDOW_MINUTES / 60
    val minuteSlider = rememberSliderState(
        value = (initialMinutes % 60).takeIf { it != 0 }?.toFloat() ?: DEFAULT_REPEAT_CALL_WINDOW_MINUTES.toFloat(),
        trackRange = MIN_REPEAT_CALL_WINDOW_MINUTES.toFloat()..59f,
        steps = 0,
    )
    val hourSlider = rememberSliderState(
        value = (initialMinutes / 60).coerceIn(1, maxHours).toFloat(),
        trackRange = 1f..maxHours.toFloat(),
        steps = 0,
    )
    val slider = if (useHours) hourSlider else minuteSlider
    val value = slider.value.roundToInt()
    val selected = when {
        keepMixed -> initialMinutes
        useHours -> value * 60
        else -> value
    }
    fun changeValue(newValue: Float) {
        keepMixed = false
        slider.value = newValue
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.setting_repeat_call_window)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = !useHours,
                        onClick = {
                            keepMixed = false
                            useHours = false
                        },
                        shape = SegmentedButtonDefaults.itemShape(0, 2),
                    ) { Text(stringResource(R.string.repeat_window_unit_minutes)) }
                    SegmentedButton(
                        selected = useHours,
                        onClick = { useHours = true },
                        shape = SegmentedButtonDefaults.itemShape(1, 2),
                    ) { Text(stringResource(R.string.repeat_window_unit_hours)) }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 非整小时的首次微调选择相邻的整小时，例如 90 分钟可减到 1 小时或加到 2 小时。
                    IconButton(
                        enabled = keepMixed || value > 1,
                        onClick = { changeValue(if (keepMixed) value.toFloat() else value - 1f) },
                    ) {
                        Icon(Icons.Default.Remove, stringResource(R.string.repeat_window_decrease))
                    }
                    Text(
                        repeatWindowLabel(selected),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                    )
                    IconButton(
                        enabled = value < (if (useHours) maxHours else 59),
                        onClick = { changeValue(value + 1f) },
                    ) {
                        Icon(Icons.Default.Add, stringResource(R.string.repeat_window_increase))
                    }
                }
                Slider(state = slider, onValueChange = ::changeValue)
                // 保留实际字号和换行所需的高度，分钟模式下隐藏提示并移除朗读语义。
                Text(
                    stringResource(R.string.repeat_window_long_hint),
                    modifier = if (selected >= 60) Modifier else Modifier.alpha(0f).clearAndSetSemantics {},
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(selected) }) { Text(stringResource(R.string.action_confirm)) }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

private enum class CommunityThresholdKind { SPAM, NORMAL }

@Composable
private fun CommunityThresholdRow(
    modifier: Modifier,
    kind: CommunityThresholdKind,
    threshold: Int?,
    enabled: Boolean,
    strangerMode: Boolean,
    communityEnabled: Boolean,
    onClick: () -> Unit,
) {
    val title = stringResource(if (kind == CommunityThresholdKind.SPAM) R.string.community_spam_threshold_setting else R.string.community_normal_threshold_setting)
    val summary = when {
        strangerMode -> stringResource(R.string.stranger_community_inactive)
        !communityEnabled -> stringResource(R.string.community_threshold_disabled_summary)
        threshold == null -> stringResource(R.string.community_threshold_follow_server)
        else -> pluralStringResource(R.plurals.community_threshold_custom, threshold, threshold)
    }
    SettingsItemRow(
        modifier = modifier,
        title = title,
        summary = summary,
        summaryContent = if (enabled && threshold == 1) {
            { Text(stringResource(if (kind == CommunityThresholdKind.SPAM) R.string.community_spam_threshold_risk else R.string.community_normal_threshold_risk), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        } else null,
        icon = if (kind == CommunityThresholdKind.SPAM) Icons.Default.Block else Icons.AutoMirrored.Filled.FactCheck,
        enabled = enabled,
        onClick = onClick,
    )
}

@Composable
private fun CommunityThresholdDialog(
    kind: CommunityThresholdKind,
    current: Int?,
    onDismiss: () -> Unit,
    onSave: (Int?) -> Unit,
) {
    var input by remember(kind, current) { mutableStateOf(current?.toString().orEmpty()) }
    val parsed = input.toIntOrNull()
    val valid = input.isEmpty() || (
        input.all { ch -> ch in '0'..'9' } &&
            parsed != null &&
            parsed in CommunityReportPreferences.MIN_CUSTOM_THRESHOLD..CommunityReportPreferences.MAX_CUSTOM_THRESHOLD
    )
    val hasInvalid = input.isNotEmpty() && !valid
    val isRisk = parsed == 1
    val title = stringResource(if (kind == CommunityThresholdKind.SPAM) R.string.community_spam_threshold_setting else R.string.community_normal_threshold_setting)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    modifier = Modifier.fillMaxWidth(),
                    value = input,
                    onValueChange = { input = it.filter { ch -> ch in '0'..'9' }.take(6) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    placeholder = { Text(stringResource(R.string.community_threshold_follow_server)) },
                    supportingText = { Text(if (hasInvalid) stringResource(R.string.community_threshold_invalid) else stringResource(R.string.community_threshold_input_hint)) },
                    isError = hasInvalid,
                )
                if (isRisk) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text(
                            stringResource(if (kind == CommunityThresholdKind.SPAM) R.string.community_spam_threshold_risk else R.string.community_normal_threshold_risk),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(12.dp),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                if (current != null || input.isNotEmpty()) {
                    TextButton(onClick = { onSave(null) }) {
                        Text(stringResource(R.string.community_threshold_restore_default))
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSave(parsed) }, enabled = valid) { Text(stringResource(R.string.action_confirm)) }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun InterceptFlowGuideBannerCard(
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Image(
                painter = painterResource(R.drawable.ill_intercept_flow_guide),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(82.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.entry_intercept_flow_guide_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Text(
                        text = stringResource(R.string.entry_intercept_flow_guide_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f),
                    )
                }
                Icon(
                    imageVector = Icons.Default.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

private fun CallHandlingStrategy.labelRes(): Int = when (this) {
    CallHandlingStrategy.NOTIFY -> R.string.call_handling_strategy_notify
    CallHandlingStrategy.SILENCE -> R.string.call_handling_strategy_silence
    CallHandlingStrategy.BLOCK -> R.string.call_handling_strategy_block
}

private fun RepeatCallStrategy.labelRes(): Int = when (this) {
    RepeatCallStrategy.UNCHANGED -> R.string.repeat_call_strategy_unchanged
    RepeatCallStrategy.SILENCE -> R.string.repeat_call_strategy_silence
    RepeatCallStrategy.ALLOW -> R.string.repeat_call_strategy_allow
}
