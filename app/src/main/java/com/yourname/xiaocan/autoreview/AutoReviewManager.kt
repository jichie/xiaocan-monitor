package com.yourname.xiaocan.autoreview

import android.content.Context
import android.provider.Settings
import com.yourname.xiaocan.data.api.XiaochanApi
import com.yourname.xiaocan.data.model.Location
import com.yourname.xiaocan.data.repository.XiaochanRepository
import com.yourname.xiaocan.util.LogBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 复刻官方 WebView 自动审核（字段/顺序严格对照反编译源码）：
 *   UploadStoreGoods（getWMOrderInfo 桥 → 商品明细）
 *   → UPO 选单上报（tryGetOrders 桥，report_type=5）
 *   → LOGIN（report_type=3）→ Suo 加密上报（report_type=0）
 *   → 订单 OCR → UploadOrderVoucher 完整凭证
 *
 * 官方依据：
 *  - WebSubmitOrderUseCase.prepare：getPlatformHtmlContent → HtmlUpload →
 *    getUserIdV2 → getKV → LOGIN → Suo（美团 s = 页面 innerText 全文，见 buildSuoS）
 *  - dec_mt_mt_common.js：getKV(kvs 的内容)；getAuthValue 喂 UploadStoreGoods/UPO
 *  - takeshot.js：订单截图 = html2canvas scale=1 PNG（宽 ≈391）
 * 所有上报字段按官方 ReportOrder 序列化名生成（null/默认值不序列化），
 * 加密方式见 [ScriptCrypto]。
 */
class AutoReviewManager(private val context: Context) {

    private val repository = XiaochanRepository.getInstance(context)

