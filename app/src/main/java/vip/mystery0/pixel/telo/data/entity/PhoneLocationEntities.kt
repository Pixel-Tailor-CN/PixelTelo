package vip.mystery0.pixel.telo.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "metadata")
data class LocationMetadataEntity(
    @PrimaryKey
    val key: String,
    val value: String,
)

@Entity(
    tableName = "regions",
    indices = [Index(value = ["area_zone"], name = "index_regions_area_zone")],
)
data class PhoneRegionEntity(
    @PrimaryKey
    val id: Int,
    val province: String,
    val city: String,
    @ColumnInfo(name = "zip_code")
    val zipCode: String,
    @ColumnInfo(name = "area_zone")
    val areaZone: String,
)

@Entity(tableName = "phone_prefixes")
data class PhonePrefixEntity(
    @PrimaryKey
    val prefix: Int,
    @ColumnInfo(name = "region_id")
    val regionId: Int,
    @ColumnInfo(name = "card_type")
    val cardType: Int,
)

data class PhonePrefixLookupRow(
    val province: String,
    val city: String,
    @ColumnInfo(name = "zip_code")
    val zipCode: String,
    @ColumnInfo(name = "area_zone")
    val areaZone: String,
    @ColumnInfo(name = "card_type")
    val cardType: Int,
)
