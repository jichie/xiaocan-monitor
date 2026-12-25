package com.yourname.xiaocan.data.model

/** 服务运行状态 */
sealed class ServiceStatus(val label: String) {
    object Idle : ServiceStatus("未启动")
    object Running : ServiceStatus("运行中")
    object Starting : ServiceStatus("启动中")
    object Waiting : ServiceStatus("等待中")
    object IpBlocked : ServiceStatus("IP 被封")
    object NoLocation : ServiceStatus("无可用地址")
    class Error(val message: String) : ServiceStatus("错误: $message")
}

/** 监控统计 */
data class MonitorStats(
    val promoCount: Int = 0,
    val goodCount: Int = 0,
    val pushCount: Int = 0,
    val grabbedCount: Int = 0,
)

/** 服务运行状态快照 */
data class MonitorState(
    val isRunning: Boolean = false,
    val status: ServiceStatus = ServiceStatus.Idle,
    val currentLocation: String = "",
    val stats: MonitorStats = MonitorStats(),
    val latestPromos: List<StorePromotion> = emptyList(),
    val filteredPromos: List<StorePromotion> = emptyList(),
)

/** 仪表盘 UI 聚合状态 */
data class DashboardUiState(
    val isRunning: Boolean = false,
    val status: ServiceStatus = ServiceStatus.Idle,
    val currentLocation: String = "",
    val stats: MonitorStats = MonitorStats(),
    val filteredPromos: List<StorePromotion> = emptyList(),
    val logs: List<String> = emptyList(),
    val pushHistory: List<com.yourname.xiaocan.data.db.PushHistoryEntity> = emptyList(),
    val grabbedOrders: List<com.yourname.xiaocan.data.db.GrabbedOrderEntity> = emptyList(),
)

/** 主题模式 */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** 凭证截止提醒渠道 */
enum class VoucherReminderChannel { WECOM, LOCAL }
