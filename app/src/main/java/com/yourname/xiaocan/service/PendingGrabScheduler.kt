package com.yourname.xiaocan.service

import android.content.Context
import com.yourname.xiaocan.data.db.AppDatabase
import com.yourname.xiaocan.data.db.GrabbedOrderEntity
import com.yourname.xiaocan.data.db.PendingGrabDao
import com.yourname.xiaocan.data.db.PendingGrabEntity
import com.yourname.xiaocan.data.model.AppConfig
import com.yourname.xiaocan.data.store.AppConfigStore
import com.yourname.xiaocan.util.LogBuffer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * 待抢订单的进程级调度器：与监控服务解耦，监控开关与否都能到点执行。
 *
 * 三层保障：
 * 1. 进程存活：协程定时任务到点执行（App 内添加待抢后立即调度，无需开启监控）；
 * 2. 进程被杀：为最近的执行点设置精确闹钟（AlarmManager.setAlarmClock），
 *    AlarmReceiver 收到后拉起服务补执行；
 * 3. 设备重启：BootReceiver 重新武装闹钟（闹钟不随重启保留）。
 *
 * 监控服务运行时的 30s 轮询与本单例共用同一份任务注册表，不会重复调度/重复抢。
 */
object PendingGrabScheduler {

    private const val CATCH_UP_MAX_RETRIES = 2
    private const val CATCH_UP_MIN_INTERVAL_MS = 60_000L   // 同任务补抢最小间隔（多调用方去重）
    private const val ADVANCE_GRAB_WINDOW_MS = 30 * 60_000L   // 超前抢单券：可提前 30 分钟报名

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scheduledJobs = ConcurrentHashMap<Long, Job>()
    private val failCounts = ConcurrentHashMap<String, Int>()
    private val lastAttemptMs = ConcurrentHashMap<String, Long>()
    private val abandonedLogged = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var lastAlarmTargetMs: Long = -1L

    /** 非阻塞入口：添加待抢后立即调度（不依赖监控服务） */
    fun ensureScheduledAsync(context: Context, allowCatchUp: Boolean = true) {
        scope.launch {
            try {
                ensureScheduled(context, allowCatchUp)
            } catch (e: Exception) {
                LogBuffer.log("⚠️ 待抢调度异常: ${e.message?.take(60)}")
            }
        }
    }

    /**
     * 对齐待抢任务与调度状态：新任务补调度、已删任务撤调度、到点任务立即执行。
     * 可被监控服务轮询、添加待抢、闹钟拉起等多处并发调用，内部以任务注册表去重。
     */
    suspend fun ensureScheduled(context: Context, allowCatchUp: Boolean = true) {
        val app = context.applicationContext
        val dao = AppDatabase.getInstance(app).pendingGrabDao()
        val list = withContext(Dispatchers.IO) { dao.getPendingList() }

        // 清理已删除任务的调度
        val activeIds = list.map { it.id }.toSet()
        scheduledJobs.keys.toList().forEach { id ->
            if (id !in activeIds) scheduledJobs.remove(id)?.cancel()
        }
        // 清理已移除任务的失败/补抢状态：任务删除后重新添加不应立即被判"已放弃"
        val activePids = list.map { it.pid }.toSet()
        failCounts.keys.retainAll(activePids)
        lastAttemptMs.keys.retainAll(activePids)
        abandonedLogged.retainAll(activePids)

        if (list.isEmpty()) {
            if (lastAlarmTargetMs != -1L) {
                lastAlarmTargetMs = -1L
                AlarmReceiver.cancelAlarm(app)
            }
            return
        }

        for (grab in list) {
            scheduleOne(app, grab, allowCatchUp)
        }

        // 闹钟兜底：取最近的可执行任务执行点（已被放弃的任务除外）
        val earliest = list
            .filter { (failCounts[it.pid] ?: 0) < CATCH_UP_MAX_RETRIES }
            .minOfOrNull { targetMsFor(it) }
        if (earliest != null && earliest != lastAlarmTargetMs) {
            lastAlarmTargetMs = earliest
            // 闹钟只是兜底手段，失败不能带崩调用协程（进程内还有协程定时这一层）
            runCatching { AlarmReceiver.scheduleAt(app, earliest) }
                .onFailure { LogBuffer.log("⏰ 闹钟设置失败[待抢]: ${it.message?.take(60)}") }
        }
    }

