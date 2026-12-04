package vip.mystery0.pixel.telo.data.repository

import android.content.SharedPreferences
import androidx.core.content.edit
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import retrofit2.HttpException
import vip.mystery0.pixel.telo.data.preferences.CommunityReportPreferences
import vip.mystery0.pixel.telo.data.query.BackendQueryResponse
import vip.mystery0.pixel.telo.data.query.OFFICIAL_BACKEND_ID
import vip.mystery0.pixel.telo.data.query.QueryBackendProvider
import vip.mystery0.pixel.telo.data.query.QueryBackendLease
import vip.mystery0.pixel.telo.data.query.QueryBackendSnapshot
import vip.mystery0.pixel.telo.data.query.QueryBackendState
import vip.mystery0.pixel.telo.data.query.QueryBackendType
import vip.mystery0.pixel.telo.data.remote.FeedbackRequest
import vip.mystery0.pixel.telo.data.remote.OfficialFeedbackApi
import vip.mystery0.pixel.telo.data.remote.OfficialQueryV3Request
import vip.mystery0.pixel.telo.data.remote.QueryCommunityOptions
import vip.mystery0.pixel.telo.data.remote.QueryErrorResponse
import vip.mystery0.pixel.telo.data.remote.QueryRequest
import vip.mystery0.pixel.telo.data.remote.QueryResponse
import vip.mystery0.pixel.telo.data.remote.QuerySource

data class QuerySourceItem(
    val id: String,
    val enabled: Boolean,
    val available: Boolean,
)

data class QuerySourceState(
    /** 当前状态所属的 Backend；安全阻止状态下为 null。 */
    val backendId: String? = null,
    val initialized: Boolean = false,
    val items: List<QuerySourceItem> = emptyList(),
    val defaultSources: List<String> = emptyList(),
    val refreshing: Boolean = false,
    val refreshFailed: Boolean = false,
) {
    val unavailableEnabledSources: List<String>
        get() = items.filter { it.enabled && !it.available }.map { it.id }
}

sealed interface FeedbackSubmitResult {
    data object Accepted : FeedbackSubmitResult
    data object AlreadySubmitted : FeedbackSubmitResult
    data object Expired : FeedbackSubmitResult
    data object Invalid : FeedbackSubmitResult
    data class RetryableFailure(val message: String?) : FeedbackSubmitResult
}

/** 仅接收已知稳定错误码，不将服务端正文传入查询提示或日志。 */
enum class QueryErrorCode {
    INVALID_REQUEST,
    UPSTREAM_RATE_LIMITED,
    UPSTREAM_TIMEOUT,
    UPSTREAM_UNAVAILABLE,
    FEEDBACK_TOKEN_FAILED,
    INTERNAL_ERROR,
}

class QueryApiException(
    val code: Int,
    message: String,
    val errorCode: QueryErrorCode? = null,
    /** 仅保留官方响应中通过格式校验的请求标识，供脱敏日志关联。 */
    val requestId: String? = null,
) : Exception(message)

/** 成功 HTTP 响应不符合查询 JSON 契约。 */
class QueryResponseFormatException : Exception("Query response format is incompatible")

/** 当前选择的 Backend 没有可用 Snapshot，调用方应直接 Fail Open。 */
class BackendBlockedException : IOException("Query backend is unavailable")

/** 自建 Backend 查询失败的稳定脱敏异常。 */
class BackendQueryException : IOException("Query backend request failed")

@Serializable
private data class StoredSourceConfig(
    val initialized: Boolean = false,
    val orderedIds: List<String> = emptyList(),
    val enabledIds: List<String> = emptyList(),
    val defaultSources: List<String> = emptyList(),
    val availableIds: List<String> = emptyList(),
)

private class SourceConfigStorageException : IOException("Source configuration update failed")

