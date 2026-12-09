package vip.mystery0.pixel.telo.ui.screen

import android.Manifest
import android.content.pm.PackageManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import vip.mystery0.pixel.telo.R
import vip.mystery0.pixel.telo.data.preferences.CallHandlingStrategy
import vip.mystery0.pixel.telo.data.query.QueryBackendState
import vip.mystery0.pixel.telo.data.query.QueryBackendType
import vip.mystery0.pixel.telo.ui.components.LocalNavigationActive
import vip.mystery0.pixel.telo.ui.guide.FinalPhoneBehavior
import vip.mystery0.pixel.telo.ui.guide.GateStepEvaluation
import vip.mystery0.pixel.telo.ui.guide.GateStepStatus
import vip.mystery0.pixel.telo.ui.guide.GateSubCheck
import vip.mystery0.pixel.telo.ui.guide.InterceptDemoPreset
import vip.mystery0.pixel.telo.ui.guide.InterceptFlowSimulator
import vip.mystery0.pixel.telo.ui.guide.InterceptReplaySeed
import vip.mystery0.pixel.telo.ui.guide.InterceptSandboxState
import vip.mystery0.pixel.telo.ui.guide.InterceptSimulationResult
import vip.mystery0.pixel.telo.ui.guide.SimulatedCallProfile
import vip.mystery0.pixel.telo.ui.guide.SubCheckState
import vip.mystery0.pixel.telo.ui.util.rememberPermissionRequester
import vip.mystery0.pixel.telo.viewmodel.LocationOverlayDataSource
import vip.mystery0.pixel.telo.viewmodel.RepeatCallStrategy
import vip.mystery0.pixel.telo.viewmodel.SettingViewModel

