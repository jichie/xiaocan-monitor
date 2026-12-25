package com.yourname.xiaocan.service

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.yourname.xiaocan.data.api.XiaochanApi
import com.yourname.xiaocan.data.db.AppDatabase
import com.yourname.xiaocan.data.db.GrabbedOrderEntity
import com.yourname.xiaocan.data.db.LocationEntity
import com.yourname.xiaocan.data.db.PendingGrabEntity
import com.yourname.xiaocan.data.db.PromoCacheEntity
import com.yourname.xiaocan.data.db.PushHistoryEntity
import com.yourname.xiaocan.data.db.SeenPromoEntity
import com.yourname.xiaocan.data.model.AppConfig
import com.yourname.xiaocan.data.model.MonitorStats
import com.yourname.xiaocan.data.model.ServiceStatus
import com.yourname.xiaocan.data.model.StorePromotion
import com.yourname.xiaocan.data.model.VoucherReminderChannel
import com.yourname.xiaocan.data.model.toModel
import com.yourname.xiaocan.util.LogBuffer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Dispatchers
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MonitorService : Service() {

    companion object {
        const val EXTRA_MAX_NET = "cfg_maxNet"
        const val EXTRA_MIN_NET = "cfg_minNet"
        const val EXTRA_MAX_DIST = "cfg_maxDist"
        const val EXTRA_INTERVAL = "cfg_interval"
        const val EXTRA_WECOM_URL = "cfg_wh"
        const val EXTRA_BLACKLIST = "cfg_bl"
        const val EXTRA_FILTER_PLATFORMS = "cfg_filterPlatforms"
        const val EXTRA_USE_LOCAL = "cfg_uL"
        const val EXTRA_USE_WECOM = "cfg_uW"
        const val EXTRA_USE_ROOT_SWITCH = "cfg_useRootSwitch"
        const val EXTRA_AUTO_GRAB = "cfg_autoGrab"
        const val EXTRA_MIN_GRAB_NET = "cfg_minGrabNet"
        const val EXTRA_MAX_GRAB_NET = "cfg_maxGrabNet"
        const val EXTRA_GRAB_PLATFORMS = "cfg_grabPlatforms"
        const val EXTRA_GRAB_WECOM_PUSH = "cfg_grabWecomPush"
        const val EXTRA_GRAB_KEYWORDS = "cfg_grabKeywords"
        const val EXTRA_ENABLE_FEED = "cfg_enableFeed"
        const val EXTRA_TOKEN = "cfg_token"
        const val EXTRA_USER_ID = "cfg_userId"
        const val EXTRA_SILK_ID = "cfg_silkId"
        const val EXTRA_PENDING_ONLY = "cfg_pendingOnly"   // 闹钟/开机拉起：只处理待抢任务，不启动监控
        const val EXTRA_VOUCHER_DEADLINE_REMINDER = "cfg_voucherDeadlineReminder"  // 已抢订单凭证截止提醒开关
        const val EXTRA_VOUCHER_REMINDER_CHANNEL = "cfg_voucherReminderChannel"    // 凭证截止提醒渠道（WECOM/LOCAL）

        private const val IP_BLOCK_RETRY_TIMEOUT_MS = 600_000L   // 10 分钟（账号级限流通常持续几分钟）
        private const val IP_BLOCK_RETRY_INTERVAL_MS = 60_000L   // 60 秒（避免高频重试加重限流）
        private const val ERROR_DELAY_MS = 60_000L

        private val _config = MutableStateFlow(AppConfig())
        val configFlow: StateFlow<AppConfig> = _config.asStateFlow()

        /** 服务器时间偏差（毫秒），App 打开时由 MainViewModel 同步 */
        @Volatile
        var serverTimeOffset: Long = 0

        fun setConfig(config: AppConfig) {
            _config.value = config
        }
    }

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var monitorJob: Job? = null
    private lateinit var notificationHelper: NotificationHelper
    private lateinit var database: AppDatabase

    override fun onCreate() {
        super.onCreate()
        notificationHelper = NotificationHelper(this)
        notificationHelper.createChannels()
        database = AppDatabase.getInstance(this)
        startForegroundNotification("等待启动...")
    }

    /** Token 过期预警：每日检查 X-Sivir JWT 的 exp，剩余不足 48h 推送企业微信（同档位每天最多推一次） */
    private fun startTokenExpiryWatch() {
        serviceScope.launch {
            while (kotlinx.coroutines.currentCoroutineContext().isActive) {
                try {
                    val tok = com.yourname.xiaocan.data.store.AppConfigStore(applicationContext).configFlow.first().token
                    if (tok.isNotBlank() && tok.count { it == '.' } == 2) {
                        val payload = String(android.util.Base64.decode(
                            tok.substringAfter(".").substringBefore("."),
                            // JWT 使用 URL-safe base64（含 -/_ 且无填充），DEFAULT 会解码失败
                            android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING))
                        val expSec = org.json.JSONObject(payload).optLong("exp", 0L)
                        val remainH = (expSec * 1000L - System.currentTimeMillis()) / 3600_000L
                        val today = dateFormat.format(Date())
                        if (remainH <= 0) {
                            val key = "$today-expired"
                            if (lastTokenWarnKey != key) {
                                lastTokenWarnKey = key
                                notificationHelper.pushWecom(
                                    com.yourname.xiaocan.data.store.AppConfigStore(applicationContext).configFlow.first().wecomWebhookUrl,
                                    "⚠️ 小蚕 Token 已过期，请更新（监控将无法抢券）")
                                LogBuffer.log("⚠️ Token 已过期")
                            }
                        } else if (remainH <= 48) {
                            val key = "$today-48h"
                            if (lastTokenWarnKey != key) {
                                lastTokenWarnKey = key
                                notificationHelper.pushWecom(
                                    com.yourname.xiaocan.data.store.AppConfigStore(applicationContext).configFlow.first().wecomWebhookUrl,
                                    "⚠️ 小蚕 Token 仅剩 ${remainH}小时有效期，请尽快更新")
                                LogBuffer.log("⚠️ Token 仅剩 ${remainH}小时")
                            }
                        } else {
                            LogBuffer.log("🔑 Token 有效，剩余 ${remainH} 小时")
                        }
                    }
                } catch (_: Exception) {}
                // 每 12 小时检查一次
                kotlinx.coroutines.delay(12 * 3600_000L)
            }
        }
    }

    override fun onDestroy() {
        // 待抢任务在 PendingGrabScheduler 进程级单例中，服务销毁不影响其执行
        ServiceState.updateRunning(false)
        ServiceState.updateStatus(ServiceStatus.Idle)
        monitorJob?.cancel()
        serviceScope.cancel()
        // 网络清理含 su 命令与 delay，放后台线程执行，避免主线程 runBlocking 阻塞引发 ANR
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            try {
                if (_config.value.useRootNetworkSwitch) {
                    LogBuffer.log("🧹 退出清理...")
                    RootNetworkManager.forceCleanup()
                    LogBuffer.log("💡 网络已恢复")
                }
            } catch (_: Exception) {
            }
        }
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val pendingOnly = intent?.getBooleanExtra(EXTRA_PENDING_ONLY, false) ?: false
        if (!pendingOnly) {
            intent?.let { applyConfigFromIntent(it) }
            if (monitorJob?.isActive != true) {
                monitorJob = serviceScope.launch { runLoop() }
                startTokenExpiryWatch()
            }
            // vipScheduler 不在此启动：此刻配置可能仍是 AppConfig() 默认值（四权益全开），
            // 会把已关闭的场次排进计划（2026-10-20 网易云误开火事故）。
            // 由 runLoop 从 DataStore 加载真实配置后再启动。
        }
        // 待抢调度始终启动：监控未开启时也保证到点自动抢
        if (pendingSchedulerJob?.isActive != true) {
            pendingSchedulerJob = serviceScope.launch { pendingSchedulerLoop() }
        }
        // 每日自动任务（签到/抽奖/收元宝）：补跑当日已到点任务 + 武装闹钟
        DailyTasksScheduler.ensureAndArm(this)
        // 权益场次闹钟：监控关闭时也能到点抢券（运行中则闹钟空跑，vipScheduler 已常驻）
        VipSlotScheduler.ensureAndArmAsync(this)
        if (pendingOnly && monitorJob?.isActive != true) {
            // 闹钟/开机拉起：待抢任务 + 每日任务 + 临近的权益场次。
            // 执行由进程级单例/一次性协程完成，处理完自停，下一次由新闹钟再拉起
            notificationHelper.showForeground("⏰ 定时任务调度中")
            serviceScope.launch {
                try {
                    PendingGrabScheduler.ensureScheduled(this@MonitorService, allowCatchUp = true)
                    // 仅闹钟模式从未加载过配置，先读 DataStore（否则 token 为空、开关为默认值）
                    val stored = try {
                        com.yourname.xiaocan.data.store.AppConfigStore(this@MonitorService).configFlow.first()
                    } catch (_: Exception) {
                        _config.value
                    }
                    _config.value = stored
                    // 闹钟唤醒（含凭证截止提醒闹钟）：并发跑一次凭证截止检查，进程被杀后的兜底。
                    // 独立协程，避免订单刷新耗时挤占下面的权益抢券窗口
                    serviceScope.launch {
                        try { VoucherDeadlineReminder.checkOnce(this@MonitorService) } catch (_: Exception) {}
                    }
                    // 权益场次临近（≤90s）：跑一次性抢券，抢完再退出；否则 60s 后退出
                    if (VipSlotScheduler.slotWithin(stored, System.currentTimeMillis(), 90_000L)) {
                        notificationHelper.showForeground("🔔 权益抢券准备中")
                        vipScheduler(oneShot = true)
                    } else {
                        delay(60_000)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
                if (monitorJob?.isActive != true) stopSelf()
            }
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private var vipJob: kotlinx.coroutines.Job? = null
    private var pendingSchedulerJob: kotlinx.coroutines.Job? = null
    private fun serverNowMs(): Long = VipGrabEngine.serverNow()

    override fun onBind(intent: Intent?): IBinder? = null

    private fun applyConfigFromIntent(intent: Intent) {
        val current = _config.value
        val blacklist = intent.getStringExtra(EXTRA_BLACKLIST)
            ?.split(",")
            ?.filter { it.isNotBlank() }
            ?: current.blacklist
        val filterPlatforms = intent.getStringExtra(EXTRA_FILTER_PLATFORMS)
            ?.split(",")
            ?.filter { it.isNotBlank() }
            ?: current.filterPlatforms
        val grabPlatforms = intent.getStringExtra(EXTRA_GRAB_PLATFORMS)
            ?.split(",")
            ?.filter { it.isNotBlank() }
            ?: current.grabPlatforms
        val grabKeywords = intent.getStringExtra(EXTRA_GRAB_KEYWORDS)
            ?.split(",")
            ?.filter { it.isNotBlank() }
            ?: current.grabKeywords
        _config.value = AppConfig(
            maxNetPrice = intent.getDoubleExtra(EXTRA_MAX_NET, current.maxNetPrice),
            minNetPrice = intent.getDoubleExtra(EXTRA_MIN_NET, current.minNetPrice),
            maxDistance = intent.getIntExtra(EXTRA_MAX_DIST, current.maxDistance),
            checkInterval = intent.getIntExtra(EXTRA_INTERVAL, current.checkInterval),
            wecomWebhookUrl = intent.getStringExtra(EXTRA_WECOM_URL) ?: current.wecomWebhookUrl,
            blacklist = blacklist,
            filterPlatforms = filterPlatforms,
            useLocalNotification = intent.getBooleanExtra(EXTRA_USE_LOCAL, current.useLocalNotification),
            useWecomPush = intent.getBooleanExtra(EXTRA_USE_WECOM, current.useWecomPush),
            useRootNetworkSwitch = intent.getBooleanExtra(EXTRA_USE_ROOT_SWITCH, current.useRootNetworkSwitch),
            themeMode = current.themeMode,
            autoGrab = intent.getBooleanExtra(EXTRA_AUTO_GRAB, current.autoGrab),
            minGrabNetPrice = intent.getDoubleExtra(EXTRA_MIN_GRAB_NET, current.minGrabNetPrice),
            maxGrabNetPrice = intent.getDoubleExtra(EXTRA_MAX_GRAB_NET, current.maxGrabNetPrice),
            grabPlatforms = grabPlatforms,
            grabWecomPush = intent.getBooleanExtra(EXTRA_GRAB_WECOM_PUSH, current.grabWecomPush),
            grabKeywords = grabKeywords,
            voucherDeadlineReminder = intent.getBooleanExtra(EXTRA_VOUCHER_DEADLINE_REMINDER, current.voucherDeadlineReminder),
            // 脏值不崩，解析失败沿用内存当前渠道
            voucherReminderChannel = intent.getStringExtra(EXTRA_VOUCHER_REMINDER_CHANNEL)?.let { runCatching { VoucherReminderChannel.valueOf(it) }.getOrNull() } ?: current.voucherReminderChannel,
            enableFeedFetch = intent.getBooleanExtra(EXTRA_ENABLE_FEED, current.enableFeedFetch),
            // 以下开关/时刻不随 startService 的 intent 传，沿用内存当前值；
            // 新进程首次启动时 runLoop 会紧接着用 DataStore 的真实配置覆盖（见 runLoop）
            dailySignIn = current.dailySignIn,
            grabBrandCard = current.grabBrandCard,
            grabMusicMember = current.grabMusicMember,
            grabFreeOrder = current.grabFreeOrder,
            grabRebateCard = current.grabRebateCard,
            dailyLottery = current.dailyLottery,
            lotteryTargetCount = current.lotteryTargetCount,
            lotteryHour = current.lotteryHour,
            lotteryMinute = current.lotteryMinute,
            dailyCollectYuanbao = current.dailyCollectYuanbao,
            collectHour = current.collectHour,
            collectMinute = current.collectMinute,
            signInHour = current.signInHour,
            signInMinute = current.signInMinute,
            token = intent.getStringExtra(EXTRA_TOKEN) ?: current.token,
            userId = intent.getStringExtra(EXTRA_USER_ID) ?: current.userId,
            silkId = intent.getIntExtra(EXTRA_SILK_ID, current.silkId),
        )
    }

    private fun startForegroundNotification(text: String) {
        val notification = notificationHelper.buildForegroundNotification(text)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NotificationHelper.FG_NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NotificationHelper.FG_NOTIF_ID, notification)
        }
    }

    // ── VIP 定时抢券（脚本 v4.9.x 策略移植：固定场次 + VipGrabEngine 齐射）──

    private suspend fun vipScheduler(oneShot: Boolean = false) {
        var grabbedBrandToday = ""
        var grabbedFreeToday = ""
        var grabbedRebateToday = ""
        val grabbedTencent = mutableSetOf<Long>()
        var hasLoggedAllClosed = false
        var loggedToggles = false

        // 引擎推送钩子（权益抢券结果走企微，遵守"企业微信推送"总开关）
        VipGrabHooks.pushWecom = { url, content ->
            val c = _config.value
            if (c.useWecomPush && !url.isNullOrBlank()) notificationHelper.pushWecom(url, content)
        }

        while (kotlinx.coroutines.currentCoroutineContext().isActive) {
            val now = serverNowMs()

            // 每轮都重新读取开关，避免关闭后仍补抢；全关时节流日志避免刷屏
            val cfg = _config.value
            if (VipSlots.allOff(cfg)) {
                if (!hasLoggedAllClosed) {
                    LogBuffer.log("⏸ 权益抢券已全关闭")
                    hasLoggedAllClosed = true
                }
                if (oneShot) return
                delay(60_000)
                continue
            }
            hasLoggedAllClosed = false
            if (!loggedToggles) {
                loggedToggles = true
                val enabledVip = buildList {
                    if (cfg.grabRebateCard) add("返利")
                    if (cfg.grabBrandCard) add("大牌")
                    if (cfg.grabMusicMember) add("网易云")
                    if (cfg.grabFreeOrder) add("免单")
                }.joinToString(" / ")
                LogBuffer.log("🎛 权益抢券已开启: $enabledVip")
            }

            // 构建今天场次（VipSlots 与场次闹钟共用同一份定义）
            val slots = VipSlots.build(cfg, now)
            val next = slots.firstOrNull { it.first > now + 2000 }
            if (next == null) {
                if (oneShot) return
                delay(60_000)
                continue
            }
            // 一次性模式（闹钟拉起）：只处理眼前这一场，避免为遥远场次长时间占服务
            if (oneShot && next.first > System.currentTimeMillis() + 120_000) return
            val target = next.first
            val kinds = slots.filter { it.first == target }.map { it.second }

            val today2 = java.text.SimpleDateFormat("yyyyMMdd").format(java.util.Date())
            val liveCfg = _config.value
            val activeKinds = kinds.filter { k ->
                when (k) {
                    "brand" -> liveCfg.grabBrandCard
                    "free" -> liveCfg.grabFreeOrder
                    "rebate" -> liveCfg.grabRebateCard
                    "tencent" -> liveCfg.grabMusicMember
                    else -> true
                }
            }
            if (activeKinds.isEmpty()) {
                delay(60_000)
                continue
            }
            if (activeKinds.size != kinds.size) {
                LogBuffer.log("⏭ 已过滤关闭的权益: ${kinds - activeKinds.toSet()}")
            }

            // 等到最早一包发送时刻（脚本 wait_to_timestamp 移植），再齐射
            val loc = com.yourname.xiaocan.data.model.Location(0, "vip", "39.9042", "116.4074", 110101)
            val api = XiaochanApi(loc, liveCfg)
            val webhook = liveCfg.wecomWebhookUrl.ifBlank { null }
            val lead = VipGrabEngine.ARRIVAL_OFFSETS_MS_ARR.first()
            val warmN = 8 + 3 + 2

            try {
                val latency = withContext(Dispatchers.IO) {
                    VipGrabEngine.waitToTimestamp(api, target, lead, warmN)
                }
                // 等待期间开关可能被关闭（或配置刚从 DataStore 加载）：开火前按最新配置复检一次
                val fireCfg = _config.value
                val fireKinds = activeKinds.filter { k ->
                    when (k) {
                        "brand" -> fireCfg.grabBrandCard
                        "free" -> fireCfg.grabFreeOrder
                        "rebate" -> fireCfg.grabRebateCard
                        "tencent" -> fireCfg.grabMusicMember
                        else -> true
                    }
                }
                if (fireKinds.isEmpty()) {
                    LogBuffer.log("⏭ 开抢前开关均已关闭，跳过本场: ${activeKinds.joinToString()}")
                } else if (fireKinds.size != activeKinds.size) {
                    LogBuffer.log("⏭ 开抢前已关闭: ${activeKinds - fireKinds.toSet()}")
                }
                for (kind in fireKinds) {
                    val already = when (kind) {
                        "brand" -> grabbedBrandToday == today2
                        "free" -> grabbedFreeToday == today2
                        "rebate" -> grabbedRebateToday == today2
                        "tencent" -> target in grabbedTencent
                        else -> true
                    }
                    if (already) continue
                    when (kind) {
                        "brand" -> grabbedBrandToday = today2
                        "free" -> grabbedFreeToday = today2
                        "rebate" -> grabbedRebateToday = today2
                        "tencent" -> grabbedTencent.add(target)
                    }
                    val (offsets, catchup) = if (kind == "rebate") {
                        VipGrabEngine.REBATE_OFFSETS_MS_ARR to false
                    } else {
                        VipGrabEngine.ARRIVAL_OFFSETS_MS_ARR to true
                    }
                    VipGrabEngine.fireGrab(
                        grabOne = {
                            when (kind) {
                                "brand" -> api.grabBrandCards()
                                "free" -> api.grabFreeOrder()
                                "rebate" -> api.grabRebateCards()
                                else -> api.grabTencent()
                            }
                        },
                        label = when (kind) {
                            "brand" -> "🎫 大牌券"; "free" -> "🆓 免单券"
                            "rebate" -> "💰 返利券"; else -> "🎵 网易云会员"
                        },
                        title = when (kind) {
                            "brand" -> "🎫 大牌券 9:30"; "free" -> "🆓 免单券 14:00"
                            "rebate" -> "💰 返利券 9:00"; else -> "🎵 网易云会员"
                        },
                        latencyMs = latency,
                        offsets = offsets,
                        targetMs = target,
                        enableCatchup = catchup,
                        webhook = webhook,
                    )
                    // 同刻多权益共用一次校时与预热，逐券齐射
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                LogBuffer.log("⚠️ 权益抢券异常: ${e.message?.take(80)}")
            }
            // 一次性模式（闹钟拉起）：这一场已处理完，退出让服务自停
            if (oneShot) return
            // 场次后进入下一轮扫描（下一场通常在小时级之外）
            delay(1000)
        }
    }


    private suspend fun runLoop() {
        ServiceState.updateRunning(true)
        ServiceState.updateStatus(ServiceStatus.Starting)

        // 兜底：若进程被系统回收后重新启动，从 DataStore 读取最新配置
        val storedConfig = try {
            com.yourname.xiaocan.data.store.AppConfigStore(this@MonitorService).configFlow.first()
        } catch (_: Exception) {
            AppConfig()
        }
        _config.value = storedConfig

        // STICKY 重启时 intent 为 null，onStartCommand 里的 vipJob 启动判断读到的是空配置；
        // 此处配置已从 DataStore 加载完成，补一次启动，避免权益抢券静默失效
        if (vipJob?.isActive != true && _config.value.token.isNotBlank()) {
            vipJob = serviceScope.launch { vipScheduler() }
        }

        val loopConfig = _config.value
        LogBuffer.log("🚀 监控已就绪 · 实付 ${loopConfig.minNetPrice}~${loopConfig.maxNetPrice} 元")
        LogBuffer.log("🔑 认证: ${if (loopConfig.token.isNotBlank()) "已配置(silkId=${loopConfig.silkId})" else "⚠️ 未配置 — 拉取活动不带账号，容易被限流"}")

        val today = dateFormat.format(Date())
        val seenDao = database.seenPromoDao()
        withContext(Dispatchers.IO) { seenDao.deleteOld(today) }
        val seen = mutableSetOf<String>().apply {
            addAll(withContext(Dispatchers.IO) { seenDao.getTodaySeen(today) })
        }
        LogBuffer.log("📋 已加载 ${seen.size} 条今日推送记录")
        ServiceState.updateStatus(ServiceStatus.Running)

        while (kotlinx.coroutines.currentCoroutineContext().isActive) {
            val cfg = _config.value
            val locations = withContext(Dispatchers.IO) { database.locationDao().getEnabledList().take(1) }
            if (locations.isEmpty()) {
                LogBuffer.log("⚠️ 没有启用的地址，请在地址管理中添加")
                ServiceState.updateStatus(ServiceStatus.NoLocation)
                delay(cfg.checkInterval * 1000L + (Math.random() * 60_000L - 30_000L).toLong())
                continue
            }

            val location = pickNextLocation(locations)
            ServiceState.updateLocation(location.name)

            // IP 被封时跳过我正常轮询，让后台重试独立工作
            if (ServiceState.state.value.status is ServiceStatus.IpBlocked) {
                LogBuffer.log("⏳ 等待限流恢复，跳过本轮")
                notificationHelper.showForeground("⏳ 等待恢复 (${location.name})")
                ensurePendingGrabJobsWhenBlocked()
                delay(IP_BLOCK_RETRY_INTERVAL_MS)
                continue
            }

            ServiceState.updateStatus(ServiceStatus.Running)
            LogBuffer.log("📍 当前地址: ${location.name} (${location.latitude}, ${location.longitude})")

            val api = XiaochanApi(location.toModel(), cfg)
            val result = runCatching { executeRound(api, location, seen, today, cfg) }

            result.onFailure { error ->
                handleRoundError(error, api, location, seen, today, cfg)
            }

            // 如果 handleRoundError 触发了 IP 被封，不覆盖状态，跳过正常收尾
            if (ServiceState.state.value.status is ServiceStatus.IpBlocked) {
                ensurePendingGrabJobsWhenBlocked()
                delay(IP_BLOCK_RETRY_INTERVAL_MS)
                continue
            }

            val stats = ServiceState.state.value.stats
            notificationHelper.showForeground(
                "📍${location.name} 本轮: ${stats.promoCount}/${stats.goodCount}/${stats.pushCount} | 下次 ${cfg.checkInterval}s"
            )
            ServiceState.updateStatus(ServiceStatus.Waiting)
            delay(cfg.checkInterval * 1000L)
            ServiceState.updateStatus(ServiceStatus.Running)
        }
    }

    private var locationIndex = 0
    private fun pickNextLocation(locations: List<LocationEntity>): LocationEntity {
        val loc = locations[locationIndex % locations.size]
        locationIndex = (locationIndex + 1) % locations.size
        return loc
    }

    private val prefs by lazy { getSharedPreferences("monitor_prefs", MODE_PRIVATE) }
    /** 每日饭票领取日期（yyyyMMdd），每天只领一次 */
    private var lastMealTicketDay: String
        get() = prefs.getString("lastMealTicketDay", "") ?: ""
        set(value) { prefs.edit().putString("lastMealTicketDay", value).apply() }
    /** Token 预警去重键（yyyyMMdd-档位），同档位每天最多推一次 */
    private var lastTokenWarnKey: String
        get() = prefs.getString("lastTokenWarnKey", "") ?: ""
        set(value) { prefs.edit().putString("lastTokenWarnKey", value).apply() }

    private suspend fun executeRound(
        api: XiaochanApi,
        location: LocationEntity,
        seen: MutableSet<String>,
        today: String,
        cfg: AppConfig,
    ) {
        // 每日饭票（签到已迁移到 DailyTasksScheduler，严格按用户设定的时刻执行；
        // 此处只领饭票，避免监控一开就在任意时刻提前签到、让"签到时间"设置失效）
        if (cfg.token.isNotBlank()) {
            val needMealTicket = (lastMealTicketDay != today)
            if (needMealTicket) {
                val mealTicketStatus = try {
                    val (got, _) = api.receiveDailyMealTickets()
                    lastMealTicketDay = today
                    if (got > 0) "🍚 每日饭票已领取 +$got" else "🍚 每日饭票领取完成"
                } catch (e: Exception) {
                    "🍚 饭票领取异常: ${e.message?.take(30)}"
                }
                LogBuffer.log("📅 $mealTicketStatus")
            }
        }
        if (cfg.useRootNetworkSwitch) {
            RootNetworkManager.switchToMobile()
        }
        try {
        val promos = api.getList().toMutableList()
        // 补充 Feed 推荐活动（需开启设置里的开关）
        try {
            if (cfg.enableFeedFetch) {
                val feedPromos = api.getFeedPromotions()
                // 多维度去重：主列表已有的活动/店铺（包括中英文括号差异）绝不重复添加
                fun normStoreName(n: String) = n.replace("（", "(").replace("）", ")").replace(" ", "").trim()

                val mainPromoIds = promos.mapNotNull { if (it.promotionId > 0) it.promotionId else null }.toSet()
                val mainStoreIds = promos.mapNotNull { if (it.sid > 0) it.sid else null }.toSet()
                val mainStoreNamesNorm = promos.map { normStoreName(it.name) }.toSet()

                val addedPromoIds = mutableSetOf<Long>()
                val addedStorePlatformKeys = mutableSetOf<String>()

                feedPromos.forEach { fp ->
                    // 1. 活动 ID 已在主列表或本轮已添加的 Feed 中 -> 绝对跳过
                    if (fp.promotionId > 0 && (fp.promotionId in mainPromoIds || fp.promotionId in addedPromoIds)) return@forEach
                    // 2. 店铺 ID 已在主列表中 -> 主列表已有该店，Feed 不重复补充
                    if (fp.sid > 0 && fp.sid in mainStoreIds) return@forEach
                    // 3. 店铺名（归一化中英文括号/空格）已在主列表中 -> 跳过
                    val normName = normStoreName(fp.name)
                    if (normName in mainStoreNamesNorm) return@forEach

                    // 4. Feed 内部防同店同平台同时间重复
                    val feedKey = "${fp.sid}_${fp.platformType}_${fp.startTime}"
                    if (feedKey in addedStorePlatformKeys) return@forEach

                    promos.add(fp)
                    if (fp.promotionId > 0) addedPromoIds.add(fp.promotionId)
                    addedStorePlatformKeys.add(feedKey)
                }
            }
        } catch (_: Exception) {}
        ServiceState.setLatestPromos(promos, cfg)
        // 持久化到数据库，重启不丢失
        withContext(Dispatchers.IO) {
            try {
                val json = org.json.JSONArray().apply {
                    promos.forEach { p -> put(org.json.JSONObject().apply {
                        put("name", p.name); put("pid", p.pid); put("promotionId", p.promotionId)
                        put("platform", p.platform); put("platformType", p.platformType)
                        put("net", p.net); put("orderAmount", p.orderAmount); put("rebate", p.rebate)
                        put("stock", p.stock); put("distance", p.distance)
                        put("startTime", p.startTime); put("icon", p.icon)
                    })}
                }.toString()
                database.promoCacheDao().save(PromoCacheEntity(jsonData = json))
            } catch (_: Exception) {}
        }

        val goodCount = promos.count { p ->
            p.net >= cfg.minNetPrice && p.net <= cfg.maxNetPrice && p.stock > 0 &&
            (cfg.filterPlatforms.isEmpty() || p.platform in cfg.filterPlatforms)
        }
        ServiceState.updateStats(
            MonitorStats(promoCount = promos.size, goodCount = goodCount, pushCount = 0)
        )
        LogBuffer.log("📊 本轮拉取 ${promos.size} 个活动，符合条件 $goodCount 个")

        // Feed 活动也推送，但按 pid 每日仅推一次（取消之前的完全拦截）
        var pushed = 0
        for (promo in promos) {
            if (!shouldPush(promo, seen, cfg)) continue
            seen.add(promo.pid)
            withContext(Dispatchers.IO) {
                database.seenPromoDao().insert(SeenPromoEntity(promo.pid, today))
            }
            pushPromo(promo, location.name, cfg)
            LogBuffer.log("  推送: ${promo.name}")
            pushed++
        }

        ServiceState.updateStats(
            ServiceState.state.value.stats.copy(pushCount = pushed)
        )

        // 自动抢单
        if (cfg.autoGrab && cfg.token.isNotBlank() && cfg.userId.isNotBlank() && cfg.silkId != 0) {
            val todayStart = java.util.Calendar.getInstance().apply {
                set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
                set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
            }.timeInMillis
            val grabbedStoreNames = withContext(Dispatchers.IO) {
                database.grabbedOrderDao().getRecent(todayStart).first().map { it.name }.toSet()
            }
            // 同名店铺只抢一个平台，按优先级：饿了么(2) > 美团(1) > 京东(3)
            val pp = mapOf("饿了么" to 2, "美团" to 1, "京东" to 3)
            val candidates = promos
                .filter { p -> p.name !in grabbedStoreNames && shouldGrab(p, cfg) }
                .groupBy { it.name }
                .mapNotNull { (_, group) -> group.minByOrNull { pp[it.platform] ?: 99 } }
            var grabbed = 0
            for (promo in candidates) {
                val result = runCatching { api.grabOrder(promo.promotionId, promo.platformType) }
                result.onSuccess { res ->
                    if (res.success && res.promotionOrderId != 0L) {
                        withContext(Dispatchers.IO) {
                            database.grabbedOrderDao().insert(
                                GrabbedOrderEntity(
                                    promotionOrderId = res.promotionOrderId,
                                    orderIdStr = res.orderId,
                                    pid = promo.pid,
                                    name = promo.name,
                                    platform = promo.platform,
                                    orderAmount = promo.orderAmount,
                                    cashbackAmount = promo.rebate,
                                    createTime = System.currentTimeMillis(),
                                    icon = promo.icon,
                                    status = 0,
                                )
                            )
                        }
                        LogBuffer.log("  抢单成功: ${promo.name} (${promo.platform})")
                        // 自动延时 2 小时（与待抢/手动抢单路径保持一致）：
                        // fire-and-forget，多个候选订单不被每单 2 秒的延时串行拖慢；异常只记日志
                        serviceScope.launch {
                            try {
                                kotlinx.coroutines.delay(2000)
                                val delayed = api.delayOrderTwoHours(res.promotionOrderId, promo.platformType)
                                LogBuffer.log(if (delayed) "  ⏱ 已自动延长 2 小时" else "  ⚠️ 自动延时接口返回 false")
                            } catch (e: Exception) {
                                LogBuffer.log("  ⚠️ 自动延时异常: ${e.message}")
                            }
                        }
                        pushGrabResult(promo, res, cfg)
                        grabbed++
                    } else {
                        LogBuffer.log("  抢单失败: ${promo.name} — ${res.message} | ${res.rawResponse.take(120)}")
                    }
                }.onFailure { e ->
                    LogBuffer.log("  抢单异常: ${promo.name} — ${e.message?.take(60)}")
                }
            }
            val currentStats = ServiceState.state.value.stats
            ServiceState.updateStats(currentStats.copy(grabbedCount = currentStats.grabbedCount + grabbed))
        }

        // ── 处理待抢订单：到点抢单 + 库存监控 ──
        processPendingGrabs(api, location, promos, cfg)

        api.doMixCall()
        } finally {
            if (cfg.useRootNetworkSwitch) {
                RootNetworkManager.switchToWifi()
                LogBuffer.log("📶 WiFi 已恢复")
            }
        }
    }

    private fun shouldPush(promo: StorePromotion, seen: Set<String>, cfg: AppConfig): Boolean {
        if (promo.pid in seen) return false
        if (promo.net < cfg.minNetPrice || promo.net > cfg.maxNetPrice) return false
        if (promo.stock <= 0) return false
        if (promo.distance > cfg.maxDistance) return false
        if (cfg.filterPlatforms.isNotEmpty() && promo.platform !in cfg.filterPlatforms) return false
        if (cfg.blacklist.any { it in promo.name }) return false
        return true
    }

    private suspend fun pushPromo(promo: StorePromotion, locationName: String, cfg: AppConfig) {
        notificationHelper.pushPromo(
            promo,
            cfg.useLocalNotification,
            cfg.useWecomPush,
            cfg.wecomWebhookUrl
        )
        withContext(Dispatchers.IO) {
            database.pushHistoryDao().insert(
                PushHistoryEntity(
                    pid = promo.pid,
                    name = promo.name,
                    platform = promo.platform,
                    netPrice = promo.net,
                    locationName = locationName,
                    pushTime = System.currentTimeMillis()
                )
            )
        }
    }

    private suspend fun handleRoundError(
        error: Throwable,
        api: XiaochanApi,
        location: LocationEntity,
        seen: MutableSet<String>,
        today: String,
        cfg: AppConfig,
    ) {
        val message = error.message ?: ""
        if (error is XiaochanApi.ApiException && "403" in message) {
            LogBuffer.log("🚫 请求被拒(403)，可能是账号限流，${IP_BLOCK_RETRY_INTERVAL_MS / 1000}s 后重试；如持续请切换网络")
            XiaochanApi.evictConnectionPool()
            ServiceState.updateStatus(ServiceStatus.IpBlocked)
            notificationHelper.pushIpBlocked(cfg.useWecomPush, cfg.wecomWebhookUrl)
            // 后台异步重试，不阻塞主循环；重试内部自行管理 WiFi 切换
            serviceScope.launch {
                retryAfterIpBlocked(api, location, seen, today, cfg)
                // 重试结束（成功/超时）确保 WiFi 恢复
                if (cfg.useRootNetworkSwitch) {
                    RootNetworkManager.switchToWifi()
                }
                if (ServiceState.state.value.status is ServiceStatus.IpBlocked) {
                    ServiceState.updateStatus(ServiceStatus.Running)
                }
            }
        } else {
            if (cfg.useRootNetworkSwitch) {
                RootNetworkManager.switchToWifi()
            }
            LogBuffer.log("⚠️ 错误: ${message.take(80)}")
            ServiceState.updateStatus(ServiceStatus.Error(message.take(40)))
            delay(ERROR_DELAY_MS)
        }
    }

    private suspend fun retryAfterIpBlocked(
        api: XiaochanApi,
        location: LocationEntity,
        seen: MutableSet<String>,
        today: String,
        cfg: AppConfig,
    ) {
        val start = System.currentTimeMillis()
        var attempt = 0
        while (System.currentTimeMillis() - start < IP_BLOCK_RETRY_TIMEOUT_MS) {
            attempt++
            // 指数退避：30s, 60s, 90s...最大 300s（30s 起步，尽快探测限流恢复）
            val backoff = (30_000L * attempt).coerceAtMost(300_000L)
            delay(backoff)
            val currentCfg = _config.value
            if (currentCfg.useRootNetworkSwitch) {
                RootNetworkManager.switchToMobile()
                RootNetworkManager.resetDataConnection()
            }
            // 每次重试清连接池 + 用最新配置创建新 API
            XiaochanApi.evictConnectionPool()
            val retryApi = XiaochanApi(location.toModel(), currentCfg)
            notificationHelper.showForeground("⏳ IP 恢复重试 #$attempt (${location.name})")
            val retryResult = runCatching { retryApi.getList() }
            retryResult.onSuccess { promos ->
                LogBuffer.log("✅ 第 ${attempt} 次重试成功")
                ServiceState.setLatestPromos(promos, currentCfg)
                val goodCount = promos.count { p ->
                    p.net >= currentCfg.minNetPrice && p.net <= currentCfg.maxNetPrice && p.stock > 0 &&
                    (currentCfg.filterPlatforms.isEmpty() || p.platform in currentCfg.filterPlatforms)
                }
                ServiceState.updateStats(
                    MonitorStats(promoCount = promos.size, goodCount = goodCount, pushCount = 0)
                )
                processRetryPromos(promos, seen, today, currentCfg, location.name)
                if (currentCfg.useRootNetworkSwitch) {
                    RootNetworkManager.switchToWifi()
                }
                ServiceState.updateStatus(ServiceStatus.Running)
                LogBuffer.log("📍 IP 恢复，继续正常监控")
                return
            }.onFailure { e ->
                val sec = (System.currentTimeMillis() - start) / 1000
                val msg = e.message ?: ""
                LogBuffer.log(
                    if ("403" in msg) "⏳ 仍 403 (${sec}s，已重试 $attempt 次)"
                    else "⚠️ 错误(${sec}s): ${msg.take(60)}"
                )
            }
        }
        LogBuffer.log("⏰ IP 重试超时（${IP_BLOCK_RETRY_TIMEOUT_MS / 1000}s），放弃本轮，下次轮询再试")
        ServiceState.updateStatus(ServiceStatus.Running)
    }

    private suspend fun processRetryPromos(
        promos: List<StorePromotion>,
        seen: MutableSet<String>,
        today: String,
        cfg: AppConfig,
        locationName: String,
    ) {
        var pushed = 0
        for (promo in promos) {
            if (!shouldPush(promo, seen, cfg)) continue
            seen.add(promo.pid)
            withContext(Dispatchers.IO) {
                database.seenPromoDao().insert(SeenPromoEntity(promo.pid, today))
            }
            pushPromo(promo, locationName, cfg)
            LogBuffer.log("  推送: ${promo.name}")
            pushed++
        }
        ServiceState.updateStats(
            ServiceState.state.value.stats.copy(pushCount = pushed)
        )
    }

    private fun shouldGrab(promo: StorePromotion, cfg: AppConfig): Boolean {
        if (promo.promotionId == 0L) return false
        if (promo.platformType == 0) return false
        // 未到开始时间不抢（00:00 表示不限时，跳过检查）
        if (promo.startTime != "00:00") {
            val parts = promo.startTime.split(":")
            val startHour = parts.getOrNull(0)?.toIntOrNull() ?: 0
            val startMinute = parts.getOrNull(1)?.toIntOrNull() ?: 0
            val now = java.util.Calendar.getInstance()
            val nowHour = now.get(java.util.Calendar.HOUR_OF_DAY)
            val nowMinute = now.get(java.util.Calendar.MINUTE)
            if (nowHour < startHour || (nowHour == startHour && nowMinute < startMinute)) return false
        }
        // 关键字作为额外筛选：配置后必须命中，未命中直接排除；其余条件仍需同时满足
        if (cfg.grabKeywords.isNotEmpty() && cfg.grabKeywords.none { it in promo.name }) return false
        if (promo.platform !in cfg.grabPlatforms) return false
        if (promo.net <= cfg.minGrabNetPrice || promo.net > cfg.maxGrabNetPrice) return false
        if (promo.stock <= 0) return false
        if (promo.distance > cfg.maxDistance) return false
        if (cfg.blacklist.any { it in promo.name }) return false
        return true
    }

    /**
     * 处理待抢订单：库存监控（每轮）；调度与到点执行统一交给进程级
     * PendingGrabScheduler（监控关闭/进程被杀/重启时也能执行）。
     */
    private suspend fun processPendingGrabs(
        api: XiaochanApi,
        location: LocationEntity,
        promos: List<StorePromotion>,
        cfg: AppConfig,
    ) {
        val pendingDao = database.pendingGrabDao()
        val pendingList = withContext(Dispatchers.IO) { pendingDao.getPendingList() }
        if (pendingList.isEmpty()) return

        for (grab in pendingList) {
            // 本轮活动列表未包含该任务（切换地址/未启用 Feed 等）→ 保持现状，不作判断
            val matched = promos.find { it.pid == grab.pid } ?: continue

            // 到点前库存降到 0：没东西可抢，自动取消任务并推送失败通知
            if (matched.stock <= 0) {
                withContext(Dispatchers.IO) { pendingDao.deleteById(grab.id) }
                LogBuffer.log("⏹ 库存为 0，已自动取消待抢: ${grab.name}")
                notificationHelper.pushGrabStopped(
                    grab.name, grab.platform, "库存已为 0，任务已自动取消",
                    cfg.useLocalNotification, cfg.useWecomPush, cfg.wecomWebhookUrl
                )
                continue
            }

            // 库存仅剩 1 份：提醒一次。放在"数值变化"判断之外——任务添加时库存就是 1 也会提醒
            if (matched.stock == 1 && !grab.stockNotified) {
                LogBuffer.log("⚠️ 库存紧张: ${grab.name} 仅剩 1 份")
                notificationHelper.pushStockAlert(
                    grab.name, grab.platform, grab.net, grab.startTime,
                    cfg.useLocalNotification, cfg.useWecomPush, cfg.wecomWebhookUrl
                )
                withContext(Dispatchers.IO) {
                    pendingDao.update(grab.copy(stock = matched.stock, stockNotified = true))
                }
                continue
            }

            // 其余情况同步库存；库存回到 >1 时重置"已提醒"标记，下次降到 1 可再次提醒
            if (matched.stock != grab.stock || (matched.stock > 1 && grab.stockNotified)) {
                withContext(Dispatchers.IO) {
                    pendingDao.update(grab.copy(stock = matched.stock, stockNotified = false))
                }
            }
        }

        // ── 调度与到点执行（进程级，监控关闭时同样生效）──
        PendingGrabScheduler.ensureScheduled(this, allowCatchUp = true)
    }

    /** 待抢订单独立调度器：不受拉活动轮询(8分钟)和限流影响，30s 自查一次。
     *  调度与执行在进程级 PendingGrabScheduler 中，服务停止/进程被杀后任务仍会执行。 */
    private suspend fun pendingSchedulerLoop() {
        while (kotlinx.coroutines.currentCoroutineContext().isActive) {
            try {
                val blocked = ServiceState.state.value.status is ServiceStatus.IpBlocked
                PendingGrabScheduler.ensureScheduled(this, allowCatchUp = !blocked)
            } catch (e: kotlinx.coroutines.CancellationException) {
                // 服务销毁时的正常取消，不能当异常记录（否则日志出现"Job was cancelled"噪音）
                throw e
            } catch (e: Exception) {
                LogBuffer.log("⚠️ 定时抢调度异常: ${e.message?.take(60)}")
            }
            delay(30_000)
        }
    }

    /** 兼容入口：限流期间 allowCatchUp=false，避免徒劳补抢加重风控 */
    private suspend fun ensurePendingGrabJobsWhenBlocked(allowCatchUp: Boolean = false) {
        PendingGrabScheduler.ensureScheduled(this, allowCatchUp = allowCatchUp)
    }

    private fun pushGrabResult(
        promo: StorePromotion,
        result: com.yourname.xiaocan.data.api.GrabResult,
        cfg: AppConfig,
    ) {
        if (!cfg.grabWecomPush || cfg.wecomWebhookUrl.isBlank()) return
        val msg = buildString {
            appendLine("🎉 自动抢单成功")
            appendLine("门店：${promo.name}")
            appendLine("平台：${promo.platform}")
            appendLine("实付：${promo.net}元")
            appendLine("订单号：${result.orderId}")
        }
        notificationHelper.pushWecom(cfg.wecomWebhookUrl, msg)
    }

    private val dateFormat = SimpleDateFormat("yyyyMMdd", Locale.getDefault())
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
}