    suspend fun submit(
        order: AutoReviewOrder,
        capture: OrderPageCapture,
        platformOrderId: String,
        storeName: String,
        storeAddress: String,
        evaluationScreenshot: ByteArray? = null,
        storeAddressScreenshot: ByteArray? = null,
        onProgress: suspend (String) -> Unit = {},
    ): AutoReviewResult = withContext(Dispatchers.IO) {
        val detail = StringBuilder()
        try {
            val cfg = repository.currentConfig()
            if (cfg.token.isBlank() || cfg.userId.isBlank() || cfg.silkId == 0) {
                return@withContext AutoReviewResult(false, "未配置小蚕登录凭证")
            }
            val enabled = repository.getEnabledLocations()
            val cityCode = enabled.firstOrNull()?.cityCode ?: 310100
            val api = XiaochanApi(
                Location(0, "submit-voucher", "0", "0", cityCode, true, 0),
                cfg
            )
            val deviceId = Settings.Secure.getString(
                context.contentResolver, Settings.Secure.ANDROID_ID
            ) ?: ""

            // 本地订单行可能还没有 storeId（老库/未刷新），提交前从订单列表接口取一次最新值；
            // 顺带取 order_status：官方 NormalOrderParamsFactory 在
            // order_status_reviewed(2) 时把 if_supplemental 置 true（已审核单的补交）
            var xcStoreId = order.xcStoreId
            var supplemental = false
            try {
                val fresh = api.getPromotionOrders().firstOrNull {
                    it.promotionOrderId == order.promotionOrderId
                }
                if (fresh != null) {
                    if (xcStoreId == 0L) xcStoreId = fresh.storeId
                    supplemental = fresh.status == 2
                    detail.appendLine(
                        "order refresh: storeId ${order.xcStoreId}->$xcStoreId " +
                            "status=${fresh.status} supplemental=$supplemental"
                    )
                } else {
                    detail.appendLine("order refresh: 列表里没找到本单")
                }
            } catch (e: Exception) {
                detail.appendLine("order refresh failed: ${e.message}")
            }
            val reportOrder = order.copy(xcStoreId = xcStoreId)

            val needsEvaluation = !order.rebateConditionStr.contains("无需")
            detail.appendLine("needsEvaluation=$needsEvaluation rebate=${order.rebateConditionStr}")

            val uploader = CosUploader(api)
            val stamp = System.currentTimeMillis()

            onProgress("上传订单页截图...")
            // 官方 takeshot.js：html2canvas scale=1 → PNG，宽度 = WebView CSS 宽（≈391）。
            // 我们的拼接产物是 720 宽 JPEG；提交前统一缩到官方宽度并转 PNG，
            // 服务端 OCR / 审核按官方规格最稳（此前实测图太大 OCR 会失败）。
            var shotBytes = capture.screenshot
            var shotExt = capture.screenshotExt
            var shotMime = capture.screenshotMime
            val officialShot = toOfficialPng(capture.screenshot)
            if (officialShot != null) {
                shotBytes = officialShot
                shotExt = "png"
                shotMime = "image/png"
                detail.appendLine(
                    "screenshot normalized: ${capture.screenshot.size / 1024}KB " +
                        "${capture.screenshotExt} -> ${shotBytes.size / 1024}KB png"
                )
            } else {
                detail.appendLine("screenshot normalize failed: keep ${capture.screenshotExt}")
            }
            // 官方命名：<silk_id>_<promotion_order_id>_<ts>-xcapp.png
            val shotUrl = uploader.upload(
                shotBytes,
                "${cfg.silkId}_${order.promotionOrderId}_$stamp-xcapp.$shotExt",
                shotMime
            )
            detail.appendLine(
                "order screenshot: $shotUrl (${shotBytes.size / 1024}KB $shotExt)"
            )
            val shotIssue = uploader.verifyPublicUrl(shotUrl)
            if (shotIssue != null) {
                val text = "订单截图上传后无法正常访问：$shotIssue"
                detail.appendLine(text)
                LogBuffer.log("🧾 提交凭证: ${order.storeName} -> $text")
                return@withContext AutoReviewResult(false, text, detail.toString())
            }
            detail.appendLine("screenshot url check: ok")

            // 官方流程：HTML + 截图先走 Suo，Suo 的 result 就是订单检测结果
            var suoResult = JSONObject()
            var suoAttempted = false
            var suoCode = -1
            var suoMsg = ""
            try {
                onProgress("获取全局配置...")
                val global = api.getGlobalConfig()
                val cryptoKey = global.optString("s")
                if (cryptoKey.isNotBlank()) {
                    detail.appendLine("global_config: s=${cryptoKey.take(6)}...")
                    onProgress("上传订单页 HTML...")
                    val htmlUrl = uploader.upload(
                        capture.html.toByteArray(Charsets.UTF_8),
                        "order_${order.promotionOrderId}_$stamp.html",
                        "text/html; charset=utf-8"
                    )
                    detail.appendLine("html: $htmlUrl")

                    // 官方 Suo 的 s 字段（美团 platform=1）= getPlatformHtmlContent(1) 的返回，
                    // 即 getHtmlContent() 的「页面 innerText 全文」（step_two/platform_mt.js
                    // 解密原文：function getPlatformHtmlContent(platform){if(platform===1)
                    // {return getHtmlContent()} ...}）——不是 getAuthValue 的 JSON！
                    // getAuthValue 的 map 只通过 getWMOrderInfo 桥喂 UploadStoreGoods。
                    // 服务端用自己的正则从 s 文本里找「订单号/订单编号 + 数字」「合计 ¥xx」等；
                    // v374 只发 8 个 key 的 JSON，文本正则命中不了订单号 → code=2
                    // 「未找到订单号或与已提交订单号不一致」。
                    val platformInfo = buildPlatformInfo(reportOrder, platformOrderId, storeName, capture)
                    // 饿了么/京东：外层 store_address 为空时用平台页抓到的地址补，再退平台店名。
                    // 官方美团允许不带 store_address（有值才序列化），但饿了么服务端对
                    // report_type=0 的空地址敏感（实测疑似直接 code=3 提交信息错误）。
                    // 美团保持原值，零差异。
                    val suoStoreAddress = if (order.storePlatform != PlatformAdapters.MT) {
                        storeAddress.ifBlank { platformInfo.optString("store_address") }
                            .ifBlank { platformInfo.optString("shop_name") }
                    } else {
                        storeAddress
                    }
                    // 饿了么/京东 s 里的 dishes 与 preSuo 诊断共用一份提取结果；
                    // 美团 s 是纯文本（getHtmlContent），没有 dishes 字段
                    val eleDishes = if (order.storePlatform != PlatformAdapters.MT) {
                        PlatformAdapters.extractDishNames(order.storePlatform, capture.text)
                    } else {
                        emptyList()
                    }
                    val suoS = buildSuoS(
                        reportOrder, platformOrderId, suoStoreAddress, capture, platformInfo,
                        dishes = eleDishes,
                    )
                    detail.appendLine("platformInfo: ${platformInfo.toString().take(300)}")
                    if (order.storePlatform != PlatformAdapters.MT) {
                        // 饿了么/京东的 s 是纯 JSON（getElmJson 形态），直接打 key 列表
                        detail.appendLine("suo s: json(${suoS.length}) keys=${suoSTailKeys(suoS)}")
                    } else {
                        detail.appendLine(
                            "suo s: text=${capture.text.length} chars + json tail " +
                                "(official getHtmlContent form)"
                        )
                    }

                    // 官方 Suo 之前的前置上报（WebJavaScriptHolder + WebSubmitOrderUseCase.prepare）：
                    //   getWMOrderInfo 桥 → UploadStoreGoods（订单商品明细）
                    //   tryGetOrders 桥   → UPO（report_type=5，平台订单列表）
                    //   getUserIdV2/getKV → LOGIN（report_type=3）→ Suo（report_type=0）
                    var goodsOk = "err"
                    onProgress("上报订单商品（UploadStoreGoods）...")
                    try {
                        goodsOk = uploadStoreGoods(api, reportOrder, capture)
                    } catch (e: Exception) {
                        goodsOk = "err:${e.message?.take(40)}"
                        detail.appendLine("UploadStoreGoods failed: ${e.message}")
                    }
                    detail.appendLine("UploadStoreGoods: $goodsOk")

                    onProgress("上报选单（UPO）...")
                    var upoOk = "err"
                    try {
                        val upo = buildUpoReport(reportOrder, platformOrderId, storeName, platformInfo, capture)
                        val upoResp = api.suoReport(ScriptCrypto.encryptHex(upo.toString(), cryptoKey))
                        val upoCode = upoResp.optJSONObject("status")?.optInt("code", -1) ?: -1
                        upoOk = if (upoCode == 0) "ok" else "code$upoCode"
                        detail.appendLine("UPO status=$upoCode ${upoResp.toString().take(300)}")
                    } catch (e: Exception) {
                        detail.appendLine("UPO failed: ${e.message}")
                    }

                    // 官方 kvs = getKV()：userId/cssVersion/token/uuid/version("1.8")/cookie，
                    // 之后 App 再追加一条 HtmlKv("token", cookieToken)（WebSubmitOrderUseCase.prepare）
                    val kvs = JSONArray().apply {
                        capture.loginKvs.forEach { (k, v) ->
                            put(JSONObject().put("k", k).put("v", v))
                        }
                        val tokenKv = capture.loginKvs.firstOrNull { it.first == "token" }?.second ?: ""
                        put(JSONObject().put("k", "token").put("v", tokenKv))
                    }
                    // 官方 LOGIN / Suo 的 user_id 都是平台 userId（getUserIdV2），不是小蚕 userId
                    val platformUserId = capture.loginKvs
                        .firstOrNull { it.first == "userId" }?.second ?: ""
                    var loginOk = "skip"
                    if (platformUserId.isNotBlank()) {
                        onProgress("上报平台登录态...")
                        try {
                            val loginReport = buildLoginReport(order, platformUserId, kvs, deviceId)
                            val loginResp = api.suoReport(
                                ScriptCrypto.encryptHex(loginReport.toString(), cryptoKey)
                            )
                            val loginCode = loginResp.optJSONObject("status")?.optInt("code", -1) ?: -1
                            loginOk = if (loginCode == 0) "ok" else "code$loginCode"
                            detail.appendLine("LOGIN status=$loginCode ${loginResp.toString().take(300)}")
                        } catch (e: Exception) {
                            loginOk = "err:${e.message?.take(40)}"
                            detail.appendLine("LOGIN failed: ${e.message}")
                        }
                    } else {
                        detail.appendLine("LOGIN skipped: 未取到平台 userId")
                    }

                    onProgress("上报订单页（Suo）...")
                    // 前置自检（仅饿了么/京东）：s 是纯 JSON，官方提交门槛要求
                    // order/date/money/shop_name 齐；实测任一为空时服务端直接拒
                    // （code=3 提交信息错误、result=null）并刷一条失败记录，
                    // 所以缺谁就不发。Suo 只是辅助上报，凭证主链路不受影响。
                    val suoMissing = if (order.storePlatform != PlatformAdapters.MT) {
                        missingSuoKeys(suoS)
                    } else {
                        emptyList()
                    }
                    if (suoMissing.isNotEmpty()) {
                        detail.appendLine(
                            "Suo skipped: s 缺少 ${suoMissing.joinToString("/")}（不完整上报会 code3）"
                        )
                        detail.appendLine(
                            "sKeys=${suoSTailKeys(suoS)} dishes=${eleDishes.size} " +
                                "addrLen=${suoStoreAddress.length}"
                        )
                    } else {
                        val htmlReport = buildHtmlReport(
                            reportOrder, suoS, htmlUrl, platformUserId, suoStoreAddress,
                            kvs, deviceId
                        )
                        val suoResp = api.suoReport(
                            ScriptCrypto.encryptHex(htmlReport.toString(), cryptoKey)
                        )
                        suoAttempted = true
                        suoCode = suoResp.optJSONObject("status")?.optInt("code", -1) ?: -1
                        suoMsg = suoResp.optJSONObject("status")?.optString("msg", "") ?: ""
                        suoResult = suoResp.optJSONObject("result") ?: JSONObject()
                        val suoKeys = suoResult.keys().asSequence().toList().joinToString(",")
                        detail.appendLine("Suo status=$suoCode $suoMsg")
                        detail.appendLine("Suo result: ${suoResult.toString().take(800)}")
                        detail.appendLine("Suo raw: ${suoResp.toString().take(500)}")
                        // 一行看全：Suo 前做了哪些上报、s 的构成、Suo 返回了哪些校验字段。
                        // 饿了么/京东再带 dishes/sKeys/addrLen，用于区分「没提到菜」
                        // 「s 缺 key」「地址为空」三种失败形态；美团行保持原样
                        val preSuoExtra = if (order.storePlatform != PlatformAdapters.MT) {
                            " dishes=${eleDishes.size} sKeys=${suoSTailKeys(suoS)}" +
                                " addrLen=${suoStoreAddress.length}"
                        } else {
                            ""
                        }
                        detail.appendLine(
                            "preSuo: goods=$goodsOk upo=$upoOk login=$loginOk; " +
                                "s=text(${capture.text.length})+tail(${suoSTailKeys(suoS)}); " +
                                "kvs=${capture.loginKvs.joinToString(",") { it.first }}; " +
                                "suoKeys=$suoKeys$preSuoExtra"
                        )
                        // Suo 失败时打出请求关键字段（不打整包），便于下次对照
                        if (suoCode != 0) {
                            detail.appendLine(
                                "suoReq: order_id=${reportOrder.promotionOrderId} report_type=0 " +
                                    "op=${reportOrder.orderPlatformValue} " +
                                    "user_id=${platformUserId.take(16)} " +
                                    "sLen=${suoS.length} urlLen=${htmlUrl.length} " +
                                    "store_address=${suoStoreAddress.take(40)} " +
                                    "orderInText=${officialOrderRegex().containsMatchIn(capture.text)}"
                            )
                        }
                    }
                } else {
                    detail.appendLine("Suo skipped: global_config.s 缺失")
                }
            } catch (e: Exception) {
                detail.appendLine("Suo skipped: ${e.message}")
            }

            // 官方 Suo 的 result 是 HtmlCheckResult（ifUrlOk/ifReqOk/ifRspOk/ifOrderIdOk/
            // ifUserOk/ifCoolieUserOk/ifFindCookie），不含 if_check_*_ok；
            // 订单六项校验（if_check_order_completed_ok 等）固定走 OcrPromotionOrder 的
            // ocr_result。Suo 失败不影响这条兜底，继续保持。
            var ocr = suoResult
            if (ocr.length() == 0 || !ocr.has("if_check_order_completed_ok")) {
                onProgress("检测订单状态（OCR）...")
                val ocrResp = api.ocrOrderRaw(order.promotionOrderId, platformOrderId, shotUrl)
                val ocrCode = ocrResp.optJSONObject("status")?.optInt("code", -1) ?: -1
                val ocrMsg = ocrResp.optJSONObject("status")?.optString("msg", "") ?: ""
                if (ocrCode != 0) {
                    detail.appendLine("OCR status=$ocrCode $ocrMsg")
                    return@withContext AutoReviewResult(
                        false, "订单检测失败($ocrCode)：${ocrMsg.ifEmpty { ocrResp.toString().take(200) }}",
                        detail.toString()
                    )
                }
                ocr = ocrResp.optJSONObject("ocr_result") ?: JSONObject()
                // ocr_result 里的 sa/sp/st 是服务端透传串（官方 PromotionOrderOcrResult
                // 仅声明字段、App 从不解读）：按命名与取值推断 sa=店铺地址 OCR
                // （NOTFOUND=截图上没识别到地址，s_a_pid 为其配对 id）、sp=店铺匹配分
                // 字符串（8917 ≈ 89.17%，另有独立 store_percent double 字段）、
                // st=截图识别到的时间（"2026-10-2417:54:48" 即 2026-10-24 17:54:48，
                // s_t_pid 为其配对 id）。为提高 sa/sp 命中率，Suo 与 s 尾部 JSON
                // 都带上了 parseStoreAddress 解析出的真实店铺地址。
                detail.appendLine("ocr_result fallback: ${ocr.toString().take(800)}")
            }

            val ocrOrderId = ocr.optString("platform_order_id", "")
            val orderIdSrc = if (ocr.has("if_check_order_id_ok")) "server" else "idCompare"
            val orderIdOk = if (ocr.has("if_check_order_id_ok")) {
                ocr.optBoolean("if_check_order_id_ok", false)
            } else {
                ocrOrderId.isNotBlank() && ocrOrderId == platformOrderId
            }
            val platformInfoForCheck = buildPlatformInfo(
                reportOrder, platformOrderId, storeName, capture
            )
            val parsedPlatformStoreName = parsePlatformStoreName(capture.html)
            val platformStoreName = parsedPlatformStoreName.ifBlank {
                platformInfoForCheck.optString("shop_name", storeName)
            }
            // 京东折叠详情要靠 textContent（textAll）才读得到；美团/饿了么保持
            // innerText 原文（两平台已跑通，不换取值口径）
            val parsedPaid = parsePaidAmount(
                pageExtractText(order.storePlatform, capture), order.storePlatform
            )
            val paidStr = parsedPaid ?: platformInfoForCheck.optString("money").ifBlank {
                String.format(Locale.US, "%.2f", order.orderAmount)
            }
            // 诊断：paid 标来源（page=页面文本取到 / fallbackActivity=退回小蚕活动金额）
            val paidSrc = if (parsedPaid != null) "page" else "fallbackActivity"
            val storePercent = ocr.optDouble("store_percent", -1.0)
            val serverStoreOk = ocr.optBoolean("if_check_store_ok", false)
            val serverHasStoreField = ocr.has("if_check_store_ok") || ocr.has("store_percent")
            val serverMoneyOk = ocr.optBoolean("if_check_money_ok", false)
            val serverHasMoneyField = ocr.has("if_check_money_ok")
            // 京东：没有 poiNameInner，店名来自 platformMeta（buildPlatformInfo 已做
            // parsePlatformStoreName → platformMeta → activityStoreName 三级兜底），
            // 用合并值才能做匹配；美团/饿了么保持原逻辑不动（它们已跑通）
            val clientStoreSource = if (order.storePlatform == PlatformAdapters.JD) {
                platformInfoForCheck.optString("shop_name", "")
            } else {
                parsedPlatformStoreName
            }
            val clientStoreOk = clientStoreSource.isNotBlank() &&
                clientStoreMatch(clientStoreSource, storeName)
            val clientMoneyOk = parsedPaid != null &&
                clientMoneyMatch(parsedPaid, order.orderAmount)
            // 优先服务端字段；仅当服务端完全没返回该字段时才用客户端兜底，
            // 且在日志里标注 clientFALLBACK，避免掩盖服务端缺字段的问题
            val storeOk: Boolean
            val storeSrc: String
            if (serverStoreOk) {
                storeOk = true; storeSrc = "server"
            } else if (storePercent >= 60.0) {
                storeOk = true; storeSrc = "serverPercent"
            } else if (!serverHasStoreField && clientStoreOk) {
                storeOk = true; storeSrc = "clientFALLBACK"
            } else {
                storeOk = false; storeSrc = if (serverHasStoreField) "server" else "noData"
            }
            val moneyOk: Boolean
            val moneySrc: String
            if (serverMoneyOk) {
                moneyOk = true; moneySrc = "server"
            } else if (!serverHasMoneyField && clientMoneyOk) {
                moneyOk = true; moneySrc = "clientFALLBACK"
            } else {
                moneyOk = false; moneySrc = if (serverHasMoneyField) "server" else "noData"
            }
            val dateOk = ocr.optBoolean("if_check_date_ok", false)
            val shippingOk = ocr.optBoolean("if_check_shipping_time_ok", false)
            val completedOk = ocr.optBoolean("if_check_order_completed_ok", false)
            detail.appendLine(
                "checks: completed=$completedOk orderId=$orderIdOk[$orderIdSrc] " +
                    "(ocr=$ocrOrderId input=$platformOrderId) " +
                    "store=$storeOk[$storeSrc] date=$dateOk money=$moneyOk[$moneySrc] " +
                    "shipping=$shippingOk paid=$paidStr($paidSrc)"
            )
            detail.appendLine(
                "clientChecks: store=$clientStoreOk money=$clientMoneyOk " +
                    "(platform=$platformStoreName activity=$storeName paid=$paidStr " +
                    "expected=${order.orderAmount} storePercent=$storePercent storeId=$xcStoreId)"
            )

            if (!completedOk) {
                onProgress("订单未完成，仅提交订单号...")
                val (ok, msg) = api.uploadOrderVoucherNumberOnly(
                    order.promotionOrderId, platformOrderId
                )
                val text = if (ok) "订单状态未完成：已仅提交外卖订单号" else "订单号提交失败：$msg"
                detail.appendLine("number-only: ok=$ok $msg")
                LogBuffer.log("🧾 提交凭证: ${order.storeName} -> $text")
                return@withContext AutoReviewResult(ok, text, detail.toString())
            }

            // 官方 OcrRepository.needStoreAddressPic：店铺名不匹配时要求补传
            // 「下单店铺地址截图」，随 promotion_order.store_address_pic 提交后走人工审核
            var storeAddressPicUrl: String? = null
            if (!storeOk && storeAddressScreenshot != null) {
                onProgress("上传店铺地址截图...")
                storeAddressPicUrl = uploader.upload(
                    storeAddressScreenshot,
                    "store_addr_${order.promotionOrderId}_$stamp.jpg",
                    "image/jpeg"
                )
                detail.appendLine("store address screenshot: $storeAddressPicUrl")
            }

            val ocrMissing = mutableListOf<String>()
            if (!orderIdOk) ocrMissing.add("订单号")
            if (!storeOk && storeAddressPicUrl == null) {
                ocrMissing.add("店铺名（请在确认弹窗补传下单店铺地址截图后重试）")
            }
            if (!dateOk) ocrMissing.add("下单时间")
            if (!moneyOk) ocrMissing.add("实付金额")
            if (!shippingOk) ocrMissing.add("配送时间")
            if (ocrMissing.isNotEmpty()) {
                val text = "订单截图校验未通过：${ocrMissing.joinToString("、")}。" +
                    "请截取完整订单页（含订单号、下单时间、实付金额），不要只截当前屏幕。"
                detail.appendLine(text)
                LogBuffer.log("🧾 提交凭证: ${order.storeName} -> $text")
                return@withContext AutoReviewResult(false, text, detail.toString())
            }

            var evalUrl: String? = null
            if (needsEvaluation) {
                val evalBytes = evaluationScreenshot ?: return@withContext AutoReviewResult(
                    false, "此单需要评价截图，请先手动上传评价截图", detail.toString()
                )
                onProgress("上传评价截图...")
                evalUrl = uploader.upload(
                    evalBytes,
                    "eval_${order.promotionOrderId}_$stamp.jpg",
                    "image/jpeg"
                )
                detail.appendLine("evaluation screenshot: $evalUrl")

                onProgress("检测评价截图...")
                val evalResp = api.ocrEvaluationRaw(
                    order.promotionOrderId, platformOrderId, evalUrl, ocrType = 1
                )
                val evalCode = evalResp.optJSONObject("status")?.optInt("code", -1) ?: -1
                val evalMsg = evalResp.optJSONObject("status")?.optString("msg", "") ?: ""
                if (evalCode != 0) {
                    val text = "评价截图检测失败($evalCode)：${evalMsg.ifEmpty { evalResp.toString().take(200) }}"
                    detail.appendLine(text)
                    return@withContext AutoReviewResult(false, text, detail.toString())
                }
                val eval = evalResp.optJSONObject("ocr_evaluation_result") ?: JSONObject()
                detail.appendLine("ocr_evaluation_result: ${eval.toString().take(800)}")
                val (evalOk, evalCheckMsg) = checkEvaluate(order.rebateConditionStr, eval)
                if (!evalOk) {
                    detail.appendLine(evalCheckMsg)
                    LogBuffer.log("🧾 提交凭证: ${order.storeName} -> $evalCheckMsg")
                    return@withContext AutoReviewResult(false, evalCheckMsg, detail.toString())
                }
                detail.appendLine(evalCheckMsg)
            }

            onProgress("提交凭证...")
            val (voucherOk, voucherMsg) = api.uploadOrderVoucherFull(
                order.promotionOrderId, platformOrderId, listOf(shotUrl),
                evaluationUrls = if (evalUrl != null) listOf(evalUrl) else emptyList(),
                firstPhase = false,
                supplemental = supplemental,
                storeAddressPic = storeAddressPicUrl,
            )
            detail.appendLine("Voucher: ok=$voucherOk $voucherMsg")

            // 主文案只反映真正决定审核结果的链路：UploadOrderVoucher + OcrPromotionOrder
            // （走到这里六项校验与评价校验都已通过）。Suo 只是辅助上报，失败不算提交结论，
            // 只作附注；其原始状态与 raw 都在 detail 里供排障。
            val baseMsg = "凭证已提交" +
                if (needsEvaluation) "（订单截图 + 评价截图）" else "（仅订单截图）"
            val msg = when {
                !voucherOk -> "凭证提交失败：$voucherMsg"
                suoAttempted && suoCode != 0 ->
                    "$baseMsg，自动审核已通过；辅助上报未通过($suoCode)：$suoMsg（不影响凭证提交）"
                suoAttempted -> "$baseMsg，自动审核已通过"
                else -> "$baseMsg，自动审核已通过（辅助上报未执行）"
            }
            LogBuffer.log("🧾 提交凭证: ${order.storeName} -> $msg")
            AutoReviewResult(voucherOk, msg, detail.toString())
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            LogBuffer.log("🧾 提交凭证异常: ${e.message}")
            AutoReviewResult(false, "提交凭证异常: ${e.message}", detail.toString())
        }
    }

