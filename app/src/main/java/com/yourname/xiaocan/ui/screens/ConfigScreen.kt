package com.yourname.xiaocan.ui.screens

import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yourname.xiaocan.data.api.AddressResult
import com.yourname.xiaocan.data.db.LocationEntity
import com.yourname.xiaocan.data.model.AppConfig
import com.yourname.xiaocan.data.model.ThemeMode
import com.yourname.xiaocan.data.model.VoucherReminderChannel
import com.yourname.xiaocan.ui.components.HairlineDivider
import com.yourname.xiaocan.ui.components.InfoBanner
import com.yourname.xiaocan.ui.components.SectionTitle
import com.yourname.xiaocan.ui.components.SettingsCard
import com.yourname.xiaocan.ui.components.SliderWithLabel
import com.yourname.xiaocan.ui.components.SoftTextFieldColors
import com.yourname.xiaocan.ui.components.StatusPill
import com.yourname.xiaocan.ui.components.TnumStyle
import com.yourname.xiaocan.ui.components.ToggleRowCompact
import com.yourname.xiaocan.ui.theme.xiaoChanColors
import kotlinx.coroutines.launch

@Composable
fun ConfigScreen(
    cfg: AppConfig,
    onSave: (AppConfig) -> Unit,
    onImportHar: (android.net.Uri) -> Unit,
    onRequestBatteryOptimization: () -> Unit,
    onRequestExactAlarm: () -> Unit,
    onSetTheme: (ThemeMode) -> Unit,
    locations: List<LocationEntity>,
    onAddLocation: (String, String, String, Int) -> Unit,
    onToggleLocation: (LocationEntity) -> Unit,
    onDeleteLocation: (LocationEntity) -> Unit,
    onReorderLocations: (List<LocationEntity>) -> Unit,
    onSearchAddress: suspend (String) -> List<AddressResult>,
    onTestReminder: () -> Unit = {},
    currentVersionName: String = "",
    isCheckingUpdate: Boolean = false,
    onCheckUpdate: () -> Unit = {},
) {
    // 常用地址分区默认折叠：多数时候改的是筛选/推送等参数，地址只是偶尔维护
    var locExpanded by rememberSaveable { mutableStateOf(false) }
    var maxN by remember(cfg) { mutableStateOf(cfg.maxNetPrice.toString()) }
    var minN by remember(cfg) { mutableStateOf(cfg.minNetPrice.toString()) }
    var maxD by remember(cfg) { mutableIntStateOf(cfg.maxDistance) }
    var intv by remember(cfg) { mutableIntStateOf(cfg.checkInterval) }
    var wh by remember(cfg) { mutableStateOf(cfg.wecomWebhookUrl) }
    var bl by remember(cfg) { mutableStateOf(cfg.blacklist.joinToString(",")) }
    var filterPlatforms by remember(cfg) { mutableStateOf(cfg.filterPlatforms.toSet()) }
    var uL by remember(cfg) { mutableStateOf(cfg.useLocalNotification) }
    var uW by remember(cfg) { mutableStateOf(cfg.useWecomPush) }
    var uR by remember(cfg) { mutableStateOf(cfg.useRootNetworkSwitch) }

    var autoGrab by remember(cfg) { mutableStateOf(cfg.autoGrab) }
    var minGrabN by remember(cfg) { mutableStateOf(cfg.minGrabNetPrice.toString()) }
    var maxGrabN by remember(cfg) { mutableStateOf(cfg.maxGrabNetPrice.toString()) }
    var grabPlatforms by remember(cfg) { mutableStateOf(cfg.grabPlatforms.toSet()) }
    var grabWecom by remember(cfg) { mutableStateOf(cfg.grabWecomPush) }
    var grabKw by remember(cfg) { mutableStateOf(cfg.grabKeywords.joinToString(",")) }
    var voucherReminder by remember(cfg) { mutableStateOf(cfg.voucherDeadlineReminder) }
    var voucherChannel by remember(cfg) { mutableStateOf(cfg.voucherReminderChannel) }
    var enableFeed by remember(cfg) { mutableStateOf(cfg.enableFeedFetch) }
    var gSignIn by remember(cfg) { mutableStateOf(cfg.dailySignIn) }
    var gBrand by remember(cfg) { mutableStateOf(cfg.grabBrandCard) }
    var gMusic by remember(cfg) { mutableStateOf(cfg.grabMusicMember) }
    var gFree by remember(cfg) { mutableStateOf(cfg.grabFreeOrder) }
    var gRebate by remember(cfg) { mutableStateOf(cfg.grabRebateCard) }
    var aLottery by remember(cfg) { mutableStateOf(cfg.dailyLottery) }
    var lotteryCount by remember(cfg) { mutableStateOf(cfg.lotteryTargetCount.toString()) }
    var lotteryTime by remember(cfg) { mutableStateOf(String.format("%02d:%02d", cfg.lotteryHour, cfg.lotteryMinute)) }
    var aCollect by remember(cfg) { mutableStateOf(cfg.dailyCollectYuanbao) }
    var collectTime by remember(cfg) { mutableStateOf(String.format("%02d:%02d", cfg.collectHour, cfg.collectMinute)) }
    var signInTime by remember(cfg) { mutableStateOf(String.format("%02d:%02d", cfg.signInHour, cfg.signInMinute)) }

    var token by remember(cfg) { mutableStateOf(cfg.token) }
    val harPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri -> if (uri != null) onImportHar(uri) }
    var userId by remember(cfg) { mutableStateOf(cfg.userId) }
    var silkId by remember(cfg) { mutableStateOf(cfg.silkId.toString()) }

    var error by remember { mutableStateOf<String?>(null) }
    var showThemePicker by remember { mutableStateOf(false) }
    // 自动任务时间选择：非空时弹出 TimePicker 对话框（"lottery"/"collect"/"signin"）
    var timePickTarget by remember { mutableStateOf<String?>(null) }

    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()

    val hasUnsavedChanges = remember(
        cfg, maxN, minN, maxD, intv, wh, bl, filterPlatforms, uL, uW, uR,
        autoGrab, minGrabN, maxGrabN, grabPlatforms, grabWecom, grabKw,
        voucherReminder, voucherChannel, enableFeed, gSignIn, gBrand, gMusic,
        gFree, gRebate, aLottery, lotteryCount, lotteryTime, aCollect, collectTime,
        signInTime, token, userId, silkId
    ) {
        maxN != cfg.maxNetPrice.toString() ||
            minN != cfg.minNetPrice.toString() ||
            maxD != cfg.maxDistance ||
            intv != cfg.checkInterval ||
            wh != cfg.wecomWebhookUrl ||
            bl != cfg.blacklist.joinToString(",") ||
            filterPlatforms != cfg.filterPlatforms.toSet() ||
            uL != cfg.useLocalNotification ||
            uW != cfg.useWecomPush ||
            uR != cfg.useRootNetworkSwitch ||
            autoGrab != cfg.autoGrab ||
            minGrabN != cfg.minGrabNetPrice.toString() ||
            maxGrabN != cfg.maxGrabNetPrice.toString() ||
            grabPlatforms != cfg.grabPlatforms.toSet() ||
            grabWecom != cfg.grabWecomPush ||
            grabKw != cfg.grabKeywords.joinToString(",") ||
            voucherReminder != cfg.voucherDeadlineReminder ||
            voucherChannel != cfg.voucherReminderChannel ||
            enableFeed != cfg.enableFeedFetch ||
            gSignIn != cfg.dailySignIn ||
            gBrand != cfg.grabBrandCard ||
            gMusic != cfg.grabMusicMember ||
            gFree != cfg.grabFreeOrder ||
            gRebate != cfg.grabRebateCard ||
            aLottery != cfg.dailyLottery ||
            lotteryCount != cfg.lotteryTargetCount.toString() ||
            lotteryTime != String.format("%02d:%02d", cfg.lotteryHour, cfg.lotteryMinute) ||
            aCollect != cfg.dailyCollectYuanbao ||
            collectTime != String.format("%02d:%02d", cfg.collectHour, cfg.collectMinute) ||
            signInTime != String.format("%02d:%02d", cfg.signInHour, cfg.signInMinute) ||
            token != cfg.token ||
            userId != cfg.userId ||
            silkId != cfg.silkId.toString()
    }

    fun trySave() {
        val minVal = minN.toDoubleOrNull()
        val maxVal = maxN.toDoubleOrNull()
        val minGrabVal = minGrabN.toDoubleOrNull()
        val maxGrabVal = maxGrabN.toDoubleOrNull()
        val silkIdVal = silkId.toIntOrNull() ?: 0
        when {
            minVal == null || maxVal == null -> error = "推送价格必须填写有效数字"
            minVal < 0 || maxVal <= 0 -> error = "推送价格必须大于 0"
            minVal >= maxVal -> error = "推送价格下限必须小于上限"
            minGrabVal == null || maxGrabVal == null -> error = "抢单价格必须填写有效数字"
            minGrabVal < 0 || maxGrabVal <= 0 -> error = "抢单价格必须大于 0"
            minGrabVal >= maxGrabVal -> error = "抢单下限必须小于上限"
            autoGrab && (token.isBlank() || userId.isBlank() || silkIdVal == 0) ->
                error = "开启自动抢单必须填写 token / userId / silkId"
            else -> {
                error = null
                // 使用 cfg.copy(...) 显式回传全部 37 个字段，防止任何字段漏传被静默重置
                onSave(
                    cfg.copy(
                        maxNetPrice = maxVal,
                        minNetPrice = minVal,
                        maxDistance = maxD,
                        checkInterval = intv,
                        wecomWebhookUrl = wh.trim(),
                        blacklist = bl.split(",").map { it.trim() }.filter { it.isNotBlank() },
                        filterPlatforms = filterPlatforms.toList(),
                        useLocalNotification = uL,
                        useWecomPush = uW,
                        useRootNetworkSwitch = uR,
                        themeMode = cfg.themeMode,
                        autoGrab = autoGrab,
                        minGrabNetPrice = minGrabVal,
                        maxGrabNetPrice = maxGrabVal,
                        grabPlatforms = grabPlatforms.toList(),
                        grabWecomPush = grabWecom,
                        grabKeywords = grabKw.split(",").map { it.trim() }.filter { it.isNotBlank() },
                        voucherDeadlineReminder = voucherReminder,
                        voucherReminderChannel = voucherChannel,
                        enableFeedFetch = enableFeed,
                        dailySignIn = gSignIn,
                        grabBrandCard = gBrand,
                        grabMusicMember = gMusic,
                        grabFreeOrder = gFree,
                        grabRebateCard = gRebate,
                        dailyLottery = aLottery,
                        lotteryTargetCount = (lotteryCount.toIntOrNull() ?: cfg.lotteryTargetCount).coerceIn(1, 30),
                        lotteryHour = lotteryTime.split(":").getOrNull(0)?.toIntOrNull()?.coerceIn(0, 23) ?: cfg.lotteryHour,
                        lotteryMinute = lotteryTime.split(":").getOrNull(1)?.toIntOrNull()?.coerceIn(0, 59) ?: cfg.lotteryMinute,
                        dailyCollectYuanbao = aCollect,
                        collectHour = collectTime.split(":").getOrNull(0)?.toIntOrNull()?.coerceIn(0, 23) ?: cfg.collectHour,
                        collectMinute = collectTime.split(":").getOrNull(1)?.toIntOrNull()?.coerceIn(0, 59) ?: cfg.collectMinute,
                        signInHour = signInTime.split(":").getOrNull(0)?.toIntOrNull()?.coerceIn(0, 23) ?: cfg.signInHour,
                        signInMinute = signInTime.split(":").getOrNull(1)?.toIntOrNull()?.coerceIn(0, 59) ?: cfg.signInMinute,
                        token = token.trim(),
                        userId = userId.trim(),
                        silkId = silkIdVal,
                    )
                )
                return
            }
        }
        scope.launch { scrollState.animateScrollTo(0) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(start = 18.dp, end = 14.dp, top = 12.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "偏好设置",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.2).sp,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .clickable { showThemePicker = true },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.Palette,
                        contentDescription = "主题",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = ::trySave,
                    shape = RoundedCornerShape(50),
                    elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp, pressedElevation = 0.dp),
                    colors = if (hasUnsavedChanges) {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.height(34.dp),
                ) {
                    Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        if (hasUnsavedChanges) "保存*" else "保存",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        HairlineDivider()

        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            error?.let { errMsg ->
                InfoBanner(
                    text = errMsg,
                    fg = MaterialTheme.colorScheme.error,
                    bg = MaterialTheme.colorScheme.errorContainer,
                    icon = Icons.Filled.ErrorOutline,
                )
            }

            LocationSection(
                locations = locations,
                expanded = locExpanded,
                onExpandedChange = { locExpanded = it },
                onAdd = onAddLocation,
                onToggle = onToggleLocation,
                onDelete = onDeleteLocation,
                onReorder = onReorderLocations,
                onSearch = onSearchAddress,
            )

            SectionTitle("监控筛选与数据源")
            FilterCard(
                minN = minN,
                maxN = maxN,
                maxD = maxD,
                intv = intv,
                filterPlatforms = filterPlatforms,
                bl = bl,
                enableFeed = enableFeed,
                onMinChange = { minN = it },
                onMaxChange = { maxN = it },
                onDistanceChange = { maxD = it },
                onIntervalChange = { intv = it },
                onPlatformToggle = { platform ->
                    filterPlatforms = if (platform in filterPlatforms) {
                        filterPlatforms - platform
                    } else {
                        filterPlatforms + platform
                    }
                },
                onBlacklistChange = { bl = it },
                onFeedChange = { enableFeed = it },
            )

            SectionTitle("推送通知与凭证提醒")
            PushCard(
                wh = wh,
                uL = uL,
                uW = uW,
                vReminder = voucherReminder,
                vReminderChannel = voucherChannel,
                onUrlChange = { wh = it },
                onLocalChange = { uL = it },
                onWecomChange = { uW = it },
                onReminderChange = { voucherReminder = it },
                onReminderChannelChange = { voucherChannel = it },
                onTestReminder = onTestReminder,
            )

            SectionTitle("自动抢单")
            GrabCard(
                autoGrab = autoGrab,
                minGrabN = minGrabN,
                maxGrabN = maxGrabN,
                grabPlatforms = grabPlatforms,
                grabWecom = grabWecom,
                grabKw = grabKw,
                onAutoGrabChange = { autoGrab = it },
                onGrabKwChange = { grabKw = it },
                onMinGrabChange = { minGrabN = it },
                onMaxGrabChange = { maxGrabN = it },
                onPlatformToggle = { platform ->
                    grabPlatforms = if (platform in grabPlatforms) {
                        grabPlatforms - platform
                    } else {
                        grabPlatforms + platform
                    }
                },
                onGrabWecomChange = { grabWecom = it },
            )

            SectionTitle("抢单账号")
            AuthCard(
                token = token,
                userId = userId,
                silkId = silkId,
                onTokenChange = { token = it },
                onUserIdChange = { userId = it },
                onSilkIdChange = { silkId = it },
                harPicker = harPicker,
            )

            SectionTitle("自动任务")
            DailyTasksCard(
                aSignIn = gSignIn,
                aLottery = aLottery,
                lotteryCount = lotteryCount,
                aCollect = aCollect,
                signInTime = signInTime,
                lotteryTime = lotteryTime,
                collectTime = collectTime,
                onSignInChange = { gSignIn = it },
                onLotteryChange = { aLottery = it },
                onCountChange = { lotteryCount = it },
                onCollectChange = { aCollect = it },
                onPickTime = { timePickTarget = it },
            )

            SectionTitle("权益抢券")
            VipGrabCard(
                gBrand = gBrand,
                gMusic = gMusic,
                gFree = gFree,
                gRebate = gRebate,
                onBrandChange = { gBrand = it },
                onMusicChange = { gMusic = it },
                onFreeChange = { gFree = it },
                onRebateChange = { gRebate = it },
            )

            SectionTitle("系统与外观")
            SystemCard(
                themeMode = cfg.themeMode,
                useRoot = uR,
                currentVersionName = currentVersionName,
                isCheckingUpdate = isCheckingUpdate,
                onRootToggle = { uR = it },
                onThemeClick = { showThemePicker = true },
                onBatteryClick = onRequestBatteryOptimization,
                onExactAlarmClick = onRequestExactAlarm,
                onCheckUpdate = onCheckUpdate,
            )

            Spacer(Modifier.height(18.dp))
        }
    }

    if (showThemePicker) {
        ThemePickerDialog(
            current = cfg.themeMode,
            onSelect = {
                onSetTheme(it)
                showThemePicker = false
            },
            onDismiss = { showThemePicker = false },
        )
    }

    timePickTarget?.let { target ->
        val initial = when (target) {
            "lottery" -> lotteryTime
            "collect" -> collectTime
            else -> signInTime
        }
        TaskTimePickerDialog(
            title = when (target) {
                "lottery" -> "抽奖执行时间"
                "collect" -> "收取执行时间"
                else -> "签到执行时间"
            },
            initialHour = initial.split(":").getOrNull(0)?.toIntOrNull() ?: 8,
            initialMinute = initial.split(":").getOrNull(1)?.toIntOrNull() ?: 0,
            onConfirm = { h, m ->
                val t = String.format("%02d:%02d", h, m)
                when (target) {
                    "lottery" -> lotteryTime = t
                    "collect" -> collectTime = t
                    else -> signInTime = t
                }
                timePickTarget = null
            },
            onDismiss = { timePickTarget = null },
        )
    }
}

