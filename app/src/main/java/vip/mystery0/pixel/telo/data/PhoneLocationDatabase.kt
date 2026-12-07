package vip.mystery0.pixel.telo.data

import androidx.room.Database
import androidx.room.RoomDatabase
import vip.mystery0.pixel.telo.data.dao.PhoneLocationDao
import vip.mystery0.pixel.telo.data.entity.LocationMetadataEntity
import vip.mystery0.pixel.telo.data.entity.PhonePrefixEntity
import vip.mystery0.pixel.telo.data.entity.PhoneRegionEntity

@Database(
    entities = [
        LocationMetadataEntity::class,
        PhoneRegionEntity::class,
        PhonePrefixEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class PhoneLocationDatabase : RoomDatabase() {
    abstract fun phoneLocationDao(): PhoneLocationDao
}
