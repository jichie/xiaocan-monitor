package com.yourname.xiaocan.data.api

import com.yourname.xiaocan.data.model.AppConfig
import org.json.JSONArray
import org.json.JSONObject

/**
 * 账号信息（HAR 2026-10-25 GetClientUserInfo 实测字段）。
 * 金额单位：silk / withdrawing / withdraw_total 均为「分」
 * （withdraw_total=66058 → 660.58 元；蚕豆 1 = 0.01 元）。
 */
data class AccountInfo(
    val nickname: String,
    /** 头像 URL（thirdwx.qlogo.cn 微信头像，可为空串） */
    val avatar: String,
    val silkId: Int,
    val userId: String,
    /**
     * 可用蚕豆余额（分）＝已返现但尚未提现的金额（1400 → 14.00 元）。
     * 蚕豆余额的唯一来源：UserTaskV2 的 yb_point 是元宝/积分（20450 是积分不是返现），
     * 已不再作为余额使用。
     */
    val silk: Long,
    /** 提现中（分） */
    val withdrawing: Long,
    /** 累计提现（分） */
    val withdrawTotal: Long,
    /** 已邀请人数 */
    val inviteUserNumber: Int,
    /** 当前等级（vip_level_info.new_level 优先，回退 client_vip.level，0 = 无） */
    val vipLevel: Int,
)

/**
 * 提现记录（HAR GetClientWithdrawList 实测；字段与官方反编译
 * com/realtech/data/promotion/ClientWithdrawRecord 完全一致）。
 */
data class WithdrawRecord(
    val id: Long,
    /** 提现蚕豆数（分） */
    val silk: Long,
    /** 到账金额（分） */
    val amount: Long,
    /** 申请时间，已归一化为毫秒 */
    val createTime: Long,
    /** 1 = 成功（HAR 仅出现过 1；0 推测为处理中，其余值不确定） */
    val status: Int,
    /** 红包提现状态 0 = 非红包（HAR 实测值） */
    val rpStatus: Int,
    /** 提现渠道：1 = 支付宝（HAR 实测值） */
    val withdrawChannel: Int,
    /** 提现类型：HAR 出现 2 / 6，用户确认均为支付宝提现 */
    val mode: Int,
)

/**
 * 用户卡券。wire 字段来自官方反编译 UserCardEntity$$serializer /
 * Card$$serializer（snake_case），一处 HAR 佐证：card_types:[8] 请求结构。
 * 服务端每条记录 = 一张券，同 card.id 的多条即为多张同类券。
 */
data class UserCard(
    val id: Long,
    /** 券模板 id（card.id），用于同类聚合计数 */
    val cardId: Long,
    /** 券名称（card.name） */
    val name: String,
    /** 券说明（card.desc：使用门槛 / 适用范围等官方文案） */
    val desc: String,
    /** 券类型（card.card_type），见 CARD_TYPE_NAMES */
    val type: Int,
    /** 有效期，已归一化为毫秒；0 表示服务端未下发 */
    val expireTime: Long,
    /** 0 = 未使用 1 = 已使用 2 = 已过期（官方 CardStatus 枚举） */
    val status: Int,
    /** 券面额（UserCardEntity.couponPrice，注意官方就是 camelCase；单位不确定） */
    val couponPrice: Double,
    /** 返利额（UserCardEntity.rebate；单位不确定，与 couponPrice 同口径） */
    val rebate: Double,
)

/** 卡券数量汇总（HAR GetUserCardNumber 实测：{"can_use_number":23,"expiring_soon_number":1}） */
data class CardNumberInfo(
    val canUseNumber: Int,
    val expiringSoonNumber: Int,
)

/**
 * 「我的红包」明细项。wire 字段来自官方 App「我的红包」页接口
 * RedPackService.GetAppRedPackList 的用户抓包实测（snake_case），
 * unused_items / used_items 两个数组的元素同构，共用本 data class。
 * 注意：旧版用的 GetUserOrderRedPackInfoList 是「红包雨/拼单」类记录
 * （永远只有几条过期旧包），不是「我的可用红包」，相关代码已整体删除。
 */
