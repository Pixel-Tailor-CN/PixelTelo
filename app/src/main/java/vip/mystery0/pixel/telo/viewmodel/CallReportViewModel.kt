package vip.mystery0.pixel.telo.viewmodel

import android.content.SharedPreferences
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import vip.mystery0.pixel.telo.data.PhoneNumberRuleMatcher
import vip.mystery0.pixel.telo.data.entity.ResultType
import vip.mystery0.pixel.telo.data.model.*
import vip.mystery0.pixel.telo.data.query.OFFICIAL_BACKEND_ID
import vip.mystery0.pixel.telo.data.query.QueryBackendProvider
import vip.mystery0.pixel.telo.data.query.QueryBackendType
import vip.mystery0.pixel.telo.data.repository.BlockedCallRepository
import vip.mystery0.pixel.telo.data.repository.CommunityReportRepository
import vip.mystery0.pixel.telo.data.repository.ContactPresence
import vip.mystery0.pixel.telo.data.repository.ContactRepository
import vip.mystery0.pixel.telo.data.repository.normalVoteEligible
import vip.mystery0.pixel.telo.data.repository.reportEligibility

/** 详情上报与误报正常纠错状态，不包含认证凭据，与质量反馈状态机分离。 */
data class CallReportUiState(
    val callId: Long? = null,
    val phone: String = "",
    val loading: Boolean = false,
    val submitting: Boolean = false,
    val accepted: Boolean = false,
    val submittedKind: SubmittedReportKind = SubmittedReportKind.NONE,
    val canVoteNormal: Boolean = false,
    val canVoteSpam: Boolean = false,
    val offlineFallbackApplied: Boolean = false,
    val isOfficialIdentity: Boolean = false,
    val isContactNumber: Boolean = false,
    val isLegacyOrRestoredRecord: Boolean = false,
    val canRetryForToken: Boolean = false,
    val eligibility: ReportFailure? = null,
    val failure: ReportFailure? = null,
)

class CallReportViewModel : ViewModel(), KoinComponent {
    private val calls: BlockedCallRepository by inject()
    private val reports: CommunityReportRepository by inject()
    private val contactRepository: ContactRepository by inject()
    private val backendProvider: QueryBackendProvider by inject()
    private val prefs: SharedPreferences by inject()
    private val _state = MutableStateFlow(CallReportUiState())
    val state = _state.asStateFlow()
    private var observer: Job? = null
    private var submission: Job? = null
    private var generation = 0L
    private var token: String? = null

    fun open(callId: Long) {
        if (_state.value.callId == callId && observer?.isActive == true) return
        close()
        val targetGeneration = generation
        _state.value = CallReportUiState(callId = callId, loading = true)
        observer = viewModelScope.launch {
            try {
                calls.observeById(callId).collect { call ->
                    if (generation != targetGeneration) return@collect
                    if (call == null) {
                        submission?.cancel()
                        _state.value = CallReportUiState(eligibility = ReportFailure(ReportFailureKind.NOT_FOUND))
                    } else {
                        val changed = token != call.feedbackToken
                        if (changed) submission?.cancel()
                        token = call.feedbackToken
                        val normalEligible = normalVoteEligible(call)
                        val providerMarkedSpam = call.providerIsSpam ||
                            (call.queryBackendId == "official" && call.resultType == ResultType.INTERCEPT && !call.communityBlockApplied)
                        val officialReady = backendProvider.snapshot()?.type == QueryBackendType.OFFICIAL
                        val onlineEnabled = !prefs.getBoolean(SettingViewModel.KEY_NO_NETWORK_QUERY, false)
                        val isOfficialIdentity = call.querySource == "pixel_text_hub"
                        val isContactNumber = call.feedbackToken.isNullOrBlank() &&
                            contactRepository.contactPresence(call.phoneNumber) == ContactPresence.CONTACT
                        val eligibleBackendForRetry = call.queryBackendId == null ||
                            call.queryBackendId == OFFICIAL_BACKEND_ID
                        val canRetryToken = call.feedbackToken.isNullOrBlank() &&
                            eligibleBackendForRetry &&
                            !isOfficialIdentity &&
                            !isContactNumber &&
                            officialReady &&
                            onlineEnabled &&
                            call.resultType != ResultType.WHITE_LIST &&
                            call.resultType != ResultType.BLACK_LIST &&
                            !PhoneNumberRuleMatcher.isExplicitInternational(call.phoneNumber)
                        val isLegacyOrRestored = !call.offlineFallbackApplied &&
                            (call.queryBackendId == OFFICIAL_BACKEND_ID || call.resultType == ResultType.PASS)

                        _state.value = _state.value.copy(
                            callId = callId,
                            phone = call.phoneNumber,
                            loading = false,
                            submitting = if (changed) false else _state.value.submitting,
                            accepted = parseReportTokenState(call.reportTokenState) == ReportTokenState.ACCEPTED,
                            submittedKind = parseSubmittedReportKind(call.reportSubmittedKind),
                            canVoteNormal = normalEligible,
                            canVoteSpam = !providerMarkedSpam,
                            offlineFallbackApplied = call.offlineFallbackApplied,
                            isOfficialIdentity = isOfficialIdentity,
                            isContactNumber = isContactNumber,
                            isLegacyOrRestoredRecord = isLegacyOrRestored,
                            canRetryForToken = canRetryToken,
                            eligibility = reportEligibility(call),
                            failure = if (changed) null else _state.value.failure,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (generation == targetGeneration) _state.value = _state.value.copy(
                    loading = false, eligibility = ReportFailure(ReportFailureKind.LOCAL_STATE),
                )
            }
        }
    }

    fun submit(voteKind: CommunityVoteKind? = null) {
        val current = _state.value
        val id = current.callId ?: return
        if (current.loading || current.submitting || current.eligibility != null) return
        val effectiveKind = voteKind ?: if (current.canVoteNormal) {
            CommunityVoteKind.NORMAL
        } else {
            CommunityVoteKind.SPAM
        }
        val target = generation
        val expectedToken = token
        _state.value = current.copy(submitting = true, failure = null)
        submission = viewModelScope.launch {
            try {
                val result = if (effectiveKind == CommunityVoteKind.NORMAL) {
                    reports.submitNormal(id)
                } else {
                    reports.submit(id)
                }
                if (generation != target || token != expectedToken) return@launch
                _state.value = when (result) {
                    is ReportResult.Success -> _state.value.copy(
                        submitting = false,
                        accepted = true,
                        submittedKind = if (effectiveKind == CommunityVoteKind.NORMAL) {
                            SubmittedReportKind.NORMAL
                        } else {
                            SubmittedReportKind.SPAM
                        },
                    )

                    is ReportResult.Failure -> _state.value.copy(submitting = false, failure = result.reason)
                }
            } finally {
                if (generation == target && token == expectedToken) {
                    _state.value = _state.value.copy(submitting = false)
                }
            }
        }
    }

    fun close() {
        generation++
        observer?.cancel()
        submission?.cancel()
        token = null
        _state.value = CallReportUiState()
    }
}
