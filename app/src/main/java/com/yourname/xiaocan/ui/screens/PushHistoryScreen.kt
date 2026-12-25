package com.yourname.xiaocan.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yourname.xiaocan.data.db.PushHistoryEntity
import com.yourname.xiaocan.ui.components.EmptyHint
import com.yourname.xiaocan.ui.components.HairlineDivider
import com.yourname.xiaocan.ui.components.PageHeader
import com.yourname.xiaocan.ui.components.PlatformTag
import com.yourname.xiaocan.ui.components.PriceText
import com.yourname.xiaocan.ui.components.TnumStyle
import com.yourname.xiaocan.ui.theme.xiaoChanColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun PushHistoryScreen(history: List<PushHistoryEntity>) {
    val formatter = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    val xc = MaterialTheme.xiaoChanColors

    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 240.dp, max = 520.dp)
            .padding(horizontal = 20.dp),
    ) {
        PageHeader(title = "推送记录", trailing = "${history.size} 条")
        Spacer(Modifier.height(10.dp))
        HairlineDivider()

        if (history.isEmpty()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(200.dp),
                contentAlignment = Alignment.Center,
            ) {
                EmptyHint(
                    title = "暂无推送记录",
                    subtitle = "发现符合条件的活动后会自动记录在此",
                    icon = Icons.Filled.History,
                )
            }
        } else {
            LazyColumn(
                Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                itemsIndexed(history, key = { _, it -> it.id }) { index, item ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                item.name,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(10.dp))
                            PriceText(
                                amount = trimAmount(item.netPrice),
                                color = xc.priceAccent,
                                integerSize = 16.sp,
                                decimalSize = 11.sp,
                                currencySize = 11.sp,
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f),
                            ) {
                                PlatformTag(item.platform)
                                if (item.locationName.isNotEmpty()) {
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        item.locationName,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                formatter.format(Date(item.pushTime)),
                                fontSize = 11.sp,
                                style = TnumStyle,
                                color = xc.mutedInk,
                            )
                        }
                    }
                    if (index < history.lastIndex) {
                        HairlineDivider()
                    }
                }
            }
        }
    }
}