    private fun targetMsFor(grab: PendingGrabEntity): Long {
        val parts = grab.startTime.split(":")
        val h = parts.getOrNull(0)?.toIntOrNull() ?: 0
        val m = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val nowCal = java.util.Calendar.getInstance()
        val startCal = (nowCal.clone() as java.util.Calendar).apply {
            set(java.util.Calendar.HOUR_OF_DAY, h)
            set(java.util.Calendar.MINUTE, m)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        // 超前抢单券：提前 30 分钟进入报名窗口
        return startCal.timeInMillis - (if (grab.useAdvance) ADVANCE_GRAB_WINDOW_MS else 0L)
    }

    private fun scheduleOne(app: Context, grab: PendingGrabEntity, allowCatchUp: Boolean) {
        synchronized(this) {
            if (scheduledJobs.containsKey(grab.id)) return  // 已有定时/执行中任务

            val fails = failCounts[grab.pid] ?: 0
            if (fails >= CATCH_UP_MAX_RETRIES) {
                // 只提示一次，避免每个调用方轮询时反复刷屏
                if (abandonedLogged.add(grab.pid)) {
                    LogBuffer.log("  ⏹ 已放弃该任务: ${grab.name}（失败 $fails 次，不再补抢）")
                }
                return
            }

            val targetMs = targetMsFor(grab)
            val nowMs = System.currentTimeMillis()

            if (nowMs >= targetMs) {
                // 普通任务：开始时间已过 → 到点补抢
                // 超前任务：已进入超前窗口（或已过开始时间）→ 立即报名
                if (!allowCatchUp) return
                // 多个调用方（30s 轮询/监控每轮/添加任务）会同时看到"已过点"：
                // 同任务两次补抢至少间隔 60s，避免秒级重复请求
                val last = lastAttemptMs[grab.pid] ?: 0L
                if (nowMs - last < CATCH_UP_MIN_INTERVAL_MS) return
                lastAttemptMs[grab.pid] = nowMs
                // 日志统一由 executePendingGrab 打（避免"补抢+抢单"两行重复）
                scheduledJobs[grab.id] = launchExecution(app, grab, 0L)
                return
            }

            val delayMs = targetMs - nowMs
            val execTimeText = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                .format(java.util.Date(targetMs))
            scheduledJobs[grab.id] = launchExecution(app, grab, delayMs)
            if (grab.useAdvance) {
                LogBuffer.log("⏱ 预约抢单: ${grab.name} 将在 $execTimeText 使用超前抢单券提前报名（${delayMs / 1000}s 后）")
            } else {
                LogBuffer.log("⏱ 预约抢单: ${grab.name} 将在 ${grab.startTime} 执行（${delayMs / 1000}s 后）")
            }
        }
    }

    private fun launchExecution(app: Context, grab: PendingGrabEntity, delayMs: Long): Job {
        return scope.launch {
            try {
                if (delayMs > 0) delay(delayMs)
                executePendingGrab(app, grab)
            } catch (e: kotlinx.coroutines.CancellationException) {
                // 正常取消
            } catch (e: Exception) {
                LogBuffer.log("  ❌ 待抢异常: ${grab.name} — ${e.message?.take(60)}")
            } finally {
                scheduledJobs.remove(grab.id)
            }
        }
    }

    /** 执行一次待抢抢单（配置从 DataStore 实时读取，不依赖监控服务的内存配置） */
    private suspend fun executePendingGrab(app: Context, grab: PendingGrabEntity) {
        val cfg = try {
            AppConfigStore(app).configFlow.first()
        } catch (_: Exception) {
            AppConfig()
        }
        if (cfg.token.isBlank()) {
            LogBuffer.log("  ❌ 未配置登录凭证，跳过: ${grab.name}")
            return
        }
        val dao = AppDatabase.getInstance(app).pendingGrabDao()
        val fresh = withContext(Dispatchers.IO) { dao.getByPid(grab.pid) }
        if (fresh == null || fresh.grabbed) {
            LogBuffer.log("  ⏭ 已取消或已抢，跳过: ${grab.name}")
            return
        }

        // 超前券仅在活动开始前有效：已过开始时间则自动降级为普通报名
        val startParts = grab.startTime.split(":")
        val startH = startParts.getOrNull(0)?.toIntOrNull() ?: 0
        val startM = startParts.getOrNull(1)?.toIntOrNull() ?: 0
        val nowCal = java.util.Calendar.getInstance()
        val nowMin = nowCal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + nowCal.get(java.util.Calendar.MINUTE)
        val startMin = startH * 60 + startM
        val useAdvanceNow = grab.useAdvance && nowMin < startMin
        LogBuffer.log(
            if (useAdvanceNow) "⏰ 超前抢单: ${grab.name} (${grab.platform}) 提前使用超前抢单券报名"
            else "⏰ 到点抢单: ${grab.name} (${grab.platform})"
        )

        val api = com.yourname.xiaocan.data.api.XiaochanApi(
            com.yourname.xiaocan.data.model.Location(
                id = 0, name = "pending",
                latitude = grab.lat, longitude = grab.lng,
                cityCode = grab.cityCode, enabled = true, orderIndex = 0
            ),
            cfg
        )
        // 预约时选了红包则带上（redPackId > 0）；否则不传，与官方无红包请求体一致
        val result = api.grabOrder(grab.promotionId, grab.platformType, useAdvanceNow, grab.redPackId.takeIf { it > 0 })
        if (result.success && result.promotionOrderId != 0L) {
            val db = AppDatabase.getInstance(app)
            withContext(Dispatchers.IO) {
                db.grabbedOrderDao().insert(
                    GrabbedOrderEntity(
                        promotionOrderId = result.promotionOrderId,
                        orderIdStr = result.orderId,
                        pid = grab.pid,
                        name = grab.name,
                        platform = grab.platform,
                        orderAmount = grab.orderAmount,
                        cashbackAmount = grab.rebate,
                        createTime = System.currentTimeMillis(),
                        icon = grab.icon,
                        status = 0,
                    )
                )
                dao.update(grab.copy(grabbed = true))
            }
            failCounts.remove(grab.pid)
            LogBuffer.log("  ✅ 待抢成功${if (useAdvanceNow) "（超前券）" else ""}: ${grab.name}")
            // 自动延时 2 小时
            kotlinx.coroutines.delay(2000)
            try {
                val delayed = api.delayOrderTwoHours(result.promotionOrderId, grab.platformType)
                LogBuffer.log(if (delayed) "  ⏱ 已自动延长 2 小时" else "  ⚠️ 自动延时接口返回 false")
            } catch (e: Exception) {
                LogBuffer.log("  ⚠️ 自动延时异常: ${e.message}")
            }
            pushGrabResult(app, grab, result, cfg)
        } else {
                LogBuffer.log("  ❌ 待抢失败: ${grab.name} — ${result.message} | ${result.rawResponse.take(120)}")
                // 永久性失败（5 活动已结束 / 6 名额已抢完）：重试必然同样结果，一次即放弃
                val terminal = result.code == 5 || result.code == 6
                val tries = (failCounts[grab.pid] ?: 0) + 1
                failCounts[grab.pid] = if (terminal) CATCH_UP_MAX_RETRIES else tries
                if (terminal || tries >= CATCH_UP_MAX_RETRIES) {
                    if (abandonedLogged.add(grab.pid)) {
                        LogBuffer.log(
                            if (terminal) "  ⏹ 放弃任务: ${grab.name}（${result.message}，不再重试）"
                            else "  ⏹ 放弃重试: ${grab.name}（连续失败 $tries 次）"
                        )
                        NotificationHelper(app).pushGrabStopped(
                            grab.name, grab.platform, result.message,
                            cfg.useLocalNotification, cfg.useWecomPush, cfg.wecomWebhookUrl
                        )
                    }
                }
            }
    }

    private fun pushGrabResult(app: Context, grab: PendingGrabEntity, result: com.yourname.xiaocan.data.api.GrabResult, cfg: AppConfig) {
        if (!cfg.grabWecomPush || cfg.wecomWebhookUrl.isBlank()) return
        val msg = buildString {
            appendLine("🎉 待抢自动报名成功")
            appendLine("门店：${grab.name}")
            appendLine("平台：${grab.platform}")
            appendLine("实付：${grab.net}元")
            appendLine("订单号：${result.orderId}")
        }
        NotificationHelper(app).pushWecom(cfg.wecomWebhookUrl, msg)
    }
}
