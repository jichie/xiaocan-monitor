package com.yourname.xiaocan.ui.screens

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yourname.xiaocan.data.model.DashboardUiState
import com.yourname.xiaocan.data.model.MonitorStats
import com.yourname.xiaocan.data.model.ServiceStatus
import com.yourname.xiaocan.ui.components.EmptyHint
import com.yourname.xiaocan.ui.components.IconBadge
import com.yourname.xiaocan.ui.components.SettingsCard
import com.yourname.xiaocan.ui.components.StatusPill
import com.yourname.xiaocan.ui.components.TnumStyle
import com.yourname.xiaocan.ui.theme.xiaoChanColors
import kotlinx.coroutines.delay

private val LOG_LINE_REGEX = Regex("""^\[(\d{2}:\d{2}:\d{2})]\s*(.*)$""")

@Composable
fun DashScreen(
    state: DashboardUiState,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onShowHistory: () -> Unit,
    onClearLogs: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        DashHeader(
            historyCount = state.pushHistory.size,
            onShowHistory = onShowHistory,
        )

        UnifiedMonitorHeroCard(
            state = state,
            onStart = onStart,
            onStop = onStop,
        )

        TimelineFeedCard(
            logs = state.logs,
            onClear = onClearLogs,
        )

        Spacer(Modifier.height(14.dp))
    }
}

@Composable
private fun DashHeader(
    historyCount: Int,
    onShowHistory: () -> Unit,
) {
    val xc = MaterialTheme.xiaoChanColors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 14.dp, start = 2.dp, end = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(Brush.linearGradient(listOf(xc.heroStart, xc.heroEnd))),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "蚕",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
            }
            Spacer(Modifier.width(9.dp))
            Text(
                text = "小蚕监控",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.2).sp,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }
        Surface(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .clickable(onClick = onShowHistory),
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Row(
                modifier = Modifier.padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "推送记录",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(6.dp))
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Text(
                        text = historyCount.toString(),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = TnumStyle,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
            }
        }
    }
}

/**
 * 一体化监控主卡：
 * 运行中呈现明亮清透青碧渐变 + 内嵌半透白玻璃 4 列指标条；
 * 休息中呈现精致细边纯白卡 + 柔和瓷灰 4 列指标条。
 * 彻底取代 v424 的 4 色 Bento 拼盘，同时具备精品 App 的层次与光泽。
 */
