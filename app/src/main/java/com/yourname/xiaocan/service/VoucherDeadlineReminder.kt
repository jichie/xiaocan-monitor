package com.yourname.xiaocan.service

import android.content.Context
import com.yourname.xiaocan.data.db.AppDatabase
import com.yourname.xiaocan.data.db.GrabbedOrderEntity
import com.yourname.xiaocan.data.repository.XiaochanRepository
import com.yourname.xiaocan.data.store.AppConfigStore
import com.yourname.xiaocan.data.model.VoucherReminderChannel
import com.yourname.xiaocan.util.LogBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil

/**
 * 已抢订单凭证截止提醒（渠道可选：企业微信 / 本地系统通知）：
 * 进行中（status=0）且未提交凭证（voucherSubmitTime=0）的订单，在凭证截止时间
 * 不足 20 分钟时按所选渠道推送提醒。截止时间口径与已抢订单卡片一致：
 * 服务端 timeoutTime 优先，为 0 时按本地规则兜底（部分渠道订单 timeout_time 返回 0）。
 * 同一订单同一截止时间只提醒一次；截止时间被延时券延长后，新截止时间
 * 进入 20 分钟窗口时可再次提醒（voucherReminderDeadline 记录已提醒的截止时间）。
 * 每轮判断前先从服务端刷新订单列表，确保 timeout_time / status 是最新的。
 */
object VoucherDeadlineReminder {

    /** 提醒窗口：距服务端截止时间不足 20 分钟且未提交凭证时提醒 */
    private const val REMIND_WINDOW_MS = 20 * 60_000L

    /** 检查间隔：每 5 分钟检查一次（配合"同一截止时间只提醒一次"去重，不会重复推送） */
    private const val CHECK_INTERVAL_MS = 5 * 60_000L

    /** 首轮延迟：启动后先等 15 秒再检查，避开 App 启动时的网络请求高峰 */
    private const val FIRST_CHECK_DELAY_MS = 15_000L

    /** 空闲兜底刷新间隔：本地无候选订单时，仍每 30 分钟刷新一次服务端订单，防止本地状态过期导致永久漏提醒 */
    private const val IDLE_REFRESH_INTERVAL_MS = 30 * 60_000L

    private val started = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 上次设置的凭证提醒闹钟触发时间：同一次触发时间只设置一次，避免每轮重复打日志 */
    @Volatile
    private var lastArmedAt: Long = 0L

    /** 上次空闲兜底刷新时间：本地无候选订单时限流用，间隔内不重复请求服务端 */
    @Volatile
    private var lastIdleRefreshAt: Long = 0L

