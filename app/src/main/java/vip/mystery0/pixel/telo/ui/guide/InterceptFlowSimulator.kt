package vip.mystery0.pixel.telo.ui.guide

import android.content.Context
import androidx.annotation.StringRes
import vip.mystery0.pixel.telo.R
import vip.mystery0.pixel.telo.data.PhoneNumberRuleMatcher
import vip.mystery0.pixel.telo.data.entity.BlockedCall
import vip.mystery0.pixel.telo.data.entity.ResultType
import vip.mystery0.pixel.telo.data.entity.isNetworkFailure
import vip.mystery0.pixel.telo.data.model.CommunityDecision
import vip.mystery0.pixel.telo.data.model.CommunityStatus
import vip.mystery0.pixel.telo.data.model.parseCommunityDecision
import vip.mystery0.pixel.telo.data.model.parseCommunityStatus
import vip.mystery0.pixel.telo.data.preferences.CallHandlingStrategy
import vip.mystery0.pixel.telo.viewmodel.RepeatCallStrategy

/** 预设典型来电演示剧本。 */
enum class InterceptDemoPreset(
    @param:StringRes val titleRes: Int,
    @param:StringRes val descRes: Int,
) {
    SPAM_TELEMARKETING(R.string.guide_preset_spam_title, R.string.guide_preset_spam_desc),
    REPEAT_CALL_VS_FORCE(R.string.guide_preset_repeat_title, R.string.guide_preset_repeat_desc),
    COMMUNITY_FALSE_POSITIVE(R.string.guide_preset_community_title, R.string.guide_preset_community_desc),
    RULE_PRIORITY_CONFLICT(R.string.guide_preset_priority_title, R.string.guide_preset_priority_desc),
    STRANGER_SHORT_CIRCUIT(R.string.guide_preset_stranger_title, R.string.guide_preset_stranger_desc),
    OFFLINE_FALLBACK(R.string.guide_preset_offline_title, R.string.guide_preset_offline_desc),
}

/** 单次模拟输入画像；完全在内存中运算，不访问真实通讯录、数据库或网络。 */
data class SimulatedCallProfile(
    val displayNumber: String,
    val tagLabel: String = "",
    val inContacts: Boolean = false,
    val inNumberWhitelist: Boolean = false,
    val inNumberBlacklist: Boolean = false,
    val forceBlock: Boolean = false,
    val isExplicitInternational: Boolean = false,
    val isRepeatCall: Boolean = false,
    val networkReachable: Boolean = true,
    val inLocationWhitelist: Boolean = false,
    val inLocationBlacklist: Boolean = false,
    val inTagBlacklist: Boolean = false,
    val inTagWhitelist: Boolean = false,
    val isHubIdentity: Boolean = false,
    val providerIsSpam: Boolean = false,
    val offlineMastHit: Boolean = false,
    val offlineIsHubIdentity: Boolean = false,
    val communitySpamActive: Boolean = false,
    val communityNormalActive: Boolean = false,
)

/** 从真实来电历史记录构造的回放种子。 */
data class InterceptReplaySeed(
    val callId: Long,
    val profile: SimulatedCallProfile,
    val recordedOnlineEnabled: Boolean,
    val recordedTrustNormal: Boolean?,
    val recordedBlockSpam: Boolean?,
    val recordedHandlingOverride: CallHandlingStrategy?,
) {
    companion object {
        fun from(
            context: Context,
            call: BlockedCall,
            hasContact: Boolean,
            inNumberWhitelist: Boolean,
            inNumberBlacklist: Boolean,
            forceBlock: Boolean,
            inTagWhitelist: Boolean,
            inTagBlacklist: Boolean,
        ): InterceptReplaySeed {
            val isIntl = PhoneNumberRuleMatcher.isExplicitInternational(call.phoneNumber)
            val isHub = call.querySource == "pixel_text_hub"
            val commSpam = parseCommunityStatus(call.communityStatus) == CommunityStatus.ACTIVE
            val commDecision = parseCommunityDecision(call.communityDecision)
            val commNormal = parseCommunityStatus(call.communityNormalStatus) == CommunityStatus.ACTIVE ||
                commDecision == CommunityDecision.ALLOW_BY_NORMAL
            val networkFailed = call.offlineFallbackApplied || call.resultType.isNetworkFailure()
            val wasPureOffline = call.queryBackendId == null && !networkFailed &&
                call.resultType != ResultType.WHITE_LIST &&
                call.resultType != ResultType.BLACK_LIST &&
                !hasContact && !isIntl

            val rawSpam = call.providerIsSpam || (
                !isHub && !call.communityBlockApplied && (
                    call.resultType == ResultType.INTERCEPT ||
                        call.resultType == ResultType.PASS_BUT_NOTIFY ||
                        call.resultType == ResultType.PASS_SILENT
                    )
                )
            val fallbackLabel = call.label?.takeIf(String::isNotBlank)
                ?: context.getString(R.string.call_label_spam_default)

            val whiteHit = call.resultType == ResultType.WHITE_LIST
            val blackHit = call.resultType == ResultType.BLACK_LIST
            val effectiveNumWhite = whiteHit && (inNumberWhitelist || !inTagWhitelist)
            val effectiveTagWhite = whiteHit && !effectiveNumWhite && inTagWhitelist
            val effectiveLocWhite = whiteHit && !effectiveNumWhite && !effectiveTagWhite

            val effectiveNumBlack = blackHit && (inNumberBlacklist || !inTagBlacklist)
            val effectiveTagBlack = blackHit && !effectiveNumBlack && inTagBlacklist
            val effectiveLocBlack = blackHit && !effectiveNumBlack && !effectiveTagBlack

            val handlingOverride = when (call.resultType) {
                ResultType.INTERCEPT, ResultType.BLACK_LIST -> CallHandlingStrategy.BLOCK
                ResultType.PASS_SILENT -> CallHandlingStrategy.SILENCE
                ResultType.PASS_BUT_NOTIFY -> if (rawSpam || commSpam || blackHit) CallHandlingStrategy.NOTIFY else null
                else -> null
            }

            return InterceptReplaySeed(
                callId = call.id,
                profile = SimulatedCallProfile(
                    displayNumber = call.phoneNumber,
                    tagLabel = if (rawSpam || isHub || !call.label.isNullOrBlank()) fallbackLabel else "",
                    inContacts = hasContact,
                    inNumberWhitelist = effectiveNumWhite,
                    inNumberBlacklist = effectiveNumBlack,
                    forceBlock = forceBlock && blackHit,
                    isExplicitInternational = isIntl,
                    isRepeatCall = false,
                    networkReachable = !networkFailed,
                    inLocationWhitelist = effectiveLocWhite,
                    inLocationBlacklist = effectiveLocBlack,
                    inTagBlacklist = effectiveTagBlack,
                    inTagWhitelist = effectiveTagWhite,
                    isHubIdentity = isHub && !call.offlineFallbackApplied,
                    providerIsSpam = rawSpam,
                    offlineMastHit = (call.offlineFallbackApplied || wasPureOffline) && (rawSpam || isHub),
                    offlineIsHubIdentity = isHub && (call.offlineFallbackApplied || wasPureOffline),
                    communitySpamActive = commSpam,
                    communityNormalActive = commNormal,
                ),
                recordedOnlineEnabled = !wasPureOffline,
                recordedTrustNormal = when (commDecision) {
                    CommunityDecision.ALLOW_BY_NORMAL -> true
                    else -> if (commNormal && rawSpam) false else null
                },
                recordedBlockSpam = if (call.communityBlockApplied || commDecision == CommunityDecision.BLOCK_BY_SPAM) {
                    true
                } else if (commSpam && !rawSpam) {
                    false
                } else {
                    null
                },
                recordedHandlingOverride = handlingOverride,
            )
        }
    }
}

