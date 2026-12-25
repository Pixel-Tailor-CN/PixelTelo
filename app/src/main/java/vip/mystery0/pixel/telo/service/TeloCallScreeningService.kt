package vip.mystery0.pixel.telo.service

import vip.mystery0.pixel.telo.data.diagnostics.DiagnosticLogStore as Diagnostics
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.telecom.Call
import android.telecom.CallScreeningService
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import vip.mystery0.pixel.telo.R
import vip.mystery0.pixel.telo.data.entity.ResultType
import vip.mystery0.pixel.telo.data.entity.isQueryFailure
import vip.mystery0.pixel.telo.data.model.CommunityStatus
import vip.mystery0.pixel.telo.data.preferences.CallHandlingPreferences
import vip.mystery0.pixel.telo.data.preferences.CallHandlingStrategy
import vip.mystery0.pixel.telo.data.preferences.LocalNumberLabelPreferences
import vip.mystery0.pixel.telo.data.query.OFFICIAL_BACKEND_ID
import vip.mystery0.pixel.telo.data.repository.BlockedCallRepository
import vip.mystery0.pixel.telo.data.repository.CheckResult
import vip.mystery0.pixel.telo.data.repository.LocalNumberLabelRepository
import vip.mystery0.pixel.telo.data.repository.PhoneLocationRepository
import vip.mystery0.pixel.telo.data.repository.RepeatCallRepository
import vip.mystery0.pixel.telo.data.repository.RepeatCallRepository.PendingRecord
import vip.mystery0.pixel.telo.data.repository.SpamNumberRepository
import vip.mystery0.pixel.telo.receiver.QueryFeedbackNotifier
import vip.mystery0.pixel.telo.viewmodel.LocationOverlayDataSource
import vip.mystery0.pixel.telo.viewmodel.RepeatCallStrategy
import vip.mystery0.pixel.telo.viewmodel.SettingViewModel

