package com.yourname.xiaocan.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Redeem
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yourname.xiaocan.data.api.RedPack
import com.yourname.xiaocan.data.api.UserCard
import com.yourname.xiaocan.data.db.GrabbedOrderEntity
import com.yourname.xiaocan.data.model.StorePromotion
import com.yourname.xiaocan.ui.components.EmptyHint
import com.yourname.xiaocan.ui.components.HairlineDivider
import com.yourname.xiaocan.ui.components.InfoBanner
import com.yourname.xiaocan.ui.components.PlatformTag
import com.yourname.xiaocan.ui.components.TnumStyle
import com.yourname.xiaocan.ui.theme.xiaoChanColors
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

// 超前抢单券执行时间：开始时间前 30 分钟（跨午夜按当日循环处理）
internal fun advanceTimeText(startTime: String): String {
    val p = startTime.split(":")
    val h = p.getOrNull(0)?.toIntOrNull() ?: return startTime
    val m = p.getOrNull(1)?.toIntOrNull() ?: 0
    var t = h * 60 + m - 30
    if (t < 0) t += 24 * 60
    return String.format("%02d:%02d", t / 60, t % 60)
}

// 当前是否已进入超前窗口（开始前 30 分钟内、且未到开始时间）
internal fun isInAdvanceWindow(startTime: String): Boolean {
    val p = startTime.split(":")
    val h = p.getOrNull(0)?.toIntOrNull() ?: return false
    val m = p.getOrNull(1)?.toIntOrNull() ?: return false
    val now = Calendar.getInstance()
    val nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
    val startMin = h * 60 + m
    return nowMin in (startMin - 30) until startMin
}

// 订单状态文案（枚举来自小蚕 H5 OrderStatus）
internal fun orderStatusText(status: Int): String = when (status) {
    0 -> "进行中"
    1 -> "待审核"
    2 -> "已完成"
    3 -> "被驳回"
    4, 7 -> "已取消"
    5 -> "超时失效"
    6 -> "审核中"
    8 -> "未达标"
    12 -> "复活中"
    30 -> "上传被拒"
    else -> "状态 $status"
}

internal fun trimAmount(v: Double): String {
    if (!v.isFinite()) return "0"
    return if (v == v.toLong().toDouble()) {
        v.toLong().toString()
    } else {
        String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')
    }
}

internal fun formatDistanceText(distanceMeters: Int): String =
    if (distanceMeters >= 1000) String.format(Locale.US, "%.1fkm", distanceMeters / 1000.0)
    else "${distanceMeters}m"

internal fun formatRemainingDuration(remainingMs: Long): String {
    if (remainingMs <= 0L) return "已超时"
    val totalMin = (remainingMs / 60_000L).toInt()
    val hours = totalMin / 60
    val mins = totalMin % 60
    return when {
        hours > 0 && mins > 0 -> "剩 ${hours}h ${mins}m"
        hours > 0 -> "剩 ${hours}h"
        else -> "剩 ${mins.coerceAtLeast(1)}m"
    }
}

