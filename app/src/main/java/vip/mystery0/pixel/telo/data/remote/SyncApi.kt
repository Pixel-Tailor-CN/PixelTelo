package vip.mystery0.pixel.telo.data.remote

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import retrofit2.http.GET
import retrofit2.http.Query

@Serializable
data class SyncResponse(
    @SerialName("has_update")
    val hasUpdate: Boolean = false,
    @SerialName("latest_version")
    val latestVersion: String = "",
    @SerialName("download_url")
    val downloadUrl: String = "",
    @SerialName("size_bytes")
    val sizeBytes: Long = 0,
    @SerialName("checksum")
    val checksum: String = "",
    @SerialName("row_count")
    val rowCount: Long = 0,
)

@Serializable
data class LocationSyncResponse(
    @SerialName("has_update")
    val hasUpdate: Boolean = false,
    @SerialName("latest_version")
    val latestVersion: String = "",
    @SerialName("download_url")
    val downloadUrl: String = "",
    @SerialName("size_bytes")
    val sizeBytes: Long = 0,
    @SerialName("checksum")
    val checksum: String = "",
    @SerialName("row_count")
    val rowCount: Long = 0,
    @SerialName("region_count")
    val regionCount: Long = 0,
)

@Serializable
data class SyncV2Response(
    @SerialName("spam_db")
    val spamDb: SyncResponse = SyncResponse(),
    @SerialName("location_db")
    val locationDb: LocationSyncResponse = LocationSyncResponse(),
)

interface SyncApi {
    @GET("api/v1/sync/check")
    suspend fun checkUpdate(@Query("current_version") currentVersion: String): SyncResponse

    @GET("api/v2/sync/check")
    suspend fun checkUpdateV2(
        @Query("spam_version") spamVersion: String,
        @Query("location_version") locationVersion: String,
    ): SyncV2Response
}
