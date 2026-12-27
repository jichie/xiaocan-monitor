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
    private const val CATCH_UP_MIN_INTERVAL_MS = 60_000L   // 跨轮次补抢最小间隔（多调用方去重）
    private const val ADVANCE_GRAB_WINDOW_MS = 30 * 60_000L   // 超前抢单券：可提前 30 分钟报名
    private const val PREPARE_AHEAD_MS = 18_000L           // 提前 18s 唤醒做 NTP 校时与预读配置
    private const val WARM_AHEAD_MS = 4_000L               // 提前 4s 预热业务连接池
    private const val RETRY_MAX_ATTEMPTS = 8               // 单轮短间隔补抢最大尝试次数
    private const val RETRY_NOT_STARTED_MS = 250L          // “未开始/未到时间”快速重试间隔
    private const val RETRY_INTERVAL_MS = 350L             // 一般可重试失败初始间隔
    private const val RETRY_BACKOFF_STEP_MS = 150L         // 退避步长
    private const val RETRY_INTERVAL_MAX_MS = 1_500L       // 单次重试间隔上限
    private const val HALF_DAY_MS = 12 * 3600_000L         // 跨午夜判定阈值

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

        // 闹钟兜底：取最近的可执行任务执行点（提前 PREPARE_AHEAD_MS 拉起做校时与预热）
        val earliest = list
            .filter { (failCounts[it.pid] ?: 0) < CATCH_UP_MAX_RETRIES }
            .minOfOrNull { targetMsFor(it, nowMs = VipGrabEngine.serverNow()) }
        if (earliest != null && earliest != lastAlarmTargetMs) {
            val alarmAt = earliest - PREPARE_AHEAD_MS
            if (alarmAt > System.currentTimeMillis() + 2_000L) {
                lastAlarmTargetMs = earliest
                // 闹钟只是兜底手段，失败不能带崩调用协程（进程内还有协程定时这一层）
                runCatching { AlarmReceiver.scheduleAt(app, alarmAt) }
                    .onFailure { LogBuffer.log("⏰ 闹钟设置失败[待抢]: ${it.message?.take(60)}") }
            }
        }
    }

    /** 计算活动开始时间戳（处理跨午夜：如 23:45 看 00:10 活动视为次日 00:10） */
    private fun startMsFor(grab: PendingGrabEntity, nowMs: Long = VipGrabEngine.serverNow()): Long {
        val parts = grab.startTime.split(":")
        val h = parts.getOrNull(0)?.toIntOrNull() ?: 0
        val m = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val startCal = java.util.Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(java.util.Calendar.HOUR_OF_DAY, h)
            set(java.util.Calendar.MINUTE, m)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        // 早于当前超过 12h 视为次日凌晨场次；否则保持当天（已过期任务正常降级补抢）
        if (startCal.timeInMillis < nowMs - HALF_DAY_MS) {
            startCal.add(java.util.Calendar.DAY_OF_YEAR, 1)
        }
        return startCal.timeInMillis
    }

    private fun targetMsFor(grab: PendingGrabEntity, nowMs: Long = VipGrabEngine.serverNow()): Long {
        val startMs = startMsFor(grab, nowMs)
        // 超前抢单券：提前 30 分钟进入报名窗口
        return startMs - (if (grab.useAdvance) ADVANCE_GRAB_WINDOW_MS else 0L)
    }

    private fun isTerminalFailure(result: com.yourname.xiaocan.data.api.GrabResult): Boolean {
        if (result.code == 5 || result.code == 6) return true
        val msg = result.message
        if (msg.isBlank()) return false
        if (listOf("403", "风控拦截", "切换网络", "已报名", "重复", "已达上限", "已抢完", "已结束", "名额已满").any { it in msg }) {
            return true
        }
        if ("超前" in msg && listOf("不足", "用完", "没有", "不可用", "无可用").any { it in msg }) {
            return true
        }
        if ("红包" in msg && listOf("失效", "不可用", "过期", "不存在").any { it in msg }) {
            return true
        }
        return false
    }

    private fun isNotStartedFailure(message: String): Boolean {
        if (message.isBlank()) return false
        return listOf("未开始", "还未开始", "未到", "时间未到", "暂未开放", "未开放").any { it in message }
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

            val nowMs = VipGrabEngine.serverNow()
            val startMs = startMsFor(grab, nowMs)
            val targetMs = startMs - (if (grab.useAdvance) ADVANCE_GRAB_WINDOW_MS else 0L)

            if (nowMs >= targetMs) {
                // 普通任务：开始时间已过 → 到点补抢
                // 超前任务：已进入超前窗口（或已过开始时间）→ 立即报名
                if (!allowCatchUp) return
                // 多个调用方（30s 轮询/监控每轮/添加任务）会同时看到"已过点"：
                // 同任务两轮补抢至少间隔 60s，避免秒级重复触发整轮重试
                val sysNow = System.currentTimeMillis()
                val last = lastAttemptMs[grab.pid] ?: 0L
                if (sysNow - last < CATCH_UP_MIN_INTERVAL_MS) return
                lastAttemptMs[grab.pid] = sysNow
                // 日志统一由 executePendingGrab 打（避免"补抢+抢单"两行重复）
                scheduledJobs[grab.id] = launchExecution(app, grab, targetMs, startMs, prepareAhead = false)
                return
            }

            val delayMs = targetMs - nowMs
            val execTimeText = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                .format(java.util.Date(targetMs))
            scheduledJobs[grab.id] = launchExecution(app, grab, targetMs, startMs, prepareAhead = true)
            if (grab.useAdvance) {
                LogBuffer.log("⏱ 预约抢单: ${grab.name} 将在 $execTimeText 使用超前抢单券提前报名（${delayMs / 1000}s 后，到点短间隔补抢）")
            } else {
                LogBuffer.log("⏱ 预约抢单: ${grab.name} 将在 ${grab.startTime} 执行（${delayMs / 1000}s 后，到点短间隔补抢）")
            }
        }
    }

    private fun launchExecution(
        app: Context,
        grab: PendingGrabEntity,
        targetMs: Long,
        startMs: Long,
        prepareAhead: Boolean,
    ): Job {
        return scope.launch {
            try {
                var preloadedCfg: AppConfig? = null
                var preloadedFresh: PendingGrabEntity? = null

                if (prepareAhead) {
                    // 1. 提前 PREPARE_AHEAD_MS 唤醒做准备
                    val waitWake = (targetMs - PREPARE_AHEAD_MS) - VipGrabEngine.serverNow()
                    if (waitWake > 0) delay(waitWake)

                    // 2. 预读配置与任务状态（避免到点后才读写 DataStore/SQLite）
                    preloadedCfg = try {
                        AppConfigStore(app).configFlow.first()
                    } catch (_: Exception) {
                        AppConfig()
                    }
                    val dao = AppDatabase.getInstance(app).pendingGrabDao()
                    preloadedFresh = withContext(Dispatchers.IO) { dao.getByPid(grab.pid) }
                    if (preloadedFresh == null || preloadedFresh.grabbed) {
                        LogBuffer.log("  ⏭ 已取消或已抢，跳过: ${grab.name}")
                        return@launch
                    }

                    // 3. 剩余时间充足时做一次 NTP 校时，减小本机时钟误差
                    if (targetMs - VipGrabEngine.serverNow() > 5_000L) {
                        runCatching { VipGrabEngine.ntpRefresh() }
                    }

                    // 4. T-4s 预热业务连接池，避免到点首包吃冷连接握手耗时
                    val waitWarm = (targetMs - WARM_AHEAD_MS) - VipGrabEngine.serverNow()
                    if (waitWarm > 0) delay(waitWarm)
                    if (targetMs - VipGrabEngine.serverNow() > 500L) {
                        val warmMs = com.yourname.xiaocan.data.api.XiaochanApi.warmConnection()
                        if (warmMs != null) {
                            LogBuffer.log("🔥 待抢预热完成: ${grab.name} (${warmMs}ms)")
                        }
                    }

                    // 5. 按校时后的服务器时间精确等到目标时刻
                    while (true) {
                        val rem = targetMs - VipGrabEngine.serverNow()
                        if (rem <= 0) break
                        delay(if (rem > 50) rem - 20 else 1)
                    }
                }

                executePendingGrab(app, grab, startMs, preloadedCfg, preloadedFresh)
            } catch (e: kotlinx.coroutines.CancellationException) {
                // 正常取消
            } catch (e: Exception) {
                LogBuffer.log("  ❌ 待抢异常: ${grab.name} — ${e.message?.take(60)}")
            } finally {
                scheduledJobs.remove(grab.id)
            }
        }
    }

    /** 执行一轮待抢抢单（串行短间隔补抢；配置从 DataStore 读取或复用预热时已读配置） */
    private suspend fun executePendingGrab(
        app: Context,
        grab: PendingGrabEntity,
        startMs: Long,
        preloadedCfg: AppConfig? = null,
        preloadedFresh: PendingGrabEntity? = null,
    ) {
        val cfg = preloadedCfg ?: try {
            AppConfigStore(app).configFlow.first()
        } catch (_: Exception) {
            AppConfig()
        }
        if (cfg.token.isBlank()) {
            LogBuffer.log("  ❌ 未配置登录凭证，跳过: ${grab.name}")
            return
        }
        val dao = AppDatabase.getInstance(app).pendingGrabDao()
        val fresh = preloadedFresh ?: withContext(Dispatchers.IO) { dao.getByPid(grab.pid) }
        if (fresh == null || fresh.grabbed) {
            LogBuffer.log("  ⏭ 已取消或已抢，跳过: ${grab.name}")
            return
        }

        val initialAdvance = fresh.useAdvance && VipGrabEngine.serverNow() < startMs
        LogBuffer.log(
            if (initialAdvance) "⏰ 超前抢单: ${fresh.name} (${fresh.platform}) 提前使用超前抢单券报名（最多 $RETRY_MAX_ATTEMPTS 次短间隔补抢）"
            else "⏰ 到点抢单: ${fresh.name} (${fresh.platform})（最多 $RETRY_MAX_ATTEMPTS 次短间隔补抢）"
        )

        val api = com.yourname.xiaocan.data.api.XiaochanApi(
            com.yourname.xiaocan.data.model.Location(
                id = 0, name = "pending",
                latitude = fresh.lat, longitude = fresh.lng,
                cityCode = fresh.cityCode, enabled = true, orderIndex = 0
            ),
            cfg
        )

        var lastResult: com.yourname.xiaocan.data.api.GrabResult? = null
        var terminal = false

        for (attempt in 1..RETRY_MAX_ATTEMPTS) {
            // 每次尝试动态判断：若重试期间跨过开抢时刻，自动降级为普通报名
            val useAdvanceNow = fresh.useAdvance && VipGrabEngine.serverNow() < startMs
            val t0 = System.currentTimeMillis()
            // 预约时选了红包则带上（redPackId > 0）；否则不传，与官方无红包请求体一致
            val result = api.grabOrder(fresh.promotionId, fresh.platformType, useAdvanceNow, fresh.redPackId.takeIf { it > 0 })
            val cost = System.currentTimeMillis() - t0
            lastResult = result

            if (result.success && result.promotionOrderId != 0L) {
                val db = AppDatabase.getInstance(app)
                withContext(Dispatchers.IO) {
                    db.grabbedOrderDao().insert(
                        GrabbedOrderEntity(
                            promotionOrderId = result.promotionOrderId,
                            orderIdStr = result.orderId,
                            pid = fresh.pid,
                            name = fresh.name,
                            platform = fresh.platform,
                            orderAmount = fresh.orderAmount,
                            cashbackAmount = fresh.rebate,
                            createTime = System.currentTimeMillis(),
                            icon = fresh.icon,
                            status = 0,
                        )
                    )
                    dao.update(fresh.copy(grabbed = true))
                }
                failCounts.remove(fresh.pid)
                LogBuffer.log(
                    "  ✅ 待抢成功${if (useAdvanceNow) "（超前券）" else ""}（第 $attempt 次，耗时 ${cost}ms）: ${fresh.name}"
                )
                // 自动延时 2 小时
                kotlinx.coroutines.delay(2000)
                try {
                    val delayed = api.delayOrderTwoHours(result.promotionOrderId, fresh.platformType)
                    LogBuffer.log(if (delayed) "  ⏱ 已自动延长 2 小时" else "  ⚠️ 自动延时接口返回 false")
                } catch (e: Exception) {
                    LogBuffer.log("  ⚠️ 自动延时异常: ${e.message}")
                }
                pushGrabResult(app, fresh, result, cfg)
                return
            }

            terminal = isTerminalFailure(result)
            if (terminal || attempt >= RETRY_MAX_ATTEMPTS) {
                LogBuffer.log(
                    "  ❌ 待抢失败（第 $attempt/$RETRY_MAX_ATTEMPTS 次，耗时 ${cost}ms）: ${fresh.name} — ${result.message} | ${result.rawResponse.take(120)}"
                )
                break
            }

            val waitMs = if (isNotStartedFailure(result.message)) {
                RETRY_NOT_STARTED_MS
            } else {
                (RETRY_INTERVAL_MS + (attempt - 1) * RETRY_BACKOFF_STEP_MS).coerceAtMost(RETRY_INTERVAL_MAX_MS)
            }
            LogBuffer.log(
                "  ↻ 第 $attempt/$RETRY_MAX_ATTEMPTS 次未中(${cost}ms): ${result.message}，${waitMs}ms 后补抢"
            )
            delay(waitMs)
        }

        val finalMsg = lastResult?.message.orEmpty()
        // 永久性失败（5 活动已结束 / 6 名额已抢完 / 403 / 券不足等）：重试必然同样结果，直接放弃
        val tries = (failCounts[fresh.pid] ?: 0) + 1
        failCounts[fresh.pid] = if (terminal) CATCH_UP_MAX_RETRIES else tries
        if (terminal || tries >= CATCH_UP_MAX_RETRIES) {
            if (abandonedLogged.add(fresh.pid)) {
                LogBuffer.log(
                    if (terminal) "  ⏹ 放弃任务: ${fresh.name}（$finalMsg，不再重试）"
                    else "  ⏹ 放弃重试: ${fresh.name}（已连续 $tries 轮短间隔补抢未中）"
                )
                NotificationHelper(app).pushGrabStopped(
                    fresh.name, fresh.platform, finalMsg,
                    cfg.useLocalNotification, cfg.useWecomPush, cfg.wecomWebhookUrl
                )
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