/** 沙盒内可随手拨动的开关快照。 */
data class InterceptSandboxState(
    val onlineQueryEnabled: Boolean,
    val officialBackend: Boolean,
    val strangerModeEnabled: Boolean,
    val strangerAllowLocationWhitelist: Boolean = false,
    val normalStrategy: CallHandlingStrategy,
    val repeatStrategy: RepeatCallStrategy,
    val strangerFirstStrategy: CallHandlingStrategy,
    val strangerRepeatStrategy: CallHandlingStrategy,
    val blockCommunitySpam: Boolean,
    val trustCommunityNormal: Boolean,
    val scenarioForceBlock: Boolean = false,
    val scenarioNumberWhitelist: Boolean = true,
) {
    /** 比较全局设置项是否与真实保存的用户偏好存在差异。 */
    fun differsFromReal(real: InterceptSandboxState): Boolean {
        return onlineQueryEnabled != real.onlineQueryEnabled ||
            strangerModeEnabled != real.strangerModeEnabled ||
            strangerAllowLocationWhitelist != real.strangerAllowLocationWhitelist ||
            normalStrategy != real.normalStrategy ||
            repeatStrategy != real.repeatStrategy ||
            strangerFirstStrategy != real.strangerFirstStrategy ||
            strangerRepeatStrategy != real.strangerRepeatStrategy ||
            blockCommunitySpam != real.blockCommunitySpam ||
            trustCommunityNormal != real.trustCommunityNormal
    }
}

enum class GateStepStatus {
    /** 本关未命中决断条件，继续流向下一关。 */
    PASSED_NEXT,

    /** 本关直接做出放行决断，后续关卡全部短路跳过。 */
    DECIDED_ALLOW,

    /** 本关判定应进入拦截处置流程（跳至第 4 关或进入第 4 关）。 */
    DECIDED_INTERCEPT,

    /** 第 4 关得出最终响铃/静音/拒接动作。 */
    DECIDED_FINAL,

    /** 前序关卡已得出结论，本关被短路跳过。 */
    SKIPPED,
}

enum class SubCheckState {
    CHECKED_PASS,
    MATCHED_ALLOW,
    MATCHED_BLOCK,
    SKIPPED,
}

data class GateSubCheck(
    @param:StringRes val labelRes: Int,
    val state: SubCheckState,
)

data class GateStepEvaluation(
    val index: Int,
    @param:StringRes val titleRes: Int,
    @param:StringRes val badgeRes: Int,
    val detailText: String,
    val status: GateStepStatus,
    val subChecks: List<GateSubCheck>,
)

enum class FinalPhoneBehavior {
    RING_NORMAL,
    RING_WITH_WARNING,
    SILENT_ALLOW,
    REJECT_CALL,
}

data class InterceptSimulationResult(
    val steps: List<GateStepEvaluation>,
    val finalBehavior: FinalPhoneBehavior,
    @param:StringRes val outcomeTitleRes: Int,
    val outcomeSummary: String,
    @param:StringRes val tipRes: Int,
    /** 决定性关卡索引（0..3），用于高亮与自动聚焦。 */
    val decisiveGateIndex: Int,
)

object InterceptFlowSimulator {

    fun presetProfile(context: Context, preset: InterceptDemoPreset): SimulatedCallProfile {
        val defaultSpamTag = context.getString(R.string.call_label_spam_default)
        return when (preset) {
            InterceptDemoPreset.SPAM_TELEMARKETING -> SimulatedCallProfile(
                displayNumber = "021-6000-8888",
                tagLabel = "广告推销",
                providerIsSpam = true,
                offlineMastHit = true,
            )

            InterceptDemoPreset.REPEAT_CALL_VS_FORCE -> SimulatedCallProfile(
                displayNumber = "170-0000-1234",
                tagLabel = defaultSpamTag,
                inNumberBlacklist = true,
                isRepeatCall = true,
                providerIsSpam = true,
                offlineMastHit = true,
            )

            InterceptDemoPreset.COMMUNITY_FALSE_POSITIVE -> SimulatedCallProfile(
                displayNumber = "0755-8888-6666",
                tagLabel = "快递服务",
                providerIsSpam = true,
                offlineMastHit = true,
                communityNormalActive = true,
            )

            InterceptDemoPreset.RULE_PRIORITY_CONFLICT -> SimulatedCallProfile(
                displayNumber = "0571-8899-0000",
                tagLabel = "推销电话",
                inNumberWhitelist = true,
                inLocationBlacklist = true,
                inTagBlacklist = true,
                providerIsSpam = true,
                offlineMastHit = true,
            )

            InterceptDemoPreset.STRANGER_SHORT_CIRCUIT -> SimulatedCallProfile(
                displayNumber = "139-0013-9000",
                tagLabel = "",
                inLocationWhitelist = true,
                providerIsSpam = false,
                offlineMastHit = false,
            )

            InterceptDemoPreset.OFFLINE_FALLBACK -> SimulatedCallProfile(
                displayNumber = "010-5000-9999",
                tagLabel = "房产中介",
                networkReachable = false,
                providerIsSpam = true,
                offlineMastHit = true,
            )
        }
    }