    /**
     * 复刻 OcrRepository.checkEvaluate：
     * - 5_10_1（含字含图）：has_words && has_pic
     * - 5_10（文字）：has_words
     * - 5_1（图片）：has_pic
     * - 最终要求 if_check_evaluation_words_ok && !if_star_zero && if_check_incompatible_words_ok
     */
    private fun checkEvaluate(rebate: String, eval: JSONObject): Pair<Boolean, String> {
        val hasWords = eval.optBoolean("if_check_has_evaluation_words", false)
        val hasPic = eval.optBoolean("if_check_has_evaluation_pic", false)
        val missing = mutableListOf<String>()
        val both = rebate.contains("含字含图") || rebate.contains("图文") || rebate.contains("用餐反馈")
        val wordsOnly = !both && (rebate.contains("文字") || rebate.contains("含字"))
        val picOnly = !both && !wordsOnly && (rebate.contains("图片") || rebate.contains("含图"))
        if (both) {
            if (!hasWords) missing.add("评价文字")
            if (!hasPic) missing.add("评价图片")
        } else if (wordsOnly && !hasWords) {
            missing.add("评价文字")
        } else if (picOnly && !hasPic) {
            missing.add("评价图片")
        }
        if (!eval.optBoolean("if_check_evaluation_words_ok", false)) missing.add("评价文字校验")
        if (eval.optBoolean("if_star_zero", false)) missing.add("评价星级为0")
        if (!eval.optBoolean("if_check_incompatible_words_ok", false)) missing.add("含不兼容词")
        return missing.isEmpty() to
            if (missing.isEmpty()) "评价截图校验通过"
            else "评价截图校验不通过：${missing.joinToString("、")}"
    }