    /** 幂等启动：App onCreate / 服务启动处均可安全调用，进程存活期间只跑一个循环 */
    fun ensureRunning(context: Context) {
        if (!started.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        scope.launch {
            // 启动后先 delay 15 秒再首轮，避免与 App 启动期的请求挤在一起
            delay(FIRST_CHECK_DELAY_MS)
            while (currentCoroutineContext().isActive) {
                try {
                    checkOnce(appContext)
                } catch (e: CancellationException) {
                    // 协程取消是正常退出路径，必须重新抛出
                    throw e
                } catch (e: Exception) {
                    LogBuffer.log("⚠️ 凭证截止提醒检查异常: ${e.message?.take(60)}")
                }
                delay(CHECK_INTERVAL_MS)
            }
        }
    }

    /** 单轮检查：刷新订单列表 → 找出临期未提交凭证的订单 → 按渠道推送并标记已提醒 */
    suspend fun checkOnce(context: Context) {
        val cfg = AppConfigStore(context).configFlow.first()
        // 总开关关闭 / 未配置登录凭证：直接跳过（同时取消兜底闹钟，避免关掉功能后闹钟仍唤醒 App）
        if (!cfg.voucherDeadlineReminder) {
            armNextAlarm(context, emptyList())
            return
        }
        if (cfg.token.isBlank() || cfg.userId.isBlank() || cfg.silkId == 0) {
            armNextAlarm(context, emptyList())
            return
        }

        // 按渠道选择推送方式；企业微信渠道但未配 webhook 时回退本地通知，避免提醒静默丢失
        val useWecom = cfg.voucherReminderChannel == VoucherReminderChannel.WECOM && cfg.wecomWebhookUrl.isNotBlank()

        // 先查本地：没有进行中且未提交凭证的订单就不请求服务端（省流量/防限流）
        val dao = AppDatabase.getInstance(context).grabbedOrderDao()
        var localPending = dao.getVoucherPending()
        if (localPending.isEmpty()) {
            // 本地没有候选订单：可能是本地状态过期（服务端又变回进行中/未提交）。
            // 每 30 分钟仍刷新一次服务端订单，避免这类订单被永久漏掉；平时不请求，省流量防限流。
            val now = System.currentTimeMillis()
            if (now - lastIdleRefreshAt >= IDLE_REFRESH_INTERVAL_MS) {
                lastIdleRefreshAt = now
                try { XiaochanRepository.getInstance(context).loadGrabbedOrders() } catch (_: Exception) {}
                localPending = dao.getVoucherPending()
            }
            if (localPending.isEmpty()) {
                // 本地无候选订单：取消兜底闹钟（无可排期订单时闹钟没有存在意义）
                armNextAlarm(context, emptyList())
                return
            }
        }

        // 从服务端刷新订单列表（会更新 timeoutTime/status/凭证提交状态），失败返回空列表不抛异常
        val repo = XiaochanRepository.getInstance(context)
        repo.loadGrabbedOrders()

        val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        val helper = NotificationHelper(context)
        // 刷新后重新查库：刚才已提交凭证/已取消的订单不会再出现在候选里
        val pending = repo.getVoucherPendingOrders()
        // 诊断计数：无可用截止时间的订单数 / 最近一单剩余毫秒（仅最近 1 小时内才记，避免刷屏）
        var noDeadlineCount = 0
        var nearestRemainMs = -1L
        for (order in pending) {
            // 截止时间口径与已抢订单卡片一致：服务端 timeout_time 优先，缺失时按本地规则兜底
            // （部分渠道订单 timeout_time 返回 0，只用服务端时间会导致永远不提醒）
            val deadline = resolveDeadline(order)
            // 三个时间字段都缺失，无法解析截止时间：跳过并记诊断日志
            if (deadline <= 0) { noDeadlineCount++; continue }
            val remain = deadline - System.currentTimeMillis()
            // 诊断：记录最近一单的剩余时间（超过 1 小时不记）
            if (remain in 1..(60 * 60_000L) && (nearestRemainMs < 0 || remain < nearestRemainMs)) {
                nearestRemainMs = remain
            }
            // 只在「已进入窗口（剩余 20 分钟内）且尚未过期」时提醒
            if (remain !in 1..REMIND_WINDOW_MS) continue
            // 同一截止时间已提醒过则跳过（截止时间被延时券延长后会变，可再次提醒）
            if (order.voucherReminderDeadline == deadline) continue

            // 剩余分钟向上取整：剩 30 秒也显示"剩余 1 分钟"
            val remainMinutes = ceil(remain / 60_000.0).toLong()
            if (useWecom) {
                val r = helper.pushVoucherDeadlineReminder(
                    wecomUrl = cfg.wecomWebhookUrl,
                    name = order.name,
                    platform = order.platform,
                    orderIdStr = order.orderIdStr,
                    deadlineText = fmt.format(Date(deadline)),
                    remainMinutes = remainMinutes,
                )
                if (r.ok) {
                    repo.markVoucherReminder(order.promotionOrderId, deadline)
                    LogBuffer.log("⏰ 已推送凭证截止提醒(企业微信): ${order.name} 剩余${remainMinutes}分钟")
                } else {
                    // 企业微信发送失败：不标记已提醒，下一轮重试（宁重勿漏）；日志带上失败原因
                    LogBuffer.log("⚠️ 企业微信推送失败，未标记已提醒，下一轮重试: ${order.name} — ${r.detail}")
                }
            } else {
                // 企业微信渠道但未配 webhook：回退本地通知（只在真正推送时提示一次，不每轮刷屏）
                if (cfg.voucherReminderChannel == VoucherReminderChannel.WECOM) {
                    LogBuffer.log("⚠️ 未配置企业微信 Webhook，凭证截止提醒已改用本地通知")
                }
                helper.pushVoucherDeadlineLocal(
                    name = order.name,
                    platform = order.platform,
                    orderIdStr = order.orderIdStr,
                    deadlineText = fmt.format(Date(deadline)),
                    remainMinutes = remainMinutes,
                )
                repo.markVoucherReminder(order.promotionOrderId, deadline)
                LogBuffer.log("⏰ 已推送凭证截止提醒(本地): ${order.name} 剩余${remainMinutes}分钟")
            }
        }
        // 低噪音诊断日志（每轮各最多一条）：无截止时间跳过数 / 最近一单剩余分钟
        if (noDeadlineCount > 0) {
            LogBuffer.log("⏱ 凭证提醒: ${noDeadlineCount}单无可用截止时间，已跳过")
        }
        if (nearestRemainMs >= 0) {
            val nearestMinutes = ceil(nearestRemainMs / 60_000.0).toLong()
            LogBuffer.log("🔔 凭证提醒检查: 待提交${pending.size}单, 最近剩余${nearestMinutes}分钟")
        }
        // 兜底排期：为待提交订单排下一次系统闹钟（进程被杀也能到点唤醒检查）
        armNextAlarm(context, pending)
    }

    /** 截止时间口径与已抢订单卡片一致：服务端 timeout_time 优先，缺失时本地兜底 */
    private fun resolveDeadline(order: GrabbedOrderEntity): Long = when {
        order.timeoutTime > 0 -> order.timeoutTime
        order.voucherSubmitTime > 0 -> order.voucherSubmitTime + 24 * 3600_000L
        order.createTime > 0 -> order.createTime + 8 * 3600_000L
        else -> 0L
    }

    /**
     * 排下一次系统闹钟：取所有待提交订单里最早的「截止前 20 分钟」作为触发点；
     * 已经进入窗口的订单排到 now+5 分钟复查；没有可排期订单则取消闹钟。
     * 同一次触发时间只设置一次，避免每轮重复打日志。
     */
    private fun armNextAlarm(context: Context, pending: List<GrabbedOrderEntity>) {
        val now = System.currentTimeMillis()
        val triggerAt = pending.mapNotNull { order ->
            val d = resolveDeadline(order)
            if (d <= 0) null else (d - REMIND_WINDOW_MS).coerceAtLeast(now + 5 * 60_000L)
        }.minOrNull()
        if (triggerAt == null) {
            if (lastArmedAt > 0L) {
                AlarmReceiver.cancelVoucherReminderAlarm(context)
                LogBuffer.log("⏰ 凭证提醒闹钟已取消（无可排期订单）")
                lastArmedAt = 0L
            }
            return
        }
        if (triggerAt == lastArmedAt) return
        AlarmReceiver.scheduleVoucherReminderAt(context, triggerAt)
        lastArmedAt = triggerAt
        LogBuffer.log("⏰ 凭证提醒闹钟已设置: ${SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(triggerAt))}（截止前 20 分钟）")
    }

    /**
     * 设置页「发送测试提醒」：按当前开关与渠道立即发一条测试消息，返回给用户看的结果文案；
     * 并附带现场诊断摘要（本地待提交订单数 + 最近一单剩余时间），
     * 一次点击即可区分「开关/渠道没生效」与「订单识别/截止时间不对」。
     */
    suspend fun sendTest(context: Context): String {
        // 全程切到 IO：推送与诊断里都有阻塞式 HTTP/DB，调用方（如 ViewModel）可能仍在主线程（v412 实测 NetworkOnMainThreadException）
        return kotlinx.coroutines.withContext(Dispatchers.IO) {
            try {
                val cfg = AppConfigStore(context).configFlow.first()
                // 开关关着：直接返回提示，不加诊断（此时提醒不工作是预期行为）
                // withContext 非 inline，lambda 内不能裸 return，用 return@withContext 早退（语义等价）
                if (!cfg.voucherDeadlineReminder) return@withContext "请先开启「凭证截止提醒」开关"
                // 渠道判断与 checkOnce 一致：企业微信渠道且已配 webhook 才走企微
                val useWecom = cfg.voucherReminderChannel == VoucherReminderChannel.WECOM && cfg.wecomWebhookUrl.isNotBlank()

                val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
                // 固定的假订单：截止时间 = 当前时间 + 19 分钟（正好落在 20 分钟提醒窗口内）
                val deadline = System.currentTimeMillis() + 19 * 60_000L
                val helper = NotificationHelper(context)
                val result = if (useWecom) {
                    val r = helper.pushVoucherDeadlineReminder(
                        wecomUrl = cfg.wecomWebhookUrl,
                        name = "测试门店（测试消息）",
                        platform = "美团",
                        orderIdStr = "-",
                        deadlineText = fmt.format(Date(deadline)),
                        remainMinutes = 19L,
                    )
                    if (r.ok) "测试提醒已发送到企业微信"
                    else "企业微信推送失败：${r.detail}"
                } else {
                    helper.pushVoucherDeadlineLocal(
                        name = "测试门店（测试消息）",
                        platform = "美团",
                        orderIdStr = "-",
                        deadlineText = fmt.format(Date(deadline)),
                        remainMinutes = 19L,
                    )
                    if (cfg.voucherReminderChannel == VoucherReminderChannel.WECOM) {
                        "未配置企业微信 Webhook，已用本地通知发送测试提醒"
                    } else {
                        "测试提醒已发送到本地通知"
                    }
                }
                // 发完测试消息之后再算现场诊断：诊断失败只降级为提示文案，不影响测试消息本身
                result + "\n" + try {
                    pendingSummary(context)
                } catch (e: Exception) {
                    "状态查询失败：${e.message}"
                }
            } catch (e: Exception) {
                "测试提醒失败：${e.message}"
            }
        }
    }

    /**
     * 现场诊断摘要：本地待提交订单数 + 最近一单的剩余时间（必要时先刷新服务端订单）。
     * 用于「发送测试提醒」按钮，帮助判断是开关/渠道问题还是订单识别/截止时间问题。
     */
    private suspend fun pendingSummary(context: Context): String {
        val dao = AppDatabase.getInstance(context).grabbedOrderDao()
        val local = dao.getVoucherPending()
        if (local.isEmpty()) return "当前没有「进行中且未提交凭证」的订单"
        // 刷新一次服务端订单，拿到最新 timeout_time / status
        val refreshed = try {
            XiaochanRepository.getInstance(context).loadGrabbedOrders()
            true
        } catch (_: Exception) {
            false
        }
        val pending = dao.getVoucherPending()
        if (pending.isEmpty()) return "刷新后已无待提交订单"
        val now = System.currentTimeMillis()
        val withDeadline = pending.map { it to resolveDeadline(it) }.filter { it.second > 0 }
        if (withDeadline.isEmpty()) return "待提交 ${pending.size} 单，但都无法解析截止时间"
        val (nearest, deadline) = withDeadline.minByOrNull { it.second }!!
        val remainMin = ((deadline - now) / 60_000L)
        val refreshText = if (refreshed) "" else "（服务端刷新失败，用的是本地缓存）"
        val inWindow = if (deadline - now in 1..REMIND_WINDOW_MS) "，已进入 20 分钟提醒窗口" else ""
        return "待提交 ${pending.size} 单，最近一单「${nearest.name}」剩余 ${remainMin} 分钟$inWindow$refreshText"
    }
}
