package vip.mystery0.pixel.telo.data.model

import java.time.Instant

/** 社区结果独立于 Provider 标签与本地备注，未知值不能成为拦截或放行覆盖依据。 */
enum class CommunityStatus(val storageValue: String) {
    UNKNOWN("unknown"), ACTIVE("active"), INACTIVE("inactive"), UNAVAILABLE("unavailable")
}

fun CommunityStatus.toStorageValue(): String = storageValue
fun parseCommunityStatus(value: String?): CommunityStatus =
    CommunityStatus.entries.firstOrNull { it.storageValue == value } ?: CommunityStatus.UNKNOWN

/** 社区投票方向：骚扰标记或误报正常纠错。 */
enum class CommunityVoteKind(val storageValue: String) {
    SPAM("spam"), NORMAL("normal"), UNKNOWN("unknown")
}

fun parseCommunityVoteKind(value: String?): CommunityVoteKind = when (value) {
    "spam", null, "" -> CommunityVoteKind.SPAM
    "normal" -> CommunityVoteKind.NORMAL
    else -> CommunityVoteKind.UNKNOWN
}

/** 服务端三重决策对本次查询应用的社区覆盖结论。 */
enum class CommunityDecision(val storageValue: String) {
    NONE("none"),
    BLOCK_BY_SPAM("block_by_spam"),
    ALLOW_BY_NORMAL("allow_by_normal"),
}

fun CommunityDecision.toStorageValue(): String = storageValue
fun parseCommunityDecision(value: String?): CommunityDecision =
    CommunityDecision.entries.firstOrNull { it.storageValue == value } ?: CommunityDecision.NONE

/** 本地记录已成功提交的社区投票方向，仅用于详情状态提示，不参与备份。 */
enum class SubmittedReportKind(val storageValue: String) {
    NONE("none"), SPAM("spam"), NORMAL("normal")
}

fun SubmittedReportKind.toStorageValue(): String = storageValue
fun parseSubmittedReportKind(value: String?): SubmittedReportKind =
    SubmittedReportKind.entries.firstOrNull { it.storageValue == value } ?: SubmittedReportKind.NONE

enum class ReportTokenState(val storageValue: String) {
    UNKNOWN("unknown"), ACCEPTED("accepted"), USED("used"), EXPIRED("expired"), INVALID("invalid")
}

fun ReportTokenState.toStorageValue(): String = storageValue
fun parseReportTokenState(value: String?): ReportTokenState =
    ReportTokenState.entries.firstOrNull { it.storageValue == value } ?: ReportTokenState.UNKNOWN

enum class CommunityReportStatus { ACTIVE, WITHDRAWN, INVALIDATED, UNKNOWN }

data class CommunityReport(
    val reportId: String,
    val phone: String,
    val status: CommunityReportStatus,
    val reportedAt: Instant,
    val withdrawnAt: Instant?,
    val communityStatus: CommunityStatus,
    val invalidatedAt: Instant? = null,
    val kind: CommunityVoteKind = CommunityVoteKind.SPAM,
    val communityNormalStatus: CommunityStatus = CommunityStatus.UNKNOWN,
) {
    val canWithdraw: Boolean
        get() = status == CommunityReportStatus.ACTIVE && withdrawnAt == null && invalidatedAt == null

    // 作废不授予删除权限；未知状态不推断动作，已撤回后作废的历史仍可删除。
    val canDelete: Boolean
        get() = withdrawnAt != null &&
            (status == CommunityReportStatus.WITHDRAWN || status == CommunityReportStatus.INVALIDATED)
}

data class CommunityReportPage(val items: List<CommunityReport>, val nextCursor: String?)
data class CommunitySubmission(val report: CommunityReport, val created: Boolean)

sealed interface ReportResult<out T> {
    data class Success<T>(val value: T) : ReportResult<T>
    data class Failure(val reason: ReportFailure) : ReportResult<Nothing>
}

data class ReportFailure(
    val kind: ReportFailureKind,
    val retryAfterMillis: Long? = null,
    val mayHaveCommitted: Boolean = false,
)

enum class ReportFailureKind {
    INVALID_REQUEST, INVALID_TOKEN, EXPIRED_TOKEN, USED_TOKEN, DEVICE_BLOCKED,
    TARGET_NOT_SPAM, DIRECTION_CONFLICT, NOT_WITHDRAWN, NOT_FOUND,
    RATE_LIMITED, UNAVAILABLE, UNSUPPORTED, NETWORK, INVALID_RESPONSE, IDENTITY_UNAVAILABLE,
    LOCAL_STATE, INTERNAL,
}
