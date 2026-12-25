package vip.mystery0.pixel.telo.data.repository

import vip.mystery0.pixel.telo.data.diagnostics.DiagnosticLogStore as Diagnostics
import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import vip.mystery0.pixel.telo.R
import vip.mystery0.pixel.telo.data.PhoneNumberNormalizer
import vip.mystery0.pixel.telo.data.PhoneNumberRuleMatcher
import vip.mystery0.pixel.telo.data.entity.ResultType
import vip.mystery0.pixel.telo.data.entity.SpamNumberEntity
import vip.mystery0.pixel.telo.data.model.CommunityDecision
import vip.mystery0.pixel.telo.data.model.CommunityStatus
import vip.mystery0.pixel.telo.data.preferences.CallHandlingPreferences
import vip.mystery0.pixel.telo.data.preferences.CommunityReportPreferences
import vip.mystery0.pixel.telo.data.preferences.StrangerCallPolicy
import vip.mystery0.pixel.telo.data.query.BackendQueryResponse
import vip.mystery0.pixel.telo.data.query.CommunityQueryEpoch
import vip.mystery0.pixel.telo.data.query.OFFICIAL_BACKEND_ID
import vip.mystery0.pixel.telo.data.query.QueryBackendProvider
import vip.mystery0.pixel.telo.data.query.QueryBackendSnapshot
import vip.mystery0.pixel.telo.data.query.QueryBackendType
import vip.mystery0.pixel.telo.data.query.decodeCommunityQueryMetadata
import vip.mystery0.pixel.telo.data.remote.PhoneLocationInfo
import vip.mystery0.pixel.telo.data.remote.QueryCommunityOptions
import vip.mystery0.pixel.telo.viewmodel.SettingViewModel
import kotlin.time.Duration.Companion.milliseconds

data class CheckResult(
    val shouldBlock: Boolean,
    val label: String,
    val resultType: ResultType,
    val localCost: Long,
    val networkCost: Long,
    val locationInfo: PhoneLocationInfo? = null,
    val locationLookupAttempted: Boolean = false,
    /** true 表示用户规则要求强制拦截，不受常规处理策略等全局设置影响。 */
    val forceBlock: Boolean = false,
    val querySource: String? = null,
    /** 联网结果所属的稳定 Backend ID；纯本地结果或联网失败兜底时为 null。 */
    val queryBackendId: String? = null,
    val feedbackToken: String? = null,
    /** 身份资料仅提供机构名称，Directory 展示不依赖是否拦截。 */
    val isIdentityProfile: Boolean = false,
    val communityStatus: CommunityStatus = CommunityStatus.UNKNOWN,
    val communityNormalStatus: CommunityStatus = CommunityStatus.UNKNOWN,
    val communityDecision: CommunityDecision = CommunityDecision.NONE,
    val communityBlockCandidate: Boolean = false,
    val providerIsSpam: Boolean = false,
    val offlineFallbackApplied: Boolean = false,
    val feedbackPhone: String? = null,
    val feedbackTokenExpiresAt: Long? = null,
    val communityEpoch: Long = -1,
    val communityReceivedAtElapsedMs: Long = -1,
    /** 仅来电筛查与模拟检查携带，Directory 和去电识别不使用陌生来电策略。 */
    val strangerPolicy: StrangerCallPolicy? = null,
)

class SpamNumberRepository : KoinComponent {
    companion object {
        private const val TAG = "SpamNumberRepository"
        private const val HUB_IDENTITY_SOURCE = "pixel_text_hub"
        private const val LOCAL_LOOKUP_TIMEOUT_MS = 3_000L
        private const val QUERY_REUSE_TTL_MS = 60_000L
        private const val QUERY_REUSE_MAX_ENTRIES = 32
    }