data class RedPack(
    /** user_red_pack_id */
    val id: Long,
    /** 名称（如「会员每日签到红包」） */
    val name: String,
    /** 副标题（如「满返活动可用，24小时有效」） */
    val info: String,
    /** 红包图标 URL（可为空串，UI 可选展示） */
    val icon: String,
    /** 生效时间 begin_time，已归一化为毫秒；0 = 未知 */
    val beginTime: Long,
    /** 到期时间 end_time，已归一化为毫秒；0 = 未知 */
    val endTime: Long,
    /** 金额（reward_num，单位分）：5 → 0.05 元，展示时 /100 两位小数 */
    val rewardNum: Long,
)

/**
 * 「我的红包」两组列表：unused = 未使用（官方「未使用」标签页，与
 * GetUserRedPackNum 的 num 一致），used = 已使用/已过期（官方「已使用」
 * 「已过期」两个标签页的数据，服务端统一放在 used_items 下发）。
 */
data class AppRedPacks(
    val unused: List<RedPack>,
    val used: List<RedPack>,
)

/**
 * 「我的」页账号资产接口封装。
 * 所有 servername / methodname / body / 响应字段均经过两路校准：
 * 1. HAR 实抓（gw.xiaocantech.com/rpc，2026-10-25）；
 * 2. 官方脱壳 dex 反编译（analysis/jadx2/sources，realtech 包）。
 * 签名头与错误处理复用 XiaochanApi.call。
 */
