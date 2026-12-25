package com.yourname.xiaocan.ui.screens

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ConfirmationNumber
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.Redeem
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import com.yourname.xiaocan.data.api.AccountApi
import com.yourname.xiaocan.data.api.RedPack
import com.yourname.xiaocan.data.api.UserCard
import com.yourname.xiaocan.data.api.XiaochanApi
import com.yourname.xiaocan.data.model.AppConfig
import com.yourname.xiaocan.ui.components.HairlineDivider
import com.yourname.xiaocan.ui.components.IconBadge
import com.yourname.xiaocan.ui.components.InfoBanner
import com.yourname.xiaocan.ui.components.PriceText
import com.yourname.xiaocan.ui.components.StatusPill
import com.yourname.xiaocan.ui.components.TnumStyle
import com.yourname.xiaocan.ui.theme.xiaoChanColors
import com.yourname.xiaocan.ui.viewmodel.MineUiState
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 「我的」页：账号信息 / 蚕豆与提现 / 统一资产功能分组（卡券 · 红包 · 提现记录）。
 * 金额口径：蚕豆/提现/红包均为「分」，展示统一 /100 两位小数，不带货币符号。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MineScreen(
    cfg: AppConfig,
    state: MineUiState,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onWithdraw: () -> Unit,
    onToggleWithdrawSection: () -> Unit,
) {
    var showCardDetail by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    // 记下进入组合时的 tick，只有「组合期间 tick 真正变化」才弹；切 tab 回来不再重播。
    // 本页组合期不做任何自动 refresh——刷新入口仅 MineViewModel.init + PullToRefreshBox。
    val tickAtEntry = remember { state.snackbarTick }
    LaunchedEffect(state.snackbarTick) {
        if (state.snackbarTick > 0 &&
            state.snackbarTick != tickAtEntry &&
            !state.snackbarMessage.isNullOrEmpty()
        ) {
            snackbarHostState.showSnackbar(state.snackbarMessage)
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = onRefresh,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (state.loading) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp)
                            .clip(RoundedCornerShape(4.dp)),
                    )
                }
                if (state.authMissing) {
                    InfoBanner(
                        text = "未配置登录凭证：请切到「设置」页填写 token / userId / silkId，保存后回到本页下拉刷新",
                        fg = MaterialTheme.colorScheme.error,
                        bg = MaterialTheme.colorScheme.errorContainer,
                        icon = Icons.Filled.ErrorOutline,
                    )
                }

                ProfileHeader(cfg, state)
                SilkHeroCard(state, onWithdraw)

                // 统一纯白圆角功能分组卡：将卡券 / 红包 / 提现记录收入同一容器，精致不割裂
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateContentSize(),
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        CardsRowSection(state, onShowDetail = { showCardDetail = true })
                        HairlineDivider(startIndent = 64.dp)
                        RedPackRowSection(state)
                        HairlineDivider(startIndent = 64.dp)
                        WithdrawHistorySection(state, onToggleWithdrawSection)
                    }
                }

                Spacer(Modifier.height(14.dp))
            }
        }
    }

    if (showCardDetail) {
        CardDetailSheet(cards = state.cards.orEmpty(), onDismiss = { showCardDetail = false })
    }
}

// ── 账号信息 ──

@Composable
private fun ProfileHeader(cfg: AppConfig, state: MineUiState) {
    val xc = MaterialTheme.xiaoChanColors
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val avatar = state.account?.avatar.orEmpty()
            val nick = (state.account?.nickname ?: "蚕").trim().ifEmpty { "蚕" }
            val avatarMod = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape)

            if (avatar.isBlank()) {
                AvatarPlaceholder(nick, avatarMod)
            } else {
                val ctx = LocalContext.current
                SubcomposeAsyncImage(
                    model = ImageRequest.Builder(ctx)
                        .data(XiaochanApi.normalizeIcon(avatar))
                        .crossfade(true)
                        .build(),
                    contentDescription = "头像",
                    contentScale = ContentScale.Crop,
                    modifier = avatarMod,
                    loading = { AvatarPlaceholder(nick, Modifier.fillMaxSize()) },
                    error = { AvatarPlaceholder(nick, Modifier.fillMaxSize()) },
                )
            }
            Spacer(Modifier.width(13.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        state.account?.nickname ?: "蚕友",
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    val vip = state.account?.vipLevel ?: 0
                    if (vip > 0) {
                        Spacer(Modifier.width(8.dp))
                        StatusPill(
                            text = "Lv$vip 会员",
                            fg = xc.warning,
                            bg = xc.warningContainer,
                        )
                    }
                }
                Spacer(Modifier.height(3.dp))
                if (cfg.silkId != 0 || cfg.userId.isNotBlank()) {
                    Text(
                        "silk_id ${maskId(cfg.silkId.toString())} · UID ${maskId(cfg.userId)}",
                        fontSize = 12.sp,
                        style = TnumStyle,
                        color = xc.mutedInk,
                    )
                } else {
                    Text(
                        "未登录，请在设置页配置登录凭证",
                        fontSize = 12.sp,
                        color = xc.mutedInk,
                    )
                }
            }
        }
        state.accountError?.let {
            SectionError(message = it)
        }
    }
}

