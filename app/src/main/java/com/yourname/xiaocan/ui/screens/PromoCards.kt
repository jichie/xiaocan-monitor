package com.yourname.xiaocan.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.LocalOffer
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yourname.xiaocan.data.db.PendingGrabEntity
import com.yourname.xiaocan.data.model.StorePromotion
import com.yourname.xiaocan.ui.components.EmptyHint
import com.yourname.xiaocan.ui.components.PageHeader
import com.yourname.xiaocan.ui.components.PlatformTag
import com.yourname.xiaocan.ui.components.SettingsCard
import com.yourname.xiaocan.ui.components.StatusPill
import com.yourname.xiaocan.ui.components.StoreAvatar
import com.yourname.xiaocan.ui.components.TnumStyle
import com.yourname.xiaocan.ui.theme.xiaoChanColors
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PromoListPage(
    promos: List<StorePromotion>,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onGrab: (StorePromotion) -> Unit,
    onLongPress: (StorePromotion) -> Unit,
    onGrabLongPress: (StorePromotion) -> Unit,
    grabbingId: String,
) {
    val clipboardManager = LocalClipboardManager.current
    var copiedId by remember { mutableStateOf("") }
    var selectedPlatform by rememberSaveable { mutableStateOf("全部") }
    var sortIndex by rememberSaveable { mutableIntStateOf(0) } // 0=实付最低, 1=距离最近, 2=库存最多

    LaunchedEffect(copiedId) {
        if (copiedId.isNotEmpty()) {
            delay(1500)
            copiedId = ""
        }
    }

    // 数据清洗：剔除异常项，避免渲染崩溃
    val safePromos = remember(promos) {
        promos.mapNotNull { p ->
            if (p.name.isBlank() || p.pid.isBlank()) return@mapNotNull null
            if (!p.net.isFinite() || p.net < 0) p.copy(net = 0.0) else p
        }.distinctBy { "${it.pid}|${it.platform}|${it.promotionId}" }
    }

    val displayedPromos = remember(safePromos, selectedPlatform, sortIndex) {
        val filtered = if (selectedPlatform == "全部") safePromos
        else safePromos.filter { it.platform == selectedPlatform }
        when (sortIndex) {
            1 -> filtered.sortedBy { it.distance }
            2 -> filtered.sortedByDescending { it.stock }
            else -> filtered.sortedBy { it.net }
        }
    }

    val sortLabel = when (sortIndex) {
        1 -> "距离最近"
        2 -> "库存最多"
        else -> "实付最低"
    }

    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp),
        ) {
            Spacer(Modifier.height(10.dp))
            PageHeader(
                title = "精选活动",
                trailing = "点按复制 · 长按预约 · 长按抢单用红包",
                actions = {
                    IconButton(
                        onClick = onRefresh,
                        enabled = !isRefreshing,
                        modifier = Modifier.size(34.dp),
                    ) {
                        if (isRefreshing) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = "刷新", Modifier.size(19.dp))
                        }
                    }
                }
            )

            if (safePromos.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    listOf("全部", "美团", "饿了么", "京东").forEach { plat ->
                        SoftPillChip(
                            label = plat,
                            selected = selectedPlatform == plat,
                            onClick = { selectedPlatform = plat },
                        )
                    }
                    SoftPillChip(
                        label = sortLabel,
                        selected = false,
                        icon = Icons.Filled.SwapVert,
                        onClick = { sortIndex = (sortIndex + 1) % 3 },
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            when {
                safePromos.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    EmptyHint(
                        title = "暂无符合条件的活动",
                        subtitle = "点击右上角刷新或下拉获取最新活动",
                        icon = Icons.Filled.LocalOffer,
                    )
                }
                displayedPromos.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    EmptyHint(
                        title = "当前平台暂无活动",
                        subtitle = "可切回「全部」查看其他平台活动",
                        icon = Icons.Filled.LocalOffer,
                    )
                }
                else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(11.dp)) {
                    items(
                        items = displayedPromos,
                        key = { "${it.pid}|${it.platform}|${it.promotionId}" },
                    ) { promo ->
                        PromoCard(
                            promo = promo,
                            isCopied = copiedId == promo.pid,
                            isGrabbing = grabbingId == promo.pid,
                            onCopy = {
                                clipboardManager.setText(AnnotatedString(promo.name))
                                copiedId = promo.pid
                            },
                            onLongPress = { onLongPress(promo) },
                            onGrab = { onGrab(promo) },
                            onGrabLongPress = { onGrabLongPress(promo) },
                        )
                    }
                    item { Spacer(Modifier.height(20.dp)) }
                }
            }
        }
    }
}