/**
 * 来电识别与拦截交互式闯关动画沙盒页面。
 *
 * 默认同步用户当前真实设置，支持预设剧本切换、真实历史来电回放、沙盒开关试调及一键应用配置。
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun InterceptFlowGuideScreen(
    settingViewModel: SettingViewModel,
    initialPreset: InterceptDemoPreset = InterceptDemoPreset.SPAM_TELEMARKETING,
    replaySeed: InterceptReplaySeed? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val navActive = LocalNavigationActive.current
    val backendState by settingViewModel.queryBackendState.collectAsState()
    val blockCommunity by settingViewModel.blockCommunityReports.collectAsState()
    val trustNormal by settingViewModel.trustCommunityNormal.collectAsState()

    val officialBackend = (backendState as? QueryBackendState.Ready)?.type == QueryBackendType.OFFICIAL
    val realSettings = remember(
        settingViewModel.noNetworkQuery,
        officialBackend,
        settingViewModel.strangerCallsEnabled,
        settingViewModel.callHandlingStrategy,
        settingViewModel.repeatCallStrategy,
        settingViewModel.strangerCallPolicy,
        settingViewModel.isLocationDbReady,
        blockCommunity,
        trustNormal,
    ) {
        InterceptSandboxState(
            onlineQueryEnabled = !settingViewModel.noNetworkQuery,
            officialBackend = officialBackend,
            strangerModeEnabled = settingViewModel.strangerCallsEnabled,
            strangerAllowLocationWhitelist =
                settingViewModel.strangerCallPolicy.allowLocationWhitelist && settingViewModel.isLocationDbReady,
            normalStrategy = settingViewModel.callHandlingStrategy,
            repeatStrategy = settingViewModel.repeatCallStrategy,
            strangerFirstStrategy = settingViewModel.strangerCallPolicy.firstCall,
            strangerRepeatStrategy = settingViewModel.strangerCallPolicy.repeatCall,
            blockCommunitySpam = blockCommunity,
            trustCommunityNormal = trustNormal,
        )
    }

    var useReplayMode by rememberSaveable(replaySeed?.callId) {
        mutableStateOf(replaySeed != null)
    }
    var selectedPresetName by rememberSaveable(initialPreset.name, replaySeed?.callId) {
        mutableStateOf(initialPreset.name)
    }
    val selectedPreset = remember(selectedPresetName) {
        InterceptDemoPreset.entries.firstOrNull { it.name == selectedPresetName }
            ?: InterceptDemoPreset.SPAM_TELEMARKETING
    }

    var sandbox by remember(replaySeed?.callId) {
        mutableStateOf(
            if (replaySeed != null) {
                realSettings.copy(
                    onlineQueryEnabled = replaySeed.recordedOnlineEnabled,
                    trustCommunityNormal = replaySeed.recordedTrustNormal ?: realSettings.trustCommunityNormal,
                    blockCommunitySpam = replaySeed.recordedBlockSpam ?: realSettings.blockCommunitySpam,
                    normalStrategy = replaySeed.recordedHandlingOverride ?: realSettings.normalStrategy,
                    scenarioForceBlock = replaySeed.profile.forceBlock,
                    scenarioNumberWhitelist = replaySeed.profile.inNumberWhitelist,
                )
            } else {
                realSettings
            },
        )
    }

    var sandboxExpanded by rememberSaveable { mutableStateOf(false) }
    var focusedGateIndex by rememberSaveable { mutableIntStateOf(-1) }
    var replayEpoch by remember { mutableIntStateOf(0) }
    var revealedStep by remember { mutableIntStateOf(0) }

    val activeProfile = remember(context, useReplayMode, replaySeed, selectedPreset) {
        if (useReplayMode && replaySeed != null) {
            replaySeed.profile
        } else {
            InterceptFlowSimulator.presetProfile(context, selectedPreset)
        }
    }
    val effectivePresetForEval = if (useReplayMode && replaySeed != null) null else selectedPreset
    val simulation = remember(context, activeProfile, sandbox, effectivePresetForEval) {
        InterceptFlowSimulator.evaluate(
            context = context,
            profile = activeProfile,
            sandbox = sandbox,
            activePreset = effectivePresetForEval,
        )
    }

    val animationsEnabled = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) > 0f
        }.getOrDefault(true)
    }

    LaunchedEffect(useReplayMode, selectedPreset, sandbox, replayEpoch, navActive) {
        if (!navActive) return@LaunchedEffect
        if (!animationsEnabled) {
            revealedStep = 4
            return@LaunchedEffect
        }
        revealedStep = 0
        for (step in 1..4) {
            val prevStatus = simulation.steps.getOrNull(step - 1)?.status
            delay(if (prevStatus == GateStepStatus.SKIPPED) 140L else 360L)
            revealedStep = step
        }
    }

    val appliedToastMsg = stringResource(R.string.guide_sandbox_applied_toast)
    val strangerPermMsg = stringResource(R.string.setting_stranger_permission_required)
    val strangerLocDbRequiredMsg = stringResource(R.string.guide_sandbox_stranger_loc_white_requires_db)
    fun commitSandboxToRealSettings(contactsGranted: Boolean) {
        settingViewModel.updateNoNetworkQuery(!sandbox.onlineQueryEnabled)
        settingViewModel.updateCallHandlingStrategy(sandbox.normalStrategy)
        settingViewModel.updateRepeatCallStrategy(sandbox.repeatStrategy)
        settingViewModel.updateStrangerFirstCallStrategy(sandbox.strangerFirstStrategy)
        settingViewModel.updateStrangerRepeatCallStrategy(sandbox.strangerRepeatStrategy)
        settingViewModel.updateBlockCommunityReports(sandbox.blockCommunitySpam)
        settingViewModel.updateTrustCommunityNormal(sandbox.trustCommunityNormal)
        var locationDbMissingNotice = false
        if (sandbox.strangerModeEnabled) {
            if (contactsGranted) {
                settingViewModel.updateStrangerCallsEnabled(true)
            } else {
                sandbox = sandbox.copy(strangerModeEnabled = false)
                Toast.makeText(context, strangerPermMsg, Toast.LENGTH_SHORT).show()
                return
            }
        } else {
            settingViewModel.updateStrangerCallsEnabled(false)
        }
        if (sandbox.strangerAllowLocationWhitelist && !settingViewModel.isLocationDbReady) {
            settingViewModel.updateStrangerAllowLocationWhitelist(false)
            sandbox = sandbox.copy(strangerAllowLocationWhitelist = false)
            locationDbMissingNotice = true
        } else {
            settingViewModel.updateStrangerAllowLocationWhitelist(sandbox.strangerAllowLocationWhitelist)
        }
        Toast.makeText(
            context,
            if (locationDbMissingNotice) strangerLocDbRequiredMsg else appliedToastMsg,
            Toast.LENGTH_SHORT,
        ).show()
    }

    val contactsPermissionRequester = rememberPermissionRequester { result ->
        val granted = result[Manifest.permission.READ_CONTACTS] == true
        commitSandboxToRealSettings(granted)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 1. 顶部 Pixel 风格插画与场景引导横幅
        GuideHeroCard(
            isReplay = useReplayMode && replaySeed != null,
            replayPhone = replaySeed?.profile?.displayNumber.orEmpty(),
        )

        // 2. 场景选择区（支持真实来电回放胶囊 + 6 个高频预设剧本）
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.guide_section_presets),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // 收紧 FilterChip 默认 48dp 最小点击留白，消除多行芯片之间过大的视觉空隙。
                CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (replaySeed != null) {
                            FilterChip(
                                selected = useReplayMode,
                                onClick = {
                                    useReplayMode = true
                                    focusedGateIndex = -1
                                },
                                modifier = Modifier.height(34.dp),
                                label = {
                                    Text(
                                        stringResource(
                                            R.string.guide_preset_replay_chip,
                                            replaySeed.profile.displayNumber,
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                            )
                        }
                        InterceptDemoPreset.entries.forEach { preset ->
                            FilterChip(
                                selected = !useReplayMode && selectedPreset == preset,
                                onClick = {
                                    useReplayMode = false
                                    selectedPresetName = preset.name
                                    focusedGateIndex = -1
                                    if (preset == InterceptDemoPreset.STRANGER_SHORT_CIRCUIT && !sandbox.strangerModeEnabled) {
                                        sandbox = sandbox.copy(strangerModeEnabled = true)
                                    } else if (preset != InterceptDemoPreset.STRANGER_SHORT_CIRCUIT &&
                                        sandbox.strangerModeEnabled && !realSettings.strangerModeEnabled
                                    ) {
                                        sandbox = sandbox.copy(
                                            strangerModeEnabled = false,
                                            strangerAllowLocationWhitelist = realSettings.strangerAllowLocationWhitelist,
                                        )
                                    }
                                },
                                modifier = Modifier.height(34.dp),
                                label = { Text(stringResource(preset.titleRes)) },
                            )
                        }
                    }
                }
                Text(
                    text = if (useReplayMode && replaySeed != null) {
                        stringResource(
                            R.string.guide_preset_replay_desc,
                            replaySeed.profile.displayNumber,
                            replaySeed.profile.tagLabel,
                        )
                    } else {
                        stringResource(selectedPreset.descRes)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // 3. 沙盒快捷开关面板（核心处置分段按钮常驻，场景关联开关自动置顶，其余可展开）
        SandboxControlsCard(
            sandbox = sandbox,
            realSettings = realSettings,
            activePreset = effectivePresetForEval,
            expanded = sandboxExpanded,
            onToggleExpand = { sandboxExpanded = !sandboxExpanded },
            onSandboxChange = { sandbox = it },
            onResetToReal = {
                sandbox = realSettings.copy(
                    scenarioForceBlock = sandbox.scenarioForceBlock,
                    scenarioNumberWhitelist = sandbox.scenarioNumberWhitelist,
                )
            },
            onApplyToReal = {
                val hasContactsPerm = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.READ_CONTACTS,
                ) == PackageManager.PERMISSION_GRANTED
                if (sandbox.strangerModeEnabled && !hasContactsPerm) {
                    contactsPermissionRequester.launch(arrayOf(Manifest.permission.READ_CONTACTS))
                } else {
                    commitSandboxToRealSettings(hasContactsPerm)
                }
            },
        )

        // 4. 四关脉冲闯关流水线标题与重播按钮
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.guide_pipeline_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 36.dp) {
                TextButton(
                    onClick = { replayEpoch++ },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.guide_action_replay_anim))
                }
            }
        }

        // 5. 四道关卡逐级动画卡片
        Column(modifier = Modifier.fillMaxWidth()) {
            simulation.steps.forEachIndexed { index, step ->
                val isRevealed = revealedStep >= index
                val isCurrentPulse = revealedStep == index && animationsEnabled
                val isDecisive = simulation.decisiveGateIndex == index && revealedStep >= index
                val isFocused = focusedGateIndex == index
                val nextStep = simulation.steps.getOrNull(index + 1)
                val lineFilled = revealedStep > index

                GatePipelineRow(
                    step = step,
                    isLast = index == simulation.steps.lastIndex,
                    isRevealed = isRevealed,
                    isCurrentPulse = isCurrentPulse,
                    isDecisive = isDecisive,
                    showSubChecks = isFocused || isDecisive,
                    lineFilled = lineFilled,
                    nextIsSkipped = nextStep?.status == GateStepStatus.SKIPPED,
                    onClick = {
                        focusedGateIndex = if (focusedGateIndex == index) -1 else index
                    },
                )
            }
        }

        // 6. 终点结论卡片（响铃振铃动画 / 静音 / 直接挂断）
        val overlayHintRes = if (settingViewModel.showLocationOverlay) {
            resolveOverlayHintRes(
                simulation = simulation,
                sandbox = sandbox,
                profile = activeProfile,
                localLocationReady = settingViewModel.isLocationDbReady &&
                    settingViewModel.locationOverlayDataSource != LocationOverlayDataSource.ONLINE_ONLY,
            )
        } else {
            null
        }
        FinalOutcomeCard(
            behavior = simulation.finalBehavior,
            title = stringResource(simulation.outcomeTitleRes),
            summary = stringResource(simulation.finalBehavior.outcomeDescRes()),
            tip = stringResource(simulation.tipRes),
            overlayHint = overlayHintRes?.let { stringResource(it) },
            visible = revealedStep >= 4 || !animationsEnabled,
            animationsEnabled = animationsEnabled && navActive,
        )
    }
}

@Composable
private fun GuideHeroCard(
    isReplay: Boolean,
    replayPhone: String,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = if (isReplay) {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Image(
                painter = painterResource(R.drawable.ill_intercept_flow_guide),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 92.dp),
            )
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ) {
                Text(
                    text = if (isReplay) {
                        stringResource(R.string.guide_replay_banner_title, replayPhone)
                    } else {
                        stringResource(R.string.guide_hero_badge)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                )
            }
            Text(
                text = if (isReplay) {
                    stringResource(R.string.guide_replay_banner_subtitle)
                } else {
                    stringResource(R.string.guide_hero_subtitle)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SandboxControlsCard(
    sandbox: InterceptSandboxState,
    realSettings: InterceptSandboxState,
    activePreset: InterceptDemoPreset?,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onSandboxChange: (InterceptSandboxState) -> Unit,
    onResetToReal: () -> Unit,
    onApplyToReal: () -> Unit,
) {
    val hasDiff = sandbox.differsFromReal(realSettings)
    val activeFirstStrategy = if (sandbox.strangerModeEnabled) {
        sandbox.strangerFirstStrategy
    } else {
        sandbox.normalStrategy
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onToggleExpand)
                    .padding(vertical = 1.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.guide_sandbox_title),
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(
                            if (expanded) R.string.guide_sandbox_collapse else R.string.guide_sandbox_expand,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Icon(
                        imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            // 常驻核心分段开关：常规/陌生首次处置策略（用户最常混淆处）
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.guide_sandbox_strategy_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 40.dp) {
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        CallHandlingStrategy.entries.forEachIndexed { idx, strategy ->
                            SegmentedButton(
                                selected = activeFirstStrategy == strategy,
                                onClick = {
                                    if (sandbox.strangerModeEnabled) {
                                        onSandboxChange(sandbox.copy(strangerFirstStrategy = strategy))
                                    } else {
                                        onSandboxChange(sandbox.copy(normalStrategy = strategy))
                                    }
                                },
                                shape = SegmentedButtonDefaults.itemShape(
                                    index = idx,
                                    count = CallHandlingStrategy.entries.size,
                                ),
                                label = {
                                    Text(
                                        text = stringResource(strategy.shortLabelRes()),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                            )
                        }
                    }
                }
            }

            // 按预设剧本智能置顶最相关的对比开关
            if (activePreset == InterceptDemoPreset.REPEAT_CALL_VS_FORCE) {
                CompactSandboxSwitch(
                    title = stringResource(R.string.guide_sandbox_force_block),
                    checked = sandbox.scenarioForceBlock,
                    onCheckedChange = { onSandboxChange(sandbox.copy(scenarioForceBlock = it)) },
                )
                if (!sandbox.strangerModeEnabled) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(R.string.guide_sandbox_repeat_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 40.dp) {
                            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                                RepeatCallStrategy.entries.forEachIndexed { idx, rep ->
                                    SegmentedButton(
                                        selected = sandbox.repeatStrategy == rep,
                                        onClick = { onSandboxChange(sandbox.copy(repeatStrategy = rep)) },
                                        shape = SegmentedButtonDefaults.itemShape(
                                            index = idx,
                                            count = RepeatCallStrategy.entries.size,
                                        ),
                                        label = {
                                            Text(
                                                text = stringResource(rep.shortLabelRes()),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (activePreset == InterceptDemoPreset.RULE_PRIORITY_CONFLICT) {
                CompactSandboxSwitch(
                    title = stringResource(R.string.guide_sandbox_number_whitelist),
                    checked = sandbox.scenarioNumberWhitelist,
                    onCheckedChange = { onSandboxChange(sandbox.copy(scenarioNumberWhitelist = it)) },
                )
            }

            if (activePreset == InterceptDemoPreset.COMMUNITY_FALSE_POSITIVE && !expanded) {
                CompactSandboxSwitch(
                    title = stringResource(R.string.guide_sandbox_community_normal),
                    checked = sandbox.trustCommunityNormal,
                    enabled = sandbox.onlineQueryEnabled && sandbox.officialBackend && !sandbox.strangerModeEnabled,
                    onCheckedChange = { onSandboxChange(sandbox.copy(trustCommunityNormal = it)) },
                )
            }

            if (activePreset == InterceptDemoPreset.STRANGER_SHORT_CIRCUIT && !expanded) {
                CompactSandboxSwitch(
                    title = stringResource(R.string.guide_sandbox_stranger_mode),
                    checked = sandbox.strangerModeEnabled,
                    onCheckedChange = { onSandboxChange(sandbox.copy(strangerModeEnabled = it)) },
                )
                CompactSandboxSwitch(
                    title = stringResource(R.string.guide_sandbox_stranger_loc_white),
                    checked = sandbox.strangerAllowLocationWhitelist,
                    enabled = sandbox.strangerModeEnabled,
                    onCheckedChange = {
                        onSandboxChange(sandbox.copy(strangerAllowLocationWhitelist = it))
                    },
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    HorizontalDivider(
                        modifier = Modifier.padding(bottom = 4.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    )
                    CompactSandboxSwitch(
                        title = stringResource(R.string.guide_sandbox_online_query),
                        checked = sandbox.onlineQueryEnabled,
                        onCheckedChange = { onSandboxChange(sandbox.copy(onlineQueryEnabled = it)) },
                    )
                    CompactSandboxSwitch(
                        title = stringResource(R.string.guide_sandbox_stranger_mode),
                        checked = sandbox.strangerModeEnabled,
                        onCheckedChange = { onSandboxChange(sandbox.copy(strangerModeEnabled = it)) },
                    )
                    CompactSandboxSwitch(
                        title = stringResource(R.string.guide_sandbox_stranger_loc_white),
                        checked = sandbox.strangerAllowLocationWhitelist,
                        enabled = sandbox.strangerModeEnabled,
                        onCheckedChange = {
                            onSandboxChange(sandbox.copy(strangerAllowLocationWhitelist = it))
                        },
                    )
                    CompactSandboxSwitch(
                        title = stringResource(R.string.guide_sandbox_community_spam),
                        checked = sandbox.blockCommunitySpam,
                        enabled = sandbox.onlineQueryEnabled && sandbox.officialBackend && !sandbox.strangerModeEnabled,
                        onCheckedChange = { onSandboxChange(sandbox.copy(blockCommunitySpam = it)) },
                    )
                    CompactSandboxSwitch(
                        title = stringResource(R.string.guide_sandbox_community_normal),
                        checked = sandbox.trustCommunityNormal,
                        enabled = sandbox.onlineQueryEnabled && sandbox.officialBackend && !sandbox.strangerModeEnabled,
                        onCheckedChange = { onSandboxChange(sandbox.copy(trustCommunityNormal = it)) },
                    )
                    if (activePreset != InterceptDemoPreset.REPEAT_CALL_VS_FORCE && !sandbox.strangerModeEnabled) {
                        Column(
                            modifier = Modifier.padding(top = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.guide_sandbox_repeat_label),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 40.dp) {
                                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                                    RepeatCallStrategy.entries.forEachIndexed { idx, rep ->
                                        SegmentedButton(
                                            selected = sandbox.repeatStrategy == rep,
                                            onClick = { onSandboxChange(sandbox.copy(repeatStrategy = rep)) },
                                            shape = SegmentedButtonDefaults.itemShape(
                                                index = idx,
                                                count = RepeatCallStrategy.entries.size,
                                            ),
                                            label = {
                                                Text(
                                                    text = stringResource(rep.shortLabelRes()),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(visible = hasDiff) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onResetToReal,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(stringResource(R.string.guide_sandbox_reset), maxLines = 1)
                    }
                    Button(
                        onClick = onApplyToReal,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(stringResource(R.string.guide_sandbox_apply), maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactSandboxSwitch(
    title: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 38.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(vertical = 1.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            color = if (enabled) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)
            },
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
        )
        // 收紧 Switch 默认 48dp 最小触控留白（整行已可点击），节省沙盒开关纵向高度。
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 36.dp) {
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = enabled,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GatePipelineRow(
    step: GateStepEvaluation,
    isLast: Boolean,
    isRevealed: Boolean,
    isCurrentPulse: Boolean,
    isDecisive: Boolean,
    showSubChecks: Boolean,
    lineFilled: Boolean,
    nextIsSkipped: Boolean,
    onClick: () -> Unit,
) {
    val isSkipped = step.status == GateStepStatus.SKIPPED
    val cardAlpha by animateFloatAsState(
        targetValue = when {
            !isRevealed -> 0.32f
            isSkipped -> 0.52f
            else -> 1f
        },
        animationSpec = tween(260),
        label = "gateCardAlpha",
    )
    val lineProgress by animateFloatAsState(
        targetValue = if (lineFilled) 1f else 0f,
        animationSpec = tween(280, easing = FastOutSlowInEasing),
        label = "gateLineProgress",
    )

    val accentColor = when {
        !isRevealed || isSkipped -> MaterialTheme.colorScheme.outlineVariant
        step.status == GateStepStatus.DECIDED_ALLOW -> MaterialTheme.colorScheme.primary
        step.status == GateStepStatus.DECIDED_INTERCEPT ||
            step.status == GateStepStatus.DECIDED_FINAL -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }
    val containerColor by animateColorAsState(
        targetValue = when {
            !isRevealed || isSkipped -> MaterialTheme.colorScheme.surfaceContainerLowest
            isDecisive -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f)
            else -> MaterialTheme.colorScheme.surfaceContainer
        },
        animationSpec = tween(260),
        label = "gateContainerColor",
    )
    val borderStroke = when {
        isCurrentPulse -> BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
        isDecisive -> BorderStroke(1.5.dp, accentColor)
        else -> null
    }
    val trackMutedColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
    ) {
        // 左侧垂直闯关轨道 + 节点圆标
        Column(
            modifier = Modifier
                .width(36.dp)
                .fillMaxHeight(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Surface(
                modifier = Modifier.size(28.dp),
                shape = CircleShape,
                color = if (isRevealed && !isSkipped) accentColor else MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = if (isRevealed && !isSkipped) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    when {
                        isSkipped && isRevealed -> Icon(
                            imageVector = Icons.Default.Remove,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )

                        isDecisive -> Icon(
                            imageVector = if (step.status == GateStepStatus.DECIDED_ALLOW) {
                                Icons.Default.Check
                            } else {
                                Icons.AutoMirrored.Filled.ArrowForward
                            },
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )

                        else -> Text(
                            text = "${step.index + 1}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }

            if (!isLast) {
                Canvas(
                    modifier = Modifier
                        .width(4.dp)
                        .weight(1f)
                        .heightIn(min = 20.dp),
                ) {
                    val centerX = size.width / 2f
                    val dashEffect = if (nextIsSkipped) {
                        PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
                    } else {
                        null
                    }
                    drawLine(
                        color = trackMutedColor,
                        start = Offset(centerX, 0f),
                        end = Offset(centerX, size.height),
                        strokeWidth = 3.dp.toPx(),
                        cap = StrokeCap.Round,
                        pathEffect = dashEffect,
                    )
                    if (lineProgress > 0f && !nextIsSkipped) {
                        drawLine(
                            color = accentColor,
                            start = Offset(centerX, 0f),
                            end = Offset(centerX, size.height * lineProgress),
                            strokeWidth = 3.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.width(10.dp))

        // 右侧关卡详情卡片
        Surface(
            modifier = Modifier
                .weight(1f)
                .padding(bottom = if (isLast) 0.dp else 8.dp)
                .alpha(cardAlpha)
                .animateContentSize()
                .clip(RoundedCornerShape(18.dp))
                .clickable(enabled = !isSkipped, onClick = onClick),
            shape = RoundedCornerShape(18.dp),
            color = containerColor,
            border = borderStroke,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(step.titleRes),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = if (isDecisive) FontWeight.Bold else FontWeight.Medium,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
                    )
                    GateStatusBadge(step = step, isRevealed = isRevealed)
                }

                if (isRevealed) {
                    Text(
                        text = step.detailText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (isRevealed && showSubChecks && step.subChecks.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        step.subChecks.forEach { check ->
                            SubCheckPill(check)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GateStatusBadge(
    step: GateStepEvaluation,
    isRevealed: Boolean,
) {
    if (!isRevealed) return
    val (bg, fg) = when (step.status) {
        GateStepStatus.DECIDED_ALLOW ->
            MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer

        GateStepStatus.DECIDED_INTERCEPT, GateStepStatus.DECIDED_FINAL ->
            MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer

        GateStepStatus.SKIPPED ->
            MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurfaceVariant

        GateStepStatus.PASSED_NEXT ->
            MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
    }
    Surface(
        shape = CircleShape,
        color = bg,
        contentColor = fg,
    ) {
        Text(
            text = stringResource(step.badgeRes),
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun SubCheckPill(check: GateSubCheck) {
    val (bg, fg, prefix) = when (check.state) {
        SubCheckState.MATCHED_ALLOW -> Triple(
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
            "✓ ",
        )

        SubCheckState.MATCHED_BLOCK -> Triple(
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
            "● ",
        )

        SubCheckState.CHECKED_PASS -> Triple(
            MaterialTheme.colorScheme.surfaceContainerHigh,
            MaterialTheme.colorScheme.onSurfaceVariant,
            "· ",
        )

        SubCheckState.SKIPPED -> Triple(
            MaterialTheme.colorScheme.surfaceContainerLowest,
            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
            "— ",
        )
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = bg,
        contentColor = fg,
    ) {
        Text(
            text = prefix + stringResource(check.labelRes),
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun FinalOutcomeCard(
    behavior: FinalPhoneBehavior,
    title: String,
    summary: String,
    tip: String,
    overlayHint: String?,
    visible: Boolean,
    animationsEnabled: Boolean,
) {
    val scaleAnim = remember { Animatable(0.94f) }
    LaunchedEffect(visible, behavior) {
        if (visible && animationsEnabled) {
            scaleAnim.snapTo(0.94f)
            scaleAnim.animateTo(1f, tween(260, easing = FastOutSlowInEasing))
        } else {
            scaleAnim.snapTo(1f)
        }
    }

    val ringing = behavior == FinalPhoneBehavior.RING_NORMAL || behavior == FinalPhoneBehavior.RING_WITH_WARNING
    val infiniteTransition = rememberInfiniteTransition(label = "ringBell")
    val bellRotation by infiniteTransition.animateFloat(
        initialValue = if (ringing && animationsEnabled) -9f else 0f,
        targetValue = if (ringing && animationsEnabled) 9f else 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(360, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "bellRotation",
    )

    val (cardBg, iconBg, iconFg, iconVec) = when (behavior) {
        FinalPhoneBehavior.REJECT_CALL -> QuadColors(
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.78f),
            MaterialTheme.colorScheme.error,
            MaterialTheme.colorScheme.onError,
            Icons.Default.Block,
        )

        FinalPhoneBehavior.SILENT_ALLOW -> QuadColors(
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.secondary,
            MaterialTheme.colorScheme.onSecondary,
            Icons.Default.NotificationsOff,
        )

        FinalPhoneBehavior.RING_WITH_WARNING -> QuadColors(
            MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.85f),
            MaterialTheme.colorScheme.tertiary,
            MaterialTheme.colorScheme.onTertiary,
            Icons.Default.NotificationsActive,
        )

        FinalPhoneBehavior.RING_NORMAL -> QuadColors(
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.78f),
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.onPrimary,
            Icons.Default.PhoneInTalk,
        )
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(220)) + expandVertically(tween(240)),
        exit = fadeOut(tween(150)),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    scaleX = scaleAnim.value
                    scaleY = scaleAnim.value
                },
            shape = RoundedCornerShape(22.dp),
            color = cardBg,
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Surface(
                        modifier = Modifier
                            .size(38.dp)
                            .graphicsLayer {
                                rotationZ = if (ringing && animationsEnabled) bellRotation else 0f
                            },
                        shape = CircleShape,
                        color = iconBg,
                        contentColor = iconFg,
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = iconVec,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                }

                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodyMedium,
                )

                if (overlayHint != null) {
                    Text(
                        text = overlayHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                ) {
                    Text(
                        text = tip,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }
        }
    }
}

private data class QuadColors(
    val cardBg: androidx.compose.ui.graphics.Color,
    val iconBg: androidx.compose.ui.graphics.Color,
    val iconFg: androidx.compose.ui.graphics.Color,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
)

private fun resolveOverlayHintRes(
    simulation: InterceptSimulationResult,
    sandbox: InterceptSandboxState,
    profile: SimulatedCallProfile,
    localLocationReady: Boolean,
): Int {
    if (simulation.finalBehavior == FinalPhoneBehavior.REJECT_CALL) {
        return R.string.guide_overlay_hint_rejected
    }
    val gate2Status = simulation.steps.getOrNull(1)?.status
    if (!sandbox.onlineQueryEnabled) {
        return if (localLocationReady) R.string.guide_overlay_hint_local_db_show
        else R.string.guide_overlay_hint_offline_disabled
    }
    if (gate2Status == GateStepStatus.SKIPPED) {
        return if (localLocationReady) R.string.guide_overlay_hint_local_db_show
        else R.string.guide_overlay_hint_local_short_circuit
    }
    if (!profile.networkReachable && profile.offlineMastHit) {
        return if (localLocationReady) R.string.guide_overlay_hint_local_db_show
        else R.string.guide_overlay_hint_offline_fallback
    }
    return R.string.guide_overlay_hint_will_show
}

private fun FinalPhoneBehavior.outcomeDescRes(): Int = when (this) {
    FinalPhoneBehavior.RING_NORMAL -> R.string.guide_outcome_desc_ring
    FinalPhoneBehavior.RING_WITH_WARNING -> R.string.guide_outcome_desc_warn
    FinalPhoneBehavior.SILENT_ALLOW -> R.string.guide_outcome_desc_silent
    FinalPhoneBehavior.REJECT_CALL -> R.string.guide_outcome_desc_reject
}

private fun CallHandlingStrategy.shortLabelRes(): Int = when (this) {
    CallHandlingStrategy.NOTIFY -> R.string.guide_seg_strategy_notify
    CallHandlingStrategy.SILENCE -> R.string.guide_seg_strategy_silence
    CallHandlingStrategy.BLOCK -> R.string.guide_seg_strategy_block
}

private fun RepeatCallStrategy.shortLabelRes(): Int = when (this) {
    RepeatCallStrategy.UNCHANGED -> R.string.guide_seg_repeat_unchanged
    RepeatCallStrategy.SILENCE -> R.string.guide_seg_repeat_silence
    RepeatCallStrategy.ALLOW -> R.string.guide_seg_repeat_allow
}
