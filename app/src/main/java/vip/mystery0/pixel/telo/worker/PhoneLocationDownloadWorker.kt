package vip.mystery0.pixel.telo.worker

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import vip.mystery0.pixel.telo.data.repository.PhoneLocationRepository

/** 离线归属地数据库的普通持久化下载任务，不申请前台服务权限。 */
class PhoneLocationDownloadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params), KoinComponent {
    private val repository: PhoneLocationRepository by inject()
    private val prefs: SharedPreferences by inject()

    override suspend fun doWork(): Result {
        val url = inputData.getString(PhoneLocationDownloadScheduler.KEY_DOWNLOAD_URL) ?: return Result.failure()
        val checksum = inputData.getString(PhoneLocationDownloadScheduler.KEY_CHECKSUM) ?: return Result.failure()
        val version = inputData.getString(PhoneLocationDownloadScheduler.KEY_VERSION) ?: return Result.failure()
        return try {
            if (inputData.getBoolean(PhoneLocationDownloadScheduler.KEY_AUTOMATIC, false)) {
                val currentVersion = repository.getCurrentVersion()
                if (!OfflineDatabaseUpdateScheduler.isAutomaticDownloadEnabled(prefs) ||
                    (currentVersion == version && repository.isDatabaseReady.value)
                ) {
                    Log.i("PhoneLocDownloadWorker", "Automatic location database download skipped")
                    return Result.success(workDataOf(PhoneLocationDownloadScheduler.KEY_SKIPPED to true))
                }
            }
            setProgress(workDataOf(PhoneLocationDownloadScheduler.KEY_PROGRESS to 0))
            val installed = repository.downloadAndInstallWithProgress(
                downloadUrl = url,
                expectedChecksum = checksum,
                expectedSize = inputData.getLong(PhoneLocationDownloadScheduler.KEY_SIZE_BYTES, 0),
                expectedVersion = version,
                expectedRowCount = inputData.getLong(PhoneLocationDownloadScheduler.KEY_ROW_COUNT, 0),
                expectedRegionCount = inputData.getLong(PhoneLocationDownloadScheduler.KEY_REGION_COUNT, 0),
                onStage = { stage ->
                    setProgress(
                        workDataOf(
                            PhoneLocationDownloadScheduler.KEY_STAGE to stage,
                            PhoneLocationDownloadScheduler.KEY_PROGRESS to 99,
                        ),
                    )
                },
            ) { progress ->
                setProgressAsync(workDataOf(PhoneLocationDownloadScheduler.KEY_PROGRESS to progress))
            }
            if (installed) Result.success(workDataOf(PhoneLocationDownloadScheduler.KEY_PROGRESS to 100))
            else Result.failure()
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            Log.w("PhoneLocDownloadWorker", "Location database download failed: category=${exception.javaClass.simpleName}")
            Result.failure()
        }
    }
}
