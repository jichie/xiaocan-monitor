package com.yourname.xiaocan.data.repository

import android.content.Context
import org.json.JSONObject
import android.content.Intent
import com.yourname.xiaocan.data.api.AddressResult
import com.yourname.xiaocan.data.api.XiaochanApi
import com.yourname.xiaocan.data.db.AppDatabase
import com.yourname.xiaocan.data.db.GrabbedOrderEntity
import com.yourname.xiaocan.data.db.LocationEntity
import com.yourname.xiaocan.data.db.PendingGrabEntity
import com.yourname.xiaocan.data.db.PromoCacheEntity
import com.yourname.xiaocan.data.model.AppConfig
import com.yourname.xiaocan.data.model.DashboardUiState
import com.yourname.xiaocan.data.model.Location
import com.yourname.xiaocan.data.model.toModel
import com.yourname.xiaocan.data.store.AppConfigStore
import com.yourname.xiaocan.service.MonitorService
import com.yourname.xiaocan.service.ServiceState
import com.yourname.xiaocan.util.LogBuffer
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

/**
 * 数据仓库：统一封装配置、数据库、服务状态与日志流。
 *
 * 采用懒汉式单例，避免 Application 之外重复初始化。
 */
class XiaochanRepository private constructor(
    private val appContext: Context,
    private val configStore: AppConfigStore,
    private val database: AppDatabase,
) {
    companion object {
        @Volatile
        private var INSTANCE: XiaochanRepository? = null

        fun getInstance(context: Context): XiaochanRepository {
            val app = context.applicationContext
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: XiaochanRepository(
                    app,
                    AppConfigStore(app),
                    AppDatabase.getInstance(app)
                ).also { INSTANCE = it }
            }
        }
    }

    /** 后台作用域：抢单成功后的自动延时等 fire-and-forget 任务，不阻塞抢单关键路径 */
    private val bgScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    /**
     * 已发起过自动延时的订单（进程级去重）。
     * 抢单成功路径与订单列表刷新路径都会延时同一单，第二次请求服务端必然返回
     * 任务定义（不含 if_delay_success）而不是成功标记，会打出一条误导性的失败日志。
     */
    private val autoDelayedOrderIds = java.util.Collections.synchronizedSet(mutableSetOf<Long>())

    /** 该订单是否已发起过自动延时（供订单列表刷新路径判断，避免重复请求） */
    fun isAutoDelayRequested(promotionOrderId: Long): Boolean =
        autoDelayedOrderIds.contains(promotionOrderId)

    val configFlow: Flow<AppConfig> = configStore.configFlow
    val serviceState = ServiceState.state
    val logsFlow: Flow<List<String>> = LogBuffer.logs
    val locationsFlow: Flow<List<LocationEntity>> = database.locationDao().getAll()
    val grabbedOrdersFlow: Flow<List<GrabbedOrderEntity>> = database.grabbedOrderDao().getAll()
    val pendingGrabsFlow: Flow<List<PendingGrabEntity>> = database.pendingGrabDao().getPending()

    /** 仪表盘聚合状态 */
    val dashboardUiState: Flow<DashboardUiState> = combine(
        serviceState,
        logsFlow,
        database.pushHistoryDao().getRecent(System.currentTimeMillis() - 48 * 3600 * 1000L),
        database.grabbedOrderDao().getRecent(System.currentTimeMillis() - 48 * 3600 * 1000L)
    ) { state, logs, history, orders ->
        DashboardUiState(
            isRunning = state.isRunning,
            status = state.status,
            currentLocation = state.currentLocation,
            stats = state.stats.copy(grabbedCount = orders.size),
            filteredPromos = state.filteredPromos,
            logs = logs,
            pushHistory = history,
            grabbedOrders = orders
        )
    }

    /** 当前配置快照 */
    suspend fun currentConfig(): AppConfig = configFlow.first()

    suspend fun saveConfig(config: AppConfig) {
        configStore.saveConfig(config)
        MonitorService.setConfig(config)
        ServiceState.refreshFilter(config)
        // 自动任务时刻/权益开关可能被修改，重新武装每日与权益场次闹钟
        com.yourname.xiaocan.service.DailyTasksScheduler.rearm(appContext)
        com.yourname.xiaocan.service.VipSlotScheduler.ensureAndArmAsync(appContext)
    }

    fun startService(config: AppConfig) {
        val intent = Intent(appContext, MonitorService::class.java).apply {
            putExtra(MonitorService.EXTRA_MAX_NET, config.maxNetPrice)
            putExtra(MonitorService.EXTRA_MIN_NET, config.minNetPrice)
            putExtra(MonitorService.EXTRA_MAX_DIST, config.maxDistance)
            putExtra(MonitorService.EXTRA_INTERVAL, config.checkInterval)
            putExtra(MonitorService.EXTRA_WECOM_URL, config.wecomWebhookUrl)
            putExtra(MonitorService.EXTRA_BLACKLIST, config.blacklist.joinToString(","))
            putExtra(MonitorService.EXTRA_FILTER_PLATFORMS, config.filterPlatforms.joinToString(","))
            putExtra(MonitorService.EXTRA_USE_LOCAL, config.useLocalNotification)
            putExtra(MonitorService.EXTRA_USE_WECOM, config.useWecomPush)
            putExtra(MonitorService.EXTRA_USE_ROOT_SWITCH, config.useRootNetworkSwitch)
            putExtra(MonitorService.EXTRA_AUTO_GRAB, config.autoGrab)
            putExtra(MonitorService.EXTRA_MIN_GRAB_NET, config.minGrabNetPrice)
            putExtra(MonitorService.EXTRA_MAX_GRAB_NET, config.maxGrabNetPrice)
            putExtra(MonitorService.EXTRA_GRAB_PLATFORMS, config.grabPlatforms.joinToString(","))
            putExtra(MonitorService.EXTRA_GRAB_WECOM_PUSH, config.grabWecomPush)
            putExtra(MonitorService.EXTRA_GRAB_KEYWORDS, config.grabKeywords.joinToString(","))
            putExtra(MonitorService.EXTRA_VOUCHER_DEADLINE_REMINDER, config.voucherDeadlineReminder)
            putExtra(MonitorService.EXTRA_VOUCHER_REMINDER_CHANNEL, config.voucherReminderChannel.name)
            putExtra(MonitorService.EXTRA_ENABLE_FEED, config.enableFeedFetch)
            putExtra(MonitorService.EXTRA_TOKEN, config.token)
            putExtra(MonitorService.EXTRA_USER_ID, config.userId)
            putExtra(MonitorService.EXTRA_SILK_ID, config.silkId)
        }
        appContext.startForegroundService(intent)
    }

    fun stopService() {
        appContext.stopService(Intent(appContext, MonitorService::class.java))
    }

    suspend fun getEnabledLocations(): List<LocationEntity> =
        database.locationDao().getEnabledList().take(1)

    suspend fun addLocation(name: String, lat: String, lng: String, cityCode: Int) {
        val existingEnabled = database.locationDao().getEnabledList()
        database.locationDao().insert(
            LocationEntity(
                name = name.trim(),
                latitude = lat.trim(),
                longitude = lng.trim(),
                cityCode = cityCode,
                // 一次仅允许启用一个地址：若当前无启用地址则默认启用，否则默认停用由用户单选切换
                enabled = existingEnabled.isEmpty(),
                orderIndex = 0
            )
        )
    }

    suspend fun updateLocation(entity: LocationEntity) {
        database.locationDao().update(entity)
    }

    suspend fun toggleLocation(entity: LocationEntity) {
        if (entity.enabled) {
            database.locationDao().update(entity.copy(enabled = false))
        } else {
            database.locationDao().enableOnly(entity.id)
        }
    }

    suspend fun deleteLocation(entity: LocationEntity) {
        database.locationDao().delete(entity)
    }

    /** 按关键词搜索地址，失败返回空列表并记录日志。 */
    suspend fun searchAddress(keyword: String, cityCode: Int = 110101): List<AddressResult> {
        val config = currentConfig()
        val loc = Location(
            id = 0,
            name = "search",
            latitude = "0",
            longitude = "0",
            cityCode = cityCode,
            enabled = true,
            orderIndex = 0
        )
        val api = XiaochanApi(loc, config)
        return api.searchAddress(keyword, cityCode)
    }

    /** 重新触发本地过滤（配置修改后价格区间变了时使用）。 */
    fun refreshFilteredPromos(config: AppConfig) {
        ServiceState.refreshFilter(config)
    }

    /**
     * 「我的」页资产查询（元宝/卡券/红包）。这些 RPC 不依赖具体定位，
     * 地址只影响 x-City 请求头，用占位地址即可；配置取当前快照保证 token 新鲜。
     */
    suspend fun accountApi(): com.yourname.xiaocan.data.api.AccountApi {
        val cfg = currentConfig()
        val loc = Location(
            id = 0, name = "account", latitude = "0", longitude = "0",
            cityCode = 110101, enabled = true, orderIndex = 0
        )
        return com.yourname.xiaocan.data.api.AccountApi(XiaochanApi(loc, cfg), cfg)
    }

    /**
     * 对指定活动执行抢单。
     * 需要先配置 token / userId / silkId，否则直接返回失败。
     */
    /** 取消霸王餐报名订单 */
    suspend fun cancelGrabbedOrder(
        location: LocationEntity,
        promotionOrderId: Long,
    ): Pair<Boolean, String> {
        val cfg = currentConfig()
        if (cfg.token.isBlank() || cfg.userId.isBlank() || cfg.silkId == 0) {
            return false to "未配置 token/userId/silkId"
        }
        val api = XiaochanApi(location.toModel(), cfg)
        val (ok, msg) = api.cancelPromotionOrder(promotionOrderId)
        if (ok) {
            // 本地标记为已取消（status 4 = Cancel）
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                database.grabbedOrderDao().getById(promotionOrderId)?.let {
                    database.grabbedOrderDao().update(it.copy(status = 4))
                }
            }
        }
        return ok to msg
    }

    /** 微信登录结果 */
    data class WechatLoginResult(
        val ok: Boolean,
        val msg: String,
        val newToken: String = "",
        val newUserId: String = "",
        val newSilkId: Int = 0,
    )

    /**
     * 微信 H5 授权登录：code 换账号信息。
     * token 字段名兼容多种可能；返回结构化结果由 ViewModel 更新配置。
     */
    suspend fun wechatLogin(code: String): WechatLoginResult {
        val cfg = currentConfig()
        val api = XiaochanApi(Location(id=0,name="login",latitude="0",longitude="0",cityCode=310100,enabled=true,orderIndex=0), cfg)
        val resp = api.webOAuth(code)
        val status = resp.optJSONObject("status")?.optInt("code", -1) ?: -1
        if (status != 0) {
            val msg = resp.optJSONObject("status")?.optString("msg", "") ?: "授权失败"
            return WechatLoginResult(false, msg)
        }
        val userInfo = resp.optJSONObject("user_info") ?: org.json.JSONObject()
        val userId = userInfo.optLong("user_id", 0L)
        val tokenObj = userInfo.optJSONObject("token") ?: JSONObject()
        val newToken = listOf("token","sivir","value","access_token").firstNotNullOfOrNull { tokenObj.optString(it, "") } ?: ""
        if (newToken.isBlank()) {
            return WechatLoginResult(false, "登录响应未含 token：${userInfo.toString().take(150)}")
        }
        // 用新 token 拉用户信息补 silkId
        val newCfg = cfg.copy(token = newToken, userId = userId.toString())
        var silkId = 0
        try {
            val infoApi = XiaochanApi(Location(id=0,name="login",latitude="0",longitude="0",cityCode=110101,enabled=true,orderIndex=0), newCfg)
            val info = infoApi.getClientUserInfo()
            val cu = info.optJSONObject("client_user_info") ?: info.optJSONObject("info") ?: JSONObject()
            silkId = cu.optLong("silk_id", 0L).toInt()
        } catch (_: Exception) {}
        return WechatLoginResult(true, "登录成功", newToken, userId.toString(), silkId)
    }

    /** 获取已抢订单列表（用于自动延时检查） */
    suspend fun getGrabbedOrdersList(): List<com.yourname.xiaocan.data.db.GrabbedOrderEntity> {
        return try {
            val cfg = currentConfig()
            if (cfg.token.isBlank()) return emptyList()
            val loc = Location(id=0,name="delay",latitude="0",longitude="0",cityCode=310100,enabled=true,orderIndex=0)
            val api = XiaochanApi(loc, cfg)
            val orders = api.getPromotionOrders(0)  // status=0 进行中
            return orders.map { o ->
                com.yourname.xiaocan.data.db.GrabbedOrderEntity(
                    promotionOrderId = o.promotionOrderId,
                    name = o.name,
                    status = o.status,
                    createTime = o.createTime,
                )
            }
        } catch (_: Exception) { emptyList() }
    }

    /** 记录外卖单号提交时刻（本地时效计算用） */
    suspend fun markVoucherSubmitted(promotionOrderId: Long, time: Long) {
        database.grabbedOrderDao().getById(promotionOrderId)?.let {
            database.grabbedOrderDao().update(it.copy(voucherSubmitTime = time))
        }
    }

    /** 进行中且未提交凭证的订单（凭证截止提醒候选） */
    suspend fun getVoucherPendingOrders(): List<GrabbedOrderEntity> =
        database.grabbedOrderDao().getVoucherPending()

    /** 标记某订单已在指定截止时间点推送过提醒（截止时间被延时后可再次提醒） */
    suspend fun markVoucherReminder(promotionOrderId: Long, deadline: Long) {
        database.grabbedOrderDao().markVoucherReminder(promotionOrderId, deadline)
    }

    /** 提交外卖订单号（填单号） — 对应微信小程序“只提交单号”：if_first_phase=true */
    suspend fun uploadOrderVoucher(
        location: LocationEntity,
        promotionOrderId: Long,
        platformOrderId: String,
    ): Pair<Boolean, String> {
        val cfg = currentConfig()
        if (cfg.token.isBlank() || cfg.userId.isBlank() || cfg.silkId == 0) {
            return false to "未配置 token/userId/silkId"
        }
        val api = XiaochanApi(location.toModel(), cfg)
        val res = api.uploadOrderVoucher(promotionOrderId, platformOrderId, firstPhase = true)
        if (res.first) {
            // 提交单号成功后，立即异步刷新一次订单列表，拉取小蚕服务器延长后的真实 timeout_time
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                try {
                    loadGrabbedOrders()
                } catch (_: Exception) {}
            }
        }
        return res
    }

    suspend fun grabOrder(
        location: LocationEntity,
        promo: com.yourname.xiaocan.data.model.StorePromotion,
        advanceOrder: Boolean = false,
        redPackId: Long? = null,
    ): com.yourname.xiaocan.data.api.GrabResult {
        val cfg = currentConfig()
        if (cfg.token.isBlank() || cfg.userId.isBlank() || cfg.silkId == 0) {
            LogBuffer.log("⚠️ 未配置小蚕登录凭证，无法抢单")
            return com.yourname.xiaocan.data.api.GrabResult(
                success = false,
                promotionId = promo.promotionId,
                message = "未配置 token/userId/silkId"
            )
        }
        val api = XiaochanApi(location.toModel(), cfg)
        val result = api.grabOrder(promo.promotionId, promo.platformType, advanceOrder, redPackId)
        // 先把订单插入本地库（订单页立刻可见），再处理自动延时，方法立即返回
        if (result.success && result.promotionOrderId != 0L) {
            database.grabbedOrderDao().insert(
                GrabbedOrderEntity(
                    promotionOrderId = result.promotionOrderId,
                    orderIdStr = result.orderId,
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
        // 抢单成功后自动延时 2 小时：fire-and-forget（api 里的 OkHttp client 是共享的，可安全捕获），
        // 不再阻塞调用方——关键路径只保留抢单这一次往返
        if (result.success && result.promotionOrderId != 0L) {
            // 先登记再去重判断：同一单后续的列表刷新路径不再重复请求
            val firstRequest = autoDelayedOrderIds.add(result.promotionOrderId)
            if (firstRequest) bgScope.launch {
                kotlinx.coroutines.delay(1500)
                val delayed = try { api.delayOrderTwoHours(result.promotionOrderId, promo.platformType) } catch (e: Exception) {
                    LogBuffer.log("⚠️ 自动延时异常: ${promo.name} — ${e.message?.take(60)}")
                    false
                }
                LogBuffer.log(if (delayed) "⏱ 已自动延长 2 小时: ${promo.name}" else "⚠️ 自动延时未生效: ${promo.name}")
            }
        }
        return result
    }

    /**
     * 使用延时券延长订单提交时间（v402：长按已抢订单 → 订单操作弹窗）。
     * cardType 来自「我的-卡券」：2 = 延时券（每张 +1 小时）、4 = 当日延时券（每张 +0.5 小时）。
     * 成功后刷新订单列表，把服务端延长后的最新 timeout_time 同步回本地。
     */
    suspend fun useDelayCard(
        location: LocationEntity,
        promotionOrderId: Long,
        cardType: Int,
        count: Int,
    ): Pair<Boolean, String> {
        val cfg = currentConfig()
        if (cfg.token.isBlank() || cfg.userId.isBlank() || cfg.silkId == 0) {
            return false to "未配置 token/userId/silkId"
        }
        val api = XiaochanApi(location.toModel(), cfg)
        val (ok, msg) = api.delayPromotionQuota(promotionOrderId, cardType, count)
        if (ok) {
            // 延时改的是服务端截止时间，异步刷一次订单列表同步新的 timeout_time
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                try {
                    loadGrabbedOrders()
                } catch (_: Exception) {}
            }
        }
        return ok to msg
    }

    /** 从服务器刷新已抢订单列表并入库。 */
    suspend fun loadGrabbedOrders(): List<com.yourname.xiaocan.data.model.PromotionOrder> {
        return try {
            val cfg = currentConfig()
            if (cfg.token.isBlank() || cfg.userId.isBlank() || cfg.silkId == 0) {
                LogBuffer.log("⚠️ 未配置小蚕登录凭证，无法拉取订单")
                return emptyList()
            }
            val loc = Location(
                id = 0,
                name = "orders",
                latitude = "0",
                longitude = "0",
                cityCode = 310100,
                enabled = true,
                orderIndex = 0
            )
            val api = XiaochanApi(loc, cfg)
            val orders = api.getPromotionOrders()
            orders.forEach { order ->
                // REPLACE 是整行覆盖，先取出本地行，保留服务端没有的 voucherSubmitTime，避免刷新抹掉凭证状态
                val existing = database.grabbedOrderDao().getById(order.promotionOrderId)
                database.grabbedOrderDao().insert(
                    GrabbedOrderEntity(
                        promotionOrderId = order.promotionOrderId,
                        orderIdStr = order.orderIdStr,
                        pid = order.pid,
                        name = order.name,
                        platform = order.platform,
                        orderAmount = order.orderAmount,
                        cashbackAmount = order.cashbackAmount,
                        createTime = order.createTime,
                        icon = order.icon,
                        status = order.status,
                        voucherSubmitTime = existing?.voucherSubmitTime ?: 0L,
                        // 同理保留已提醒标记：避免刷新后同一截止时间重复推送提醒
                        voucherReminderDeadline = existing?.voucherReminderDeadline ?: 0L,
                        rebateConditionStr = order.rebateConditionStr,
                        timeoutTime = order.timeoutTime,
                        storeId = order.storeId,
                    )
                )
            }
            orders
        } catch (e: Exception) {
            LogBuffer.log("⚠️ 拉取已抢订单失败: ${e.message}")
            emptyList()
        }
    }

    fun clearLogs() {
        LogBuffer.clear()
    }

    fun log(message: String) {
        LogBuffer.log(message)
    }

    // ── 待抢订单管理 ──

    suspend fun addPendingGrab(
        promo: com.yourname.xiaocan.data.model.StorePromotion,
        location: LocationEntity,
        useAdvance: Boolean = false,
        redPackId: Long = 0L,
    ): Long {
        // 已存在则跳过
        val existing = database.pendingGrabDao().getByPid(promo.pid)
        if (existing != null) return existing.id
        return database.pendingGrabDao().insert(
            PendingGrabEntity(
                pid = promo.pid,
                promotionId = promo.promotionId,
                platformType = promo.platformType,
                name = promo.name,
                platform = promo.platform,
                startTime = promo.startTime,
                net = promo.net,
                orderAmount = promo.orderAmount,
                rebate = promo.rebate,
                stock = promo.stock,
                icon = promo.icon,
                lat = location.latitude,
                lng = location.longitude,
                cityCode = location.cityCode,
                useAdvance = useAdvance,
                redPackId = redPackId,
            )
        )
    }

    suspend fun removePendingGrab(entity: PendingGrabEntity) {
        database.pendingGrabDao().delete(entity)
    }

    suspend fun getPendingGrabList(): List<PendingGrabEntity> =
        database.pendingGrabDao().getPendingList()

    suspend fun updatePendingGrab(entity: PendingGrabEntity) {
        database.pendingGrabDao().update(entity)
    }

    /** 主动拉取活动（未开启监控时也可手动拉取刷新） */
    suspend fun fetchPromotions(config: AppConfig): Pair<Boolean, String> {
        val locations = database.locationDao().getEnabledList()
        if (locations.isEmpty()) {
            return false to "没有启用的监控地址"
        }
        val locEntity = locations.first()
        val api = XiaochanApi(locEntity.toModel(), config)
        return try {
            val promos = api.getList().toMutableList()
            if (config.enableFeedFetch) {
                try {
                    val feedPromos = api.getFeedPromotions()
                    fun normStoreName(n: String) = n.replace("（", "(").replace("）", ")").replace(" ", "").trim()
                    val mainPromoIds = promos.mapNotNull { if (it.promotionId > 0) it.promotionId else null }.toSet()
                    val mainStoreIds = promos.mapNotNull { if (it.sid > 0) it.sid else null }.toSet()
                    val mainStoreNamesNorm = promos.map { normStoreName(it.name) }.toSet()
                    val addedPromoIds = mutableSetOf<Long>()
                    val addedStorePlatformKeys = mutableSetOf<String>()

                    feedPromos.forEach { fp ->
                        if (fp.promotionId > 0 && (fp.promotionId in mainPromoIds || fp.promotionId in addedPromoIds)) return@forEach
                        if (fp.sid > 0 && fp.sid in mainStoreIds) return@forEach
                        val normName = normStoreName(fp.name)
                        if (normName in mainStoreNamesNorm) return@forEach
                        val feedKey = "${fp.sid}_${fp.platformType}_${fp.startTime}"
                        if (feedKey in addedStorePlatformKeys) return@forEach

                        promos.add(fp)
                        if (fp.promotionId > 0) addedPromoIds.add(fp.promotionId)
                        addedStorePlatformKeys.add(feedKey)
                    }
                } catch (_: Exception) {}
            }
            ServiceState.setLatestPromos(promos, config)
            withContext(kotlinx.coroutines.Dispatchers.IO) {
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
                p.net >= config.minNetPrice && p.net <= config.maxNetPrice && p.stock > 0 &&
                (config.filterPlatforms.isEmpty() || p.platform in config.filterPlatforms)
            }
            true to "已刷新：${promos.size}个活动（${goodCount}个符合）"
        } catch (e: Exception) {
            false to "拉取失败: ${e.message}"
        }
    }

    /** 从缓存加载最近一次拉取的活动列表 */
    suspend fun loadCachedPromos(): List<com.yourname.xiaocan.data.model.StorePromotion> {
        val cached = database.promoCacheDao().get() ?: return emptyList()
        return try {
            val arr = org.json.JSONArray(cached.jsonData)
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                com.yourname.xiaocan.data.model.StorePromotion(
                    name = obj.optString("name"), sid = 0,
                    pid = obj.optString("pid"),
                    platform = obj.optString("platform"),
                    orderAmount = obj.optDouble("orderAmount"),
                    rebate = obj.optDouble("rebate"),
                    net = obj.optDouble("net"),
                    stock = obj.optInt("stock"),
                    distance = obj.optInt("distance"),
                    startTime = obj.optString("startTime"),
                    icon = obj.optString("icon"),
                    promotionId = obj.optLong("promotionId"),
                    platformType = obj.optInt("platformType"),
                )
            }
        } catch (_: Exception) { emptyList() }
    }
}