    /**
     * 按与 [vip.mystery0.pixel.telo.data.repository.SpamNumberRepository] 及
     * [vip.mystery0.pixel.telo.service.TeloCallScreeningService] 完全一致的优先级计算 4 关流转路径。
     */
    fun evaluate(
        context: Context,
        profile: SimulatedCallProfile,
        sandbox: InterceptSandboxState,
        activePreset: InterceptDemoPreset?,
    ): InterceptSimulationResult {
        val effectiveNumWhite = if (activePreset == InterceptDemoPreset.RULE_PRIORITY_CONFLICT) {
            sandbox.scenarioNumberWhitelist
        } else {
            profile.inNumberWhitelist
        }
        val effectiveForceBlock = if (activePreset == InterceptDemoPreset.REPEAT_CALL_VS_FORCE) {
            sandbox.scenarioForceBlock
        } else {
            profile.forceBlock
        }
        val tagDisplay = profile.tagLabel.ifBlank { context.getString(R.string.call_label_spam_default) }
        val skippedDetail = context.getString(R.string.guide_detail_skipped)

        // ========== 第 1 关：本机前置门禁 ==========
        if (profile.inContacts) {
            val g1 = GateStepEvaluation(
                index = 0,
                titleRes = R.string.guide_gate1_title,
                badgeRes = R.string.guide_badge_allow,
                detailText = context.getString(R.string.guide_g1_contacts_hit),
                status = GateStepStatus.DECIDED_ALLOW,
                subChecks = listOf(
                    GateSubCheck(R.string.guide_sub_contacts, SubCheckState.MATCHED_ALLOW),
                    GateSubCheck(R.string.guide_sub_num_white, SubCheckState.SKIPPED),
                    GateSubCheck(R.string.guide_sub_num_black, SubCheckState.SKIPPED),
                    GateSubCheck(R.string.guide_sub_intl, SubCheckState.SKIPPED),
                    GateSubCheck(R.string.guide_sub_stranger, SubCheckState.SKIPPED),
                ),
            )
            return finishEarlyAllow(
                g1 = g1,
                skippedDetail = skippedDetail,
                summary = context.getString(R.string.guide_g1_contacts_hit),
            )
        }

        if (effectiveNumWhite) {
            val g1 = GateStepEvaluation(
                index = 0,
                titleRes = R.string.guide_gate1_title,
                badgeRes = R.string.guide_badge_allow,
                detailText = context.getString(R.string.guide_g1_num_white_hit),
                status = GateStepStatus.DECIDED_ALLOW,
                subChecks = listOf(
                    GateSubCheck(R.string.guide_sub_contacts, SubCheckState.CHECKED_PASS),
                    GateSubCheck(R.string.guide_sub_num_white, SubCheckState.MATCHED_ALLOW),
                    GateSubCheck(R.string.guide_sub_num_black, SubCheckState.SKIPPED),
                    GateSubCheck(R.string.guide_sub_intl, SubCheckState.SKIPPED),
                    GateSubCheck(R.string.guide_sub_stranger, SubCheckState.SKIPPED),
                ),
            )
            return finishEarlyAllow(
                g1 = g1,
                skippedDetail = skippedDetail,
                summary = context.getString(R.string.guide_g1_num_white_hit),
            )
        }

        if (profile.inNumberBlacklist) {
            val g1 = GateStepEvaluation(
                index = 0,
                titleRes = R.string.guide_gate1_title,
                badgeRes = R.string.guide_badge_intercept,
                detailText = context.getString(R.string.guide_g1_num_black_hit),
                status = GateStepStatus.DECIDED_INTERCEPT,
                subChecks = listOf(
                    GateSubCheck(R.string.guide_sub_contacts, SubCheckState.CHECKED_PASS),
                    GateSubCheck(R.string.guide_sub_num_white, SubCheckState.CHECKED_PASS),
                    GateSubCheck(R.string.guide_sub_num_black, SubCheckState.MATCHED_BLOCK),
                    GateSubCheck(R.string.guide_sub_intl, SubCheckState.SKIPPED),
                    GateSubCheck(R.string.guide_sub_stranger, SubCheckState.SKIPPED),
                ),
            )
            val g2 = skippedGate(1, R.string.guide_gate2_title, skippedDetail)
            val g3 = skippedGate(2, R.string.guide_gate3_title, skippedDetail)
            return evaluateGate4(
                context = context,
                g1 = g1,
                g2 = g2,
                g3 = g3,
                sandbox = sandbox,
                isRepeatCall = profile.isRepeatCall,
                forceBlock = effectiveForceBlock,
                triggeredByStrangerMode = false,
            )
        }

        if (profile.isExplicitInternational) {
            val g1 = GateStepEvaluation(
                index = 0,
                titleRes = R.string.guide_gate1_title,
                badgeRes = R.string.guide_badge_allow,
                detailText = context.getString(R.string.guide_g1_intl_hit),
                status = GateStepStatus.DECIDED_ALLOW,
                subChecks = listOf(
                    GateSubCheck(R.string.guide_sub_contacts, SubCheckState.CHECKED_PASS),
                    GateSubCheck(R.string.guide_sub_num_white, SubCheckState.CHECKED_PASS),
                    GateSubCheck(R.string.guide_sub_num_black, SubCheckState.CHECKED_PASS),
                    GateSubCheck(R.string.guide_sub_intl, SubCheckState.MATCHED_ALLOW),
                    GateSubCheck(R.string.guide_sub_stranger, SubCheckState.SKIPPED),
                ),
            )
            return finishEarlyAllow(
                g1 = g1,
                skippedDetail = skippedDetail,
                summary = context.getString(R.string.guide_g1_intl_hit),
            )
        }

        if (sandbox.strangerModeEnabled) {
            if (sandbox.strangerAllowLocationWhitelist && profile.inLocationWhitelist) {
                val g1 = GateStepEvaluation(
                    index = 0,
                    titleRes = R.string.guide_gate1_title,
                    badgeRes = R.string.guide_badge_allow,
                    detailText = context.getString(R.string.guide_g1_stranger_loc_white_hit),
                    status = GateStepStatus.DECIDED_ALLOW,
                    subChecks = listOf(
                        GateSubCheck(R.string.guide_sub_contacts, SubCheckState.CHECKED_PASS),
                        GateSubCheck(R.string.guide_sub_num_white, SubCheckState.CHECKED_PASS),
                        GateSubCheck(R.string.guide_sub_num_black, SubCheckState.CHECKED_PASS),
                        GateSubCheck(R.string.guide_sub_intl, SubCheckState.CHECKED_PASS),
                        GateSubCheck(R.string.guide_sub_loc_white, SubCheckState.MATCHED_ALLOW),
                        GateSubCheck(R.string.guide_sub_stranger, SubCheckState.SKIPPED),
                    ),
                )
                return finishEarlyAllow(
                    g1 = g1,
                    skippedDetail = skippedDetail,
                    summary = context.getString(R.string.guide_g1_stranger_loc_white_hit),
                )
            }
            val g1SubChecks = buildList {
                add(GateSubCheck(R.string.guide_sub_contacts, SubCheckState.CHECKED_PASS))
                add(GateSubCheck(R.string.guide_sub_num_white, SubCheckState.CHECKED_PASS))
                add(GateSubCheck(R.string.guide_sub_num_black, SubCheckState.CHECKED_PASS))
                add(GateSubCheck(R.string.guide_sub_intl, SubCheckState.CHECKED_PASS))
                if (sandbox.strangerAllowLocationWhitelist) {
                    add(GateSubCheck(R.string.guide_sub_loc_white, SubCheckState.CHECKED_PASS))
                }
                add(GateSubCheck(R.string.guide_sub_stranger, SubCheckState.MATCHED_BLOCK))
            }
            val g1 = GateStepEvaluation(
                index = 0,
                titleRes = R.string.guide_gate1_title,
                badgeRes = R.string.guide_badge_intercept,
                detailText = context.getString(
                    if (sandbox.strangerAllowLocationWhitelist) {
                        R.string.guide_g1_stranger_loc_white_miss
                    } else {
                        R.string.guide_g1_stranger_hit
                    }
                ),
                status = GateStepStatus.DECIDED_INTERCEPT,
                subChecks = g1SubChecks,
            )
            val g2 = skippedGate(1, R.string.guide_gate2_title, skippedDetail)
            val g3 = skippedGate(2, R.string.guide_gate3_title, skippedDetail)
            return evaluateGate4(
                context = context,
                g1 = g1,
                g2 = g2,
                g3 = g3,
                sandbox = sandbox,
                isRepeatCall = profile.isRepeatCall,
                forceBlock = false,
                triggeredByStrangerMode = true,
            )
        }

        val g1Pass = GateStepEvaluation(
            index = 0,
            titleRes = R.string.guide_gate1_title,
            badgeRes = R.string.guide_badge_passed_next,
            detailText = context.getString(R.string.guide_g1_pass),
            status = GateStepStatus.PASSED_NEXT,
            subChecks = listOf(
                GateSubCheck(R.string.guide_sub_contacts, SubCheckState.CHECKED_PASS),
                GateSubCheck(R.string.guide_sub_num_white, SubCheckState.CHECKED_PASS),
                GateSubCheck(R.string.guide_sub_num_black, SubCheckState.CHECKED_PASS),
                GateSubCheck(R.string.guide_sub_intl, SubCheckState.CHECKED_PASS),
                GateSubCheck(R.string.guide_sub_stranger, SubCheckState.CHECKED_PASS),
            ),
        )

        // ========== 第 2 关：号码身份查询 ==========
        val usedOfflinePath: Boolean
        val g2: GateStepEvaluation

        if (!sandbox.onlineQueryEnabled) {
            if (!profile.offlineMastHit) {
                val g2Miss = GateStepEvaluation(
                    index = 1,
                    titleRes = R.string.guide_gate2_title,
                    badgeRes = R.string.guide_badge_allow,
                    detailText = context.getString(R.string.guide_g2_offline_only_miss),
                    status = GateStepStatus.DECIDED_ALLOW,
                    subChecks = listOf(
                        GateSubCheck(R.string.guide_sub_online, SubCheckState.SKIPPED),
                        GateSubCheck(R.string.guide_sub_mast_db, SubCheckState.MATCHED_ALLOW),
                    ),
                )
                return InterceptSimulationResult(
                    steps = listOf(
                        g1Pass,
                        g2Miss,
                        skippedGate(2, R.string.guide_gate3_title, skippedDetail),
                        skippedGate(3, R.string.guide_gate4_title, skippedDetail),
                    ),
                    finalBehavior = FinalPhoneBehavior.RING_NORMAL,
                    outcomeTitleRes = R.string.guide_outcome_title_ring,
                    outcomeSummary = g2Miss.detailText,
                    tipRes = R.string.guide_outcome_tip_general,
                    decisiveGateIndex = 1,
                )
            }
            usedOfflinePath = true
            g2 = GateStepEvaluation(
                index = 1,
                titleRes = R.string.guide_gate2_title,
                badgeRes = R.string.guide_badge_lookup_offline,
                detailText = context.getString(R.string.guide_g2_offline_only_hit, tagDisplay),
                status = GateStepStatus.PASSED_NEXT,
                subChecks = listOf(
                    GateSubCheck(R.string.guide_sub_online, SubCheckState.SKIPPED),
                    GateSubCheck(R.string.guide_sub_mast_db, SubCheckState.MATCHED_BLOCK),
                ),
            )
        } else if (profile.networkReachable) {
            usedOfflinePath = false
            g2 = GateStepEvaluation(
                index = 1,
                titleRes = R.string.guide_gate2_title,
                badgeRes = R.string.guide_badge_lookup_online,
                detailText = context.getString(R.string.guide_g2_online_ok),
                status = GateStepStatus.PASSED_NEXT,
                subChecks = listOf(
                    GateSubCheck(R.string.guide_sub_online, SubCheckState.CHECKED_PASS),
                    GateSubCheck(R.string.guide_sub_mast_db, SubCheckState.CHECKED_PASS),
                ),
            )
        } else if (profile.offlineMastHit) {
            usedOfflinePath = true
            g2 = GateStepEvaluation(
                index = 1,
                titleRes = R.string.guide_gate2_title,
                badgeRes = R.string.guide_badge_lookup_fallback,
                detailText = context.getString(R.string.guide_g2_fallback_hit, tagDisplay),
                status = GateStepStatus.PASSED_NEXT,
                subChecks = listOf(
                    GateSubCheck(R.string.guide_sub_online, SubCheckState.SKIPPED),
                    GateSubCheck(R.string.guide_sub_mast_db, SubCheckState.MATCHED_BLOCK),
                ),
            )
        } else {
            val g2FailOpen = GateStepEvaluation(
                index = 1,
                titleRes = R.string.guide_gate2_title,
                badgeRes = R.string.guide_badge_allow,
                detailText = context.getString(R.string.guide_g2_fail_open),
                status = GateStepStatus.DECIDED_ALLOW,
                subChecks = listOf(
                    GateSubCheck(R.string.guide_sub_online, SubCheckState.SKIPPED),
                    GateSubCheck(R.string.guide_sub_mast_db, SubCheckState.CHECKED_PASS),
                ),
            )
            return InterceptSimulationResult(
                steps = listOf(
                    g1Pass,
                    g2FailOpen,
                    skippedGate(2, R.string.guide_gate3_title, skippedDetail),
                    skippedGate(3, R.string.guide_gate4_title, skippedDetail),
                ),
                finalBehavior = FinalPhoneBehavior.RING_NORMAL,
                outcomeTitleRes = R.string.guide_outcome_title_ring,
                outcomeSummary = g2FailOpen.detailText,
                tipRes = R.string.guide_outcome_tip_general,
                decisiveGateIndex = 1,
            )
        }

        // ========== 第 3 关：归属地、标签与社区裁决 ==========
        if (usedOfflinePath) {
            if (profile.inTagBlacklist) {
                val g3 = GateStepEvaluation(
                    index = 2,
                    titleRes = R.string.guide_gate3_title,
                    badgeRes = R.string.guide_badge_intercept,
                    detailText = context.getString(R.string.guide_g3_tag_black, tagDisplay),
                    status = GateStepStatus.DECIDED_INTERCEPT,
                    subChecks = listOf(
                        GateSubCheck(R.string.guide_sub_tag_rule, SubCheckState.MATCHED_BLOCK),
                        GateSubCheck(R.string.guide_sub_hub_id, SubCheckState.SKIPPED),
                    ),
                )
                return evaluateGate4(
                    context = context,
                    g1 = g1Pass,
                    g2 = g2,
                    g3 = g3,
                    sandbox = sandbox,
                    isRepeatCall = profile.isRepeatCall,
                    forceBlock = effectiveForceBlock,
                    triggeredByStrangerMode = false,
                )
            }
            if (profile.inTagWhitelist) {
                val g3 = GateStepEvaluation(
                    index = 2,
                    titleRes = R.string.guide_gate3_title,
                    badgeRes = R.string.guide_badge_allow,
                    detailText = context.getString(R.string.guide_g3_tag_white, tagDisplay),
                    status = GateStepStatus.DECIDED_ALLOW,
                    subChecks = listOf(
                        GateSubCheck(R.string.guide_sub_tag_rule, SubCheckState.MATCHED_ALLOW),
                        GateSubCheck(R.string.guide_sub_hub_id, SubCheckState.SKIPPED),
                    ),
                )
                return finishGate3Allow(g1Pass, g2, g3, skippedDetail)
            }
            if (profile.offlineIsHubIdentity) {
                val g3 = GateStepEvaluation(
                    index = 2,
                    titleRes = R.string.guide_gate3_title,
                    badgeRes = R.string.guide_badge_allow,
                    detailText = context.getString(R.string.guide_g3_hub_identity, tagDisplay),
                    status = GateStepStatus.DECIDED_ALLOW,
                    subChecks = listOf(
                        GateSubCheck(R.string.guide_sub_tag_rule, SubCheckState.CHECKED_PASS),
                        GateSubCheck(R.string.guide_sub_hub_id, SubCheckState.MATCHED_ALLOW),
                    ),
                )
                return finishGate3Allow(g1Pass, g2, g3, skippedDetail)
            }
            val g3Spam = GateStepEvaluation(
                index = 2,
                titleRes = R.string.guide_gate3_title,
                badgeRes = R.string.guide_badge_intercept,
                detailText = context.getString(R.string.guide_g3_spam_hit, tagDisplay),
                status = GateStepStatus.DECIDED_INTERCEPT,
                subChecks = listOf(
                    GateSubCheck(R.string.guide_sub_tag_rule, SubCheckState.CHECKED_PASS),
                    GateSubCheck(R.string.guide_sub_hub_id, SubCheckState.CHECKED_PASS),
                    GateSubCheck(R.string.guide_sub_mast_db, SubCheckState.MATCHED_BLOCK),
                ),
            )
            return evaluateGate4(
                context = context,
                g1 = g1Pass,
                g2 = g2,
                g3 = g3Spam,
                sandbox = sandbox,
                isRepeatCall = profile.isRepeatCall,
                forceBlock = false,
                triggeredByStrangerMode = false,
            )
        }

        // 在线路径第 3 关
        if (profile.inLocationWhitelist) {
            val g3 = GateStepEvaluation(
                index = 2,
                titleRes = R.string.guide_gate3_title,
                badgeRes = R.string.guide_badge_allow,
                detailText = context.getString(R.string.guide_g3_loc_white),
                status = GateStepStatus.DECIDED_ALLOW,
                subChecks = listOf(
                    GateSubCheck(R.string.guide_sub_loc_rule, SubCheckState.MATCHED_ALLOW),
                    GateSubCheck(R.string.guide_sub_tag_rule, SubCheckState.SKIPPED),
                    GateSubCheck(R.string.guide_sub_community, SubCheckState.SKIPPED),
                ),
            )
            return finishGate3Allow(g1Pass, g2, g3, skippedDetail)
        }

        if (profile.inLocationBlacklist) {
            val g3 = GateStepEvaluation(
                index = 2,
                titleRes = R.string.guide_gate3_title,
                badgeRes = R.string.guide_badge_intercept,
                detailText = context.getString(R.string.guide_g3_loc_black),
                status = GateStepStatus.DECIDED_INTERCEPT,
                subChecks = listOf(
                    GateSubCheck(R.string.guide_sub_loc_rule, SubCheckState.MATCHED_BLOCK),
                    GateSubCheck(R.string.guide_sub_tag_rule, SubCheckState.SKIPPED),
                    GateSubCheck(R.string.guide_sub_community, SubCheckState.SKIPPED),
                ),
            )
            return evaluateGate4(
                context = context,
                g1 = g1Pass,
                g2 = g2,
                g3 = g3,
                sandbox = sandbox,
                isRepeatCall = profile.isRepeatCall,
                forceBlock = effectiveForceBlock,
                triggeredByStrangerMode = false,
            )
        }

        if (profile.inTagBlacklist) {
            val g3 = GateStepEvaluation(
                index = 2,
                titleRes = R.string.guide_gate3_title,
                badgeRes = R.string.guide_badge_intercept,
                detailText = context.getString(R.string.guide_g3_tag_black, tagDisplay),
                status = GateStepStatus.DECIDED_INTERCEPT,
                subChecks = listOf(
                    GateSubCheck(R.string.guide_sub_loc_rule, SubCheckState.CHECKED_PASS),
                    GateSubCheck(R.string.guide_sub_tag_rule, SubCheckState.MATCHED_BLOCK),
                    GateSubCheck(R.string.guide_sub_community, SubCheckState.SKIPPED),
                ),
            )
            return evaluateGate4(
                context = context,
                g1 = g1Pass,
                g2 = g2,
                g3 = g3,
                sandbox = sandbox,
                isRepeatCall = profile.isRepeatCall,
                forceBlock = effectiveForceBlock,
                triggeredByStrangerMode = false,
            )
        }

        if (profile.isHubIdentity) {
            val g3 = GateStepEvaluation(
                index = 2,
                titleRes = R.string.guide_gate3_title,
                badgeRes = R.string.guide_badge_allow,
                detailText = context.getString(R.string.guide_g3_hub_identity, tagDisplay),
                status = GateStepStatus.DECIDED_ALLOW,
                subChecks = listOf(
                    GateSubCheck(R.string.guide_sub_loc_rule, SubCheckState.CHECKED_PASS),
                    GateSubCheck(R.string.guide_sub_tag_rule, SubCheckState.CHECKED_PASS),
                    GateSubCheck(R.string.guide_sub_hub_id, SubCheckState.MATCHED_ALLOW),
                ),
            )
            return finishGate3Allow(g1Pass, g2, g3, skippedDetail)
        }

        val communityAllowed = profile.providerIsSpam &&
            sandbox.officialBackend &&
            profile.communityNormalActive &&
            sandbox.trustCommunityNormal
        val communityBlocked = !profile.providerIsSpam &&
            sandbox.officialBackend &&
            profile.communitySpamActive &&
            sandbox.blockCommunitySpam

        if ((profile.providerIsSpam || communityBlocked) && profile.inTagWhitelist) {
            val g3 = GateStepEvaluation(
                index = 2,
                titleRes = R.string.guide_gate3_title,
                badgeRes = R.string.guide_badge_allow,
                detailText = context.getString(R.string.guide_g3_tag_white, tagDisplay),
                status = GateStepStatus.DECIDED_ALLOW,
                subChecks = listOf(
                    GateSubCheck(R.string.guide_sub_loc_rule, SubCheckState.CHECKED_PASS),
                    GateSubCheck(R.string.guide_sub_tag_rule, SubCheckState.MATCHED_ALLOW),
                    GateSubCheck(R.string.guide_sub_community, SubCheckState.SKIPPED),
                ),
            )
            return finishGate3Allow(g1Pass, g2, g3, skippedDetail)
        }

        if (communityAllowed) {
            val g3 = GateStepEvaluation(
                index = 2,
                titleRes = R.string.guide_gate3_title,
                badgeRes = R.string.guide_badge_allow,
                detailText = context.getString(R.string.guide_g3_comm_normal_allow, tagDisplay),
                status = GateStepStatus.DECIDED_ALLOW,
                subChecks = listOf(
                    GateSubCheck(R.string.guide_sub_loc_rule, SubCheckState.CHECKED_PASS),
                    GateSubCheck(R.string.guide_sub_tag_rule, SubCheckState.CHECKED_PASS),
                    GateSubCheck(R.string.guide_sub_community, SubCheckState.MATCHED_ALLOW),
                ),
            )
            return finishGate3Allow(
                g1 = g1Pass,
                g2 = g2,
                g3 = g3,
                skippedDetail = skippedDetail,
                tipRes = R.string.guide_outcome_tip_comm_normal_why,
            )
        }

        if (profile.providerIsSpam) {
            val detail = if (sandbox.officialBackend && profile.communityNormalActive && !sandbox.trustCommunityNormal) {
                context.getString(R.string.guide_g3_spam_comm_normal_off, tagDisplay)
            } else {
                context.getString(R.string.guide_g3_spam_hit, tagDisplay)
            }
            val g3 = GateStepEvaluation(
                index = 2,
                titleRes = R.string.guide_gate3_title,
                badgeRes = R.string.guide_badge_intercept,
                detailText = detail,
                status = GateStepStatus.DECIDED_INTERCEPT,
                subChecks = listOf(
                    GateSubCheck(R.string.guide_sub_loc_rule, SubCheckState.CHECKED_PASS),
                    GateSubCheck(R.string.guide_sub_tag_rule, SubCheckState.CHECKED_PASS),
                    GateSubCheck(R.string.guide_sub_community, SubCheckState.MATCHED_BLOCK),
                ),
            )
            return evaluateGate4(
                context = context,
                g1 = g1Pass,
                g2 = g2,
                g3 = g3,
                sandbox = sandbox,
                isRepeatCall = profile.isRepeatCall,
                forceBlock = false,
                triggeredByStrangerMode = false,
                extraTipRes = if (sandbox.officialBackend && profile.communityNormalActive) {
                    R.string.guide_outcome_tip_comm_normal_why
                } else {
                    null
                },
            )
        }

        if (communityBlocked) {
            val g3 = GateStepEvaluation(
                index = 2,
                titleRes = R.string.guide_gate3_title,
                badgeRes = R.string.guide_badge_intercept,
                detailText = context.getString(R.string.guide_g3_comm_spam_block),
                status = GateStepStatus.DECIDED_INTERCEPT,
                subChecks = listOf(
                    GateSubCheck(R.string.guide_sub_loc_rule, SubCheckState.CHECKED_PASS),
                    GateSubCheck(R.string.guide_sub_tag_rule, SubCheckState.CHECKED_PASS),
                    GateSubCheck(R.string.guide_sub_community, SubCheckState.MATCHED_BLOCK),
                ),
            )
            return evaluateGate4(
                context = context,
                g1 = g1Pass,
                g2 = g2,
                g3 = g3,
                sandbox = sandbox,
                isRepeatCall = profile.isRepeatCall,
                forceBlock = false,
                triggeredByStrangerMode = false,
            )
        }

        if (sandbox.officialBackend && profile.communitySpamActive) {
            val g3 = GateStepEvaluation(
                index = 2,
                titleRes = R.string.guide_gate3_title,
                badgeRes = R.string.guide_badge_allow,
                detailText = context.getString(R.string.guide_g3_comm_spam_off),
                status = GateStepStatus.DECIDED_ALLOW,
                subChecks = listOf(
                    GateSubCheck(R.string.guide_sub_loc_rule, SubCheckState.CHECKED_PASS),
                    GateSubCheck(R.string.guide_sub_tag_rule, SubCheckState.CHECKED_PASS),
                    GateSubCheck(R.string.guide_sub_community, SubCheckState.MATCHED_ALLOW),
                ),
            )
            return InterceptSimulationResult(
                steps = listOf(
                    g1Pass,
                    g2,
                    g3,
                    skippedGate(3, R.string.guide_gate4_title, skippedDetail),
                ),
                finalBehavior = FinalPhoneBehavior.RING_WITH_WARNING,
                outcomeTitleRes = R.string.guide_outcome_title_warn,
                outcomeSummary = g3.detailText,
                tipRes = R.string.guide_outcome_tip_general,
                decisiveGateIndex = 2,
            )
        }

        val g3Clean = GateStepEvaluation(
            index = 2,
            titleRes = R.string.guide_gate3_title,
            badgeRes = R.string.guide_badge_allow,
            detailText = context.getString(R.string.guide_g3_clean),
            status = GateStepStatus.DECIDED_ALLOW,
            subChecks = listOf(
                GateSubCheck(R.string.guide_sub_loc_rule, SubCheckState.CHECKED_PASS),
                GateSubCheck(R.string.guide_sub_tag_rule, SubCheckState.CHECKED_PASS),
                GateSubCheck(R.string.guide_sub_community, SubCheckState.CHECKED_PASS),
            ),
        )
        return finishGate3Allow(g1Pass, g2, g3Clean, skippedDetail)
    }

