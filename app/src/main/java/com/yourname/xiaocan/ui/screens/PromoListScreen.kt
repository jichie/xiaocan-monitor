package com.yourname.xiaocan.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yourname.xiaocan.data.api.RedPack
import com.yourname.xiaocan.data.api.UserCard
import com.yourname.xiaocan.data.db.GrabbedOrderEntity
import com.yourname.xiaocan.data.db.PendingGrabEntity
import com.yourname.xiaocan.data.model.StorePromotion
import com.yourname.xiaocan.ui.components.AmbientBackdrop
import com.yourname.xiaocan.ui.components.TnumStyle
import com.yourname.xiaocan.ui.theme.xiaoChanColors
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PromoListScreen(
    promos: List<StorePromotion>,
    grabbedOrders: List<GrabbedOrderEntity>,
    pendingGrabs: List<PendingGrabEntity>,
    isRefreshing: Boolean,
    isRefreshingOrders: Boolean,
    onRefresh: () -> Unit,
    onRefreshOrders: () -> Unit,
    onGrab: (StorePromotion) -> Unit,
    /** 长按抢单按钮选红包后的抢单（redPackId=null 表示不使用红包） */
    onGrabWithRedPack: (StorePromotion, Long?) -> Unit = { _, _ -> },
    /** 拉取可用红包（unused_items），失败抛异常 */
    loadRedPacks: suspend () -> List<RedPack> = { emptyList() },
    /** 新增预约抢单（useAdvance=是否用超前券，redPackId=预约时使用的红包，null=不使用） */
    onAddPendingGrab: (StorePromotion, Boolean, Long?) -> Unit,
    onRemovePendingGrab: (PendingGrabEntity) -> Unit,
    grabbingId: String = "",
    onFillOrder: (GrabbedOrderEntity, String) -> Unit = { _, _ -> },
    fillingOrderId: Long? = null,
    onCancelOrder: (GrabbedOrderEntity) -> Unit = {},
    /** 使用延时券（cardType: 2=延时券 4=当日延时券，count=张数），成功后由 VM 刷新订单列表 */
    onUseDelayCard: (GrabbedOrderEntity, Int, Int) -> Unit = { _, _, _ -> },
    /** 拉取可用延时券（复用「我的-卡券」GetUserCardList，过滤 type 2/4），失败抛异常 */
    loadDelayCards: suspend () -> List<UserCard> = { emptyList() },
    onAutoReview: (GrabbedOrderEntity) -> Unit = {},
) {
    val pagerState = rememberPagerState(pageCount = { 3 })
    val coroutineScope = rememberCoroutineScope()

    val promoCount = remember(promos) {
        promos.count { it.name.isNotBlank() && it.pid.isNotBlank() }
    }
    val pendingCount = remember(pendingGrabs) {
        pendingGrabs.count { !it.grabbed }
    }
    val tabs = listOf(
        "活动" to promoCount,
        "订单" to grabbedOrders.size,
        "待抢" to pendingCount,
    )

    var dialogPromo by remember { mutableStateOf<StorePromotion?>(null) }
    var redPackPromo by remember { mutableStateOf<StorePromotion?>(null) }

    // 长按「抢单」按钮 → 红包选择弹层（选中后立即用该红包抢单）
    redPackPromo?.let { promo ->
        RedPackSheet(
            promo = promo,
            loadRedPacks = loadRedPacks,
            onDismiss = { redPackPromo = null },
            onPick = { redPackId ->
                redPackPromo = null
                onGrabWithRedPack(promo, redPackId)
            },
        )
    }

    // 长按活动卡片 → 预约抢单弹窗
    dialogPromo?.let { promo ->
        PendingGrabDialog(
            promo = promo,
            loadRedPacks = loadRedPacks,
            onDismiss = { dialogPromo = null },
            onConfirm = { useAdvance, redPackId ->
                onAddPendingGrab(promo, useAdvance, redPackId)
                dialogPromo = null
            },
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        AmbientBackdrop()

        Column(Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp),
            ) {
                Spacer(Modifier.height(14.dp))
                Text(
                    text = "活动中心",
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.3).sp,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Spacer(Modifier.height(12.dp))
                SegmentedSubTabBar(
                    tabs = tabs,
                    selectedIndex = pagerState.currentPage,
                    onSelect = { idx -> coroutineScope.launch { pagerState.animateScrollToPage(idx) } },
                )
            }

            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                beyondViewportPageCount = 2,
            ) { page ->
                when (page) {
                    0 -> PromoListPage(
                        promos = promos,
                        isRefreshing = isRefreshing,
                        onRefresh = onRefresh,
                        onGrab = onGrab,
                        onLongPress = { dialogPromo = it },
                        onGrabLongPress = { redPackPromo = it },
                        grabbingId = grabbingId,
                    )
                    1 -> OrderListPage(
                        orders = grabbedOrders,
                        isRefreshing = isRefreshingOrders,
                        onRefresh = onRefreshOrders,
                        onFillOrder = onFillOrder,
                        fillingOrderId = fillingOrderId,
                        onCancelOrder = onCancelOrder,
                        onUseDelayCard = onUseDelayCard,
                        loadDelayCards = loadDelayCards,
                        onAutoReview = onAutoReview,
                    )
                    2 -> PendingGrabListPage(
                        pendingGrabs = pendingGrabs,
                        onRemove = onRemovePendingGrab,
                    )
                }
            }
        }
    }
}

@Composable
private fun SegmentedSubTabBar(
    tabs: List<Pair<String, Int>>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val xc = MaterialTheme.xiaoChanColors
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            tabs.forEachIndexed { index, (label, count) ->
                val selected = selectedIndex == index
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(50))
                        .clickable { onSelect(index) },
                    shape = RoundedCornerShape(50),
                    color = if (selected) MaterialTheme.colorScheme.surface else Color.Transparent,
                    shadowElevation = if (selected) 1.5.dp else 0.dp,
                    tonalElevation = 0.dp,
                ) {
                    Row(
                        modifier = Modifier.padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = label,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (count > 0) {
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = if (count > 99) "99+" else count.toString(),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                style = TnumStyle,
                                color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.8f)
                                else xc.mutedInk,
                            )
                        }
                    }
                }
            }
        }
    }
}