    private fun upoMsg(resp: JSONObject): String =
        resp.optJSONObject("status")?.optString("msg", "") ?: ""

    /**
     * 官方 getAuthValue(name, orderMap, address) 返回 map 的复刻
     * （dec_mt_mt_common.js）。注意：这个 map 在官方链路里只通过 getWMOrderInfo
     * 桥喂 UploadStoreGoods / UPO 的 ot/price，**不是** Suo 的 s。
     * key 与取值逐字对齐，供 UPO 与本地兜底检查复用。
     */
    private fun buildPlatformInfo(
        order: AutoReviewOrder,
        platformOrderId: String,
        activityStoreName: String,
        capture: OrderPageCapture,
    ): JSONObject {
        // 美团用 poiNameInner_*；饿了么在 [data-nav-info*="storeInfo"] 的 JSON 里；
        // 京东在 [class*="name___"]。抓取时 OrderWebActivity 已把结果合进 capture.html 的
        // 尾部 JSON（字段 platformStoreName / platformStoreAddress / platformShopId）。
        val platformStoreName = parsePlatformStoreName(capture.html)
            .ifBlank { parseCapturedPlatformField(capture.html, "platformStoreName") }
            .ifBlank { activityStoreName }
        val platformStoreAddress = parseCapturedPlatformField(capture.html, "platformStoreAddress")
        val platformShopId = parseCapturedPlatformField(capture.html, "platformShopId")
        // 官方 getAuthValue 从 querySelector('div').textContent 取字段（连折叠区块一起
        // 带上）——但官方三平台都是注入环境直取，我们读 DOM 时：
        // 京东折叠详情要靠 textContent 才读得到；美团/饿了么保持 innerText 原文
        // （两平台已跑通，不换取值口径）
        val extractText = pageExtractText(order.storePlatform, capture)
        // 金额/时间取不到时**不要**用小蚕活动金额或当前时间去填：
        // 那是把假数据报给服务端，比缺字段更容易被判为不一致。
        // 官方 getAuthValue 取不到就是不放进 map，服务端按缺失处理。
        val money = parsePaidAmount(extractText, order.storePlatform)
            ?: String.format(Locale.US, "%.2f", order.orderAmount)
        // 官方 date 正则只取到分钟（yyyy-MM-dd HH:mm）；秒存在时裁掉
        val orderTimeRaw = parseOrderTime(extractText)
        val orderTime = when {
            orderTimeRaw != null && orderTimeRaw.count { it == ':' } >= 2 ->
                orderTimeRaw.substringBeforeLast(":")
            orderTimeRaw != null -> orderTimeRaw
            else -> ""
        }
        return JSONObject().apply {
            put("order", platformOrderId)
            if (orderTime.isNotBlank()) {
                put("date", orderTime)
                put("date_time", orderTime)
            }
            put("status", parseOrderStatus(extractText))
            put("money", money)
            put("shop_name", platformStoreName)
            put("name", officialNameIndex(platformStoreName, activityStoreName))
            if (platformStoreAddress.isNotBlank()) put("store_address", platformStoreAddress)
            if (platformShopId.isNotBlank()) put("shop_id", platformShopId)
            // 官方口径是 result.indexOf("退款详情") > 0；「退款」宽口径会把
            // 「退款无门槛」之类营销文案误判成退款单
            if (extractText.contains("退款详情")) put("if_refund", "true")
        }
    }

