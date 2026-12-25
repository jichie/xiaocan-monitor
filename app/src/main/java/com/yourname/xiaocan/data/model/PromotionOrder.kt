package com.yourname.xiaocan.data.model

/**
 * 已抢到的订单（小蚕 promotion order）
 */
data class PromotionOrder(
    val promotionOrderId: Long,
    val orderIdStr: String,
    val status: Int,
    val name: String,
    val platform: String,
    val orderAmount: Double,
    val cashbackAmount: Double,
    val createTime: Long,
    val icon: String = "",
    val pid: String = "",
    val rebateConditionStr: String = "",
    val timeoutTime: Long = 0L,   // 小蚕服务端真实的凭证提交截止时间（毫秒戳）
    val storeId: Long = 0L,       // 小蚕门店 ID（自动审核 UPO 报文需要）
)