    private fun evaluateGate4(
        context: Context,
        g1: GateStepEvaluation,
        g2: GateStepEvaluation,
        g3: GateStepEvaluation,
        sandbox: InterceptSandboxState,
        isRepeatCall: Boolean,
        forceBlock: Boolean,
        triggeredByStrangerMode: Boolean,
        @StringRes extraTipRes: Int? = null,
    ): InterceptSimulationResult {
        if (forceBlock) {
            val detail = context.getString(R.string.guide_g4_force_block)
            val g4 = GateStepEvaluation(
                index = 3,
                titleRes = R.string.guide_gate4_title,
                badgeRes = R.string.guide_badge_final_reject,
                detailText = detail,
                status = GateStepStatus.DECIDED_FINAL,
                subChecks = listOf(
                    GateSubCheck(R.string.guide_sub_force_block, SubCheckState.MATCHED_BLOCK),
                    GateSubCheck(R.string.guide_sub_repeat_window, SubCheckState.SKIPPED),
                    GateSubCheck(R.string.guide_sub_handling, SubCheckState.SKIPPED),
                ),
            )
            return InterceptSimulationResult(
                steps = listOf(g1, g2, g3, g4),
                finalBehavior = FinalPhoneBehavior.REJECT_CALL,
                outcomeTitleRes = R.string.guide_outcome_title_reject,
                outcomeSummary = detail,
                tipRes = R.string.guide_outcome_tip_repeat_why,
                decisiveGateIndex = 3,
            )
        }

        if (triggeredByStrangerMode) {
            val chosen = if (isRepeatCall) sandbox.strangerRepeatStrategy else sandbox.strangerFirstStrategy
            return buildStrategyOutcome(
                context = context,
                g1 = g1,
                g2 = g2,
                g3 = g3,
                strategy = chosen,
                repeatApplied = isRepeatCall,
                extraTipRes = extraTipRes,
            )
        }

        if (isRepeatCall && sandbox.repeatStrategy == RepeatCallStrategy.ALLOW) {
            val detail = context.getString(R.string.guide_g4_repeat_allow)
            val g4 = GateStepEvaluation(
                index = 3,
                titleRes = R.string.guide_gate4_title,
                badgeRes = R.string.guide_badge_final_ring,
                detailText = detail,
                status = GateStepStatus.DECIDED_FINAL,
                subChecks = listOf(
                    GateSubCheck(R.string.guide_sub_force_block, SubCheckState.CHECKED_PASS),
                    GateSubCheck(R.string.guide_sub_repeat_window, SubCheckState.MATCHED_ALLOW),
                    GateSubCheck(R.string.guide_sub_handling, SubCheckState.SKIPPED),
                ),
            )
            return InterceptSimulationResult(
                steps = listOf(g1, g2, g3, g4),
                finalBehavior = FinalPhoneBehavior.RING_NORMAL,
                outcomeTitleRes = R.string.guide_outcome_title_ring,
                outcomeSummary = detail,
                tipRes = R.string.guide_outcome_tip_repeat_why,
                decisiveGateIndex = 3,
            )
        }

        if (isRepeatCall && sandbox.repeatStrategy == RepeatCallStrategy.SILENCE) {
            val detail = context.getString(R.string.guide_g4_repeat_silence)
            val g4 = GateStepEvaluation(
                index = 3,
                titleRes = R.string.guide_gate4_title,
                badgeRes = R.string.guide_badge_final_silent,
                detailText = detail,
                status = GateStepStatus.DECIDED_FINAL,
                subChecks = listOf(
                    GateSubCheck(R.string.guide_sub_force_block, SubCheckState.CHECKED_PASS),
                    GateSubCheck(R.string.guide_sub_repeat_window, SubCheckState.MATCHED_BLOCK),
                    GateSubCheck(R.string.guide_sub_handling, SubCheckState.SKIPPED),
                ),
            )
            return InterceptSimulationResult(
                steps = listOf(g1, g2, g3, g4),
                finalBehavior = FinalPhoneBehavior.SILENT_ALLOW,
                outcomeTitleRes = R.string.guide_outcome_title_silent,
                outcomeSummary = detail,
                tipRes = R.string.guide_outcome_tip_repeat_why,
                decisiveGateIndex = 3,
            )
        }

        return buildStrategyOutcome(
            context = context,
            g1 = g1,
            g2 = g2,
            g3 = g3,
            strategy = sandbox.normalStrategy,
            repeatApplied = false,
            extraTipRes = extraTipRes,
        )
    }

