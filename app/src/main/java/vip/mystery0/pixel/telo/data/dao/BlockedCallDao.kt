package vip.mystery0.pixel.telo.data.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import androidx.paging.PagingSource
import kotlinx.coroutines.flow.Flow
import vip.mystery0.pixel.telo.data.entity.BlockedCall

/** 单个 source 在统计窗口内的查询质量统计 */
data class QuerySourceQuality(
    val source: String,
    /** 联网查询命中的去重号码数 */
    val phoneCount: Int,
    /** 用户标记“结果不准确”的记录数 */
    val negativeCount: Int,
)

@Dao
interface BlockedCallDao {
    @Query("SELECT * FROM blocked_calls ORDER BY blockTime DESC")
    fun getPagingSource(): PagingSource<Int, BlockedCall>

    @Query("""
        SELECT * FROM blocked_calls
        WHERE (:query = '' OR instr(replace(replace(replace(replace(replace(replace(phoneNumber,
            ' ', ''), '-', ''), '(', ''), ')', ''), '+', ''), '.', ''), :query) > 0)
        AND resultType IN (:resultTypes)
        ORDER BY blockTime DESC, id DESC
    """)
    fun getFilteredPagingSource(query: String, resultTypes: List<String>): PagingSource<Int, BlockedCall>

    @Query("SELECT * FROM blocked_calls")
    suspend fun getAllSnapshot(): List<BlockedCall>

    @Query("SELECT COUNT(*) FROM blocked_calls")
    fun observeCount(): Flow<Int>

    @Query("SELECT * FROM blocked_calls WHERE phoneNumber = :phoneNumber AND blockTime = :blockTime LIMIT 1")
    suspend fun findByKey(phoneNumber: String, blockTime: Long): BlockedCall?

    @Query("SELECT * FROM blocked_calls WHERE id = :id LIMIT 1")
    suspend fun findById(id: Long): BlockedCall?

    /**
     * 按目标 Backend 和 source 统计自 since 以来联网命中的去重号码数与指定反馈状态的记录数。
     * v9 前记录没有 Backend 归属，只在查看官方 Backend 时作为 legacy official 数据计入。
     */
    @Query(
        """
        SELECT querySource AS source,
               COUNT(DISTINCT phoneNumber) AS phoneCount,
               SUM(CASE WHEN feedbackStatus = :negativeStatus THEN 1 ELSE 0 END) AS negativeCount
        FROM blocked_calls
        WHERE blockTime >= :since
          AND querySource IS NOT NULL
          AND (
              queryBackendId = :backendId
              OR (queryBackendId IS NULL AND :backendId = :officialBackendId)
          )
        GROUP BY querySource
        """
    )
    suspend fun getSourceQualityStats(
        since: Long,
        backendId: String,
        officialBackendId: String,
        negativeStatus: String,
    ): List<QuerySourceQuality>

    /** 统计自 since 之后、指定结果类型的拦截记录数量（resultType 按枚举 name 存储） */
    @Query("SELECT COUNT(*) FROM blocked_calls WHERE blockTime > :since AND resultType IN (:resultTypes)")
    suspend fun countByResultTypesSince(since: Long, resultTypes: List<String>): Int

    @Insert
    suspend fun insert(blockedCall: BlockedCall): Long

    @Update
    suspend fun update(blockedCall: BlockedCall)

    /**
     * 仅当反馈归属、Token 与状态仍和调用方读取时一致，才局部更新反馈字段。
     *
     * `IS` 提供 null-safe 比较，避免旧实体在 retry 写入新 Backend 后整行覆盖最新归属。
     */
    @Query(
        """
        UPDATE blocked_calls
        SET feedbackToken = :newFeedbackToken,
            feedbackStatus = :newFeedbackStatus
        WHERE id = :id
          AND queryBackendId IS :expectedQueryBackendId
          AND feedbackToken IS :expectedFeedbackToken
          AND feedbackStatus = :expectedFeedbackStatus
        """
    )
    suspend fun compareAndSetFeedbackState(
        id: Long,
        expectedQueryBackendId: String?,
        expectedFeedbackToken: String?,
        expectedFeedbackStatus: String,
        newFeedbackToken: String?,
        newFeedbackStatus: String,
    ): Int

    @Query("SELECT * FROM blocked_calls WHERE id = :id LIMIT 1")
    fun observeById(id: Long): Flow<BlockedCall?>

    /** 同一复用 Token 的用途状态一起更新，但不覆盖新 Token 或原质量反馈。 */
    @Query(
        "UPDATE blocked_calls SET reportTokenState = :state, reportSubmittedKind = :submittedKind " +
            "WHERE queryBackendId = 'official' AND feedbackToken = :token"
    )
    suspend fun updateReportTokenState(token: String, state: String, submittedKind: String): Int

    @Query("UPDATE blocked_calls SET reportTokenState = 'unknown', reportSubmittedKind = 'none'")
    suspend fun clearReportTokenStates()

    @Query("UPDATE blocked_calls SET remark = :remark, label = :label WHERE id = :id")
    suspend fun updateRemark(id: Long, remark: String, label: String)

    /** 只回写查询元数据，保留当时的社区处置、用户备注及同 Token 的消费状态。 */
    @Query("""
        UPDATE blocked_calls SET
            province = COALESCE(:province, province), city = COALESCE(:city, city),
            querySource = :source,
            providerIsSpam = :providerIsSpam,
            communityStatus = CASE WHEN communityStatus = 'unknown' THEN :communityStatus ELSE communityStatus END,
            communityNormalStatus = CASE WHEN communityNormalStatus = 'unknown'
                THEN :communityNormalStatus ELSE communityNormalStatus END,
            feedbackStatus = CASE WHEN feedbackToken IS :token AND queryBackendId IS :backendId
                THEN feedbackStatus ELSE :feedbackStatus END,
            reportTokenState = CASE WHEN feedbackToken IS :token AND queryBackendId IS :backendId
                THEN reportTokenState ELSE 'unknown' END,
            reportSubmittedKind = CASE WHEN feedbackToken IS :token AND queryBackendId IS :backendId
                THEN reportSubmittedKind ELSE 'none' END,
            queryBackendId = :backendId, feedbackToken = :token,
            feedbackPhone = :phone, feedbackTokenExpiresAt = :expiresAt
        WHERE id = :id AND queryBackendId IS :expectedBackendId AND feedbackToken IS :expectedToken
    """)
    suspend fun attachQueryMetadata(
        id: Long, expectedBackendId: String?, expectedToken: String?,
        backendId: String, source: String?, token: String?, feedbackStatus: String,
        phone: String?, expiresAt: Long?, province: String?, city: String?,
        providerIsSpam: Boolean, communityStatus: String, communityNormalStatus: String,
    ): Int

    @Delete
    suspend fun delete(blockedCall: BlockedCall)

    @Query("DELETE FROM blocked_calls")
    suspend fun deleteAll()
}
