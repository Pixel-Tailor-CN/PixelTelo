package vip.mystery0.pixel.telo.ui.screen.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.OpenWith
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import vip.mystery0.pixel.telo.R
import vip.mystery0.pixel.telo.viewmodel.LocationOverlayDataSource
import vip.mystery0.pixel.telo.viewmodel.LocationOverlayDisplayMode
import vip.mystery0.pixel.telo.viewmodel.LocationOverlayStyle
import vip.mystery0.pixel.telo.viewmodel.SettingViewModel

/**
 * 悬浮窗分组：开启“显示归属地”时联动检查悬浮窗权限与离线归属地库，
 * 并提供“归属地来源”三档策略选择。
 */
@Composable
fun LocationOverlayPreferences(
    viewModel: SettingViewModel,
    overlayPermissionGranted: Boolean,
    onRequestOverlayPermission: () -> Unit,
) {
    var showOverlayDurationDialog by remember { mutableStateOf(false) }
    var showRequireLocationDbDialog by remember { mutableStateOf(false) }
    var showRecommendLocationDbDialog by remember { mutableStateOf(false) }
    var showOverlayPermissionDialog by remember { mutableStateOf(false) }

    val locationOverlayEnabled = viewModel.locationOverlayAvailable
    val disabledSummary = stringResource(R.string.setting_requires_network_or_location_db)
    val notFoundText = stringResource(R.string.msg_not_found)
    val sourceLabel = stringResource(viewModel.locationOverlayDataSource.labelRes())
    val sourceSummary = if (viewModel.locationOverlayDataSource == LocationOverlayDataSource.ONLINE_ONLY) {
        sourceLabel
    } else if (viewModel.isLocationDbReady && viewModel.locationDbVersion.isNotBlank() &&
        viewModel.locationDbVersion != notFoundText
    ) {
        stringResource(R.string.location_overlay_source_status_ready, sourceLabel, viewModel.locationDbVersion)
    } else {
        stringResource(R.string.location_overlay_source_status_missing, sourceLabel)
    }

    val rows = buildList {
        add(SettingsRowItem("show-location-overlay") { modifier ->
            SettingsSwitchRow(
                modifier = modifier,
                checked = viewModel.showLocationOverlay,
                title = stringResource(R.string.setting_show_location_overlay),
                summary = stringResource(
                    when {
                        !locationOverlayEnabled -> R.string.setting_show_location_overlay_disabled_summary
                        (viewModel.noNetworkQuery || viewModel.locationOverlayDataSource == LocationOverlayDataSource.LOCAL_FIRST) &&
                            viewModel.isLocationDbReady -> R.string.setting_show_location_overlay_offline_ready_summary
                        else -> R.string.setting_show_location_overlay_summary
                    }
                ),
                icon = Icons.Default.Map,
                // 主开关始终可点击，便于在缺少权限或本地归属地库时直接联动弹窗引导。
                enabled = true,
                onCheckedChange = { wantEnable ->
                    if (!wantEnable) {
                        viewModel.updateShowLocationOverlay(false)
                        return@SettingsSwitchRow
                    }
                    if (!overlayPermissionGranted) {
                        showOverlayPermissionDialog = true
                        return@SettingsSwitchRow
                    }
                    if (!viewModel.isLocationDbReady) {
                        when {
                            viewModel.noNetworkQuery ||
                                viewModel.locationOverlayDataSource == LocationOverlayDataSource.LOCAL_FIRST -> {
                                showRequireLocationDbDialog = true
                            }
                            viewModel.locationOverlayDataSource == LocationOverlayDataSource.ONLINE_FIRST -> {
                                showRecommendLocationDbDialog = true
                            }
                            else -> viewModel.updateShowLocationOverlay(true)
                        }
                        return@SettingsSwitchRow
                    }
                    // 已安装本地库但当前处于不联网 + 仅在线来源时，自动切至本地优先再开启。
                    if (viewModel.noNetworkQuery &&
                        viewModel.locationOverlayDataSource == LocationOverlayDataSource.ONLINE_ONLY
                    ) {
                        viewModel.updateLocationOverlayDataSource(LocationOverlayDataSource.LOCAL_FIRST)
                    }
                    viewModel.updateShowLocationOverlay(true)
                },
            )
        })
        add(SettingsRowItem("location-data-source") { modifier ->
            SettingsChoiceRow(
                modifier = modifier,
                value = viewModel.locationOverlayDataSource,
                options = LocationOverlayDataSource.entries,
                onValueChange = { selected ->
                    viewModel.updateLocationOverlayDataSource(selected)
                    if (selected == LocationOverlayDataSource.LOCAL_FIRST && !viewModel.isLocationDbReady) {
                        showRequireLocationDbDialog = true
                    }
                },
                title = stringResource(R.string.setting_location_overlay_data_source),
                summary = sourceSummary,
                icon = Icons.Default.Storage,
                enabled = true,
                optionContent = { source -> Text(stringResource(source.labelRes())) },
            )
        })
        if (!viewModel.isLocationDbReady) {
            add(SettingsRowItem("download-location-db-hint") { modifier ->
                SettingsItemRow(
                    modifier = modifier,
                    title = stringResource(R.string.setting_location_overlay_offline_hint_action),
                    summary = if (viewModel.isLocationDownloading) {
                        stringResource(R.string.download_view_progress)
                    } else {
                        stringResource(R.string.setting_location_overlay_offline_hint_summary)
                    },
                    icon = Icons.Default.Download,
                    onClick = { viewModel.checkLocationUpdate() },
                )
            })
        }
        add(SettingsRowItem("location-display-mode") { modifier ->
            SettingsChoiceRow(
                modifier = modifier,
                value = viewModel.locationOverlayDisplayMode,
                options = LocationOverlayDisplayMode.entries,
                onValueChange = viewModel::updateLocationOverlayDisplayMode,
                title = stringResource(R.string.setting_location_overlay_display_mode),
                summary = if (locationOverlayEnabled) {
                    stringResource(viewModel.locationOverlayDisplayMode.labelRes())
                } else {
                    "${stringResource(viewModel.locationOverlayDisplayMode.labelRes())} · $disabledSummary"
                },
                icon = Icons.Default.Visibility,
                enabled = locationOverlayEnabled,
                optionContent = { mode -> Text(stringResource(mode.labelRes())) },
            )
        })
        if (viewModel.locationOverlayDisplayMode == LocationOverlayDisplayMode.FIXED_DURATION) {
            add(SettingsRowItem("location-duration") { modifier ->
                SettingsItemRow(
                    modifier = modifier,
                    enabled = locationOverlayEnabled,
                    title = stringResource(R.string.setting_location_overlay_duration),
                    summary = if (locationOverlayEnabled) {
                        stringResource(
                            R.string.setting_location_overlay_duration_summary,
                            viewModel.locationOverlayDurationSeconds,
                        )
                    } else {
                        disabledSummary
                    },
                    icon = Icons.Default.Timer,
                    onClick = { showOverlayDurationDialog = true },
                )
            })
        }
        add(SettingsRowItem("location-style") { modifier ->
            SettingsChoiceRow(
                modifier = modifier,
                value = viewModel.locationOverlayStyle,
                options = LocationOverlayStyle.entries,
                onValueChange = viewModel::updateLocationOverlayStyle,
                title = stringResource(R.string.setting_location_overlay_style),
                summary = if (locationOverlayEnabled) {
                    stringResource(viewModel.locationOverlayStyle.labelRes())
                } else {
                    "${stringResource(viewModel.locationOverlayStyle.labelRes())} · $disabledSummary"
                },
                icon = Icons.Default.Palette,
                enabled = locationOverlayEnabled,
                optionContent = { style -> Text(stringResource(style.labelRes())) },
            )
        })
        add(SettingsRowItem("adjust-location-overlay") { modifier ->
            SettingsItemRow(
                modifier = modifier,
                title = stringResource(R.string.setting_adjust_location_overlay),
                summary = stringResource(
                    if (viewModel.showLocationOverlayAdjuster) {
                        R.string.setting_adjust_location_overlay_active_summary
                    } else {
                        R.string.setting_adjust_location_overlay_summary
                    }
                ),
                icon = Icons.Default.OpenWith,
                onClick = viewModel::toggleLocationOverlayAdjuster,
            )
        })
    }

    SettingsSection(title = stringResource(R.string.setting_group_floating_window)) {
        SettingsGroup(rows)
    }

    if (showOverlayPermissionDialog) {
        AlertDialog(
            onDismissRequest = { showOverlayPermissionDialog = false },
            title = { Text(stringResource(R.string.title_overlay_permission_needed)) },
            text = { Text(stringResource(R.string.msg_overlay_permission_needed)) },
            confirmButton = {
                Button(
                    onClick = {
                        showOverlayPermissionDialog = false
                        onRequestOverlayPermission()
                    },
                ) {
                    Text(stringResource(R.string.action_go_authorize))
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showOverlayPermissionDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    if (showRequireLocationDbDialog) {
        AlertDialog(
            onDismissRequest = { showRequireLocationDbDialog = false },
            title = { Text(stringResource(R.string.title_overlay_require_location_db)) },
            text = { Text(stringResource(R.string.msg_overlay_require_location_db)) },
            confirmButton = {
                Button(
                    onClick = {
                        showRequireLocationDbDialog = false
                        viewModel.checkLocationUpdate(enableOverlayAfterInstall = true)
                    },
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

    if (showRecommendLocationDbDialog) {
        AlertDialog(
            onDismissRequest = { showRecommendLocationDbDialog = false },
            title = { Text(stringResource(R.string.title_overlay_recommend_location_db)) },
            text = { Text(stringResource(R.string.msg_overlay_recommend_location_db)) },
            confirmButton = {
                Button(
                    onClick = {
                        showRecommendLocationDbDialog = false
                        viewModel.checkLocationUpdate(enableOverlayAfterInstall = true)
                    },
                ) {
                    Text(stringResource(R.string.action_download_now))
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = {
                        showRecommendLocationDbDialog = false
                        viewModel.updateShowLocationOverlay(true)
                    },
                ) {
                    Text(stringResource(R.string.action_enable_online_only))
                }
            },
        )
    }

    if (showOverlayDurationDialog) {
        var sliderValue by remember {
            mutableFloatStateOf(viewModel.locationOverlayDurationSeconds.toFloat())
        }
        AlertDialog(
            onDismissRequest = { showOverlayDurationDialog = false },
            title = { Text(stringResource(R.string.setting_location_overlay_duration)) },
            text = {
                Column {
                    Text(
                        stringResource(
                            R.string.setting_location_overlay_duration_summary,
                            sliderValue.toInt(),
                        )
                    )
                    Slider(
                        value = sliderValue,
                        onValueChange = { sliderValue = it },
                        valueRange =
                            SettingViewModel.MIN_LOCATION_OVERLAY_DURATION_SECONDS.toFloat()..
                                SettingViewModel.MAX_LOCATION_OVERLAY_DURATION_SECONDS.toFloat(),
                        steps = SettingViewModel.MAX_LOCATION_OVERLAY_DURATION_SECONDS -
                            SettingViewModel.MIN_LOCATION_OVERLAY_DURATION_SECONDS - 1,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.updateLocationOverlayDurationSeconds(sliderValue.toInt())
                        showOverlayDurationDialog = false
                    }
                ) {
                    Text(stringResource(R.string.action_confirm))
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showOverlayDurationDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

private fun LocationOverlayDataSource.labelRes(): Int = when (this) {
    LocationOverlayDataSource.LOCAL_FIRST -> R.string.location_overlay_source_local_first
    LocationOverlayDataSource.ONLINE_FIRST -> R.string.location_overlay_source_online_first
    LocationOverlayDataSource.ONLINE_ONLY -> R.string.location_overlay_source_online_only
}

private fun LocationOverlayDisplayMode.labelRes(): Int = when (this) {
    LocationOverlayDisplayMode.FIXED_DURATION -> R.string.location_overlay_display_mode_fixed
    LocationOverlayDisplayMode.UNTIL_CALL_END -> R.string.location_overlay_display_mode_until_call_end
}

private fun LocationOverlayStyle.labelRes(): Int = when (this) {
    LocationOverlayStyle.CARD -> R.string.location_overlay_style_card
    LocationOverlayStyle.MINIMAL -> R.string.location_overlay_style_minimal
}