    private fun buildStrategyOutcome(
        context: Context,
        g1: GateStepEvaluation,
        g2: GateStepEvaluation,
        g3: GateStepEvaluation,
        strategy: CallHandlingStrategy,
        repeatApplied: Boolean,
        @StringRes extraTipRes: Int?,
    ): InterceptSimulationResult {
        val repeatState = if (repeatApplied) SubCheckState.MATCHED_BLOCK else SubCheckState.CHECKED_PASS
        return when (strategy) {
            CallHandlingStrategy.BLOCK -> {
                val detail = context.getString(R.string.guide_g4_block)
                val g4 = GateStepEvaluation(
                    index = 3,
                    titleRes = R.string.guide_gate4_title,
                    badgeRes = R.string.guide_badge_final_reject,
                    detailText = detail,
                    status = GateStepStatus.DECIDED_FINAL,
                    subChecks = listOf(
                        GateSubCheck(R.string.guide_sub_force_block, SubCheckState.CHECKED_PASS),
                        GateSubCheck(R.string.guide_sub_repeat_window, repeatState),
                        GateSubCheck(R.string.guide_sub_handling, SubCheckState.MATCHED_BLOCK),
                    ),
                )
                InterceptSimulationResult(
                    steps = listOf(g1, g2, g3, g4),
                    finalBehavior = FinalPhoneBehavior.REJECT_CALL,
                    outcomeTitleRes = R.string.guide_outcome_title_reject,
                    outcomeSummary = detail,
                    tipRes = extraTipRes ?: R.string.guide_outcome_tip_general,
                    decisiveGateIndex = 3,
                )
            }

            CallHandlingStrategy.SILENCE -> {
                val detail = context.getString(R.string.guide_g4_silence)
                val g4 = GateStepEvaluation(
                    index = 3,
                    titleRes = R.string.guide_gate4_title,
                    badgeRes = R.string.guide_badge_final_silent,
                    detailText = detail,
                    status = GateStepStatus.DECIDED_FINAL,
                    subChecks = listOf(
                        GateSubCheck(R.string.guide_sub_force_block, SubCheckState.CHECKED_PASS),
                        GateSubCheck(R.string.guide_sub_repeat_window, repeatState),
                        GateSubCheck(R.string.guide_sub_handling, SubCheckState.MATCHED_BLOCK),
                    ),
                )
                InterceptSimulationResult(
                    steps = listOf(g1, g2, g3, g4),
                    finalBehavior = FinalPhoneBehavior.SILENT_ALLOW,
                    outcomeTitleRes = R.string.guide_outcome_title_silent,
                    outcomeSummary = detail,
                    tipRes = extraTipRes ?: R.string.guide_outcome_tip_general,
                    decisiveGateIndex = 3,
                )
            }

            CallHandlingStrategy.NOTIFY -> {
                val detail = context.getString(R.string.guide_g4_notify)
                val g4 = GateStepEvaluation(
                    index = 3,
                    titleRes = R.string.guide_gate4_title,
                    badgeRes = R.string.guide_badge_final_warn,
                    detailText = detail,
                    status = GateStepStatus.DECIDED_FINAL,
                    subChecks = listOf(
                        GateSubCheck(R.string.guide_sub_force_block, SubCheckState.CHECKED_PASS),
                        GateSubCheck(R.string.guide_sub_repeat_window, repeatState),
                        GateSubCheck(R.string.guide_sub_handling, SubCheckState.MATCHED_ALLOW),
                    ),
                )
                InterceptSimulationResult(
                    steps = listOf(g1, g2, g3, g4),
                    finalBehavior = FinalPhoneBehavior.RING_WITH_WARNING,
                    outcomeTitleRes = R.string.guide_outcome_title_warn,
                    outcomeSummary = detail,
                    tipRes = extraTipRes ?: R.string.guide_outcome_tip_notify_why,
                    decisiveGateIndex = 3,
                )
            }
        }
    }

