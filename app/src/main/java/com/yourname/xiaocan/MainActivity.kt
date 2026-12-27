package com.yourname.xiaocan

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocalOffer
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.outlined.LocalOffer
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.yourname.xiaocan.autoreview.OrderWebActivity
import com.yourname.xiaocan.data.repository.XiaochanRepository
import com.yourname.xiaocan.ui.components.HairlineDivider
import com.yourname.xiaocan.ui.components.PlatformTag
import com.yourname.xiaocan.ui.components.TnumStyle
import com.yourname.xiaocan.ui.screens.ConfigScreen
import com.yourname.xiaocan.ui.screens.DashScreen
import com.yourname.xiaocan.ui.screens.MineScreen
import com.yourname.xiaocan.ui.screens.PromoListScreen
import com.yourname.xiaocan.ui.screens.PushHistoryScreen
import com.yourname.xiaocan.ui.theme.XiaoChanTheme
import com.yourname.xiaocan.ui.theme.xiaoChanColors
import com.yourname.xiaocan.ui.viewmodel.MainViewModel
import com.yourname.xiaocan.ui.viewmodel.MineViewModel
import com.yourname.xiaocan.util.AppUpdateChecker
import com.yourname.xiaocan.util.AppUpdateInfo
import com.yourname.xiaocan.util.UpdateCheckResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class NavItem(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
)

private const val PREFS_PROMPTS = "app_prompts_prefs"
private const val KEY_DISCLAIMER_ACCEPTED = "disclaimer_accepted_v1"
private const val KEY_MONITOR_RISK_ACCEPTED = "monitor_risk_accepted_v1"