@Composable
private fun UnifiedMonitorHeroCard(
    state: DashboardUiState,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    val xc = MaterialTheme.xiaoChanColors
    val animatePulse = state.isRunning || state.status == ServiceStatus.Starting
    val pulseTransition = rememberInfiniteTransition(label = "statusPulse")
    val pulseScale by pulseTransition.animateFloat(
        initialValue = 0.55f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulseScale",
    )

    if (state.isRunning) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            shadowElevation = 0.dp,
            tonalElevation = 0.dp,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.linearGradient(
                            colors = listOf(xc.heroStart, xc.heroMid, xc.heroEnd)
                        )
                    ),
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 30.dp, y = (-30).dp)
                        .size(120.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.12f)),
                )

                Column(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier.size(18.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (animatePulse) {
                                        Box(
                                            modifier = Modifier
                                                .size((18 * pulseScale).dp)
                                                .clip(CircleShape)
                                                .background(Color.White.copy(alpha = 0.34f)),
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(Color.White),
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "监控守护中",
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                )
                            }
                            Surface(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .clickable(onClick = onStop),
                                shape = RoundedCornerShape(50),
                                color = Color.White.copy(alpha = 0.22f),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Filled.Stop,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        "暂停监控",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                    )
                                }
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Filled.LocationOn,
                                contentDescription = null,
                                tint = Color.White.copy(alpha = 0.88f),
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = state.currentLocation.ifBlank { "正在定位监控点..." },
                                fontSize = 12.5.sp,
                                color = Color.White.copy(alpha = 0.92f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (state.status.label.isNotBlank() && state.status != ServiceStatus.Running) {
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "· ${state.status.label}",
                                    fontSize = 11.5.sp,
                                    color = Color.White.copy(alpha = 0.82f),
                                )
                            }
                        }
                    }

                    // 卡内一体半透白玻璃 4 列数据条
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                        shape = RoundedCornerShape(14.dp),
                        color = Color.White.copy(alpha = 0.16f),
                    ) {
                        StatsStrip(stats = state.stats, onHero = true)
                    }
                }
            }
        }
    } else {
        val (badgeFg, badgeBg) = when (state.status) {
            ServiceStatus.IpBlocked,
            is ServiceStatus.Error -> MaterialTheme.colorScheme.error to MaterialTheme.colorScheme.errorContainer
            ServiceStatus.NoLocation,
            ServiceStatus.Waiting -> xc.warning to xc.warningContainer
            else -> MaterialTheme.colorScheme.onSurfaceVariant to MaterialTheme.colorScheme.surfaceContainerLow
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconBadge(
                        icon = Icons.Filled.PlayArrow,
                        tint = MaterialTheme.colorScheme.primary,
                        bg = MaterialTheme.colorScheme.primaryContainer,
                        size = 40.dp,
                        iconSize = 21.dp,
                        cornerRadius = 13.dp,
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "监控休息中",
                                fontSize = 16.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            if (state.status != ServiceStatus.Idle) {
                                Spacer(Modifier.width(6.dp))
                                StatusPill(text = state.status.label, fg = badgeFg, bg = badgeBg)
                            }
                        }
                        Text(
                            text = state.currentLocation.ifBlank { "开启后将自动留意附近低价活动" },
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Brush.horizontalGradient(listOf(xc.heroStart, xc.heroMid)))
                            .clickable(onClick = onStart)
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "开启监控",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                        )
                    }
                }

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    StatsStrip(stats = state.stats, onHero = false)
                }
            }
        }
    }
}

@Composable
private fun StatsStrip(stats: MonitorStats, onHero: Boolean) {
    val xc = MaterialTheme.xiaoChanColors
    val dividerColor = if (onHero) Color.White.copy(alpha = 0.2f) else MaterialTheme.colorScheme.outlineVariant
    val labelColor = if (onHero) Color.White.copy(alpha = 0.82f) else MaterialTheme.colorScheme.onSurfaceVariant

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 11.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatCell(
            label = "发现活动",
            value = stats.promoCount,
            valueColor = if (onHero) Color.White else MaterialTheme.colorScheme.onSurface,
            labelColor = labelColor,
            modifier = Modifier.weight(1f),
        )
        StatDivider(dividerColor)
        StatCell(
            label = "符合条件",
            value = stats.goodCount,
            valueColor = if (onHero) Color.White
            else if (stats.goodCount > 0) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurface,
            labelColor = labelColor,
            modifier = Modifier.weight(1f),
        )
        StatDivider(dividerColor)
        StatCell(
            label = "已推送",
            value = stats.pushCount,
            valueColor = if (onHero) Color.White else MaterialTheme.colorScheme.onSurface,
            labelColor = labelColor,
            modifier = Modifier.weight(1f),
        )
        StatDivider(dividerColor)
        StatCell(
            label = "已抢订单",
            value = stats.grabbedCount,
            valueColor = if (onHero) Color.White
            else if (stats.grabbedCount > 0) xc.priceAccent
            else MaterialTheme.colorScheme.onSurface,
            labelColor = labelColor,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun StatCell(
    label: String,
    value: Int,
    valueColor: Color,
    labelColor: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = value.toString(),
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            style = TnumStyle,
            color = valueColor,
        )
        Text(
            text = label,
            fontSize = 11.sp,
            color = labelColor,
        )
    }
}

@Composable
private fun StatDivider(color: Color) {
    Box(
        modifier = Modifier
            .width(0.5.dp)
            .height(22.dp)
            .background(color)
    )
}