@Composable
private fun SoftPillChip(
    label: String,
    selected: Boolean,
    icon: ImageVector? = null,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(50),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.colorScheme.surface,
        shadowElevation = if (selected) 0.dp else 0.75.dp,
        tonalElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(13.dp),
                )
                Spacer(Modifier.width(4.dp))
            }
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PromoCard(
    promo: StorePromotion,
    isCopied: Boolean,
    isGrabbing: Boolean,
    onCopy: () -> Unit,
    onLongPress: () -> Unit,
    onGrab: () -> Unit,
    onGrabLongPress: () -> Unit = {},
) {
    val xc = MaterialTheme.xiaoChanColors
    SettingsCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = onCopy, onLongClick = onLongPress),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StoreAvatar(
                iconUrl = promo.icon,
                fallbackChar = promo.name.take(1).ifBlank { "店" },
                size = 48.dp,
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        promo.name,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (isCopied) {
                        Spacer(Modifier.width(6.dp))
                        StatusPill(
                            text = "已复制",
                            fg = xc.success,
                            bg = xc.successContainer,
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PlatformTag(promo.platform)
                    Spacer(Modifier.width(7.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        val noReview = promo.feedbackShort == "无需评价"
                        Text(
                            text = buildAnnotatedString {
                                append("满${trimAmount(promo.orderAmount)}返${trimAmount(promo.rebate)} · ")
                                withStyle(
                                    SpanStyle(
                                        color = if (noReview) xc.success else MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontWeight = if (noReview) FontWeight.Medium else FontWeight.Normal,
                                    )
                                ) {
                                    append(promo.feedbackShort)
                                }
                            },
                            fontSize = 12.sp,
                            style = TnumStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "余 ${promo.stock}",
                                fontSize = 12.sp,
                                fontWeight = if (promo.stock <= 2) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (promo.stock <= 2) xc.warning else xc.mutedInk,
                                style = TnumStyle,
                            )
                            Text(
                                text = " · ${formatDistanceText(promo.distance)} · ${promo.startTime}",
                                fontSize = 12.sp,
                                color = xc.mutedInk,
                                style = TnumStyle,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(
                modifier = Modifier.widthIn(min = 60.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    "¥${promo.net}",
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    style = TnumStyle,
                    color = xc.priceAccent,
                )
                Spacer(Modifier.height(4.dp))
                if (isGrabbing) {
                    Box(
                        modifier = Modifier
                            .width(54.dp)
                            .height(28.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    }
                } else {
                    // 抢单按钮：普通点击=直接抢单（不带红包）；长按=弹红包选择后抢单。
                    val grabEnabled = promo.promotionId != 0L && promo.platformType != 0 && promo.stock > 0
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(
                                if (grabEnabled) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceVariant
                            )
                            .combinedClickable(
                                enabled = grabEnabled,
                                onClick = onGrab,
                                onLongClick = onGrabLongPress,
                            )
                            .padding(horizontal = 14.dp, vertical = 5.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "抢单",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (grabEnabled) MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun PendingGrabListPage(
    pendingGrabs: List<PendingGrabEntity>,
    onRemove: (PendingGrabEntity) -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp),
    ) {
        Spacer(Modifier.height(10.dp))
        PageHeader(title = "待抢列表", trailing = "${pendingGrabs.size} 个")
        Spacer(Modifier.height(10.dp))

        var copiedGrabId by remember { mutableStateOf<Long?>(null) }
        LaunchedEffect(copiedGrabId) {
            if (copiedGrabId != null) {
                delay(1500)
                copiedGrabId = null
            }
        }

        if (pendingGrabs.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                EmptyHint(
                    title = "暂无待抢订单",
                    subtitle = "长按活动列表中的活动即可添加",
                    icon = Icons.Filled.AccessTime,
                )
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(11.dp)) {
                items(pendingGrabs, key = { it.id }) { grab ->
                    PendingGrabCard(
                        grab = grab,
                        isCopied = copiedGrabId == grab.id,
                        onCopy = { copiedGrabId = grab.id },
                        onRemove = { onRemove(grab) },
                    )
                }
                item { Spacer(Modifier.height(20.dp)) }
            }
        }
    }
}

@Composable
private fun PendingGrabCard(
    grab: PendingGrabEntity,
    isCopied: Boolean,
    onCopy: () -> Unit,
    onRemove: () -> Unit,
) {
    val xc = MaterialTheme.xiaoChanColors
    val clipboardManager = LocalClipboardManager.current
    val isStockLow = grab.stock == 1
    val containerColor = if (grab.grabbed) {
        MaterialTheme.colorScheme.surfaceContainerLow
    } else {
        MaterialTheme.colorScheme.surface
    }

    SettingsCard(
        containerColor = containerColor,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable {
                    clipboardManager.setText(AnnotatedString(grab.name))
                    onCopy()
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StoreAvatar(
                iconUrl = grab.icon,
                fallbackChar = grab.name.take(1).ifBlank { "店" },
                size = 48.dp,
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        grab.name,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (isCopied) {
                        Spacer(Modifier.width(6.dp))
                        StatusPill("已复制", xc.success, xc.successContainer)
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PlatformTag(grab.platform)
                    Spacer(Modifier.width(7.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "实付 ¥${grab.net} · 余 ${grab.stock}",
                            fontSize = 12.sp,
                            style = TnumStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = if (grab.useAdvance) "${advanceTimeText(grab.startTime)} 超前报名"
                                else "${grab.startTime} 开抢",
                                fontSize = 12.sp,
                                style = TnumStyle,
                                color = xc.mutedInk,
                            )
                            if (grab.grabbed) {
                                StatusPill(
                                    "已抢",
                                    MaterialTheme.colorScheme.primary,
                                    MaterialTheme.colorScheme.primaryContainer,
                                )
                            } else {
                                if (grab.useAdvance) {
                                    StatusPill(
                                        "超前券",
                                        MaterialTheme.colorScheme.tertiary,
                                        MaterialTheme.colorScheme.tertiaryContainer,
                                    )
                                }
                                if (isStockLow) {
                                    StatusPill("库存紧张", xc.warning, xc.warningContainer)
                                }
                            }
                        }
                    }
                }
            }
            if (!grab.grabbed) {
                Spacer(Modifier.width(8.dp))
                TextButton(
                    onClick = onRemove,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text("取消", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}