class TeloCallScreeningService : CallScreeningService(), KoinComponent {
    companion object {
        private const val TAG = "TeloCallScreeningService"
        private const val SCREENING_RESPONSE_BUDGET_MS = 4_500L
        private const val SCREENING_FALLBACK_BUFFER_MS = 250L
        private const val LOCAL_LABEL_LOOKUP_TIMEOUT_MS = 100L
        private const val REPEAT_LOAD_BUDGET_MS = 200L

        // 系统响应之后的记录和展示不依赖筛查 Service 的存活，避免解绑时取消落库。
        private val postResponseScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    private val blockedCallRepository: BlockedCallRepository by inject()
    private val repeatCallRepository: RepeatCallRepository by inject()
    private val spamNumberRepository: SpamNumberRepository by inject()
    private val localNumberLabelRepository: LocalNumberLabelRepository by inject()
    private val phoneLocationRepository: PhoneLocationRepository by inject()
    private val callHandlingPreferences: CallHandlingPreferences by inject()
    private val localNumberLabelPreferences: LocalNumberLabelPreferences by inject()
    private val prefs: SharedPreferences by inject()
    private val incomingCallOverlay: IncomingCallOverlay by inject()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val queryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // 系统回调、截止回调和最终响应均串行在主线程执行，只允许取得一次响应权。
    private val pendingCalls = linkedSetOf<PendingCall>()

    override fun onScreenCall(callDetails: Call.Details) {
        val startedAt = SystemClock.elapsedRealtime()
        val pending = PendingCall(callDetails, startedAt)
        pendingCalls.add(pending)
        if (pending.hasResponseDeadline) {
            mainHandler.postDelayed(pending.deadlineAction, remainingBudget(pending))
        }

        // 截止回调先注册，再在 IO 线程初始化依赖和查询，首次冷启动也计入系统预算。
        // 框架在去电回调返回后立即解绑；去电识别必须独立于 Service 生命周期。
        val scope = if (pending.hasResponseDeadline) queryScope else postResponseScope
        pending.queryJob = scope.launch {
            try {
                val needsRepeatLoad = pending.phoneNumber != null && pending.hasResponseDeadline &&
                    repeatCallRepository.needsLoad()
                Diagnostics.recordInfo("onScreenCall incoming=${pending.hasResponseDeadline} " +
                    "direction=${callDetails.callDirection} handlePresent=${pending.phoneNumber != null} " +
                    "needsRepeatLoad=$needsRepeatLoad")
                val number = pending.phoneNumber ?: return@launch
                val fallbackDeadline = if (pending.hasResponseDeadline) {
                    pending.deadlineAtElapsedMs - SCREENING_FALLBACK_BUFFER_MS
                } else {
                    null
                }
                // 预加载与识别共用冷启动预算。超时后继续在进程作用域合并快照，不拖延响应。
                val repeatLoad = if (needsRepeatLoad) {
                    val repository = repeatCallRepository
                    postResponseScope.launch {
                        try {
                            repository.ensureLoaded(pending.callTime)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            Log.w(TAG, "Repeat call preload failed, using in-memory records")
                        }
                    }
                } else null
                val result = spamNumberRepository.checkSpam(
                    phoneNumber = number,
                    applyStrangerPolicy = pending.hasResponseDeadline,
                    screeningDeadlineElapsedMs = fallbackDeadline,
                )
                if (repeatLoad != null && !repeatLoad.isCompleted) {
                    val remaining = REPEAT_LOAD_BUDGET_MS - (SystemClock.elapsedRealtime() - startedAt)
                    if (remaining > 0 && result.shouldBlock && !result.forceBlock &&
                        (result.strangerPolicy != null || currentRepeatCallStrategy() != RepeatCallStrategy.UNCHANGED)
                    ) {
                        withTimeoutOrNull(remaining) { repeatLoad.join() }
                    }
                }
                mainHandler.post { finishCall(pending, result) }
            } catch (exception: CancellationException) {
                Diagnostics.recordWarn("checkSpam cancelled error=${exception.javaClass.name}")
                throw exception
            } catch (e: Exception) {
                Diagnostics.recordError("checkSpam", e)
                Log.e(TAG, "Screening lookup failed, allowing call")
                mainHandler.post { finishCall(pending, null) }
            }
        }.also { job ->
            // 覆盖协程尚未进入查询便被取消、以及没有可用号码的路径。
            job.invokeOnCompletion { mainHandler.post { finishCall(pending, null) } }
        }
    }

    override fun onDestroy() {
        // 先响应尚未完成的来电，再取消查询；不等待非协作的 Binder 或 SQLite 返回。
        pendingCalls.filter { it.hasResponseDeadline }.forEach { finishCall(it, null) }
        queryScope.cancel()
        super.onDestroy()
    }

    private fun remainingBudget(pending: PendingCall): Long =
        (pending.deadlineAtElapsedMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)

    private fun finishCall(pending: PendingCall, checked: CheckResult?) {
        if (!pendingCalls.remove(pending)) return
        mainHandler.removeCallbacks(pending.deadlineAction)
        pending.queryJob?.cancel()
        val expired = pending.hasResponseDeadline && remainingBudget(pending) == 0L
        var decision = try {
            when {
                expired -> timeoutDecision()
                checked != null -> buildDecision(pending, spamNumberRepository.currentCommunityResult(checked))
                else -> failOpenDecision()
            }
        } catch (e: Exception) {
            Diagnostics.recordError("finishCall decision", e)
            Log.e(TAG, "Screening decision failed, allowing call")
            failOpenDecision()
        }
        var communityRevoked = !expired && checked?.communityBlockCandidate == true && !decision.result.communityBlockCandidate
        if (decision.rejected && decision.result.communityBlockCandidate) {
            val current = spamNumberRepository.currentCommunityResult(decision.result)
            if (!current.shouldBlock) {
                communityRevoked = true
                decision = decision.copy(
                    result = current,
                    response = failOpenDecision().response,
                    rejected = false,
                    historyType = ResultType.PASS,
                    remark = getString(R.string.call_remark_normal),
                    repeatRecord = null,
                )
            }
        }
        // 依赖冷初始化或本地规则也计入预算；截止兜底不读取 DI、偏好或数据库。
        if (pending.hasResponseDeadline && remainingBudget(pending) == 0L &&
            decision.historyType != ResultType.SCREENING_TIMEOUT
        ) {
            decision = timeoutDecision()
        }
        try {
            // 去电由框架在 onScreenCall 返回时自动应答；其后只保留识别与后处理。
            if (pending.hasResponseDeadline) respondToCall(pending.details, decision.response)
        } catch (e: Exception) {
            Diagnostics.recordError("respondToCall", e)
            // 无法确认系统接收到响应时，不把拟拒接决定写成已拒接历史。
            Log.e(TAG, "Screening response failed, skipping decision history")
            return
        }
        // 响应成功才推进窗口。主线程先完成登记，再处理下一通来电。
        var repeatCommitted = false
        decision.repeatRecord?.let { record ->
            try {
                repeatCommitted = repeatCallRepository.commit(record)
            } catch (e: Exception) {
                Diagnostics.recordError("repeat commit", e)
                Log.w(TAG, "Failed to register repeat call after screening response")
            }
        }
        Diagnostics.recordInfo("finishCall incoming=${pending.hasResponseDeadline} " +
            "expired=${decision.historyType == ResultType.SCREENING_TIMEOUT} communityRevoked=$communityRevoked " +
            "rejected=${decision.rejected} silenced=${decision.response.silenceCall} historyType=${decision.historyType} " +
            "shouldRecord=${decision.shouldRecord} localCostMs=${decision.result.localCost} " +
            "networkCostMs=${decision.result.networkCost} repeatCommitted=$repeatCommitted")
        Log.i(TAG, "Screening processed: incoming=${pending.hasResponseDeadline}, rejected=${decision.rejected}, " +
            "silenced=${decision.response.silenceCall}, resultType=${decision.historyType}, localCost=${decision.result.localCost}ms, " +
            "networkCost=${decision.result.networkCost}ms")
        val number = pending.phoneNumber ?: return
        postResponseScope.launch {
            try {
                persistDecision(number, decision, pending)
                if (decision.shouldRecord) Diagnostics.recordInfo("persistDecision success")
            } catch (e: Exception) {
                Diagnostics.recordError("persistDecision", e)
                Log.w(TAG, "Screening decision history update failed")
            }
            try {
                showLocationOverlayIfNeeded(number, decision, pending.session)
            } catch (exception: CancellationException) {
                throw exception
            } catch (e: Exception) {
                Diagnostics.recordError("overlay failed", e)
                Log.w(TAG, "Screening overlay update failed")
            }
        }
    }

    private fun failOpenDecision(): ScreeningDecision = ScreeningDecision(
        result = CheckResult(false, "", ResultType.PASS, 0, 0),
        response = CallResponse.Builder().setDisallowCall(false).setRejectCall(false)
            .setSkipCallLog(false).build(),
        rejected = false,
        historyType = ResultType.PASS,
        remark = "Screening Failed (Allowed)",
        shouldRecord = false,
    )

    private fun timeoutDecision(): ScreeningDecision {
        Log.w(TAG, "Screening response budget exceeded, allowing call")
        return failOpenDecision().copy(
            result = CheckResult(false, "", ResultType.SCREENING_TIMEOUT, 0, 0),
            historyType = ResultType.SCREENING_TIMEOUT,
            remark = "Screening Response Timeout (Allowed)",
            shouldRecord = true,
        )
    }

    private fun buildDecision(pending: PendingCall, result: CheckResult): ScreeningDecision {
        val response = CallResponse.Builder().setDisallowCall(false)
            .setRejectCall(false).setSkipCallLog(false)
        val displayLabel = result.label.ifBlank {
            if (result.communityStatus == CommunityStatus.ACTIVE) getString(R.string.community_label)
            else ""
        }
        val strangerPolicy = result.strangerPolicy
        val eligible = pending.hasResponseDeadline && result.shouldBlock && !result.forceBlock
        val markedStrategy = if (eligible && strangerPolicy == null) {
            currentRepeatCallStrategy()
        } else RepeatCallStrategy.UNCHANGED
        val repeatRecord = if (eligible && (strangerPolicy != null || markedStrategy != RepeatCallStrategy.UNCHANGED)) {
            pending.phoneNumber?.let { number ->
                PendingRecord(
                    number = number,
                    callTime = pending.callTime,
                    windowMinutes = strangerPolicy?.windowMinutes ?: callHandlingPreferences.markedWindowMinutes(),
                    strangerGeneration = strangerPolicy?.generation,
                )
            }
        } else null
        val isRepeat = repeatRecord != null && repeatCallRepository.isRepeat(repeatRecord)
        val repeatedStranger = isRepeat && strangerPolicy != null
        val repeated = markedStrategy.takeIf { isRepeat && strangerPolicy == null }
        // 安全与失败结果不进入常规处置；强制拦截优先，重复策略只覆盖非强制结果。
        val strategy = when {
            !result.shouldBlock -> CallHandlingStrategy.NOTIFY
            result.forceBlock -> CallHandlingStrategy.BLOCK
            strangerPolicy != null -> if (repeatedStranger) strangerPolicy.repeatCall else strangerPolicy.firstCall
            repeated == RepeatCallStrategy.SILENCE -> CallHandlingStrategy.SILENCE
            repeated == RepeatCallStrategy.ALLOW -> CallHandlingStrategy.NOTIFY
            else -> callHandlingPreferences.readStrategy()
        }
        val rejected = strategy == CallHandlingStrategy.BLOCK
        val silenced = strategy == CallHandlingStrategy.SILENCE
        response.setDisallowCall(rejected).setRejectCall(rejected).setSilenceCall(silenced)
        val historyType = when {
            rejected -> result.resultType
            silenced -> ResultType.PASS_SILENT
            repeated == RepeatCallStrategy.ALLOW || repeatedStranger -> ResultType.PASS
            result.shouldBlock -> ResultType.PASS_BUT_NOTIFY
            result.resultType.isQueryFailure() -> result.resultType
            else -> ResultType.PASS
        }
        val remark = when {
            repeatedStranger -> getString(
                when (strategy) {
                    CallHandlingStrategy.BLOCK -> R.string.call_remark_repeat_block
                    CallHandlingStrategy.SILENCE -> R.string.call_remark_repeat_silence
                    CallHandlingStrategy.NOTIFY -> R.string.call_remark_repeat_allow
                }, displayLabel,
            )
            repeated != null -> getString(
                if (repeated == RepeatCallStrategy.SILENCE) R.string.call_remark_repeat_silence
                else R.string.call_remark_repeat_allow,
                displayLabel.ifBlank { getString(R.string.call_label_spam_default) },
            )
            rejected -> displayLabel
            silenced -> getString(
                R.string.call_remark_silence,
                displayLabel.ifBlank { getString(R.string.call_label_spam_default) },
            )
            result.shouldBlock -> getString(R.string.call_remark_notify_only, displayLabel)
            result.resultType.isQueryFailure() -> queryFailureRemark(result.resultType)
            else -> displayLabel.ifBlank { getString(R.string.call_remark_normal) }
        }
        return ScreeningDecision(
            result = result,
            response = response.build(),
            rejected = rejected,
            historyType = historyType,
            remark = remark,
            repeatRecord = repeatRecord,
            shouldRecord = result.shouldBlock || result.resultType.isQueryFailure() ||
                result.communityDecision == vip.mystery0.pixel.telo.data.model.CommunityDecision.ALLOW_BY_NORMAL ||
                prefs.getBoolean(SettingViewModel.KEY_ALWAYS_RECORD, false),
        )
    }

    private suspend fun persistDecision(number: String, decision: ScreeningDecision, pending: PendingCall) {
        if (!decision.shouldRecord) return
        val result = decision.result
        val resolvedLocation = result.locationInfo ?: if (phoneLocationRepository.isDatabaseReady.value) {
            withTimeoutOrNull(LOCAL_LABEL_LOOKUP_TIMEOUT_MS) { phoneLocationRepository.lookup(number) }
        } else null
        val recordId = blockedCallRepository.insert(
            phoneNumber = number,
            remark = decision.remark,
            resultType = decision.historyType,
            localDuration = result.localCost,
            networkDuration = result.networkCost,
            label = result.label.takeIf(String::isNotBlank),
            province = resolvedLocation?.province,
            city = resolvedLocation?.city,
            querySource = result.querySource,
            queryBackendId = result.queryBackendId,
            feedbackToken = result.feedbackToken,
            feedbackPhone = result.feedbackPhone,
            feedbackTokenExpiresAt = result.feedbackTokenExpiresAt,
            communityStatus = result.communityStatus,
            communityBlockApplied = pending.hasResponseDeadline && decision.rejected && result.communityBlockCandidate,
            communityNormalStatus = result.communityNormalStatus,
            communityDecision = result.communityDecision,
            providerIsSpam = result.providerIsSpam,
            offlineFallbackApplied = result.offlineFallbackApplied,
        )
        if (!decision.rejected && result.queryBackendId == OFFICIAL_BACKEND_ID &&
            !result.feedbackToken.isNullOrBlank()
        ) {
            val alreadyEnded = CallPostProcessingCoordinator.registerFeedback(
                pending.session, applicationContext, prefs, recordId,
            )
            if (alreadyEnded) {
                blockedCallRepository.findById(recordId)?.let { call ->
                    QueryFeedbackNotifier.showFeedbackPromptIfEligible(applicationContext, prefs, call)
                }
            }
        }
    }

    private suspend fun showLocationOverlayIfNeeded(
        number: String,
        decision: ScreeningDecision,
        session: CallPostProcessingCoordinator.Session,
    ) {
        val localLocationReady = phoneLocationRepository.isDatabaseReady.value
        val onlineQueryAllowed = !prefs.getBoolean(SettingViewModel.KEY_NO_NETWORK_QUERY, false)
        val dataSource = prefs.getString(SettingViewModel.KEY_LOCATION_OVERLAY_DATA_SOURCE, null)
            ?.let { runCatching { LocationOverlayDataSource.valueOf(it) }.getOrNull() }
            ?: LocationOverlayDataSource.ONLINE_FIRST
        val sourceAvailable = when (dataSource) {
            LocationOverlayDataSource.LOCAL_FIRST -> localLocationReady
            LocationOverlayDataSource.ONLINE_FIRST -> onlineQueryAllowed || localLocationReady
            LocationOverlayDataSource.ONLINE_ONLY -> onlineQueryAllowed
        }
        val skip = when {
            !CallPostProcessingCoordinator.mayShowOverlay(session) -> "sessionEnded"
            decision.rejected -> "rejected"
            !prefs.getBoolean(SettingViewModel.KEY_SHOW_LOCATION_OVERLAY, false) -> "settingDisabled"
            !sourceAvailable -> "sourceUnavailable(dataSource=$dataSource,localReady=$localLocationReady,onlineAllowed=$onlineQueryAllowed)"
            !Settings.canDrawOverlays(applicationContext) -> "noOverlayPermission"
            else -> null
        }
        if (skip != null) return Diagnostics.recordInfo("overlay skip=$skip")
        val label = if (localNumberLabelPreferences.enabled.value) {
            withTimeoutOrNull(LOCAL_LABEL_LOOKUP_TIMEOUT_MS) {
                localNumberLabelRepository.find(number)?.label
            }
        } else null
        val effectiveResult = when (dataSource) {
            LocationOverlayDataSource.LOCAL_FIRST -> {
                val localLocation = withTimeoutOrNull(LOCAL_LABEL_LOOKUP_TIMEOUT_MS) {
                    phoneLocationRepository.lookup(number)
                }
                if (localLocation != null) {
                    decision.result.copy(locationInfo = localLocation, locationLookupAttempted = true)
                } else {
                    decision.result
                }
            }
            LocationOverlayDataSource.ONLINE_FIRST -> {
                if (decision.result.locationInfo == null && localLocationReady) {
                    val localLocation = withTimeoutOrNull(LOCAL_LABEL_LOOKUP_TIMEOUT_MS) {
                        phoneLocationRepository.lookup(number)
                    }
                    if (localLocation != null) {
                        decision.result.copy(locationInfo = localLocation, locationLookupAttempted = true)
                    } else {
                        decision.result
                    }
                } else {
                    decision.result
                }
            }
            LocationOverlayDataSource.ONLINE_ONLY -> decision.result
        }
        incomingCallOverlay.show(number, effectiveResult, label, session)
    }

    /** 所有失败历史使用稳定英文分类，不落库异常正文或服务端响应。 */
    private fun queryFailureRemark(resultType: ResultType): String = when (resultType) {
        ResultType.LOCAL_TIMEOUT -> "Local Lookup Timeout (Allowed)"
        ResultType.SCREENING_TIMEOUT -> "Screening Response Timeout (Allowed)"
        ResultType.NETWORK_TIMEOUT -> "Network Timeout (Allowed)"
        ResultType.NETWORK_RATE_LIMITED -> "Query Rate Limited (Allowed)"
        ResultType.NETWORK_SERVER_ERROR -> "Query Server Error (Allowed)"
        ResultType.NETWORK_INVALID_REQUEST -> "Invalid Query Request (Allowed)"
        ResultType.NETWORK_AUTH_ERROR -> "Query Authentication Error (Allowed)"
        ResultType.NETWORK_INVALID_RESPONSE -> "Invalid Query Response (Allowed)"
        ResultType.NETWORK_UPSTREAM_TIMEOUT -> "Upstream Timeout (Allowed)"
        ResultType.NETWORK_UPSTREAM_UNAVAILABLE -> "Upstream Unavailable (Allowed)"
        ResultType.NETWORK_FEEDBACK_ERROR -> "Feedback Token Error (Allowed)"
        ResultType.NETWORK_CONNECTION_ERROR -> "Network Connection Error (Allowed)"
        ResultType.QUERY_SERVICE_UNAVAILABLE -> "Query Service Unavailable (Allowed)"
        else -> "Query Failed (Allowed)"
    }

    private inner class PendingCall(val details: Call.Details, startedAt: Long) {
        val phoneNumber: String? = details.handle?.schemeSpecificPart
        // 去电仍执行原有查询和记录，不套用只适用于来电的系统响应期限。
        val hasResponseDeadline = details.callDirection != Call.Details.DIRECTION_OUTGOING
        val deadlineAtElapsedMs = if (hasResponseDeadline) startedAt + SCREENING_RESPONSE_BUDGET_MS
            else Long.MAX_VALUE
        val callTime = details.creationTimeMillis.takeIf { it > 0 } ?: System.currentTimeMillis()
        val session = CallPostProcessingCoordinator.beginCall()
        val deadlineAction = Runnable { finishCall(this, null) }
        var queryJob: Job? = null
    }

    private data class ScreeningDecision(
        val result: CheckResult,
        val response: CallResponse,
        val rejected: Boolean,
        val historyType: ResultType,
        val remark: String,
        val shouldRecord: Boolean,
        val repeatRecord: PendingRecord? = null,
    )

    private fun currentRepeatCallStrategy(): RepeatCallStrategy =
        prefs.getString(SettingViewModel.KEY_REPEAT_CALL_STRATEGY, null)
            ?.let { runCatching { RepeatCallStrategy.valueOf(it) }.getOrNull() }
            ?: if (prefs.getBoolean(SettingViewModel.KEY_ALLOW_REPEAT_CALL, false)) {
                RepeatCallStrategy.SILENCE
            } else {
                RepeatCallStrategy.UNCHANGED
            }
}