class QueryRepository(
    private val backendProvider: QueryBackendProvider,
    private val officialFeedbackApi: OfficialFeedbackApi,
    private val preferences: SharedPreferences,
    private val communityEpoch: vip.mystery0.pixel.telo.data.query.CommunityQueryEpoch,
    private val communityPreferences: CommunityReportPreferences,
) {
    companion object {
        private const val LEGACY_SOURCE_CONFIG_KEY = "query_source_config"
        private const val SOURCE_CONFIGS_KEY = "query_source_configs"
    }

    private val configMutex = Mutex()
    private val refreshMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val repositoryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var ignoreUnverifiedSourceConfigs = false
    private var publishedActivationId: Long? = null
    private val _sourceState = MutableStateFlow(readInitialState())
    val sourceState: StateFlow<QuerySourceState> = _sourceState.asStateFlow()

    init {
        repositoryScope.launch {
            backendProvider.state.collect { state ->
                // 旧 Backend 的刷新继续持有 lease；新状态的缓存发布不等待旧网络请求。
                launch { handleBackendState(state) }
            }
        }
    }

    /** 使用调用开始时的一次 Backend Snapshot 刷新对应 source 配置。 */
    suspend fun refreshSources(expectedBackendId: String? = null): Result<Unit> {
        val lease = backendProvider.acquireSnapshotLease()
            ?: return Result.failure(BackendBlockedException())
        return try {
            val snapshot = lease.snapshot
            if (expectedBackendId != null && snapshot.backendId != expectedBackendId) {
                return Result.failure(BackendBlockedException())
            }
            refreshMutex.withLock {
                refreshSourcesLocked(lease)
            }
        } finally {
            lease.close()
        }
    }

    private suspend fun refreshSourcesLocked(
        lease: QueryBackendLease,
        publishRefreshing: Boolean = true,
    ): Result<Unit> {
        val snapshot = lease.snapshot
        // 调用方已经取得 refreshMutex；从此门禁通过起才把刷新视为已开始。
        if (!backendProvider.isCurrentSnapshot(snapshot)) {
            return Result.failure(BackendBlockedException())
        }
        val backendId = snapshot.backendId
        if (publishRefreshing) {
            updateStateForBackend(snapshot) {
                it.copy(refreshing = true, refreshFailed = false)
            }
        }

        return try {
            val response = snapshot.queryApi.getSources()
            lease.ensureUsable()
            configMutex.withLock {
                lease.ensureUsable()
                val current = readStoredConfig(backendId)
                val refreshed = mergeSourceConfig(
                    current,
                    response.availableSources,
                    response.defaultSources,
                )
                if (!persistAndPublish(snapshot, refreshed, refreshing = false)) {
                    throw SourceConfigStorageException()
                }
            }
            // 与 revoke 共用 Provider 短锁建立明确先后关系，拒绝把迟到结果报告为成功。
            lease.ensureUsable()
            Result.success(Unit)
        } catch (exception: CancellationException) {
            withContext(NonCancellable) {
                updateStateForBackend(snapshot) { it.copy(refreshing = false) }
            }
            throw exception
        } catch (exception: Exception) {
            updateStateForBackend(snapshot) {
                it.copy(refreshing = false, refreshFailed = true)
            }
            Result.failure(exception)
        }
    }

    /**
     * 保存指定 Backend 的 source 草稿。
     *
     * [backendId] 必须与调用开始时的 Snapshot 一致，避免切换瞬间把旧草稿写入新 Backend。
     */
    fun saveSourceSelection(items: List<QuerySourceItem>, backendId: String?): Boolean {
        val snapshot = backendProvider.snapshot() ?: return false
        if (backendId == null || snapshot.backendId != backendId) return false

        return runBlocking {
            configMutex.withLock {
                if (items.none { it.enabled && it.available }) {
                    return@withLock false
                }

                val current = readStoredConfig(backendId)
                val saved = StoredSourceConfig(
                    initialized = current.initialized,
                    orderedIds = items.map { it.id }.distinct(),
                    enabledIds = items.filter { it.enabled }.map { it.id }.distinct(),
                    defaultSources = current.defaultSources,
                    availableIds = items.filter { it.available }.map { it.id }.distinct(),
                )
                persistAndPublish(snapshot, saved)
            }
        }
    }

    /** 使用一次 Snapshot 及其 Backend 专属 source 发起查询，不在来电链路刷新 source。 */
    suspend fun queryNumber(
        phone: String,
        communityOptions: QueryCommunityOptions? = null,
    ): BackendQueryResponse {
        val lease = backendProvider.acquireSnapshotLease() ?: throw BackendBlockedException()
        return queryNumberWithLease(phone, lease, communityOptions)
    }

    /** 使用调用方已读取的 Backend Snapshot 发起查询，禁止切换窗口把响应归入旧代次缓存。 */
    internal suspend fun queryNumber(
        phone: String,
        expectedSnapshot: QueryBackendSnapshot,
        communityOptions: QueryCommunityOptions? = null,
    ): BackendQueryResponse {
        val lease = backendProvider.acquireSnapshotLease() ?: throw BackendBlockedException()
        if (lease.snapshot !== expectedSnapshot) {
            lease.close()
            throw BackendBlockedException()
        }
        return queryNumberWithLease(phone, lease, communityOptions)
    }

    private suspend fun queryNumberWithLease(
        phone: String,
        lease: QueryBackendLease,
        explicitCommunityOptions: QueryCommunityOptions? = null,
    ): BackendQueryResponse {
        try {
            val snapshot = lease.snapshot
            val sources = configMutex.withLock {
                val config = readStoredConfig(snapshot.backendId)
                if (!config.initialized) {
                    emptyList()
                } else {
                    config.orderedIds.filter { it in config.enabledIds && it in config.availableIds }
                }
            }
            lease.ensureUsable()
            val requestEpoch = communityEpoch.current()
            val effectiveCommunityOptions = if (snapshot.type == QueryBackendType.OFFICIAL) {
                explicitCommunityOptions ?: QueryCommunityOptions(
                    blockSpam = communityPreferences.blockEnabled.value,
                    trustNormal = communityPreferences.trustNormalEnabled.value,
                )
            } else {
                null
            }
            val response = try {
                if (snapshot.type == QueryBackendType.OFFICIAL) {
                    requireNotNull(snapshot.officialQueryV3Api).queryNumber(
                        OfficialQueryV3Request(
                            number = phone,
                            sources = sources,
                            communityOptions = requireNotNull(effectiveCommunityOptions),
                        ),
                    )
                } else {
                    snapshot.queryApi.queryNumber(QueryRequest(phone, sources))
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: HttpException) {
                val error = readQueryError(exception)
                throw QueryApiException(
                    code = exception.code(),
                    message = "Query backend request failed",
                    errorCode = error?.code?.let { value ->
                        QueryErrorCode.entries.firstOrNull { it.name == value }
                    },
                    requestId = error?.requestId?.takeIf {
                        snapshot.type == QueryBackendType.OFFICIAL &&
                            it.matches(Regex("[A-Za-z0-9_-]{1,64}"))
                    },
                )
            } catch (_: SerializationException) {
                throw QueryResponseFormatException()
            } catch (exception: IOException) {
                // 保留断网、DNS、TLS 与连接失败，供上层显示准确的连接错误分类。
                throw exception
            } catch (exception: Exception) {
                if (snapshot.type == QueryBackendType.SELF_HOSTED) {
                    throw BackendQueryException()
                }
                throw exception
            }
            val receivedAt = android.os.SystemClock.elapsedRealtime()
            lease.ensureUsable()
            updateInvalidSources(snapshot, response)
            lease.ensureUsable()
            return BackendQueryResponse.from(snapshot, response, requestEpoch, receivedAt)
                .withCurrentCommunity(communityEpoch)
        } finally {
            lease.close()
        }
    }

    /** 反馈凭据只由官方查询签发，因此始终使用独立的官方反馈 API。 */
    suspend fun submitFeedback(token: String, positive: Boolean): FeedbackSubmitResult {
        return try {
            officialFeedbackApi.submitFeedback(FeedbackRequest(token, positive))
            FeedbackSubmitResult.Accepted
        } catch (exception: HttpException) {
            when (exception.code()) {
                409 -> FeedbackSubmitResult.AlreadySubmitted
                410 -> FeedbackSubmitResult.Expired
                400 -> FeedbackSubmitResult.Invalid
                else -> FeedbackSubmitResult.RetryableFailure(
                    serverErrorMessage(exception) ?: exception.message(),
                )
            }
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            FeedbackSubmitResult.RetryableFailure(exception.message)
        }
    }

    /** Backend 切换先发布目标缓存或空加载态，再使用同一 Snapshot 异步刷新。 */
    private suspend fun handleBackendState(state: QueryBackendState) {
        when (state) {
            is QueryBackendState.Blocked -> {
                configMutex.withLock {
                    backendProvider.publishIfStateCurrent(state) {
                        publishedActivationId = null
                        _sourceState.value = QuerySourceState()
                    }
                }
            }

            is QueryBackendState.Ready -> {
                val lease = backendProvider.acquireSnapshotLease()
                try {
                    val snapshot = lease?.snapshot
                    if (
                        snapshot == null ||
                        snapshot.backendId != state.backendId ||
                        snapshot.activationId != state.activationId
                    ) {
                        configMutex.withLock {
                            backendProvider.publishIfStateCurrent(state) {
                                publishedActivationId = null
                                _sourceState.value = QuerySourceState()
                            }
                        }
                        return
                    }
                    val backendChanged = configMutex.withLock {
                        val targetState = readStoredConfig(snapshot.backendId).toState(
                            backendId = snapshot.backendId,
                            refreshing = true,
                        )
                        var changed = false
                        backendProvider.publishIfCurrent(snapshot) {
                            if (publishedActivationId != snapshot.activationId) {
                                publishedActivationId = snapshot.activationId
                                _sourceState.value = targetState
                                changed = true
                            }
                        }
                        changed
                    }
                    if (backendChanged) {
                        refreshMutex.withLock {
                            refreshSourcesLocked(lease, publishRefreshing = false)
                        }
                    }
                } finally {
                    lease?.close()
                }
            }
        }
    }

    private fun readInitialState(): QuerySourceState {
        val snapshot = backendProvider.snapshot() ?: return QuerySourceState()
        publishedActivationId = snapshot.activationId
        return readStoredConfig(snapshot.backendId).toState(snapshot.backendId)
    }

    private suspend fun updateStateForBackend(
        snapshot: QueryBackendSnapshot,
        transform: (QuerySourceState) -> QuerySourceState,
    ) {
        configMutex.withLock {
            backendProvider.publishIfCurrent(snapshot) {
                if (isPublishedSnapshot(snapshot)) {
                    _sourceState.value = transform(_sourceState.value)
                }
            }
        }
    }

    private fun readStoredConfig(backendId: String): StoredSourceConfig =
        readStoredConfigs()[backendId] ?: StoredSourceConfig()

    private fun readStoredConfigs(): Map<String, StoredSourceConfig> {
        if (ignoreUnverifiedSourceConfigs) {
            return uninitializedOfficialConfig()
        }
        val rawConfigs = preferences.getString(SOURCE_CONFIGS_KEY, null)
        if (rawConfigs != null) {
            return decodeStoredConfigs(rawConfigs) ?: emptyMap()
        }
        return migrateLegacySourceConfig()
    }

    /**
     * 旧单配置只迁移到官方 Backend。
     *
     * 新 Map 写入后必须重新从 SharedPreferences 读取并反序列化确认，成功后才删除旧 Key。
     */
    private fun migrateLegacySourceConfig(): Map<String, StoredSourceConfig> {
        val legacyRaw = preferences.getString(LEGACY_SOURCE_CONFIG_KEY, null) ?: return emptyMap()
        val legacyConfig = runCatching {
            json.decodeFromString<StoredSourceConfig>(legacyRaw)
        }.getOrNull() ?: return markLegacyMigrationFailed()
        val migrated = mapOf(OFFICIAL_BACKEND_ID to legacyConfig)
        val encoded = runCatching {
            json.encodeToString<Map<String, StoredSourceConfig>>(migrated)
        }.getOrNull() ?: return markLegacyMigrationFailed()
        // KTX edit 不返回 commit 结果；迁移必须确认落盘成功后才能继续。
        @Suppress("UseKtx")
        val written = runCatching {
            preferences.edit().putString(SOURCE_CONFIGS_KEY, encoded).commit()
        }.getOrDefault(false)
        if (!written) {
            return markLegacyMigrationFailed()
        }

        val verified = preferences.getString(SOURCE_CONFIGS_KEY, null)
            ?.let(::decodeStoredConfigs)
        if (verified?.get(OFFICIAL_BACKEND_ID) != legacyConfig) {
            return markLegacyMigrationFailed()
        }

        ignoreUnverifiedSourceConfigs = false
        preferences.edit(commit = true) { remove(LEGACY_SOURCE_CONFIG_KEY) }
        return verified
    }

    /**
     * 迁移失败时立即回滚新 Key 的进程内可见值，并在成功重写前强制读取未初始化官方配置。
     *
     * `SharedPreferences.commit()` 即使返回 false 也可能已经更新内存 Map，因此不能只依赖返回值。
     */
    private fun markLegacyMigrationFailed(): Map<String, StoredSourceConfig> {
        ignoreUnverifiedSourceConfigs = true
        runCatching {
            preferences.edit { remove(SOURCE_CONFIGS_KEY) }
        }
        return uninitializedOfficialConfig()
    }

    private fun uninitializedOfficialConfig(): Map<String, StoredSourceConfig> =
        mapOf(OFFICIAL_BACKEND_ID to StoredSourceConfig())

    private fun decodeStoredConfigs(raw: String): Map<String, StoredSourceConfig>? =
        runCatching {
            json.decodeFromString<Map<String, StoredSourceConfig>>(raw)
        }.getOrNull()

    private fun writeStoredConfig(backendId: String, config: StoredSourceConfig): Boolean {
        val configs = readStoredConfigs().toMutableMap().apply {
            put(backendId, config)
        }
        val encoded = runCatching {
            json.encodeToString<Map<String, StoredSourceConfig>>(configs)
        }.getOrNull() ?: return false
        // 普通更新沿用异步落盘，避免 invalid source 回写拖慢来电查询链路。
        preferences.edit { putString(SOURCE_CONFIGS_KEY, encoded) }

        val verified = preferences.getString(SOURCE_CONFIGS_KEY, null)
            ?.let(::decodeStoredConfigs)
        val succeeded = verified?.get(backendId) == config
        if (succeeded) {
            ignoreUnverifiedSourceConfigs = false
        }
        return succeeded
    }

    private fun mergeSourceConfig(
        current: StoredSourceConfig,
        remoteSources: List<QuerySource>,
        remoteDefaults: List<String>,
    ): StoredSourceConfig {
        val remoteIds = remoteSources
            .sortedBy { it.priority }
            .map { it.id }
            .distinct()
        val defaultSources = remoteDefaults.filter { it in remoteIds }.distinct()

        if (!current.initialized) {
            val orderedIds = (defaultSources + remoteIds.filterNot { it in defaultSources }).distinct()
            return StoredSourceConfig(
                initialized = true,
                orderedIds = orderedIds,
                enabledIds = defaultSources,
                defaultSources = defaultSources,
                availableIds = remoteIds,
            )
        }

        val orderedIds = (current.orderedIds + remoteIds.filterNot { it in current.orderedIds }).distinct()
        return current.copy(
            orderedIds = orderedIds,
            defaultSources = defaultSources,
            availableIds = remoteIds,
        )
    }

    /** 错误体只用于白名单错误码映射；HTML、超大正文和未知字段均可安全回退 HTTP 分类。 */
    private fun readQueryError(exception: HttpException): QueryErrorResponse? = runCatching {
        exception.response()?.errorBody()?.use { body ->
            val source = body.source()
            source.request(4097)
            if (source.buffer.size > 4096) null
            else json.decodeFromString<QueryErrorResponse>(source.readUtf8())
        }
    }.getOrNull()

    /** 官方反馈提交沿用既有错误说明；查询失败不使用此正文。 */
    private fun serverErrorMessage(exception: HttpException): String? {
        return runCatching {
            val body = exception.response()?.errorBody()?.string()
            if (body.isNullOrBlank()) {
                null
            } else {
                json.decodeFromString<QueryErrorResponse>(body).error.takeIf { it.isNotBlank() }
            }
        }.getOrNull()
    }

    private suspend fun updateInvalidSources(
        snapshot: QueryBackendSnapshot,
        response: QueryResponse,
    ) {
        val invalidIds = response.warnings
            .flatMap { it.invalidSources }
            .toSet()
        if (invalidIds.isEmpty()) return

        configMutex.withLock {
            val backendId = snapshot.backendId
            val current = readStoredConfig(backendId)
            val updated = current.copy(
                availableIds = current.availableIds.filterNot { it in invalidIds },
            )
            persistAndPublish(snapshot, updated)
        }
    }

    private fun persistAndPublish(
        snapshot: QueryBackendSnapshot,
        config: StoredSourceConfig,
        refreshing: Boolean = _sourceState.value.refreshing,
        refreshFailed: Boolean = _sourceState.value.refreshFailed,
    ): Boolean {
        val backendId = snapshot.backendId
        if (!writeStoredConfig(backendId, config)) return false
        backendProvider.publishIfCurrent(snapshot) {
            if (isPublishedSnapshot(snapshot)) {
                _sourceState.value = config.toState(backendId, refreshing, refreshFailed)
            }
        }
        return true
    }

    /** 调用方必须已位于 [QueryBackendProvider.publishIfCurrent] 的原子发布窗口内。 */
    private fun isPublishedSnapshot(snapshot: QueryBackendSnapshot): Boolean =
        _sourceState.value.backendId == snapshot.backendId &&
            publishedActivationId == snapshot.activationId

    private fun StoredSourceConfig.toState(
        backendId: String,
        refreshing: Boolean = false,
        refreshFailed: Boolean = false,
    ): QuerySourceState {
        return QuerySourceState(
            backendId = backendId,
            initialized = initialized,
            items = orderedIds.map { id ->
                QuerySourceItem(
                    id = id,
                    enabled = id in enabledIds,
                    available = id in availableIds,
                )
            },
            defaultSources = defaultSources,
            refreshing = refreshing,
            refreshFailed = refreshFailed,
        )
    }
}