/** 预约抢单确认弹窗（长按活动卡片触发） */
@Composable
internal fun PendingGrabDialog(
    promo: StorePromotion,
    loadRedPacks: suspend () -> List<RedPack>,
    onDismiss: () -> Unit,
    onConfirm: (Boolean, Long?) -> Unit,   // (useAdvance, redPackId)
) {
    var useAdvance by remember(promo) { mutableStateOf(false) }
    var redPacksLoading by remember(promo) { mutableStateOf(true) }
    var redPacks by remember(promo) { mutableStateOf<List<RedPack>>(emptyList()) }
    var selectedRedPackId by remember(promo) { mutableStateOf<Long?>(null) }

    LaunchedEffect(promo) {
        redPacksLoading = true
        redPacks = try {
            loadRedPacks().filter { it.id > 0 }
        } catch (_: Exception) {
            emptyList()
        }
        redPacksLoading = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                Icons.Filled.AccessTime,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp),
            )
        },
        title = { Text("预约抢单", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Column(
                        Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Text(promo.name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            PlatformTag(promo.platform)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "实付 ¥${promo.net} · 余 ${promo.stock}",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = TnumStyle,
                            )
                        }
                        Text(
                            buildString {
                                if (useAdvance) append("将于 ${advanceTimeText(promo.startTime)} 使用超前券报名")
                                else append("将于 ${promo.startTime} 自动执行抢单")
                                if (selectedRedPackId != null) append(" · 用红包")
                            },
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("使用超前抢单券", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text(
                            "提前 30 分钟自动报名，消耗一张超前抢单券",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Switch(checked = useAdvance, onCheckedChange = { useAdvance = it })
                }

                if (useAdvance && isInAdvanceWindow(promo.startTime)) {
                    InfoBanner(
                        text = "当前已在超前窗口内，确认后立即报名",
                        fg = MaterialTheme.colorScheme.primary,
                        bg = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                        icon = Icons.Filled.Bolt,
                    )
                }

                // 红包选择（不使用红包 / 选一个可用红包）
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("红包", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    when {
                        redPacksLoading -> Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        }
                        redPacks.isEmpty() -> Text(
                            "暂无可用红包",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        else -> Column(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = 150.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            RedPackPickRow(
                                title = "不使用红包",
                                amount = null,
                                selected = selectedRedPackId == null,
                                onClick = { selectedRedPackId = null },
                            )
                            redPacks.forEach { rp ->
                                RedPackPickRow(
                                    title = rp.name.ifEmpty { "红包" },
                                    amount = String.format(
                                        Locale.getDefault(),
                                        "¥%.2f",
                                        rp.rewardNum / 100.0,
                                    ),
                                    selected = selectedRedPackId == rp.id,
                                    onClick = { selectedRedPackId = rp.id },
                                )
                            }
                        }
                    }
                }

                Text(
                    "添加后监控服务到点自动执行，库存降至 1 时发送通知。",
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(useAdvance, selectedRedPackId) },
                shape = RoundedCornerShape(50),
            ) {
                Text("确认添加")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}

/**
 * 预约抢单弹窗内的红包单选行（不使用红包 / 具体红包）。
 */
@Composable
private fun RedPackPickRow(
    title: String,
    amount: String?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val xc = MaterialTheme.xiaoChanColors
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.colorScheme.surfaceContainerLow,
        border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(13.dp)
                    .clip(RoundedCornerShape(50))
                    .background(
                        if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.surfaceVariant
                    ),
            )
            Spacer(Modifier.width(9.dp))
            Text(
                title,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (amount != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    amount,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    style = TnumStyle,
                    color = if (selected) MaterialTheme.colorScheme.primary else xc.priceAccent,
                )
            }
        }
    }
}