    /**
     * Suo 的 s 字段，按官方形态构造（美团 platform=1）：
     * 官方 step_two/platform_mt.js 解密原文
     *   function getPlatformHtmlContent(platform){
     *     if(platform===1){ return getHtmlContent() }   // 美团：页面 innerText 全文
     *     const data=getElmJson(); ...                   // 饿了么：JSON
     *   }
     * 即 s = 订单页可见文本，服务端正则（与 getAuthValue 同源）从文本里取
     * 「订单号/订单编号 + 数字」「下单时间」「合计 ¥xx」等。
     *
     * 兼容策略（v373 实测）：末尾追加一行含 orderId/order_id 等 key 的 JSON。
     * 主体文本使整体不是合法 JSON → 服务端走文本解析路径（官方路径）；
     * 若服务端按 key 查找订单号，尾部 JSON 也能命中（v373 含 orderId/order_id
     * 时 Suo 曾返回 status=0）。money/paid 保持官方纯数字格式。
     */
    private fun buildSuoS(
        order: AutoReviewOrder,
        platformOrderId: String,
        storeAddress: String,
        capture: OrderPageCapture,
        platformInfo: JSONObject,
        dishes: List<String> = emptyList(),
        shopId: String = "",
    ): String {
        // 官方 getPlatformHtmlContent 三平台不同：
        //   美团 platform===1 → getHtmlContent()（页面 innerText）
        //   饿了么 → JSON.stringify(getElmJson())
        //   京东   → JSON.stringify(getFoodJson())
        if (order.storePlatform != PlatformAdapters.MT) {
            val jsonS = PlatformAdapters.buildJsonS(
                storePlatform = order.storePlatform,
                platformOrderId = platformOrderId,
                storeName = platformInfo.optString("shop_name"),
                activityStoreName = order.storeName,
                money = platformInfo.optString("money"),
                orderTime = platformInfo.optString("date"),
                status = platformInfo.optString("status"),
                text = capture.text,
                // dishes/shop_id/store_address 是官方 getElmJson 订单对象的关键成员：
                // 实测缺 dishes 与地址时饿了么服务端按「提交信息错误」拒（code=3）。
                // 菜名优先用调用方的提取结果（与 preSuo 诊断同源）；
                // 店铺 id 抓取时已并入 platformInfo，这里兜一次
                dishes = dishes,
                shopId = shopId.ifBlank { platformInfo.optString("shop_id") },
                storeAddress = storeAddress,
            )
            return jsonS.toString()
        }
        val tail = JSONObject().apply {
            // v373 让 Suo 返回 status=0 的 key（服务端可按 key 命中订单号）
            put("orderId", platformOrderId)
            put("order_id", platformOrderId)
            put("storeName", platformInfo.optString("shop_name"))
            put("storeAddress", storeAddress)
            put("store_address", storeAddress)
            put("paid", platformInfo.optString("money"))
            put("dateTime", platformInfo.optString("date_time"))
            // 官方 getAuthValue 的 key（order/date/date_time/status/money/shop_name/name[/if_refund]）
            platformInfo.keys().asSequence().forEach { k -> put(k, platformInfo.get(k)) }
        }
        return capture.text.trim() + "\n" + tail
    }

    /** preSuo 日志用：s 尾部 JSON 里的 key 列表（从最后的 '{' 起解析）。 */
    private fun suoSTailKeys(s: String): String = try {
        // 美团 s 是「文本 + 尾部 JSON」，用最后一个 '{' 定位；
        // 饿了么/京东 s 是纯 JSON，必须从第一个 '{' 起解析，否则会命中嵌套对象导致 parseErr
        val at = if (s.trimStart().startsWith("{")) s.indexOf('{') else s.lastIndexOf('{')
        val json = if (at >= 0) s.substring(at) else ""
        JSONObject(json).keys().asSequence().toList().joinToString(",")
    } catch (_: Exception) {
        "parseErr"
    }