// 底部导航保持 4 个 tab：监控 / 活动 / 我的 / 设置
private val navItems = listOf(
    NavItem("dash", "监控", Icons.Filled.PlayCircle, Icons.Outlined.PlayCircle),
    NavItem("list", "活动", Icons.Filled.LocalOffer, Icons.Outlined.LocalOffer),
    NavItem("mine", "我的", Icons.Filled.Person, Icons.Outlined.Person),
    NavItem("cfg", "设置", Icons.Filled.Settings, Icons.Outlined.Settings),
)

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels {
        MainViewModel.Factory(XiaochanRepository.getInstance(this), applicationContext)
    }
    // 「我的」页独立 ViewModel：资产查询与监控/抢单生命周期无关，不塞进 MainViewModel
    private val mineViewModel: MineViewModel by viewModels {
        MineViewModel.Factory(XiaochanRepository.getInstance(this))
    }
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        setContent {
            val config by viewModel.config.collectAsState()
            XiaoChanTheme(themeMode = config.themeMode) {
                val snackbarHostState = remember { SnackbarHostState() }
                ObserveEvents(viewModel, snackbarHostState)
                AppScaffold(viewModel, snackbarHostState)
            }
        }
    }

    @Composable
    private fun ObserveEvents(viewModel: MainViewModel, snackbarHostState: SnackbarHostState) {
        LaunchedEffect(Unit) {
            viewModel.events.collect { message ->
                snackbarHostState.showSnackbar(message)
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun AppScaffold(viewModel: MainViewModel, snackbarHostState: SnackbarHostState) {
        val dashboardState by viewModel.dashboardState.collectAsState()
        val locations by viewModel.locations.collectAsState()
        val isRefreshing by viewModel.isRefreshing.collectAsState()
        val config by viewModel.config.collectAsState()
        var selectedIndex by remember { mutableIntStateOf(0) }
        var showHistory by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        val promptPrefs = remember { getSharedPreferences(PREFS_PROMPTS, MODE_PRIVATE) }
        var showDisclaimer by remember {
            mutableStateOf(!promptPrefs.getBoolean(KEY_DISCLAIMER_ACCEPTED, false))
        }
        var showMonitorRiskDialog by remember { mutableStateOf(false) }
        val currentVersionName = remember { AppUpdateChecker.getInstalledVersionName(this@MainActivity) }
        var pendingUpdate by remember { mutableStateOf<AppUpdateInfo?>(null) }
        var isCheckingUpdate by remember { mutableStateOf(false) }

        // 启动后延迟静默检查一次 GitHub Releases 更新（内置 12 小时冷却与忽略版本记忆）
        LaunchedEffect(Unit) {
            if (AppUpdateChecker.shouldAutoCheck(this@MainActivity)) {
                delay(1_200)
                when (val res = AppUpdateChecker.checkLatest(this@MainActivity)) {
                    is UpdateCheckResult.Available -> {
                        if (!AppUpdateChecker.isVersionIgnored(this@MainActivity, res.info.tagName)) {
                            pendingUpdate = res.info
                        }
                    }
                    else -> Unit
                }
            }
        }

        fun checkUpdateManually() {
            if (isCheckingUpdate) return
            isCheckingUpdate = true
            scope.launch {
                val res = AppUpdateChecker.checkLatest(this@MainActivity)
                isCheckingUpdate = false
                when (res) {
                    is UpdateCheckResult.Available -> pendingUpdate = res.info
                    is UpdateCheckResult.UpToDate ->
                        snackbarHostState.showSnackbar("当前已是最新版本（v${res.currentVersion}）")
                    is UpdateCheckResult.Error ->
                        snackbarHostState.showSnackbar("检查更新失败：${res.message}")
                }
            }
        }

        val isRefreshingOrders by viewModel.isRefreshingOrders.collectAsState()
        val grabbingId by viewModel.grabbingId.collectAsState()
        val advancePromo by viewModel.advanceConfirm.collectAsState()
        val advanceRedPackLabel by viewModel.advanceConfirmRedPackLabel.collectAsState()
        val fillingOrderId by viewModel.fillingOrderId.collectAsState()
        val pendingGrabs by viewModel.pendingGrabs.collectAsState()
        val mineState by mineViewModel.uiState.collectAsState()
        val mineRefreshing by mineViewModel.isRefreshing.collectAsState()

        val activeOrderCount = remember(dashboardState.grabbedOrders) {
            dashboardState.grabbedOrders.count { it.status == 0 }
        }

        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                FloatingNavDock(
                    selectedIndex = selectedIndex,
                    isRunning = dashboardState.isRunning,
                    activeOrderCount = activeOrderCount,
                    onSelect = { selectedIndex = it },
                )
            }
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                when (selectedIndex) {
                    0 -> DashScreen(
                        state = dashboardState,
                        onStart = {
                            if (promptPrefs.getBoolean(KEY_MONITOR_RISK_ACCEPTED, false)) {
                                viewModel.startService()
                            } else {
                                showMonitorRiskDialog = true
                            }
                        },
                        onStop = { viewModel.stopService() },
                        onShowHistory = { showHistory = true },
                        onClearLogs = { viewModel.clearLogs() }
                    )
                    1 -> PromoListScreen(
                        promos = dashboardState.filteredPromos,
                        grabbedOrders = dashboardState.grabbedOrders,
                        pendingGrabs = pendingGrabs,
                        isRefreshing = isRefreshing,
                        isRefreshingOrders = isRefreshingOrders,
                        onRefresh = { viewModel.refreshPromos() },
                        onRefreshOrders = { viewModel.refreshGrabbedOrders() },
                        onGrab = { viewModel.grabOrder(it) },
                        onGrabWithRedPack = { promo, redPackId -> viewModel.grabOrderWithRedPack(promo, redPackId) },
                        loadRedPacks = { viewModel.fetchRedPacks() },
                        onAddPendingGrab = { promo, useAdvance, redPackId ->
                            viewModel.addPendingGrab(promo, useAdvance, redPackId)
                        },
                        onRemovePendingGrab = { viewModel.removePendingGrab(it) },
                        grabbingId = grabbingId,
                        onFillOrder = { order, platformOrderId -> viewModel.fillOrderId(order, platformOrderId) },
                        fillingOrderId = fillingOrderId,
                        onCancelOrder = { viewModel.cancelGrabOrder(it) },
                        onUseDelayCard = { order, cardType, count -> viewModel.useDelayCard(order, cardType, count) },
                        loadDelayCards = { viewModel.fetchDelayCards() },
                        onAutoReview = { openAutoReview(it) },
                    )
                    2 -> MineScreen(
                        cfg = config,
                        state = mineState,
                        // mineRefreshing 只来自 mineViewModel（与 dash 的 isRefreshing 分开收集），勿混用
                        isRefreshing = mineRefreshing,
                        onRefresh = { mineViewModel.refresh() },
                        onWithdraw = { mineViewModel.withdraw() },
                        onToggleWithdrawSection = { mineViewModel.toggleWithdrawSection() },
                    )
                    3 -> ConfigScreen(
                        cfg = config,
                        onSave = { viewModel.saveConfig(it) },
                        onImportHar = { uri -> viewModel.importHarToken(uri) },
                        onRequestBatteryOptimization = { requestIgnoreBatteryOptimizations() },
                        onRequestExactAlarm = { requestExactAlarmPermission() },
                        onSetTheme = { viewModel.setTheme(it) },
                        locations = locations,
                        onAddLocation = { n, la, lo, c -> viewModel.addLocation(n, la, lo, c) },
                        onToggleLocation = { viewModel.toggleLocation(it) },
                        onDeleteLocation = { viewModel.deleteLocation(it) },
                        onReorderLocations = { viewModel.reorderLocations(it) },
                        onSearchAddress = { keyword -> viewModel.searchAddress(keyword) },
                        onTestReminder = { viewModel.testVoucherReminder() },
                        currentVersionName = currentVersionName,
                        isCheckingUpdate = isCheckingUpdate,
                        onCheckUpdate = { checkUpdateManually() },
                    )
                }

                // 超前抢单券确认弹窗：活动未开始时询问用户
                advancePromo?.let { promo ->
                    AlertDialog(
                        onDismissRequest = { viewModel.dismissAdvanceGrab() },
                        icon = {
                            Icon(
                                Icons.Filled.Bolt,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(26.dp),
                            )
                        },
                        title = { Text("活动还未开始", fontWeight = FontWeight.SemiBold) },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                ) {
                                    Column(
                                        Modifier.padding(13.dp),
                                        verticalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Text(promo.name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            PlatformTag(promo.platform)
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                "${promo.startTime} 开始 · 实付 ¥${promo.net}",
                                                fontSize = 12.sp,
                                                style = TnumStyle,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                                Text(
                                    "现在报名将消耗一张超前抢单券（提前 30 分钟可报）。是否使用？",
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                // 长按选过红包时提示：确认后会同时使用该红包
                                advanceRedPackLabel?.let { label ->
                                    Surface(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                                    ) {
                                        Text(
                                            "同时使用红包：$label",
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                                        )
                                    }
                                }
                            }
                        },
                        confirmButton = {
                            Button(
                                onClick = { viewModel.confirmAdvanceGrab() },
                                shape = RoundedCornerShape(50),
                            ) {
                                Text(if (advanceRedPackLabel != null) "用超前券+红包" else "使用超前券")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { viewModel.dismissAdvanceGrab() }) {
                                Text("取消")
                            }
                        }
                    )
                }

                // 首次进入免责声明弹窗（文案与 README 保持一致）
                if (showDisclaimer) {
                    AlertDialog(
                        onDismissRequest = {},
                        icon = {
                            Icon(
                                Icons.Filled.Info,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(26.dp),
                            )
                        },
                        title = { Text("免责声明", fontWeight = FontWeight.SemiBold) },
                        text = {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                            ) {
                                Text(
                                    text = "本项目仅供个人学习、研究与自用效率辅助，请遵守相关平台服务协议，切勿用于任何商业用途、恶意刷单或侵害他人权益的行为。使用本项目产生的任何风险由使用者自行承担。",
                                    fontSize = 13.sp,
                                    lineHeight = 20.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(13.dp),
                                )
                            }
                        },
                        confirmButton = {
                            Button(
                                onClick = {
                                    promptPrefs.edit().putBoolean(KEY_DISCLAIMER_ACCEPTED, true).apply()
                                    showDisclaimer = false
                                },
                                shape = RoundedCornerShape(50),
                            ) {
                                Text("同意并继续")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { finish() }) {
                                Text("退出")
                            }
                        },
                    )
                }

                // 首次点击「开始监控」频率与风控提示弹窗（文案与 README 保持一致）
                if (showMonitorRiskDialog) {
                    AlertDialog(
                        onDismissRequest = { showMonitorRiskDialog = false },
                        icon = {
                            Icon(
                                Icons.Filled.WarningAmber,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(26.dp),
                            )
                        },
                        title = { Text("频率与风控提示", fontWeight = FontWeight.SemiBold) },
                        text = {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                            ) {
                                Column(
                                    modifier = Modifier
                                        .padding(13.dp)
                                        .verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = buildAnnotatedString {
                                            append("• 监控支持自定义刷新频率（轮询间隔），")
                                            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)) {
                                                append("请勿设置过快")
                                            }
                                            append("，刷新过频容易触发平台 IP 风控 / 403 限流（建议结合需要设置合理间隔，并按需开启「Feed 推荐补充」）。")
                                        },
                                        fontSize = 12.5.sp,
                                        lineHeight = 19.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = buildAnnotatedString {
                                            append("• ")
                                            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)) {
                                                append("推荐使用手机移动流量")
                                            }
                                            append("运行监控；如设备已 Root，也可在设置中开启「Root 自动切网」以在风控时自动换网恢复。")
                                        },
                                        fontSize = 12.5.sp,
                                        lineHeight = 19.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = buildAnnotatedString {
                                            append("• 若不慎触发 IP 风控，")
                                            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)) {
                                                append("一般等待数小时后会自动解除")
                                            }
                                            append("，期间可暂停监控或切换网络环境。")
                                        },
                                        fontSize = 12.5.sp,
                                        lineHeight = 19.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        },
                        confirmButton = {
                            Button(
                                onClick = {
                                    promptPrefs.edit().putBoolean(KEY_MONITOR_RISK_ACCEPTED, true).apply()
                                    showMonitorRiskDialog = false
                                    viewModel.startService()
                                },
                                shape = RoundedCornerShape(50),
                            ) {
                                Text("我知道了，开始监控")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showMonitorRiskDialog = false }) {
                                Text("取消")
                            }
                        },
                    )
                }

                // GitHub Releases 新版本更新提示弹窗
                if (!showDisclaimer && !showMonitorRiskDialog) pendingUpdate?.let { update ->
                    AlertDialog(
                        onDismissRequest = { pendingUpdate = null },
                        icon = {
                            Icon(
                                Icons.Filled.SystemUpdate,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(26.dp),
                            )
                        },
                        title = { Text("发现新版本", fontWeight = FontWeight.SemiBold) },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            "v$currentVersionName → v${update.versionName}",
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            style = TnumStyle,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                        val meta = listOf(update.matchedAbi, update.sizeText)
                                            .filter { it.isNotBlank() }
                                            .joinToString(" · ")
                                        if (meta.isNotBlank()) {
                                            Text(
                                                meta,
                                                fontSize = 11.5.sp,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            )
                                        }
                                    }
                                }
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(170.dp),
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .padding(12.dp)
                                            .verticalScroll(rememberScrollState()),
                                    ) {
                                        Text(
                                            update.notes,
                                            fontSize = 12.5.sp,
                                            lineHeight = 18.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        "忽略此版本",
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable {
                                                AppUpdateChecker.ignoreVersion(this@MainActivity, update.tagName)
                                                pendingUpdate = null
                                            }
                                            .padding(horizontal = 4.dp, vertical = 4.dp),
                                    )
                                    Text(
                                        "查看 Release 页面 ›",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable {
                                                openExternalUrl(update.releaseUrl)
                                            }
                                            .padding(horizontal = 4.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        },
                        confirmButton = {
                            Button(
                                onClick = {
                                    val url = update.downloadUrl
                                    pendingUpdate = null
                                    openExternalUrl(url)
                                },
                                shape = RoundedCornerShape(50),
                            ) {
                                Text("下载更新")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { pendingUpdate = null }) {
                                Text("稍后")
                            }
                        },
                    )
                }
            }
        }

        if (showHistory) {
            ModalBottomSheet(
                onDismissRequest = { showHistory = false },
                containerColor = MaterialTheme.colorScheme.surface,
            ) {
                PushHistoryScreen(history = dashboardState.pushHistory)
            }
        }
    }

    /** 打开外卖平台订单页，走 WebView 自动审核。 */
    private fun openAutoReview(order: com.yourname.xiaocan.data.db.GrabbedOrderEntity) {
        val platform = when (order.platform) {
            "美团" -> 1
            "饿了么" -> 2
            "京东" -> 3
            else -> 1
        }
        startActivity(
            Intent(this, OrderWebActivity::class.java).apply {
                putExtra(OrderWebActivity.EXTRA_PROMOTION_ORDER_ID, order.promotionOrderId)
                putExtra(OrderWebActivity.EXTRA_STORE_NAME, order.name)
                putExtra(OrderWebActivity.EXTRA_PLATFORM, platform)
                putExtra(OrderWebActivity.EXTRA_PLATFORM_NAME, order.platform)
                // orderIdStr 是小蚕自己的订单号（20261022...），不能当外卖平台单号；
                // 平台单号必须从订单详情 URL / 页面文本里取
                putExtra(OrderWebActivity.EXTRA_ORDER_ID, "")
                putExtra(OrderWebActivity.EXTRA_ORDER_AMOUNT, order.orderAmount)
                putExtra(OrderWebActivity.EXTRA_CASHBACK, order.cashbackAmount)
                putExtra(OrderWebActivity.EXTRA_REBATE_CONDITION, order.rebateConditionStr)
                putExtra(OrderWebActivity.EXTRA_XC_STORE_ID, order.storeId)
            }
        )
    }

    private fun openExternalUrl(url: String) {
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        } catch (_: Exception) {
        }
    }

    private fun requestIgnoreBatteryOptimizations() {
        if (Build.VERSION.SDK_INT >= 23) {
            try {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = android.net.Uri.parse("package:$packageName")
                    }
                )
            } catch (_: Exception) {
            }
        }
    }

    /**
     * 引导用户授予精确定时权限。Android 14 上 SCHEDULE_EXACT_ALARM 默认拒绝，
     * 不开这个权限抢券/待抢闹钟会降级成不精确（可能晚几分钟，错过场次）。
     */
    private fun requestExactAlarmPermission() {
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                        data = android.net.Uri.parse("package:$packageName")
                    }
                )
            } catch (_: Exception) {
                // 个别 ROM 没有这个 Activity，退回应用详情页
                try {
                    startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = android.net.Uri.parse("package:$packageName")
                        }
                    )
                } catch (_: Exception) {
                }
            }
        }
    }
}

