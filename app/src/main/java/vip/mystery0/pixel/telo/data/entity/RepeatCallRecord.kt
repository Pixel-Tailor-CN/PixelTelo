package vip.mystery0.pixel.telo.data.entity

import androidx.room.Entity
import androidx.room.Index

/** 每种模式只保留同一归一化号码最近一次参与判定的时间。 */
@Entity(
    tableName = "repeat_call_records",
    primaryKeys = ["scope", "normalizedPhoneNumber"],
    indices = [Index(value = ["scope", "lastCallTime"])],
)
data class RepeatCallRecord(
    val scope: String,
    val normalizedPhoneNumber: String,
    val lastCallTime: Long,
    val policyGeneration: Long,
)
