package vip.mystery0.pixel.telo.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import vip.mystery0.pixel.telo.data.entity.RepeatCallRecord

@Dao
interface RepeatCallRecordDao {
    @Query("SELECT * FROM repeat_call_records ORDER BY scope, lastCallTime, rowid")
    suspend fun loadAll(): List<RepeatCallRecord>

    // REPLACE 刷新 rowid，使同一毫秒内的淘汰顺序与内存登记顺序一致。
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun replace(record: RepeatCallRecord)

    @Query(
        """
        DELETE FROM repeat_call_records WHERE scope = :scope
        AND (policyGeneration != :generation OR lastCallTime NOT BETWEEN :start AND :end)
        """
    )
    suspend fun deleteInvalid(scope: String, generation: Long, start: Long, end: Long)

    @Query(
        """
        DELETE FROM repeat_call_records WHERE rowid IN (
            SELECT rowid FROM repeat_call_records WHERE scope = :scope
            ORDER BY lastCallTime DESC, rowid DESC LIMIT -1 OFFSET :capacity
        )
        """
    )
    suspend fun trim(scope: String, capacity: Int)

    @Transaction
    suspend fun save(record: RepeatCallRecord, start: Long, cleanupEnd: Long, capacity: Int) {
        replace(record)
        deleteInvalid(record.scope, record.policyGeneration, start, cleanupEnd)
        trim(record.scope, capacity)
    }
}