    private fun finishEarlyAllow(
        g1: GateStepEvaluation,
        skippedDetail: String,
        summary: String,
    ): InterceptSimulationResult = InterceptSimulationResult(
        steps = listOf(
            g1,
            skippedGate(1, R.string.guide_gate2_title, skippedDetail),
            skippedGate(2, R.string.guide_gate3_title, skippedDetail),
            skippedGate(3, R.string.guide_gate4_title, skippedDetail),
        ),
        finalBehavior = FinalPhoneBehavior.RING_NORMAL,
        outcomeTitleRes = R.string.guide_outcome_title_ring,
        outcomeSummary = summary,
        tipRes = R.string.guide_outcome_tip_general,
        decisiveGateIndex = 0,
    )

    private fun finishGate3Allow(
        g1: GateStepEvaluation,
        g2: GateStepEvaluation,
        g3: GateStepEvaluation,
        skippedDetail: String,
        @StringRes tipRes: Int = R.string.guide_outcome_tip_general,
    ): InterceptSimulationResult = InterceptSimulationResult(
        steps = listOf(
            g1,
            g2,
            g3,
            skippedGate(3, R.string.guide_gate4_title, skippedDetail),
        ),
        finalBehavior = FinalPhoneBehavior.RING_NORMAL,
        outcomeTitleRes = R.string.guide_outcome_title_ring,
        outcomeSummary = g3.detailText,
        tipRes = tipRes,
        decisiveGateIndex = 2,
    )

    private fun skippedGate(
        index: Int,
        @StringRes titleRes: Int,
        skippedDetail: String,
    ): GateStepEvaluation = GateStepEvaluation(
        index = index,
        titleRes = titleRes,
        badgeRes = R.string.guide_badge_skipped,
        detailText = skippedDetail,
        status = GateStepStatus.SKIPPED,
        subChecks = emptyList(),
    )
}
