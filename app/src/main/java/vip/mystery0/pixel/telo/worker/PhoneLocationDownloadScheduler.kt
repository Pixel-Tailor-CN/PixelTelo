package vip.mystery0.pixel.telo.worker

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import vip.mystery0.pixel.telo.data.remote.LocationSyncResponse

/** 离线归属地数据库的持久化下载调度器，与骚扰库下载队列独立，避免互相取消。 */
object PhoneLocationDownloadScheduler {
    private const val UNIQUE_WORK_NAME = "phone_location_database_download"
    internal const val KEY_DOWNLOAD_URL = "download_url"
    internal const val KEY_CHECKSUM = "checksum"
    internal const val KEY_SIZE_BYTES = "size_bytes"
    internal const val KEY_VERSION = "version"
    internal const val KEY_ROW_COUNT = "row_count"
    internal const val KEY_REGION_COUNT = "region_count"
    internal const val KEY_AUTOMATIC = "automatic"
    const val KEY_SKIPPED = "skipped"
    const val KEY_PROGRESS = "progress"
    const val KEY_STAGE = "stage"
    private const val REQUEST_SEQUENCE_TAG = "phone_location_download_sequence:"
    private val commandMutex = Mutex()

    fun latestWork(workInfos: List<WorkInfo>): WorkInfo? = workInfos.maxWithOrNull(
        compareBy<WorkInfo> { !it.state.isFinished }
            .thenBy { requestSequence(it) }
            .thenBy { it.id.toString() },
    )

    private fun requestSequence(work: WorkInfo): Long = work.tags.firstNotNullOfOrNull { tag ->
        tag.takeIf { it.startsWith(REQUEST_SEQUENCE_TAG) }
            ?.removePrefix(REQUEST_SEQUENCE_TAG)?.toLongOrNull()
    } ?: 0L

    fun observe(context: Context): Flow<List<WorkInfo>> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(UNIQUE_WORK_NAME)

    suspend fun cancel(context: Context) = withContext(Dispatchers.IO) {
        commandMutex.withLock {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_NAME).result.get()
        }
        Unit
    }

    suspend fun enqueue(context: Context, update: LocationSyncResponse, automatic: Boolean = false) =
        withContext(Dispatchers.IO) {
            require(update.downloadUrl.length in 1..4096)
            require(update.checksum.length == 64)
            require(update.latestVersion.length in 1..128)
            commandMutex.withLock {
                val workManager = WorkManager.getInstance(context)
                val existing = workManager.getWorkInfosForUniqueWork(UNIQUE_WORK_NAME).get()
                if (existing.any { !it.state.isFinished }) return@withLock
                val sequence = Math.addExact(existing.maxOfOrNull(::requestSequence) ?: 0L, 1L)
                val request = OneTimeWorkRequestBuilder<PhoneLocationDownloadWorker>()
                    .addTag("$REQUEST_SEQUENCE_TAG$sequence")
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setInputData(
                        workDataOf(
                            KEY_DOWNLOAD_URL to update.downloadUrl,
                            KEY_CHECKSUM to update.checksum,
                            KEY_SIZE_BYTES to update.sizeBytes,
                            KEY_VERSION to update.latestVersion,
                            KEY_ROW_COUNT to update.rowCount,
                            KEY_REGION_COUNT to update.regionCount,
                            KEY_AUTOMATIC to automatic,
                        ),
                    )
                    .build()
                workManager.enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, request).result.get()
            }
            Unit
        }
}