@Composable
private fun AvatarPlaceholder(nick: String, modifier: Modifier = Modifier) {
    Box(
        modifier.background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            nick.take(1),
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
        )
    }
}

// ── 蚕豆资产主卡 ──

@Composable
private fun SilkHeroCard(
    state: MineUiState,
    onWithdraw: () -> Unit,
) {
    val xc = MaterialTheme.xiaoChanColors
    var showWithdrawDialog by remember { mutableStateOf(false) }
    val acc = state.account
    // 蚕豆=返现金额（分），唯一来源 user_info.silk
    val silkFen = acc?.silk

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
                    .offset(x = 28.dp, y = (-26).dp)
                    .size(116.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.12f)),
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "可提现蚕豆",
                            fontSize = 12.sp,
                            color = Color.White.copy(alpha = 0.88f),
                        )
                        if (silkFen != null) {
                            PriceText(
                                amount = fmtFen(silkFen),
                                color = Color.White,
                                showCurrency = false,
                                integerSize = 34.sp,
                                decimalSize = 18.sp,
                            )
                        } else {
                            Text(
                                "—",
                                fontSize = 32.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                            )
                        }
                    }
                    Button(
                        onClick = { showWithdrawDialog = true },
                        enabled = (silkFen ?: 0L) > 0L && !state.withdrawing,
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color.White,
                            contentColor = xc.heroStart,
                            disabledContainerColor = Color.White.copy(alpha = 0.28f),
                            disabledContentColor = Color.White.copy(alpha = 0.7f),
                        ),
                        elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp, pressedElevation = 0.dp),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                        modifier = Modifier.height(36.dp),
                    ) {
                        Text("提现", fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                    }
                }

                if (acc != null) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = Color.White.copy(alpha = 0.22f),
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            if (acc.withdrawing > 0) "提现中 ${fmtFen(acc.withdrawing)}" else "无提现中金额",
                            fontSize = 12.sp,
                            style = TnumStyle,
                            color = Color.White.copy(alpha = 0.9f),
                        )
                        Text(
                            "累计提现 ${fmtFen(acc.withdrawTotal)}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            style = TnumStyle,
                            color = Color.White,
                        )
                    }
                }
            }
        }
    }

    if (showWithdrawDialog) {
        val fen = silkFen ?: 0L
        AlertDialog(
            onDismissRequest = { showWithdrawDialog = false },
            title = { Text("提现确认", fontWeight = FontWeight.SemiBold) },
            text = {
                Text("将提现全部可用蚕豆 ${fmtFen(fen)}，提交后由官方渠道打款，确认继续？")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showWithdrawDialog = false
                        onWithdraw()
                    },
                    enabled = fen > 0L && !state.withdrawing,
                    shape = RoundedCornerShape(50),
                ) { Text("确认提现") }
            },
            dismissButton = {
                TextButton(onClick = { showWithdrawDialog = false }) { Text("取消") }
            },
        )
    }
}

