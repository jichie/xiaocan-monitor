package com.yourname.xiaocan.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.yourname.xiaocan.data.db.LocationEntity
import com.yourname.xiaocan.data.db.PendingGrabEntity
import com.yourname.xiaocan.data.model.AppConfig
import com.yourname.xiaocan.data.model.toModel
import com.yourname.xiaocan.data.model.DashboardUiState
import com.yourname.xiaocan.data.model.ThemeMode
import com.yourname.xiaocan.data.repository.XiaochanRepository
import com.yourname.xiaocan.util.LogBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainViewModel(
    private val repository: XiaochanRepository,
    private val appContext: android.content.Context,
) : ViewModel() {

    val config: StateFlow<AppConfig> = repository.configFlow.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        AppConfig()
    )

    val dashboardState: StateFlow<DashboardUiState> = repository.dashboardUiState
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000),
            DashboardUiState()
        )

    val locations: StateFlow<List<LocationEntity>> = repository.locationsFlow
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000),
            emptyList()
        )

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _isRefreshingOrders = MutableStateFlow(false)
    val isRefreshingOrders: StateFlow<Boolean> = _isRefreshingOrders.asStateFlow()

    private val _grabbingId = MutableStateFlow("")
    val grabbingId: StateFlow<String> = _grabbingId.asStateFlow()

    /** 正在提交外卖订单号的订单 id */
    private val _fillingOrderId = MutableStateFlow<Long?>(null)
    /** 已自动延时的订单 ID（内存级，重启后重新检查） */
    private val delayedOrderIds = java.util.Collections.synchronizedSet(mutableSetOf<Long>())
    val fillingOrderId: StateFlow<Long?> = _fillingOrderId.asStateFlow()

    /** 待用户确认的超前抢单券弹窗（非空时 UI 显示确认框） */
    private val _advanceConfirm = MutableStateFlow<com.yourname.xiaocan.data.model.StorePromotion?>(null)
    val advanceConfirm: StateFlow<com.yourname.xiaocan.data.model.StorePromotion?> = _advanceConfirm.asStateFlow()

    /** 超前抢单确认时携带的红包 id（长按抢单选红包 → 未开始 → 超前确认，null = 不使用红包） */
    private var advanceConfirmRedPackId: Long? = null

    /** 超前确认弹窗里提示用的红包文案（非空表示本次会同时使用红包） */
    private val _advanceConfirmRedPackLabel = MutableStateFlow<String?>(null)
    val advanceConfirmRedPackLabel: StateFlow<String?> = _advanceConfirmRedPackLabel.asStateFlow()

    private val _pendingGrabs = MutableStateFlow<List<PendingGrabEntity>>(emptyList())
    val pendingGrabs: StateFlow<List<PendingGrabEntity>> = _pendingGrabs.asStateFlow()

    private val _events = MutableSharedFlow<String>()
    val events = _events.asSharedFlow()

    init {
        // 打开 App 即武装权益场次闹钟（用户可能从未启动过监控服务）
        com.yourname.xiaocan.service.VipSlotScheduler.ensureAndArmAsync(appContext)
        viewModelScope.launch {
            repository.pendingGrabsFlow.collect { _pendingGrabs.value = it }
        }
        // 从缓存恢复活动列表（等待配置加载完毕后）
        viewModelScope.launch {
            try {
                if (dashboardState.value.filteredPromos.isEmpty()) {
                    val cfg = repository.currentConfig()
                    val cached = repository.loadCachedPromos()
                    if (cached.isNotEmpty()) {
                        com.yourname.xiaocan.service.ServiceState.loadFromCache(cached, cfg)
                    }
                }
            } catch (_: Exception) {}
        }
        // 同步服务器时间
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val resp = okhttp3.OkHttpClient().newCall(
                    okhttp3.Request.Builder().url("https://gw.xiaocantech.com").head().build()
                ).execute()
                val sdf = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", java.util.Locale.US)
                sdf.timeZone = java.util.TimeZone.getTimeZone("GMT")
                resp.header("Date")?.let {
                    val offset = (sdf.parse(it)?.time ?: System.currentTimeMillis()) - System.currentTimeMillis()
                    com.yourname.xiaocan.service.MonitorService.serverTimeOffset = offset
                    android.util.Log.i("XiaoChan", "⏰ 服务器时间同步: 偏差${offset}ms")
                    com.yourname.xiaocan.util.LogBuffer.log("⏰ 服务器时间同步: 偏差${offset}ms")
                }
                resp.close()
            } catch (e: Exception) { android.util.Log.w("XiaoChan", "时间同步失败: ${e.message}") }
        }
    }

    /** 启动服务 */
    fun startService() {
        viewModelScope.launch {
            val cfg = config.value
            val enabled = repository.getEnabledLocations()
            if (enabled.isEmpty()) {
                _events.emit("没有启用的地址，请先添加地址")
                return@launch
            }
            repository.startService(cfg)
            LogBuffer.log("▶️ 启动监控")
        }
    }

    /** 停止服务 */
    fun stopService() {
        repository.stopService()
        LogBuffer.log("⏹ 停止监控")
    }

    /** 保存配置 */
    fun saveConfig(config: AppConfig) {
        viewModelScope.launch {
            repository.saveConfig(config)
            _events.emit("配置已保存")
        }
    }

    /** 切换主题 */
    fun setTheme(mode: ThemeMode) {
        viewModelScope.launch {
            val cfg = config.value.copy(themeMode = mode)
            repository.saveConfig(cfg)
        }
    }

    /** 添加地址 */
    fun addLocation(name: String, lat: String, lng: String, cityCode: Int) {
        val n = name.trim()
        val la = lat.trim()
        val lo = lng.trim()
        if (n.isBlank() || la.isBlank() || lo.isBlank()) {
            viewModelScope.launch { _events.emit("请填写完整地址信息") }
            return
        }
        viewModelScope.launch {
            try {
                repository.addLocation(n, la, lo, cityCode)
                _events.emit("地址已添加")
            } catch (e: Exception) {
                _events.emit("添加失败: ${e.message}")
            }
        }
    }

    /** 切换地址启用状态 */
    fun toggleLocation(location: LocationEntity) {
        viewModelScope.launch {
            repository.toggleLocation(location)
        }
    }

    /** 删除地址 */
    fun deleteLocation(location: LocationEntity) {
        viewModelScope.launch {
            repository.deleteLocation(location)
            _events.emit("地址已删除")
        }
    }

    /** 拖拽排序后保存 */
    fun reorderLocations(ordered: List<LocationEntity>) {
        viewModelScope.launch {
            ordered.forEachIndexed { index, entity ->
                repository.updateLocation(entity.copy(orderIndex = index))
            }
        }
    }

    /** 搜索地址 */
    suspend fun searchAddress(keyword: String): List<com.yourname.xiaocan.data.api.AddressResult> {
        return repository.searchAddress(keyword)
    }

    /** 刷新活动列表：直接调用网络接口拉取最新活动（未开监控也可刷新） */
    fun refreshPromos() {
        viewModelScope.launch {
            _isRefreshing.value = true
            try {
                val (ok, msg) = repository.fetchPromotions(config.value)
                _events.emit(msg)
                // 刷新成功后后台预取红包列表，长按抢单弹层可立即出结果
                if (ok) prefetchRedPacks()
            } catch (e: Exception) {
                _events.emit("刷新异常: ${e.message}")
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    /** 手动抢单：未到活动开始时间则弹窗询问是否使用超前抢单券 */
    fun grabOrder(promo: com.yourname.xiaocan.data.model.StorePromotion) {
        grabOrderMaybeAdvance(promo, redPackId = null)
    }

    /**
     * 抢单公共入口：已开始直接抢；未开始则挂起为「超前券确认」弹窗。
     * redPackId 会在确认后继续传给真正的抢单请求（长按选红包 + 超前券可同时生效）。
     */
    private fun grabOrderMaybeAdvance(
        promo: com.yourname.xiaocan.data.model.StorePromotion,
        redPackId: Long?,
    ) {
        val started = try {
            val parts = promo.startTime.split(":")
            val startH = parts.getOrNull(0)?.toIntOrNull() ?: 0
            val startM = parts.getOrNull(1)?.toIntOrNull() ?: 0
            val nowCal = java.util.Calendar.getInstance()
            val nowMin = nowCal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + nowCal.get(java.util.Calendar.MINUTE)
            nowMin >= startH * 60 + startM
        } catch (_: Exception) { true }

        if (started) {
            grabOrderInternal(promo, advance = false, redPackId = redPackId)
        } else {
            // 未到开始时间：弹窗让用户决定是否消耗超前抢单券（记住所选红包，确认时一并使用）
            advanceConfirmRedPackId = redPackId
            _advanceConfirmRedPackLabel.value = redPackId?.let { id ->
                redPacksLabelById(id)
            }
            _advanceConfirm.value = promo
        }
    }

    /** 把红包 id 转成弹窗提示文案（用缓存里的红包名/金额；查不到就只提示「已选红包」） */
    private fun redPacksLabelById(id: Long): String {
        val rp = redPackCache.firstOrNull { it.id == id } ?: return "已选红包"
        val name = rp.name.ifEmpty { "红包" }
        val amount = String.format(
            java.util.Locale.getDefault(),
            "¥%.2f",
            rp.rewardNum / 100.0,
        )
        return "$name $amount"
    }

    /** 弹窗确认：使用超前抢单券报名（若之前选了红包则一起带上） */
    fun confirmAdvanceGrab() {
        val promo = _advanceConfirm.value ?: return
        val redPackId = advanceConfirmRedPackId
        _advanceConfirm.value = null
        advanceConfirmRedPackId = null
        _advanceConfirmRedPackLabel.value = null
        grabOrderInternal(promo, advance = true, redPackId = redPackId)
    }

    /** 弹窗取消：不抢单 */
    fun dismissAdvanceGrab() {
        _advanceConfirm.value = null
        advanceConfirmRedPackId = null
        _advanceConfirmRedPackLabel.value = null
    }

    /**
     * 长按抢单按钮 → 选定红包后立即抢单（redPackId 来自 GetAppRedPackList 的
     * user_red_pack_id；null = 不使用红包，直接普通抢单）。
     * 活动未开始时同样走超前券确认弹窗，确认后带着该红包报名。
     */
    fun grabOrderWithRedPack(
        promo: com.yourname.xiaocan.data.model.StorePromotion,
        redPackId: Long?,
    ) {
        grabOrderMaybeAdvance(promo, redPackId = redPackId)
    }

    // 红包列表缓存：长按弹层每次都拉一次太慢，120 秒内复用；后台可预取
    private var redPackCache: List<com.yourname.xiaocan.data.api.RedPack> = emptyList()
    private var redPackCacheAt: Long = 0L
    private val redPackCacheTtlMs = 120_000L

    /** 拉取可用红包：120s 内直接用缓存，过期则重新拉并写缓存（失败时若有旧缓存则回退旧缓存） */
    suspend fun fetchRedPacks(): List<com.yourname.xiaocan.data.api.RedPack> {
        val now = System.currentTimeMillis()
        if (redPackCache.isNotEmpty() && now - redPackCacheAt < redPackCacheTtlMs) return redPackCache
        val cfg = config.value
        if (cfg.token.isBlank() || cfg.userId.isBlank() || cfg.silkId == 0) {
            throw IllegalStateException("未配置 token/userId/silkId")
        }
        return try {
            val packs = repository.accountApi().fetchAppRedPacks().unused
            redPackCache = packs
            redPackCacheAt = System.currentTimeMillis()
            packs
        } catch (e: Exception) {
            if (redPackCache.isNotEmpty()) redPackCache else throw e
        }
    }

    /** 后台预取红包列表（活动列表刷新后调用，用户长按抢单时可立即出结果） */
    fun prefetchRedPacks() {
        viewModelScope.launch {
            try { fetchRedPacks() } catch (_: Exception) {}
        }
    }

    /**
     * 拉取可用延时券（订单操作弹窗用）：复用「我的-卡券」的 GetUserCardList，
     * 只过滤 card_type 2（延时券）/ 4（当日延时券），status=0 未使用（接口本身就只拉未使用）。
     * 不新增卡券接口，只读不写。
     */
    suspend fun fetchDelayCards(): List<com.yourname.xiaocan.data.api.UserCard> {
        val cfg = config.value
        if (cfg.token.isBlank() || cfg.userId.isBlank() || cfg.silkId == 0) {
            throw IllegalStateException("未配置 token/userId/silkId")
        }
        val api = repository.accountApi()
        return api.fetchUserCards().filter { it.type == 2 || it.type == 4 }
    }

    /**
     * 使用延时券：调 Silkworm / DelayPromotionQuota，成功后刷新订单列表并提示
     * 「订单延时成功」；失败展示服务端 msg。
     */
    fun useDelayCard(order: com.yourname.xiaocan.data.db.GrabbedOrderEntity, cardType: Int, count: Int) {
        viewModelScope.launch {
            _fillingOrderId.value = order.promotionOrderId
            try {
                val enabled = repository.getEnabledLocations()
                val location = enabled.firstOrNull()
                if (location == null) {
                    _events.emit("没有启用的地址，无法使用延时券")
                    return@launch
                }
                val (ok, msg) = repository.useDelayCard(location, order.promotionOrderId, cardType, count)
                if (ok) {
                    repository.loadGrabbedOrders()
                    _events.emit("订单延时成功")
                } else {
                    _events.emit("延时失败：${msg.ifEmpty { "未知原因" }}")
                }
            } catch (e: Exception) {
                _events.emit("延时异常：${e.message}")
            } finally {
                _fillingOrderId.value = null
            }
        }
    }

    private fun grabOrderInternal(
        promo: com.yourname.xiaocan.data.model.StorePromotion,
        advance: Boolean,
        redPackId: Long? = null,
    ) {
        viewModelScope.launch {
            _grabbingId.value = promo.pid
            try {
                val enabled = repository.getEnabledLocations()
                val location = enabled.firstOrNull()
                if (location == null) {
                    _events.emit("没有启用的地址，无法抢单")
                    return@launch
                }
                if (advance) _events.emit("⏩ 使用超前抢单券报名：${promo.name}")
                if (redPackId != null) _events.emit("🧧 使用红包抢单：${promo.name}")
                val result = repository.grabOrder(location, promo, advance, redPackId)
                val prefix = if (advance) "超前抢单" else "抢单"
                if (result.success) {
                    // 服务器已返回订单号即为报名成功，立刻提示（不等订单列表复核，缩短感知耗时）
                    _events.emit("${prefix}成功：${promo.name}")
                    // 复核放后台：仅当服务器订单列表确实查不到该订单时才补一条提示
                    viewModelScope.launch {
                        val refreshed = try { repository.loadGrabbedOrders() } catch (_: Exception) { emptyList() }
                        val confirmed = refreshed.isEmpty() ||
                            refreshed.any { it.promotionOrderId == result.promotionOrderId }
                        if (!confirmed) _events.emit("${prefix}已提交：${promo.name}（订单号 ${result.orderId}，服务器列表暂未同步，可下拉刷新订单页查看）")
                    }
                } else {
                    val detail = result.message.ifEmpty { "未知原因" }
                    LogBuffer.log("❌ ${prefix}失败: ${promo.name} — $detail | ${result.rawResponse.take(160)}")
                    _events.emit("${prefix}失败：${promo.name} — $detail")
                }
            } catch (e: Exception) {
                _events.emit("抢单异常：${e.message}")
            } finally {
                _grabbingId.value = ""
            }
        }
    }

    /** 从 Reqable 导出的 HAR 文件中提取小蚕 Token 并更新配置 */
    fun importHarToken(uri: android.net.Uri) {
        viewModelScope.launch {
            try {
                val raw = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    appContext.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() }
                } ?: throw Exception("无法读取文件")
                val har = org.json.JSONObject(raw)
                val entries = har.optJSONObject("log")?.optJSONArray("entries") ?: throw Exception("不是有效的 HAR 文件")

                var token = ""; var userId = ""; var silkId = ""
                for (i in 0 until entries.length()) {
                    val req = entries.optJSONObject(i)?.optJSONObject("request") ?: continue
                    if (!req.optString("url", "").contains("xiaocantech.com")) continue
                    val headers = req.optJSONArray("headers") ?: continue
                    for (j in 0 until headers.length()) {
                        val h = headers.getJSONObject(j)
                        when (h.optString("name").lowercase()) {
                            "x-sivir" -> if (h.optString("value").length > 20) token = h.optString("value")
                            "x-vayne" -> if (h.optString("value").isNotEmpty()) userId = h.optString("value")
                            "x-teemo" -> if (h.optString("value").isNotEmpty()) silkId = h.optString("value")
                        }
                    }
                }
                if (token.isBlank()) { _events.emit("HAR 中未找到小蚕 Token（确认抓的是官方小蚕的请求）"); return@launch }

                val cfg = config.value.copy(token = token, userId = userId, silkId = silkId.toIntOrNull() ?: config.value.silkId)
                repository.saveConfig(cfg)
                _events.emit("✅ Token 已从 HAR 更新（${token.take(20)}...）")
            } catch (e: Exception) {
                _events.emit("HAR 导入失败：${e.message}")
            }
        }
    }

    /** 微信 H5 授权登录：粘贴回调链接 → 解析 code → 换 token 更新配置 */
    fun wechatLogin(callbackUrl: String) {
        viewModelScope.launch {
            try {
                val code = Regex("code=([A-Za-z0-9]+)").find(callbackUrl)?.groupValues?.get(1) ?: ""
                if (code.isEmpty()) {
                    _events.emit("回调链接中没有授权 code，请确认复制的是授权后的完整链接")
                    return@launch
                }
                _events.emit("微信登录中...")
                val result = repository.wechatLogin(code)
                if (result.ok) {
                    // 更新配置
                    val cfg = config.value.copy(
                        token = result.newToken,
                        userId = result.newUserId,
                        silkId = if (result.newSilkId > 0) result.newSilkId else config.value.silkId,
                    )
                    repository.saveConfig(cfg)
                    _events.emit("✅ ${result.msg}（token 已更新）")
                } else {
                    _events.emit("微信登录失败：${result.msg}")
                }
            } catch (e: Exception) {
                _events.emit("微信登录异常：${e.message}")
            }
        }
    }

    /** 取消订单：长按订单 → 确认后调用 */
    fun cancelGrabOrder(order: com.yourname.xiaocan.data.db.GrabbedOrderEntity) {
        viewModelScope.launch {
            _fillingOrderId.value = order.promotionOrderId
            try {
                val enabled = repository.getEnabledLocations()
                val location = enabled.firstOrNull()
                if (location == null) {
                    _events.emit("没有启用的地址，无法取消")
                    return@launch
                }
                // 从服务器拉最新订单列表：优先按订单 ID 精确匹配，避免同名店铺取错单
                val fresh = repository.loadGrabbedOrders()
                val realId = fresh.firstOrNull { it.promotionOrderId == order.promotionOrderId }?.promotionOrderId
                    ?: fresh.firstOrNull { it.name == order.name }?.promotionOrderId
                    ?: order.promotionOrderId
                val (ok, msg) = repository.cancelGrabbedOrder(location, realId)
                if (ok) {
                    repository.loadGrabbedOrders()
                    _events.emit("✅ 订单已取消：${order.name}")
                } else {
                    _events.emit("❌ 取消失败：${msg.ifEmpty { "该订单当前状态不允许取消" }}")
                }
            } catch (e: Exception) {
                _events.emit("取消异常：${e.message}")
            } finally {
                _fillingOrderId.value = null
            }
        }
    }

    /** 填写外卖订单号：提交到小蚕（上传凭证接口）；成功后本地时效按 提交+24h 重算 */
    fun fillOrderId(order: com.yourname.xiaocan.data.db.GrabbedOrderEntity, rawPlatformOrderId: String) {
        // 自动清理单号中的所有空格（含首尾和中间）
        val platformOrderId = rawPlatformOrderId.replace(Regex("\\s+"), "")
        if (platformOrderId.isEmpty()) {
            viewModelScope.launch { _events.emit("订单号为空，未提交") }
            return
        }
        viewModelScope.launch {
            _fillingOrderId.value = order.promotionOrderId
            try {
                val enabled = repository.getEnabledLocations()
                val location = enabled.firstOrNull()
                if (location == null) {
                    _events.emit("没有启用的地址，无法提交单号")
                    return@launch
                }
                val (ok, msg) = repository.uploadOrderVoucher(location, order.promotionOrderId, platformOrderId)
                if (ok) {
                    repository.markVoucherSubmitted(order.promotionOrderId, System.currentTimeMillis())
                    _events.emit("✅ 外卖订单号已提交：${order.name}（时效已按 24 小时重算）")
                } else {
                    _events.emit("提交失败：${msg.ifEmpty { "未知错误" }}")
                }
            } catch (e: Exception) {
                _events.emit("提交异常：${e.message}")
            } finally {
                _fillingOrderId.value = null
            }
        }
    }

    /** 刷新已抢订单列表 */
    fun refreshGrabbedOrders() {
        viewModelScope.launch {
            _isRefreshingOrders.value = true
            try {
                repository.loadGrabbedOrders()
                _events.emit("已抢订单已刷新")
                autoDelayPendingOrders()
            } catch (e: Exception) {
                _events.emit("刷新失败: ${e.message}")
            } finally {
                _isRefreshingOrders.value = false
            }
        }
    }

    /** 设置页「发送测试提醒」：按当前开关与渠道立即发一条测试消息，结果以 snackbar 提示 */
    fun testVoucherReminder() {
        // 必须切到 IO：viewModelScope 默认 Main，企微推送是阻塞式 HTTP，
        // 在主线程会直接抛 NetworkOnMainThreadException（v412 实测）
        viewModelScope.launch(Dispatchers.IO) {
            val msg = try {
                com.yourname.xiaocan.service.VoucherDeadlineReminder.sendTest(appContext)
            } catch (e: Exception) {
                "测试提醒失败：${e.message}"
            }
            _events.emit(msg)
        }
    }

    /** 自动延时未延时的进行中订单 */
    private suspend fun autoDelayPendingOrders() {
        try {
            val orders = repository.getGrabbedOrdersList()
            val location = repository.getEnabledLocations().firstOrNull() ?: return
            val api = com.yourname.xiaocan.data.api.XiaochanApi(
                location.toModel(), repository.currentConfig()
            )
            for (order in orders) {
                if (order.status == 0 && order.promotionOrderId !in delayedOrderIds &&
                    !repository.isAutoDelayRequested(order.promotionOrderId)
                ) {
                    try {
                        // GrabbedOrderEntity 只有中文平台名 platform，先映射回 platformType（1=美团 2=饿了么 3=京东）
                        val platformType = when (order.platform) { "饿了么" -> 2; "京东" -> 3; else -> 1 }
                        val delayed = api.delayOrderTwoHours(order.promotionOrderId, platformType)
                        delayedOrderIds.add(order.promotionOrderId)
                        if (delayed) LogBuffer.log("⏱ 自动延时: ${order.name}")
                    } catch (_: Exception) {}
                    delayedOrderIds.add(order.promotionOrderId)
                }
            }
        } catch (_: Exception) {}
    }

    /** 清空日志 */
    fun clearLogs() {
        repository.clearLogs()
    }

    /** 超前抢单券执行时间：开始时间前 30 分钟 */
    private fun advanceTimeText(startTime: String): String {
        val p = startTime.split(":")
        val h = p.getOrNull(0)?.toIntOrNull() ?: return startTime
        val m = p.getOrNull(1)?.toIntOrNull() ?: 0
        var t = h * 60 + m - 30
        if (t < 0) t += 24 * 60
        return String.format("%02d:%02d", t / 60, t % 60)
    }

    /** 添加待抢订单（useAdvance=true 时提前 30 分钟使用超前抢单券报名；redPackId = 预约抢单使用的红包，null = 不使用） */
    fun addPendingGrab(promo: com.yourname.xiaocan.data.model.StorePromotion, useAdvance: Boolean, redPackId: Long? = null) {
        viewModelScope.launch {
            try {
                val enabled = repository.getEnabledLocations()
                val location = enabled.firstOrNull()
                if (location == null) {
                    _events.emit("没有启用的地址，无法添加待抢")
                    return@launch
                }
                // 先入库
                val id = repository.addPendingGrab(promo, location, useAdvance, redPackId ?: 0L)
                if (id > 0) {
                    if (useAdvance) {
                        _events.emit("已添加待抢：${promo.name}（${advanceTimeText(promo.startTime)} 使用超前券提前报名）")
                    } else {
                        _events.emit("已添加待抢：${promo.name}（${promo.startTime} 自动抢单）")
                    }
                } else {
                    _events.emit("该活动已在待抢列表中")
                    return@launch
                }
                // 已到执行点时日志提示；统一交给 PendingGrabScheduler 单路执行，避免与 grabOrderInternal 并发双发
                val parts = promo.startTime.split(":")
                val startHour = parts.getOrNull(0)?.toIntOrNull()
                val startMinute = parts.getOrNull(1)?.toIntOrNull() ?: 0
                if (startHour != null) {
                    val now = java.util.Calendar.getInstance()
                    val nowMin = now.get(java.util.Calendar.HOUR_OF_DAY) * 60 + now.get(java.util.Calendar.MINUTE)
                    val startMin = startHour * 60 + startMinute
                    val effMin = startMin - (if (useAdvance) 30 else 0)
                    if (nowMin >= effMin) {
                        val advance = useAdvance && nowMin < startMin
                        LogBuffer.log(
                            if (advance) "⏰ 已进入超前券窗口，立即提交调度: ${promo.name}"
                            else "⏰ 预约时间已过，立即提交调度: ${promo.name}"
                        )
                    }
                }
                // 立即调度（进程级单例，无需开启监控；进程被杀由闹钟兜底）
                com.yourname.xiaocan.service.PendingGrabScheduler.ensureScheduledAsync(appContext)
            } catch (e: Exception) {
                _events.emit("添加失败: ${e.message}")
            }
        }
    }

    /** 移除待抢订单 */
    fun removePendingGrab(entity: PendingGrabEntity) {
        viewModelScope.launch {
            try {
                repository.removePendingGrab(entity)
                com.yourname.xiaocan.service.PendingGrabScheduler.ensureScheduledAsync(appContext, allowCatchUp = false)
                _events.emit("已取消待抢：${entity.name}")
            } catch (e: Exception) {
                _events.emit("取消失败: ${e.message}")
            }
        }
    }

    class Factory(
        private val repository: XiaochanRepository,
        private val appContext: android.content.Context,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (modelClass.isAssignableFrom(MainViewModel::class.java)) {
                return MainViewModel(repository, appContext.applicationContext) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class")
        }
    }
}