    /**
     * 饿了么/京东 Suo 前置自检：官方提交门槛要求 s 里 order/date/money/shop_name 齐；
     * 实测任一为空时服务端直接拒（code=3 提交信息错误、result=null）并留失败记录。
     * 缺字段就不发（Suo 只是辅助上报，凭证主链路不受影响），返回缺失 key 列表。
     * 美团 s 是「文本+尾部 JSON」，不走这个检查。
     */
    private fun missingSuoKeys(s: String): List<String> = try {
        val o = JSONObject(s)
        listOf("order", "date", "money", "shop_name").filter { o.optString(it).isBlank() }
    } catch (_: Exception) {
        // s 连 JSON 都解析不出来时更不能发（饿了么/京东的 s 理论上是纯 JSON）
        listOf("s(not json)")
    }

    /**
     * 从抓取 HTML 尾部的平台元数据 JSON 里取字段（OrderWebActivity 注入）。
     * 尾部形如 `<页面HTML>
{"platformMeta":{...}}`。
     * 注意不能用 indexOf('}') 找结尾：platformMeta 里只要出现嵌套对象就会被截断。
     * 这里从最后一个 `{"platformMeta"` 起，用括号配对找完整 JSON。
     */
    private fun parseCapturedPlatformField(html: String, key: String): String {
        val marker = html.lastIndexOf("{\"platformMeta\"")
        if (marker < 0) return ""
        var depth = 0
        var inString = false
        var escaped = false
        var end = -1
        for (i in marker until html.length) {
            val c = html[i]
            when {
                escaped -> escaped = false
                c == '\\' && inString -> escaped = true
                c == '"' -> inString = !inString
                inString -> Unit
                c == '{' -> depth++
                c == '}' -> {
                    depth--
                    if (depth == 0) { end = i; break }
                }
            }
        }
        if (end <= marker) return ""
        return try {
            JSONObject(html.substring(marker, end + 1))
                .optJSONObject("platformMeta")
                ?.optString(key, "")
                ?: ""
        } catch (_: Exception) {
            ""
        }
    }

    /** 官方 getAuthValue 的订单号正则：验证页面文本里是否有「订单号/编号/号码 + 数字」。 */
    private fun officialOrderRegex(): Regex =
        Regex("(订单编号|订单号码|订单号)\\s*\\d+")

    /** 官方完成态文案（getAuthValue 的 complete 正则 + errorStatus 归一化）。 */
    private fun parseOrderStatus(text: String): String {
        val candidates = listOf(
            "订单已完成", "订单已送达", "订单已取消", "餐品已取出", "商品已取出",
            "异常取出", "订单已存入智能柜", "商品已送达", "等待商家接单",
            "骑手正赶往商家", "等待支付", "商家已接单",
        )
        return when (val hit = candidates.firstOrNull { text.contains(it) }) {
            "餐品已取出", "商品已取出", "异常取出", "订单已存入智能柜" -> "订单已完成"
            // 提交凭证前已确认订单完成；官方 JS 兜底是「正在配送」，这里按完成态报
            null -> "订单已完成"
            else -> hit
        }
    }

    /** 官方 name 字段：Int 的 indexOf 结果（getAuthValue 末行）。 */
    private fun officialNameIndex(platformStoreName: String, activityStoreName: String): Int {
        val strip: (String) -> String = { s ->
            s.replace("(", "").replace(")", "")
                .replace("（", "").replace("）", "")
                .replace(" ", "")
        }
        return strip(platformStoreName).indexOf(strip(activityStoreName))
    }

    /** 平台页面里的真实店名（poiNameInner），比小蚕活动店名更适合做 OCR 比对。 */
    private fun parsePlatformStoreName(html: String): String {
        val patterns = listOf(
            Regex("class=\"poiNameInner_[^\"]*\"[^>]*>([^<]+)<"),
            Regex("class=\"poiName_[^\"]*\"[^>]*>([^<]+)<"),
        )
        for (p in patterns) {
            val v = p.find(html)?.groupValues?.getOrNull(1)?.trim()
            if (!v.isNullOrEmpty()) return v
        }
        return ""
    }

    /**
     * 官方 getAuthValue 的正则是 (下单时间|订单时间)；日期分隔符官方只写 `-`
     * （\d*-\d*-\d*），这里放宽成 - . / 是兼容超集。
     * 官方在 date 为 null 时宁可调 re_check 重检也不提交，
     * 所以取不到时不能拿 now() 冒充（见 buildPlatformInfo）。
     */
    private fun parseOrderTime(text: String): String? =
        Regex("(?:下单时间|订单时间)[：:\\s]*([0-9]{4}[-./][0-9]{1,2}[-./][0-9]{1,2}[ T][0-9]{1,2}:[0-9]{2}(?::[0-9]{2})?)")
            .find(text)?.groupValues?.getOrNull(1)

    /**
     * 取字段用的页面文本，按平台分派：
     * 京东折叠详情要靠 textContent（textAll）才读得到；美团/饿了么保持
     * innerText（text）原文——两平台已跑通，不换取值口径。
     */
    private fun pageExtractText(storePlatform: Int, capture: OrderPageCapture): String =
        if (storePlatform == PlatformAdapters.JD) {
            capture.textAll.ifBlank { capture.text }
        } else {
            capture.text
        }

    /**
     * 三平台金额文案独立（用户实测：美团/饿了么已跑通，京东单独放宽）：
     * - 美团/饿了么（v396 原文，逐字不动）：合计 / 实付 / 实付款，货币符号可选
     * - 京东：页面写「实付金额 ¥15.40」，官方 getAuthValue 的正则只覆盖美团的
     *   「合计/实付款/实付 」覆盖不到，而官方京东走 getFoodJson 不走文本正则，
     *   所以京东单独放宽（保留 ¥/￥ 强制，避免营销文案误判）
     */
    private fun parsePaidAmount(text: String, storePlatform: Int = PlatformAdapters.MT): String? {
        if (storePlatform == PlatformAdapters.JD) {
            Regex("(?:合计|实付款|实付金额|应付总额|实付)\\s*[：:]?\\s*[¥￥]\\s*([0-9]+(?:\\.[0-9]{1,2})?)")
                .find(text)?.groupValues?.getOrNull(1)?.let { return it }
            // textContent 拼接后标签和金额常被换行隔开（京东折叠区尤其明显）
            return Regex("(?:合计|实付款|实付金额|应付总额)\\s*[：:]?\\s*\\n\\s*[¥￥]\\s*([0-9]+(?:\\.[0-9]{1,2})?)")
                .find(text)?.groupValues?.getOrNull(1)
        }
        // 美团/饿了么：v396 原文，逐字不变
        return Regex("(?:合计|实付款?)[：:\\s]*¥?\\s*([0-9]+(?:\\.[0-9]{1,2})?)")
            .find(text)?.groupValues?.getOrNull(1)
    }

    private fun parseDishes(html: String): List<String> =
        Regex("class=\"foodName_[^\"]*\"[^>]*>([^<]+)<").findAll(html)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(30)
            .toList()

    /** 店名归一化：去掉空格、括号、间隔号等符号，只比文字。 */
    private fun normalizeStoreName(s: String): String =
        s.replace(Regex("[\\s·•.。()（）\\[\\]【】\\-—_&/]"), "").lowercase()

