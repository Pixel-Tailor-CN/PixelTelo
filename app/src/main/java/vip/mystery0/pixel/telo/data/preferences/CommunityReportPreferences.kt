package vip.mystery0.pixel.telo.data.preferences

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 独立社区双向开关（拦截社区骚扰、信任社区正常纠错）；默认均关闭，不改变常规处理策略。 */
class CommunityReportPreferences(private val preferences: SharedPreferences) {
    private val blockState = MutableStateFlow(preferences.getBoolean(KEY, false))
    val blockEnabled: StateFlow<Boolean> = blockState.asStateFlow()

    private val trustNormalState = MutableStateFlow(preferences.getBoolean(KEY_TRUST_NORMAL, false))
    val trustNormalEnabled: StateFlow<Boolean> = trustNormalState.asStateFlow()

    fun setBlockEnabled(enabled: Boolean) {
        preferences.edit { putBoolean(KEY, enabled) }
        blockState.value = enabled
    }

    fun setTrustNormalEnabled(enabled: Boolean) {
        preferences.edit { putBoolean(KEY_TRUST_NORMAL, enabled) }
        trustNormalState.value = enabled
    }

    companion object {
        const val KEY = "block_community_reports"
        const val KEY_TRUST_NORMAL = "trust_community_normal"
    }
}