@Composable
private fun TimelineFeedCard(logs: List<String>, onClear: () -> Unit) {
    val xc = MaterialTheme.xiaoChanColors
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    val recentLogs = remember(logs) { logs.takeLast(40).asReversed() }

    SettingsCard(
        cornerRadius = 20.dp,
        contentPadding = PaddingValues(16.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "近期动态",
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (logs.isNotEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "${logs.size} 条",
                        fontSize = 11.5.sp,
                        style = TnumStyle,
                        color = xc.mutedInk,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = {
                        if (logs.isNotEmpty()) {
                            clipboard.setText(AnnotatedString(logs.takeLast(40).joinToString("\n")))
                            copied = true
                        }
                    },
                    enabled = logs.isNotEmpty(),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.height(28.dp),
                ) {
                    Icon(
                        if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(13.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(if (copied) "已复制" else "复制", fontSize = 12.sp)
                }
                TextButton(
                    onClick = onClear,
                    enabled = logs.isNotEmpty(),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.height(28.dp),
                ) {
                    Icon(
                        Icons.Filled.DeleteOutline,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = if (logs.isNotEmpty()) MaterialTheme.colorScheme.onSurfaceVariant
                        else xc.mutedInk.copy(alpha = 0.4f),
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(
                        "清空",
                        fontSize = 12.sp,
                        color = if (logs.isNotEmpty()) MaterialTheme.colorScheme.onSurfaceVariant
                        else xc.mutedInk.copy(alpha = 0.4f),
                    )
                }
            }
        }

        if (recentLogs.isEmpty()) {
            EmptyHint(
                title = "还没有新动态",
                subtitle = "开启监控后，抓取和抢单动态会按时间线记录在这里",
                icon = Icons.Filled.AutoAwesome,
            )
        } else {
            Column(modifier = Modifier.fillMaxWidth()) {
                recentLogs.forEachIndexed { index, raw ->
                    val (time, body) = parseLogLine(raw)
                    TimelineLogRow(
                        time = time,
                        body = body,
                        isLatest = index == 0,
                        showLineBelow = index < recentLogs.lastIndex,
                    )
                }
            }
        }
    }
}

private fun parseLogLine(raw: String): Pair<String?, String> {
    val trimmed = raw.trim()
    val match = LOG_LINE_REGEX.matchEntire(trimmed)
    return if (match != null) {
        match.groupValues[1] to match.groupValues[2]
    } else {
        null to trimmed
    }
}

@Composable
private fun TimelineLogRow(
    time: String?,
    body: String,
    isLatest: Boolean,
    showLineBelow: Boolean,
) {
    val xc = MaterialTheme.xiaoChanColors
    val isError = body.contains("❌") || body.contains("失败") || body.contains("错误") || body.contains("异常")
    val isSuccess = body.contains("✅") || body.contains("成功")
    val isWarn = body.contains("⏰") || body.contains("⏱") || body.contains("⚠️")

    val dotColor: Color = when {
        isError -> MaterialTheme.colorScheme.error
        isSuccess -> xc.success
        isWarn -> xc.warning
        isLatest -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.outline
    }

    val textColor: Color = when {
        isError -> MaterialTheme.colorScheme.error
        isLatest -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
    ) {
        // 左侧垂直时间轴圆点 + 连线
        Column(
            modifier = Modifier
                .width(16.dp)
                .fillMaxHeight(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(4.dp))
            Box(
                modifier = Modifier.size(14.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (isLatest) {
                    Box(
                        modifier = Modifier
                            .size(14.dp)
                            .clip(CircleShape)
                            .background(dotColor.copy(alpha = 0.22f)),
                    )
                }
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
            }
            if (showLineBelow) {
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .weight(1f)
                        .padding(top = 3.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant)
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Row(
            modifier = Modifier
                .weight(1f)
                .padding(bottom = if (showLineBelow) 14.dp else 2.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Text(
                text = body,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                fontWeight = if (isLatest) FontWeight.Medium else FontWeight.Normal,
                color = textColor,
                modifier = Modifier.weight(1f),
            )
            if (time != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = time,
                    fontSize = 11.sp,
                    style = TnumStyle,
                    color = xc.mutedInk,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}