/** 条件展开子区：左侧细强调竖线 + 轻缩进，避免卡片内再套大灰盒子 */
@Composable
private fun IndentedSubGroup(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .padding(top = 2.dp, bottom = 2.dp),
    ) {
        Box(
            modifier = Modifier
                .width(2.5.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(50))
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
        )
        Spacer(Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
}

@Composable
private fun SoftChoicePill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    unselectedColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
) {
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer
        else unselectedColor,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TaskTimePickerDialog(
    title: String,
    initialHour: Int,
    initialMinute: Int,
    onConfirm: (Int, Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val state = rememberTimePickerState(
        initialHour = initialHour.coerceIn(0, 23),
        initialMinute = initialMinute.coerceIn(0, 59),
        is24Hour = true,
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontWeight = FontWeight.SemiBold) },
        text = {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                TimePicker(state = state)
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(state.hour, state.minute) },
                shape = RoundedCornerShape(50),
            ) { Text("确定") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun ThemePickerDialog(
    current: ThemeMode,
    onSelect: (ThemeMode) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择外观主题", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                ThemeMode.entries.forEach { mode ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onSelect(mode) }
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = current == mode,
                            onClick = { onSelect(mode) },
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(themeModeLabel(mode), fontSize = 15.sp)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

private fun themeModeLabel(mode: ThemeMode): String = when (mode) {
    ThemeMode.SYSTEM -> "跟随系统"
    ThemeMode.LIGHT -> "浅色"
    ThemeMode.DARK -> "深色"
}

@Composable
private fun FilterCard(
    minN: String,
    maxN: String,
    maxD: Int,
    intv: Int,
    filterPlatforms: Set<String>,
    bl: String,
    enableFeed: Boolean,
    onMinChange: (String) -> Unit,
    onMaxChange: (String) -> Unit,
    onDistanceChange: (Int) -> Unit,
    onIntervalChange: (Int) -> Unit,
    onPlatformToggle: (String) -> Unit,
    onBlacklistChange: (String) -> Unit,
    onFeedChange: (Boolean) -> Unit,
) {
    val fieldShape = RoundedCornerShape(12.dp)
    val fieldColors = SoftTextFieldColors()
    SettingsCard {
        Text("实付价格范围（元）", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = minN,
                onValueChange = onMinChange,
                label = { Text("下限") },
                modifier = Modifier.weight(1f),
                singleLine = true,
                shape = fieldShape,
                colors = fieldColors,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
            OutlinedTextField(
                value = maxN,
                onValueChange = onMaxChange,
                label = { Text("上限") },
                modifier = Modifier.weight(1f),
                singleLine = true,
                shape = fieldShape,
                colors = fieldColors,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
        }

        SliderWithLabel(
            label = "最大距离",
            valueText = "${maxD}m",
            value = maxD.toFloat(),
            onValueChange = { onDistanceChange(it.toInt()) },
            valueRange = 1000f..20000f,
            steps = 18,
        )

        SliderWithLabel(
            label = "轮询间隔",
            valueText = "${intv / 60} 分钟",
            value = intv.toFloat(),
            onValueChange = { onIntervalChange(it.toInt()) },
            valueRange = 60f..1800f,
            steps = 28,
        )

        Column {
            Text("允许平台", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("美团", "饿了么", "京东").forEach { platform ->
                    SoftChoicePill(
                        label = platform,
                        selected = platform in filterPlatforms,
                        onClick = { onPlatformToggle(platform) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        OutlinedTextField(
            value = bl,
            onValueChange = onBlacklistChange,
            label = { Text("黑名单关键词（逗号分隔）") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 1,
            maxLines = 2,
            shape = fieldShape,
            colors = fieldColors,
        )

        HairlineDivider()

        ToggleRowCompact(
            title = "Feed 推荐补充",
            subtitle = "需要账号数据才能拉取，会增加风控风险",
            checked = enableFeed,
            onCheckedChange = onFeedChange,
        )
    }
}

@Composable
private fun PushCard(
    wh: String,
    uL: Boolean,
    uW: Boolean,
    vReminder: Boolean,
    vReminderChannel: VoucherReminderChannel,
    onUrlChange: (String) -> Unit,
    onLocalChange: (Boolean) -> Unit,
    onWecomChange: (Boolean) -> Unit,
    onReminderChange: (Boolean) -> Unit,
    onReminderChannelChange: (VoucherReminderChannel) -> Unit,
    onTestReminder: () -> Unit,
) {
    SettingsCard {
        OutlinedTextField(
            value = wh,
            onValueChange = onUrlChange,
            label = { Text("企业微信 Webhook URL") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            colors = SoftTextFieldColors(),
        )

        HairlineDivider()

        ToggleRowCompact(
            title = "本地系统通知",
            subtitle = "发现符合活动时弹通知",
            checked = uL,
            onCheckedChange = onLocalChange,
        )

        HairlineDivider()

        ToggleRowCompact(
            title = "企业微信推送",
            subtitle = "发现符合活动时通过企业微信机器人推送消息",
            checked = uW,
            onCheckedChange = onWecomChange,
        )

        HairlineDivider()

        ToggleRowCompact(
            title = "凭证截止提醒",
            subtitle = "已抢订单距凭证截止不足 20 分钟且未提交凭证时提醒",
            checked = vReminder,
            onCheckedChange = onReminderChange,
        )

        AnimatedVisibility(visible = vReminder) {
            IndentedSubGroup {
                Text("提醒渠道", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        VoucherReminderChannel.WECOM to "企业微信",
                        VoucherReminderChannel.LOCAL to "本地通知",
                    ).forEach { (value, label) ->
                        SoftChoicePill(
                            label = label,
                            selected = vReminderChannel == value,
                            onClick = { onReminderChannelChange(value) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                OutlinedButton(
                    onClick = onTestReminder,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
                    contentPadding = PaddingValues(vertical = 8.dp),
                ) {
                    Icon(
                        Icons.Filled.Send,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "发送测试提醒",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun GrabCard(
    autoGrab: Boolean,
    minGrabN: String,
    maxGrabN: String,
    grabPlatforms: Set<String>,
    grabWecom: Boolean,
    grabKw: String,
    onAutoGrabChange: (Boolean) -> Unit,
    onMinGrabChange: (String) -> Unit,
    onMaxGrabChange: (String) -> Unit,
    onPlatformToggle: (String) -> Unit,
    onGrabWecomChange: (Boolean) -> Unit,
    onGrabKwChange: (String) -> Unit,
) {
    val fieldShape = RoundedCornerShape(12.dp)
    val fieldColors = SoftTextFieldColors()
    SettingsCard {
        ToggleRowCompact(
            title = "自动抢单",
            subtitle = "开启后监控到符合条件的活动会自动抢单",
            checked = autoGrab,
            onCheckedChange = onAutoGrabChange,
        )

        AnimatedVisibility(visible = autoGrab) {
            IndentedSubGroup {
                Text(
                    "抢单金额独立控制，距离/黑名单继承上方筛选；关键字为额外筛选条件。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Text("抢单价格范围（元）", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = minGrabN,
                        onValueChange = onMinGrabChange,
                        label = { Text("下限") },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        shape = fieldShape,
                        colors = fieldColors,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                    OutlinedTextField(
                        value = maxGrabN,
                        onValueChange = onMaxGrabChange,
                        label = { Text("上限") },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        shape = fieldShape,
                        colors = fieldColors,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                }

                Column {
                    Text("允许平台", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("美团", "饿了么", "京东").forEach { platform ->
                            SoftChoicePill(
                                label = platform,
                                selected = platform in grabPlatforms,
                                onClick = { onPlatformToggle(platform) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedTextField(
                        value = grabKw,
                        onValueChange = onGrabKwChange,
                        label = { Text("抢单关键字（逗号分隔）") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 1,
                        maxLines = 2,
                        shape = fieldShape,
                        colors = fieldColors,
                        textStyle = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        "填写后仅抢命中关键字的门店，金额/平台/距离等条件仍需同时满足；留空则不限关键字",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 16.sp,
                    )
                }

                HairlineDivider()

                ToggleRowCompact(
                    title = "抢单结果推送",
                    subtitle = "自动抢单成功后推送到企业微信",
                    checked = grabWecom,
                    onCheckedChange = onGrabWecomChange,
                )
            }
        }
    }
}

@Composable
private fun AuthCard(
    token: String,
    userId: String,
    silkId: String,
    onTokenChange: (String) -> Unit,
    onUserIdChange: (String) -> Unit,
    onSilkIdChange: (String) -> Unit,
    harPicker: ManagedActivityResultLauncher<String, android.net.Uri?>? = null,
) {
    val xc = MaterialTheme.xiaoChanColors
    var tokenVisible by remember { mutableStateOf(false) }
    val configured = token.isNotBlank() && userId.isNotBlank() && (silkId.toIntOrNull() ?: 0) != 0
    val fieldShape = RoundedCornerShape(12.dp)
    val fieldColors = SoftTextFieldColors()

    SettingsCard {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("登录凭证", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            StatusPill(
                text = if (configured) "已配置" else "未配置",
                fg = if (configured) xc.success else xc.warning,
                bg = if (configured) xc.successContainer else xc.warningContainer,
            )
        }

        OutlinedTextField(
            value = token,
            onValueChange = onTokenChange,
            label = { Text("X-Sivir（token）") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = fieldShape,
            colors = fieldColors,
            visualTransformation = if (tokenVisible) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { tokenVisible = !tokenVisible }) {
                    Icon(
                        if (tokenVisible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                        contentDescription = if (tokenVisible) "隐藏" else "显示",
                        modifier = Modifier.size(18.dp),
                    )
                }
            },
        )
        OutlinedTextField(
            value = userId,
            onValueChange = onUserIdChange,
            label = { Text("X-Vayne（userId）") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = fieldShape,
            colors = fieldColors,
        )
        OutlinedTextField(
            value = silkId,
            onValueChange = onSilkIdChange,
            label = { Text("x-Teemo（silkId）") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = fieldShape,
            colors = fieldColors,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )

        if (harPicker != null) {
            FilledTonalButton(
                onClick = { harPicker.launch("*/*") },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            ) {
                Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("导入 Reqable HAR 自动提取 Token", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        Text(
            "Reqable 抓包官方小蚕首页/订单页后导出 HAR，点上方按钮即可自动提取并保存；抢单/订单/资产必填。",
            fontSize = 11.sp,
            color = xc.mutedInk,
            lineHeight = 16.sp,
        )
    }
}

@Composable
private fun DailyTasksCard(
    aSignIn: Boolean,
    aLottery: Boolean,
    lotteryCount: String,
    aCollect: Boolean,
    signInTime: String,
    lotteryTime: String,
    collectTime: String,
    onSignInChange: (Boolean) -> Unit,
    onLotteryChange: (Boolean) -> Unit,
    onCountChange: (String) -> Unit,
    onCollectChange: (Boolean) -> Unit,
    onPickTime: (String) -> Unit,
) {
    SettingsCard {
        ToggleRowCompact(
            title = "元宝乐园抽奖",
            subtitle = "每天自动抽奖，奖品清单推送到企业微信",
            checked = aLottery,
            onCheckedChange = onLotteryChange,
        )
        AnimatedVisibility(visible = aLottery) {
            IndentedSubGroup {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = lotteryCount,
                        onValueChange = { v -> onCountChange(v.filter { it.isDigit() }.take(2)) },
                        label = { Text("每日抽奖次数") },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = SoftTextFieldColors(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    Text(
                        "次（日限 30）",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TaskTimeRow("执行时间", lotteryTime) { onPickTime("lottery") }
            }
        }

        HairlineDivider()

        ToggleRowCompact(
            title = "元宝乐园收取",
            subtitle = "一键收取待领奖励（建议避让网易云 20:00 场次）",
            checked = aCollect,
            onCheckedChange = onCollectChange,
        )
        AnimatedVisibility(visible = aCollect) {
            IndentedSubGroup {
                TaskTimeRow("执行时间", collectTime) { onPickTime("collect") }
            }
        }

        HairlineDivider()

        ToggleRowCompact(
            title = "每日签到",
            subtitle = "自动完成会员签到（连续天数）",
            checked = aSignIn,
            onCheckedChange = onSignInChange,
        )
        AnimatedVisibility(visible = aSignIn) {
            IndentedSubGroup {
                TaskTimeRow("执行时间", signInTime) { onPickTime("signin") }
            }
        }
    }
}

@Composable
private fun TaskTimeRow(label: String, timeText: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            fontSize = 12.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Surface(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .clickable(onClick = onClick),
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.primaryContainer,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Filled.Schedule,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(13.dp),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    timeText,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = TnumStyle,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
    }
}

@Composable
private fun VipGrabCard(
    gBrand: Boolean,
    gMusic: Boolean,
    gFree: Boolean,
    gRebate: Boolean,
    onBrandChange: (Boolean) -> Unit,
    onMusicChange: (Boolean) -> Unit,
    onFreeChange: (Boolean) -> Unit,
    onRebateChange: (Boolean) -> Unit,
) {
    SettingsCard {
        VipToggleRow(
            title = "大牌券",
            badge = "09:30",
            subtitle = "权益 1 · 每天抢额外大牌券",
            checked = gBrand,
            onCheckedChange = onBrandChange,
        )
        HairlineDivider()
        VipToggleRow(
            title = "网易云会员",
            badge = "10/17/20点",
            subtitle = "权益 2 · 每天三场定时抢",
            checked = gMusic,
            onCheckedChange = onMusicChange,
        )
        HairlineDivider()
        VipToggleRow(
            title = "免单券",
            badge = "14:00",
            subtitle = "权益 3 · 每天抢免单券",
            checked = gFree,
            onCheckedChange = onFreeChange,
        )
        HairlineDivider()
        VipToggleRow(
            title = "返利券",
            badge = "09:00",
            subtitle = "权益 4 · 每日限量先到先得",
            checked = gRebate,
            onCheckedChange = onRebateChange,
        )
    }
}

@Composable
private fun VipToggleRow(
    title: String,
    badge: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.width(7.dp))
                StatusPill(
                    text = badge,
                    fg = MaterialTheme.colorScheme.onSurfaceVariant,
                    bg = MaterialTheme.colorScheme.surfaceContainerLow,
                    cornerRadius = 6.dp,
                )
            }
            Spacer(Modifier.height(2.dp))
            Text(
                subtitle,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 16.sp,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SystemCard(
    themeMode: ThemeMode,
    useRoot: Boolean,
    currentVersionName: String,
    isCheckingUpdate: Boolean,
    onRootToggle: (Boolean) -> Unit,
    onThemeClick: () -> Unit,
    onBatteryClick: () -> Unit,
    onExactAlarmClick: () -> Unit,
    onCheckUpdate: () -> Unit,
) {
    SettingsCard {
        SystemActionRow(
            title = "外观主题",
            subtitle = "当前：${themeModeLabel(themeMode)}",
            actionLabel = "切换",
            onClick = onThemeClick,
        )

        HairlineDivider()

        SystemActionRow(
            title = "后台保活",
            subtitle = "请求忽略电池优化，降低被杀概率",
            actionLabel = "设置",
            onClick = onBatteryClick,
        )

        HairlineDivider()

        SystemActionRow(
            title = "精确定时（闹钟和提醒）",
            subtitle = "授权后抢券场次/待抢/每日任务准点触发",
            actionLabel = "设置",
            onClick = onExactAlarmClick,
        )

        HairlineDivider()

        ToggleRowCompact(
            title = "Root 自动切网",
            subtitle = "IP 被封时自动切换流量，需 Root 权限",
            checked = useRoot,
            onCheckedChange = onRootToggle,
        )

        HairlineDivider()

        SystemActionRow(
            title = "检查更新",
            subtitle = if (currentVersionName.isNotBlank()) {
                "当前版本 v$currentVersionName · GitHub Releases"
            } else {
                "检查 GitHub Releases 最新版本"
            },
            actionLabel = if (isCheckingUpdate) "检查中" else "检查",
            onClick = onCheckUpdate,
        )
    }
}

@Composable
private fun SystemActionRow(
    title: String,
    subtitle: String,
    actionLabel: String,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(2.dp))
            Text(
                subtitle,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 16.sp,
            )
        }
        Spacer(Modifier.width(12.dp))
        Surface(
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Text(
                actionLabel,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
            )
        }
    }
}
