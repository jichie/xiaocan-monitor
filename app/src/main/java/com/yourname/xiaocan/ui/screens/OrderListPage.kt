package com.yourname.xiaocan.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yourname.xiaocan.data.api.UserCard
import com.yourname.xiaocan.data.db.GrabbedOrderEntity
import com.yourname.xiaocan.ui.components.EmptyHint
import com.yourname.xiaocan.ui.components.HairlineDivider
import com.yourname.xiaocan.ui.components.InfoBanner
import com.yourname.xiaocan.ui.components.PageHeader
import com.yourname.xiaocan.ui.components.PlatformTag
import com.yourname.xiaocan.ui.components.SettingsCard
import com.yourname.xiaocan.ui.components.SoftTextFieldColors
import com.yourname.xiaocan.ui.components.StatusPill
import com.yourname.xiaocan.ui.components.StoreAvatar
import com.yourname.xiaocan.ui.components.TnumStyle
import com.yourname.xiaocan.ui.theme.xiaoChanColors
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OrderListPage(
    orders: List<GrabbedOrderEntity>,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onFillOrder: (GrabbedOrderEntity, String) -> Unit,
    fillingOrderId: Long? = null,
    onCancelOrder: (GrabbedOrderEntity) -> Unit = {},
    onUseDelayCard: (GrabbedOrderEntity, Int, Int) -> Unit = { _, _, _ -> },
    loadDelayCards: suspend () -> List<UserCard> = { emptyList() },
    onAutoReview: (GrabbedOrderEntity) -> Unit = {},
) {
    val formatter = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    var copiedId by remember { mutableStateOf<Long?>(null) }
    var fillTarget by remember { mutableStateOf<GrabbedOrderEntity?>(null) }
    var cancelTarget by remember { mutableStateOf<GrabbedOrderEntity?>(null) }
    // 长按订单或点右上「⋮」→ 订单操作弹层（延时券 / 取消订单）
    var actionTarget by remember { mutableStateOf<GrabbedOrderEntity?>(null) }

    LaunchedEffect(copiedId) {
        if (copiedId != null) {
            delay(1500)
            copiedId = null
        }
    }

    actionTarget?.let { target ->
        OrderActionSheet(
            order = target,
            loadDelayCards = loadDelayCards,
            onDismiss = { actionTarget = null },
            onUseDelayCard = { cardType, count ->
                actionTarget = null
                onUseDelayCard(target, cardType, count)
            },
            onCancelOrder = {
                actionTarget = null
                cancelTarget = target
            },
        )
    }

    cancelTarget?.let { target ->
        CancelOrderDialog(
            order = target,
            onDismiss = { cancelTarget = null },
            onConfirm = {
                cancelTarget = null
                onCancelOrder(target)
            },
        )
    }

    fillTarget?.let { target ->
        FillOrderDialog(
            order = target,
            isFilling = fillingOrderId == target.promotionOrderId,
            onDismiss = { if (fillingOrderId != target.promotionOrderId) fillTarget = null },
            onSubmit = { platformOrderId ->
                fillTarget = null
                onFillOrder(target, platformOrderId)
            },
        )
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
                title = "已抢订单",
                trailing = "${orders.size} 单 · 长按或点 ⋮ 延时/取消",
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
            Spacer(Modifier.height(10.dp))

            if (orders.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    EmptyHint(
                        title = "暂无已抢订单",
                        subtitle = "点击右上角刷新或下拉从服务器加载",
                        icon = Icons.Filled.ReceiptLong,
                    )
                }
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(11.dp)) {
                    items(orders, key = { it.promotionOrderId }) { order ->
                        OrderCard(
                            order = order,
                            formatter = formatter,
                            isCopied = copiedId == order.promotionOrderId,
                            onCopy = { copiedId = order.promotionOrderId },
                            isFilling = fillingOrderId == order.promotionOrderId,
                            onFillOrder = { fillTarget = order },
                            onLongPressOrder = { actionTarget = order },
                            onAutoReview = { onAutoReview(order) },
                        )
                    }
                    item { Spacer(Modifier.height(20.dp)) }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun OrderCard(
    order: GrabbedOrderEntity,
    formatter: SimpleDateFormat,
    isCopied: Boolean,
    onCopy: () -> Unit,
    isFilling: Boolean = false,
    onFillOrder: () -> Unit = {},
    onLongPressOrder: () -> Unit = {},
    onAutoReview: () -> Unit = {},
) {
    val xc = MaterialTheme.xiaoChanColors
    val clipboardManager = LocalClipboardManager.current

    // 每 30s 刷新一次，让凭证截止倒计时随时间走动
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(30_000)
            value = System.currentTimeMillis()
        }
    }

    val isActive = order.status == 0
    val isTerminal = order.status in listOf(2, 4, 5, 7)
    // 时效：优先使用小蚕服务端下发的真实 timeoutTime 截止时间戳；未同步到时按本地规则估算兜底
    val deadline = when {
        order.timeoutTime > 0 -> order.timeoutTime
        order.voucherSubmitTime > 0 -> order.voucherSubmitTime + 24 * 3600_000L
        else -> order.createTime + 8 * 3600_000L
    }
    val remainingMs = deadline - now
    val deadlineText = remember(deadline) {
        SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(deadline))
    }
    val timeCritical = remainingMs in 1..(2 * 3600_000L)

    val (statusFg, statusBg) = when (order.status) {
        0 -> MaterialTheme.colorScheme.primary to MaterialTheme.colorScheme.primaryContainer
        2 -> xc.success to xc.successContainer
        1, 6, 12 -> xc.warning to xc.warningContainer
        3, 5, 8, 30 -> MaterialTheme.colorScheme.error to MaterialTheme.colorScheme.errorContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant to MaterialTheme.colorScheme.surfaceVariant
    }

    val feedbackShort = when {
        order.rebateConditionStr.contains("无需") -> "无需评价"
        (order.rebateConditionStr.contains("含图") && order.rebateConditionStr.contains("字")) ||
            order.rebateConditionStr.contains("字含图") -> "图文反馈"
        order.rebateConditionStr.contains("含字") -> "文字反馈"
        order.rebateConditionStr.contains("含图") -> "图片反馈"
        else -> ""
    }

    SettingsCard(contentPadding = PaddingValues(15.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = {
                        clipboardManager.setText(AnnotatedString(order.name))
                        onCopy()
                    },
                    onLongClick = onLongPressOrder,
                ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StoreAvatar(
                    iconUrl = order.icon,
                    fallbackChar = order.name.take(1).ifBlank { "店" },
                    size = 48.dp,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            order.name,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (isCopied) {
                            Spacer(Modifier.width(6.dp))
                            StatusPill("已复制", xc.success, xc.successContainer)
                        }
                        Spacer(Modifier.width(6.dp))
                        StatusPill(orderStatusText(order.status), statusFg, statusBg)
                        Spacer(Modifier.width(2.dp))
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .clickable(onClick = onLongPressOrder),
                            contentAlignment = Alignment.CenterEnd,
                        ) {
                            Icon(
                                Icons.Filled.MoreVert,
                                contentDescription = "订单操作",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PlatformTag(order.platform)
                        val noReview = feedbackShort == "无需评价"
                        Text(
                            text = buildAnnotatedString {
                                append("满 ${order.orderAmount.toInt()} 返 ${order.cashbackAmount.toInt()}")
                                if (feedbackShort.isNotEmpty()) {
                                    append(" · ")
                                    withStyle(
                                        SpanStyle(
                                            color = if (noReview) xc.success else MaterialTheme.colorScheme.onSurfaceVariant,
                                            fontWeight = if (noReview) FontWeight.Medium else FontWeight.Normal,
                                        )
                                    ) {
                                        append(feedbackShort)
                                    }
                                }
                            },
                            fontSize = 12.sp,
                            style = TnumStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            val (bannerFg, infoBg) = if (isActive) {
                when {
                    remainingMs <= 0L -> MaterialTheme.colorScheme.error to MaterialTheme.colorScheme.errorContainer
                    timeCritical -> xc.warning to xc.warningContainer
                    order.voucherSubmitTime > 0 -> MaterialTheme.colorScheme.primary to xc.softMintSurface
                    else -> MaterialTheme.colorScheme.onSurfaceVariant to MaterialTheme.colorScheme.surfaceContainerLow
                }
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant to MaterialTheme.colorScheme.surfaceContainerLow
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = infoBg,
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "单号 ${order.orderIdStr.ifEmpty { order.promotionOrderId.toString() }}",
                            fontSize = 11.sp,
                            style = TnumStyle,
                            color = if (isActive) bannerFg.copy(alpha = 0.85f) else xc.mutedInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            formatter.format(Date(order.createTime)),
                            fontSize = 11.sp,
                            style = TnumStyle,
                            color = if (isActive) bannerFg.copy(alpha = 0.85f) else xc.mutedInk,
                        )
                    }

                    if (isActive) {
                        HairlineDivider()
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Icon(
                                    Icons.Filled.AccessTime,
                                    contentDescription = null,
                                    tint = bannerFg,
                                    modifier = Modifier.size(14.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = if (order.voucherSubmitTime > 0) "已提交单号 · 截止 $deadlineText"
                                    else "凭证截止 $deadlineText",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = bannerFg,
                                    style = TnumStyle,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = formatRemainingDuration(remainingMs),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = bannerFg,
                                style = TnumStyle,
                            )
                        }
                    }
                }
            }
        }

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FilledTonalButton(
                onClick = onAutoReview,
                modifier = Modifier
                    .weight(1f)
                    .height(38.dp),
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            ) {
                Text("提交凭证", fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
            Button(
                onClick = onFillOrder,
                enabled = !isFilling,
                modifier = Modifier
                    .weight(1f)
                    .height(38.dp),
                shape = RoundedCornerShape(50),
                colors = if (isTerminal) {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    ButtonDefaults.buttonColors()
                },
                elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp, pressedElevation = 0.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            ) {
                if (isFilling) {
                    CircularProgressIndicator(
                        Modifier.size(15.dp),
                        strokeWidth = 1.8.dp,
                        color = if (isTerminal) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.onPrimary,
                    )
                } else {
                    Text("填单号", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun FillOrderDialog(
    order: GrabbedOrderEntity,
    isFilling: Boolean,
    onDismiss: () -> Unit,
    onSubmit: (String) -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    var input by remember(order.promotionOrderId) { mutableStateOf("") }
    val feedbackHint = when {
        order.rebateConditionStr.contains("无需") -> "无需评价 · 提交单号即可"
        else -> "需图文反馈 · 提交单号后可点「提交凭证」自动审核"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("填写外卖订单号", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PlatformTag(order.platform)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        order.name,
                        fontWeight = FontWeight.Medium,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                InfoBanner(
                    text = feedbackHint,
                    fg = MaterialTheme.colorScheme.primary,
                    bg = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                    icon = Icons.Filled.Info,
                )
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.trim() },
                    enabled = !isFilling,
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = SoftTextFieldColors(),
                    label = { Text("外卖平台订单号") },
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                val clipText = clipboard.getText()?.text?.replace(Regex("\\s+"), "").orEmpty()
                                if (clipText.isNotEmpty()) input = clipText
                            },
                            enabled = !isFilling,
                        ) {
                            Icon(
                                Icons.Filled.ContentPaste,
                                contentDescription = "粘贴订单号",
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "在外卖平台下单后填订单号提交即可（至少 10 位）",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSubmit(input) },
                enabled = !isFilling && input.length >= 10,
                shape = RoundedCornerShape(50),
            ) {
                Text("提交")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isFilling) {
                Text("取消")
            }
        }
    )
}

@Composable
private fun CancelOrderDialog(
    order: GrabbedOrderEntity,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                Icons.Filled.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(26.dp),
            )
        },
        title = { Text("取消订单", fontWeight = FontWeight.SemiBold) },
        text = {
            Text(
                "确定要取消「${order.name}」的报名吗？\n\n已消耗的券不会返还，取消后无法参与该活动返利。",
                fontSize = 13.sp,
                lineHeight = 19.sp,
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                shape = RoundedCornerShape(50),
            ) {
                Text("确定取消")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("再想想")
            }
        }
    )
}