class AccountApi(
    private val api: XiaochanApi,
    private val config: AppConfig,
) {
    companion object {
        /**
         * 服务端 *_time 字段有两种口径（秒或毫秒），按数量级归一：
         * 秒级时间戳恒小于 1e11（公元 2286 年），毫秒级当前约 1.7e12。
         */
        fun toMillis(v: Long): Long = when {
            v <= 0L -> 0L
            v < 100_000_000_000L -> v * 1000L
            else -> v
        }

        /**
         * 卡券类型完整枚举（官方反编译
         * com/realtech/logic/feature/order/data/UserCardType.java，13 种）：
         * 0=工单券 1=超前抢单券 2=延时券 3=会员专享券 4=当日延时券 5=先付券
         * 6=改单号券 7=订单复活券 8=会员加蚕豆券 9=探店券 10=公益券
         * 14=免单券 15=免追评券。
         * 中文标签由枚举名翻译（3/4/9/10/15 的官方中文文案未在反编译资源中确认）。
         */
        val CARD_TYPE_NAMES: Map<Int, String> = mapOf(
            0 to "工单券",
            1 to "超前抢单券",
            2 to "延时券",
            3 to "会员专享券",
            4 to "当日延时券",
            5 to "先付券",
            6 to "改单号券",
            7 to "订单复活券",
            8 to "会员加蚕豆券",
            9 to "探店券",
            10 to "公益券",
            14 to "免单券",
            15 to "免追评券",
        )

        /** 全部卡券类型，GetUserCardList 的 card_types 必须传全，否则只返回传入类型的券 */
        val ALL_CARD_TYPES: List<Int> = CARD_TYPE_NAMES.keys.sorted()

        /**
         * 提现渠道文案：提现记录的 mode 2 / 6 用户确认均为支付宝；
         * 其余值语义未证实，如实显示「渠道N」避免编造误导。
         */
        fun withdrawChannelName(channel: Int): String = when (channel) {
            2 -> "支付宝"
            6 -> "支付宝"
            else -> "渠道$channel"
        }

        /**
         * 提现状态文案。抓包只确认 status=1 为成功；其余值语义未证实，
         * 统一显示「状态N」避免编造中文误导用户。
         */
        fun withdrawStatusName(status: Int): String = when (status) {
            1 -> "成功"
            else -> "状态$status"
        }
    }

    /**
     * 账号信息 + 蚕豆资产：Silkworm / SilkwormService.GetClientUserInfo。
     * body 照抄 HAR：{"silk_id","inviter_silk_id":0,"user_id","app_id":16}。
     * 响应挂在 user_info 键下（HAR 实测；旧代码找的 client_user_info/info 是错的）。
     */
    suspend fun fetchAccountInfo(): AccountInfo {
        val body = JSONObject().apply {
            put("silk_id", config.silkId)
            put("inviter_silk_id", 0)
            put("user_id", config.userId.toLongOrNull() ?: 0L)
            put("app_id", 16)
        }
        val res = api.call("Silkworm", "SilkwormService.GetClientUserInfo", body, useAuth = true, noDelay = true)
        val cu = res.optJSONObject("user_info")
            ?: res.optJSONObject("client_user_info")
            ?: res.optJSONObject("info")
            ?: JSONObject()
        return AccountInfo(
            nickname = cu.optString("nickname", cu.optString("nick_name", "")).ifBlank { "蚕友" },
            avatar = cu.optString("avatar", ""),
            silkId = cu.optLong("silk_id", config.silkId.toLong()).toInt(),
            userId = config.userId,
            silk = cu.optLong("silk", 0L),
            withdrawing = cu.optLong("withdrawing", 0L),
            withdrawTotal = cu.optLong("withdraw_total", 0L),
            inviteUserNumber = cu.optInt("invite_user_number", 0),
            // 真实等级在 vip_level_info.new_level（HAR 实测：client_vip.level=2 是旧会员
            // 字段，new_level=4 才是当前等级）；new_level 取不到或 <=0 再回退旧字段
            vipLevel = (cu.optJSONObject("vip_level_info")?.optInt("new_level", 0) ?: 0)
                .takeIf { it > 0 }
                ?: (cu.optJSONObject("client_vip")?.optInt("level", 0) ?: 0),
        )
    }

    /**
     * 提现动作：Silkworm / SilkwormService.ClientWithdraw（官方抓包定案，取代 H5 提现页）。
     * body {"silk","silk_id","channel":1}——channel=1 为支付宝；
     * silk 是整数分值（抓包 1400 = 14.00），须传 user_info.silk 的原始值（返现口径），
     * 不能先除 100。call 只抛 HTTP 异常，业务码 status.code 由这里校验。
     */
    suspend fun clientWithdraw(silk: Int) {
        val body = JSONObject().apply {
            put("silk", silk)
            put("silk_id", config.silkId)
            put("channel", 1)
        }
        val res = api.call("Silkworm", "SilkwormService.ClientWithdraw", body, useAuth = true, noDelay = true)
        // 成功响应 {"status":{"code":0},"cw_list":[...]}；code!=0 时 msg 里是官方拒绝原因
        val code = res.optJSONObject("status")?.optInt("code") ?: -1
        if (code != 0) {
            val msg = res.optJSONObject("status")?.optString("msg", "") ?: ""
            throw XiaochanApi.ApiException("提现失败(code=$code)：${msg.ifBlank { "未知原因" }}")
        }
    }

    /**
     * 提现记录：Silkworm / SilkwormService.GetClientWithdrawList。
     * body 照抄抓包：{"number":10,"offset":0,"silk_id"}。
     * silk / amount 单位为分（1400 = 14.00），展示时 /100 两位小数。
     * 我的页折叠区懒加载：首次展开与下拉刷新（展开态）才调用。
     */
    suspend fun fetchWithdrawList(number: Int = 10, offset: Int = 0): List<WithdrawRecord> {
        val body = JSONObject().apply {
            put("number", number)
            put("offset", offset)
            put("silk_id", config.silkId)
        }
        val res = api.call("Silkworm", "SilkwormService.GetClientWithdrawList", body, useAuth = true, noDelay = true)
        val list = res.optJSONArray("list") ?: JSONArray()
        return (0 until list.length()).mapNotNull { i ->
            val o = list.optJSONObject(i) ?: return@mapNotNull null
            WithdrawRecord(
                id = o.optLong("id", 0L),
                silk = o.optLong("silk", 0L),
                amount = o.optLong("amount", 0L),
                createTime = toMillis(o.optLong("create_time", 0L)),
                status = o.optInt("status", 0),
                rpStatus = o.optInt("rp_status", 0),
                // HAR 下发 withdraw_channel（snake），反编译属性名 withdrawChannel，两个都兼容
                withdrawChannel = o.optInt("withdraw_channel", o.optInt("withdrawChannel", 0)),
                mode = o.optInt("mode", 0),
            )
        }
    }

    /**
     * 卡券列表：SilkwormCard / SilkwormCardService.GetUserCardList。
     * card_types 传全部 13 种（官方 UserCardType 全集，含超前抢单券 type=1），
     * 否则服务端只返回传入类型（HAR 里只传 [8] 时列表为空、can_use_number 却是 23）。
     * status=0 只拉未使用（官方 CardStatus.card_status_not_used）。
     */
    suspend fun fetchUserCards(): List<UserCard> {
        val body = JSONObject().apply {
            put("silk_id", config.silkId)
            put("number", 100)
            put("offset", 0)
            put("card_types", JSONArray(ALL_CARD_TYPES))
            put("status", 0)
        }
        val res = api.call("SilkwormCard", "SilkwormCardService.GetUserCardList", body, useAuth = true, noDelay = true)
        val list = res.optJSONArray("list") ?: JSONArray()
        return (0 until list.length()).mapNotNull { i ->
            val o = list.optJSONObject(i) ?: return@mapNotNull null
            val card = o.optJSONObject("card") ?: JSONObject()
            UserCard(
                id = o.optLong("id", 0L),
                cardId = card.optLong("id", 0L),
                name = card.optString("name", ""),
                desc = card.optString("desc", ""),
                type = card.optInt("card_type", card.optInt("type", -1)),
                expireTime = toMillis(o.optLong("expire_time", card.optLong("expiration_time", 0L))),
                status = o.optInt("status", 0),
                couponPrice = o.optDouble("couponPrice", o.optDouble("coupon_price", 0.0)),
                rebate = o.optDouble("rebate", 0.0),
            )
        }
    }

    /**
     * 卡券数量汇总：SilkwormCard / SilkwormCardService.GetUserCardNumber。
     * body 照抄 HAR：{"silk_id","card_number_mode":1}（mode 1 = 汇总，不按类型过滤）。
     */
    suspend fun fetchCardNumber(): CardNumberInfo {
        val body = JSONObject().apply {
            put("silk_id", config.silkId)
            put("card_number_mode", 1)
        }
        val res = api.call("SilkwormCard", "SilkwormCardService.GetUserCardNumber", body, useAuth = true, noDelay = true)
        return CardNumberInfo(
            canUseNumber = res.optInt("can_use_number", res.optInt("canUserNumber", 0)),
            expiringSoonNumber = res.optInt("expiring_soon_number", res.optInt("expiringSoonNumber", 0)),
        )
    }

    /**
     * 红包数量：RedPackService / RedPackService.GetUserRedPackNum。
     * dex serializer 定案：num 就在响应顶层（{"status":{...},"num":1}），
     * 不在 data 里——旧版先找 red_pack_num/data.num 导致永远取 0。
     */
    suspend fun fetchRedPackNum(): Int {
        val res = api.call("RedPackService", "RedPackService.GetUserRedPackNum",
            JSONObject().put("silk_id", config.silkId), useAuth = true, noDelay = true)
        // 顶层 num 第一优先（官方定案），其余键仅为兼容旧网关命名兜底
        return res.optInt("num", res.optInt("red_pack_num", res.optInt("number", 0)))
    }

    /**
     * 「我的红包」明细：RedPackService / RedPackService.GetAppRedPackList。
     * 这是官方 App「我的红包」页真正调用的接口（用户抓包实测定案）：
     * body {"page":1,"page_size":15,"silk_id","app_id":16}，
     * 响应 {"status":{...},"unused_items":[...],"used_items":[...]}。
     * unused_items = 未使用红包（与 GetUserRedPackNum 的 num 一致），
     * used_items = 已使用/已过期红包。金额字段是 reward_num 且单位为分
     * （5 → ¥0.05）。旧接口 GetUserOrderRedPackInfoList 是红包雨/拼单记录，
     * 只会返回过期旧包，已连同解析代码整体删除。
     */
    suspend fun fetchAppRedPacks(): AppRedPacks {
        val body = JSONObject().apply {
            put("page", 1)
            put("page_size", 15)
            put("silk_id", config.silkId)
            put("app_id", 16)
        }
        val res = api.call("RedPackService", "RedPackService.GetAppRedPackList", body, useAuth = true, noDelay = true)
        return AppRedPacks(
            unused = parseRedPackItems(res.optJSONArray("unused_items")),
            used = parseRedPackItems(res.optJSONArray("used_items")),
        )
    }

    /** unused_items / used_items 数组解析：字段以官方「我的红包」页抓包为准，不做多候选猜测 */
    private fun parseRedPackItems(arr: JSONArray?): List<RedPack> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            RedPack(
                id = o.optLong("user_red_pack_id", 0L),
                name = o.optString("name", ""),
                info = o.optString("info", ""),
                icon = o.optString("icon", ""),
                beginTime = toMillis(o.optLong("begin_time", 0L)),
                endTime = toMillis(o.optLong("end_time", 0L)),
                rewardNum = o.optLong("reward_num", 0L),
            )
        }
    }
}
