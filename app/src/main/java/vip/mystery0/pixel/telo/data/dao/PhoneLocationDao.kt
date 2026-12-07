package vip.mystery0.pixel.telo.data.dao

import androidx.room.Dao
import androidx.room.Query
import vip.mystery0.pixel.telo.data.entity.PhonePrefixLookupRow
import vip.mystery0.pixel.telo.data.entity.PhoneRegionEntity

@Dao
interface PhoneLocationDao {
    @Query("SELECT value FROM metadata WHERE key = 'version' LIMIT 1")
    suspend fun getVersion(): String?

    @Query("SELECT COUNT(*) FROM phone_prefixes")
    suspend fun getPrefixCount(): Long

    @Query("SELECT COUNT(*) FROM regions")
    suspend fun getRegionCount(): Long

    @Query(
        """
        SELECT r.province, r.city, r.zip_code, r.area_zone, p.card_type
        FROM phone_prefixes p
        INNER JOIN regions r ON r.id = p.region_id
        WHERE p.prefix = :prefix
        LIMIT 1
        """
    )
    suspend fun findByPrefix(prefix: Int): PhonePrefixLookupRow?

    @Query("SELECT * FROM regions WHERE area_zone = :areaZone LIMIT 1")
    suspend fun findByAreaZone(areaZone: String): PhoneRegionEntity?
}
