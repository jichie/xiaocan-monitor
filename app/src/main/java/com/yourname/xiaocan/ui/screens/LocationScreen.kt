package com.yourname.xiaocan.ui.screens

import android.content.Context
import android.location.LocationManager
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yourname.xiaocan.data.api.AddressResult
import com.yourname.xiaocan.data.db.LocationEntity
import com.yourname.xiaocan.ui.components.HairlineDivider
import com.yourname.xiaocan.ui.components.IconBadge
import com.yourname.xiaocan.ui.components.SettingsCard
import com.yourname.xiaocan.ui.components.SoftTextFieldColors
import com.yourname.xiaocan.ui.components.StatusPill
import com.yourname.xiaocan.ui.components.TnumStyle
import com.yourname.xiaocan.ui.theme.xiaoChanColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 「常用地址」分区：默认折叠，展开管理监控点（单选启用 / 新增 / 删除 / 搜索 / GPS）。
 */
@Composable
fun LocationSection(
    locations: List<LocationEntity>,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onAdd: (String, String, String, Int) -> Unit,
    onToggle: (LocationEntity) -> Unit,
    onDelete: (LocationEntity) -> Unit,
    @Suppress("UNUSED_PARAMETER") onReorder: (List<LocationEntity>) -> Unit = {},
    onSearch: suspend (String) -> List<AddressResult>,
) {
    var showAddSheet by remember { mutableStateOf(false) }
    val activeLocation = remember(locations) { locations.firstOrNull { it.enabled } }

    SettingsCard(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(),
        contentPadding = PaddingValues(16.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { onExpandedChange(!expanded) },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                IconBadge(
                    icon = Icons.Filled.LocationOn,
                    tint = MaterialTheme.colorScheme.primary,
                    bg = MaterialTheme.colorScheme.primaryContainer,
                    size = 34.dp,
                    iconSize = 17.dp,
                    cornerRadius = 10.dp,
                )
                Spacer(Modifier.width(11.dp))
                Column {
                    Text("常用地址", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        when {
                            expanded -> "点按地址单选切换（同时仅启用一个）"
                            activeLocation != null -> "当前：${activeLocation.name}"
                            else -> "未启用地址 · 点按展开选择"
                        },
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusPill(
                    text = if (activeLocation != null) "已选 1/${locations.size}" else "共 ${locations.size} 个",
                    fg = if (activeLocation != null) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    bg = if (activeLocation != null) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceContainerLow,
                )
                Spacer(Modifier.width(6.dp))
                Icon(
                    if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (expanded) "折叠" else "展开",
                    tint = MaterialTheme.xiaoChanColors.mutedInk,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        if (expanded) {
            if (locations.isEmpty()) {
                Text(
                    "暂无地址，点下方「新增地址」添加监控点",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            locations.forEach { location ->
                HairlineDivider()
                LocationRow(
                    location = location,
                    isSelected = activeLocation?.id == location.id,
                    onSelect = { onToggle(location) },
                    onDelete = { onDelete(location) },
                )
            }
            HairlineDivider()
            FilledTonalButton(
                onClick = { showAddSheet = true },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
                contentPadding = PaddingValues(vertical = 9.dp),
            ) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(5.dp))
                Text("新增地址（支持搜索 / GPS）", fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }
    }

    if (showAddSheet) {
        AddLocationSheet(
            onDismiss = { showAddSheet = false },
            onConfirm = { name, lat, lng, city ->
                onAdd(name, lat, lng, city)
                showAddSheet = false
            },
            onSearch = onSearch,
        )
    }
}

@Composable
private fun LocationRow(
    location: LocationEntity,
    isSelected: Boolean,
    onSelect: () -> Unit,
    onDelete: () -> Unit,
) {
    val xc = MaterialTheme.xiaoChanColors
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onSelect)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SingleSelectRadio(selected = isSelected)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    location.name,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    fontSize = 14.sp,
                    color = if (isSelected) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (isSelected) {
                    Spacer(Modifier.width(6.dp))
                    StatusPill(
                        text = "当前",
                        fg = MaterialTheme.colorScheme.onPrimaryContainer,
                        bg = MaterialTheme.colorScheme.primaryContainer,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                "${fmtCoordinate(location.latitude)}, ${fmtCoordinate(location.longitude)} · 城市码 ${location.cityCode}",
                fontSize = 11.sp,
                style = TnumStyle,
                color = xc.mutedInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(4.dp))
        IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
            Icon(
                Icons.Filled.Delete,
                contentDescription = "删除",
                modifier = Modifier.size(17.dp),
                tint = MaterialTheme.colorScheme.error.copy(alpha = 0.85f),
            )
        }
    }
}

@Composable
private fun SingleSelectRadio(selected: Boolean) {
    val primary = MaterialTheme.colorScheme.primary
    val borderColor = if (selected) primary else MaterialTheme.colorScheme.outline
    Box(
        modifier = Modifier
            .size(18.dp)
            .clip(CircleShape)
            .border(if (selected) 2.dp else 1.5.dp, borderColor, CircleShape)
            .background(if (selected) primary.copy(alpha = 0.12f) else Color.Transparent),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(primary)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddLocationSheet(
    onDismiss: () -> Unit,
    onConfirm: (String, String, String, Int) -> Unit,
    onSearch: suspend (String) -> List<AddressResult>,
) {
    var name by remember { mutableStateOf("") }
    var lat by remember { mutableStateOf("") }
    var lng by remember { mutableStateOf("") }
    var cityCode by remember { mutableIntStateOf(110101) }
    var keyword by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<AddressResult>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var locating by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val fieldShape = RoundedCornerShape(12.dp)
    val fieldColors = SoftTextFieldColors()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("新增地址", fontSize = 17.sp, fontWeight = FontWeight.Bold)

            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = keyword,
                    onValueChange = { keyword = it },
                    label = { Text("搜索地址关键词") },
                    singleLine = true,
                    shape = fieldShape,
                    colors = fieldColors,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                FilledTonalButton(
                    onClick = {
                        if (keyword.isBlank()) return@FilledTonalButton
                        searching = true
                        scope.launch {
                            try {
                                results = onSearch(keyword)
                                searchError = null
                            } catch (e: Exception) {
                                results = emptyList()
                                searchError = "搜索出错: " + (e.message ?: "未知")
                            } finally {
                                searching = false
                            }
                        }
                    },
                    enabled = !searching,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                    modifier = Modifier.height(52.dp),
                ) {
                    if (searching) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Filled.Search, contentDescription = "搜索", modifier = Modifier.size(18.dp))
                    }
                }
            }
            searchError?.let { msg ->
                Text(msg, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
            }
            if (results.isNotEmpty()) {
                Column {
                    results.take(4).forEachIndexed { idx, r ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    name = r.title
                                    lat = r.latitude
                                    lng = r.longitude
                                    cityCode = r.cityCode
                                }
                                .padding(vertical = 9.dp),
                        ) {
                            Text(
                                "${r.title} (${r.city})",
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "${fmtCoordinate(r.latitude)}, ${fmtCoordinate(r.longitude)} · 城市码 ${r.cityCode}",
                                fontSize = 11.sp,
                                style = TnumStyle,
                                color = MaterialTheme.xiaoChanColors.mutedInk,
                            )
                        }
                        if (idx < results.take(4).lastIndex) {
                            HairlineDivider()
                        }
                    }
                }
            }

            HairlineDivider()

            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("别名") },
                    singleLine = true,
                    shape = fieldShape,
                    colors = fieldColors,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                FilledTonalButton(
                    onClick = {
                        locating = true
                        scope.launch {
                            val loc = withContext(Dispatchers.IO) { gpsLoc(ctx) ?: ipLoc() }
                            if (loc != null) {
                                lat = loc.first
                                lng = loc.second
                            }
                            locating = false
                        }
                    },
                    enabled = !locating,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                    modifier = Modifier.height(52.dp),
                ) {
                    if (locating) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Filled.MyLocation, contentDescription = "定位", modifier = Modifier.size(18.dp))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = lat,
                    onValueChange = { lat = it },
                    label = { Text("纬度") },
                    singleLine = true,
                    shape = fieldShape,
                    colors = fieldColors,
                    modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
                OutlinedTextField(
                    value = lng,
                    onValueChange = { lng = it },
                    label = { Text("经度") },
                    singleLine = true,
                    shape = fieldShape,
                    colors = fieldColors,
                    modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
            }
            OutlinedTextField(
                value = cityCode.toString(),
                onValueChange = { cityCode = it.toIntOrNull() ?: cityCode },
                label = { Text("城市码") },
                singleLine = true,
                shape = fieldShape,
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDismiss) { Text("取消") }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = {
                        val n = name.trim()
                        val la = lat.trim()
                        val lo = lng.trim()
                        when {
                            n.isBlank() -> error = "请填写别名"
                            la.isBlank() || lo.isBlank() -> error = "请填写经纬度"
                            la.toDoubleOrNull() == null || lo.toDoubleOrNull() == null -> error = "经纬度格式错误"
                            else -> {
                                error = null
                                onConfirm(n, la, lo, cityCode)
                            }
                        }
                    },
                    shape = RoundedCornerShape(50),
                ) { Text("添加") }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

// ── 工具函数（沿用原 LocationScreen 实现） ──

private fun fmtCoordinate(s: String): String = try {
    String.format("%.4f", s.toDouble())
} catch (_: Exception) {
    s
}

/** GPS 定位：无权限或无最近定位返回 null（调用方回退 IP 定位） */
private fun gpsLoc(ctx: Context): Triple<String, String, Int>? {
    val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
    for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
        try {
            lm.getLastKnownLocation(provider)?.let {
                return Triple(fmtCoordinate(it.latitude.toString()), fmtCoordinate(it.longitude.toString()), 0)
            }
        } catch (_: SecurityException) {
        }
    }
    return null
}

private fun ipLoc(): Triple<String, String, Int>? = try {
    val client = okhttp3.OkHttpClient.Builder().connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS).build()
    val request = okhttp3.Request.Builder()
        .url("https://ipwho.is/")
        .addHeader("User-Agent", "XiaoChan")
        .build()
    val response = client.newCall(request).execute()
    val body = response.body?.string() ?: "{}"
    val json = org.json.JSONObject(body)
    val lat = json.optDouble("latitude", Double.NaN)
    val lon = json.optDouble("longitude", Double.NaN)
    if (json.optBoolean("success", false) && !lat.isNaN() && !lon.isNaN()) {
        Triple(lat.toString(), lon.toString(), 0)
    } else null
} catch (_: Exception) {
    null
}

/** 交换列表两个元素（越界时原样返回），上移/下移共用 */
private fun swapAt(list: List<LocationEntity>, i: Int, j: Int): List<LocationEntity> {
    if (i !in list.indices || j !in list.indices) return list
    val m = list.toMutableList()
    val tmp = m[i]; m[i] = m[j]; m[j] = tmp
    return m
}
