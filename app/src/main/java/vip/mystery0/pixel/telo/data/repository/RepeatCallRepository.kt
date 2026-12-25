package vip.mystery0.pixel.telo.data.repository

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import vip.mystery0.pixel.telo.data.PhoneNumberNormalizer
import vip.mystery0.pixel.telo.data.dao.RepeatCallRecordDao
import vip.mystery0.pixel.telo.data.entity.RepeatCallRecord
import vip.mystery0.pixel.telo.data.preferences.CallHandlingPreferences

/** 进程内同步判定，按登记顺序异步落库。缓存锁内只操作内存，不等待 Room。 */
class RepeatCallRepository(
    private val dao: RepeatCallRecordDao,
    private val preferences: CallHandlingPreferences,
) {
    private companion object {
        const val TAG = "RepeatCallRepository"
        const val CAPACITY = 256
        // 双卡来电可能乱序完成，只在清理其他号码时容忍轻微的时间差。
        const val CLEANUP_TOLERANCE_MS = 5_000L
    }

    private val lock = Any()
    private val marked = RecentCalls("marked")
    private val stranger = RecentCalls("stranger")
    private val loadMutex = Mutex()
    @Volatile private var loaded = false
    private val writes = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        // 单消费者保证前一次写入和代次清理不会在后一次登记之后才提交。
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            for (write in writes) {
                try {
                    write()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    Log.w(TAG, "Failed to persist repeat call state, keeping in-memory records")
                }
            }
        }
    }

    /** 已预热且代次未变时，不创建加载协程或竞争加载锁。 */
    fun needsLoad(): Boolean = !loaded || stranger.generation != preferences.strangerGeneration()

    /** 仅由来电预加载。即使加载失败也保留内存判定，避免后续来电反复等待故障数据库。 */
    suspend fun ensureLoaded(callTime: Long = System.currentTimeMillis()) = withContext(Dispatchers.IO) {
        loadMutex.withLock {
            if (!needsLoad()) return@withLock
            val records = if (loaded) emptyList() else try {
                dao.loadAll()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Log.w(TAG, "Failed to load repeat calls, using in-memory records")
                null
            }
            synchronized(lock) {
                if (records == null) {
                    // 读取失败时保留已登记的来电，不对故障数据库追加清理。
                    stranger.switchGeneration(preferences.strangerGeneration())
                    loaded = true
                    return@withLock
                }
                if (!loaded) {
                    marked.restore(records, callTime, preferences.markedWindowMinutes())
                }
                // 与登记共用锁，避免预加载先取到旧快照，再覆盖刚登记的新代次。
                if (!loaded || stranger.generation != preferences.strangerGeneration()) {
                    val policy = preferences.readStrangerPolicy()
                    stranger.switchGeneration(policy.generation)
                    stranger.restore(records, callTime, policy.windowMinutes)
                }
                loaded = true
            }
        }
    }

    /** 一次决策的登记快照。常规模式没有陌生策略代次，使用独立的 marked 缓存。 */
    class PendingRecord(
        number: String,
        val callTime: Long,
        val windowMinutes: Int,
        val strangerGeneration: Long?,
    ) {
        val normalizedNumber = PhoneNumberNormalizer.normalizeForLookup(number)
    }

    /** 只读取上次成功响应的记录，不推进窗口，也不清理旧代次。 */
    fun isRepeat(pending: PendingRecord): Boolean = synchronized(lock) {
        val generation = pending.strangerGeneration
        val calls = if (generation == null) marked else {
            if (generation != stranger.generation || generation != preferences.strangerGeneration()) {
                return false
            }
            stranger
        }
        calls.isRepeat(pending)
    }

    /** 仅在系统响应成功后同步提交。旧策略快照不得推进或清除新代次的记录。 */
    fun commit(pending: PendingRecord): Boolean {
        if (pending.normalizedNumber.isBlank()) return false
        synchronized(lock) {
            val generation = pending.strangerGeneration
            if (generation == null) {
                marked.record(pending)
            } else {
                if (generation != preferences.strangerGeneration()) return false
                stranger.switchGeneration(generation)
                stranger.record(pending)
            }
        }
        return true
    }

    private inner class RecentCalls(private val scope: String) {
        private val times = linkedMapOf<String, Long>()
        @Volatile var generation = 0L
            private set

        fun switchGeneration(current: Long) {
            if (generation != current) {
                times.clear()
                generation = current
            }
        }

        fun restore(records: List<RepeatCallRecord>, callTime: Long, windowMinutes: Int) {
            // 冷启动等待超时时可能已登记新来电，按登记顺序覆盖磁盘快照，包括时钟回拨。
            val pending = times.toMap()
            times.clear()
            for (record in records) {
                if (record.scope == scope && record.policyGeneration == generation) {
                    times[record.normalizedPhoneNumber] = record.lastCallTime
                }
            }
            for ((number, time) in pending) {
                times.remove(number)
                times[number] = time
            }
            val end = pending.values.lastOrNull() ?: callTime
            val start = end - windowMinutes * 60_000L
            val cleanupEnd = end + CLEANUP_TOLERANCE_MS
            prune(start, cleanupEnd)
            val currentGeneration = generation
            writes.trySend { dao.deleteInvalid(scope, currentGeneration, start, cleanupEnd) }
        }

        fun isRepeat(pending: PendingRecord): Boolean {
            val previous = times[pending.normalizedNumber] ?: return false
            return previous in (pending.callTime - pending.windowMinutes * 60_000L)..pending.callTime
        }

        fun record(pending: PendingRecord) {
            val number = pending.normalizedNumber
            val start = pending.callTime - pending.windowMinutes * 60_000L
            val cleanupEnd = pending.callTime + CLEANUP_TOLERANCE_MS
            times.remove(number)
            times[number] = pending.callTime
            prune(start, cleanupEnd)
            val record = RepeatCallRecord(scope, number, pending.callTime, generation)
            writes.trySend { dao.save(record, start, cleanupEnd, CAPACITY) }
        }

        private fun prune(start: Long, end: Long) {
            times.entries.removeAll { it.value !in start..end }
            while (times.size > CAPACITY) times.remove(times.minBy { it.value }.key)
        }
    }
}