// ── 卡券 ──

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CardsRowSection(state: MineUiState, onShowDetail: () -> Unit) {
    val xc = MaterialTheme.xiaoChanColors
    val hasCards = state.cards?.isNotEmpty() == true
    val num = state.cardNumber?.canUseNumber
    val total = state.cards?.size
    val countText = when {
        num != null && total != null && num != total -> "可用 $num 张（列出 $total）"
        num != null -> "可用 $num 张"
        total != null -> "共 $total 张"
        else -> "—"
    }

    val expiringSoon = state.cardNumber?.expiringSoonNumber ?: 0

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = hasCards, onClick = onShowDetail)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBadge(
                icon = Icons.Filled.ConfirmationNumber,
                tint = MaterialTheme.colorScheme.primary,
                bg = MaterialTheme.colorScheme.primaryContainer,
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("卡券", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        countText,
                        fontSize = 12.sp,
                        style = TnumStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                    if (expiringSoon > 0) {
                        StatusPill(
                            text = "${expiringSoon} 张即将过期",
                            fg = xc.warning,
                            bg = xc.warningContainer,
                            icon = Icons.Filled.Warning,
                            cornerRadius = 6.dp,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 1.5.dp),
                            modifier = Modifier.align(Alignment.CenterVertically),
                        )
                    }
                }
            }
            if (hasCards) {
                Text(
                    "明细",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Icon(
                    Icons.Filled.ChevronRight,
                    contentDescription = "查看卡券明细",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        state.cards?.takeIf { it.isNotEmpty() }?.let { cards ->
            FlowRow(
                modifier = Modifier.padding(start = 48.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                cardGroupSummaries(cards).forEach { summary ->
                    StatusPill(
                        text = summary,
                        fg = MaterialTheme.colorScheme.onSurfaceVariant,
                        bg = MaterialTheme.colorScheme.surfaceContainerLow,
                        cornerRadius = 7.dp,
                    )
                }
            }
        }

        state.cardsError?.let {
            SectionError(message = it)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CardDetailSheet(cards: List<UserCard>, onDismiss: () -> Unit) {
    val xc = MaterialTheme.xiaoChanColors
    val now = remember { System.currentTimeMillis() }
    val grouped = remember(cards) {
        cards.groupBy { if (it.cardId != 0L) it.cardId else it.id }
            .entries.sortedBy { it.key }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.padding(horizontal = 20.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("卡券明细", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text(
                    "共 ${cards.size} 张",
                    fontSize = 12.sp,
                    style = TnumStyle,
                    color = xc.mutedInk,
                )
            }
            Spacer(Modifier.height(10.dp))
            HairlineDivider()

            if (grouped.isEmpty()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(120.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("暂无卡券", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                Column(
                    Modifier
                        .heightIn(max = 440.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    grouped.forEachIndexed { idx, (_, group) ->
                        val c = group.first()
                        val count = group.size
                        val expired = c.expireTime in 1..now
                        val mainColor = if (expired) {
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    c.name.ifBlank {
                                        AccountApi.CARD_TYPE_NAMES[c.type] ?: "未命名券"
                                    },
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = mainColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (count > 1) {
                                    StatusPill(
                                        text = "×$count",
                                        fg = MaterialTheme.colorScheme.onPrimaryContainer,
                                        bg = MaterialTheme.colorScheme.primaryContainer,
                                    )
                                }
                                if (expired) {
                                    Spacer(Modifier.width(6.dp))
                                    StatusPill(
                                        text = "已过期",
                                        fg = MaterialTheme.colorScheme.onSurfaceVariant,
                                        bg = MaterialTheme.colorScheme.surfaceContainerLow,
                                    )
                                }
                            }

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AccountApi.CARD_TYPE_NAMES[c.type]?.let { label ->
                                    StatusPill(
                                        text = label,
                                        fg = MaterialTheme.colorScheme.primary,
                                        bg = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.75f),
                                        cornerRadius = 6.dp,
                                    )
                                }
                                if (c.couponPrice > 0) {
                                    Text(
                                        "面额 ¥${trimZero(c.couponPrice)}",
                                        fontSize = 11.5.sp,
                                        style = TnumStyle,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (c.rebate > 0) {
                                    Text(
                                        "返利 ¥${trimZero(c.rebate)}",
                                        fontSize = 11.5.sp,
                                        style = TnumStyle,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }

                            if (c.desc.isNotBlank()) {
                                Text(
                                    c.desc,
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                if (c.expireTime > 0) "有效期至 ${fmtDate(c.expireTime)}" else "有效期未知",
                                fontSize = 11.sp,
                                style = TnumStyle,
                                color = xc.mutedInk,
                            )
                        }
                        if (idx < grouped.lastIndex) {
                            HairlineDivider()
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

private fun cardGroupSummaries(cards: List<UserCard>): List<String> =
    cards.groupBy { it.type }.map { (type, list) ->
        val label = AccountApi.CARD_TYPE_NAMES[type]
            ?: list.firstOrNull { it.name.isNotBlank() }?.name?.trim()
            ?: "类型$type"
        val n = list.size
        if (n > 1) "$label ×$n" else label
    }

// ── 红包（可展开/收起，默认折叠） ──

@Composable
private fun RedPackRowSection(state: MineUiState) {
    val xc = MaterialTheme.xiaoChanColors
    // 折叠状态用 rememberSaveable：切 tab / 进程重建后保留展开/收起状态，默认折叠
    var expanded by rememberSaveable { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBadge(
                icon = Icons.Filled.Redeem,
                tint = xc.priceAccent,
                bg = xc.softPeachSurface,
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("红包", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    state.redPackNum?.let { "可用 $it 个" } ?: "—",
                    fontSize = 12.sp,
                    style = TnumStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = if (expanded) "收起红包" else "展开红包",
                tint = xc.mutedInk,
                modifier = Modifier.size(19.dp),
            )
        }

        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.65f))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                RedPackGroupTitle("未使用")
                val unused = state.redPacksUnused
                if (!unused.isNullOrEmpty()) {
                    unused.forEach { RedPackRow(it, highlight = true) }
                } else {
                    RedPackEmptyText("暂无可用红包")
                }

                Spacer(Modifier.height(4.dp))
                RedPackGroupTitle("已使用 / 已过期")
                val used = state.redPacksUsed
                if (!used.isNullOrEmpty()) {
                    used.forEach { RedPackRow(it, highlight = false) }
                } else {
                    RedPackEmptyText("暂无已使用红包")
                }

                if (state.redPackNum == null &&
                    state.redPacksUnused == null &&
                    state.redPacksUsed == null &&
                    state.redPackError != null
                ) {
                    SectionError(message = state.redPackError)
                }
            }
        }
    }
}

// ── 提现记录（懒加载，无条数徽标） ──

@Composable
private fun WithdrawHistorySection(state: MineUiState, onToggle: () -> Unit) {
    val xc = MaterialTheme.xiaoChanColors
    val expanded = state.withdrawExpanded

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBadge(
                icon = Icons.Filled.ReceiptLong,
                tint = MaterialTheme.colorScheme.tertiary,
                bg = xc.softSkySurface,
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "提现记录",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    // 条数徽标已删除：只保留标题 + 加载态
                    if (state.withdrawLoading) {
                        Spacer(Modifier.width(8.dp))
                        CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp)
                    }
                }
                Text(
                    "查看近期提现与打款状态",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = if (expanded) "收起提现记录" else "展开提现记录",
                tint = xc.mutedInk,
                modifier = Modifier.size(19.dp),
            )
        }

        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.65f))
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                val list = state.withdraws
                if (list != null && list.isNotEmpty()) {
                    list.forEachIndexed { idx, r ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "蚕豆 ${fmtFen(r.silk)}",
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    style = TnumStyle,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    fmtDateTime(r.createTime),
                                    fontSize = 11.5.sp,
                                    style = TnumStyle,
                                    color = xc.mutedInk,
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (r.mode > 0) {
                                    StatusPill(
                                        text = AccountApi.withdrawChannelName(r.mode),
                                        fg = MaterialTheme.colorScheme.onSurfaceVariant,
                                        bg = MaterialTheme.colorScheme.surface,
                                    )
                                }
                                StatusPill(
                                    text = AccountApi.withdrawStatusName(r.status),
                                    fg = if (r.status == 1) xc.success else MaterialTheme.colorScheme.onSurfaceVariant,
                                    bg = if (r.status == 1) xc.successContainer else MaterialTheme.colorScheme.surface,
                                )
                            }
                        }
                        if (idx < list.lastIndex) {
                            HairlineDivider()
                        }
                    }
                } else if (state.withdrawLoading) {
                    Text(
                        "加载中…",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else if (state.withdrawError == null) {
                    Text(
                        "暂无最近提现记录",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
                state.withdrawError?.let {
                    Box(Modifier.padding(vertical = 6.dp)) {
                        SectionError(message = it)
                    }
                }
            }
        }
    }
}

@Composable
private fun RedPackGroupTitle(title: String) {
    Text(
        title,
        fontSize = 11.5.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 2.dp),
    )
}

@Composable
private fun RedPackEmptyText(text: String) {
    Text(
        text,
        fontSize = 12.sp,
        color = MaterialTheme.xiaoChanColors.mutedInk,
        modifier = Modifier.padding(vertical = 4.dp),
    )
}

@Composable
private fun RedPackRow(p: RedPack, highlight: Boolean) {
    val xc = MaterialTheme.xiaoChanColors
    val mainColor = if (highlight) MaterialTheme.colorScheme.onSurface
    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.42f)
    val subColor = if (highlight) MaterialTheme.colorScheme.onSurfaceVariant else mainColor
    HairlineDivider()
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 7.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (p.icon.isNotBlank()) {
            val ctx = LocalContext.current
            SubcomposeAsyncImage(
                model = ImageRequest.Builder(ctx)
                    .data(XiaochanApi.normalizeIcon(p.icon))
                    .crossfade(true)
                    .build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(8.dp)),
                loading = { RedPackIconPlaceholder() },
                error = { RedPackIconPlaceholder() },
            )
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                p.name.ifBlank { "红包" },
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = mainColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (p.info.isNotBlank()) {
                Text(
                    p.info,
                    fontSize = 11.sp,
                    color = subColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (p.endTime > 0) {
                Text(
                    "至 ${fmtDateTime(p.endTime)}",
                    fontSize = 11.sp,
                    style = TnumStyle,
                    color = subColor,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            "¥${fmtFen(p.rewardNum)}",
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            style = TnumStyle,
            color = if (highlight) xc.priceAccent else mainColor,
        )
    }
}

@Composable
private fun RedPackIconPlaceholder() {
    Box(
        Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Filled.Redeem,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.secondary,
            modifier = Modifier.size(16.dp),
        )
    }
}

// ── 公共小组件 ──

@Composable
private fun SectionError(message: String) {
    InfoBanner(
        text = message,
        fg = MaterialTheme.colorScheme.error,
        bg = MaterialTheme.colorScheme.errorContainer,
        icon = Icons.Filled.ErrorOutline,
    )
}

// ── 格式化工具 ──

/** 账号脱敏：保留首尾各 2 位，中间打码；过短的值原样展示 */
private fun maskId(v: String): String = when {
    v.isBlank() -> "—"
    v.length <= 4 -> v
    else -> v.take(2) + "***" + v.takeLast(2)
}

/** 有效期格式：同年只显示 MM-dd，跨年显示 yyyy-MM-dd；<=0 视为长期/未知 */
private fun fmtDate(ms: Long): String {
    if (ms <= 0) return "长期"
    val cal = Calendar.getInstance().apply { timeInMillis = ms }
    val thisYear = Calendar.getInstance().get(Calendar.YEAR)
    val pattern = if (cal.get(Calendar.YEAR) == thisYear) "MM-dd" else "yyyy-MM-dd"
    return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(ms))
}

/** 提现记录时间：官方 create_time 秒级时间戳（已归一化毫秒）→ yyyy-MM-dd HH:mm */
private fun fmtDateTime(ms: Long): String =
    if (ms <= 0) "—" else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

/**
 * 分 → 两位小数：1400 → "14.00"。官方口径蚕豆（返现金额）/提现金额均为分、
 * 页面按 /100 展示，统一保留两位小数、不带货币符号。
 * 红包金额 reward_num 同为分口径（5 → 0.05），复用本函数后由调用处加 ¥ 前缀。
 */
private fun fmtFen(fen: Long): String = String.format(Locale.getDefault(), "%.2f", fen / 100.0)

/** 金额去尾零：1.50 → 1.5，1.00 → 1（仅卡券面额等无官方分口径的字段使用） */
private fun trimZero(v: Double): String {
    return if (v == v.toLong().toDouble()) v.toLong().toString()
    else String.format(Locale.getDefault(), "%.2f", v).trimEnd('0').trimEnd('.')
}
