package com.yourname.xiaocan.data.model

/**
 * 应用配置 —— 对应脚本顶部所有硬编码常量
 * 经纬度/城市码由 Location 管理，这里只放全局参数
 */
data class AppConfig(
    val maxNetPrice: Double = 6.0,
    val minNetPrice: Double = 0.01,
    val maxDistance: Int = 5000,
    val checkInterval: Int = 480,   // 8 分钟（秒）
    val wecomWebhookUrl: String = "",
    val blacklist: List<String> = listOf("威视康", "美瞳", "成人用品", "情趣"),
    val filterPlatforms: List<String> = listOf("美团", "饿了么", "京东"), // 监控筛选平台
    val useLocalNotification: Boolean = true,
    val useWecomPush: Boolean = true,
    val useRootNetworkSwitch: Boolean = false,      // 是否使用 Root 自动切网
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val autoGrab: Boolean = false,                  // 是否自动抢单
    val minGrabNetPrice: Double = 0.01,             // 自动抢单实付下限
    val maxGrabNetPrice: Double = 6.0,              // 自动抢单实付上限
    val grabPlatforms: List<String> = listOf("美团", "饿了么", "京东"), // 允许抢单的平台
    val grabWecomPush: Boolean = true,              // 抢单结果是否推送到企业微信
    val grabKeywords: List<String> = emptyList(),   // 自动抢单关键字
    val voucherDeadlineReminder: Boolean = true,    // 已抢订单凭证截止前 20 分钟未提交提醒
    val voucherReminderChannel: VoucherReminderChannel = VoucherReminderChannel.WECOM,   // 凭证截止提醒渠道
    val enableFeedFetch: Boolean = true,            // 是否拉取 Feed 推荐活动
    // 权益抢券开关
    val dailySignIn: Boolean = true,                // 每日签到（不影响每日饭票领取）
    val grabBrandCard: Boolean = true,              // 权益1 大牌券 9:30
    val grabMusicMember: Boolean = true,            // 权益2 网易云会员 10/17/20
    val grabFreeOrder: Boolean = true,              // 权益3 免单券 14:00
    val grabRebateCard: Boolean = true,             // 权益4 返利券 14:00
    // 自动任务（每日定时，独立于监控开关；与 NAS 脚本 v4.9.x 的三线程定时对应）
    val dailyLottery: Boolean = true,               // 元宝乐园抽奖
    val lotteryTargetCount: Int = 10,               // 抽奖当日累计目标次数（服务端日限 30）
    val lotteryHour: Int = 8,                       // 抽奖时刻（默认 8:00）
    val lotteryMinute: Int = 0,
    val dailyCollectYuanbao: Boolean = true,        // 元宝乐园收取待领奖励
    val collectHour: Int = 20,                      // 收取时刻（默认 20:05，避让网易云 20:00 场）
    val collectMinute: Int = 5,
    val signInHour: Int = 12,                       // 签到时刻（默认 12:00）
    val signInMinute: Int = 0,
    // 小蚕登录凭证，抢单/订单列表必填
    val token: String = "",                         // X-Sivir
    val userId: String = "",                        // X-Vayne
    val silkId: Int = 0,                            // x-Teemo
)
