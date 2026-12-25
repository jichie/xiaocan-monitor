package com.yourname.xiaocan.data.model

data class StorePromotion(
    val name: String,
    val sid: Long,
    val pid: String,
    val platform: String,
    val orderAmount: Double,
    val rebate: Double,
    val net: Double,
    val stock: Int,
    val distance: Int,
    val startTime: String,
    val icon: String = "",  // 门店图标 URL
    val promotionId: Long = 0L,  // 数字活动ID，用于抢单
    val platformType: Int = 0,   // 1=美团 2=饿了么 3=京东
    val endTime: String = "",
    val address: String = "",
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val rebateCondition: Int = 0,
) {
    val feedbackShort: String
        get() = when (rebateCondition) {
            99 -> "无需评价"
            1 -> "文字反馈"
            6 -> "图片反馈"
            else -> "图文反馈"
        }

    fun toPushMessage(): String = buildString {
        appendLine("小蚕霸王餐")
        appendLine("门店：$name")
        appendLine("平台：$platform")
        appendLine("下单：${orderAmount}元  返利：${rebate}元")
        appendLine("实付：${net}元")
        appendLine("库存：$stock  距离：${distance}m")
        appendLine("开始：$startTime")
        appendLine("活动ID：$pid")
    }
}