    private val syncRepository: SyncRepository by inject()
    private val phoneLocationRepository: PhoneLocationRepository by inject()
    private val queryRepository: QueryRepository by inject()
    private val queryBackendProvider: QueryBackendProvider by inject()
    private val prefs: SharedPreferences by inject()
    private val communityPreferences: CommunityReportPreferences by inject()
    private val communityEpoch: CommunityQueryEpoch by inject()
    private val userListRepository: UserListRepository by inject()
    private val contactRepository: ContactRepository by inject()
    private val context: Context by inject()
    private val callHandlingPreferences: CallHandlingPreferences by inject()
    // 独立等待可让调用方按时返回；最多四个本地任务，避免非协作 Binder/SQLite 占满线程。
    private val localLookupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(4))
    private val queryReuseScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queryReuseMutex = Mutex()
    private val completedNetworkQueries = LinkedHashMap<QueryReuseKey, CachedNetworkAttempt>(
        QUERY_REUSE_MAX_ENTRIES,
        0.75f,
        true,
    )
    private val inFlightNetworkQueries = mutableMapOf<QueryReuseKey, Deferred<NetworkAttempt>>()

    /**
     * 仅发起联网查询，跳过本地数据库检查。
     * 用于手动重试联网失败或离线兜底记录以补领官方凭据。超时限制使用用户设置（1–10 秒）。
     */
    suspend fun queryNetwork(phoneNumber: String): BackendQueryResponse {
        // 历史记录重试也必须复用统一国际号码语义，并在任何标准化或 Backend 访问前拦截。
        if (PhoneNumberRuleMatcher.isExplicitInternational(phoneNumber)) {
            Log.i(TAG, "Explicit international retry skipped")
            throw BackendBlockedException()
        }
        val phone = PhoneNumberNormalizer.normalizeForLookup(phoneNumber)
        return withContext(Dispatchers.IO) {
            withTimeout(networkTimeoutMs().milliseconds) {
                queryRepository.queryNumber(phone)
            }
        }
    }

    /**
     * 执行 V2 来电识别与拦截决策：
     * 1. 第一阶段（0ms 本地个人门禁）：通讯录、号码白名单、号码黑名单、显式国际号码豁免与陌生来电模式优先返回。
     * 2. 第二阶段（查询路由）：
     *    - 禁用联网查询：仅查询本地 mast.db；
     *    - 未声明 baseline 能力的旧版/无状态自建服务端：保留本地 mast.db 前置查库，未命中再查自建；
     *    - 官方服务端或声明 baseline 能力的自建服务端：在线优先请求服务端，同时并行预读本地 mast.db 作为断网、超时或筛查预算耗尽时的兜底。
     */
    suspend fun checkSpam(
        phoneNumber: String,
        forceNetworkQuery: Boolean = false,
        applyStrangerPolicy: Boolean = true,
        screeningDeadlineElapsedMs: Long? = null,
    ): CheckResult {
        val startedAt = SystemClock.elapsedRealtime()
        val strangerPolicy = if (applyStrangerPolicy && callHandlingPreferences.strangerEnabled()) {
            callHandlingPreferences.readStrangerPolicy()
        } else null
        val phone = PhoneNumberNormalizer.normalizeForLookup(phoneNumber)

        val gateAttempt = try {
            runLocalStage(LOCAL_LOOKUP_TIMEOUT_MS - (SystemClock.elapsedRealtime() - startedAt)) {
                checkLocalGates(phoneNumber, strangerPolicy)
            }
        } finally {
            val cost = SystemClock.elapsedRealtime() - startedAt
            if (cost > 100L) {
                Diagnostics.recordWarn("slow local gate costMs=$cost")
                Log.w(TAG, "Local gate lookup too slow: ${cost}ms")
            }
        }
        var localCost = SystemClock.elapsedRealtime() - startedAt
        if (gateAttempt == null) {
            Log.w(TAG, "Local gate lookup timed out: cost=${localCost}ms")
            return CheckResult(false, "", ResultType.LOCAL_TIMEOUT, localCost, 0)
        }
        gateAttempt.value?.let { return it.copy(localCost = localCost) }

        val noNetworkQuery = prefs.getBoolean("no_network_query", false)
        if (noNetworkQuery && !forceNetworkQuery) {
            val offlineStartedAt = SystemClock.elapsedRealtime()
            val offlineAttempt = runLocalStage(LOCAL_LOOKUP_TIMEOUT_MS - localCost) {
                val localLocation = lookupLocalLocationSafely(phone)
                // 本地归属地库就绪时，纯离线模式同样支持归属地白/黑名单并填充归属地供悬浮窗与记录使用。
                evaluateLocalLocationRules(localLocation, offlineFallback = false)
                    ?: lookupAndEvaluateLocalMastDb(phone, offlineFallback = false)?.copy(
                        locationInfo = localLocation,
                        locationLookupAttempted = localLocation != null,
                    )
                    ?: CheckResult(
                        shouldBlock = false,
                        label = "",
                        resultType = ResultType.PASS_BUT_NOTIFY,
                        localCost = 0,
                        networkCost = 0,
                        locationInfo = localLocation,
                        locationLookupAttempted = localLocation != null,
                    )
            }
            localCost += SystemClock.elapsedRealtime() - offlineStartedAt
            if (localCost > 100L) Diagnostics.recordWarn("slow offline costMs=$localCost")
            if (offlineAttempt == null) {
                return CheckResult(false, "", ResultType.LOCAL_TIMEOUT, localCost, 0)
            }
            Diagnostics.recordInfo("checkSpam gate=offline")
            Log.i(TAG, "Offline query only completed")
            return offlineAttempt.value?.copy(localCost = localCost)
                ?: CheckResult(false, "", ResultType.PASS_BUT_NOTIFY, localCost, 0)
        }

        val initialSnapshot = queryBackendProvider.snapshot()
        val legacySelfHostedPrecheck = !forceNetworkQuery &&
            initialSnapshot?.type == QueryBackendType.SELF_HOSTED &&
            !initialSnapshot.serverBaselineSupported

        if (legacySelfHostedPrecheck) {
            val precheckStartedAt = SystemClock.elapsedRealtime()
            val precheckAttempt = runLocalStage(LOCAL_LOOKUP_TIMEOUT_MS - localCost) {
                val localLocation = lookupLocalLocationSafely(phone)
                evaluateLocalLocationRules(localLocation, offlineFallback = false)
                    ?: lookupAndEvaluateLocalMastDb(phone, offlineFallback = false)?.copy(
                        locationInfo = localLocation,
                        locationLookupAttempted = localLocation != null,
                    )
            }
            localCost += SystemClock.elapsedRealtime() - precheckStartedAt
            if (localCost > 100L) Diagnostics.recordWarn("slow precheck costMs=$localCost")
            if (precheckAttempt == null) {
                return CheckResult(false, "", ResultType.LOCAL_TIMEOUT, localCost, 0)
            }
            precheckAttempt.value?.let {
                Diagnostics.recordInfo("checkSpam gate=offline")
                return it.copy(localCost = localCost)
            }
        }

        return withContext(Dispatchers.IO) {
            val parallelFallbackDeferred = if (!legacySelfHostedPrecheck) {
                localLookupScope.async { lookupLocalSpamSafely(phone) }
            } else {
                null
            }
            val parallelLocationDeferred = localLookupScope.async { lookupLocalLocationSafely(phone) }
            val networkStartedAt = SystemClock.elapsedRealtime()
            var networkCost = 0L
            val backendResponse = try {
                val callerBudgetMs = screeningDeadlineElapsedMs?.let { deadline ->
                    (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L)
                }
                val reusedAttempt = if (callerBudgetMs != null) {
                    withTimeout(callerBudgetMs.milliseconds) {
                        fetchOnlineAttempt(phone, forceNetworkQuery)
                    }
                } else {
                    fetchOnlineAttempt(phone, forceNetworkQuery)
                }
                networkCost = reusedAttempt.attempt.costMs
                Diagnostics.recordInfo("checkSpam gate=online reused=${reusedAttempt.reused} costMs=$networkCost")
                reusedAttempt.attempt.result.getOrThrow().also {
                    Log.i(
                        TAG,
                        if (reusedAttempt.reused) {
                            "Network query result reused: cost=${networkCost}ms"
                        } else {
                            "Network query succeeded: cost=${networkCost}ms"
                        },
                    )
                }
            } catch (exception: TimeoutCancellationException) {
                if (networkCost == 0L) {
                    networkCost = SystemClock.elapsedRealtime() - networkStartedAt
                }
                return@withContext resolveFallbackOrNetworkFailure(
                    fallbackDeferred = parallelFallbackDeferred,
                    locationDeferred = parallelLocationDeferred,
                    exception = exception,
                    localCost = localCost,
                    networkCost = networkCost,
                )
            } catch (exception: CancellationException) {
                parallelFallbackDeferred?.cancel()
                parallelLocationDeferred.cancel()
                throw exception
            } catch (exception: Exception) {
                if (networkCost == 0L) {
                    networkCost = SystemClock.elapsedRealtime() - networkStartedAt
                }
                return@withContext resolveFallbackOrNetworkFailure(
                    fallbackDeferred = parallelFallbackDeferred,
                    locationDeferred = parallelLocationDeferred,
                    exception = exception,
                    localCost = localCost,
                    networkCost = networkCost,
                )
            }

            val fallbackEntity = try {
                if (parallelFallbackDeferred != null) {
                    withTimeoutOrNull(30L) { parallelFallbackDeferred.await() }
                } else {
                    null
                }
            } finally {
                parallelFallbackDeferred?.cancel()
            }
            val localLocation = try {
                withTimeoutOrNull(30L) { parallelLocationDeferred.await() }
            } finally {
                parallelLocationDeferred.cancel()
            }

            // 联网后的归属地/标签规则仍是本地工作，共用剩余本地预算，不能无限等待。
            val postStartedAt = SystemClock.elapsedRealtime()
            val completed = try {
                runLocalStage(LOCAL_LOOKUP_TIMEOUT_MS - localCost) {
                    buildNetworkResult(backendResponse, fallbackEntity, localLocation, localCost, networkCost)
                }
            } finally {
                val cost = SystemClock.elapsedRealtime() - postStartedAt
                if (localCost + cost > 100L) {
                    Diagnostics.recordWarn("slow local lookup costMs=${localCost + cost}")
                    Log.w(TAG, "Local lookup too slow: ${localCost + cost}ms")
                }
            }
            val totalLocalCost = localCost + SystemClock.elapsedRealtime() - postStartedAt
            completed?.value?.copy(localCost = totalLocalCost)
                ?: CheckResult(false, "", ResultType.LOCAL_TIMEOUT, totalLocalCost, networkCost)
        }
    }

    private suspend fun fetchOnlineAttempt(
        phone: String,
        forceNetworkQuery: Boolean,
    ): ReusedNetworkAttempt {
        return if (forceNetworkQuery) {
            val options = communityPreferences.currentQueryOptions()
            ReusedNetworkAttempt(
                attempt = executeNetworkQuery(
                    phone = phone,
                    snapshot = null,
                    timeoutMs = networkTimeoutMs(),
                    communityOptions = options,
                ),
                reused = false,
            )
        } else {
            queryNetworkForCheck(phone)
        }
    }

    private suspend fun resolveFallbackOrNetworkFailure(
        fallbackDeferred: Deferred<SpamNumberEntity?>?,
        locationDeferred: Deferred<PhoneLocationInfo?>?,
        exception: Exception,
        localCost: Long,
        networkCost: Long,
    ): CheckResult {
        val fallbackStartedAt = SystemClock.elapsedRealtime()
        val apiError = exception as? QueryApiException
        Diagnostics.recordWarn("checkSpam gate=online category=${networkFailureCategory(classifyNetworkFailure(exception))} " +
            "http=${apiError?.code} code=${apiError?.errorCode} request_id=${apiError?.requestId}")
        val remainingLocalBudget = (LOCAL_LOOKUP_TIMEOUT_MS - localCost).coerceIn(50L, 500L)
        val localLocation = try {
            if (locationDeferred != null) {
                withTimeoutOrNull(remainingLocalBudget) { locationDeferred.await() }
            } else {
                null
            }
        } finally {
            locationDeferred?.cancel()
        }
        val fallbackEntity = try {
            if (fallbackDeferred != null) {
                withTimeoutOrNull(remainingLocalBudget) { fallbackDeferred.await() }
            } else {
                null
            }
        } finally {
            fallbackDeferred?.cancel()
        }

        // 在线超时或断网时，先用本地归属地库执行归属地白/黑名单，再执行 mast.db 骚扰兜底。
        if (localLocation != null || fallbackEntity != null) {
            val evalCompleted = runLocalStage((LOCAL_LOOKUP_TIMEOUT_MS - localCost).coerceAtLeast(50L)) {
                evaluateLocalLocationRules(localLocation, offlineFallback = true)
                    ?: fallbackEntity?.let { entity ->
                        evaluateLocalSpamEntity(entity, offlineFallback = true).copy(
                            locationInfo = localLocation,
                            locationLookupAttempted = true,
                        )
                    }
            }
            val totalLocalCost = localCost + (SystemClock.elapsedRealtime() - fallbackStartedAt)
            evalCompleted?.value?.let { fallbackResult ->
                Diagnostics.recordInfo("checkSpam gate=fallback")
                Log.i(TAG, "Network query failed, local offline fallback applied: networkCost=${networkCost}ms")
                return fallbackResult.copy(
                    localCost = totalLocalCost,
                    networkCost = networkCost,
                )
            }
        }
        val totalLocalCost = localCost + (SystemClock.elapsedRealtime() - fallbackStartedAt)
        return buildNetworkFailureResult(
            exception = exception,
            localCost = totalLocalCost,
            networkCost = networkCost,
            localLocation = localLocation,
        )
    }

    /** 第一阶段本地个人门禁：通讯录、号码白名单、号码黑名单、国际号码门禁与陌生来电模式。 */
    private suspend fun checkLocalGates(
        phoneNumber: String,
        strangerPolicy: StrangerCallPolicy?,
    ): CheckResult? {
        val contactPresence = contactRepository.contactPresence(phoneNumber)
        if (contactPresence == ContactPresence.CONTACT) {
            Diagnostics.recordInfo("checkSpam gate=contact")
            Log.i(TAG, "Contact found, allowing call")
            return CheckResult(false, "", ResultType.PASS, 0, 0)
        }
        currentCoroutineContext().ensureActive()
        val whiteMatch = userListRepository.findWhiteListMatch(phoneNumber)
        if (whiteMatch != null) {
            Diagnostics.recordInfo("checkSpam gate=whitelist")
            Log.i(TAG, "White list hit")
            return CheckResult(false, whiteMatch.remark.orEmpty(), ResultType.WHITE_LIST, 0, 0)
        }
        currentCoroutineContext().ensureActive()
        // 陌生模式必须有可靠的通讯录结论；未知状态只保留明确的强制号码黑名单。
        val contactUnknown = strangerPolicy != null && contactPresence == ContactPresence.UNKNOWN
        val blackMatch = userListRepository.findBlackListMatch(phoneNumber)
        if (blackMatch != null && (!contactUnknown || blackMatch.forceBlock)) {
            Diagnostics.recordInfo("checkSpam gate=blacklist")
            Log.i(TAG, "Black list hit")
            return CheckResult(
                shouldBlock = true,
                label = blackMatch.remark.orEmpty(),
                resultType = ResultType.BLACK_LIST,
                localCost = 0,
                networkCost = 0,
                forceBlock = blackMatch.forceBlock,
                strangerPolicy = strangerPolicy,
            )
        }
        currentCoroutineContext().ensureActive()
        if (PhoneNumberRuleMatcher.isExplicitInternational(phoneNumber)) {
            Diagnostics.recordInfo("checkSpam gate=international")
            Log.i(TAG, "Explicit international number skipped")
            return CheckResult(false, "", ResultType.PASS_BUT_NOTIFY, 0, 0)
        }
        if (strangerPolicy != null) {
            Diagnostics.recordInfo("checkSpam gate=stranger contactUnknown=$contactUnknown")
            if (contactUnknown) {
                Log.w(TAG, "Contact presence unknown, allowing stranger-mode call")
                return CheckResult(false, context.getString(R.string.call_contact_unknown), ResultType.PASS, 0, 0)
            }
            // 可选借助本地离线归属地库放行命中「归属地白名单」的来电（不触发联网查询，且仍晚于号码黑名单）。
            var localLocation: PhoneLocationInfo? = null
            if (strangerPolicy.allowLocationWhitelist) {
                localLocation = lookupLocalLocationSafely(phoneNumber)
                currentCoroutineContext().ensureActive()
                val locationWhiteMatch = userListRepository.findWhiteListLocationMatch(localLocation)
                if (locationWhiteMatch != null) {
                    val label = locationWhiteMatch.remark
                        ?: locationRuleLabel(locationWhiteMatch.phoneNumber)
                    Log.i(TAG, "Stranger mode white list location hit")
                    return CheckResult(
                        shouldBlock = false,
                        label = label,
                        resultType = ResultType.WHITE_LIST,
                        localCost = 0,
                        networkCost = 0,
                        locationInfo = localLocation,
                        locationLookupAttempted = true,
                    )
                }
            }
            // 此模式只依赖本地联系人、号码名单与可选离线归属地白名单，不以骚扰标记或联网成功作为生效条件。
            return CheckResult(
                shouldBlock = true,
                label = context.getString(R.string.call_stranger_rule),
                resultType = ResultType.INTERCEPT,
                localCost = 0,
                networkCost = 0,
                locationInfo = localLocation,
                locationLookupAttempted = localLocation != null,
                strangerPolicy = strangerPolicy,
            )
        }
        return null
    }

    private suspend fun lookupLocalLocationSafely(phone: String): PhoneLocationInfo? {
        return try {
            phoneLocationRepository.lookup(phone)
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: Exception) {
            Log.w(TAG, "Local location lookup failed")
            null
        }
    }

    private suspend fun evaluateLocalLocationRules(
        location: PhoneLocationInfo?,
        offlineFallback: Boolean,
    ): CheckResult? {
        if (location == null || (location.province.isBlank() && location.city.isBlank())) {
            return null
        }
        currentCoroutineContext().ensureActive()
        val locationWhiteMatch = userListRepository.findWhiteListLocationMatch(location)
        if (locationWhiteMatch != null) {
            val label = locationWhiteMatch.remark ?: locationRuleLabel(locationWhiteMatch.phoneNumber)
            Log.i(TAG, "Offline white list location hit")
            return CheckResult(
                shouldBlock = false,
                label = label,
                resultType = ResultType.WHITE_LIST,
                localCost = 0,
                networkCost = 0,
                locationInfo = location,
                locationLookupAttempted = true,
                offlineFallbackApplied = offlineFallback,
            )
        }
        currentCoroutineContext().ensureActive()
        val locationBlackMatch = userListRepository.findBlackListLocationMatch(location)
        if (locationBlackMatch != null) {
            val label = locationBlackMatch.remark ?: locationRuleLabel(locationBlackMatch.phoneNumber)
            Log.i(TAG, "Offline black list location hit")
            return CheckResult(
                shouldBlock = true,
                label = label,
                resultType = ResultType.BLACK_LIST,
                localCost = 0,
                networkCost = 0,
                locationInfo = location,
                locationLookupAttempted = true,
                forceBlock = locationBlackMatch.forceBlock,
                offlineFallbackApplied = offlineFallback,
            )
        }
        return null
    }

    private suspend fun lookupLocalSpamSafely(phone: String): SpamNumberEntity? {
        return try {
            syncRepository.lookupSpamNumber(phone)
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: Exception) {
            Log.w(TAG, "Local lookup failed")
            null
        }
    }

    private suspend fun lookupAndEvaluateLocalMastDb(
        phone: String,
        offlineFallback: Boolean,
    ): CheckResult? {
        val spamNumber = lookupLocalSpamSafely(phone) ?: return null
        return evaluateLocalSpamEntity(spamNumber, offlineFallback)
    }

    private suspend fun evaluateLocalSpamEntity(
        spamNumber: SpamNumberEntity,
        offlineFallback: Boolean,
    ): CheckResult {
        currentCoroutineContext().ensureActive()
        val isHubIdentity = spamNumber.source == HUB_IDENTITY_SOURCE
        val tagBlackMatch = userListRepository.findBlackListTagMatch(spamNumber.tag)
        if (tagBlackMatch != null) {
            Log.i(TAG, "Black list tag hit")
            return CheckResult(
                shouldBlock = true,
                label = spamNumber.tag,
                resultType = ResultType.BLACK_LIST,
                localCost = 0,
                networkCost = 0,
                forceBlock = tagBlackMatch.forceBlock,
                providerIsSpam = !isHubIdentity,
                offlineFallbackApplied = offlineFallback,
            )
        }
        currentCoroutineContext().ensureActive()
        val tagWhiteMatch = userListRepository.findWhiteListTagMatch(spamNumber.tag)
        if (tagWhiteMatch != null) {
            Log.i(TAG, "White list tag hit")
            return CheckResult(
                shouldBlock = false,
                label = spamNumber.tag,
                resultType = ResultType.WHITE_LIST,
                localCost = 0,
                networkCost = 0,
                providerIsSpam = !isHubIdentity,
                offlineFallbackApplied = offlineFallback,
            )
        }
        Log.i(TAG, if (offlineFallback) "Local fallback hit" else "Local hit")
        if (isHubIdentity) {
            return CheckResult(
                shouldBlock = false,
                label = spamNumber.tag,
                resultType = ResultType.PASS_BUT_NOTIFY,
                localCost = 0,
                networkCost = 0,
                isIdentityProfile = true,
                providerIsSpam = false,
                offlineFallbackApplied = offlineFallback,
            )
        }
        return CheckResult(
            shouldBlock = true,
            label = spamNumber.tag,
            resultType = ResultType.INTERCEPT,
            localCost = 0,
            networkCost = 0,
            providerIsSpam = true,
            offlineFallbackApplied = offlineFallback,
        )
    }

    /** 超时只取消独立本地任务，不等待其同步调用结束，也不消费迟到结果。 */
    private suspend fun <T> runLocalStage(
        budgetMs: Long,
        block: suspend () -> T,
    ): LocalStageCompleted<T>? {
        if (budgetMs <= 0L) return null
        val startedAt = SystemClock.elapsedRealtime()
        val lookup = localLookupScope.async { block() }
        return try {
            withTimeoutOrNull((budgetMs - (SystemClock.elapsedRealtime() - startedAt)).coerceAtLeast(0L)) {
                LocalStageCompleted(lookup.await())
            }
        } finally {
            lookup.cancel()
        }
    }

    private data class LocalStageCompleted<T>(val value: T)

    /**
     * 复用同一来电窗口内的联网结果，并合并尚未完成的相同请求。
     *
     * 缓存键绑定 Backend 激活代次、超时设置与社区双向开关，避免配置切换后误用旧结果。
     */
    private suspend fun queryNetworkForCheck(phone: String): ReusedNetworkAttempt {
        val timeoutMs = networkTimeoutMs()
        val snapshot = queryBackendProvider.snapshot()
            ?: return ReusedNetworkAttempt(
                attempt = NetworkAttempt(
                    result = Result.failure(BackendBlockedException()),
                    costMs = 0L,
                ),
                reused = false,
            )
        val official = snapshot.type == QueryBackendType.OFFICIAL
        val communityOptions = if (official) communityPreferences.currentQueryOptions() else null
        val key = QueryReuseKey(
            phone = phone,
            backendId = snapshot.backendId,
            activationId = snapshot.activationId,
            timeoutMs = timeoutMs,
            communityEpoch = if (official) communityEpoch.current() else 0L,
            blockSpam = communityOptions?.blockSpam == true,
            trustNormal = communityOptions?.trustNormal == true,
            spamThreshold = communityOptions?.spamThreshold,
            normalThreshold = communityOptions?.normalThreshold,
        )
        val now = SystemClock.elapsedRealtime()
        val lookup = queryReuseMutex.withLock {
            removeExpiredNetworkQueries(now)
            completedNetworkQueries[key]?.let { cached ->
                return@withLock ReuseLookup.Completed(cached.attempt)
            }
            inFlightNetworkQueries[key]?.let { deferred ->
                return@withLock ReuseLookup.InFlight(deferred, joined = true)
            }
            if (inFlightNetworkQueries.size >= QUERY_REUSE_MAX_ENTRIES) {
                return@withLock ReuseLookup.Direct(snapshot, timeoutMs, communityOptions)
            }

            val deferred = queryReuseScope.async {
                executeNetworkQuery(phone, snapshot, timeoutMs, communityOptions)
            }
            inFlightNetworkQueries[key] = deferred
            observeNetworkQuery(key, deferred)
            ReuseLookup.InFlight(deferred, joined = false)
        }

        return when (lookup) {
            is ReuseLookup.Completed -> ReusedNetworkAttempt(
                attempt = lookup.attempt,
                reused = true,
            )

            is ReuseLookup.InFlight -> {
                if (lookup.joined) {
                    Log.d(TAG, "Joining in-flight network query")
                }
                ReusedNetworkAttempt(
                    attempt = lookup.deferred.await(),
                    reused = lookup.joined,
                )
            }

            is ReuseLookup.Direct -> {
                Log.w(TAG, "Network query reuse capacity reached")
                ReusedNetworkAttempt(
                    attempt = executeNetworkQuery(
                        phone = phone,
                        snapshot = lookup.snapshot,
                        timeoutMs = lookup.timeoutMs,
                        communityOptions = lookup.communityOptions,
                    ),
                    reused = false,
                )
            }
        }
    }

    /** 独立观察共享请求，确保所有调用方取消后仍能清理进行中状态并发布缓存。 */
    private fun observeNetworkQuery(
        key: QueryReuseKey,
        deferred: Deferred<NetworkAttempt>,
    ) {
        queryReuseScope.launch {
            val attempt = try {
                deferred.await()
            } catch (_: CancellationException) {
                queryReuseMutex.withLock {
                    if (inFlightNetworkQueries[key] === deferred) {
                        inFlightNetworkQueries.remove(key)
                    }
                }
                return@launch
            }

            queryReuseMutex.withLock {
                if (inFlightNetworkQueries[key] !== deferred) return@withLock
                inFlightNetworkQueries.remove(key)
                completedNetworkQueries[key] = CachedNetworkAttempt(
                    attempt = attempt,
                    completedAtElapsedMs = SystemClock.elapsedRealtime(),
                )
                trimCompletedNetworkQueries()
            }
        }
    }

    private suspend fun executeNetworkQuery(
        phone: String,
        snapshot: QueryBackendSnapshot?,
        timeoutMs: Long,
        communityOptions: QueryCommunityOptions?,
    ): NetworkAttempt {
        val startedAt = SystemClock.elapsedRealtime()
        val result = try {
            Result.success(
                withTimeout(timeoutMs.milliseconds) {
                    if (snapshot == null) {
                        queryRepository.queryNumber(phone, communityOptions)
                    } else {
                        queryRepository.queryNumber(phone, snapshot, communityOptions)
                    }
                },
            )
        } catch (exception: TimeoutCancellationException) {
            Result.failure(exception)
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            Result.failure(exception)
        }
        return NetworkAttempt(
            result = result,
            costMs = SystemClock.elapsedRealtime() - startedAt,
        )
    }

    private fun removeExpiredNetworkQueries(now: Long) {
        val iterator = completedNetworkQueries.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (now - entry.value.completedAtElapsedMs >= QUERY_REUSE_TTL_MS) {
                iterator.remove()
            }
        }
    }

    private fun trimCompletedNetworkQueries() {
        while (completedNetworkQueries.size > QUERY_REUSE_MAX_ENTRIES) {
            val eldestKey = completedNetworkQueries.entries.firstOrNull()?.key ?: return
            completedNetworkQueries.remove(eldestKey)
        }
    }

    /** 失效时不取消共享请求，保留其 Provider 结论，仅阻止旧社区增强回灌。 */
    suspend fun invalidateOfficialQueryReuse() {
        queryReuseMutex.withLock {
            completedNetworkQueries.keys.removeAll { it.backendId == OFFICIAL_BACKEND_ID }
            inFlightNetworkQueries.keys.removeAll { it.backendId == OFFICIAL_BACKEND_ID }
        }
    }

    /** 系统最终展示／处置前再次核对代次与双向社区开关，撤回或关闭开关不能留下旧社区覆盖结论。 */
    fun currentCommunityResult(result: CheckResult): CheckResult {
        val fresh = communityEpoch.isCurrent(result.communityEpoch, result.communityReceivedAtElapsedMs)
        val cancelCommunityBlock = (result.communityBlockCandidate ||
            result.communityDecision == CommunityDecision.BLOCK_BY_SPAM) &&
            (!fresh || !communityPreferences.blockEnabled.value)
        val cancelCommunityNormalAllow = result.communityDecision == CommunityDecision.ALLOW_BY_NORMAL &&
            (!fresh || !communityPreferences.trustNormalEnabled.value)

        return when {
            cancelCommunityBlock -> result.copy(
                communityStatus = if (fresh) result.communityStatus else CommunityStatus.UNKNOWN,
                communityNormalStatus = if (fresh) result.communityNormalStatus else CommunityStatus.UNKNOWN,
                communityDecision = CommunityDecision.NONE,
                communityBlockCandidate = false,
                shouldBlock = false,
                resultType = ResultType.PASS_BUT_NOTIFY,
            )

            cancelCommunityNormalAllow -> result.copy(
                communityStatus = if (fresh) result.communityStatus else CommunityStatus.UNKNOWN,
                communityNormalStatus = if (fresh) result.communityNormalStatus else CommunityStatus.UNKNOWN,
                communityDecision = CommunityDecision.NONE,
                shouldBlock = true,
                resultType = ResultType.INTERCEPT,
            )

            !fresh -> result.copy(
                communityStatus = CommunityStatus.UNKNOWN,
                communityNormalStatus = CommunityStatus.UNKNOWN,
            )

            else -> result
        }
    }

    private suspend fun buildNetworkResult(
        backendResponse: BackendQueryResponse,
        localFallbackEntity: SpamNumberEntity?,
        localLocation: PhoneLocationInfo?,
        localCost: Long,
        networkCost: Long,
    ): CheckResult {
        val official = backendResponse.backendId == OFFICIAL_BACKEND_ID
        val metadata = decodeCommunityQueryMetadata(backendResponse.response, official)
        val rawProviderSpam = if (official) {
            metadata.providerIsSpam ?: backendResponse.response.isSpam
        } else {
            backendResponse.response.isSpam
        }
        val base = buildProviderNetworkResult(
            backendResponse = backendResponse,
            localFallbackEntity = localFallbackEntity,
            localLocation = localLocation,
            rawProviderSpam = rawProviderSpam,
            localCost = localCost,
            networkCost = networkCost,
        )
        val fresh = communityEpoch.isCurrent(
            backendResponse.communityEpoch,
            backendResponse.receivedAtElapsedMs,
        )
        val spamStatus = if (fresh) metadata.status else CommunityStatus.UNKNOWN
        val normalStatus = if (fresh) metadata.normalStatus else CommunityStatus.UNKNOWN

        // 本地归属地/标签黑白名单及 pixel_text_hub 官方机构身份拥有更高优先级，不受社区投票覆盖。
        if (base.resultType == ResultType.WHITE_LIST ||
            base.resultType == ResultType.BLACK_LIST ||
            base.isIdentityProfile
        ) {
            return currentCommunityResult(
                base.copy(
                    communityStatus = spamStatus,
                    communityNormalStatus = normalStatus,
                    communityDecision = CommunityDecision.NONE,
                    providerIsSpam = rawProviderSpam,
                    feedbackPhone = metadata.feedbackPhone,
                    feedbackTokenExpiresAt = metadata.feedbackTokenExpiresAt,
                    communityEpoch = backendResponse.communityEpoch,
                    communityReceivedAtElapsedMs = backendResponse.receivedAtElapsedMs,
                ),
            )
        }

        val allowByNormal = official && fresh && rawProviderSpam &&
            normalStatus == CommunityStatus.ACTIVE &&
            communityPreferences.trustNormalEnabled.value
        val blockBySpam = official && fresh && !rawProviderSpam &&
            spamStatus == CommunityStatus.ACTIVE &&
            communityPreferences.blockEnabled.value
        val decision = when {
            allowByNormal -> CommunityDecision.ALLOW_BY_NORMAL
            blockBySpam -> CommunityDecision.BLOCK_BY_SPAM
            else -> CommunityDecision.NONE
        }
        val shouldBlock = when (decision) {
            CommunityDecision.ALLOW_BY_NORMAL -> false
            CommunityDecision.BLOCK_BY_SPAM -> true
            CommunityDecision.NONE -> base.shouldBlock
        }
        val effectiveLabel = if (
            (rawProviderSpam || spamStatus == CommunityStatus.ACTIVE || normalStatus == CommunityStatus.ACTIVE) &&
            base.label.isBlank()
        ) {
            backendResponse.response.tag
        } else {
            base.label
        }

        return currentCommunityResult(
            base.copy(
                shouldBlock = shouldBlock,
                resultType = if (shouldBlock) ResultType.INTERCEPT else ResultType.PASS_BUT_NOTIFY,
                label = effectiveLabel,
                communityStatus = spamStatus,
                communityNormalStatus = normalStatus,
                communityDecision = decision,
                communityBlockCandidate = decision == CommunityDecision.BLOCK_BY_SPAM,
                providerIsSpam = rawProviderSpam,
                feedbackPhone = metadata.feedbackPhone,
                feedbackTokenExpiresAt = metadata.feedbackTokenExpiresAt,
                communityEpoch = backendResponse.communityEpoch,
                communityReceivedAtElapsedMs = backendResponse.receivedAtElapsedMs,
            ),
        )
    }

    private suspend fun buildProviderNetworkResult(
        backendResponse: BackendQueryResponse,
        localFallbackEntity: SpamNumberEntity?,
        localLocation: PhoneLocationInfo?,
        rawProviderSpam: Boolean,
        localCost: Long,
        networkCost: Long,
    ): CheckResult {
        val response = backendResponse.response
        val backendId = backendResponse.backendId
        // 在线归属地优先；若上游未返回归属地则由本地离线归属地库 0ms 补全。
        val effectiveLocation = response.data
            ?.takeIf { it.province.isNotBlank() || it.city.isNotBlank() }
            ?: localLocation
        val locationWhiteMatch = userListRepository.findWhiteListLocationMatch(effectiveLocation)
        if (locationWhiteMatch != null) {
            val label = locationWhiteMatch.remark
                ?: locationRuleLabel(locationWhiteMatch.phoneNumber)
            Log.i(TAG, "White list location hit")
            return CheckResult(
                shouldBlock = false,
                label = label,
                resultType = ResultType.WHITE_LIST,
                localCost = localCost,
                networkCost = networkCost,
                locationInfo = effectiveLocation,
                locationLookupAttempted = true,
                querySource = response.source,
                queryBackendId = backendId,
                feedbackToken = response.feedbackToken,
                providerIsSpam = rawProviderSpam,
            )
        }

        val locationBlackMatch = userListRepository.findBlackListLocationMatch(effectiveLocation)
        if (locationBlackMatch != null) {
            val label = locationBlackMatch.remark
                ?: locationRuleLabel(locationBlackMatch.phoneNumber)
            Log.i(TAG, "Black list location hit")
            return CheckResult(
                shouldBlock = true,
                label = label,
                resultType = ResultType.BLACK_LIST,
                localCost = localCost,
                networkCost = networkCost,
                locationInfo = effectiveLocation,
                locationLookupAttempted = true,
                forceBlock = locationBlackMatch.forceBlock,
                querySource = response.source,
                queryBackendId = backendId,
                feedbackToken = response.feedbackToken,
                providerIsSpam = rawProviderSpam,
            )
        }

        val tagBlackMatch = if (response.tag.isNotBlank()) {
            userListRepository.findBlackListTagMatch(response.tag)
        } else {
            null
        }
        if (tagBlackMatch != null) {
            Log.i(TAG, "Black list tag hit")
            return CheckResult(
                shouldBlock = true,
                label = response.tag,
                resultType = ResultType.BLACK_LIST,
                localCost = localCost,
                networkCost = networkCost,
                locationInfo = effectiveLocation,
                locationLookupAttempted = true,
                forceBlock = tagBlackMatch.forceBlock,
                querySource = response.source,
                queryBackendId = backendId,
                feedbackToken = response.feedbackToken,
                providerIsSpam = rawProviderSpam,
            )
        }

        if (response.source == HUB_IDENTITY_SOURCE) {
            return CheckResult(
                shouldBlock = false,
                label = response.tag,
                resultType = ResultType.PASS_BUT_NOTIFY,
                localCost = localCost,
                networkCost = networkCost,
                locationInfo = effectiveLocation,
                locationLookupAttempted = true,
                querySource = response.source,
                queryBackendId = backendId,
                feedbackToken = response.feedbackToken,
                isIdentityProfile = true,
                providerIsSpam = false,
            )
        }

        if (rawProviderSpam || response.isSpam) {
            val tagWhiteMatch = if (response.tag.isNotBlank()) {
                userListRepository.findWhiteListTagMatch(response.tag)
            } else {
                null
            }
            if (tagWhiteMatch != null) {
                Log.i(TAG, "White list tag hit")
                return CheckResult(
                    shouldBlock = false,
                    label = response.tag,
                    resultType = ResultType.WHITE_LIST,
                    localCost = localCost,
                    networkCost = networkCost,
                    locationInfo = effectiveLocation,
                    locationLookupAttempted = true,
                    querySource = response.source,
                    queryBackendId = backendId,
                    feedbackToken = response.feedbackToken,
                    providerIsSpam = rawProviderSpam,
                )
            }
            if (rawProviderSpam) {
                return CheckResult(
                    shouldBlock = true,
                    label = response.tag,
                    resultType = ResultType.INTERCEPT,
                    localCost = localCost,
                    networkCost = networkCost,
                    locationInfo = effectiveLocation,
                    locationLookupAttempted = true,
                    querySource = response.source,
                    queryBackendId = backendId,
                    feedbackToken = response.feedbackToken,
                    providerIsSpam = true,
                )
            }
        }

        // 服务端滚动升级兼容桥接：若在线返回空标签放行，而本地 mast.db 持有 pixel_text_hub 身份资料，保留机构名称展示。
        if (!response.isSpam && response.tag.isBlank() && localFallbackEntity?.source == HUB_IDENTITY_SOURCE) {
            return CheckResult(
                shouldBlock = false,
                label = localFallbackEntity.tag,
                resultType = ResultType.PASS_BUT_NOTIFY,
                localCost = localCost,
                networkCost = networkCost,
                locationInfo = effectiveLocation,
                locationLookupAttempted = true,
                querySource = response.source,
                queryBackendId = backendId,
                feedbackToken = response.feedbackToken,
                isIdentityProfile = true,
                providerIsSpam = false,
            )
        }

        return CheckResult(
            shouldBlock = false,
            label = response.tag.takeIf { it.isNotBlank() }.orEmpty(),
            resultType = ResultType.PASS_BUT_NOTIFY,
            localCost = localCost,
            networkCost = networkCost,
            locationInfo = effectiveLocation,
            locationLookupAttempted = true,
            querySource = response.source,
            queryBackendId = backendId,
            feedbackToken = response.feedbackToken,
            providerIsSpam = false,
        )
    }

    private fun networkTimeoutMs(): Long {
        return prefs.getInt(
            SettingViewModel.KEY_NETWORK_TIMEOUT,
            SettingViewModel.DEFAULT_NETWORK_TIMEOUT_SECONDS
        ).coerceIn(
            SettingViewModel.MIN_NETWORK_TIMEOUT_SECONDS,
            SettingViewModel.MAX_NETWORK_TIMEOUT_SECONDS
        ) * 1000L
    }

    private fun locationRuleLabel(value: String): String {
        return "Location: $value"
    }

    private fun buildNetworkFailureResult(
        exception: Exception,
        localCost: Long,
        networkCost: Long,
        localLocation: PhoneLocationInfo? = null,
    ): CheckResult {
        val resultType = classifyNetworkFailure(exception)
        val apiError = exception as? QueryApiException
        Log.w(
            TAG,
            "Network query failed: category=${networkFailureCategory(resultType)}, " +
                "http=${apiError?.code}, code=${apiError?.errorCode}, " +
                "request_id=${apiError?.requestId}, cost=${networkCost}ms",
        )
        return CheckResult(
            shouldBlock = false,
            label = "",
            resultType = resultType,
            localCost = localCost,
            networkCost = networkCost,
            locationInfo = localLocation,
            locationLookupAttempted = true,
        )
    }

    /** 只返回稳定错误分类，禁止把 URL、Token、Header 或响应正文写入日志。 */
    private fun networkFailureCategory(resultType: ResultType): String = when (resultType) {
        ResultType.NETWORK_TIMEOUT -> "timeout"
        ResultType.NETWORK_RATE_LIMITED -> "rate_limited"
        ResultType.NETWORK_SERVER_ERROR -> "server_response"
        ResultType.NETWORK_INVALID_REQUEST -> "invalid_request"
        ResultType.NETWORK_AUTH_ERROR -> "authentication"
        ResultType.NETWORK_INVALID_RESPONSE -> "invalid_response"
        ResultType.NETWORK_UPSTREAM_TIMEOUT -> "upstream_timeout"
        ResultType.NETWORK_UPSTREAM_UNAVAILABLE -> "upstream_unavailable"
        ResultType.NETWORK_FEEDBACK_ERROR -> "feedback_token"
        ResultType.NETWORK_CONNECTION_ERROR -> "network"
        ResultType.QUERY_SERVICE_UNAVAILABLE -> "backend_blocked"
        else -> "unexpected"
    }

    private data class QueryReuseKey(
        val phone: String,
        val backendId: String?,
        val activationId: Long?,
        val timeoutMs: Long,
        val communityEpoch: Long,
        val blockSpam: Boolean,
        val trustNormal: Boolean,
        val spamThreshold: Int?,
        val normalThreshold: Int?,
    )

    private data class NetworkAttempt(
        val result: Result<BackendQueryResponse>,
        val costMs: Long,
    )

    private data class ReusedNetworkAttempt(
        val attempt: NetworkAttempt,
        val reused: Boolean,
    )

    private data class CachedNetworkAttempt(
        val attempt: NetworkAttempt,
        val completedAtElapsedMs: Long,
    )

    private sealed interface ReuseLookup {
        data class Completed(val attempt: NetworkAttempt) : ReuseLookup
        data class InFlight(
            val deferred: Deferred<NetworkAttempt>,
            val joined: Boolean,
        ) : ReuseLookup
        data class Direct(
            val snapshot: QueryBackendSnapshot?,
            val timeoutMs: Long,
            val communityOptions: QueryCommunityOptions?,
        ) : ReuseLookup
    }
}