    private fun storeNameSimilarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        if (a.length < 2 || b.length < 2) return 0.0
        val ab = (0 until a.length - 1).map { a.substring(it, it + 2) }.toSet()
        val bb = (0 until b.length - 1).map { b.substring(it, it + 2) }.toSet()
        val inter = ab.intersect(bb).size
        return 2.0 * inter / (ab.size + bb.size)
    }

    /** 官方 order_store_percent = 60，差一个符号时通常能过。 */
    private fun clientStoreMatch(platformName: String, activityName: String): Boolean {
        val a = normalizeStoreName(platformName)
        val b = normalizeStoreName(activityName)
        if (a.isEmpty() || b.isEmpty()) return false
        return a == b || a.contains(b) || b.contains(a) || storeNameSimilarity(a, b) >= 0.6
    }

    /** 页面实际支付金额 >= 活动金额（或基本相等）即认为金额可见且达标。 */
    private fun clientMoneyMatch(paid: String, expected: Double): Boolean {
        val p = paid.toDoubleOrNull() ?: return false
        if (p <= 0.0) return false
        return p >= expected - 0.01 || kotlin.math.abs(p - expected) <= 0.01
    }

    /**
     * 官方 UploadOrdersUseCase（report_type=UPO=5，tryGetOrders 桥）：
     * 只带 op/order_id/report_type/store_type(0普通,1商超)/store_id/upos；
     * store_platform、js_sdk_version 等取默认值不序列化。
     * upos 元素字段名（UserPlatformOrder$$serializer）：oi/sn/dishes/ot/price。
     */
    private fun buildUpoReport(
        order: AutoReviewOrder,
        platformOrderId: String,
        storeName: String,
        platformInfo: JSONObject,
        capture: OrderPageCapture,
    ): JSONObject {
        val platformStoreName = parsePlatformStoreName(capture.html)
            .ifBlank { parseCapturedPlatformField(capture.html, "platformStoreName") }
            .ifBlank { storeName }
        // 京东折叠详情要靠 textContent 才读得到；美团/饿了么保持 innerText 原文
        val dishes = parseDishes(capture.html).ifEmpty {
            PlatformAdapters.extractDishNames(
                order.storePlatform,
                pageExtractText(order.storePlatform, capture),
            )
        }
        val upos = JSONArray().apply {
            put(JSONObject().apply {
                put("oi", platformOrderId)
                put("sn", platformStoreName)
                put("dishes", JSONArray().apply { dishes.forEach { put(it) } })
                put("ot", platformInfo.optString("date"))
                put("price", platformInfo.optString("money"))
            })
        }
        return baseReport(
            order = order,
            reportType = 5,
            s = "",
            url = "",
            userId = "",
            storeAddress = "",
            kvs = JSONArray(),
            jsSdkVersion = "",
            storeType = 0,
            storeId = order.xcStoreId,
            upos = upos,
            deviceId = "",
        )
    }

    /**
     * 官方 OrderSuoUseCase（report_type=HTML=0）：op/order_id/s/url/user_id/
     * report_type/store_address(有值才带)/kvs/js_sdk_version="3.14.1"/device_id。
     * 官方 store_name/store_platform/store_type/store_id/store_phone 均为 null，不序列化。
     * s = getPlatformHtmlContent(1) 的页面文本（见 [buildSuoS]）。
     */
    private fun buildHtmlReport(
        order: AutoReviewOrder,
        s: String,
        htmlUrl: String,
        platformUserId: String,
        storeAddress: String,
        kvs: JSONArray,
        deviceId: String,
    ): JSONObject {
        return baseReport(
            order = order,
            reportType = 0,
            s = s,
            url = htmlUrl,
            userId = platformUserId,
            storeAddress = storeAddress,
            kvs = kvs,
            jsSdkVersion = "3.14.1",
            deviceId = deviceId,
        )
    }

    /**
     * 官方 ReportOrder 用 kotlinx.serialization（encodeDefaults=false）序列化：
     * null / 默认值字段不出现在 JSON。所以只放当前 report_type 真正会带的字段，
     * 字段名严格按 ReportOrder$$serializer（op/order_id/s/url/user_id/report_type/
     * store_address/kvs/js_sdk_version/store_type/store_id/upos/device_id）。
     */
    private fun baseReport(
        order: AutoReviewOrder,
        reportType: Int,
        s: String,
        url: String,
        userId: String,
        storeAddress: String,
        kvs: JSONArray,
        jsSdkVersion: String,
        storeType: Int? = null,
        storeId: Long = 0L,
        upos: JSONArray? = null,
        deviceId: String,
    ): JSONObject = JSONObject().apply {
        put("op", order.orderPlatformValue)
        put("order_id", order.promotionOrderId)
        if (s.isNotBlank()) put("s", s)
        if (url.isNotBlank()) put("url", url)
        if (userId.isNotBlank()) put("user_id", userId)
        put("report_type", reportType)
        if (storeAddress.isNotBlank()) put("store_address", storeAddress)
        put("kvs", kvs)
        if (jsSdkVersion.isNotBlank()) put("js_sdk_version", jsSdkVersion)
        if (storeType != null) put("store_type", storeType)
        if (storeId != 0L) put("store_id", storeId)
        if (upos != null && upos.length() > 0) put("upos", upos)
        if (deviceId.isNotBlank()) put("device_id", deviceId)
    }

    /**
     * 官方 LoginUploadUseCase（report_type=LOGIN=3）：
     * op/order_id/user_id(平台userId)/report_type/kvs/device_id，其余默认不序列化。
     */
    private fun buildLoginReport(
        order: AutoReviewOrder,
        platformUserId: String,
        loginKvs: JSONArray,
        deviceId: String,
    ): JSONObject = baseReport(
        order = order,
        reportType = 3,
        s = "",
        url = "",
        userId = platformUserId,
        storeAddress = "",
        kvs = loginKvs,
        jsSdkVersion = "",
        deviceId = deviceId,
    )

    /**
     * 官方 UploadGoodsUseCase（getWMOrderInfo 桥）→
     * NewUserMobileService.UploadStoreGoods。goods 是 DishesInfo 列表的 JSON 字符串
     * （序列化名 name/icon/pay_price/original_price/goods_count，金额单位分）。
     * 官方只上报「pay_price 与 original_price 都有」的菜；一条都提不到时官方直接不发请求。
     * 返回描述串供 preSuo 日志。
     */
    private suspend fun uploadStoreGoods(
        api: XiaochanApi,
        order: AutoReviewOrder,
        capture: OrderPageCapture,
    ): String {
        // 饿了么/京东先走宽口径版式（parseElemeDishes），提不到再回退美团口径
        val dishes = parsePricedDishes(capture.text, order.storePlatform)
        if (dishes.isEmpty()) {
            // 带上版式诊断：textLen 只说明「抓到了文本」，priceLines 才能区分
            // 「页面版式变了（有价格行但配不上菜名）」和「文本里真没有价格」
            return "skip(no priced dishes, textLen=${capture.text.length}, " +
                "priceLines=${countPriceLines(capture.text)})"
        }
        // 实付优先取页面「合计/实付款」；取不到时用菜品价格合计兜底（不含配送费/
        // 优惠，但比拿小蚕活动金额冒充页面实付更接近真实订单），最后才退回活动金额
        // 京东折叠详情要靠 textContent 才读得到；美团/饿了么保持 innerText 原文
        val totalFen = parsePaidAmount(
            pageExtractText(order.storePlatform, capture), order.storePlatform
        )
            ?.let { s -> s.toDoubleOrNull() }
            ?.let { v -> (v * 100).toInt() }
            ?: dishes.sumOf { it.second }.takeIf { it > 0 }
            ?: (order.orderAmount * 100).toInt()
        val goodsJson = JSONArray().apply {
            dishes.forEach { (name, fen) ->
                put(JSONObject().apply {
                    put("name", name)
                    put("icon", "")
                    put("pay_price", fen)
                    put("original_price", fen)
                    put("goods_count", 1)
                })
            }
        }.toString()
        val resp = api.uploadStoreGoods(
            xcStoreId = order.xcStoreId,
            promotionOrderId = order.promotionOrderId,
            platform = order.storePlatform,
            pkgCost = parseFeeFen(capture.text, "打包费"),
            freightCost = parseFeeFen(capture.text, "配送费"),
            totalPayPrice = totalFen,
            goodsCount = dishes.size,
            goodsJson = goodsJson,
        )
        val code = resp.optJSONObject("status")?.optInt("code", -1) ?: -1
        return if (code == 0) "ok(${dishes.size} dishes)" else "code$code"
    }

    /**
     * 从订单页文本提「菜名 + 单独行价格」，价格单位分。
     * MT 订单详情 innerText 通常把菜名 / x数量 / ¥价格 分行；价格行上方 3 行内
     * 找非费用项作为菜名。提不到返回空（此时与官方一致：不发 UploadStoreGoods）。
     * 饿了么/京东的 miniapp 版式不同（价格常与菜名同行或被规格/数量行隔开），
     * 先走 [parseElemeDishes] 的宽口径，提不到再回退这里的美团口径；
     * 美团本身逻辑零差异。
     */
    private fun parsePricedDishes(
        text: String,
        storePlatform: Int = PlatformAdapters.MT,
    ): List<Pair<String, Int>> {
        if (storePlatform != PlatformAdapters.MT) {
            val eleme = parseElemeDishes(text)
            if (eleme.isNotEmpty()) return eleme
        }
        val bad = setOf(
            "配送费", "打包费", "合计", "实付", "优惠", "红包", "小计", "总计",
            "满减", "商家优惠", "会员", "餐盒", "首单", "抵扣",
        )
        val lines = text.lines().map { it.trim() }
        val priceLine = Regex("^¥?\\s*([0-9]+(?:\\.[0-9]{1,2})?)$")
        val countSuffix = Regex("[×xX]\\s*[0-9]+$")
        val out = mutableListOf<Pair<String, Int>>()
        for (i in lines.indices) {
            val m = priceLine.find(lines[i]) ?: continue
            var name = ""
            var j = i - 1
            while (j >= 0 && j >= i - 3) {
                val cand = lines[j]
                if (cand.isNotEmpty() && !cand.startsWith("¥") &&
                    bad.none { b -> cand.contains(b) } && !priceLine.matches(cand)
                ) {
                    name = cand.replace(countSuffix, "").trim()
                    break
                }
                j--
            }
            if (name.isNotEmpty() && name.length <= 40) {
                val fen = ((m.groupValues[1].toDoubleOrNull() ?: 0.0) * 100).toInt()
                if (fen > 0) out.add(name to fen)
            }
        }
        return out.distinctBy { it.first }.take(30)
    }

    /**
     * 饿了么/京东订单页文本的「菜名+价格(分)」提取，专治 miniapp 版式。
     *
     * 为什么不用 [parsePricedDishes] 的美团口径：美团 innerText 是「菜名/x数量/
     * ¥价格」各自独占一行；饿了么 miniapp 常是「菜名 ¥18.3」同行，或菜名与价格
     * 之间夹数量行/规格行/空行，「价格独占一行」的窄口径在饿了么页面上一条都
     * 提不到（实测 goods=skip(no priced dishes) → UploadStoreGoods 直接跳过）。
     *
     * 规则刻意放宽：
     * - 同行「菜名 ¥价格」直接配对；
     * - 价格独占一行时，向上 1~4 行找第一条非辅助行作菜名（允许夹 x1/空行/规格）；
     * - 费用/汇总关键词行、纯数字行、长度不在 2..40 的名字都不要；
     * - 价格四舍五入到分，0 丢弃（0 更像优惠展示价而不是商品价）。
     */
    private fun parseElemeDishes(text: String): List<Pair<String, Int>> {
        val bad = PlatformAdapters.eleFeeWords
        val lines = text.lines().map { it.trim() }
        val sameLine = Regex("(.+?)\\s*[¥￥]\\s*([0-9]+(?:\\.[0-9]{1,2})?)")
        val priceOnly = Regex("^¥?\\s*([0-9]+(?:\\.[0-9]{1,2})?)$")
        val out = mutableListOf<Pair<String, Int>>()
        for (i in lines.indices) {
            val line = lines[i]
            var name = ""
            var priceRaw = ""
            val m = sameLine.find(line)
            if (m != null) {
                name = m.groupValues[1].trim()
                priceRaw = m.groupValues[2]
            } else {
                val pm = priceOnly.matchEntire(line)
                if (pm != null) {
                    priceRaw = pm.groupValues[1]
                    var j = i - 1
                    while (j >= 0 && j >= i - 4) {
                        if (!PlatformAdapters.isDishAuxLine(lines[j])) {
                            name = lines[j].trim()
                            break
                        }
                        j--
                    }
                }
            }
            if (name.isEmpty() || priceRaw.isEmpty()) continue
            // 行内混排时菜名前后可能带数量（「x2 宫保鸡丁 ¥18.3」），去掉再判
            name = name.replace(Regex("^[×xX]\\s*[0-9]+\\s*"), "")
                .replace(Regex("\\s*[×xX]\\s*[0-9]+$"), "").trim()
            if (name.length !in 2..40) continue
            if (name.contains("¥") || name.contains("￥")) continue
            if (Regex("^[0-9.\\s]+$").matches(name)) continue
            if (bad.any { name.contains(it) }) continue
            val v = priceRaw.toDoubleOrNull() ?: continue
            val fen = Math.round(v * 100).toInt()
            if (fen <= 0) continue
            out.add(name to fen)
        }
        return out.distinctBy { it.first }.take(30)
    }

    /** 诊断用：文本里「看起来像价格」的行数（含 ¥/￥+数字），区分版式变化与真无价格。 */
    private fun countPriceLines(text: String): Int {
        val priceToken = Regex("[¥￥]\\s*[0-9]+(?:\\.[0-9]{1,2})?")
        return text.lines().count { priceToken.containsMatchIn(it) }
    }

    /** 文本里的费用项（打包费/配送费），单位分；找不到返回 0（官方 WMOrderInfoV2 缺省也是 0）。 */
    private fun parseFeeFen(text: String, label: String): Int {
        val m = Regex("$label[：:\\s]*¥?\\s*([0-9]+(?:\\.[0-9]{1,2})?)").find(text) ?: return 0
        return ((m.groupValues[1].toDoubleOrNull() ?: 0.0) * 100).toInt()
    }

    /**
     * 订单截图归一成官方规格：宽度 391（官方 html2canvas scale=1 的 CSS 宽）PNG。
     * 只缩不放，避免小图被拉大；解码失败返回 null（调用方保留原产物）。
     */
    private fun toOfficialPng(bytes: ByteArray): ByteArray? {
        return try {
            val src = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: return null
            val w = src.width.coerceAtLeast(1)
            val h = src.height.coerceAtLeast(1)
            val scale = 391f / w
            val bmp = if (scale < 1f) {
                android.graphics.Bitmap.createScaledBitmap(
                    src, 391, (h * scale).toInt().coerceAtLeast(1), true
                )
            } else {
                src
            }
            val baos = java.io.ByteArrayOutputStream()
            bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, baos)
            baos.toByteArray()
        } catch (_: Exception) {
            null
        }
    }
}