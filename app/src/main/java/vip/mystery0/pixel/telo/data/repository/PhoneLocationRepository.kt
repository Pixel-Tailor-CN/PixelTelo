package vip.mystery0.pixel.telo.data.repository

import vip.mystery0.pixel.telo.data.diagnostics.DiagnosticLogStore as Diagnostics
import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.system.Os
import android.util.Log
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import vip.mystery0.pixel.telo.data.PhoneLocationDatabase
import vip.mystery0.pixel.telo.data.PhoneNumberNormalizer
import vip.mystery0.pixel.telo.data.remote.PhoneLocationInfo
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipFile
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 独立管理本地离线归属地 Room 数据库（phone_location.db）。
 *
 * 沿用与 SyncRepository 一致的安全边界：独立连接锁与命令锁、SHA-256 校验、
 * Room schema 校验、SQLite quick_check、Os.rename 原子替换及中断恢复。
 */
class PhoneLocationRepository(
    private val context: Context,
    private val okHttpClient: OkHttpClient,
) {
    companion object {
        private const val TAG = "PhoneLocationRepository"
        private const val DB_FILE_NAME = "phone_location.db"
        private const val MAX_ARCHIVE_BYTES = 64L * 1024L * 1024L
        private const val MAX_DATABASE_BYTES = 128L * 1024L * 1024L
        private val DATABASE_SIDECARS = listOf("-wal", "-shm", "-journal")
        private val CARD_TYPE_MAP = mapOf(
            1 to "中国移动",
            2 to "中国联通",
            3 to "中国电信",
            4 to "中国电信虚拟运营商",
            5 to "中国联通虚拟运营商",
            6 to "中国移动虚拟运营商",
            7 to "中国广电",
            8 to "中国广电虚拟运营商",
        )
    }

    private val databaseMutex = Mutex()
    private val updateMutex = Mutex()
    private val repositoryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var database: PhoneLocationDatabase? = null

    private val _versionFlow = MutableStateFlow("")
    val versionFlow: StateFlow<String> = _versionFlow.asStateFlow()

    private val _isDatabaseReady = MutableStateFlow(false)
    val isDatabaseReady: StateFlow<Boolean> = _isDatabaseReady.asStateFlow()

    init {
        repositoryScope.launch {
            refreshDatabaseState()
            Diagnostics.recordInfo("location init ready=${isDatabaseReady.value}")
        }
    }

    suspend fun getCurrentVersion(): String = refreshDatabaseState().version

    suspend fun getLocalPrefixCount(): Long = refreshDatabaseState().prefixCount

    suspend fun getLocalRegionCount(): Long = refreshDatabaseState().regionCount

    suspend fun refreshDatabaseState(): DatabaseState = withContext(Dispatchers.IO) {
        val state = databaseMutex.withLock { readDatabaseStateLocked() }
        publishDatabaseState(state)
        state
    }

    /**
     * 本地毫秒级归属地查询：
     * - 11 位中国大陆手机号：按前 7 位查 phone_prefixes JOIN regions（返回省/市/运营商）
     * - 国内固话（010/02x/0xxx）：按 3 位或 4 位区号查 regions.area_zone（返回省/市）
     */
    suspend fun lookup(rawNumber: String): PhoneLocationInfo? = withContext(Dispatchers.IO) {
        val normalized = PhoneNumberNormalizer.normalizeForLookup(rawNumber)
        if (normalized.isEmpty()) return@withContext null

        databaseMutex.withLock {
            val db = openDatabaseLocked() ?: return@withLock null
            try {
                val dao = db.phoneLocationDao()
                if (normalized.length == 11 && normalized.startsWith("1")) {
                    val prefix = normalized.substring(0, 7).toIntOrNull() ?: return@withLock null
                    val hit = dao.findByPrefix(prefix) ?: return@withLock null
                    return@withLock PhoneLocationInfo(
                        cardType = CARD_TYPE_MAP[hit.cardType].orEmpty(),
                        province = hit.province,
                        city = hit.city,
                    )
                }
                if (normalized.startsWith("0") && normalized.length in 10..12) {
                    val zone3 = normalized.substring(0, 3)
                    val hit3 = if (zone3 == "010" || zone3.startsWith("02")) {
                        dao.findByAreaZone(zone3)
                    } else null
                    val hit = hit3 ?: dao.findByAreaZone(normalized.substring(0, 4))
                        ?: return@withLock null
                    return@withLock PhoneLocationInfo(
                        cardType = "",
                        province = hit.province,
                        city = hit.city,
                    )
                }
                null
            } catch (exception: CancellationException) {
                throw exception
            } catch (e: Exception) {
                Log.w(TAG, "Local phone location lookup failed: category=${e.javaClass.simpleName}")
                null
            }
        }
    }

    private fun openDatabaseLocked(): PhoneLocationDatabase? {
        val dbFile = context.getDatabasePath(DB_FILE_NAME)
        recoverInterruptedReplacementLocked(dbFile)
        if (!dbFile.exists()) return null
        return database ?: createDatabase(DB_FILE_NAME).also { database = it }
    }

    private fun createDatabase(name: String): PhoneLocationDatabase = Room.databaseBuilder(
        context,
        PhoneLocationDatabase::class.java,
        name,
    ).openHelperFactory(preservingOpenHelperFactory()).build()

    /** 禁止损坏回调隐式删库，确保只由校验和恢复流程接管文件生命周期。 */
    private fun preservingOpenHelperFactory(): SupportSQLiteOpenHelper.Factory {
        val delegate = FrameworkSQLiteOpenHelperFactory()
        return SupportSQLiteOpenHelper.Factory { configuration ->
            delegate.create(
                SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
                    .name(configuration.name)
                    .callback(object : SupportSQLiteOpenHelper.Callback(configuration.callback.version) {
                        override fun onConfigure(db: SupportSQLiteDatabase) = configuration.callback.onConfigure(db)
                        override fun onCreate(db: SupportSQLiteDatabase) = configuration.callback.onCreate(db)
                        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                            configuration.callback.onUpgrade(db, oldVersion, newVersion)
                        override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                            configuration.callback.onDowngrade(db, oldVersion, newVersion)
                        override fun onOpen(db: SupportSQLiteDatabase) = configuration.callback.onOpen(db)
                        override fun onCorruption(db: SupportSQLiteDatabase) {
                            Log.w(TAG, "Offline location database corruption detected; preserving file")
                        }
                    })
                    .noBackupDirectory(configuration.useNoBackupDirectory)
                    .allowDataLossOnRecovery(false)
                    .build()
            )
        }
    }

    private suspend fun readDatabaseStateLocked(): DatabaseState {
        val db = openDatabaseLocked() ?: return DatabaseState()
        return try {
            val dao = db.phoneLocationDao()
            val version = dao.getVersion().orEmpty()
            val prefixCount = dao.getPrefixCount()
            val regionCount = dao.getRegionCount()
            DatabaseState(version = version, prefixCount = prefixCount, regionCount = regionCount)
        } catch (exception: CancellationException) {
            throw exception
        } catch (e: Exception) {
            Diagnostics.recordError("location validation", e)
            Log.w(TAG, "Failed to inspect offline location database: category=${e.javaClass.simpleName}")
            DatabaseState()
        }
    }

    private fun publishDatabaseState(state: DatabaseState) {
        _versionFlow.value = if (state.ready) state.version else ""
        _isDatabaseReady.value = state.ready
    }

    suspend fun downloadAndInstallWithProgress(
        downloadUrl: String,
        expectedChecksum: String,
        expectedSize: Long,
        expectedVersion: String,
        expectedRowCount: Long = 0,
        expectedRegionCount: Long = 0,
        onStage: suspend (String) -> Unit = {},
        onProgress: (Int) -> Unit,
    ): Boolean = withContext(Dispatchers.IO) {
        updateMutex.withLock {
            val targetDb = context.getDatabasePath(DB_FILE_NAME)
            val dbDir = targetDb.parentFile ?: context.filesDir
            dbDir.mkdirs()
            val token = UUID.randomUUID().toString()
            val archiveFile = File(context.cacheDir, "phone-location-download-$token.zip")
            val candidateFile = File(dbDir, "phone-location-candidate-$token.db")
            try {
                check(expectedSize in 1..MAX_ARCHIVE_BYTES) { "Invalid archive size" }
                check(expectedChecksum.length == 64) { "Invalid checksum" }
                check(expectedVersion.isNotBlank()) { "Invalid version" }

                onStage("downloading")
                downloadArchive(downloadUrl, archiveFile, expectedSize, onProgress)

                onStage("verifying")
                val actualHash = calculateSha256(archiveFile)
                check(actualHash.equals(expectedChecksum, ignoreCase = true)) { "Checksum mismatch" }

                extractDatabase(archiveFile, candidateFile)
                val state = validateCandidate(candidateFile)
                check(state.version == expectedVersion) { "Version mismatch" }
                if (expectedRowCount > 0) {
                    check(state.prefixCount == expectedRowCount) { "Prefix row count mismatch" }
                }
                if (expectedRegionCount > 0) {
                    check(state.regionCount == expectedRegionCount) { "Region row count mismatch" }
                }

                onStage("installing")
                databaseMutex.withLock {
                    database?.close()
                    database = null
                    installValidatedCandidateLocked(candidateFile, targetDb)
                    val verified = readDatabaseStateLocked()
                    check(verified.ready && verified.version == expectedVersion) { "Installed location database unreadable" }
                    publishDatabaseState(verified)
                    Diagnostics.recordInfo("location update success")
                }
                true
            } catch (exception: CancellationException) {
                throw exception
            } catch (e: Exception) {
                Diagnostics.recordError("location update", e)
                Log.w(TAG, "Offline location database update failed: category=${e.javaClass.simpleName}")
                false
            } finally {
                archiveFile.delete()
                deleteCandidateSidecars(candidateFile)
            }
        }
    }

    private fun deleteCandidateSidecars(candidate: File) {
        candidate.delete()
        DATABASE_SIDECARS.forEach { File(candidate.path + it).delete() }
    }

    private suspend fun downloadArchive(
        downloadUrl: String,
        target: File,
        expectedSize: Long,
        onProgress: (Int) -> Unit,
    ) = suspendCancellableCoroutine { continuation ->
        val call = okHttpClient.newCall(Request.Builder().url(downloadUrl).build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (!continuation.isActive) {
                    response.close()
                    return
                }
                try {
                    response.use {
                        check(it.isSuccessful) { "Download request failed" }
                        val body = it.body
                        var total = 0L
                        var previousProgress = -1
                        body.byteStream().use { input ->
                            FileOutputStream(target).use { output ->
                                val buffer = ByteArray(8192)
                                while (true) {
                                    if (!continuation.isActive) return
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    total += count
                                    check(total <= expectedSize) { "Archive size exceeds expected size" }
                                    output.write(buffer, 0, count)
                                    val progress = ((total * 99) / expectedSize).toInt()
                                    if (progress != previousProgress) {
                                        previousProgress = progress
                                        onProgress(progress)
                                    }
                                }
                                output.fd.sync()
                            }
                        }
                        check(total == expectedSize) { "Archive size mismatch" }
                    }
                    if (continuation.isActive) continuation.resume(Unit)
                } catch (exception: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(exception)
                } finally {
                    if (call.isCanceled()) target.delete()
                }
            }
        })
    }

    private suspend fun extractDatabase(archive: File, target: File) {
        val coroutineContext = currentCoroutineContext()
        ZipFile(archive).use { zip ->
            val matches = zip.entries().asSequence().filter {
                !it.isDirectory && it.name.startsWith("phone_location_") && it.name.endsWith(".db") &&
                    '/' !in it.name && '\\' !in it.name
            }.toList()
            check(matches.size == 1) { "Archive must contain one phone location database" }
            val entry = matches.single()
            check(entry.size in 1..MAX_DATABASE_BYTES) { "Invalid location database size" }
            zip.getInputStream(entry).use { input ->
                FileOutputStream(target).use { output ->
                    var total = 0L
                    val buffer = ByteArray(8192)
                    while (true) {
                        coroutineContext.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        check(total <= MAX_DATABASE_BYTES) { "Location database size limit exceeded" }
                        output.write(buffer, 0, count)
                    }
                    check(total == entry.size) { "Location database size mismatch" }
                    output.fd.sync()
                }
            }
        }
    }

    private suspend fun validateCandidate(file: File): DatabaseState {
        val db = createDatabase(file.absolutePath)
        val state = try {
            val dao = db.phoneLocationDao()
            DatabaseState(
                version = dao.getVersion().orEmpty(),
                prefixCount = dao.getPrefixCount(),
                regionCount = dao.getRegionCount(),
            ).also { check(it.ready) { "Location database has no usable data" } }
        } finally {
            db.close()
        }
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { sqlite ->
            sqlite.rawQuery("PRAGMA quick_check(1)", null).use { cursor ->
                check(cursor.moveToFirst() && cursor.getString(0) == "ok") { "Location database integrity check failed" }
            }
        }
        return state
    }

    private suspend fun installValidatedCandidateLocked(candidate: File, target: File) {
        recoverInterruptedReplacementLocked(target)
        try {
            prepareExistingDatabaseForReplacement(target)
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            installWithRecoverableBackupLocked(candidate, target)
            return
        }
        currentCoroutineContext().ensureActive()
        Os.rename(candidate.absolutePath, target.absolutePath)
    }

    private fun prepareExistingDatabaseForReplacement(file: File) {
        val wal = File(file.path + "-wal")
        val journal = File(file.path + "-journal")
        if (file.isFile && (wal.exists() || journal.exists())) {
            val preserveCorruptFile = DatabaseErrorHandler {
                Log.w(TAG, "Previous location database journal cannot be recovered")
            }
            SQLiteDatabase.openDatabase(
                file.path, null, SQLiteDatabase.OPEN_READWRITE, preserveCorruptFile,
            ).use { sqlite ->
                sqlite.rawQuery("PRAGMA journal_mode=DELETE", null).use { cursor ->
                    check(cursor.moveToFirst() && cursor.getString(0).equals("delete", true)) {
                        "Unable to finish previous location database journal"
                    }
                }
            }
        }
        check(!file.isFile || !wal.exists() || wal.length() == 0L) { "Previous location WAL still active" }
        check(!file.isFile || !journal.exists() || journal.length() == 0L) { "Previous location journal still active" }
        check(!wal.exists() || wal.delete())
        val shm = File(file.path + "-shm")
        check(!shm.exists() || shm.delete())
        check(!journal.exists() || journal.delete())
    }

    private suspend fun installWithRecoverableBackupLocked(candidate: File, target: File) {
        val backup = replacementBackupDirectory(target)
        check(backup.mkdir()) { "Unable to preserve previous location database" }
        val previous = File(backup, DB_FILE_NAME)
        try {
            if (target.exists()) Os.rename(target.path, previous.path)
            for (suffix in DATABASE_SIDECARS) {
                val sidecar = File(target.path + suffix)
                if (sidecar.exists()) Os.rename(sidecar.path, File(backup, DB_FILE_NAME + suffix).path)
            }
            currentCoroutineContext().ensureActive()
            Os.rename(candidate.path, target.path)
        } catch (exception: Exception) {
            try {
                recoverInterruptedReplacementLocked(target)
            } catch (recoveryException: Exception) {
                exception.addSuppressed(recoveryException)
            }
            throw exception
        }
        runCatching { recoverInterruptedReplacementLocked(target) }.onFailure {
            Log.w(TAG, "Previous location database cleanup deferred")
        }
    }

    private fun recoverInterruptedReplacementLocked(target: File) {
        val backup = replacementBackupDirectory(target)
        if (!backup.exists()) return
        val previous = File(backup, DB_FILE_NAME)
        if (previous.exists() && !target.exists()) {
            for (suffix in DATABASE_SIDECARS) {
                val saved = File(backup, DB_FILE_NAME + suffix)
                if (saved.exists()) Os.rename(saved.path, target.path + suffix)
            }
            Os.rename(previous.path, target.path)
        }
        check(!previous.exists() || previous.delete()) { "Previous location database cleanup failed" }
        for (suffix in DATABASE_SIDECARS) {
            val saved = File(backup, DB_FILE_NAME + suffix)
            check(!saved.exists() || saved.delete()) { "Previous location journal cleanup failed" }
        }
        check(backup.delete()) { "Previous location backup directory cleanup failed" }
    }

    private fun replacementBackupDirectory(target: File): File =
        File(target.parentFile, "phone-location-replacement-backup")

    private suspend fun calculateSha256(file: File): String {
        val coroutineContext = currentCoroutineContext()
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                coroutineContext.ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    suspend fun deleteDatabase() = withContext(Dispatchers.IO) {
        updateMutex.withLock {
            databaseMutex.withLock {
                val file = context.getDatabasePath(DB_FILE_NAME)
                database?.close()
                database = null
                recoverInterruptedReplacementLocked(file)
                check(!file.exists() || file.delete()) { "Location database deletion failed" }
                DATABASE_SIDECARS.forEach { File(file.path + it).delete() }
                _versionFlow.value = ""
                _isDatabaseReady.value = false
                Log.i(TAG, "Offline location database deleted successfully")
            }
        }
    }

    data class DatabaseState(
        val version: String = "",
        val prefixCount: Long = 0,
        val regionCount: Long = 0,
    ) {
        val ready: Boolean get() = version.isNotBlank() && prefixCount > 0 && regionCount > 0
    }
}
