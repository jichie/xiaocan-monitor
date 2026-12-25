package com.yourname.xiaocan.autoreview

/** 一次自动审核需要的订单上下文（来自已抢订单卡片）。 */
data class AutoReviewOrder(
    val promotionOrderId: Long,
    /** 小蚕平台值：1=美团 2=饿了么 3=京东（StorePlatform） */
    val storePlatform: Int,
    val platformName: String,
    val storeName: String,
    val platformOrderId: String,
    val orderAmount: Double,
    val cashbackAmount: Double,
    val rebateConditionStr: String,
    val xcStoreId: Long = 0L,
) {
    /** 自动审核协议里的平台值：0=美团 1=饿了么 2=京东（OrderPlatform） */
    val orderPlatformValue: Int
        get() = when (storePlatform) {
            1 -> 0
            2 -> 1
            3 -> 2
            else -> 0
        }
}

/** WebView 抓取结果。 */
data class OrderPageCapture(
    val url: String,
    val title: String,
    val html: String,
    val text: String,
    /**
     * 官方 getAuthValue 口径的取字段文本（querySelector('div').textContent）：
     * textContent 连折叠/隐藏区块一起带上，京东折叠订单详情里的订单号/
     * 下单时间/实付款靠它提取；空时字段提取退回 text（innerText）。
     * s 字段（官方 getHtmlContent 口径）仍然只用 text。
     */
    val textAll: String = "",
    val screenshot: ByteArray,
    val screenshotMime: String = "image/jpeg",
    val screenshotExt: String = "jpg",
    /** 平台登录态：userId / token / uuid / cookie 等，官方 LoginUploadUseCase 用 */
    val loginKvs: List<Pair<String, String>> = emptyList(),
)

/** 自动审核提交结果。 */
data class AutoReviewResult(
    val ok: Boolean,
    val message: String,
    val detail: String = "",
)