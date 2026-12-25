package com.yourname.xiaocan.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import com.yourname.xiaocan.data.model.StorePromotion
import com.yourname.xiaocan.util.LogBuffer
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** 企业微信推送结果：ok=false 时 detail 带上 HTTP 状态码/errcode/响应片段或异常信息，便于 App 内直接看到失败原因 */
data class WecomResult(val ok: Boolean, val detail: String)

class NotificationHelper(private val context: Context) {
    companion object {
        const val FG_CHANNEL = "foreground_service"
        const val PROMO_CHANNEL = "promo_notification"
        const val FG_NOTIF_ID = 1001
        private val promoNotifId = AtomicInteger(2000)
    }

    private val okhttp = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
    private val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun createChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(FG_CHANNEL, "监控运行状态", NotificationManager.IMPORTANCE_LOW)
                    .apply { description = "前台服务" }
            )
            nm.createNotificationChannel(
                NotificationChannel(PROMO_CHANNEL, "活动发现通知", NotificationManager.IMPORTANCE_HIGH)
                    .apply { enableVibration(true) }
            )
        }
    }

    fun buildForegroundNotification(text: String): Notification {
        return NotificationCompat.Builder(context, FG_CHANNEL)
            .setContentTitle("小蚕监控运行中")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    fun showForeground(text: String) {
        nm.notify(FG_NOTIF_ID, buildForegroundNotification(text))
    }

    fun pushPromo(promo: StorePromotion, useLocal: Boolean, useWecom: Boolean, wecomUrl: String) {
        val msg = promo.toPushMessage()
        if (useLocal) {
            nm.notify(
                nextPromoId(),
                NotificationCompat.Builder(context, PROMO_CHANNEL)
                    .setContentTitle("🛡️ 霸王餐来了！${promo.net}元")
                    .setContentText("${promo.name} - ${promo.platform}")
                    .setStyle(NotificationCompat.BigTextStyle().bigText(msg))
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .build()
            )
        }
        if (useWecom && wecomUrl.isNotBlank()) pushWecom(wecomUrl, msg)
    }

    /** 自动任务结果通知（签到/抽奖/收取），样式与活动推送一致 */
    fun pushGeneric(title: String, body: String) {
        nm.notify(
            nextPromoId(),
            NotificationCompat.Builder(context, PROMO_CHANNEL)
                .setContentTitle(title)
                .setContentText(body.take(60))
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()
        )
    }

    fun pushIpBlocked(useWecom: Boolean, wecomUrl: String) {        val msg = "🚫 请求被拒 (403)\n可能是账号限流或 IP 被封禁，等待自动恢复；建议切换网络后重试..."
        nm.notify(
            nextPromoId(),
            NotificationCompat.Builder(context, PROMO_CHANNEL)
                .setContentTitle("请求被拒 (403)")
                .setContentText("等待自动恢复")
                .setStyle(NotificationCompat.BigTextStyle().bigText(msg))
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()
        )
        if (useWecom && wecomUrl.isNotBlank()) pushWecom(wecomUrl, msg)
    }

    private fun nextPromoId(): Int {
        val id = promoNotifId.incrementAndGet()
        if (id > 5000) promoNotifId.set(2000)
        return id
    }

    /**
     * 推送企业微信消息：HTTP 成功且响应 JSON 里 errcode=0（或字段缺失）才视为成功，
     * 否则记诊断日志并返回失败结果（detail 带 HTTP 状态码/errcode/响应片段或异常信息），
     * 便于调用方（如凭证截止提醒）下一轮重试，并在 App 内直接看到失败原因。
     */
    fun pushWecom(url: String, content: String): WecomResult {
        // 阻塞式 HTTP：主线程调用会抛 NetworkOnMainThreadException（v412 实测）。
        // 这里显式拦下并给出可读结果，避免又变成"推送失败但你不知道为什么"。
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            val tip = "推送调用在主线程（已拦截，请检查调用方线程）"
            LogBuffer.log("⚠️ 企业微信推送失败: $tip")
            return WecomResult(false, tip)
        }
        return try {
            val json = JSONObject().apply {
                put("msgtype", "text")
                put("text", JSONObject().put("content", content))
            }
            val request = Request.Builder()
                .url(url)
                .post(json.toString().toRequestBody("application/json".toMediaType()))
                .build()
            okhttp.newCall(request).execute().use { resp ->
                val body = try { resp.body?.string() ?: "" } catch (_: Exception) { "" }
                // errcode 解析失败（非 JSON 响应体，如网关错误页）按失败处理，记 errcode=-1，保留重试机会
                val errcode = try { JSONObject(body).optInt("errcode", 0) } catch (_: Exception) { -1 }
                val ok = resp.isSuccessful && errcode == 0
                if (ok) {
                    WecomResult(true, "ok")
                } else {
                    // 失败原因：HTTP 状态码 + errcode + 响应片段（body 为空只到 errcode）
                    val detail = buildString {
                        append("HTTP ${resp.code} errcode=$errcode")
                        if (body.isNotBlank()) append(" ${body.take(80)}")
                    }
                    LogBuffer.log("⚠️ 企业微信推送失败: $detail")
                    WecomResult(false, detail)
                }
            }
        } catch (e: Exception) {
            val detail = e.message?.take(120) ?: e.javaClass.simpleName
            LogBuffer.log("⚠️ 企业微信推送失败: $detail")
            WecomResult(false, detail)
        }
    }

    /** 已抢订单凭证截止提醒（纯企业微信推送，不弹本地通知）；返回推送结果，失败时 detail 带原因，调用方可下一轮重试 */
    fun pushVoucherDeadlineReminder(
        wecomUrl: String,
        name: String,
        platform: String,
        orderIdStr: String,
        deadlineText: String,
        remainMinutes: Long,
    ): WecomResult {
        val msg = buildString {
            appendLine("⏰ 凭证提交提醒")
            appendLine("门店：$name")
            appendLine("平台：$platform")
            appendLine("截止：$deadlineText（剩余 $remainMinutes 分钟）")
            appendLine("订单号：$orderIdStr")
            appendLine("请尽快打开小蚕 App 提交凭证，超时将无法结算")
        }
        return pushWecom(wecomUrl, msg)
    }

    /** 凭证截止提醒（本地系统通知） */
    fun pushVoucherDeadlineLocal(name: String, platform: String, orderIdStr: String, deadlineText: String, remainMinutes: Long) {
        val body = "门店：$name\n平台：$platform\n截止：$deadlineText（剩余 $remainMinutes 分钟）\n订单号：$orderIdStr\n请尽快打开小蚕 App 提交凭证，超时将无法结算"
        nm.notify(nextPromoId(), NotificationCompat.Builder(context, PROMO_CHANNEL)
            .setContentTitle("⏰ 凭证提交提醒")
            .setContentText("$name · 剩余 $remainMinutes 分钟 · 截止 $deadlineText")
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build())
    }

    /** 待抢订单库存紧张通知 */
    fun pushStockAlert(name: String, platform: String, net: Double, startTime: String, useLocal: Boolean, useWecom: Boolean, wecomUrl: String) {
        val title = "⚠️ 库存紧张：$name"
        val body = "$platform · 实付 ¥$net · 仅剩 1 份 · $startTime 开抢"
        if (useLocal) {
            nm.notify(
                nextPromoId(),
                NotificationCompat.Builder(context, PROMO_CHANNEL)
                    .setContentTitle(title)
                    .setContentText(body)
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .build()
            )
        }
        if (useWecom && wecomUrl.isNotBlank()) pushWecom(wecomUrl, "$title\n$body")
    }

    fun pushGrabStopped(
        name: String,
        platform: String,
        reason: String,
        useLocal: Boolean = true,
        useWecom: Boolean = true,
        wecomUrl: String = "",
    ) {
        val title = "⏹ 已放弃抢单：$name"
        val body = "$platform\n原因：$reason"
        if (useLocal) {
            nm.notify(
                nextPromoId(),
                NotificationCompat.Builder(context, PROMO_CHANNEL)
                    .setContentTitle(title)
                    .setContentText(body)
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .build()
            )
        }
        if (useWecom && wecomUrl.isNotBlank()) pushWecom(wecomUrl, "$title\n$body")
    }
}
