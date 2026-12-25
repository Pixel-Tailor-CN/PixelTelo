package vip.mystery0.pixel.telo.data.preferences

import android.content.SharedPreferences
import androidx.core.content.edit

const val MIN_REPEAT_CALL_WINDOW_MINUTES = 1
const val MAX_REPEAT_CALL_WINDOW_MINUTES = 24 * 60
const val DEFAULT_REPEAT_CALL_WINDOW_MINUTES = 3

private fun Int.coerceRepeatCallWindowMinutes(): Int =
    coerceIn(MIN_REPEAT_CALL_WINDOW_MINUTES, MAX_REPEAT_CALL_WINDOW_MINUTES)

/** 已识别为应拦截号码时的常规处置；强制规则和重复来电策略由决策层处理。 */
enum class CallHandlingStrategy {
    NOTIFY,
    SILENCE,
    BLOCK,
}

/** 陌生来电模式使用独立配置；代次隔离切换模式或修改策略前的重复来电记录。 */
data class StrangerCallPolicy(
    val firstCall: CallHandlingStrategy,
    val repeatCall: CallHandlingStrategy,
    val windowMinutes: Int,
    val generation: Long,
    /** 是否借助本地离线归属地库放行命中「归属地白名单」的陌生来电。 */
    val allowLocationWhitelist: Boolean = false,
)

/** 设置页和来电筛查共用同一配置读取规则，避免旧设置迁移后两侧行为不一致。 */
class CallHandlingPreferences(private val preferences: SharedPreferences) {
    companion object {
        const val KEY_CALL_HANDLING_STRATEGY = "call_handling_strategy"
        private const val KEY_MARKED_WINDOW = "repeat_call_window_minutes"
        private const val KEY_STRANGER_ENABLED = "stranger_calls_enabled"
        private const val KEY_STRANGER_FIRST = "stranger_first_call_strategy"
        private const val KEY_STRANGER_REPEAT = "stranger_repeat_call_strategy"
        private const val KEY_STRANGER_WINDOW = "stranger_repeat_call_window_minutes"
        private const val KEY_STRANGER_ALLOW_LOCATION_WHITELIST = "stranger_allow_location_whitelist"
        private const val KEY_STRANGER_GENERATION = "stranger_call_policy_generation"
        private const val LEGACY_KEY_NOTIFY_ONLY = "notify_only"
    }

    private fun readWindow(key: String): Int =
        preferences.getInt(key, DEFAULT_REPEAT_CALL_WINDOW_MINUTES).coerceRepeatCallWindowMinutes()

    fun markedWindowMinutes(): Int = readWindow(KEY_MARKED_WINDOW)

    fun setMarkedWindowMinutes(minutes: Int) {
        preferences.edit { putInt(KEY_MARKED_WINDOW, minutes.coerceRepeatCallWindowMinutes()) }
    }

    fun strangerGeneration(): Long = preferences.getLong(KEY_STRANGER_GENERATION, 0L)

    fun strangerEnabled(): Boolean = preferences.getBoolean(KEY_STRANGER_ENABLED, false)

    fun readStrangerPolicy(): StrangerCallPolicy = StrangerCallPolicy(
        firstCall = readStrangerStrategy(KEY_STRANGER_FIRST, CallHandlingStrategy.BLOCK),
        repeatCall = readStrangerStrategy(KEY_STRANGER_REPEAT, CallHandlingStrategy.NOTIFY),
        windowMinutes = readWindow(KEY_STRANGER_WINDOW),
        generation = strangerGeneration(),
        allowLocationWhitelist = preferences.getBoolean(KEY_STRANGER_ALLOW_LOCATION_WHITELIST, false),
    )

    private fun readStrangerStrategy(key: String, default: CallHandlingStrategy): CallHandlingStrategy =
        CallHandlingStrategy.entries.firstOrNull { it.name == preferences.getString(key, null) } ?: default

    fun setStrangerEnabled(enabled: Boolean) {
        if (enabled == strangerEnabled()) return
        preferences.edit {
            putBoolean(KEY_STRANGER_ENABLED, enabled)
            putLong(KEY_STRANGER_GENERATION, preferences.getLong(KEY_STRANGER_GENERATION, 0) + 1)
        }
    }

    fun setStrangerPolicy(policy: StrangerCallPolicy) {
        val current = readStrangerPolicy()
        val minutes = policy.windowMinutes.coerceRepeatCallWindowMinutes()
        if (policy.copy(windowMinutes = minutes, generation = current.generation) == current) return
        preferences.edit {
            putString(KEY_STRANGER_FIRST, policy.firstCall.name)
            putString(KEY_STRANGER_REPEAT, policy.repeatCall.name)
            putInt(KEY_STRANGER_WINDOW, minutes)
            putBoolean(KEY_STRANGER_ALLOW_LOCATION_WHITELIST, policy.allowLocationWhitelist)
            putLong(KEY_STRANGER_GENERATION, current.generation + 1)
        }
    }

    fun readStrategy(): CallHandlingStrategy {
        val stored = preferences.getString(KEY_CALL_HANDLING_STRATEGY, null)
        CallHandlingStrategy.entries.firstOrNull { it.name == stored }?.let { return it }
        // 未配置新策略时保留旧行为；读取不落盘，避免在来电响应路径执行迁移写入。
        return if (preferences.getBoolean(LEGACY_KEY_NOTIFY_ONLY, true)) {
            CallHandlingStrategy.NOTIFY
        } else {
            CallHandlingStrategy.BLOCK
        }
    }

    fun setStrategy(strategy: CallHandlingStrategy) {
        preferences.edit {
            putString(KEY_CALL_HANDLING_STRATEGY, strategy.name)
            remove(LEGACY_KEY_NOTIFY_ONLY)
        }
    }
}
