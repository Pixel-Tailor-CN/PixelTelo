package vip.mystery0.pixel.telo.data.query

import java.time.Instant
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import vip.mystery0.pixel.telo.data.model.CommunityDecision
import vip.mystery0.pixel.telo.data.model.CommunityStatus
import vip.mystery0.pixel.telo.data.model.parseCommunityDecision
import vip.mystery0.pixel.telo.data.remote.QueryResponse

data class CommunityQueryMetadata(
    val status: CommunityStatus,
    val normalStatus: CommunityStatus = CommunityStatus.UNKNOWN,
    val decision: CommunityDecision = CommunityDecision.NONE,
    val providerIsSpam: Boolean? = null,
    val feedbackPhone: String?,
    val feedbackTokenExpiresAt: Long?,
)

/** 新增字段单独容错，不能因可选增强损坏而拒绝原本有效的查询结果。 */
fun decodeCommunityQueryMetadata(response: QueryResponse, official: Boolean): CommunityQueryMetadata {
    if (!official) {
        return CommunityQueryMetadata(
            status = CommunityStatus.UNKNOWN,
            feedbackPhone = null,
            feedbackTokenExpiresAt = null,
        )
    }
    val community = response.community
    val obj = community as? JsonObject
    val rawStatus = (obj?.get("status") as? JsonPrimitive)?.takeIf { it.isString }?.content
    val status = when {
        community == null || community == JsonNull -> CommunityStatus.UNKNOWN
        rawStatus == "active" -> CommunityStatus.ACTIVE
        rawStatus == "inactive" -> CommunityStatus.INACTIVE
        else -> CommunityStatus.UNAVAILABLE
    }
    val rawNormalStatus = (obj?.get("normal_status") as? JsonPrimitive)?.takeIf { it.isString }?.content
    val normalStatus = when {
        community == null || community == JsonNull || rawNormalStatus == null -> CommunityStatus.UNKNOWN
        rawNormalStatus == "active" -> CommunityStatus.ACTIVE
        rawNormalStatus == "inactive" -> CommunityStatus.INACTIVE
        else -> CommunityStatus.UNAVAILABLE
    }
    val rawDecision = (obj?.get("decision") as? JsonPrimitive)?.takeIf { it.isString }?.content
    val decision = parseCommunityDecision(rawDecision)
    val providerIsSpam = (obj?.get("provider_is_spam") as? JsonPrimitive)
        ?.takeUnless { it.isString }
        ?.booleanOrNull

    val tokenPresent = !response.feedbackToken.isNullOrBlank()
    val expiry = (response.feedbackTokenExpiresAt as? JsonPrimitive)?.takeIf { it.isString }
        ?.content?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
    return CommunityQueryMetadata(
        status = status,
        normalStatus = normalStatus,
        decision = decision,
        providerIsSpam = providerIsSpam,
        feedbackPhone = response.phone.takeIf { tokenPresent },
        feedbackTokenExpiresAt = expiry.takeIf { tokenPresent },
    )
}
