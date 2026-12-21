package vip.mystery0.pixel.telo.data.preferences

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import vip.mystery0.pixel.telo.data.remote.QueryCommunityOptions

/** 独立社区双向开关（拦截社区骚扰、信任社区正常纠错）；默认均关闭，不改变常规处理策略。 */
class CommunityReportPreferences(private val preferences: SharedPreferences) {
    private val blockState = MutableStateFlow(preferences.getBoolean(KEY, false))
    val blockEnabled: StateFlow<Boolean> = blockState.asStateFlow()

    private val trustNormalState = MutableStateFlow(preferences.getBoolean(KEY_TRUST_NORMAL, false))
    val trustNormalEnabled: StateFlow<Boolean> = trustNormalState.asStateFlow()

    private val spamThresholdState = MutableStateFlow(readThreshold(KEY_SPAM_THRESHOLD))
    val spamThreshold: StateFlow<Int?> = spamThresholdState.asStateFlow()

    private val normalThresholdState = MutableStateFlow(readThreshold(KEY_NORMAL_THRESHOLD))
    val normalThreshold: StateFlow<Int?> = normalThresholdState.asStateFlow()

    fun setBlockEnabled(enabled: Boolean) {
        preferences.edit { putBoolean(KEY, enabled) }
        blockState.value = enabled
    }

    fun setTrustNormalEnabled(enabled: Boolean) {
        preferences.edit { putBoolean(KEY_TRUST_NORMAL, enabled) }
        trustNormalState.value = enabled
    }

    /** 保存社区骚扰阈值，null 表示跟随服务端默认。 */
    fun setSpamThreshold(threshold: Int?): Boolean = setThreshold(KEY_SPAM_THRESHOLD, threshold) {
        spamThresholdState.value = it
    }

    /** 保存社区正常阈值，null 表示跟随服务端默认。 */
    fun setNormalThreshold(threshold: Int?): Boolean = setThreshold(KEY_NORMAL_THRESHOLD, threshold) {
        normalThresholdState.value = it
    }

    /** 统一构造官方查询的社区选项，自建 Backend 不应调用此方法。 */
    fun currentQueryOptions(): QueryCommunityOptions = QueryCommunityOptions(
        blockSpam = blockEnabled.value,
        trustNormal = trustNormalEnabled.value,
        spamThreshold = spamThreshold.value,
        normalThreshold = normalThreshold.value,
    )

    private fun readThreshold(key: String): Int? {
        if (!preferences.contains(key)) return null
        val value = runCatching { preferences.getInt(key, 0) }.getOrNull()
        return value?.takeIf { it in MIN_CUSTOM_THRESHOLD..MAX_CUSTOM_THRESHOLD }
            ?: run { preferences.edit { remove(key) }; null }
    }

    private inline fun setThreshold(key: String, threshold: Int?, publish: (Int?) -> Unit): Boolean {
        if (threshold != null && threshold !in MIN_CUSTOM_THRESHOLD..MAX_CUSTOM_THRESHOLD) return false
        preferences.edit { if (threshold == null) remove(key) else putInt(key, threshold) }
        publish(threshold)
        return true
    }

    companion object {
        const val KEY = "block_community_reports"
        const val KEY_TRUST_NORMAL = "trust_community_normal"
        const val MIN_CUSTOM_THRESHOLD = 1
        const val MAX_CUSTOM_THRESHOLD = 10000
        const val KEY_SPAM_THRESHOLD = "community_spam_threshold"
        const val KEY_NORMAL_THRESHOLD = "community_normal_threshold"
    }
}
