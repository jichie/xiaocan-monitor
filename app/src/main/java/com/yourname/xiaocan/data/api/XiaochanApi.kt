package com.yourname.xiaocan.data.api

import com.yourname.xiaocan.data.model.AppConfig
import com.yourname.xiaocan.data.model.Location
import com.yourname.xiaocan.data.model.StorePromotion
import kotlinx.coroutines.delay
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ConnectionPool
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.random.Random

data class AddressResult(
    val id: String,
    val title: String,
    val address: String,
    val latitude: String,
    val longitude: String,
    val cityCode: Int,
    val province: String,
    val city: String,
    val district: String,
)

class XiaochanApi(
    private val location: Location,
    private val config: AppConfig,
) {
    companion object {
        private const val BASE_URL = "https://gw.xiaocantech.com/rpc"
        private val UAS = listOf(
            "Mozilla/5.0 (Linux; Android 15; en-US) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/132.0.6834.163 Mobile Safari/537.36",
            "Mozilla/5.0 (Linux; Android 14; SM-S9280) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.260 Mobile Safari/537.36",
            "Mozilla/5.0 (iPhone; CPU iPhone OS 18_2 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.2 Mobile/15E148 Safari/604.1",
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.6099.144 Mobile Safari/537.36",
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1",
            "Mozilla/5.0 (Linux; Android 14; M2102J2SC) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/117.0.5938.153 Mobile Safari/537.36",
        )
        private val H5_VERSIONS = listOf("3.14.7", "3.14.5", "3.13.2", "3.15.0")
        private val LANGUAGES = listOf("zh-CN,zh;q=0.9", "zh-CN,zh;q=0.9,en;q=0.8", "zh-CN,en;q=0.9", "zh-CN,zh;q=0.8,en;q=0.7")
        private val JSON = "application/json".toMediaType()

        /** 显式连接池，用于 IP 被封后驱逐所有连接 */
        private val connectionPool = ConnectionPool(5, 5, TimeUnit.MINUTES)

        /** 独立无超时预算的客户端（NTP/RTT 采样与预热专用，与业务请求隔离） */
        private val probeClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(1, TimeUnit.SECONDS)
                .readTimeout(1, TimeUnit.SECONDS)
                .writeTimeout(1, TimeUnit.SECONDS)
                .connectionPool(ConnectionPool(8, 3, TimeUnit.MINUTES))
                .build()
        }

        /**
         * 单次 HEAD 探测网关，返回 Date 头推断的（服务器-本地）偏移 ms（截断至秒级，噪声 ±1s）。
         * 供 VipGrabEngine 做 RTT 采样与连接预热；异常时抛出由调用方计数。
         */
        fun headProbeServerDate(timeoutSec: Double): Long? {
            val t0 = System.currentTimeMillis()
            val resp = probeClient.newCall(
                okhttp3.Request.Builder().url("https://gw.xiaocantech.com").head()
                    .addHeader("User-Agent", "okhttp/4.12.0")
                    .build()
            ).execute()
            resp.use {
                val date = it.header("Date") ?: return null
                // RFC 1123（IMF-fixdate），okhttp Date 头标准格式
                val serverTs = try {
                    java.time.ZonedDateTime.parse(
                        date, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
                } catch (_: Exception) { return null }
                val t1 = System.currentTimeMillis()
                val rtt = t1 - t0
                return serverTs - (t0 + rtt / 2)
            }
        }

        /** OkHttpClient 复用，避免每次请求都新建连接池。 */
        private val client by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .connectionPool(connectionPool)
                .build()
        }

        /** 预热业务请求连接池（DNS/TCP/TLS 握手），供定时抢单到点前提前建连 */
        fun warmConnection(): Long? {
            return try {
                val t0 = System.currentTimeMillis()
                client.newCall(
                    Request.Builder().url("https://gw.xiaocantech.com").head()
                        .addHeader("User-Agent", "okhttp/4.12.0")
                        .build()
                ).execute().use {
                    System.currentTimeMillis() - t0
                }
            } catch (_: Exception) {
                null
            }
        }

        /** IP 被封时调用，驱逐所有连接使后续请求走新 SIM 卡 */
        fun evictConnectionPool() {
            connectionPool.evictAll()
        }

        /** Haversine 公式计算两点距离（米） */
        fun haversine(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Int {
            val R = 6371000.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
                    Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) *
                    Math.sin(dLon / 2) * Math.sin(dLon / 2)
            val c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
            return (R * c).toInt()
        }

        /**
         * 图标地址归一化：小蚕对部分门店下发的是美团 CDN 的 http 地址
         * （如 http://p0.meituan.net/...），App 已禁用明文流量，直接加载会失败；
         * 该 CDN 支持 https，统一升级即可正常显示。
         */
        fun normalizeIcon(url: String): String =
            if (url.startsWith("http://")) "https://" + url.removePrefix("http://") else url

        /**
         * 判断响应体是否为 WAF/HTML 拦截页：403 时平台风控返回 HTML 页面而非 JSON，
         * 用于区分「IP 被 WAF 封禁」与普通 403 Forbidden，给出可执行的提示文案。
         */
        private fun isWafHtmlBody(body: String): Boolean {
            val t = body.trim()
            if (t.isEmpty()) return false
            return t.contains("WAF", ignoreCase = true) ||
                    t.startsWith("<!DOCTYPE", ignoreCase = true) ||
                    t.startsWith("<html", ignoreCase = true)
        }
    }

    class ApiException(msg: String) : Exception(msg)

    // internal：供同包 AccountApi（我的页元宝/卡券/红包等资产 RPC）复用同一套签名头与错误处理，
    // 避免再抄一份 X-Nami/X-Ashe 逻辑导致两处口径漂移
    internal suspend fun call(serverName: String, methodName: String, body: JSONObject, useAuth: Boolean = true, noDelay: Boolean = false): JSONObject {
        if (!noDelay) delay(Random.nextDouble(500.0, 2000.0).toLong())
        val ts = System.currentTimeMillis()
        val nami = EncryptionUtil.genNami()
        val ashe = EncryptionUtil.genAshe(ts, serverName, methodName, nami)
        val req = body.toString().toRequestBody(JSON)

        val requestBuilder = Request.Builder()
            .url(BASE_URL).post(req)
            .addHeader("x-City", location.cityCode.toString())
            .addHeader("X-Garen", ts.toString())
            .addHeader("X-Nami", nami)
            .addHeader("x-Annie", "XC")
            .addHeader("servername", serverName)
            .addHeader("methodname", methodName)
            .addHeader("X-Ashe", ashe)
            .addHeader("Content-Type", "application/json")

        if (useAuth && config.token.isNotBlank()) {
            // 抢单/订单接口需要 App 登录态
            requestBuilder
                .addHeader("X-Platform", "Android")
                .addHeader("x-version", "3.21.7.7")
                .addHeader("x-channel", "xiaocan")
                .addHeader("User-Agent", "XC;Android;3.21.7;")
                .addHeader("X-CityCode", location.cityCode.toString())
                .addHeader("Host", "gw.xiaocantech.com")
                .addHeader("Content-Type", "application/json; charset=utf-8")
                .addHeader("X-Sivir", config.token)
                .addHeader("X-Vayne", config.userId)
                .addHeader("x-Teemo", config.silkId.toString())
        } else {
            requestBuilder
                .addHeader("X-Platform", "h5")
                .addHeader("x-version", H5_VERSIONS.random())
                .addHeader("User-Agent", UAS.random())
                .addHeader("Accept-Language", LANGUAGES.random())
                .addHeader("Accept", "application/json, text/plain, */*")
        }

        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val response = client.newCall(requestBuilder.build()).execute()
            response.use {
                if (response.code == 403) {
                    // body 只能读一次：读出来判断是否 WAF/HTML 拦截页（手机侧被风控拦截、
                    // PC 同 token 正常），给出「切换网络」的可执行提示；不自动重试
                    val body403 = response.body?.string() ?: ""
                    if (isWafHtmlBody(body403)) {
                        throw ApiException("403 平台风控拦截（IP 可能被封禁），请切换网络后重试")
                    }
                    throw ApiException("403 Forbidden")
                }
                if (!response.isSuccessful) {
                    val eb = response.body?.string()?.take(200) ?: "(empty)"
                    throw ApiException("HTTP " + response.code + " - " + eb)
                }
                val bodyString = response.body?.string() ?: throw ApiException("Empty body")
                JSONObject(bodyString)
            }
        }
    }

    // 注意：RPC body 里的 app_id 必须是 16（官方 UserManager 默认值）。
    // 历史值 20 会被平台 WAF 判定为异常并返回 403 拦截页（2026-11-16 实测：主列表/地址联想全挂，改 16 后恢复）。
    suspend fun getList(): List<StorePromotion> {
        val all = mutableListOf<StorePromotion>()
        for ((idx, offset) in listOf(0, 30).withIndex()) {
            if (idx > 0) delay(Random.nextDouble(2000.0, 5000.0).toLong())
            val body = JSONObject().apply {
                put("latitude", location.latitude.toDouble())
                put("longitude", location.longitude.toDouble())
                put("promotion_sort", 3)
                put("store_type", 0)
                put("offset", offset)
                put("number", 30)
                put("silk_id", 0)
                put("promotion_filter", 0)
                put("promotion_category", 0)
                put("city_code", location.cityCode)
                put("store_platform", 0)
                put("app_id", 16)
            }
            val data = call("SilkwormRec", "RecService.GetStorePromotionList", body, useAuth = false)
            val items = data.optJSONArray("promotion_list") ?: JSONArray()
            for (i in 0 until items.length()) {
                all.addAll(parsePromotion(items.getJSONObject(i)))
            }
            if (items.length() < 30) break
        }
        return all
    }

    private fun parsePromotion(item: JSONObject): List<StorePromotion> {
        val result = mutableListOf<StorePromotion>()
        val store = item.optJSONObject("store") ?: JSONObject()
        val name = store.optString("name", item.optString("name", ""))
        val sid = store.optLong("store_id", 0L)
        val pidRaw = when {
            item.has("promotion_id") -> item.opt("promotion_id").toString()
            item.has("id") -> item.opt("id").toString()
            else -> ""
        }
        val promotionId = when {
            item.has("promotion_id") -> item.optLong("promotion_id", 0L)
            item.has("id") -> item.optLong("id", 0L)
            else -> 0L
        }
        val dist = item.optInt("distance", 0)
        val startHour = item.optInt("start_time_hour", item.optInt("begin_hour", 0))
        val startMinute = item.optInt("start_time_minute", item.optInt("begin_min", 0))
        val endHour = item.optInt("end_hour", 0)
        val endMinute = item.optInt("end_min", 0)
        val startTime = String.format("%02d:%02d", startHour, startMinute)
        val endTime = String.format("%02d:%02d", endHour, endMinute)
        val icon = normalizeIcon(store.optString("icon", ""))
        val address = store.optString("address", "")
        val lat = store.optDouble("latitude", 0.0)
        val lng = store.optDouble("longitude", 0.0)
        val rebateCondition = item.optInt("rebate_condition", 0)

        val base = StorePromotion(
            name = name,
            sid = sid,
            pid = pidRaw,
            platform = "",
            orderAmount = 0.0,
            rebate = 0.0,
            net = 0.0,
            stock = 0,
            distance = dist,
            startTime = startTime,
            icon = icon,
            promotionId = promotionId,
            platformType = 0,
            endTime = endTime,
            address = address,
            latitude = lat,
            longitude = lng,
            rebateCondition = rebateCondition,
        )

        if (item.optInt("meituan_status") == 1) {
            val orderMoney = item.optDouble("meituan_order_money", 0.0) / 100
            val rebate = item.optDouble("meituan_user_rebate", 0.0) / 100
            result.add(
                base.copy(
                    pid = "${pidRaw}_mt",
                    platform = "美团",
                    orderAmount = orderMoney,
                    rebate = rebate,
                    net = round(orderMoney - rebate),
                    stock = item.optInt("meituan_left_number", 0),
                    platformType = 1,
                )
            )
        }
        if (item.optInt("eleme_status") == 1) {
            val orderMoney = item.optDouble("eleme_order_money", 0.0) / 100
            val rebate = item.optDouble("eleme_user_rebate", 0.0) / 100
            result.add(
                base.copy(
                    pid = "${pidRaw}_el",
                    platform = "饿了么",
                    orderAmount = orderMoney,
                    rebate = rebate,
                    net = round(orderMoney - rebate),
                    stock = item.optInt("eleme_left_number", 0),
                    platformType = 2,
                )
            )
        }
        item.optJSONObject("tp_promotion")?.let { tp ->
            if (tp.optInt("tp_status") == 1) {
                val orderMoney = tp.optDouble("tp_order_money", 0.0) / 100
                val rebate = tp.optDouble("tp_user_rebate", 0.0) / 100
                result.add(
                    base.copy(
                        pid = "${pidRaw}_jd",
                        platform = "京东",
                        orderAmount = orderMoney,
                        rebate = rebate,
                        net = round(orderMoney - rebate),
                        stock = tp.optInt("tp_left_number", 0),
                        platformType = 3,
                    )
                )
            }
        }
        // 兜底：已知平台都没匹配到，尝试从 store_platform 字段和通用金额字段解析
        if (result.isEmpty()) {
            val sp = item.optInt("store_platform", 0)
            // 尝试多种字段名组合
            val orderMoney = (item.optDouble("order_money", item.optDouble("store_platform_order_money", 0.0)) / 100)
            val rebate = (item.optDouble("user_rebate", item.optDouble("store_platform_user_rebate", 0.0)) / 100)
            val leftNumber = item.optInt("left_number", item.optInt("store_platform_left_number", 0))
            if ((sp == 1 || sp == 2 || sp == 3) && orderMoney > 0 && rebate > 0) {
                val name = when (sp) { 1 -> "美团" 2 -> "饿了么" 3 -> "京东" else -> "未知" }
                result.add(
                    base.copy(
                        pid = "${pidRaw}_${sp}",
                        platform = name,
                        orderAmount = orderMoney,
                        rebate = rebate,
                        net = round(orderMoney - rebate),
                        stock = leftNumber,
                        platformType = sp,
                    )
                )
            }
        }
        return result
    }

    /** 搜索地址 —— 移植自 xiaochan 项目的 XiaochanHttp.searchAddress() */
    suspend fun searchAddress(keyword: String, cityCode: Int = location.cityCode): List<AddressResult> {
        val body = JSONObject().apply {
            put("silk_id", 0)
            put("keyword", keyword)
            put("region", "")
            put("page_size", 20)
            put("page", 1)
            put("app_id", 16)
        }
        val data = call("SilkwormLbs", "SilkwormLbsService.Suggestion", body, useAuth = false)
        var result = data.optJSONArray("result")
        if (result == null) {
            val resultStr = data.optString("result", "")
            if (resultStr.isNotEmpty()) {
                result = JSONArray(resultStr)
            }
        }
        if (result == null) result = JSONArray()
        return (0 until result.length()).map { i ->
            val obj = result.getJSONObject(i)
            val loc = obj.optJSONObject("location")
            AddressResult(
                id = obj.optString("id", ""),
                title = obj.optString("title", ""),
                address = obj.optString("address", ""),
                latitude = loc?.optString("lat", "") ?: "",
                longitude = loc?.optString("lng", "") ?: "",
                cityCode = obj.optInt("adcode", cityCode),
                province = obj.optString("province", ""),
                city = obj.optString("city", ""),
                district = obj.optString("district", ""),
            )
        }
    }

    /** Feed 推荐活动（补充 GetStorePromotionList 不返回的闪购活动） */
    suspend fun getFeedPromotions(): List<StorePromotion> {
        val all = mutableListOf<StorePromotion>()
        val seenKeys = mutableSetOf<String>()   // 去重：防分页重叠导致 pid 重复
        val lat = location.latitude.toDouble()
        val lon = location.longitude.toDouble()
        for (offset in listOf(0, 20)) {
            delay(Random.nextDouble(800.0, 1500.0).toLong())
            val body = JSONObject().apply {
                put("lat", lat); put("lon", lon)
                put("promotion_category", 0)
                put("meal_period", 0)
                put("number", 20)
                put("offset", offset)
                put("scene", 1)
                put("silk_id", config.silkId)
                put("sort", 0)
            }
            val data = call("SilkwormFusion", "FusionService.GetFeedPromotions", body, useAuth = true)
            val items = data.optJSONArray("feed_items") ?: JSONArray()
            if (items.length() == 0) break
            for (i in 0 until items.length()) {
                val obj = items.getJSONObject(i)
                val store = obj.optJSONObject("store") ?: JSONObject()
                val sp = store.optInt("store_platform", obj.optInt("store_platform", 0))
                val name = store.optString("name", obj.optString("name", ""))
                val om = obj.optDouble("order_money", 0.0) / 100
                val rb = obj.optDouble("user_rebate", 0.0) / 100
                val ln = obj.optInt("left_number", obj.optInt("left", 0))

                // 开始时间解析：优先读 start_time_hour（如 "18:00"、"10:00"）
                val rawStart = obj.optString("start_time_hour", "").trim()
                val st = when {
                    rawStart.contains(":") -> rawStart
                    obj.optLong("start_timestamp", 0L) > 0 -> {
                        java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(obj.optLong("start_timestamp") * 1000L))
                    }
                    else -> "00:00"
                }
                val rawEnd = obj.optString("end_time_hour", "").trim()
                val et = when {
                    rawEnd.contains(":") -> rawEnd
                    obj.optLong("end_timestamp", 0L) > 0 -> {
                        java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(obj.optLong("end_timestamp") * 1000L))
                    }
                    else -> "23:59"
                }

                val storeId = store.optLong("id", obj.optLong("store_id", 0L))
                val promoId = obj.optLong("promotion_id", store.optLong("promotion_id", 0L))
                if (sp !in 1..3 || om <= 0 || name.isBlank()) continue
                // 只保留可直接报名的店铺活动（source=1）。source=3 是品牌通用券
                // （如 1點點/瑞幸，promotion_id 是品牌编号、无门店坐标），需走品牌券领取流程，
                // 用普通报名接口必然失败，混入列表只会造成"报名报不上"
                if (obj.optInt("source", 1) != 1) continue
                // 明确标记为不可报名的状态直接跳过（字段缺失视为未知，保留）
                if (obj.has("status") && obj.optInt("status") != 2) continue
                if (obj.has("platform_promotion_status") && obj.optInt("platform_promotion_status") != 1) continue

                val spSuffix = when (sp) { 1 -> "mt"; 2 -> "el"; 3 -> "jd"; else -> sp.toString() }
                // 恒定唯一的 pid（去除了不稳定的 all.size，防止跨轮次 pid 漂移导致重复推送）
                val pid = if (promoId > 0) "feed_${promoId}_${spSuffix}" else "feed_${storeId}_${spSuffix}"

                val dedupKey = pid
                if (dedupKey in seenKeys) continue
                seenKeys.add(dedupKey)

                // 距离优先使用接口返回的精确距离
                val serverDist = obj.optInt("distance", -1)
                val slat = store.optDouble("latitude", 0.0)
                val slon = store.optDouble("longitude", 0.0)
                val dist = if (serverDist >= 0) serverDist else haversine(lat, lon, slat, slon)

                val platformName = when (sp) { 1 -> "美团" 2 -> "饿了么" 3 -> "京东" else -> "其他" }
                all.add(StorePromotion(
                    name = name,
                    sid = storeId,
                    pid = pid,
                    platform = platformName,
                    orderAmount = om, rebate = rb,
                    net = if (om - rb >= 0) round(om - rb) else 0.0,
                    stock = ln,
                    distance = dist,
                    startTime = st,
                    icon = normalizeIcon(store.optString("icon", "")),
                    promotionId = promoId,
                    platformType = sp,
                    endTime = et,
                    address = store.optString("address", ""),
                    latitude = slat,
                    longitude = slon,
                    rebateCondition = obj.optInt("rebate_condition", 0),
                ))
            }
            if (items.length() < 20) break
        }
        return all
    }

    /**
     * 每日首次打开 App 的营销信息拉取 + 自动领取（含每日赠送饭票）。
     * if_receive_promotion_number=true 即触发领取当日饭票；接口幂等，每日仅首次有效。
     * 返回 Pair(本次领到的名额/饭票数, 是否可领取加群礼包)
     */
    suspend fun receiveDailyMealTickets(): Pair<Int, Boolean> {
        val res = call("SilkwormMarketing", "SilkwormMobileMarketingService.GetUserMarketingInfoV2",
            JSONObject().apply {
                put("silk_id", config.silkId)
                put("if_promotion_home_up", true)
                put("if_receive_gift", true)
                put("if_receive_promotion_number", true)
                put("if_pop_up", true)
                put("if_lottery", true)
                put("if_show_free_lottery", true)
                put("if_user_record_pop_up", true)
                put("if_force_screen", true)
                put("if_page_gift", true)
                put("page_gift_type", 1)
            }, useAuth = true, noDelay = true)
        val got = res.optInt("receive_promotion_number", 0)
        val gift = res.optBoolean("if_receive_add_gift", false)
        return got to gift
    }

    /** 9:30 抢通用大牌额外券（返回结构化结果，供多包并发策略判定胜场/售罄/未开始） */
    suspend fun grabBrandCards(): JSONObject {
        // 盲抓：跳过池子查询省一次往返，type=99 通用大牌券固定
        return call("SilkwormVip", "VipRightsService.GrabExtraBrandCard",
            JSONObject().apply {
                put("silk_id", config.silkId)
                put("type", 99)
            }, useAuth = true, noDelay = true)
    }

    /** 14:00 抢权益3免单券（GrabFreeOrderQuota） */
    suspend fun grabFreeOrder(): JSONObject {
        return call("SilkwormVip", "VipRightsService.GrabFreeOrderQuota",
            JSONObject().put("silk_id", config.silkId), useAuth = true, noDelay = true)
    }

    /** 权益4返利券（GrabRebateCardQuota） */
    suspend fun grabRebateCards(): JSONObject {
        return call("SilkwormVip", "VipRightsService.GrabRebateCardQuota",
            JSONObject().put("silk_id", config.silkId), useAuth = true, noDelay = true)
    }

    /**
     * 提交外卖订单号（上传凭证页的填单号功能）。
     * 对应 H5: SilkwormService.UploadOrderVoucher
     */
    suspend fun uploadOrderVoucher(
        promotionOrderId: Long,
        platformOrderId: String,
        screenshotUrls: List<String>? = null,
        evaluationUrls: List<String>? = null,
        firstPhase: Boolean = false,
    ): Pair<Boolean, String> {
        // 订单截图：JSON 数组字符串 "["url"]"；评价截图：JSON 数组 [url]（官方格式差异）
        val shot = if (screenshotUrls.isNullOrEmpty()) null else {
            val arr = org.json.JSONArray()
            screenshotUrls.forEach { arr.put(it) }
            arr.toString()
        }
        val res = call("Silkworm", "SilkwormService.UploadOrderVoucher",
            JSONObject().apply {
                put("silk_id", config.silkId)
                put("promotion_order", JSONObject().apply {
                    if (shot != null) put("platform_order_screenshot", shot)
                    put("promotion_order_id", promotionOrderId)
                    put("platform_order_id", platformOrderId)
                    if (!evaluationUrls.isNullOrEmpty()) {
                        put("platform_evaluation_screenshot", org.json.JSONArray().apply { evaluationUrls.forEach { put(it) } })
                    }
                })
                put("if_first_phase", firstPhase)
                put("if_supplemental", false)
                put("if_force_manual_review", false)
                put("app_id", 16)
            }, useAuth = true, noDelay = true)
        val code = res.optJSONObject("status")?.optInt("code") ?: -1
        val msg = res.optJSONObject("status")?.optString("msg", "") ?: ""
        return (code == 0) to msg
    }

    // ── 自动审核（WebView 抓取 + Suo 上报）──

    /**
     * 拉取全局配置（含 WebView 脚本解密用的 s）。
     * 官方：SilkwormService.GetGlobalConfig，响应 global_config。
     */
    suspend fun getGlobalConfig(): JSONObject {
        val res = call("Silkworm", "SilkwormService.GetGlobalConfig",
            JSONObject().apply {
                put("silk_id", config.silkId)
                put("city_code", location.cityCode)
            }, useAuth = true, noDelay = true)
        return res.optJSONObject("global_config")
            ?: res.optJSONObject("data")
            ?: res
    }

    /** 自动审核核心上报：body 只有加密后的 s 与 silk_id。 */
    suspend fun suoReport(encryptedHex: String): JSONObject {
        return call("SilkwormRcs", "SilkwormRcsService.Suo",
            JSONObject().apply {
                put("s", encryptedHex)
                put("silk_id", config.silkId)
            }, useAuth = true, noDelay = true)
    }

    /** 上传订单商品明细（自动审核辅助数据）。 */
    suspend fun uploadStoreGoods(
        xcStoreId: Long,
        promotionOrderId: Long,
        platform: Int,
        pkgCost: Int,
        freightCost: Int,
        totalPayPrice: Int,
        goodsCount: Int,
        goodsJson: String,
    ): JSONObject {
        return call("SilkwormNewUser", "NewUserMobileService.UploadStoreGoods",
            JSONObject().apply {
                put("silk_id", config.silkId)
                put("timestamp", System.currentTimeMillis() / 1000)
                put("xc_store_id", xcStoreId)
                put("promotion_order_id", promotionOrderId)
                put("platform", platform)
                put("pkg_cost", pkgCost)
                put("freight_cost", freightCost)
                put("total_pay_price", totalPayPrice)
                put("goods_count", goodsCount)
                put("goods", goodsJson)
            }, useAuth = true, noDelay = true)
    }

    /** 订单页 OCR（ocr_type=0）。返回完整响应，调用方需读取 ocr_result 里的订单状态。 */
    suspend fun ocrOrderRaw(
        promotionOrderId: Long,
        platformOrderId: String,
        picUrl: String,
    ): JSONObject {
        return call("Silkworm", "SilkwormService.OcrPromotionOrder",
            JSONObject()
                .put("ocr_type", 0)
                .put("promotion_order_id", promotionOrderId)
                .put("platform_order_id", platformOrderId)
                .put("platform_pic", picUrl),
            useAuth = true, noDelay = true)
    }

    /** 评价截图 OCR（ocr_type=1）。返回完整响应。 */
    suspend fun ocrEvaluationRaw(
        promotionOrderId: Long,
        platformOrderId: String,
        picUrl: String,
        ocrType: Int = 1,
    ): JSONObject {
        return call("Silkworm", "SilkwormService.OcrPromotionOrder",
            JSONObject()
                .put("ocr_type", ocrType)
                .put("promotion_order_id", promotionOrderId)
                .put("platform_order_id", platformOrderId)
                .put("platform_pic", picUrl),
            useAuth = true, noDelay = true)
    }

    /**
     * 未完成订单：官方 OrderNumberSubmitUseCase 只提交单号。
     * body 只有 promotion_order_id / platform_order_id，if_first_phase=true，不带任何截图。
     */
    suspend fun uploadOrderVoucherNumberOnly(
        promotionOrderId: Long,
        platformOrderId: String,
    ): Pair<Boolean, String> {
        val res = call("Silkworm", "SilkwormService.UploadOrderVoucher",
            JSONObject().apply {
                put("silk_id", config.silkId)
                put("promotion_order", JSONObject().apply {
                    put("promotion_order_id", promotionOrderId)
                    put("platform_order_id", platformOrderId)
                })
                put("if_first_phase", true)
                put("if_force_manual_review", false)
                put("app_id", 16)
            }, useAuth = true, noDelay = true)
        val code = res.optJSONObject("status")?.optInt("code") ?: -1
        val msg = res.optJSONObject("status")?.optString("msg", "") ?: ""
        return (code == 0) to msg
    }

    /**
     * 完整凭证提交（自动审核最后一步）。
     * 与只填单号不同：这里带订单页截图，且 if_first_phase=false。
     */
    suspend fun uploadOrderVoucherFull(
        promotionOrderId: Long,
        platformOrderId: String,
        screenshotUrls: List<String>,
        evaluationUrls: List<String> = emptyList(),
        firstPhase: Boolean = false,
        supplemental: Boolean = false,
        forceManualReview: Boolean = false,
        userReview: Boolean = false,
        freeReviewCardId: Long? = null,
        ifCl: Boolean = false,
        storeAddressPic: String? = null,
    ): Pair<Boolean, String> {
        val shot = org.json.JSONArray().apply { screenshotUrls.forEach { put(it) } }.toString()
        val res = call("Silkworm", "SilkwormService.UploadOrderVoucher",
            JSONObject().apply {
                put("silk_id", config.silkId)
                put("promotion_order", JSONObject().apply {
                    put("promotion_order_id", promotionOrderId)
                    put("platform_order_id", platformOrderId)
                    put("platform_order_screenshot", shot)
                    if (evaluationUrls.isNotEmpty()) {
                        put("platform_evaluation_screenshot",
                            org.json.JSONArray().apply { evaluationUrls.forEach { put(it) } })
                    }
                    // 官方 NormalOrderParamsFactory：store_address_pic 只在有值时带（店铺名 OCR 不匹配的补传）
                    if (!storeAddressPic.isNullOrEmpty()) {
                        put("store_address_pic", storeAddressPic)
                    }
                })
                put("if_first_phase", firstPhase)
                put("if_supplemental", supplemental)
                put("if_user_review", userReview)
                put("if_force_manual_review", forceManualReview || (freeReviewCardId ?: 0L) > 0)
                if (freeReviewCardId != null && freeReviewCardId > 0) put("free_review_card_id", freeReviewCardId)
                put("if_cl", ifCl)
                put("app_id", 16)
            }, useAuth = true, noDelay = true)
        val code = res.optJSONObject("status")?.optInt("code") ?: -1
        val msg = res.optJSONObject("status")?.optString("msg", "") ?: ""
        return (code == 0) to msg
    }

    /**
     * COS 临时上传凭证。官方走 https://gw.xiaocantech.com/g/toss。
     * 尝试按 RPC 同款认证头请求；body 为 {"src":"xcapp"}。
     */
    suspend fun getTosToken(): JSONObject {
        val ts = System.currentTimeMillis()
        val nami = EncryptionUtil.genNami()
        // 官方 COSConfigManager 走 PostJson(path="")，methodname 实际是 "SilkwormService."
        val ashe = EncryptionUtil.genAshe(ts, "Silkworm", "SilkwormService.", nami)
        val body = JSONObject().put("src", "xcapp").toString().toRequestBody(JSON)
        val req = Request.Builder()
            .url("https://gw.xiaocantech.com/g/toss").post(body)
            .addHeader("x-City", location.cityCode.toString())
            .addHeader("X-Garen", ts.toString())
            .addHeader("X-Nami", nami)
            .addHeader("x-Annie", "XC")
            .addHeader("servername", "Silkworm")
            .addHeader("methodname", "SilkwormService.")
            .addHeader("X-Ashe", ashe)
            .addHeader("Content-Type", "application/json")
            .addHeader("X-Platform", "Android")
            .addHeader("x-version", "3.21.7.7")
            .addHeader("x-channel", "xiaocan")
            .addHeader("User-Agent", "XC;Android;3.21.7;")
            .addHeader("X-CityCode", location.cityCode.toString())
            .addHeader("X-Sivir", config.token)
            .addHeader("X-Vayne", config.userId)
            .addHeader("x-Teemo", config.silkId.toString())
            .build()
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            client.newCall(req).execute().use { resp ->
                val s = resp.body?.string() ?: "{}"
                if (!resp.isSuccessful) {
                    // 403 且响应体是 WAF/HTML 拦截页：手机侧被风控拦截（PC 同 token 正常），
                    // 给出可执行提示而非一整段 HTML；其它非 2xx 保持原样
                    if (resp.code == 403 && isWafHtmlBody(s)) {
                        throw ApiException("403 平台风控拦截（IP 可能被封禁），请切换网络后重试")
                    }
                    throw ApiException("TOS HTTP ${resp.code}: ${s.take(200)}")
                }
                JSONObject(s)
            }
        }
    }

    /**
     * 微信 H5 授权登录：code 换账号信息（MpGateway.WebOAuth）。
     * 返回完整响应（user_info 含 user_id/nick_name/token 等），由调用方解析更新配置。
     */
    suspend fun webOAuth(code: String): org.json.JSONObject {
        val ts = System.currentTimeMillis()
        val nami = EncryptionUtil.genNami()
        val ashe = EncryptionUtil.genAshe(ts, "MpGatewayBailu", "MpGateway.WebOAuth", nami)
        val body = JSONObject().put("app_id", 10).put("code", code).put("scope", 1)
        val req = body.toString().toRequestBody(JSON)
        val requestBuilder = Request.Builder()
            .url(BASE_URL).post(req)
            .addHeader("servername", "MpGatewayBailu")
            .addHeader("methodname", "MpGateway.WebOAuth")
            .addHeader("X-Garen", ts.toString())
            .addHeader("X-Nami", nami)
            .addHeader("X-Ashe", ashe)
            .addHeader("Content-Type", "application/json; charset=utf-8")
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            client.newCall(requestBuilder.build()).execute().use { resp ->
                val bodyString = resp.body?.string() ?: "{}"
                JSONObject(bodyString)
            }
        }
    }

    /** OCR 校验评价截图（ocr_type=1，图文反馈自动审核前置） */
    suspend fun ocrEvaluation(
        promotionOrderId: Long,
        platformOrderId: String,
        picUrl: String,
        ocrType: Int = 1,
    ): Pair<Boolean, String> {
        val res = call("Silkworm", "SilkwormService.OcrPromotionOrder",
            JSONObject()
                .put("ocr_type", ocrType)
                .put("promotion_order_id", promotionOrderId)
                .put("platform_order_id", platformOrderId)
                .put("platform_pic", picUrl),
            useAuth = true, noDelay = true)
        val code = res.optJSONObject("status")?.optInt("code", -1) ?: -1
        if (code != 0) {
            return false to (res.optJSONObject("status")?.optString("msg", "") ?: "OCR失败")
        }
        // 解析校验结果字段
        val ocr = res.optJSONObject("ocr_evaluation_result")
        val flags = listOf(
            ocr?.optBoolean("if_check_has_evaluation_words", false) to "评价文字",
            ocr?.optBoolean("if_check_has_evaluation_pic", false) to "评价图片",
            ocr?.optBoolean("if_check_store_ok", false) to "店铺",
            ocr?.optBoolean("if_check_date_ok", false) to "日期",
        )
        val failed = flags.filter { it.first != true }.map { it.second }
        return if (failed.isEmpty()) true to "评价截图校验通过"
               else false to "校验不通过：${failed.joinToString("、")}"
    }

    /** 获取客户端用户信息（含 silk_id） */
    suspend fun getClientUserInfo(): org.json.JSONObject {
        return call("Silkworm", "SilkwormService.GetClientUserInfo",
            JSONObject().put("silk_id", config.silkId), useAuth = true, noDelay = true)
    }

    /** 取消霸王餐报名订单 */
    suspend fun cancelPromotionOrder(promotionOrderId: Long): Pair<Boolean, String> {
        val res = call("Silkworm", "SilkwormService.CancelPromotionQuota",
            JSONObject().put("silk_id", config.silkId).put("promotion_order_id", promotionOrderId),
            useAuth = true, noDelay = true)
        val code = res.optJSONObject("status")?.optInt("code") ?: -1
        val msg = res.optJSONObject("status")?.optString("msg", "") ?: ""
        return (code == 0) to msg
    }

    /**
     * 使用延时券延长订单提交时间（官方 OrderDelayUseCase / HAR 实抓）。
     * methodname 必须是完整端点路径 `SilkwormService.DelayPromotionQuota`——只写
     * `DelayPromotionQuota` 服务端找不到端点，直接回 HTTP 500
     * 「rpc: service/endpoint request ill-formed」（v403 实测踩过）。
     * body 两个字段按 cardType 二选一（官方逐字）：cardType=2 延时券传 delay_card_number，
     * cardType=4 当日延时券传 hh_delay_card_number；count 是使用的张数。
     * 官方成功响应只有 {"status":{"code":0}}，没有 if_delay_success 字段，
     * 所以只能按 code == 0 判定；失败把服务端 msg 带回给 UI 展示。
     */
    suspend fun delayPromotionQuota(promotionOrderId: Long, cardType: Int, count: Int): Pair<Boolean, String> {
        val body = JSONObject().apply {
            put("silk_id", config.silkId)
            put("promotion_order_id", promotionOrderId)
            if (cardType == 2) put("delay_card_number", count)
            else put("hh_delay_card_number", count)
        }
        val res = call("Silkworm", "SilkwormService.DelayPromotionQuota", body, useAuth = true, noDelay = true)
        val code = res.optJSONObject("status")?.optInt("code", -1) ?: -1
        val msg = res.optJSONObject("status")?.optString("msg", "") ?: ""
        return (code == 0) to msg
    }

    /**
     * 抢单后自动延时 2 小时（免费延时任务）。
     * task_type 必须按平台区分（官方 RedPackDelayUseCase 反编译）：
     * 美团=4、饿了么=3、京东=8，其它/未知按美团(4)。
     *
     * 成功判定：status.code == 0 且 if_delay_success == true。
     * 重复请求同一单时服务端只回 task 定义（不含 if_delay_success），
     * 属正常情况，所以这里失败不打日志，由调用方按订单上下文记录，
     * 避免同一单被多条路径调用时打出误导性的「未生效」。
     */
    suspend fun delayOrderTwoHours(promotionOrderId: Long, platformType: Int = 1): Boolean {
        val taskType = when (platformType) {
            2 -> 3   // 饿了么
            3 -> 8   // 京东
            else -> 4 // 美团/未知
        }
        return try {
            val res = call("SilkwormMarketing", "SilkwormMobileMarketingService.CompleteTaskEvent",
                JSONObject()
                    .put("promotion_order_id", promotionOrderId)
                    .put("silk_id", config.silkId)
                    .put("task_type", taskType), useAuth = true, noDelay = true)
            res.optJSONObject("status")?.optInt("code") == 0 &&
                res.optBoolean("if_delay_success", false)
        } catch (e: Exception) {
            com.yourname.xiaocan.util.LogBuffer.log(
                "⚠️ 自动延时异常(task_type=$taskType, order=$promotionOrderId): ${e.message?.take(80)}")
            false
        }
    }

    /** 权益4返利券：查下一场开始时间（秒级时间戳，无场次返回空列表） */
    suspend fun rebateEventTimes(): List<Long> {
        return try {
            val res = call("SilkwormVip", "VipRightsService.RebateCardEventInfo",
                JSONObject().put("silk_id", config.silkId), useAuth = true, noDelay = true)
            val ts = res.optJSONObject("info")?.optLong("start_time", 0L) ?: 0L
            if (ts > 0) listOf(ts * 1000) else emptyList()
        } catch (_: Exception) { emptyList() }
    }

    /** 权益2网易云会员：查场次时间（返回秒级时间戳列表） */
    suspend fun tencentEventTimes(): List<Long> {
        val res = call("SilkwormVip", "VipRightsService.TencentVipEventInfo",
            JSONObject().put("silk_id", config.silkId), useAuth = true, noDelay = true)
        val arr = res.optJSONArray("events") ?: return emptyList()
        return (0 until arr.length()).map { arr.getJSONObject(it).optLong("start_time") * 1000 }
    }

    /** 权益2网易云会员抢券（GrabTencentVipQuota），返回结构化结果 */
    suspend fun grabTencent(): JSONObject {
        return call("SilkwormVip", "VipRightsService.GrabTencentVipQuota",
            JSONObject().put("silk_id", config.silkId), useAuth = true, noDelay = true)
    }

    /** 每日签到 */
    /** 只查签到状态，不执行签到 */
    suspend fun getSignInStatus(): JSONObject {
        return call("SilkwormVip", "VipRightsService.UserSignInDays",
            JSONObject().put("silk_id", config.silkId), useAuth = true)
    }

    /** 签到动作（SignInLottery，返回 prizes/point/score） */
    suspend fun signInLottery(): JSONObject {
        return call("SilkwormVip", "VipRightsService.SignInLottery",
            JSONObject().put("silk_id", config.silkId), useAuth = true, noDelay = true)
    }

    // ── 元宝乐园（契约与 NAS 脚本 v4.9.x 一致：send_channel=1 必需，勿改）──

    /** 抽奖配置：lottery_times 当日已抽 / cost 单价 / daily_limit 日限 / activity_ids 奖池活动 */
    suspend fun yuanbaoLotteryInfo(): JSONObject {
        return call("ActivityTask", "ActivityTaskMobileService.YbLotteryInfo",
            JSONObject().put("silk_id", config.silkId), useAuth = true, noDelay = true)
    }

    /** 元宝余额（yb_point） */
    suspend fun yuanbaoBalance(): Long {
        val r = call("ActivityTask", "ActivityTaskMobileService.UserTaskV2",
            JSONObject().put("silk_id", config.silkId), useAuth = true, noDelay = true)
        return r.optLong("yb_point", r.optJSONObject("data")?.optLong("yb_point", 0L) ?: 0L)
    }

    /** 抽一次（body 契约见 NAS 脚本：send_channel=1 缺失会 20004 且照扣 200 元宝） */
    suspend fun yuanbaoLotteryOnce(): JSONObject {
        return call("ActivityTask", "ActivityTaskMobileService.YbLottery",
            JSONObject().apply {
                put("silk_id", config.silkId)
                put("send_channel", 1)
                put("user_id", config.userId.toLongOrNull() ?: 0L)
                put("app_id", 10)
            }, useAuth = true, noDelay = true)
    }

    /** 查询待收奖励（status=1） */
    suspend fun yuanbaoPendingRecords(): JSONObject {
        return call("ActivityTask", "ActivityTaskMobileService.GetUnReceivedPointRecords",
            JSONObject().apply {
                put("silk_id", config.silkId)
                put("page", 1)
                put("page_size", 5)
                put("status", 1)
                put("user_id", config.userId.toLongOrNull() ?: 0L)
                put("app_id", 10)
            }, useAuth = true, noDelay = true)
    }

    /** 一键收取待领奖励（幂等，响应 point=本次收取积分） */
    suspend fun yuanbaoCollect(): JSONObject {
        return call("ActivityTask", "ActivityTaskMobileService.CollectPoints",
            JSONObject().apply {
                put("silk_id", config.silkId)
                put("user_id", config.userId.toLongOrNull() ?: 0L)
                put("app_id", 10)
            }, useAuth = true, noDelay = true)
    }

    /** 奖池映射（按 activity_ids 逐个拉取，pic/prize_pic → reward_name） */
    suspend fun rewardPools(activityIds: List<Long>): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        for (aid in activityIds) {
            try {
                val r = call("MarketingActivityApi", "ActivityApiService.RewardPools",
                    JSONObject().apply {
                        put("activity_id", aid)
                        put("user_id", config.userId.toLongOrNull() ?: 0L)
                        put("silk_id", config.silkId)
                        put("app_id", 10)
                    }, useAuth = true, noDelay = true)
                val pools = r.optJSONObject("data")?.optJSONArray("reward_pools") ?: continue
                for (i in 0 until pools.length()) {
                    val it = pools.optJSONObject(i) ?: continue
                    val name = it.optString("reward_name", "") ?: continue
                    for (k in listOf("pic", "prize_pic")) {
                        val url = it.optString(k, "")
                        if (url.isNotEmpty()) out.add(url.substringAfterLast('/') to name)
                    }
                }
            } catch (_: Exception) {}
        }
        return out
    }

    suspend fun checkIn(): String {        val body = JSONObject().put("silk_id", config.silkId)
        val status = call("SilkwormVip", "VipRightsService.UserSignInDays", body, useAuth = true, noDelay = true)
        val alreadySigned = status.optBoolean("is_today_signed", false)
        val currentDays = status.optInt("days", 0)

        if (alreadySigned) {
            return "今日已签（连续${currentDays}天）"
        }

        // 真正的会员签到动作接口：SignInLottery（打开会员专区自动执行）
        return try {
            val lotteryRes = call("SilkwormVip", "VipRightsService.SignInLottery", body, useAuth = true, noDelay = true)
            val code = lotteryRes.optJSONObject("status")?.optInt("code", -1) ?: -1
            if (code == 0) {
                val prizeName = lotteryRes.optJSONArray("prizes")?.optJSONObject(0)?.optString("name", "") ?: ""
                val point = lotteryRes.optInt("point", 0)
                val prizeInfo = buildString {
                    if (prizeName.isNotEmpty()) append(prizeName)
                    if (point > 0) append("+${point}积分")
                }
                val infoStr = if (prizeInfo.isNotEmpty()) "[$prizeInfo]" else ""
                "签到成功$infoStr（连续${currentDays + 1}天）"
            } else {
                val msg = lotteryRes.optJSONObject("status")?.optString("msg", "未知") ?: "未知"
                "签到接口返回: $msg（连续${currentDays}天）"
            }
        } catch (e: Exception) {
            "签到失败: ${e.message?.take(30)}"
        }
    }

    suspend fun doMixCall() {
        if (Random.nextDouble() < 0.2) {
            try {
                val keyword = listOf("奶茶", "炸鸡", "烧烤", "米线", "面", "咖啡").random()
                val body = JSONObject().apply {
                    put("silk_id", 0)
                    put("latitude", location.latitude.toDouble())
                    put("longitude", location.longitude.toDouble())
                    put("promotion_sort", 1)
                    put("store_platform", 0)
                    put("store_type", 99)
                    put("offset", 0)
                    put("number", 5)
                    put("keyword", keyword)
                    put("promotion_category", 0)
                    put("app_id", 16)
                }
                call("SilkwormRec", "RecService.SearchStorePromotionList", body, useAuth = false)
            } catch (_: Exception) {
            }
        }
    }

    /**
     * 抢单
     * @param promotionId 数字活动ID
     * @param storePlatform 1=美团 2=饿了么 3=京东
     * @param redPackId 红包 ID（RedPackService.GetAppRedPackList 的 user_red_pack_id）。
     *        null = 不使用红包——官方无红包请求体里没有 redpack_id 键，这里保持一致不传
     *        （旧版写死 200846920 是一个早已失效的红包 ID，服务端可能连带拒绝抢单）。
     */
    suspend fun grabOrder(
        promotionId: Long,
        storePlatform: Int,
        advanceOrder: Boolean = false,
        redPackId: Long? = null,
    ): GrabResult {
        val body = JSONObject().apply {
            put("latitude", location.latitude.toDouble())
            if (redPackId != null && redPackId > 0) put("redpack_id", redPackId)
            put("city_code", location.cityCode)
            put("store_platform", storePlatform)
            put("longitude", location.longitude.toDouble())
            put("if_advance_order", advanceOrder)
            put("promotion_id", promotionId)
            put("silk_id", config.silkId)
        }
        return try {
            // 抢单/超前抢单是用户感知且抢库存的延迟敏感路径，不能吃通用防封随机延迟（0.5–2s）
            val data = call("Silkworm", "SilkwormService.GrabPromotionQuota", body, noDelay = true)
            val orderId = data.optString("promotion_order_id", "")
            val orderIdLong = data.optLong("promotion_order_id", 0L)
            // 错误码/消息有两层：顶层 code/ret/msg，或嵌套 status 对象
            // （如 {"status":{"code":5,"msg":"活动已结束"}}——只读顶层会漏掉真实原因）
            val st = data.optJSONObject("status")
            val statusCode = st?.optInt("code", 0) ?: 0
            val statusMsg = st?.optString("msg", "") ?: ""
            val code = data.optInt("code", data.optInt("ret", statusCode))
            val serverMsg = listOf(
                data.optString("msg", ""),
                data.optString("message", ""),
                data.optString("errmsg", ""),
                statusMsg,
            ).firstOrNull { it.isNotEmpty() } ?: ""
            // 判定成功：无任何错误码且返回了有效的 promotion_order_id
            val isSuccess = code == 0 && statusCode == 0 && orderId.isNotEmpty() && orderIdLong != 0L
            val failMsg = if (!isSuccess) {
                serverMsg.ifEmpty {
                    when {
                        code != 0 -> "服务器返回错误码 $code"
                        orderId.isEmpty() -> "服务器未返回订单ID（可能活动未开始或库存不足）"
                        else -> "未知错误"
                    }
                }
            } else ""
            GrabResult(
                success = isSuccess,
                promotionId = promotionId,
                orderId = orderId,
                promotionOrderId = orderIdLong,
                timeout = data.optLong("timeout", 0L),
                message = failMsg,
                rawResponse = data.toString(),
                code = if (statusCode != 0) statusCode else code,
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            // 协程取消必须透传，否则停止监控时挂起中的抢单会"假装失败"
            throw e
        } catch (e: ApiException) {
            com.yourname.xiaocan.util.LogBuffer.log("Grab API: " + (e.message ?: "null"))
            GrabResult(false, message = "API错误: " + (e.message ?: "未知"), promotionId = promotionId)
        } catch (e: Exception) {
            val msg = e.message ?: e.javaClass.simpleName
            com.yourname.xiaocan.util.LogBuffer.log("Grab err: " + msg)
            GrabResult(false, message = "错误: " + msg, promotionId = promotionId)
        }
    }

    /** 已抢订单列表（status=99 全部） */
    suspend fun getPromotionOrders(orderStatus: Int = 99): List<com.yourname.xiaocan.data.model.PromotionOrder> {
        val body = JSONObject().apply {
            put("silk_id", config.silkId)
            put("order_status", orderStatus)
            put("offset", 0)
            put("number", 20)
        }
        val data = call("Silkworm", "SilkwormService.GetPromotionOrderList", body)
        val list = data.optJSONArray("order_list") ?: JSONArray()
        return (0 until list.length()).map { i ->
            parsePromotionOrder(list.getJSONObject(i))
        }
    }

    private fun parsePromotionOrder(obj: JSONObject): com.yourname.xiaocan.data.model.PromotionOrder {
        val sp = obj.optJSONObject("store_promotion") ?: JSONObject()
        val store = sp.optJSONObject("store") ?: JSONObject()
        val promotion = sp.optJSONObject("promotion") ?: JSONObject()

        // 已抢订单的平台字段在订单根级：store_platform (1=美团, 2=饿了么, 3=京东)
        val platformType = obj.optInt("store_platform", 0)
        val platformName = when (platformType) {
            1 -> "美团"
            2 -> "饿了么"
            3 -> "京东"
            else -> "未知"
        }
        val orderIdStr = obj.optString("order_id_str", "")
        val serverOrderTime = obj.optLong("order_time", 0L) * 1000
        val timeoutTime = obj.optLong("timeout_time", 0L) * 1000L
        // 部分订单（Feed/品牌券渠道报名）的 store_promotion 不返回 rebate_condition_str，
        // 但 rebate_condition 整型字段始终存在，按官方文案回填，保证反馈类型正常显示
        val rcInt = sp.optInt("rebate_condition", promotion.optInt("rebate_condition", 0))
        val rcStr = sp.optString("rebate_condition_str",
            promotion.optString("rebate_condition_str", "")).ifEmpty {
            when (rcInt) {
                99 -> "无需反馈"
                1 -> "文字反馈"
                6 -> "图片反馈"
                2 -> "用餐反馈（需含字含图）"
                else -> ""
            }
        }
        return com.yourname.xiaocan.data.model.PromotionOrder(
            promotionOrderId = obj.optLong("promotion_order_id", 0L),
            orderIdStr = orderIdStr,
            status = obj.optInt("order_status", obj.optInt("status", 0)),
            name = store.optString("name", promotion.optString("name", "")),
            platform = platformName,
            orderAmount = obj.optDouble("store_platform_order_money", 0.0) / 100,
            cashbackAmount = obj.optDouble("user_rebate", 0.0) / 100,
            createTime = if (serverOrderTime > 0) serverOrderTime else parseOrderTime(orderIdStr),
            icon = normalizeIcon(store.optString("icon", "")),
            pid = promotion.optLong("promotion_id", promotion.optLong("id", 0L)).toString(),
            rebateConditionStr = rcStr,
            timeoutTime = timeoutTime,
            storeId = store.optLong("store_id", store.optLong("id", 0L)),
        )
    }

    /**
     * 从订单号前几位解析下单时间。
     * 订单号形如 202601010000000000001，前 10 位 2026010100 表示 2026-01-01 00:00。
     */
    private fun parseOrderTime(orderIdStr: String): Long {
        if (orderIdStr.length < 10) return 0L
        val year = orderIdStr.substring(0, 4).toIntOrNull() ?: return 0L
        val month = orderIdStr.substring(4, 6).toIntOrNull() ?: return 0L
        val day = orderIdStr.substring(6, 8).toIntOrNull() ?: return 0L
        val hour = orderIdStr.substring(8, 10).toIntOrNull() ?: return 0L
        if (year < 2020 || month !in 1..12 || day !in 1..31 || hour !in 0..23) return 0L
        val cal = java.util.Calendar.getInstance()
        cal.set(year, month - 1, day, hour, 0, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    private fun round(value: Double) = Math.round(value * 100) / 100.0
}

data class GrabResult(
    val success: Boolean,
    val promotionId: Long,
    val orderId: String = "",
    val promotionOrderId: Long = 0L,
    val timeout: Long = 0L,
    val message: String = "",
    val rawResponse: String = "",
    /** 服务器业务码（嵌套 status.code 优先），用于区分永久失败（如 5 活动已结束 / 6 名额已抢完） */
    val code: Int = 0,
)