/**
 * 红包选择弹层（长按「抢单」按钮触发）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RedPackSheet(
    promo: StorePromotion,
    loadRedPacks: suspend () -> List<RedPack>,
    onDismiss: () -> Unit,
    onPick: (Long?) -> Unit,
) {
    var loading by remember(promo) { mutableStateOf(true) }
    var failed by remember(promo) { mutableStateOf(false) }
    var packs by remember(promo) { mutableStateOf<List<RedPack>>(emptyList()) }

    LaunchedEffect(promo) {
        loading = true
        failed = false
        try {
            packs = loadRedPacks().filter { it.id > 0 }
        } catch (_: Exception) {
            packs = emptyList()
            failed = true
        }
        loading = false
    }

    val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.padding(horizontal = 20.dp)) {
            Text("选择红包抢单", fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                PlatformTag(promo.platform)
                Spacer(Modifier.width(8.dp))
                Text(
                    "${promo.name} · 实付 ¥${promo.net}",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(12.dp))
            HairlineDivider()

            when {
                loading -> Box(
                    Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                }
                packs.isEmpty() -> EmptyHint(
                    title = if (failed) "红包列表拉取失败" else "暂无可用红包",
                    subtitle = if (failed) "请检查网络或登录后重试" else "直接轻点「抢单」可不使用红包报名",
                    icon = Icons.Filled.Redeem,
                )
                else -> Column(
                    Modifier
                        .heightIn(max = 380.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    packs.forEachIndexed { idx, rp ->
                        RedPackSheetRow(
                            title = rp.name.ifEmpty { "红包" },
                            amount = String.format(Locale.getDefault(), "¥%.2f", rp.rewardNum / 100.0),
                            subtitle = buildString {
                                if (rp.info.isNotEmpty()) append(rp.info)
                                if (rp.endTime > 0) {
                                    if (isNotEmpty()) append(" · ")
                                    append("有效期至 ${fmt.format(Date(rp.endTime))}")
                                }
                            },
                            onClick = { onPick(rp.id) },
                        )
                        if (idx < packs.lastIndex) {
                            HairlineDivider()
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun RedPackSheetRow(
    title: String,
    amount: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    val xc = MaterialTheme.xiaoChanColors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    subtitle,
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Text(
            amount,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            style = TnumStyle,
            color = xc.priceAccent,
        )
    }
}

/**
 * 订单操作弹层（v402：长按已抢订单或点「⋮」触发）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OrderActionSheet(
    order: GrabbedOrderEntity,
    loadDelayCards: suspend () -> List<UserCard>,
    onDismiss: () -> Unit,
    onUseDelayCard: (cardType: Int, count: Int) -> Unit,
    onCancelOrder: () -> Unit,
) {
    var showCards by remember(order) { mutableStateOf(false) }
    var loading by remember(order) { mutableStateOf(false) }
    var failed by remember(order) { mutableStateOf(false) }
    var cards by remember(order) { mutableStateOf<List<UserCard>>(emptyList()) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.padding(horizontal = 20.dp)) {
            Text(
                if (showCards) "选择延时券" else "订单操作",
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp,
            )
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                PlatformTag(order.platform)
                Spacer(Modifier.width(8.dp))
                Text(
                    order.name,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(12.dp))
            HairlineDivider()

            if (!showCards) {
                SheetActionRow(
                    title = "使用延时券",
                    subtitle = "延长凭证提交截止时间",
                    icon = Icons.Filled.AccessTime,
                    iconTint = MaterialTheme.colorScheme.primary,
                    onClick = {
                        showCards = true
                        loading = true
                        failed = false
                    },
                )
                HairlineDivider()
                SheetActionRow(
                    title = "取消订单",
                    subtitle = "取消后已消耗券不会返还",
                    icon = Icons.Filled.Cancel,
                    iconTint = MaterialTheme.colorScheme.error,
                    titleColor = MaterialTheme.colorScheme.error,
                    onClick = onCancelOrder,
                )
            } else {
                Spacer(Modifier.height(12.dp))
                if (loading) {
                    LaunchedEffect(order) {
                        try {
                            cards = loadDelayCards()
                        } catch (_: Exception) {
                            cards = emptyList()
                            failed = true
                        }
                        loading = false
                    }
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(140.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    }
                } else {
                    // 订单当前截止时间：优先服务端 timeout_time，其次凭证提交+24h，最后创建+8h
                    val deadline = when {
                        order.timeoutTime > 0 -> order.timeoutTime
                        order.voucherSubmitTime > 0 -> order.voucherSubmitTime + 24 * 3600_000L
                        else -> order.createTime + 8 * 3600_000L
                    }
                    val type2 = cards.filter { it.type == 2 }
                    val type4 = cards.filter { it.type == 4 }
                    if (failed) {
                        EmptyHint(
                            title = "延时券列表拉取失败",
                            subtitle = "请稍后重试",
                            icon = Icons.Filled.AccessTime,
                        )
                    } else if (type2.isEmpty() && type4.isEmpty()) {
                        EmptyHint(
                            title = "暂无可用延时券",
                            subtitle = "当前账号没有可用于延时的券",
                            icon = Icons.Filled.AccessTime,
                        )
                    } else {
                        Column(
                            Modifier
                                .heightIn(max = 380.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "使用延时券最迟可延长到 ",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    "次日早上6点",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            if (type2.isNotEmpty()) {
                                DelayCardGroup(
                                    title = "延时券（每张 +1 小时）",
                                    cards = type2,
                                    hoursPerCard = 1.0,
                                    deadline = deadline,
                                    joinTime = order.createTime,
                                    onConfirm = { count -> onUseDelayCard(2, count) },
                                )
                            }
                            if (type4.isNotEmpty()) {
                                DelayCardGroup(
                                    title = "当日延时券（每张 +0.5 小时）",
                                    cards = type4,
                                    hoursPerCard = 0.5,
                                    deadline = deadline,
                                    joinTime = order.createTime,
                                    onConfirm = { count -> onUseDelayCard(4, count) },
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun DelayCardGroup(
    title: String,
    cards: List<UserCard>,
    hoursPerCard: Double,
    deadline: Long,
    joinTime: Long,
    onConfirm: (Int) -> Unit,
) {
    // 上限按「抢单时间」所在日期的次日 06:00 算，createTime 与官方 joinTime 同源
    val cal = Calendar.getInstance()
    cal.timeInMillis = if (joinTime > 0) joinTime else deadline
    cal.add(Calendar.DAY_OF_MONTH, 1)
    cal.set(Calendar.HOUR_OF_DAY, 6)
    cal.set(Calendar.MINUTE, 0)
    cal.set(Calendar.SECOND, 0)
    cal.set(Calendar.MILLISECOND, 0)
    val nextSixAm = cal.timeInMillis
    val stepMs = (hoursPerCard * 3600_000L).toLong()
    var byTime = 0
    while (byTime < 100 && deadline + (byTime + 1) * stepMs <= nextSixAm) byTime++
    val maxCount = cards.size.coerceAtMost(byTime)
    var count by remember(cards) { mutableIntStateOf(if (maxCount > 0) 1 else 0) }

    val hoursText = if (hoursPerCard == 1.0) "1" else "0.5"
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "可用 ${cards.size} 张",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.background)
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                ) {
                    IconButton(
                        onClick = { if (count > 1) count-- },
                        enabled = maxCount > 0 && count > 1,
                        modifier = Modifier.size(30.dp),
                    ) {
                        Icon(Icons.Filled.Remove, contentDescription = "减少", modifier = Modifier.size(16.dp))
                    }
                    Text(
                        "$count",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        style = TnumStyle,
                        modifier = Modifier.padding(horizontal = 10.dp),
                    )
                    IconButton(
                        onClick = { if (count < maxCount) count++ },
                        enabled = maxCount > 0 && count < maxCount,
                        modifier = Modifier.size(30.dp),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = "增加", modifier = Modifier.size(16.dp))
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                if (maxCount <= 0) "已无法使用延时券"
                else "单张延长${hoursText}小时 · 本次共延长 ${String.format(Locale.US, "%.1f", hoursPerCard * count)} 小时",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = { onConfirm(count) },
                enabled = maxCount > 0 && count in 1..maxCount,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(50),
                elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp, pressedElevation = 0.dp),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                Text("使用 $count 张", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun SheetActionRow(
    title: String,
    subtitle: String?,
    icon: ImageVector,
    iconTint: Color,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = titleColor)
            if (subtitle != null) {
                Text(
                    subtitle,
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Icon(
            Icons.Filled.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.xiaoChanColors.mutedInk,
            modifier = Modifier.size(18.dp),
        )
    }
}
