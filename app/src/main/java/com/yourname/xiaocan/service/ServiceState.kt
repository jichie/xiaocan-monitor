package com.yourname.xiaocan.service

import com.yourname.xiaocan.data.model.AppConfig
import com.yourname.xiaocan.data.model.MonitorState
import com.yourname.xiaocan.data.model.MonitorStats
import com.yourname.xiaocan.data.model.ServiceStatus
import com.yourname.xiaocan.data.model.StorePromotion
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 全局服务状态持有者。
 *
 * 由于服务可能在后台运行，而 ViewModel/Activity 可能已经被销毁，
 * 使用单例 StateFlow 可以在 UI 重建后立刻恢复最新状态。
 */
object ServiceState {
    private val _state = MutableStateFlow(MonitorState())
    val state: StateFlow<MonitorState> = _state.asStateFlow()

    private val currentState get() = _state.value

    fun updateRunning(v: Boolean) {
        _state.value = currentState.copy(isRunning = v)
    }

    fun updateStatus(s: ServiceStatus) {
        _state.value = currentState.copy(status = s)
    }

    fun updateLocation(name: String) {
        _state.value = currentState.copy(currentLocation = name)
    }

    fun updateStats(stats: MonitorStats) {
        _state.value = currentState.copy(stats = stats)
    }

    fun setLatestPromos(promos: List<StorePromotion>, config: AppConfig) {
        val filtered = filterPromos(promos, config)
        _state.value = currentState.copy(
            latestPromos = promos,
            filteredPromos = filtered
        )
    }

    fun refreshFilter(config: AppConfig) {
        val filtered = filterPromos(currentState.latestPromos, config)
        _state.value = currentState.copy(filteredPromos = filtered)
    }

    /** 从缓存恢复活动列表 */
    fun loadFromCache(promos: List<StorePromotion>, config: AppConfig) {
        val filtered = filterPromos(promos, config)
        _state.value = currentState.copy(latestPromos = promos, filteredPromos = filtered)
    }

    private fun filterPromos(promos: List<StorePromotion>, config: AppConfig): List<StorePromotion> {
        return promos.filter { p ->
            p.net >= config.minNetPrice &&
            p.net <= config.maxNetPrice &&
            p.stock > 0 &&
            p.distance <= config.maxDistance &&
            (config.filterPlatforms.isEmpty() || p.platform in config.filterPlatforms) &&
            config.blacklist.none { it in p.name }
        }
    }
}