@Composable
private fun FloatingNavDock(
    selectedIndex: Int,
    isRunning: Boolean,
    activeOrderCount: Int,
    onSelect: (Int) -> Unit,
) {
    val xc = MaterialTheme.xiaoChanColors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .navigationBarsPadding(),
    ) {
        HairlineDivider()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(62.dp)
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            navItems.forEachIndexed { index, item ->
                val selected = selectedIndex == index
                val iconTint = if (selected) MaterialTheme.colorScheme.primary else xc.mutedInk
                val textTint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else xc.mutedInk

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSelect(index) },
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .width(50.dp)
                                .height(28.dp)
                                .clip(RoundedCornerShape(50))
                                .background(
                                    if (selected) MaterialTheme.colorScheme.primaryContainer
                                    else Color.Transparent
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(contentAlignment = Alignment.TopEnd) {
                                Icon(
                                    imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                    contentDescription = item.label,
                                    tint = iconTint,
                                    modifier = Modifier.size(20.dp),
                                )
                                if (index == 0 && isRunning) {
                                    Box(
                                        modifier = Modifier
                                            .offset(x = 4.dp, y = (-1).dp)
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(xc.success),
                                    )
                                } else if (index == 1 && activeOrderCount > 0) {
                                    Box(
                                        modifier = Modifier
                                            .offset(x = 10.dp, y = (-3).dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.secondary)
                                            .padding(horizontal = 4.dp, vertical = 0.5.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = if (activeOrderCount > 99) "99+" else activeOrderCount.toString(),
                                            fontSize = 8.sp,
                                            fontWeight = FontWeight.Bold,
                                            style = TnumStyle,
                                            color = MaterialTheme.colorScheme.onSecondary,
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = item.label,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = textTint,
                        )
                    }
                }
            }
        }
    }
}
